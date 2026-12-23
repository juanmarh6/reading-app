package com.example.readingapp.data.catalog

import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * DNS-over-HTTPS (RFC 8484) resolver for catalog HTTP traffic with automatic
 * failover across independent DoH providers (Cloudflare 1.1.1.1 -> Google 8.8.8.8)
 * and graceful fallback to [Dns.SYSTEM].
 *
 * Design guarantees:
 * - Loopback hosts (`localhost`, `127.0.0.1`, `::1`), `.local` names, and raw IP
 *   literals always bypass DoH so local servers and tests never touch external DNS.
 * - Both DoH providers use static bootstrap IP addresses so resolving a domain
 *   never depends on the system DNS resolver.
 * - Successful DoH answers are cached in memory for [cacheTtlMs] (default 5 min)
 *   to keep catalog searches and downloads fast. Failures are never cached.
 * - When [enabled] returns `false`, DoH and its cache are bypassed immediately
 *   and lookups go straight to [systemDns].
 */
class CatalogDohDns internal constructor(
    private val enabled: () -> Boolean,
    private val resolvers: List<Pair<String, Dns>>,
    private val systemDns: Dns = Dns.SYSTEM,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val cacheTtlMs: Long = DEFAULT_CACHE_TTL_MS,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
) : Dns {

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    override fun lookup(hostname: String): List<InetAddress> {
        val normalized = hostname.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) {
            throw UnknownHostException("empty hostname")
        }
        if (shouldBypassDoh(normalized) || !enabled()) {
            return systemDns.lookup(hostname)
        }

        val now = clockMs()
        val cached = cache[normalized]
        if (cached != null && now < cached.expiresAtMs && cached.addresses.isNotEmpty()) {
            return cached.addresses
        }

        var lastError: UnknownHostException? = null
        for ((providerName, resolver) in resolvers) {
            try {
                val resolved = resolver.lookup(normalized)
                if (resolved.isNotEmpty()) {
                    trimCacheIfNeeded()
                    cache[normalized] = CacheEntry(resolved, now + cacheTtlMs)
                    debug.log(
                        CatalogDebug.Level.INFO,
                        CatalogDebug.event(
                            "phase" to "dns_doh_ok",
                            "provider" to providerName,
                            "host" to normalized,
                            "count" to resolved.size,
                        ),
                    )
                    return resolved
                }
            } catch (e: UnknownHostException) {
                lastError = e
                debug.log(
                    CatalogDebug.Level.WARN,
                    CatalogDebug.event(
                        "phase" to "dns_doh_miss",
                        "provider" to providerName,
                        "host" to normalized,
                    ),
                )
            } catch (e: Exception) {
                lastError = UnknownHostException("DoH $providerName failed for $normalized").apply { initCause(e) }
                debug.log(
                    CatalogDebug.Level.WARN,
                    CatalogDebug.event(
                        "phase" to "dns_doh_error",
                        "provider" to providerName,
                        "host" to normalized,
                        "exception" to CatalogDebug.describeThrowable(e),
                    ),
                )
            }
        }

        // Fall back to system DNS so captive portals / private networks / DoH-blocked
        // environments keep working cleanly when DoH endpoints are unreachable.
        return try {
            systemDns.lookup(hostname)
        } catch (systemError: UnknownHostException) {
            throw lastError?.let { dohErr ->
                systemError.apply { addSuppressed(dohErr) }
            } ?: systemError
        }
    }

    fun clearCache() {
        cache.clear()
    }

    private fun trimCacheIfNeeded() {
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val now = clockMs()
            cache.entries.removeIf { it.value.expiresAtMs <= now }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.clear()
            }
        }
    }

    companion object {
        const val DEFAULT_CACHE_TTL_MS = 5L * 60 * 1000
        private const val MAX_CACHE_ENTRIES = 128
        private const val BOOTSTRAP_TIMEOUT_MS = 4_000L

        private val IPV4_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

        private val globalEnabled = AtomicBoolean(true)

        fun isGlobalEnabled(): Boolean = globalEnabled.get()

        fun setGlobalEnabled(enabled: Boolean) {
            val changed = globalEnabled.getAndSet(enabled) != enabled
            if (changed && !enabled) {
                // Clear DoH cache when the user disables DoH so subsequent lookups reflect system DNS.
                global.clearCache()
            }
        }

        /** Shared production DoH resolver used by catalog clients when enabled. */
        val global: CatalogDohDns by lazy {
            CatalogDohDns(
                enabled = { globalEnabled.get() },
                resolvers = buildDefaultResolvers(),
            )
        }

        internal fun shouldBypassDoh(normalizedHost: String): Boolean {
            if (normalizedHost == "localhost" || normalizedHost.endsWith(".localhost") || normalizedHost.endsWith(".local")) {
                return true
            }
            if (normalizedHost.contains(':')) return true // IPv6 literal
            if (IPV4_REGEX.matches(normalizedHost)) return true // IPv4 literal
            return false
        }

        internal fun buildDefaultResolvers(
            bootstrapClient: OkHttpClient = defaultBootstrapClient(),
        ): List<Pair<String, Dns>> = listOf(
            "cloudflare" to DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
                .bootstrapDnsHosts(
                    InetAddress.getByName("1.1.1.1"),
                    InetAddress.getByName("1.0.0.1"),
                )
                .includeIPv6(false)
                .build(),
            "google" to DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url("https://dns.google/dns-query".toHttpUrl())
                .bootstrapDnsHosts(
                    InetAddress.getByName("8.8.8.8"),
                    InetAddress.getByName("8.8.4.4"),
                )
                .includeIPv6(false)
                .build(),
        )

        private fun defaultBootstrapClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(BOOTSTRAP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(BOOTSTRAP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(BOOTSTRAP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
