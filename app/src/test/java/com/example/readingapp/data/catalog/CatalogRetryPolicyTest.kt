package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogRetryPolicyTest {

    private val retrying = CatalogRetryPolicy(maxAttempts = 2, backoffMs = 100)

    @Test fun timeoutIsRetryable() {
        assertTrue(retrying.shouldRetry(CatalogError.Network("timeout", NetworkFailure.TIMEOUT)))
    }

    @Test fun timeoutNotRetryableWhenRetriesDisabled() {
        assertFalse(CatalogRetryPolicy(maxAttempts = 1).shouldRetry(CatalogError.Network("timeout", NetworkFailure.TIMEOUT)))
    }

    @Test fun nonTimeoutNetworkFailureIsNotRetryable() {
        assertFalse(retrying.shouldRetry(CatalogError.Network("refused", NetworkFailure.CONNECTION)))
        assertFalse(retrying.shouldRetry(CatalogError.Network("redirect", NetworkFailure.REDIRECT)))
        assertFalse(retrying.shouldRetry(CatalogError.Network("other", NetworkFailure.OTHER)))
    }

    @Test fun parsePolicyHttpSizeAndProviderErrorsAreNotRetryable() {
        assertFalse(retrying.shouldRetry(CatalogError.Parse("bad")))
        assertFalse(retrying.shouldRetry(CatalogError.PolicyViolation("https://evil.example.com")))
        assertFalse(retrying.shouldRetry(CatalogError.Http(429, 12)))
        assertFalse(retrying.shouldRetry(CatalogError.Http(500, 4)))
        assertFalse(retrying.shouldRetry(CatalogError.SizeExceeded(1)))
        assertFalse(retrying.shouldRetry(CatalogError.UnresolvedLocation("loc")))
        assertFalse(retrying.shouldRetry(CatalogError.UnresolvedPage("tok")))
        assertFalse(retrying.shouldRetry(CatalogError.NotEligible("rights")))
        assertFalse(retrying.shouldRetry(CatalogError.Io("write failed")))
        assertFalse(retrying.shouldRetry(CatalogError.Unsupported("search", CatalogSourceId.LIBGEN)))
    }

    @Test fun cancellationIsNeverRetryable() {
        assertFalse(retrying.shouldRetry(CatalogError.Cancelled))
    }

    @Test fun maxAttemptsIsBoundedToAtMostTwo() {
        assertThrows(IllegalArgumentException::class.java) { CatalogRetryPolicy(maxAttempts = 3) }
        assertThrows(IllegalArgumentException::class.java) { CatalogRetryPolicy(maxAttempts = 0) }
    }

    @Test fun negativeBackoffIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { CatalogRetryPolicy(backoffMs = -1) }
    }

    @Test fun libgenProductionNetworkConfigKeepsStrictPolicy() {
        val config = LibgenCatalog.networkConfig()
        assertEquals(8_000, config.connectTimeoutMs)
        assertEquals(25_000, config.readTimeoutMs)
        assertEquals(1, config.retryPolicy.maxAttempts)
        assertNull(config.urlPolicy.reject("https://libgen.vg/index.php?req=dracula"))
        assertNull(config.urlPolicy.reject("https://cdn5.booksdl.lc/get.php?md5=abc&key=123"))
    }
}
