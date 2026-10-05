package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogDebugTest {

    @Test fun queryIsBoundedAndControlEscaped() {
        assertEquals("ali?ce", CatalogDebug.sanitizeQuery("ali\nce"))
        assertEquals("a?b?c", CatalogDebug.sanitizeQuery("a\tb\rc"))
        val long = "x".repeat(CatalogDebug.MAX_QUERY_LENGTH + 50)
        assertEquals(CatalogDebug.MAX_QUERY_LENGTH, CatalogDebug.sanitizeQuery(long).length)
    }

    @Test fun urlDropsCredentialsQueryAndFragment() {
        assertEquals(
            "https://gutendex.com/books",
            CatalogDebug.sanitizeUrl("https://user:pass@gutendex.com/books?search=dracula#frag"),
        )
        assertEquals("https://gutendex.com:443/books", CatalogDebug.sanitizeUrl("https://gutendex.com:443/books"))
        assertEquals("<malformed>", CatalogDebug.sanitizeUrl("not a url"))
        assertEquals("<empty>", CatalogDebug.sanitizeUrl(""))
        assertEquals("<empty>", CatalogDebug.sanitizeUrl(null))
    }

    @Test fun messageIsBounded() {
        assertEquals(3, CatalogDebug.sanitizeMessage("a\nb").length)
        assertTrue(CatalogDebug.sanitizeMessage("x".repeat(10_000)).length <= CatalogDebug.MAX_MESSAGE_LENGTH)
    }

    @Test fun messageRedactsUrlCredentials() {
        val sanitized = CatalogDebug.sanitizeMessage("https://user:pass@gutendex.com/books")
        assertFalse(sanitized.contains("user"))
        assertFalse(sanitized.contains("pass"))
        assertTrue(sanitized.contains("gutendex.com/books"))
    }

    @Test fun messageRedactsQueryParameters() {
        val sanitized = CatalogDebug.sanitizeMessage("https://gutendex.com/books?token=abc123&q=dracula")
        assertFalse(sanitized.contains("abc123"))
        assertFalse(sanitized.contains("dracula"))
    }

    @Test fun messageRedactsSecretAssignments() {
        val sanitized = CatalogDebug.sanitizeMessage("password=hunter2 api_key=secret123 token=abc")
        assertFalse(sanitized.contains("hunter2"))
        assertFalse(sanitized.contains("secret123"))
        assertFalse(sanitized.contains("token=abc"))
        assertTrue(sanitized.contains("password=<redacted>"))
    }

    @Test fun messageRedactsBearerToken() {
        val sanitized = CatalogDebug.sanitizeMessage("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.signature")
        assertFalse(sanitized.contains("eyJhbGciOiJIUzI1NiJ9"))
    }

    @Test fun messageRedactsProviderPayloadFragments() {
        val sanitized = CatalogDebug.sanitizeMessage("""{"detail":"unavailable"}""")
        assertFalse(sanitized.contains("unavailable"))
        assertTrue(sanitized.contains("detail"))
    }

    @Test fun describeThrowableRedactsSecretsInCauseChain() {
        val cause = RuntimeException("token=leak-me-123")
        val outer = IllegalStateException("https://u:p@gutendex.com/x?k=v", cause)
        val description = CatalogDebug.describeThrowable(outer)
        assertFalse(description.contains("leak-me-123"))
        assertFalse(description.contains("k=v"))
        assertFalse(description.contains("u:p@"))
        // Useful class names and cause structure survive redaction.
        assertTrue(description.startsWith("IllegalStateException"))
        assertTrue(description.contains("cause=RuntimeException"))
    }

    @Test fun eventJoinsAndEscapesControls() {
        assertEquals("a=1 b=2", CatalogDebug.event("a" to 1, "b" to 2))
        assertEquals("q=x?y", CatalogDebug.event("q" to "x\ny"))
    }

    @Test fun describeThrowableIncludesCauseChain() {
        val cause = RuntimeException("root")
        val outer = IllegalStateException("outer", cause)
        val description = CatalogDebug.describeThrowable(outer)
        assertTrue(description.startsWith("IllegalStateException: <redacted>"))
        assertTrue(description.contains("cause=RuntimeException: <redacted>"))
    }

    @Test fun describeThrowableKeepsSafeTimeoutMessage() {
        assertEquals(
            "SocketTimeoutException: timeout",
            CatalogDebug.describeThrowable(java.net.SocketTimeoutException("timeout")),
        )
    }

    @Test fun describeThrowableRedactsArbitraryMalformedJson() {
        // A truncated/malformed payload whose fragments do not match the
        // `"key":"value"` redaction pattern and would leak under pattern rules.
        val payload = """{"detail":"unavailable"}{"broken""},{"access_token":"abc123","id_rsa":"/home/u/.ssh/id_rsa"}"""
        val description = CatalogDebug.describeThrowable(RuntimeException(payload))
        assertEquals("RuntimeException: <redacted>", description)
        assertFalse(description.contains("unavailable"))
        assertFalse(description.contains("broken"))
        assertFalse(description.contains("abc123"))
        assertFalse(description.contains("id_rsa"))
        assertFalse(description.contains("/home/u"))
    }

    @Test fun describeThrowableRedactsUnixAndWindowsPaths() {
        val unix = CatalogDebug.describeThrowable(RuntimeException("failed to open /home/juanma/.config/secret.txt"))
        val windows = CatalogDebug.describeThrowable(RuntimeException("failed to open C:\\Users\\juanma\\AppData\\secret.txt"))
        assertEquals("RuntimeException: <redacted>", unix)
        assertEquals("RuntimeException: <redacted>", windows)
        assertFalse(unix.contains("/home/juanma"))
        assertFalse(unix.contains(".config"))
        assertFalse(windows.contains("C:\\Users"))
        assertFalse(windows.contains("AppData"))
    }

    @Test fun describeThrowableRedactsCredentialsAndQuerySecret() {
        val description = CatalogDebug.describeThrowable(
            RuntimeException("GET https://user:pass@gutendex.com/books?token=abc123&q=dracula failed"),
        )
        assertEquals("RuntimeException: <redacted>", description)
        assertFalse(description.contains("user"))
        assertFalse(description.contains("pass"))
        assertFalse(description.contains("abc123"))
        assertFalse(description.contains("dracula"))
    }

    @Test fun stackTraceIsBoundedAndSafe() {
        val frames = CatalogDebug.stackTrace(RuntimeException("boom"))
        assertFalse(frames.contains("\n"))
        // Messages never appear; frames are class.method only (no file/line).
        assertFalse(frames.contains("boom"))
        assertFalse(frames.contains("("))
        assertFalse(frames.contains(")"))
        assertTrue(frames.contains("CatalogDebugTest"))
    }

    @Test fun newRequestIdIsUnique() {
        assertTrue(CatalogDebug.newRequestId() != CatalogDebug.newRequestId())
    }

    @Test fun errorClassificationCoversEveryKind() {
        val source = CatalogSourceId("gutendex")
        assertEquals(CatalogErrorKind.NO_CONNECTION, CatalogError.Network("refused", NetworkFailure.CONNECTION).kind())
        assertEquals(CatalogErrorKind.TIMEOUT, CatalogError.Network("timeout", NetworkFailure.TIMEOUT).kind())
        assertEquals(CatalogErrorKind.PROVIDER, CatalogError.Network("redirect", NetworkFailure.REDIRECT).kind())
        assertEquals(CatalogErrorKind.UNKNOWN, CatalogError.Network("other", NetworkFailure.OTHER).kind())
        assertEquals(CatalogErrorKind.HTTP, CatalogError.Http(500, 0).kind())
        assertEquals(CatalogErrorKind.RATE_LIMIT, CatalogError.Http(429, 0).kind())
        assertEquals(CatalogErrorKind.PARSE, CatalogError.Parse("").kind())
        assertEquals(CatalogErrorKind.PARSE, CatalogError.SizeExceeded(1).kind())
        assertEquals(CatalogErrorKind.PROVIDER, CatalogError.PolicyViolation("").kind())
        assertEquals(CatalogErrorKind.PROVIDER, CatalogError.Unsupported("search", source).kind())
        assertEquals(CatalogErrorKind.PROVIDER, CatalogError.NotEligible("").kind())
        assertEquals(CatalogErrorKind.PROVIDER, CatalogError.UnresolvedLocation("loc").kind())
        assertEquals(CatalogErrorKind.PROVIDER, CatalogError.UnresolvedPage("tok").kind())
        assertEquals(CatalogErrorKind.UNKNOWN, CatalogError.Io("").kind())
        assertEquals(CatalogErrorKind.CANCELLED, CatalogError.Cancelled.kind())
    }

    @Test fun classifyNetworkFailureDistinguishesTimeoutFromConnection() {
        assertEquals(NetworkFailure.TIMEOUT, classifyNetworkFailure(java.net.SocketTimeoutException("t")))
        assertEquals(NetworkFailure.CONNECTION, classifyNetworkFailure(java.net.ConnectException("c")))
        assertEquals(NetworkFailure.CONNECTION, classifyNetworkFailure(java.net.UnknownHostException("h")))
        assertEquals(NetworkFailure.CONNECTION, classifyNetworkFailure(java.net.NoRouteToHostException("n")))
        assertEquals(NetworkFailure.OTHER, classifyNetworkFailure(java.io.IOException("io")))
    }
}
