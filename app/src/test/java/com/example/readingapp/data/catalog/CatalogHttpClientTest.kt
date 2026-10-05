package com.example.readingapp.data.catalog

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest

private typealias RespondFn = (Int, ByteArray, List<Pair<String, String>>) -> Unit

/**
 * Transport tests driven by a minimal multi-connection HTTP server built on
 * [ServerSocket] (java.base only, so it runs on the Android unit-test JVM where
 * com.sun.net.httpserver is unavailable).
 */
class CatalogHttpClientTest {
    private val client = CatalogHttpClient(
        config = CatalogNetworkConfig(urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1"))),
    )

    private fun retryClient(sink: CatalogDebug.Sink, readTimeoutMs: Int = 200) = CatalogHttpClient(
        config = CatalogNetworkConfig(
            urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1")),
            readTimeoutMs = readTimeoutMs,
            retryPolicy = CatalogRetryPolicy(maxAttempts = 2, backoffMs = 0),
        ),
        debug = sink,
    )

    private fun allQuery(text: String) = CatalogSearchQuery(CatalogSearchField.ALL, text, CatalogSearchValue.Text(text))
    private fun languageQuery(code: String) = CatalogSearchQuery(CatalogSearchField.LANGUAGE, code, CatalogSearchValue.Language(code))
    private fun titleQuery(text: String) = CatalogSearchQuery(CatalogSearchField.TITLE, text, CatalogSearchValue.Text(text))
    private fun authorQuery(text: String) = CatalogSearchQuery(CatalogSearchField.AUTHOR, text, CatalogSearchValue.Text(text))
    private fun isbnQuery(canonical: String) = CatalogSearchQuery(CatalogSearchField.ISBN, canonical, CatalogSearchValue.Isbn(canonical))
    private fun yearQuery(year: String) = CatalogSearchQuery(CatalogSearchField.YEAR, year, CatalogSearchValue.Year(year.toInt()))

    @Test fun oversizedBodyFailsWithSizeExceeded() {
        withServer { request, respond ->
            respond(200, ByteArray(10_000) { 'a'.code.toByte() }, emptyList())
        }.use { server ->
            runBlocking {
                val result = client.get("http://127.0.0.1:${server.port}/big", maxBytes = 100, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                assertEquals(CatalogError.SizeExceeded(100), (result as CatalogResult.Failure).error)
            }
        }
    }

    @Test fun redirectToDisallowedHostFailsWithPolicyViolation() {
        withServer { request, respond ->
            respond(302, ByteArray(0), listOf("Location" to "https://evil.example.com/x"))
        }.use { server ->
            runBlocking {
                val result = client.get("http://127.0.0.1:${server.port}/redirect", maxBytes = 1000, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                assertTrue((result as CatalogResult.Failure).error is CatalogError.PolicyViolation)
            }
        }
    }

    @Test fun nonRedirectDisallowedUrlFailsWithPolicyViolation() {
        runBlocking {
            val result = client.get("http://127.0.0.2/x", maxBytes = 1000, requestId = "r1")
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.PolicyViolation)
        }
    }

    @Test fun paginationContinuationUrlIsValidatedAgainstPolicy() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withServer { request, respond ->
                respond(200, """{"count":1,"next":"http://evil.example.com/books?page=2","results":[{"id":1,"title":"A","formats":{}}]}""".toByteArray(), emptyList())
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val first = catalog.search(allQuery("x"), null, requestId = "r1")
                    assertTrue(first is CatalogResult.Success)
                    val page = (first as CatalogResult.Success).value.nextPage
                    assertNotNull(page)
                    val result = catalog.search(allQuery("x"), page, requestId = "r2")
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.PolicyViolation)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun opaquePageTokenFetchesNextPage() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(2) { port, index, socket, respond ->
                if (index == 0) {
                    respond(200, """{"count":2,"next":"http://127.0.0.1:$port/books?page=2","results":[{"id":1,"title":"A","formats":{}}]}""".toByteArray(), emptyList())
                } else {
                    respond(200, """{"count":2,"results":[{"id":2,"title":"B","formats":{}}]}""".toByteArray(), emptyList())
                }
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val first = catalog.search(allQuery("x"), null, requestId = "r1")
                    assertTrue(first is CatalogResult.Success)
                    val page = (first as CatalogResult.Success).value.nextPage
                    assertNotNull(page)
                    assertTrue(!page!!.token.startsWith("http"))
                    val second = catalog.search(allQuery("x"), page, requestId = "r2")
                    assertTrue(second is CatalogResult.Success)
                    assertEquals(listOf("B"), (second as CatalogResult.Success).value.works.map { it.title })
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun unknownPageTokenFailsAsUnresolvedPage() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            val catalog = GutendexCatalog(client, dir)
            runBlocking {
                val result = catalog.search(allQuery("x"), CatalogPage("bogus-token"), requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                assertTrue((result as CatalogResult.Failure).error is CatalogError.UnresolvedPage)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun errorBodyReadIsBoundedAndTextNeverRetained() {
        withServer { request, respond ->
            respond(500, ByteArray(8 * 1024) { 'x'.code.toByte() }, emptyList())
        }.use { server ->
            runBlocking {
                val result = client.get("http://127.0.0.1:${server.port}/err", maxBytes = 1000, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                val error = (result as CatalogResult.Failure).error
                assertTrue(error is CatalogError.Http)
                assertEquals(500, (error as CatalogError.Http).status)
                assertEquals(
                    "error body should be read exactly up to the cap, got ${error.bodyBytes}",
                    CatalogHttpClient.MAX_ERROR_BODY_BYTES,
                    error.bodyBytes,
                )
            }
        }
    }

    @Test fun rateLimitStatusClassifiesAsRateLimit() {
        withServer { request, respond -> respond(429, ByteArray(0), emptyList()) }.use { server ->
            runBlocking {
                val result = client.get("http://127.0.0.1:${server.port}/rl", maxBytes = 1000, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                val error = (result as CatalogResult.Failure).error
                assertEquals(429, (error as CatalogError.Http).status)
                assertEquals(CatalogErrorKind.RATE_LIMIT, error.kind())
            }
        }
    }

    @Test fun resolveThenAcquireDownloadsOpaqueLocation() {
        withConnections(2) { port, index, socket, respond ->
            if (index == 0) {
                respond(200, """{"id":345,"title":"T","copyright":false,"formats":{"application/epub+zip":"http://127.0.0.1:$port/345.epub"}}""".toByteArray(), emptyList())
            } else {
                respond(200, "hello".toByteArray(), emptyList())
            }
        }.use { server ->
            runBlocking {
                val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
                try {
                    val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                    val resolved = catalog.resolveWork("345", "r1")
                    assertTrue(resolved is CatalogResult.Success)
                    val edition = (resolved as CatalogResult.Success).value.editions.single()
                    val location = edition.importableLocations().single()
                    val result = catalog.acquire(location) { _, _ -> }
                    assertTrue(result is CatalogResult.Success)
                    assertEquals(5L, (result as CatalogResult.Success).value.bytes)
                } finally {
                    dir.deleteRecursively()
                }
            }
        }
    }

    @Test fun failedAcquireRemovesTemporaryFile() {
        withConnections(2) { port, index, socket, respond ->
            if (index == 0) {
                respond(200, """{"id":1,"title":"T","copyright":false,"formats":{"application/epub+zip":"http://127.0.0.1:$port/missing.epub"}}""".toByteArray(), emptyList())
            } else {
                respond(404, ByteArray(0), emptyList())
            }
        }.use { server ->
            runBlocking {
                val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
                try {
                    val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                    val location = (catalog.resolveWork("1", "r1") as CatalogResult.Success).value.editions.single().importableLocations().single()
                    val result = catalog.acquire(location) { _, _ -> }
                    assertTrue(result is CatalogResult.Failure)
                    assertEquals(0, dir.listFiles()?.size ?: 0)
                } finally {
                    dir.deleteRecursively()
                }
            }
        }
    }

    @Test fun acquireUnknownLocationFailsAsUnresolvedLocation() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            val catalog = GutendexCatalog(client, dir)
            runBlocking {
                val result = catalog.acquire(CatalogLocation("does-not-exist")) { _, _ -> }
                assertTrue(result is CatalogResult.Failure)
                assertTrue((result as CatalogResult.Failure).error is CatalogError.UnresolvedLocation)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun downloadVerifiesSha256() {
        withServer { request, respond -> respond(200, "hello".toByteArray(), emptyList()) }.use { server ->
            runBlocking {
                val target = File.createTempFile("catalog", ".part")
                val result = client.download("http://127.0.0.1:${server.port}/file", target, maxBytes = 1000, expectedSha256 = sha256("hello"))
                assertTrue(result is CatalogResult.Success)
                assertEquals(5L, (result as CatalogResult.Success).value.bytes)
                target.delete()
            }
        }
    }

    @Test fun hashMismatchFails() {
        withServer { request, respond -> respond(200, "hello".toByteArray(), emptyList()) }.use { server ->
            runBlocking {
                val target = File.createTempFile("catalog2", ".part")
                val result = client.download("http://127.0.0.1:${server.port}/file2", target, maxBytes = 1000, expectedSha256 = sha256("different"))
                assertTrue(result is CatalogResult.Failure)
                target.delete()
            }
        }
    }

    @Test fun cancelledDownloadRemovesTemporaryFile() {
        withConnections(2) { port, index, socket, respond ->
            if (index == 0) {
                respond(200, """{"id":345,"title":"T","copyright":false,"formats":{"application/epub+zip":"http://127.0.0.1:$port/slow"}}""".toByteArray(), emptyList())
            } else {
                val out = socket.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                val chunk = ByteArray(1024)
                try {
                    while (true) {
                        out.write(chunk)
                        out.flush()
                        Thread.sleep(10)
                    }
                } catch (_: Exception) {
                    // client disconnected
                }
            }
        }.use { server ->
            runBlocking {
                val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
                try {
                    val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                    val location = (catalog.resolveWork("345", "r1") as CatalogResult.Success).value.editions.single().importableLocations().single()
                    val job = launch(Dispatchers.IO) {
                        catalog.acquire(location) { _, _ -> }
                    }
                    delay(300)
                    job.cancel()
                    job.join()
                    assertEquals(0, dir.listFiles()?.size ?: 0)
                } finally {
                    dir.deleteRecursively()
                }
            }
        }
    }

    @Test fun timeoutRetrySucceedsOnSecondAttempt() {
        val sink = RecordingSink()
        val logging = retryClient(sink)
        withConnections(2) { port, index, socket, respond ->
            if (index == 0) Thread.sleep(600) else respond(200, """{"ok":true}""".toByteArray(), emptyList())
        }.use { server ->
            runBlocking {
                val result = logging.get("http://127.0.0.1:${server.port}/books", maxBytes = 1000, requestId = "r1")
                assertTrue(result is CatalogResult.Success)
            }
            val joined = sink.events.joinToString("\n")
            assertTrue(joined.contains("phase=http_retry"))
            assertTrue(joined.contains("attempt=1"))
            assertTrue(joined.contains("phase=http_done"))
            assertTrue(joined.contains("attempt=2"))
            assertTrue(joined.contains("status=200"))
        }
    }

    @Test fun timeoutRetryExhaustedReturnsTimeoutFailure() {
        val sink = RecordingSink()
        val logging = retryClient(sink)
        withConnections(2) { port, index, socket, respond -> Thread.sleep(600) }.use { server ->
            runBlocking {
                val result = logging.get("http://127.0.0.1:${server.port}/books", maxBytes = 1000, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                val error = (result as CatalogResult.Failure).error
                assertTrue(error is CatalogError.Network)
                assertEquals(NetworkFailure.TIMEOUT, (error as CatalogError.Network).failure)
            }
            val joined = sink.events.joinToString("\n")
            assertTrue(joined.contains("phase=http_retry"))
            assertTrue(joined.contains("attempt=2"))
        }
    }

    @Test fun httpStatusIsNeverRetried() {
        val sink = RecordingSink()
        val logging = retryClient(sink)
        withServer { request, respond -> respond(500, "boom".toByteArray(), emptyList()) }.use { server ->
            runBlocking {
                val result = logging.get("http://127.0.0.1:${server.port}/err", maxBytes = 1000, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                assertTrue((result as CatalogResult.Failure).error is CatalogError.Http)
            }
            val joined = sink.events.joinToString("\n")
            assertFalse("HTTP status must not be retried", joined.contains("phase=http_retry"))
        }
    }

    @Test fun policyViolationIsNeverRetried() {
        val sink = RecordingSink()
        val logging = retryClient(sink)
        runBlocking {
            val result = logging.get("http://127.0.0.2/x", maxBytes = 1000, requestId = "r1")
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.PolicyViolation)
        }
        assertFalse("policy violation must not be retried", sink.events.joinToString("\n").contains("phase=http_retry"))
    }

    @Test fun cancelledGetNeverRetriesAndThrowsCancellation() {
        val sink = RecordingSink()
        withServer { request, respond -> Thread.sleep(1000) }.use { server ->
            runBlocking {
                val job = launch(Dispatchers.IO) {
                    retryClient(sink).get("http://127.0.0.1:${server.port}/slow", maxBytes = 1000, requestId = "r1")
                }
                delay(100)
                job.cancelAndJoin()
                assertTrue(job.isCancelled)
            }
        }
        // Cancellation must be rethrown, never retried.
        assertFalse("cancellation must never emit a retry event", sink.events.joinToString("\n").contains("phase=http_retry"))
    }

    @Test fun crossQueryContinuationRejectedBeforeConnection() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(1) { port, index, socket, respond ->
                respond(200, """{"count":2,"next":"http://127.0.0.1:$port/books?page=2","results":[{"id":1,"title":"A","formats":{}}]}""".toByteArray(), emptyList())
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val first = catalog.search(allQuery("alice"), null, requestId = "r1")
                    assertTrue(first is CatalogResult.Success)
                    val token = (first as CatalogResult.Success).value.nextPage!!.token
                    // Reusing the token under a different query must be rejected before any transport.
                    val result = catalog.search(allQuery("dracula"), CatalogPage(token), requestId = "r2")
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.UnresolvedPage)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun acquireCopyrightedLocationReturnsNotEligibleWithoutNetworkOrFile() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(1) { port, index, socket, respond ->
                respond(200, """{"id":1,"title":"T","copyright":true,"formats":{"application/epub+zip":"http://127.0.0.1:$port/1.epub"}}""".toByteArray(), emptyList())
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val resolved = catalog.resolveWork("1", "r1")
                    assertTrue(resolved is CatalogResult.Success)
                    val edition = (resolved as CatalogResult.Success).value.editions.single()
                    val location = edition.files.first { it.mediaType == CatalogFormats.EPUB }.locations.single()
                    val result = catalog.acquire(location) { _, _ -> }
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.NotEligible)
                    assertEquals("no temp file may be created", 0, dir.listFiles()?.size ?: 0)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun acquireUnknownRightsLocationReturnsNotEligibleWithoutNetworkOrFile() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(1) { port, index, socket, respond ->
                respond(200, """{"id":2,"title":"T","formats":{"application/epub+zip":"http://127.0.0.1:$port/2.epub"}}""".toByteArray(), emptyList())
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val resolved = catalog.resolveWork("2", "r1")
                    assertTrue(resolved is CatalogResult.Success)
                    val edition = (resolved as CatalogResult.Success).value.editions.single()
                    val location = edition.files.first { it.mediaType == CatalogFormats.EPUB }.locations.single()
                    val result = catalog.acquire(location) { _, _ -> }
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.NotEligible)
                    assertEquals("no temp file may be created", 0, dir.listFiles()?.size ?: 0)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun sameUrlPublicDomainEditionCannotUpgradeCopyrightedLocation() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(2) { port, index, socket, respond ->
                val shared = "http://127.0.0.1:$port/shared.epub"
                if (index == 0) {
                    respond(200, """{"id":1,"title":"A","copyright":true,"formats":{"application/epub+zip":"$shared"}}""".toByteArray(), emptyList())
                } else {
                    respond(200, """{"id":2,"title":"B","copyright":false,"formats":{"application/epub+zip":"$shared"}}""".toByteArray(), emptyList())
                }
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val restricted = catalog.resolveWork("1", "r1") as CatalogResult.Success
                    val eligible = catalog.resolveWork("2", "r2") as CatalogResult.Success
                    val restrictedLocation = restricted.value.editions.single().files.first { it.mediaType == CatalogFormats.EPUB }.locations.single()
                    val eligibleLocation = eligible.value.editions.single().files.first { it.mediaType == CatalogFormats.EPUB }.locations.single()
                    assertTrue("same URL across editions must not share a location token", restrictedLocation.id != eligibleLocation.id)
                    val result = catalog.acquire(restrictedLocation) { _, _ -> }
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.NotEligible)
                    assertEquals("no temp file may be created", 0, dir.listFiles()?.size ?: 0)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun sameUrlPublicDomainEditionCannotUpgradeUnknownRightsLocation() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(2) { port, index, socket, respond ->
                val shared = "http://127.0.0.1:$port/shared.epub"
                if (index == 0) {
                    respond(200, """{"id":3,"title":"A","formats":{"application/epub+zip":"$shared"}}""".toByteArray(), emptyList())
                } else {
                    respond(200, """{"id":4,"title":"B","copyright":false,"formats":{"application/epub+zip":"$shared"}}""".toByteArray(), emptyList())
                }
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val restricted = catalog.resolveWork("3", "r1") as CatalogResult.Success
                    val eligible = catalog.resolveWork("4", "r2") as CatalogResult.Success
                    val restrictedLocation = restricted.value.editions.single().files.first { it.mediaType == CatalogFormats.EPUB }.locations.single()
                    val eligibleLocation = eligible.value.editions.single().files.first { it.mediaType == CatalogFormats.EPUB }.locations.single()
                    assertTrue("same URL across editions must not share a location token", restrictedLocation.id != eligibleLocation.id)
                    val result = catalog.acquire(restrictedLocation) { _, _ -> }
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.NotEligible)
                    assertEquals("no temp file may be created", 0, dir.listFiles()?.size ?: 0)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun reResolvedEditionCannotRelaxEarlierRestriction() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(2) { port, index, socket, respond ->
                val shared = "http://127.0.0.1:$port/shared.epub"
                if (index == 0) {
                    respond(200, """{"id":9,"title":"T","copyright":true,"formats":{"application/epub+zip":"$shared"}}""".toByteArray(), emptyList())
                } else {
                    respond(200, """{"id":9,"title":"T","copyright":false,"formats":{"application/epub+zip":"$shared"}}""".toByteArray(), emptyList())
                }
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val first = catalog.resolveWork("9", "r1") as CatalogResult.Success
                    val second = catalog.resolveWork("9", "r2") as CatalogResult.Success
                    val firstLocation = first.value.editions.single().files.first { it.mediaType == CatalogFormats.EPUB }.locations.single()
                    val secondLocation = second.value.editions.single().files.first { it.mediaType == CatalogFormats.EPUB }.locations.single()
                    assertEquals("same edition+url must keep one opaque token", firstLocation.id, secondLocation.id)
                    val result = catalog.acquire(secondLocation) { _, _ -> }
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.NotEligible)
                    assertEquals("no temp file may be created", 0, dir.listFiles()?.size ?: 0)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun malformedWorkIdInSearchFailsAsParse() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withServer { request, respond ->
                respond(200, """{"count":1,"results":[{"title":"no id here","formats":{}}]}""".toByteArray(), emptyList())
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val result = catalog.search(allQuery("x"), null, requestId = "r1")
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.Parse)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun resolveMalformedBookIdFailsAsParse() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withServer { request, respond ->
                respond(200, """{"title":"no id","formats":{}}""".toByteArray(), emptyList())
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val result = catalog.resolveWork("1", "r1")
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.Parse)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun networkConfigInjectsHeadersAndUserAgent() {
        val received = mutableListOf<String>()
        val server = ServerSocket(0)
        val thread = Thread {
            try {
                val socket = server.accept()
                val reader = socket.getInputStream().bufferedReader()
                var line = reader.readLine()
                while (line != null && line.isNotEmpty()) {
                    received += line
                    line = reader.readLine()
                }
                val out = socket.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
                out.flush()
                socket.close()
            } catch (_: Exception) {
            } finally {
                try { server.close() } catch (_: Exception) {}
            }
        }
        thread.isDaemon = true
        thread.start()
        try {
            val port = server.localPort
            val custom = CatalogHttpClient(
                config = CatalogNetworkConfig(
                    urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1")),
                    userAgent = "TestAgent/2.0",
                    headers = mapOf("X-Custom" to "custom-value"),
                ),
            )
            runBlocking {
                custom.get("http://127.0.0.1:$port/x", maxBytes = 1000, requestId = "r1")
            }
            thread.join(5000)
            assertTrue(received.any { it.startsWith("X-Custom:") && it.endsWith("custom-value") })
            assertTrue(received.any { it.startsWith("User-Agent:") && it.endsWith("TestAgent/2.0") })
        } finally {
            server.close()
        }
    }

    @Test fun getLogsSanitizedRequestAndResponse() {
        val sink = RecordingSink()
        val logging = CatalogHttpClient(
            config = CatalogNetworkConfig(urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1"))),
            debug = sink,
        )
        withServer { request, respond ->
            respond(200, """{"ok":true}""".toByteArray(), emptyList())
        }.use { server ->
            val port = server.port
            runBlocking {
                logging.get("http://127.0.0.1:$port/books?search=dracula", maxBytes = 1000, requestId = "req-1")
            }
            val joined = sink.events.joinToString("\n")
            assertTrue(joined.contains("phase=http_start"))
            assertTrue(joined.contains("requestId=req-1"))
            assertTrue(joined.contains("url=http://127.0.0.1:$port/books"))
            assertTrue(joined.contains("phase=http_done"))
            assertTrue(joined.contains("status=200"))
            assertFalse("query must not leak", joined.contains("search=dracula"))
            assertFalse("headers must not leak", joined.contains("User-Agent"))
        }
    }

    @Test fun statusErrorIsLogged() {
        val sink = RecordingSink()
        val logging = CatalogHttpClient(
            config = CatalogNetworkConfig(urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1"))),
            debug = sink,
        )
        withServer { request, respond ->
            respond(500, "boom".toByteArray(), emptyList())
        }.use { server ->
            runBlocking {
                logging.get("http://127.0.0.1:${server.port}/err", maxBytes = 1000, requestId = "req-1")
            }
            val joined = sink.events.joinToString("\n")
            assertTrue(joined.contains("phase=http_status_error"))
            assertTrue(joined.contains("status=500"))
            assertTrue(joined.contains("bodyBytes=4"))
            assertTrue(joined.contains("phase=http_done"))
            assertTrue(joined.contains("error=Http:HTTP"))
            // The provider response body text must never reach logs.
            assertFalse("response body must not be logged", joined.contains("boom"))
        }
    }

    @Test fun redirectIsLoggedWithSanitizedLocation() {
        val sink = RecordingSink()
        val logging = CatalogHttpClient(
            config = CatalogNetworkConfig(urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1"))),
            debug = sink,
        )
        withServer { request, respond ->
            respond(302, ByteArray(0), listOf("Location" to "https://evil.example.com/x?tok=secret"))
        }.use { server ->
            runBlocking {
                logging.get("http://127.0.0.1:${server.port}/redirect", maxBytes = 1000, requestId = "req-1")
            }
            val joined = sink.events.joinToString("\n")
            assertTrue(joined.contains("phase=http_redirect"))
            assertTrue(joined.contains("status=302"))
            assertTrue(joined.contains("location=https://evil.example.com/x"))
            assertFalse("redirect query must not leak", joined.contains("tok=secret"))
        }
    }

    @Test fun allFieldMapsToSearchParameter() {
        val requestLine = captureRequestLine { catalog -> catalog.search(allQuery("alice in wonderland"), null, requestId = "r1") }
        assertTrue(requestLine.startsWith("GET /books?"))
        assertTrue(requestLine.contains("search=alice+in+wonderland"))
        assertFalse(requestLine.contains("languages="))
    }

    @Test fun languageFieldMapsToLanguagesParameter() {
        val requestLine = captureRequestLine { catalog -> catalog.search(languageQuery("es"), null, requestId = "r1") }
        assertTrue(requestLine.startsWith("GET /books?"))
        assertTrue(requestLine.contains("languages=es"))
        assertFalse(requestLine.contains("search="))
    }

    @Test fun unsupportedFieldsRejectedByDirectProviderGuard() {
        assertDirectGuardRejects(titleQuery("dracula"))
        assertDirectGuardRejects(authorQuery("stoker"))
        assertDirectGuardRejects(isbnQuery("0306406152"))
        assertDirectGuardRejects(yearQuery("2026"))
    }

    @Test fun crossFieldContinuationRejectedBeforeConnection() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(1) { port, index, socket, respond ->
                respond(200, """{"count":2,"next":"http://127.0.0.1:$port/books?page=2","results":[{"id":1,"title":"A","formats":{}}]}""".toByteArray(), emptyList())
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val first = catalog.search(allQuery("alice"), null, requestId = "r1")
                    assertTrue(first is CatalogResult.Success)
                    val token = (first as CatalogResult.Success).value.nextPage!!.token
                    val result = catalog.search(languageQuery("es"), CatalogPage(token), requestId = "r2")
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.UnresolvedPage)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun crossOriginalContinuationRejectedBeforeConnection() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            withConnections(1) { port, index, socket, respond ->
                respond(200, """{"count":2,"next":"http://127.0.0.1:$port/books?page=2","results":[{"id":1,"title":"A","formats":{}}]}""".toByteArray(), emptyList())
            }.use { server ->
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                runBlocking {
                    val spaced = CatalogSearchQuery(CatalogSearchField.ALL, "  alice  ", CatalogSearchValue.Text("alice"))
                    val first = catalog.search(spaced, null, requestId = "r1")
                    assertTrue(first is CatalogResult.Success)
                    val token = (first as CatalogResult.Success).value.nextPage!!.token
                    // Same canonical value but a different original display identity is a different query.
                    val result = catalog.search(allQuery("alice"), CatalogPage(token), requestId = "r2")
                    assertTrue(result is CatalogResult.Failure)
                    assertTrue((result as CatalogResult.Failure).error is CatalogError.UnresolvedPage)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun mapperSearchQueryStringEncodesOnlyAllAndLanguage() {
        assertEquals("search=dracula", GutendexMapper.searchQueryString(allQuery("dracula")))
        assertEquals("search=alice+in+wonderland", GutendexMapper.searchQueryString(allQuery("alice in wonderland")))
        assertEquals("languages=es", GutendexMapper.searchQueryString(languageQuery("es")))
        assertThrows(IllegalArgumentException::class.java) {
            GutendexMapper.searchQueryString(titleQuery("dracula"))
        }
    }

    @Test fun mapperPageTokenBindsFullQueryAndSource() {
        val url = "https://gutendex.com/books?page=2"
        val src = CatalogSourceId.GUTENDEX
        val spaced = CatalogSearchQuery(CatalogSearchField.ALL, "  alice  ", CatalogSearchValue.Text("alice"))
        assertEquals(
            GutendexMapper.pageToken(allQuery("alice"), src, url),
            GutendexMapper.pageToken(allQuery("alice"), src, url),
        )
        assertTrue(GutendexMapper.pageToken(allQuery("alice"), src, url) != GutendexMapper.pageToken(allQuery("dracula"), src, url))
        assertTrue(GutendexMapper.pageToken(allQuery("alice"), src, url) != GutendexMapper.pageToken(languageQuery("es"), src, url))
        assertTrue(GutendexMapper.pageToken(allQuery("alice"), src, url) != GutendexMapper.pageToken(spaced, src, url))
        assertTrue(GutendexMapper.pageToken(allQuery("alice"), src, url) != GutendexMapper.pageToken(allQuery("alice"), CatalogSourceId("other"), url))
    }

    private fun assertDirectGuardRejects(query: CatalogSearchQuery) {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            // No server is started: the field guard must reject before any transport.
            val catalog = GutendexCatalog(client, dir)
            runBlocking {
                val result = catalog.search(query, null, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                val error = (result as CatalogResult.Failure).error
                assertTrue(error is CatalogError.UnsupportedField)
                assertEquals(query.field, (error as CatalogError.UnsupportedField).field)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun captureRequestLine(block: suspend (GutendexCatalog) -> Unit): String {
        val server = ServerSocket(0)
        val captured = java.util.concurrent.atomic.AtomicReference<String>()
        val thread = Thread {
            try {
                val socket = server.accept()
                val reader = socket.getInputStream().bufferedReader()
                captured.set(reader.readLine())
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                }
                val body = """{"count":0,"results":[]}""".toByteArray()
                val out = socket.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(body)
                out.flush()
                socket.close()
            } catch (_: Exception) {
            } finally {
                try { server.close() } catch (_: Exception) {}
            }
        }
        thread.isDaemon = true
        thread.start()
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.localPort}")
            runBlocking { block(catalog) }
            thread.join(5000)
            return captured.get().orEmpty()
        } finally {
            dir.deleteRecursively()
        }
    }

    private class RecordingSink : CatalogDebug.Sink {
        val events = mutableListOf<String>()
        override fun log(level: CatalogDebug.Level, event: String) { events += event }
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Single-connection convenience wrapper over [withConnections]. */
    private fun withServer(responder: (Socket, RespondFn) -> Unit): CloseablePort =
        withConnections(1) { _, _, socket, respond -> responder(socket, respond) }

    /**
     * Starts an HTTP server that accepts [count] connections, handling each on
     * its own thread. The responder receives the bound port, the zero-based
     * connection index, the accepted [Socket], and a [respond] function that
     * writes a minimal HTTP response.
     */
    private fun withConnections(count: Int, responder: (port: Int, index: Int, Socket, RespondFn) -> Unit): CloseablePort {
        val server = ServerSocket(0)
        val port = server.localPort
        val threads = mutableListOf<Thread>()
        val acceptThread = Thread {
            try {
                for (i in 0 until count) {
                    val socket = server.accept()
                    val index = i
                    val handler = Thread({
                        try {
                            readRequest(socket)
                            responder(port, index, socket) { status, body, headers -> respond(socket, status, body, headers) }
                        } catch (_: Exception) {
                        } finally {
                            try { socket.close() } catch (_: Exception) {}
                        }
                    })
                    handler.isDaemon = true
                    handler.start()
                    threads += handler
                }
            } catch (_: Exception) {
            } finally {
                try { server.close() } catch (_: Exception) {}
            }
        }
        acceptThread.isDaemon = true
        acceptThread.start()
        threads += acceptThread
        return CloseablePort(port, threads)
    }

    private fun readRequest(socket: Socket) {
        val reader = socket.getInputStream().bufferedReader()
        reader.readLine() ?: return
        while (true) {
            val line = reader.readLine() ?: return
            if (line.isEmpty()) return
        }
    }

    private fun respond(socket: Socket, status: Int, body: ByteArray, headers: List<Pair<String, String>> = emptyList()) {
        val out = socket.getOutputStream()
        val reason = if (status == 302) "Found" else if (status == 404) "Not Found" else "OK"
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            append("Connection: close\r\n")
            append("\r\n")
        }
        out.write(header.toByteArray())
        out.write(body)
        out.flush()
    }

    private class CloseablePort(val port: Int, private val threads: List<Thread>) : AutoCloseable {
        override fun close() {
            threads.forEach { it.join(5000) }
        }
    }
}
