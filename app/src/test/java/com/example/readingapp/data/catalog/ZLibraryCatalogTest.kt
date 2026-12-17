package com.example.readingapp.data.catalog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZLibraryCatalogTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val authenticatedSession = ZLibrarySession(
        userId = "12345",
        userKey = "test-user-key",
        email = "reader@example.com",
        name = "Reader",
    )

    private fun testClient(): CatalogHttpClient = CatalogHttpClient(
        config = CatalogNetworkConfig(
            urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1")),
            retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
        ),
    )

    @Test
    fun `unauthenticated search fails closed with NotEligible without network call`(): Unit = runBlocking {
        val adapter = ZLibraryCatalog(
            http = testClient(),
            downloadHttp = testClient(),
            downloadDir = tempFolder.root,
            sessionProvider = { ZLibrarySession.EMPTY },
            mirrorBaseUrls = listOf("http://127.0.0.1:1"),
            enricher = null,
            coverDiskCache = null,
        )
        val query = (CatalogSearchNormalization.normalize(CatalogSearchField.ALL, "dune") as CatalogSearchValidation.Valid).query
        val result = adapter.search(query, null, "req-1")

        assertTrue(result is CatalogResult.Failure)
        assertTrue((result as CatalogResult.Failure).error is CatalogError.NotEligible)
    }

    @Test
    fun `search, resolveWork, and acquire succeed end to end against EAPI endpoints`(): Unit = runBlocking {
        val validEpub = buildMinimalValidEpub()
        val epubSha256 = sha256(validEpub)
        val receivedRequests = java.util.Collections.synchronizedList(mutableListOf<RecordedRequest>())
        val downloadCallbackFired = AtomicBoolean(false)

        withFakeEapiServer(4) { port, req ->
            receivedRequests += req
            when {
                req.method == "POST" && req.path == "/eapi/book/search" -> FakeResponse(
                    status = 200,
                    contentType = "application/json",
                    body = """
                        {
                          "success": 1,
                          "books": [
                            {
                              "id": 777,
                              "hash": "abc123",
                              "title": "El Quijote",
                              "author": "Miguel de Cervantes",
                              "year": 1605,
                              "language": "Spanish",
                              "extension": "epub",
                              "filesize": ${validEpub.size},
                              "filesizeString": "1 KB"
                            }
                          ],
                          "pagination": {"current": 1, "total_pages": 2}
                        }
                    """.trimIndent().toByteArray(),
                )
                req.method == "GET" && req.path == "/eapi/book/777/abc123" -> FakeResponse(
                    status = 200,
                    contentType = "application/json",
                    body = """
                        {
                          "success": 1,
                          "book": {
                            "id": 777,
                            "hash": "abc123",
                            "title": "El Quijote",
                            "author": "Miguel de Cervantes",
                            "publisher": "Editorial Test",
                            "description": "<p>Un clásico universal.</p>",
                            "extension": "epub",
                            "sha256": "$epubSha256"
                          }
                        }
                    """.trimIndent().toByteArray(),
                )
                req.method == "GET" && req.path == "/eapi/book/777/abc123/file" -> FakeResponse(
                    status = 200,
                    contentType = "application/json",
                    body = """
                        {
                          "success": 1,
                          "file": {
                            "downloadLink": "http://127.0.0.1:$port/cdn/quijote.epub",
                            "extension": "epub",
                            "allowDownload": true
                          }
                        }
                    """.trimIndent().toByteArray(),
                )
                req.method == "GET" && req.path == "/cdn/quijote.epub" -> FakeResponse(
                    status = 200,
                    contentType = "application/epub+zip",
                    body = validEpub,
                )
                else -> FakeResponse(404, "text/plain", "not found".toByteArray())
            }
        }.use { server ->
            val adapter = ZLibraryCatalog(
                http = testClient(),
                downloadHttp = testClient(),
                downloadDir = tempFolder.root,
                sessionProvider = { authenticatedSession.copy(domain = "http://127.0.0.1:${server.port}") },
                mirrorBaseUrls = listOf("http://127.0.0.1:${server.port}"),
                enricher = null,
                coverDiskCache = null,
                onDownloadCompleted = { downloadCallbackFired.set(true) },
            )

            val query = (CatalogSearchNormalization.normalize(CatalogSearchField.ALL, "quijote", "es") as CatalogSearchValidation.Valid).query
            val searchRes = adapter.search(query, null, "req-search")
            assertTrue(searchRes is CatalogResult.Success)
            val page = (searchRes as CatalogResult.Success).value
            assertEquals(1, page.works.size)
            assertEquals("El Quijote", page.works.first().title)
            assertEquals("EPUB", page.works.first().formatLabel)
            assertNotNull(page.nextPage)

            val searchReq = receivedRequests.first()
            assertEquals("12345", searchReq.headers["remix-userid"])
            assertEquals("test-user-key", searchReq.headers["remix-userkey"])
            assertTrue(searchReq.body.contains("message=quijote"))
            assertTrue(searchReq.body.contains("languages%5B%5D=spanish"))
            assertTrue(searchReq.body.contains("extensions%5B%5D=epub"))

            val detailRes = adapter.resolveWork(page.works.first().id, "req-detail")
            assertTrue(detailRes is CatalogResult.Success)
            val edition = (detailRes as CatalogResult.Success).value.editions.first()
            assertEquals("Editorial Test", edition.publisher)
            assertEquals("Un clásico universal.", edition.description)
            val location = edition.acquirableLocations(userOwnershipAttested = true).firstOrNull()
            assertNotNull(location)

            val acquireRes = adapter.acquire(location!!) { _, _ -> }
            assertTrue(acquireRes is CatalogResult.Success)
            val acquired = (acquireRes as CatalogResult.Success).value
            assertEquals(CatalogFormats.EPUB, acquired.mediaType)
            assertEquals(epubSha256, acquired.hash)
            assertTrue(acquired.file.isFile)
            assertTrue(downloadCallbackFired.get())
            acquired.file.delete()
        }
    }

    @Test
    fun `daily download limit response maps to RATE_LIMIT`(): Unit = runBlocking {
        withFakeEapiServer(3) { _, req ->
            when (req.path) {
                "/eapi/book/search" -> FakeResponse(
                    200,
                    "application/json",
                    """{"success":1,"books":[{"id":1,"hash":"h1","title":"Book","author":"Author","extension":"epub"}]}""".toByteArray(),
                )
                "/eapi/book/1/h1" -> FakeResponse(
                    200,
                    "application/json",
                    """{"success":1,"book":{"id":1,"hash":"h1","title":"Book","author":"Author","extension":"epub"}}""".toByteArray(),
                )
                "/eapi/book/1/h1/file" -> FakeResponse(
                    200,
                    "application/json",
                    """{"success":1,"file":{"allowDownload":false,"disallowDownloadMessage":"Daily limit reached"}}""".toByteArray(),
                )
                else -> FakeResponse(404, "text/plain", ByteArray(0))
            }
        }.use { server ->
            val adapter = ZLibraryCatalog(
                http = testClient(),
                downloadHttp = testClient(),
                downloadDir = tempFolder.root,
                sessionProvider = { authenticatedSession },
                mirrorBaseUrls = listOf("http://127.0.0.1:${server.port}"),
                enricher = null,
                coverDiskCache = null,
            )
            val query = (CatalogSearchNormalization.normalize(CatalogSearchField.ALL, "book") as CatalogSearchValidation.Valid).query
            val works = (adapter.search(query, null, "r1") as CatalogResult.Success).value.works
            val edition = (adapter.resolveWork(works.first().id, "r2") as CatalogResult.Success).value.editions.first()
            val loc = edition.acquirableLocations(userOwnershipAttested = true).first()

            val acquireRes = adapter.acquire(loc) { _, _ -> }
            assertTrue(acquireRes is CatalogResult.Failure)
            assertEquals(CatalogErrorKind.RATE_LIMIT, (acquireRes as CatalogResult.Failure).error.kind())
        }
    }

    @Test
    fun `auth client login succeeds and handles 400 invalid credentials`(): Unit = runBlocking {
        withFakeEapiServer(2) { _, req ->
            if (req.path == "/eapi/user/login" && req.body.contains("password=correct")) {
                FakeResponse(
                    200,
                    "application/json",
                    """{"success":1,"user":{"id":55,"email":"u@example.com","name":"U","remix_userkey":"tok55","downloads_today":1,"downloads_limit":10}}""".toByteArray(),
                )
            } else {
                FakeResponse(
                    400,
                    "application/json",
                    """{"success":0,"error":"Incorrect email or password"}""".toByteArray(),
                )
            }
        }.use { server ->
            val authClient = ZLibraryAuthClient(
                http = testClient(),
                mirrorBaseUrls = listOf("http://127.0.0.1:${server.port}"),
            )
            val ok = authClient.login("u@example.com", "correct")
            assertTrue(ok is ZLibraryParser.ZLibraryAuthResult.Success)
            assertEquals("55", (ok as ZLibraryParser.ZLibraryAuthResult.Success).session.userId)
            assertEquals("tok55", ok.session.userKey)
            assertEquals(1, ok.session.downloadsToday)

            val bad = authClient.login("u@example.com", "wrong")
            assertTrue(bad is ZLibraryParser.ZLibraryAuthResult.Failure)
            assertTrue((bad as ZLibraryParser.ZLibraryAuthResult.Failure).isInvalidCredentials)
            assertFalse(bad.message.isBlank())
        }
    }

    private data class RecordedRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private data class FakeResponse(
        val status: Int,
        val contentType: String,
        val body: ByteArray,
    )

    private class FakeServer(val port: Int, private val thread: Thread, private val server: ServerSocket) : AutoCloseable {
        override fun close() {
            runCatching { server.close() }
            thread.join(3000)
        }
    }

    private fun withFakeEapiServer(expectedRequests: Int, handler: (Int, RecordedRequest) -> FakeResponse): FakeServer {
        val server = ServerSocket(0)
        val port = server.localPort
        val thread = Thread {
            try {
                repeat(expectedRequests) {
                    val socket = server.accept()
                    try {
                        val req = readHttpRequest(socket)
                        val resp = handler(port, req)
                        writeHttpResponse(socket, resp)
                    } finally {
                        runCatching { socket.close() }
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { server.close() }
            }
        }
        thread.isDaemon = true
        thread.start()
        return FakeServer(port, thread, server)
    }

    private fun readHttpRequest(socket: Socket): RecordedRequest {
        val input = socket.getInputStream()
        val headerBytes = ByteArrayOutputStream()
        var state = 0
        while (true) {
            val b = input.read()
            if (b == -1) break
            headerBytes.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                else -> 0
            }
            if (state == 4) break
        }
        val lines = headerBytes.toString(Charsets.UTF_8.name()).split("\r\n").filter { it.isNotEmpty() }
        val requestLine = lines.firstOrNull().orEmpty().split(" ")
        val method = requestLine.getOrNull(0).orEmpty()
        val path = requestLine.getOrNull(1).orEmpty()
        val headers = LinkedHashMap<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyBuf = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = input.read(bodyBuf, read, contentLength - read)
            if (n <= 0) break
            read += n
        }
        return RecordedRequest(method, path, headers, String(bodyBuf, 0, read, Charsets.UTF_8))
    }

    private fun writeHttpResponse(socket: Socket, resp: FakeResponse) {
        val out = socket.getOutputStream()
        val reason = when (resp.status) {
            200 -> "OK"
            400 -> "Bad Request"
            else -> "Error"
        }
        val head = "HTTP/1.1 ${resp.status} $reason\r\n" +
            "Content-Type: ${resp.contentType}\r\n" +
            "Content-Length: ${resp.body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(resp.body)
        out.flush()
    }

    private fun buildMinimalValidEpub(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """<?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>""".trimIndent().toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """<?xml version="1.0" encoding="utf-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="uid">urn:uuid:1234</dc:identifier>
                    <dc:title>El Quijote</dc:title>
                    <dc:language>es</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="ch1"/></spine>
                </package>""".trimIndent().toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write("<html><body><p>En un lugar de la Mancha</p></body></html>".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
