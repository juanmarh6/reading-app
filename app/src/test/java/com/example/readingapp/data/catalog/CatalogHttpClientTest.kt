package com.example.readingapp.data.catalog

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest

private typealias RespondFn = (Int, ByteArray, List<Pair<String, String>>) -> Unit

/**
 * Transport tests for [CatalogHttpClient] driven by a minimal multi-connection
 * HTTP server built on [ServerSocket].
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

    @Test fun oversizedBodyFailsWithSizeExceeded() {
        withServer { _, respond ->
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
        withServer { _, respond ->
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

    @Test fun errorBodyReadIsBoundedAndTextNeverRetained() {
        val hugeError = ByteArray(10_000) { 'x'.code.toByte() }
        withServer { _, respond ->
            respond(500, hugeError, emptyList())
        }.use { server ->
            runBlocking {
                val result = client.get("http://127.0.0.1:${server.port}/err", maxBytes = 1000, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                val err = (result as CatalogResult.Failure).error
                assertTrue(err is CatalogError.Http)
                assertEquals(500, (err as CatalogError.Http).status)
                assertEquals(CatalogHttpClient.MAX_ERROR_BODY_BYTES, err.bodyBytes)
            }
        }
    }

    @Test fun rateLimitStatusClassifiesAsRateLimit() {
        withServer { _, respond ->
            respond(429, "slow down".toByteArray(), emptyList())
        }.use { server ->
            runBlocking {
                val result = client.get("http://127.0.0.1:${server.port}/limit", maxBytes = 1000, requestId = "r1")
                assertTrue(result is CatalogResult.Failure)
                assertEquals(CatalogErrorKind.RATE_LIMIT, (result as CatalogResult.Failure).error.kind())
            }
        }
    }

    @Test fun downloadVerifiesSha256() {
        withServer { _, respond -> respond(200, "hello".toByteArray(), emptyList()) }.use { server ->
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
        withServer { _, respond -> respond(200, "hello".toByteArray(), emptyList()) }.use { server ->
            runBlocking {
                val target = File.createTempFile("catalog2", ".part")
                val result = client.download("http://127.0.0.1:${server.port}/file2", target, maxBytes = 1000, expectedSha256 = sha256("different"))
                assertTrue(result is CatalogResult.Failure)
                target.delete()
            }
        }
    }

    @Test fun downloadBodyReadTimeoutClassifiesAsNetworkTimeout() {
        val sink = RecordingSink()
        val slowClient = CatalogHttpClient(
            config = CatalogNetworkConfig(
                urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1")),
                readTimeoutMs = 200,
                retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
            ),
            debug = sink,
        )
        withConnections(1) { _, _, socket, _ ->
            val out = socket.getOutputStream()
            // Send valid headers claiming 100 bytes, send only 5 bytes, then stall past readTimeoutMs.
            out.write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\nConnection: close\r\n\r\nhello".toByteArray())
            out.flush()
            Thread.sleep(600)
        }.use { server ->
            runBlocking {
                val target = File.createTempFile("catalog-timeout", ".part")
                val result = slowClient.download("http://127.0.0.1:${server.port}/stalled", target, maxBytes = 1000)
                target.delete()
                assertTrue(result is CatalogResult.Failure)
                val err = (result as CatalogResult.Failure).error
                assertTrue("Expected CatalogError.Network, got $err", err is CatalogError.Network)
                assertEquals(NetworkFailure.TIMEOUT, (err as CatalogError.Network).failure)
            }
        }
    }

    @Test fun timeoutRetrySucceedsOnSecondAttempt() {
        val sink = RecordingSink()
        val logging = retryClient(sink)
        withConnections(2) { _, index, _, respond ->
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
        withConnections(2) { _, _, _, _ -> Thread.sleep(600) }.use { server ->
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
        withServer { _, respond -> respond(500, "boom".toByteArray(), emptyList()) }.use { server ->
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
        withServer { _, _ -> Thread.sleep(1000) }.use { server ->
            runBlocking {
                val job = launch(Dispatchers.IO) {
                    retryClient(sink).get("http://127.0.0.1:${server.port}/slow", maxBytes = 1000, requestId = "r1")
                }
                delay(100)
                job.cancelAndJoin()
                assertTrue(job.isCancelled)
            }
        }
        assertFalse("cancellation must never emit a retry event", sink.events.joinToString("\n").contains("phase=http_retry"))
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
        withServer { _, respond ->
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
        withServer { _, respond ->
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
            assertFalse("response body must not be logged", joined.contains("boom"))
        }
    }

    @Test fun redirectIsLoggedWithSanitizedLocation() {
        val sink = RecordingSink()
        val logging = CatalogHttpClient(
            config = CatalogNetworkConfig(urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1"))),
            debug = sink,
        )
        withServer { _, respond ->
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

    @Test fun postFormDoesNotLeakBodyOrHeadersAndSupportsClientErrorJson() {
        val sink = RecordingSink()
        val logging = CatalogHttpClient(
            config = CatalogNetworkConfig(urlPolicy = UrlPolicy(allowedSchemes = setOf("http"), allowedHosts = setOf("127.0.0.1"))),
            debug = sink,
        )
        withServer { _, respond ->
            respond(400, """{"success":0,"error":"Incorrect email or password"}""".toByteArray(), listOf("Content-Type" to "application/json"))
        }.use { server ->
            runBlocking {
                val res = logging.postForm(
                    url = "http://127.0.0.1:${server.port}/eapi/user/login",
                    formFields = listOf("email" to "secret@example.com", "password" to "super-secret-pw"),
                    maxBytes = 1000,
                    requestId = "req-post",
                    extraHeaders = mapOf("remix-userkey" to "super-secret-token"),
                    acceptClientErrorBody = true,
                )
                assertTrue(res is CatalogResult.Success)
                val response = (res as CatalogResult.Success).value
                assertEquals(400, response.status)
                assertTrue(response.body.toString(Charsets.UTF_8).contains("Incorrect email or password"))
            }
            val joined = sink.events.joinToString("\n")
            assertFalse("password must never leak to logs", joined.contains("super-secret-pw"))
            assertFalse("email must never leak to logs", joined.contains("secret@example.com"))
            assertFalse("auth token must never leak to logs", joined.contains("super-secret-token"))
        }
    }

    private class RecordingSink : CatalogDebug.Sink {
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        override fun log(level: CatalogDebug.Level, message: String) {
            events += "${level.name} $message"
        }
    }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun withServer(responder: (Int, RespondFn) -> Unit): CloseablePort =
        withConnections(1) { port, _, _, respond -> responder(port, respond) }

    private fun withConnections(count: Int, responder: (Int, Int, Socket, RespondFn) -> Unit): CloseablePort {
        val server = ServerSocket(0)
        val port = server.localPort
        val threads = mutableListOf<Thread>()
        val acceptThread = Thread {
            try {
                for (i in 0 until count) {
                    val socket = server.accept()
                    val index = i
                    val handler = Thread {
                        try {
                            readRequest(socket)
                            responder(port, index, socket) { status, body, headers -> respond(socket, status, body, headers) }
                        } catch (_: Exception) {
                        } finally {
                            try { socket.close() } catch (_: Exception) {}
                        }
                    }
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
