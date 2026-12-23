package com.example.readingapp.data.catalog

import okhttp3.Dns

/**
 * Bounded retry policy for idempotent catalog GETs.
 *
 * The retry predicate is [NetworkFailure.TIMEOUT] on idempotent GETs (currently
 * classified from `SocketTimeoutException`); the observed occurrence was a
 * response-header timeout. This policy does not claim other timeout phases were
 * observed.
 * Cancellation, parsing, policy violations, HTTP statuses, and downloads are
 * never retried. [maxAttempts] is bounded to at most two so there can never be
 * more than one automatic retry; [backoffMs] is a short, cancellable delay.
 */
data class CatalogRetryPolicy(
    val maxAttempts: Int = 2,
    val backoffMs: Long = 300,
) {
    init {
        require(maxAttempts in 1..2) { "maxAttempts must be 1 or 2 (at most one retry)" }
        require(backoffMs >= 0) { "backoffMs must be non-negative" }
    }

    /** True when a failure is eligible for one more attempt under this policy. */
    fun shouldRetry(error: CatalogError): Boolean =
        maxAttempts > 1 && error is CatalogError.Network && error.failure == NetworkFailure.TIMEOUT
}

/**
 * Per-provider network configuration, injected into each adapter's transport.
 *
 * This is the single extension point for a future provider that needs distinct
 * timeouts, headers, User-Agent, redirect/origin policy, or a different retry
 * strategy: an adapter supplies its own [CatalogNetworkConfig] and the shared
 * transport honors it without any UI/domain/library change.
 *
 * - [connectTimeoutMs]/[readTimeoutMs]: connect/read timeouts (10s/20s defaults,
 *   unchanged from the pre-existing production behavior).
 * - [headers]: extra request headers; User-Agent and Accept are reserved and
 *   applied after [headers], so they cannot be silently overridden.
 * - [urlPolicy]: scheme/host/port allow-list and redirect cap (see [UrlPolicy]).
 * - [retryPolicy]: bounded, evidence-authorized retry for timeout-only GETs.
 */
data class CatalogNetworkConfig(
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 20_000,
    val userAgent: String = "ReadingApp/1.0",
    val headers: Map<String, String> = emptyMap(),
    val urlPolicy: UrlPolicy = UrlPolicy(),
    val retryPolicy: CatalogRetryPolicy = CatalogRetryPolicy(),
    val acceptHeader: String = DEFAULT_ACCEPT_HEADER,
    val dns: Dns = CatalogDohDns.global,
) {
    companion object {
        const val DEFAULT_ACCEPT_HEADER = "application/json, application/epub+zip, image/*, */*"
    }
}
