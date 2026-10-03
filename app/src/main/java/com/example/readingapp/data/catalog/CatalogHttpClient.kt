package com.example.readingapp.data.catalog

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest

/**
 * Centralized HTTPS transport for all catalog traffic.
 *
 * Responsibilities: connect/read timeouts, User-Agent, a URL/redirect policy
 * (scheme, credentials, host/port allow-list, redirect cap), cancellation via the
 * coroutine context, progress reporting, and a hard size bound on every body.
 *
 * All blocking [HttpURLConnection] work (connect, read, write) runs on
 * [Dispatchers.IO] so callers may invoke these suspend functions from any
 * dispatcher, including the UI thread. Cancellation propagates as
 * [CancellationException] and is checked between network reads.
 */
class CatalogHttpClient(
    private val policy: UrlPolicy = UrlPolicy(),
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
    private val userAgent: String = "ReadingApp/1.0",
) {
    data class Response(val status: Int, val contentType: String?, val body: ByteArray, val finalUrl: String)
    data class Downloaded(val file: File, val bytes: Long, val contentType: String?, val sha256: String?)

    /** Fetch a bounded in-memory body (for JSON endpoints). */
    suspend fun get(url: String, maxBytes: Long): CatalogResult<Response> = withContext(Dispatchers.IO) {
        when (val connection = openConnection(url, maxBytes)) {
            is CatalogResult.Failure -> connection
            is CatalogResult.Success -> {
                val conn = connection.value
                try {
                    val out = ByteArrayOutputStream(minOf(maxBytes, 16L * 1024).toInt())
                    val buffer = ByteArray(8 * 1024)
                    var total = 0L
                    conn.inputStream.use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > maxBytes) return@withContext CatalogResult.Failure(CatalogError.SizeExceeded(maxBytes))
                            out.write(buffer, 0, count)
                        }
                    }
                    CatalogResult.Success(Response(conn.responseCode, conn.contentType, out.toByteArray(), conn.url.toString()))
                } finally {
                    conn.disconnect()
                }
            }
        }
    }

    /**
     * Stream a bounded body to [destination], reporting progress and optionally
     * verifying a SHA-256 digest. On failure the caller owns cleanup of
     * [destination]. Cancellation propagates as [CancellationException].
     */
    suspend fun download(
        url: String,
        destination: File,
        maxBytes: Long,
        expectedSha256: String? = null,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
    ): CatalogResult<Downloaded> {
        // Capture the caller's dispatcher so progress updates (a UI concern) are
        // marshalled back to it instead of firing on the IO worker thread.
        val callerContext = currentCoroutineContext()
        suspend fun report(received: Long, total: Long?) =
            withContext(callerContext) { onProgress(received, total) }

        return withContext(Dispatchers.IO) {
            when (val connection = openConnection(url, maxBytes)) {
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
                            conn.inputStream.use { input ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val count = input.read(buffer)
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
                        CatalogResult.Failure(CatalogError.Io(e.message ?: "download failed"))
                    } finally {
                        conn.disconnect()
                    }
                }
            }
        }
    }

    private suspend fun openConnection(url: String, maxBytes: Long): CatalogResult<HttpURLConnection> {
        var current = url
        var opened: HttpURLConnection? = null
        try {
            for (hop in 0..policy.maxRedirects) {
                currentCoroutineContext().ensureActive()
                policy.reject(current)?.let { return CatalogResult.Failure(CatalogError.PolicyViolation(current)) }
                val connection = URL(current).openConnection() as HttpURLConnection
                opened = connection
                connection.instanceFollowRedirects = false
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.setRequestProperty("User-Agent", userAgent)
                connection.setRequestProperty("Accept", "application/json, application/epub+zip, image/*, */*")
                val status = connection.responseCode
                when {
                    status in 300..399 -> {
                        val location = connection.getHeaderField("Location")
                        connection.disconnect()
                        opened = null
                        if (location == null) return CatalogResult.Failure(CatalogError.Network("redirect missing Location"))
                        current = URL(URL(current), location).toString()
                    }
                    status !in 200..299 -> {
                        val message = readErrorBody(connection)
                        connection.disconnect()
                        opened = null
                        return CatalogResult.Failure(CatalogError.Http(status, message))
                    }
                    connection.contentLengthLong > maxBytes -> {
                        connection.disconnect()
                        opened = null
                        return CatalogResult.Failure(CatalogError.SizeExceeded(maxBytes))
                    }
                    else -> return CatalogResult.Success(connection)
                }
            }
            return CatalogResult.Failure(CatalogError.Network("too many redirects"))
        } catch (c: CancellationException) {
            opened?.disconnect()
            throw c
        } catch (e: java.io.IOException) {
            opened?.disconnect()
            return CatalogResult.Failure(CatalogError.Network(e.message ?: "network error"))
        }
    }

    /**
     * Reads at most [MAX_ERROR_BODY_BYTES] from the error stream. Bounded up
     * front rather than `readText().take(...)`, so a hostile error body cannot
     * force an unbounded allocation.
     */
    private fun readErrorBody(connection: HttpURLConnection): String {
        val stream = connection.errorStream ?: return ""
        return try {
            stream.use { input ->
                val out = ByteArrayOutputStream(MAX_ERROR_BODY_BYTES)
                val buffer = ByteArray(minOf(MAX_ERROR_BODY_BYTES, 4 * 1024))
                var total = 0
                while (total < MAX_ERROR_BODY_BYTES) {
                    val count = input.read(buffer, 0, minOf(buffer.size, MAX_ERROR_BODY_BYTES - total))
                    if (count < 0) break
                    out.write(buffer, 0, count)
                    total += count
                }
                out.toString("UTF-8")
            }
        } catch (_: java.io.IOException) {
            ""
        }
    }

    companion object {
        /** Hard cap on the bytes read from an HTTP error body. */
        const val MAX_ERROR_BODY_BYTES = 2048

        /** Report download progress at most once per this many bytes. */
        const val PROGRESS_INTERVAL_BYTES = 128L * 1024
    }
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
) {
    /** Returns a rejection reason, or null when the URL is acceptable. */
    fun reject(url: String): String? {
        val parsed = runCatching { URI(url) }.getOrNull() ?: return "malformed URL"
        val scheme = parsed.scheme?.lowercase() ?: return "missing scheme"
        if (scheme !in allowedSchemes) return "disallowed scheme: $scheme"
        if (parsed.rawUserInfo != null) return "credentials in URL"
        val host = parsed.host?.lowercase() ?: return "missing host"
        if (allowedHosts != null && host !in allowedHosts) return "disallowed host: $host"
        val port = if (parsed.port == -1) (if (scheme == "https") 443 else 80) else parsed.port
        if (allowedPorts != null && port !in allowedPorts) return "disallowed port: $port"
        return null
    }
}
