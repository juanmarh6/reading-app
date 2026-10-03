package com.example.readingapp.data.catalog

/**
 * Typed outcomes for every catalog operation. Unsupported behavior is reported
 * as [CatalogError.Unsupported] rather than assumed or silently skipped, so the
 * UI can render a concrete, honest message instead of a crash.
 */
sealed class CatalogResult<out T> {
    data class Success<T>(val value: T) : CatalogResult<T>()
    data class Failure(val error: CatalogError) : CatalogResult<Nothing>()
}

sealed class CatalogError {
    /** The requested operation is not advertised by the source's capabilities. */
    data class Unsupported(val operation: String, val sourceId: CatalogSourceId) : CatalogError()

    /** A URL or redirect hop violated the transport URL/redirect policy. */
    data class PolicyViolation(val url: String) : CatalogError()

    /** A network-level failure: timeout, connection refused, redirect limit. */
    data class Network(val message: String) : CatalogError()

    /** A non-success HTTP status. */
    data class Http(val status: Int, val message: String) : CatalogError()

    /** The response body could not be parsed into normalized models. */
    data class Parse(val message: String) : CatalogError()

    /** The response exceeded the configured size bound. */
    data class SizeExceeded(val limitBytes: Long) : CatalogError()

    /** The requested file is not eligible for acquisition (format or rights). */
    data class NotEligible(val reason: String) : CatalogError()

    /** An I/O failure while writing or finalizing the temporary download file. */
    data class Io(val message: String) : CatalogError()

    /** The operation was cancelled by the caller. */
    object Cancelled : CatalogError()
}
