package com.example.readingapp.data.catalog

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException

/**
 * Centralized HTTPS transport for all catalog traffic.
 *
 * Responsibilities: connect/read timeouts, User-Agent and extra headers, a
 * URL/redirect policy (scheme, credentials, host/port allow-list, redirect cap),
 * cancellation via the coroutine context, progress reporting, a hard size bound
 * on every body, and a bounded retry for idempotent JSON GETs that fail as
 * [NetworkFailure.TIMEOUT] (any `SocketTimeoutException`, whether raised while
 * awaiting response headers or reading the body; the observed occurrence was a
 * response-header timeout).
 *
 * Configuration is injected per provider via [CatalogNetworkConfig]; no timeout,
 * header, or retry behavior is hard-coded here. All blocking [HttpURLConnection]
 * work (connect, read, write) runs on [Dispatchers.IO] so callers may invoke
 * these suspend functions from any dispatcher, including the UI thread.
 * Cancellation propagates as [CancellationException] and is checked between
 * network reads and before every retry, so a cancelled request is never retried.
 */
class CatalogHttpClient(
    private val config: CatalogNetworkConfig = CatalogNetworkConfig(),
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
) {
    data class Response(val status: Int, val contentType: String?, val body: ByteArray, val finalUrl: String)
    data class Downloaded(val file: File, val bytes: Long, val contentType: String?, val sha256: String?)

    /**
     * Fetch a bounded in-memory body (for JSON endpoints). This is the idempotent
     * GET path that carries the bounded timeout retry: when the request fails as
     * [NetworkFailure.TIMEOUT] (a `SocketTimeoutException`, whether raised while
     * awaiting response headers or reading the body) it is attempted up to
     * [CatalogRetryPolicy.maxAttempts] times with a short backoff. Any other
     * failure (status, policy, size, connection, parse is handled by the caller)
     * is returned immediately. Cancellation is never retried.
     */
    suspend fun get(
        url: String,
        maxBytes: Long,
        requestId: String,
        extraHeaders: Map<String, String> = emptyMap(),
        acceptClientErrorBody: Boolean = false,
    ): CatalogResult<Response> {
        val maxAttempts = config.retryPolicy.maxAttempts
        var result: CatalogResult<Response> =
            CatalogResult.Failure(CatalogError.Network("unreachable", NetworkFailure.OTHER))
        for (attempt in 1..maxAttempts) {
            currentCoroutineContext().ensureActive()
            result = attemptRequest(
                method = "GET",
                url = url,
                bodyBytes = null,
                contentType = null,
                maxBytes = maxBytes,
                requestId = requestId,
                attempt = attempt,
                maxAttempts = maxAttempts,
                extraHeaders = extraHeaders,
                acceptClientErrorBody = acceptClientErrorBody,
            )
            if (result !is CatalogResult.Failure || !config.retryPolicy.shouldRetry(result.error)) {
                break
            }
            if (attempt < maxAttempts) {
                debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                    "phase" to "http_retry", "requestId" to requestId,
                    "attempt" to attempt,
                    "error" to CatalogDebug.errorLabel(result.error),
                    "backoffMs" to config.retryPolicy.backoffMs,
                ))
                delay(config.retryPolicy.backoffMs)
            }
        }
        return result
    }

    /**
     * Issue a bounded `application/x-www-form-urlencoded` POST request (never retried).
     * Form fields and [extraHeaders] are never logged so credentials/session tokens
     * cannot leak into diagnostics.
     */
    suspend fun postForm(
        url: String,
        formFields: List<Pair<String, String>>,
        maxBytes: Long,
        requestId: String,
        extraHeaders: Map<String, String> = emptyMap(),
        acceptClientErrorBody: Boolean = false,
    ): CatalogResult<Response> {
        val encodedBody = formFields.joinToString("&") { (key, value) ->
            "${URLEncoder.encode(key, Charsets.UTF_8.name())}=${URLEncoder.encode(value, Charsets.UTF_8.name())}"
        }.toByteArray(Charsets.UTF_8)
        return attemptRequest(
            method = "POST",
            url = url,
            bodyBytes = encodedBody,
            contentType = "application/x-www-form-urlencoded",
            maxBytes = maxBytes,
            requestId = requestId,
            attempt = 1,
            maxAttempts = 1,
            extraHeaders = extraHeaders,
            acceptClientErrorBody = acceptClientErrorBody,
        )
    }

    private suspend fun attemptRequest(
        method: String,
        url: String,
        bodyBytes: ByteArray?,
        contentType: String?,
        maxBytes: Long,
        requestId: String,
        attempt: Int,
        maxAttempts: Int,
        extraHeaders: Map<String, String>,
        acceptClientErrorBody: Boolean,
    ): CatalogResult<Response> =
        withContext(Dispatchers.IO) {
            val started = System.nanoTime()
            debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                "phase" to "http_start", "requestId" to requestId,
                "attempt" to attempt,
                "attempts" to maxAttempts,
                "url" to CatalogDebug.sanitizeUrl(url),
            ))
            val result = when (
                val connection = openConnection(
                    url = url,
                    maxBytes = maxBytes,
                    requestId = requestId,
                    method = method,
                    bodyBytes = bodyBytes,
                    bodyContentType = contentType,
                    extraHeaders = extraHeaders,
                    acceptClientErrorBody = acceptClientErrorBody,
                )
            ) {
                is CatalogResult.Failure -> connection
                is CatalogResult.Success -> {
                    val conn = connection.value
                    var keepAliveReusable = false
                    try {
                        val status = conn.responseCode
                        val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                        val readCap = if (status in 200..299) maxBytes else minOf(maxBytes, MAX_ERROR_BODY_BYTES.toLong())
                        val out = ByteArrayOutputStream(minOf(readCap, 16L * 1024).toInt().coerceAtLeast(64))
                        val buffer = ByteArray(8 * 1024)
                        var total = 0L
                        var exceeded = false
                        if (stream != null) {
                            stream.use { input ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    if (total > readCap) { exceeded = true; break }
                                    out.write(buffer, 0, count)
                                }
                            }
                        }
                        if (exceeded && status in 200..299) CatalogResult.Failure(CatalogError.SizeExceeded(maxBytes))
                        else {
                            keepAliveReusable = !exceeded
                            CatalogResult.Success(Response(status, conn.contentType, out.toByteArray(), conn.url.toString()))
                        }
                    } catch (e: java.io.IOException) {
                        CatalogResult.Failure(CatalogError.Network(e.message ?: "network error", classifyNetworkFailure(e)))
                    } finally {
                        if (!keepAliveReusable) {
                            conn.disconnect()
                        }
                    }
                }
            }
            val durationMs = (System.nanoTime() - started) / 1_000_000
            when (val r = result) {
                is CatalogResult.Success -> debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                    "phase" to "http_done", "requestId" to requestId,
                    "attempt" to attempt,
                    "status" to r.value.status,
                    "finalUrl" to CatalogDebug.sanitizeUrl(r.value.finalUrl),
                    "bytes" to r.value.body.size,
                    "durationMs" to durationMs,
                ))
                is CatalogResult.Failure -> debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                    "phase" to "http_done", "requestId" to requestId,
                    "attempt" to attempt,
                    "result" to "failure",
                    "error" to CatalogDebug.errorLabel(r.error),
                    "durationMs" to durationMs,
                ))
            }
            result
        }

    /**
     * Stream a bounded body to [destination], reporting progress and optionally
     * verifying a SHA-256 digest. On failure the caller owns cleanup of
     * [destination]. Cancellation propagates as [CancellationException].
     * Downloads are never retried: they are not the demonstrated idempotent GET.
     */
    suspend fun download(
        url: String,
        destination: File,
        maxBytes: Long,
        expectedSha256: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): CatalogResult<Downloaded> {
        // Capture the caller's dispatcher so progress updates (a UI concern) are
        // marshalled back to it instead of firing on the IO worker thread.
        val callerContext = currentCoroutineContext()
        suspend fun report(received: Long, total: Long?) =
            withContext(callerContext) { onProgress(received, total) }

        val requestId = CatalogDebug.newRequestId()
        return withContext(Dispatchers.IO) {
            when (
                val connection = openConnection(
                    url = url,
                    maxBytes = maxBytes,
                    requestId = requestId,
                    extraHeaders = extraHeaders,
                )
            ) {
                is CatalogResult.Failure -> connection
                is CatalogResult.Success -> {
                    val conn = connection.value
                    val digest = expectedSha256?.let { MessageDigest.getInstance("SHA-256") }
                    try {
                        val total = conn.contentLengthLong.takeIf { it >= 0 }
                        var received = 0L
                        var lastReported = 0L
                        val buffer = ByteArray(8 * 1024)
                        report(0, total)
                        FileOutputStream(destination).use { out ->
                            val input = try {
                                conn.inputStream
                            } catch (e: java.io.IOException) {
                                debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                                    "phase" to "http_io_error", "requestId" to requestId,
                                    "url" to CatalogDebug.sanitizeUrl(conn.url.toString()),
                                    "exception" to CatalogDebug.describeThrowable(e),
                                ))
                                return@withContext CatalogResult.Failure(
                                    CatalogError.Network(e.message ?: "download failed", classifyNetworkFailure(e)),
                                )
                            }
                            input.use { stream ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = try {
                                        stream.read(buffer)
                                    } catch (e: java.io.IOException) {
                                        debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                                            "phase" to "http_io_error", "requestId" to requestId,
                                            "url" to CatalogDebug.sanitizeUrl(conn.url.toString()),
                                            "exception" to CatalogDebug.describeThrowable(e),
                                        ))
                                        return@withContext CatalogResult.Failure(
                                            CatalogError.Network(e.message ?: "download interrupted", classifyNetworkFailure(e)),
                                        )
                                    }
                                    if (count < 0) break
                                    received += count
                                    if (received > maxBytes) return@withContext CatalogResult.Failure(CatalogError.SizeExceeded(maxBytes))
                                    out.write(buffer, 0, count)
                                    digest?.update(buffer, 0, count)
                                    if (received - lastReported >= PROGRESS_INTERVAL_BYTES) {
                                        lastReported = received
                                        report(received, total)
                                    }
                                }
                            }
                        }
                        report(received, total)
                        val sha256 = digest?.digest()?.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                        if (expectedSha256 != null && sha256 != expectedSha256) {
                            return@withContext CatalogResult.Failure(CatalogError.Network("hash mismatch"))
                        }
                        CatalogResult.Success(Downloaded(destination, received, conn.contentType, sha256))
                    } catch (e: java.io.IOException) {
                        CatalogResult.Failure(CatalogError.Io(e.message ?: "download write failed"))
                    } finally {
                        conn.disconnect()
                    }
                }
            }
        }
    }

    private suspend fun openConnection(
        url: String,
        maxBytes: Long,
        requestId: String,
        method: String = "GET",
        bodyBytes: ByteArray? = null,
        bodyContentType: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        acceptClientErrorBody: Boolean = false,
    ): CatalogResult<HttpURLConnection> {
        var current = url
        var currentMethod = method
        var currentBody = bodyBytes
        var currentContentType = bodyContentType
        val initialHost = runCatching { URI(url).host?.lowercase() }.getOrNull()
        var opened: HttpURLConnection? = null
        try {
            for (hop in 0..config.urlPolicy.maxRedirects) {
                currentCoroutineContext().ensureActive()
                config.urlPolicy.reject(current)?.let { reason ->
                    debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                        "phase" to "http_policy", "requestId" to requestId,
                        "url" to CatalogDebug.sanitizeUrl(current),
                        "reason" to CatalogDebug.sanitizeMessage(reason),
                    ))
                    return CatalogResult.Failure(CatalogError.PolicyViolation(current))
                }
                val connection = URL(current).openConnection() as HttpURLConnection
                opened = connection
                connection.requestMethod = currentMethod
                connection.instanceFollowRedirects = false
                connection.connectTimeout = config.connectTimeoutMs
                connection.readTimeout = config.readTimeoutMs
                config.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                // Forward caller-supplied headers (e.g. session tokens/cookies) only to the initial host
                // so a cross-host redirect cannot leak auth headers to a third-party CDN.
                val currentHost = runCatching { URI(current).host?.lowercase() }.getOrNull()
                if (extraHeaders.isNotEmpty() && initialHost != null && currentHost == initialHost) {
                    extraHeaders.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                }
                connection.setRequestProperty("User-Agent", config.userAgent)
                connection.setRequestProperty("Accept", config.acceptHeader)
                if (currentBody != null) {
                    connection.doOutput = true
                    if (!currentContentType.isNullOrBlank()) {
                        connection.setRequestProperty("Content-Type", currentContentType)
                    }
                    connection.setFixedLengthStreamingMode(currentBody.size)
                    connection.outputStream.use { out -> out.write(currentBody) }
                }
                val status = connection.responseCode
                when {
                    status in 300..399 -> {
                        val location = connection.getHeaderField("Location")
                        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                            "phase" to "http_redirect", "requestId" to requestId,
                            "status" to status,
                            "url" to CatalogDebug.sanitizeUrl(current),
                            "location" to CatalogDebug.sanitizeUrl(location),
                        ))
                        connection.disconnect()
                        opened = null
                        if (location == null) return CatalogResult.Failure(CatalogError.Network("redirect missing Location", NetworkFailure.REDIRECT))
                        current = URL(URL(current), location).toString()
                        if (status == 301 || status == 302 || status == 303) {
                            currentMethod = "GET"
                            currentBody = null
                            currentContentType = null
                        }
                    }
                    acceptClientErrorBody && status in 400..499 && status != 429 -> {
                        return CatalogResult.Success(connection)
                    }
                    status !in 200..299 -> {
                        val bodyBytesRead = readErrorBodyBytes(connection)
                        debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                            "phase" to "http_status_error", "requestId" to requestId,
                            "status" to status,
                            "url" to CatalogDebug.sanitizeUrl(current),
                            "bodyBytes" to bodyBytesRead,
                        ))
                        connection.disconnect()
                        opened = null
                        return CatalogResult.Failure(CatalogError.Http(status, bodyBytesRead))
                    }
                    connection.contentLengthLong > maxBytes -> {
                        connection.disconnect()
                        opened = null
                        return CatalogResult.Failure(CatalogError.SizeExceeded(maxBytes))
                    }
                    else -> return CatalogResult.Success(connection)
                }
            }
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "http_redirect", "requestId" to requestId, "reason" to "too many redirects",
            ))
            return CatalogResult.Failure(CatalogError.Network("too many redirects", NetworkFailure.REDIRECT))
        } catch (c: CancellationException) {
            debug.log(CatalogDebug.Level.INFO, CatalogDebug.event("phase" to "http_cancel", "requestId" to requestId))
            opened?.disconnect()
            throw c
        } catch (e: java.io.IOException) {
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "http_io_error", "requestId" to requestId,
                "url" to CatalogDebug.sanitizeUrl(current),
                "exception" to CatalogDebug.describeThrowable(e),
                "stack" to CatalogDebug.stackTrace(e),
            ))
            opened?.disconnect()
            return CatalogResult.Failure(CatalogError.Network(e.message ?: "network error", classifyNetworkFailure(e)))
        }
    }

    /**
     * Drains at most [MAX_ERROR_BODY_BYTES] from the error stream, returning only
     * the bounded byte count. The body text is never retained or logged, so a
     * hostile or secret-bearing provider error payload cannot leak through either
     * the typed error or any log line.
     */
    private fun readErrorBodyBytes(connection: HttpURLConnection): Int {
        val stream = connection.errorStream ?: return 0
        return try {
            stream.use { input ->
                val buffer = ByteArray(minOf(MAX_ERROR_BODY_BYTES, 4 * 1024))
                var total = 0
                while (total < MAX_ERROR_BODY_BYTES) {
                    val count = input.read(buffer, 0, minOf(buffer.size, MAX_ERROR_BODY_BYTES - total))
                    if (count < 0) break
                    total += count
                }
                total
            }
        } catch (_: java.io.IOException) {
            0
        }
    }

    companion object {
        /** Hard cap on the bytes read from an HTTP error body. */
        const val MAX_ERROR_BODY_BYTES = 2048

        /** Report download progress at most once per this many bytes. */
        const val PROGRESS_INTERVAL_BYTES = 128L * 1024
    }
}

/** Classifies an [java.io.IOException] into a UI-relevant transport failure category. */
internal fun classifyNetworkFailure(e: java.io.IOException): NetworkFailure = when (e) {
    is SocketTimeoutException -> NetworkFailure.TIMEOUT
    is ConnectException,
    is UnknownHostException,
    is NoRouteToHostException,
    is SocketException,
    is SSLException -> NetworkFailure.CONNECTION
    else -> NetworkFailure.OTHER
}

/**
 * URL/redirect policy. By default only HTTPS is allowed; a host and/or port
 * allow-list can be supplied per client. Redirects and continuation URLs are
 * re-checked against this policy on every hop, so a redirect to a disallowed
 * scheme/host/port is rejected. Supply explicit [allowedHosts]/[allowedPorts]
 * to fail closed in production.
 */
class UrlPolicy(
    private val allowedSchemes: Set<String> = setOf("https"),
    private val allowedHosts: Set<String>? = null,
    private val allowedPorts: Set<Int>? = null,
    val maxRedirects: Int = 5,
    private val allowedHostSuffixes: Set<String> = emptySet(),
) {
    private val normalizedHosts = allowedHosts?.map { it.lowercase() }?.toSet()
    private val normalizedSuffixes = allowedHostSuffixes
        .map { it.lowercase() }
        .filter { it.startsWith(".") && it.length > 2 }
        .toSet()

    /** Returns a rejection reason, or null when the URL is acceptable. */
    fun reject(url: String): String? {
        val parsed = runCatching { URI(url) }.getOrNull() ?: return "malformed URL"
        val scheme = parsed.scheme?.lowercase() ?: return "missing scheme"
        if (scheme !in allowedSchemes) return "disallowed scheme: $scheme"
        if (parsed.rawUserInfo != null) return "credentials in URL"
        val host = parsed.host?.lowercase() ?: return "missing host"
        if (normalizedHosts != null || normalizedSuffixes.isNotEmpty()) {
            val exactMatch = normalizedHosts != null && host in normalizedHosts
            val suffixMatch = normalizedSuffixes.any { suffix ->
                host.endsWith(suffix) && host.length > suffix.length
            }
            if (!exactMatch && !suffixMatch) return "disallowed host: $host"
        }
        val port = if (parsed.port == -1) (if (scheme == "https") 443 else 80) else parsed.port
        if (allowedPorts != null && port !in allowedPorts) return "disallowed port: $port"
        return null
    }
}
