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

/** Transport-level failure categories used to classify a [CatalogError.Network]. */
enum class NetworkFailure { CONNECTION, TIMEOUT, REDIRECT, OTHER }

/**
 * UI-facing classification of a [CatalogError]. The original typed error is
 * retained; this enum only selects which localized message the UI renders. It
 * is derived via [CatalogError.kind] without discarding the underlying cause.
 */
enum class CatalogErrorKind {
    NO_CONNECTION,
    TIMEOUT,
    HTTP,
    SERVER_BUSY,
    RATE_LIMIT,
    PARSE,
    PROVIDER,
    CANCELLED,
    UNKNOWN,
}

sealed class CatalogError {
    /** The requested operation is not advertised by the source's capabilities. */
    data class Unsupported(val operation: String, val sourceId: CatalogSourceId) : CatalogError()

    /**
     * The selected search field is not advertised by the source's
     * [CatalogSearchCapabilities]. The requested field is preserved so the UI can
     * report exactly which criterion is unsupported; it is never rewritten to
     * [CatalogSearchField.ALL] or combined semantics.
     */
    data class UnsupportedField(val field: CatalogSearchField, val sourceId: CatalogSourceId) : CatalogError()

    /** A URL or redirect hop violated the transport URL/redirect policy. */
    data class PolicyViolation(val url: String) : CatalogError()

    /** A network-level failure: timeout, connection refused, redirect limit. */
    data class Network(val message: String, val failure: NetworkFailure = NetworkFailure.OTHER) : CatalogError()

    /**
     * A non-success HTTP status. [bodyBytes] is the bounded byte count drained
     * from the error body; the body text itself is never retained or logged.
     */
    data class Http(val status: Int, val bodyBytes: Int) : CatalogError()

    /** The response body could not be parsed into normalized models. */
    data class Parse(val message: String) : CatalogError()

    /** The response exceeded the configured size bound. */
    data class SizeExceeded(val limitBytes: Long) : CatalogError()

    /** The requested file is not eligible for acquisition (format or rights). */
    data class NotEligible(val reason: String) : CatalogError()

    /** An opaque location reference the owning adapter could not resolve to a provider resource. */
    data class UnresolvedLocation(val locationId: String) : CatalogError()

    /** An opaque page-continuation reference the owning adapter could not resolve to a provider URL. */
    data class UnresolvedPage(val token: String) : CatalogError()

    /** An I/O failure while writing or finalizing the temporary download file. */
    data class Io(val message: String) : CatalogError()

    /** The operation was cancelled by the caller. */
    object Cancelled : CatalogError()
}

/**
 * Classifies an error for UI rendering without discarding its typed cause.
 * Cancellation is a distinct category so it is never rendered as a generic error.
 */
fun CatalogError.kind(): CatalogErrorKind = when (this) {
    is CatalogError.Unsupported -> CatalogErrorKind.PROVIDER
    is CatalogError.UnsupportedField -> CatalogErrorKind.PROVIDER
    is CatalogError.PolicyViolation -> CatalogErrorKind.PROVIDER
    is CatalogError.Network -> when (failure) {
        NetworkFailure.CONNECTION -> CatalogErrorKind.NO_CONNECTION
        NetworkFailure.TIMEOUT -> CatalogErrorKind.TIMEOUT
        NetworkFailure.REDIRECT -> CatalogErrorKind.PROVIDER
        NetworkFailure.OTHER -> CatalogErrorKind.UNKNOWN
    }
    is CatalogError.Http -> when (status) {
        429 -> CatalogErrorKind.RATE_LIMIT
        502, 503, 504 -> CatalogErrorKind.SERVER_BUSY
        else -> CatalogErrorKind.HTTP
    }
    is CatalogError.Parse -> CatalogErrorKind.PARSE
    is CatalogError.SizeExceeded -> CatalogErrorKind.PARSE
    is CatalogError.NotEligible -> CatalogErrorKind.PROVIDER
    is CatalogError.UnresolvedLocation -> CatalogErrorKind.PROVIDER
    is CatalogError.UnresolvedPage -> CatalogErrorKind.PROVIDER
    is CatalogError.Io -> CatalogErrorKind.UNKNOWN
    CatalogError.Cancelled -> CatalogErrorKind.CANCELLED
}
