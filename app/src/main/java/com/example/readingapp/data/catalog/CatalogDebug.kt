package com.example.readingapp.data.catalog

import java.util.UUID

/**
 * Structured, request-correlated diagnostics for the catalog search pipeline.
 *
 * Every event is a single `key=value` line emitted under the stable [TAG].
 * Values are control-character escaped and bounded; URLs are reduced to
 * `scheme://host[:port]/path` (credentials, query, and fragment dropped) and
 * queries are capped. Exception diagnostics preserve only the exception class,
 * cause classes, and bounded stack method frames; an exception *message* is
 * emitted only when it is a known-safe canonical value (such as `timeout`),
 * otherwise it is replaced with `<redacted>`. This allow-list guarantees that
 * secrets, headers, book content, JSON payload fragments, and local file paths
 * never reach logs. One structured event is emitted per phase to avoid noisy
 * duplicate logging.
 */
object CatalogDebug {
    const val TAG = "CatalogDebug"

    const val MAX_QUERY_LENGTH = 200
    const val MAX_URL_LENGTH = 512
    const val MAX_MESSAGE_LENGTH = 300
    const val MAX_STACK_FRAMES = 8

    /** Log priorities mirroring android.util.Log. */
    enum class Level { DEBUG, INFO, WARN, ERROR }

    /**
     * Minimal logging seam so plain-JVM unit tests can capture structured events
     * without android.util.Log (which is unmocked there).
     */
    fun interface Sink {
        fun log(level: Level, event: String)
    }

    /** Production sink writing to android.util.Log under [TAG]. */
    object AndroidLogSink : Sink {
        override fun log(level: Level, event: String) {
            try {
                android.util.Log.println(
                    when (level) {
                        Level.DEBUG -> android.util.Log.DEBUG
                        Level.INFO -> android.util.Log.INFO
                        Level.WARN -> android.util.Log.WARN
                        Level.ERROR -> android.util.Log.ERROR
                    },
                    TAG,
                    event,
                )
            } catch (_: RuntimeException) {
                // android.util.Log is unmocked on the plain-JVM unit-test runtime;
                // treat logging as best-effort there.
            }
        }
    }

    fun newRequestId(): String = UUID.randomUUID().toString()

    /** Joins key/value pairs into a single control-character-safe event line. */
    fun event(vararg pairs: Pair<String, Any?>): String =
        pairs.joinToString(" ") { (k, v) -> "$k=${escapeControls(v?.toString().orEmpty())}" }

    /** Bounds and control-escapes a search query so it can be logged safely. */
    fun sanitizeQuery(raw: String?): String =
        escapeControls(raw.orEmpty()).take(MAX_QUERY_LENGTH)

    /** Bounds, control-escapes, and redacts secrets from a free-form message (error text, etc.). */
    fun sanitizeMessage(raw: String?): String =
        escapeControls(redact(raw.orEmpty())).take(MAX_MESSAGE_LENGTH)

    /** Reduces a URL to `scheme://host[:port]/path`, dropping credentials, query, and fragment. */
    fun sanitizeUrl(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isBlank()) return "<empty>"
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return "<malformed>"
        val scheme = uri.scheme ?: return "<no-scheme>"
        val host = uri.host ?: return "<no-host>"
        val port = if (uri.port != -1) ":${uri.port}" else ""
        return "$scheme://$host$port${uri.path.orEmpty()}".take(MAX_URL_LENGTH)
    }

    /**
     * `Class: message` plus the cause chain. Class and cause names are always
     * preserved; a message is emitted only when it is a known-safe canonical
     * value ([SAFE_THROWABLE_MESSAGES]), otherwise it is replaced with
     * `<redacted>`. Never logs exception `toString()` or untrusted body content.
     */
    fun describeThrowable(t: Throwable?): String {
        if (t == null) return "<none>"
        val sb = StringBuilder()
        var current: Throwable? = t
        var depth = 0
        while (current != null && depth < 4) {
            if (depth > 0) sb.append(" | cause=")
            sb.append(current.javaClass.simpleName)
            safeMessage(current.message)?.let { sb.append(": ").append(it) }
            current = current.cause
            depth++
        }
        return sb.toString()
    }

    /** A bounded, control-character-safe snapshot of the top stack method frames. */
    fun stackTrace(t: Throwable?): String {
        if (t == null) return "<none>"
        return t.stackTrace.take(MAX_STACK_FRAMES)
            .joinToString(" | ") { escapeControls("${it.className}.${it.methodName}") }
    }

    fun resultLabel(result: CatalogResult<*>): String = when (result) {
        is CatalogResult.Success -> "success"
        is CatalogResult.Failure -> "failure:${result.error.javaClass.simpleName}"
    }

    fun errorLabel(error: CatalogError): String =
        "${error.javaClass.simpleName}:${error.kind()}"

    /**
     * Known-safe canonical exception messages: fixed strings produced by the
     * JVM/OkHttp with no untrusted, variable, or provider-derived content. Any
     * message not in this set is treated as untrusted and redacted.
     */
    private val SAFE_THROWABLE_MESSAGES: Set<String> = setOf(
        "timeout",
        "socket closed",
        "socket is closed",
        "connection refused",
        "connection reset",
        "connection reset by peer",
        "broken pipe",
        "network is unreachable",
        "no route to host",
    )

    /**
     * Returns the message when it is known-safe, `<redacted>` for any other
     * non-blank message, and `null` for a blank one. The allow-list is the only
     * guard for exception messages: pattern redaction cannot prove a message
     * safe, so arbitrary payloads, JSON fragments, URLs, and paths are dropped.
     */
    private fun safeMessage(message: String?): String? {
        val trimmed = message?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (trimmed.lowercase() in SAFE_THROWABLE_MESSAGES) {
            escapeControls(trimmed)
        } else {
            "<redacted>"
        }
    }

    private fun escapeControls(s: String): String =
        if (s.any { it.isISOControl() }) {
            s.map { if (it.isISOControl()) '?' else it }.joinToString("")
        } else s

    /**
     * Pattern-based redaction for trusted, internally generated free-form
     * values (e.g. [UrlPolicy] rejection reasons). Exception *messages* do not
     * go through this path: [describeThrowable] allow-lists only known-safe
     * canonical values and replaces everything else, because pattern matching
     * cannot reliably distinguish secrets from arbitrary provider payloads or
     * local paths.
     */
    private fun redact(raw: String): String {
        var s = raw
        // URL userinfo: scheme://user:pass@host -> scheme://<redacted>@host
        s = s.replace(Regex("""(?i)([a-z][a-z0-9+.-]*://)[^/@\s]*@"""), "$1<redacted>@")
        // Query parameters: ?k=v / &k=v -> ?k=<redacted>
        s = s.replace(Regex("""([?&][A-Za-z0-9._~%-]+=)[^&\s]*"""), "$1<redacted>")
        // Bearer / Basic auth tokens.
        s = s.replace(Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/\-]+=*"""), "$1 <redacted>")
        // Secret assignments: password=…, token: …, api_key=…, etc.
        s = s.replace(
            Regex("""(?i)\b(password|passwd|pwd|secret|token|api[_-]?key|apikey|authorization|auth|cookie|session|credential)\b(\s*[:=]\s*)\S+"""),
            "$1$2<redacted>",
        )
        // JSON string values (provider payload fragments): "key":"value" -> "key":"<redacted>"
        s = s.replace(Regex("(\"[^\"]*\")\\s*:\\s*\"[^\"]*\""), "$1:\"<redacted>\"")
        return s
    }
}
