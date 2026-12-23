package com.example.readingapp.data.catalog

import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class CatalogDohDnsTest {

    private val silentSink = CatalogDebug.Sink { _, _ -> }

    private fun fakeDns(fn: (String) -> List<InetAddress>): Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = fn(hostname)
    }

    @Test
    fun `bypasses DoH for loopback, local domains, and IP literals`() {
        val dohHits = AtomicInteger(0)
        val systemHits = AtomicInteger(0)
        val loopback = listOf(InetAddress.getByName("127.0.0.1"))

        val dns = CatalogDohDns(
            enabled = { true },
            resolvers = listOf(
                "primary" to fakeDns {
                    dohHits.incrementAndGet()
                    loopback
                },
            ),
            systemDns = fakeDns {
                systemHits.incrementAndGet()
                loopback
            },
            debug = silentSink,
        )

        assertEquals(loopback, dns.lookup("127.0.0.1"))
        assertEquals(loopback, dns.lookup("localhost"))
        assertEquals(loopback, dns.lookup("printer.local"))
        assertEquals(loopback, dns.lookup("::1"))
        assertEquals("DoH must never be called for loopback/local/IP literals", 0, dohHits.get())
        assertEquals(4, systemHits.get())
    }

    @Test
    fun `uses primary DoH resolver and caches within TTL, then refreshes after expiry`() {
        val now = AtomicLong(1_000L)
        val primaryHits = AtomicInteger(0)
        val expected = listOf(InetAddress.getByName("179.43.167.164"))

        val dns = CatalogDohDns(
            enabled = { true },
            resolvers = listOf(
                "cloudflare" to fakeDns {
                    primaryHits.incrementAndGet()
                    expected
                },
            ),
            systemDns = fakeDns { throw UnknownHostException("ISP blocked") },
            clockMs = { now.get() },
            cacheTtlMs = 60_000L,
            debug = silentSink,
        )

        assertEquals(expected, dns.lookup("libgen.li"))
        assertEquals(expected, dns.lookup("LIBGEN.LI"))
        assertEquals("second lookup within TTL should hit cache", 1, primaryHits.get())

        now.addAndGet(60_001L)
        assertEquals(expected, dns.lookup("libgen.li"))
        assertEquals("lookup after TTL expiry should refresh via DoH", 2, primaryHits.get())
    }

    @Test
    fun `fails over from primary to secondary DoH resolver and falls back to system DNS when all DoH fail`() {
        val primaryHits = AtomicInteger(0)
        val secondaryHits = AtomicInteger(0)
        val systemHits = AtomicInteger(0)
        val secondaryIp = listOf(InetAddress.getByName("179.43.167.165"))
        val systemIp = listOf(InetAddress.getByName("101.99.89.48"))

        val failoverDns = CatalogDohDns(
            enabled = { true },
            resolvers = listOf(
                "cloudflare" to fakeDns {
                    primaryHits.incrementAndGet()
                    throw UnknownHostException("cloudflare unreachable")
                },
                "google" to fakeDns {
                    secondaryHits.incrementAndGet()
                    secondaryIp
                },
            ),
            systemDns = fakeDns {
                systemHits.incrementAndGet()
                systemIp
            },
            debug = silentSink,
        )

        assertEquals(secondaryIp, failoverDns.lookup("libgen.bz"))
        assertEquals(1, primaryHits.get())
        assertEquals(1, secondaryHits.get())
        assertEquals(0, systemHits.get())

        val fallbackDns = CatalogDohDns(
            enabled = { true },
            resolvers = listOf(
                "cloudflare" to fakeDns { throw UnknownHostException("blocked") },
                "google" to fakeDns { throw RuntimeException("network down") },
            ),
            systemDns = fakeDns {
                systemHits.incrementAndGet()
                systemIp
            },
            debug = silentSink,
        )

        assertEquals(systemIp, fallbackDns.lookup("libgen.vg"))
        assertEquals(1, systemHits.get())
    }

    @Test
    fun `disabling DoH bypasses resolvers and cache immediately`() {
        val enabled = AtomicBoolean(true)
        val dohHits = AtomicInteger(0)
        val systemHits = AtomicInteger(0)
        val dohIp = listOf(InetAddress.getByName("179.43.167.164"))
        val sysIp = listOf(InetAddress.getByName("101.99.89.48"))

        val dns = CatalogDohDns(
            enabled = { enabled.get() },
            resolvers = listOf("cloudflare" to fakeDns { dohHits.incrementAndGet(); dohIp }),
            systemDns = fakeDns { systemHits.incrementAndGet(); sysIp },
            debug = silentSink,
        )

        assertEquals(dohIp, dns.lookup("libgen.li"))
        assertEquals(1, dohHits.get())
        assertEquals(0, systemHits.get())

        enabled.set(false)
        assertEquals(sysIp, dns.lookup("libgen.li"))
        assertEquals(1, dohHits.get())
        assertEquals(1, systemHits.get())
    }

    @Test
    fun `default production DoH resolver builder initializes Cloudflare and Google resolvers`() {
        val resolvers = CatalogDohDns.buildDefaultResolvers()
        assertEquals(listOf("cloudflare", "google"), resolvers.map { it.first })
        assertTrue(CatalogDohDns.shouldBypassDoh("127.0.0.1"))
        assertTrue(CatalogDohDns.shouldBypassDoh("localhost"))
        assertFalse(CatalogDohDns.shouldBypassDoh("libgen.li"))
    }

    @Test
    fun `CatalogHttpClient uses injected DoH DNS to resolve synthetic hostname to loopback server`() = runBlocking {
        val server = ServerSocket(0)
        val port = server.localPort
        val receivedHostHeader = StringBuilder()
        val thread = Thread {
            try {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.startsWith("Host:", ignoreCase = true)) {
                            receivedHostHeader.append(line)
                        }
                        if (line.isEmpty()) break
                    }
                    val body = """{"doh":"ok"}"""
                    val reply = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    socket.getOutputStream().write(reply.toByteArray(Charsets.UTF_8))
                    socket.getOutputStream().flush()
                }
            } catch (_: Exception) {
            } finally {
                runCatching { server.close() }
            }
        }.apply { isDaemon = true; start() }

        val dohLookups = AtomicInteger(0)
        val customDns = CatalogDohDns(
            enabled = { true },
            resolvers = listOf(
                "mock-doh" to fakeDns { host ->
                    if (host == "mirror.example.test") {
                        dohLookups.incrementAndGet()
                        listOf(InetAddress.getByName("127.0.0.1"))
                    } else {
                        throw UnknownHostException(host)
                    }
                },
            ),
            systemDns = fakeDns { throw UnknownHostException("system DNS blocked") },
            debug = silentSink,
        )

        val client = CatalogHttpClient(
            config = CatalogNetworkConfig(
                urlPolicy = UrlPolicy(
                    allowedSchemes = setOf("http"),
                    allowedHosts = setOf("mirror.example.test"),
                ),
                dns = customDns,
            ),
            debug = silentSink,
        )

        try {
            val result = client.get("http://mirror.example.test:$port/ping", maxBytes = 1024, requestId = "doh-e2e")
            assertTrue("Expected Success via custom DoH DNS, got $result", result is CatalogResult.Success)
            assertEquals("""{"doh":"ok"}""", (result as CatalogResult.Success).value.body.toString(Charsets.UTF_8))
            assertEquals(1, dohLookups.get())
            assertTrue("Host header must preserve original domain name", receivedHostHeader.toString().contains("mirror.example.test"))
        } finally {
            runCatching { server.close() }
            thread.join(3_000)
        }
    }
}
