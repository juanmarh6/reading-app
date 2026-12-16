package com.example.readingapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private typealias LoopbackRespond = (Int, ByteArray, List<Pair<String, String>>) -> Unit

class OpenLibraryMetadataTest {

    // ---- Production URL policy tests ----

    @Test
    fun productionPolicyAcceptsOpenLibraryAndArchiveHttpsUrls() {
        val policy = OpenLibraryUrlPolicy.PRODUCTION
        assertNull(policy.reject("https://openlibrary.org/isbn/9780140449136.json"))
        assertNull(policy.reject("https://openlibrary.org:443/search.json?q=title%3ADune&limit=8"))
        assertNull(policy.reject("https://covers.openlibrary.org/b/id/12345-L.jpg"))
        assertNull(policy.reject("https://archive.org/details/sample"))
        assertNull(policy.reject("https://ia800100.us.archive.org/view_archive.php?archive=/1/items/sample"))
        assertNull(policy.reject("HTTPS://Covers.OpenLibrary.ORG/b/id/99-L.jpg"))
    }

    @Test
    fun productionPolicyRejectsPlainHttp() {
        val policy = OpenLibraryUrlPolicy.PRODUCTION
        assertNotNull(policy.reject("http://openlibrary.org/isbn/9780140449136.json"))
        assertNotNull(policy.reject("http://covers.openlibrary.org/b/id/12345-L.jpg"))
        assertNotNull(policy.reject("http://ia800100.us.archive.org/cover.jpg"))
    }

    @Test
    fun productionPolicyRejectsNon443Ports() {
        val policy = OpenLibraryUrlPolicy.PRODUCTION
        assertNotNull(policy.reject("https://openlibrary.org:8443/isbn/123.json"))
        assertNotNull(policy.reject("https://openlibrary.org:80/isbn/123.json"))
        assertNotNull(policy.reject("https://covers.openlibrary.org:8080/b/id/1-L.jpg"))
        assertNotNull(policy.reject("https://ia800100.us.archive.org:9443/cover.jpg"))
    }

    @Test
    fun productionPolicyRejectsUserinfoCredentials() {
        val policy = OpenLibraryUrlPolicy.PRODUCTION
        assertNotNull(policy.reject("https://user:pass@openlibrary.org/isbn/123.json"))
        assertNotNull(policy.reject("https://user@covers.openlibrary.org/b/id/1-L.jpg"))
        assertNotNull(policy.reject("https://@archive.org/details/sample"))
    }

    @Test
    fun productionPolicyRejectsUntrustedHostsAndSuffixSpoofing() {
        val policy = OpenLibraryUrlPolicy.PRODUCTION
        assertNotNull(policy.reject("https://evil.example/cover.jpg"))
        assertNotNull(policy.reject("https://127.0.0.1/cover.jpg"))
        assertNotNull(policy.reject("https://evil-archive.org/cover.jpg"))
        assertNotNull(policy.reject("https://evil-openlibrary.org/isbn/1.json"))
        assertNotNull(policy.reject("https://openlibrary.org.evil.com/isbn/1.json"))
        assertNotNull(policy.reject("https://archive.org.evil.com/cover.jpg"))
        assertNotNull(policy.reject("https://.openlibrary.org/isbn/1.json"))
        assertNotNull(policy.reject("https://openlibrary.org./isbn/1.json"))
    }

    @Test
    fun productionPolicyRejectsMalformedAndNonHttpsSchemes() {
        val policy = OpenLibraryUrlPolicy.PRODUCTION
        assertNotNull(policy.reject(""))
        assertNotNull(policy.reject("not a url"))
        assertNotNull(policy.reject("https:///missing-host"))
        assertNotNull(policy.reject("file:///etc/passwd"))
        assertNotNull(policy.reject("ftp://openlibrary.org/file"))
    }

    // ---- Loopback HTTP transport tests ----

    @Test
    fun returnsPayloadAndNormalizedContentTypeOn200AndGetBytesDelegates() {
        val body = """{"title":"Dune"}""".toByteArray(Charsets.UTF_8)
        val userAgent = AtomicReference<String>()
        withConnections(2) { _, _, _, headers, respond ->
            headers.firstOrNull { it.startsWith("User-Agent:", ignoreCase = true) }?.let(userAgent::set)
            respond(200, body, listOf("Content-Type" to "Application/JSON; charset=UTF-8"))
        }.use { server ->
            val metadata = loopbackMetadata(server.port)
            runBlocking {
                val payload = metadata.getResponse("http://127.0.0.1:${server.port}/book.json", maxBytes = 1024)
                assertNotNull(payload)
                assertArrayEquals(body, payload!!.bytes)
                assertEquals("application/json", payload.contentType)

                val bytes = metadata.getBytes("http://127.0.0.1:${server.port}/book.json", maxBytes = 1024)
                assertNotNull(bytes)
                assertArrayEquals(body, bytes)
            }
            assertEquals("User-Agent: ${OpenLibraryHttpTransport.USER_AGENT}", userAgent.get())
        }
    }

    @Test
    fun followsValidRedirectsUpToCap() {
        val maxRedirects = OpenLibraryUrlPolicy.MAX_REDIRECTS
        val hits = AtomicInteger(0)
        val expected = byteArrayOf(1, 2, 3, 4)
        withConnections(maxRedirects + 1) { port, index, _, _, respond ->
            hits.incrementAndGet()
            if (index < maxRedirects) {
                val location = if (index % 2 == 0) {
                    "http://127.0.0.1:$port/hop-${index + 1}"
                } else {
                    "/hop-${index + 1}"
                }
                respond(302, ByteArray(0), listOf("Location" to location))
            } else {
                respond(200, expected, listOf("Content-Type" to "IMAGE/JPEG; quality=high"))
            }
        }.use { server ->
            val transport = loopbackTransport(server.port, maxRedirects = maxRedirects)
            runBlocking {
                val payload = transport.getResponse("http://127.0.0.1:${server.port}/start", maxBytes = 1024)
                assertNotNull(payload)
                assertArrayEquals(expected, payload!!.bytes)
                assertEquals("image/jpeg", payload.contentType)
            }
            assertEquals(maxRedirects + 1, hits.get())
        }
    }

    @Test
    fun rejectsRedirectToDisallowedHostOrScheme() {
        withConnections(2) { _, index, _, _, respond ->
            if (index == 0) {
                respond(302, ByteArray(0), listOf("Location" to "https://evil.example/cover.jpg"))
            } else {
                respond(302, ByteArray(0), listOf("Location" to "ftp://127.0.0.1/file"))
            }
        }.use { server ->
            val transport = loopbackTransport(server.port)
            runBlocking {
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/bad-host", maxBytes = 1024))
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/bad-scheme", maxBytes = 1024))
            }
        }
    }

    @Test
    fun rejectsRedirectToDisallowedPortWithoutConnecting() {
        val disallowedHits = AtomicInteger(0)
        withConnections(1) { _, _, _, _, respond ->
            disallowedHits.incrementAndGet()
            respond(200, "secret".toByteArray(), listOf("Content-Type" to "text/plain"))
        }.use { disallowedServer ->
            withConnections(1) { _, _, _, _, respond ->
                respond(302, ByteArray(0), listOf("Location" to "http://127.0.0.1:${disallowedServer.port}/secret"))
            }.use { allowedServer ->
                val transport = loopbackTransport(allowedServer.port)
                runBlocking {
                    assertNull(transport.getResponse("http://127.0.0.1:${allowedServer.port}/redirect", maxBytes = 1024))
                }
            }
            assertEquals(0, disallowedHits.get())
        }
    }

    @Test
    fun rejectsRedirectMissingOrBlankLocation() {
        withConnections(2) { _, index, _, _, respond ->
            if (index == 0) {
                respond(302, ByteArray(0), emptyList())
            } else {
                respond(301, ByteArray(0), listOf("Location" to "   "))
            }
        }.use { server ->
            val transport = loopbackTransport(server.port)
            runBlocking {
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/no-loc", maxBytes = 1024))
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/blank-loc", maxBytes = 1024))
            }
        }
    }

    @Test
    fun rejectsRedirectLoopsExceedingMaxHops() {
        val maxRedirects = 3
        val hits = AtomicInteger(0)
        withConnections(maxRedirects + 3) { port, _, _, _, respond ->
            hits.incrementAndGet()
            respond(302, ByteArray(0), listOf("Location" to "http://127.0.0.1:$port/loop"))
        }.use { server ->
            val transport = loopbackTransport(server.port, maxRedirects = maxRedirects)
            runBlocking {
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/loop", maxBytes = 1024))
            }
            assertEquals(maxRedirects + 1, hits.get())
        }
    }

    @Test
    fun rejectsOversizedContentLengthResponse() {
        withConnections(1) { _, _, _, _, respond ->
            respond(200, ByteArray(256) { 'a'.code.toByte() }, listOf("Content-Type" to "application/json"))
        }.use { server ->
            val transport = loopbackTransport(server.port)
            runBlocking {
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/big", maxBytes = 100))
            }
        }
    }

    @Test
    fun rejectsOversizedChunkedStreamAndAcceptsExactLimit() {
        withConnections(2) { _, index, socket, _, _ ->
            val out = socket.getOutputStream()
            out.write(
                (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/octet-stream\r\n" +
                        "Transfer-Encoding: chunked\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray()
            )
            if (index == 0) {
                // 3 chunks of 40 bytes = 120 bytes > maxBytes (100)
                val chunk = ByteArray(40) { 'b'.code.toByte() }
                repeat(3) {
                    out.write("${chunk.size.toString(16)}\r\n".toByteArray())
                    out.write(chunk)
                    out.write("\r\n".toByteArray())
                }
            } else {
                // 2 chunks of 50 bytes = 100 bytes == maxBytes (100)
                val chunk = ByteArray(50) { 'c'.code.toByte() }
                repeat(2) {
                    out.write("${chunk.size.toString(16)}\r\n".toByteArray())
                    out.write(chunk)
                    out.write("\r\n".toByteArray())
                }
            }
            out.write("0\r\n\r\n".toByteArray())
            out.flush()
        }.use { server ->
            val transport = loopbackTransport(server.port)
            runBlocking {
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/chunked-over", maxBytes = 100))
                val exact = transport.getResponse("http://127.0.0.1:${server.port}/chunked-exact", maxBytes = 100)
                assertNotNull(exact)
                assertEquals(100, exact!!.bytes.size)
            }
        }
    }

    @Test
    fun returnsNullOnNon2xxStatus() {
        withConnections(2) { _, index, _, _, respond ->
            if (index == 0) {
                respond(404, "missing".toByteArray(), listOf("Content-Type" to "text/plain"))
            } else {
                respond(500, "error".toByteArray(), listOf("Content-Type" to "text/plain"))
            }
        }.use { server ->
            val transport = loopbackTransport(server.port)
            runBlocking {
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/not-found", maxBytes = 1024))
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/server-error", maxBytes = 1024))
            }
        }
    }

    @Test
    fun rejectsDisallowedInitialUrlWithoutConnecting() {
        val hits = AtomicInteger(0)
        withConnections(1) { _, _, _, _, respond ->
            hits.incrementAndGet()
            respond(200, "ok".toByteArray(), emptyList())
        }.use { server ->
            val transport = OpenLibraryHttpTransport(OpenLibraryUrlPolicy.PRODUCTION)
            runBlocking {
                assertNull(transport.getResponse("http://127.0.0.1:${server.port}/blocked", maxBytes = 1024))
            }
            assertEquals(0, hits.get())
        }
    }

    @Test
    fun propagatesCancellationExceptionDuringStreamingAndThroughCacheCover() {
        val streamingStarted = CountDownLatch(1)
        val caughtCancellation = AtomicBoolean(false)
        withConnections(1) { _, _, socket, _, _ ->
            val out = socket.getOutputStream()
            out.write(
                (
                    "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray()
            )
            out.flush()
            val chunk = ByteArray(1024) { 0x2A }
            try {
                repeat(200) { i ->
                    out.write(chunk)
                    out.flush()
                    if (i == 0) streamingStarted.countDown()
                    Thread.sleep(15)
                }
            } catch (_: Exception) {
                // Expected when client disconnects on cancellation.
            }
        }.use { server ->
            val metadata = loopbackMetadata(server.port)
            runBlocking {
                val job = launch(Dispatchers.IO) {
                    try {
                        metadata.cacheCover("http://127.0.0.1:${server.port}/slow-cover.jpg", "book-1")
                    } catch (e: CancellationException) {
                        caughtCancellation.set(true)
                        throw e
                    }
                }
                assertTrue("server should start streaming before cancellation", streamingStarted.await(5, TimeUnit.SECONDS))
                delay(30)
                job.cancelAndJoin()
                assertTrue(job.isCancelled)
                assertTrue("CancellationException must propagate instead of being swallowed", caughtCancellation.get())
            }
        }
    }

    // ---- Test fixtures ----

    private fun loopbackTransport(
        port: Int,
        maxRedirects: Int = OpenLibraryUrlPolicy.MAX_REDIRECTS,
    ): OpenLibraryHttpTransport = OpenLibraryHttpTransport(
        urlPolicy = OpenLibraryUrlPolicy(
            allowedSchemes = setOf("http"),
            allowedHosts = setOf("127.0.0.1"),
            allowedDomains = emptySet(),
            allowedPorts = setOf(port),
            maxRedirects = maxRedirects,
        ),
        connectTimeoutMs = 2000,
        readTimeoutMs = 2000,
    )

    private fun loopbackMetadata(
        port: Int,
        maxRedirects: Int = OpenLibraryUrlPolicy.MAX_REDIRECTS,
    ): OpenLibraryMetadata = OpenLibraryMetadata(
        context = null,
        transport = loopbackTransport(port, maxRedirects),
        baseUrl = "http://127.0.0.1:$port",
        coversBaseUrl = "http://127.0.0.1:$port",
    )

    @Test
    fun enrichResolvesMultipleSameBookEditionsAndFetchesWorkDescription() {
        val searchEmptyAuthor = """{"docs":[]}""".toByteArray(Charsets.UTF_8)
        val searchTwoEditions = """
            {"docs":[
              {"key":"/works/OL1W","title":"Don Quijote","author_name":["Miguel de Cervantes"],"first_publish_year":1605},
              {"key":"/works/OL2W","title":"Don Quijote","author_name":["Miguel de Cervantes"],"cover_i":999,"first_publish_year":1605,"publisher":["Cátedra"],"isbn":["9788437604947"]}
            ]}
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val workJson = """
            {"title":"Don Quijote","description":{"type":"/type/text","value":"Novela clásica de Cervantes."}}
        """.trimIndent().toByteArray(Charsets.UTF_8)

        withConnections(3) { _, _, _, headers, respond ->
            val requestLine = headers.firstOrNull().orEmpty()
            when {
                requestLine.contains("author=") -> respond(200, searchEmptyAuthor, listOf("Content-Type" to "application/json"))
                requestLine.contains("/search.json") -> respond(200, searchTwoEditions, listOf("Content-Type" to "application/json"))
                requestLine.contains("/works/OL2W.json") -> respond(200, workJson, listOf("Content-Type" to "application/json"))
                else -> respond(404, ByteArray(0), emptyList())
            }
        }.use { server ->
            val metadata = loopbackMetadata(server.port)
            val book = Book("b1", "Don Quijote", "de , Miguel ; Saavedra, Cervantes", "/tmp/dq.epub", "epub")
            val enriched = runBlocking { metadata.enrich(book) }
            assertNotNull(enriched)
            assertEquals("Miguel de Cervantes", enriched?.author)
            assertEquals("Cátedra", enriched?.publisher)
            assertEquals("1605", enriched?.year)
            assertEquals("9788437604947", enriched?.isbn)
            assertEquals("Novela clásica de Cervantes.", enriched?.description)
            assertEquals("http://127.0.0.1:${server.port}/b/id/999-L.jpg", enriched?.coverUrl)
        }
    }

    private fun withConnections(
        count: Int,
        responder: (port: Int, index: Int, Socket, List<String>, LoopbackRespond) -> Unit,
    ): CloseableServer {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val threads = mutableListOf<Thread>()
        val acceptThread = Thread {
            try {
                for (i in 0 until count) {
                    val socket = server.accept()
                    val index = i
                    val handler = Thread {
                        try {
                            val headers = readRequestHeaders(socket)
                            responder(port, index, socket, headers) { status, body, responseHeaders ->
                                writeResponse(socket, status, body, responseHeaders)
                            }
                        } catch (_: Exception) {
                        } finally {
                            try {
                                socket.close()
                            } catch (_: Exception) {
                            }
                        }
                    }
                    handler.isDaemon = true
                    handler.start()
                    synchronized(threads) { threads += handler }
                }
            } catch (_: Exception) {
            } finally {
                try {
                    server.close()
                } catch (_: Exception) {
                }
            }
        }
        acceptThread.isDaemon = true
        acceptThread.start()
        synchronized(threads) { threads += acceptThread }
        return CloseableServer(port, server, threads)
    }

    private fun readRequestHeaders(socket: Socket): List<String> {
        val reader = socket.getInputStream().bufferedReader()
        val lines = mutableListOf<String>()
        val requestLine = reader.readLine() ?: return lines
        lines += requestLine
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            lines += line
        }
        return lines
    }

    private fun writeResponse(
        socket: Socket,
        status: Int,
        body: ByteArray,
        headers: List<Pair<String, String>>,
    ) {
        val reason = when (status) {
            200 -> "OK"
            301 -> "Moved Permanently"
            302 -> "Found"
            404 -> "Not Found"
            500 -> "Internal Server Error"
            else -> "Status"
        }
        val out = socket.getOutputStream()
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

    private class CloseableServer(
        val port: Int,
        private val server: ServerSocket,
        private val threads: MutableList<Thread>,
    ) : AutoCloseable {
        override fun close() {
            try {
                server.close()
            } catch (_: Exception) {
            }
            val snapshot = synchronized(threads) { threads.toList() }
            snapshot.forEach { it.join(3000) }
        }
    }
}
