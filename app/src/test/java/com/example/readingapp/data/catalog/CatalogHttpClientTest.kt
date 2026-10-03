package com.example.readingapp.data.catalog

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest

/**
 * Transport tests driven by a minimal single-connection HTTP server built on
 * [ServerSocket] (java.base only, so it runs on the Android unit-test JVM where
 * com.sun.net.httpserver is unavailable).
 */
class CatalogHttpClientTest {
    private val client = CatalogHttpClient(
        policy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1")),
    )

    @Test fun oversizedBodyFailsWithSizeExceeded() {
        withServer { request, respond ->
            respond(200, ByteArray(10_000) { 'a'.code.toByte() }, emptyList())
        }.use { server ->
            runBlocking {
                val result = client.get("http://127.0.0.1:${server.port}/big", maxBytes = 100)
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
                val result = client.get("http://127.0.0.1:${server.port}/redirect", maxBytes = 1000)
                assertTrue(result is CatalogResult.Failure)
                assertTrue((result as CatalogResult.Failure).error is CatalogError.PolicyViolation)
            }
        }
    }

    @Test fun nonRedirectDisallowedUrlFailsWithPolicyViolation() {
        runBlocking {
            val result = client.get("http://127.0.0.2/x", maxBytes = 1000)
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.PolicyViolation)
        }
    }

    @Test fun paginationContinuationUrlIsValidatedAgainstPolicy() {
        val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
        try {
            val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:1")
            runBlocking {
                val result = catalog.search("x", CatalogPage("http://evil.example.com/books?page=2"))
                assertTrue(result is CatalogResult.Failure)
                assertTrue((result as CatalogResult.Failure).error is CatalogError.PolicyViolation)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun errorBodyReadIsBounded() {
        // A hostile 8 KiB error body must be read up to the cap and stopped there,
        // not fully allocated then truncated (the old readText().take(512) path).
        withServer { request, respond ->
            respond(500, ByteArray(8 * 1024) { 'x'.code.toByte() }, emptyList())
        }.use { server ->
            runBlocking {
                val result = client.get("http://127.0.0.1:${server.port}/err", maxBytes = 1000)
                assertTrue(result is CatalogResult.Failure)
                val error = (result as CatalogResult.Failure).error
                assertTrue(error is CatalogError.Http)
                assertEquals(500, (error as CatalogError.Http).status)
                assertEquals(
                    "error body should be read exactly up to the cap, got ${error.message.length}",
                    CatalogHttpClient.MAX_ERROR_BODY_BYTES,
                    error.message.length,
                )
            }
        }
    }

    @Test fun hashMismatchAcquireRemovesTemporaryFile() {
        withServer { request, respond -> respond(200, "hello".toByteArray(), emptyList()) }.use { server ->
            runBlocking {
                val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                val result = catalog.acquire(
                    CatalogFile(CatalogFormats.EPUB, "http://127.0.0.1:${server.port}/mismatch", hash = sha256("different")),
                ) { _, _ -> }
                assertTrue(result is CatalogResult.Failure)
                assertEquals(0, dir.listFiles()?.size ?: 0)
                dir.deleteRecursively()
            }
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

    @Test fun failedAcquireRemovesTemporaryFile() {
        withServer { request, respond -> respond(404, ByteArray(0), emptyList()) }.use { server ->
            runBlocking {
                val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                val result = catalog.acquire(CatalogFile(CatalogFormats.EPUB, "http://127.0.0.1:${server.port}/missing.epub")) { _, _ -> }
                assertTrue(result is CatalogResult.Failure)
                assertEquals(0, dir.listFiles()?.size ?: 0)
                dir.deleteRecursively()
            }
        }
    }

    @Test fun cancelledAcquireRemovesTemporaryFile() {
        withServer { request, respond ->
            val out = request.getOutputStream()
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
        }.use { server ->
            runBlocking {
                val dir = File.createTempFile("download", "").apply { delete(); mkdirs() }
                val catalog = GutendexCatalog(client, dir, baseUrl = "http://127.0.0.1:${server.port}")
                val job = launch(Dispatchers.IO) {
                    catalog.acquire(CatalogFile(CatalogFormats.EPUB, "http://127.0.0.1:${server.port}/slow")) { _, _ -> }
                }
                delay(300)
                job.cancel()
                job.join()
                assertEquals(0, dir.listFiles()?.size ?: 0)
                dir.deleteRecursively()
            }
        }
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /**
     * Starts a single-connection HTTP server on an ephemeral port and returns a
     * handle exposing that port. The responder receives the accepted [Socket]
     * and a [respond] function that writes a minimal HTTP response.
     */
    private fun withServer(responder: (Socket, (Int, ByteArray, List<Pair<String, String>>) -> Unit) -> Unit): CloseablePort {
        val server = ServerSocket(0)
        val thread = Thread {
            try {
                val socket = server.accept()
                try {
                    readRequest(socket)
                    responder(socket) { status, body, headers ->
                        respond(socket, status, body, headers)
                    }
                } finally {
                    socket.close()
                }
            } catch (_: Exception) {
            } finally {
                server.close()
            }
        }
        thread.isDaemon = true
        thread.start()
        return CloseablePort(server.localPort, thread)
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

    private class CloseablePort(val port: Int, private val thread: Thread) : AutoCloseable {
        override fun close() {
            thread.join(5000)
        }
    }
}
