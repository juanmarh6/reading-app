package com.example.readingapp.data.catalog

import com.example.readingapp.OpenLibraryHttpTransport
import com.example.readingapp.OpenLibraryUrlPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/**
 * Lightweight OpenLibrary bridge used by [LibgenCatalog] for two purposes:
 *  1. Popularity hints (`edition_count` + pre-matched `cover_i`) fetched in
 *     parallel with LibGen search so popular editions rank first with zero
 *     extra search latency.
 *  2. Per-item cover image fetching via OpenLibrary (`covers.openlibrary.org`
 *     by `cover_i`, ISBN, or title/author search), matching the library's own
 *     cover pipeline whenever LibGen serves empty/missing thumbnails.
 */
internal class OpenLibraryCatalogEnricher(
    private val transport: OpenLibraryHttpTransport = OpenLibraryHttpTransport(
        urlPolicy = OpenLibraryUrlPolicy.PRODUCTION,
        connectTimeoutMs = 3_000,
        readTimeoutMs = 4_500,
    ),
    private val baseUrl: String = "https://openlibrary.org",
    private val coversBaseUrl: String = "https://covers.openlibrary.org",
) {
    private val directCoverSemaphore = Semaphore(6)
    private val searchFallbackSemaphore = Semaphore(3)
    private val lookupCacheLock = Any()
    private val titleCoverIdCache = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean =
            size > MAX_TITLE_LOOKUP_CACHE
    }

    data class PopularityHint(
        val title: String,
        val titleTokens: Set<String>,
        val authorTokens: Set<String>,
        val editionCount: Int,
        val coverId: Int?,
        val isbns: Set<String>,
    )

    /**
     * Fetches top popular works from OpenLibrary sorted by edition count.
     * Best-effort: returns an empty list on any timeout or transport error so
     * LibGen search is never blocked by OpenLibrary availability.
     */
    suspend fun fetchPopularityHints(query: CatalogSearchQuery): List<PopularityHint> = withContext(Dispatchers.IO) {
        try {
            val url = buildHintsUrl(query) ?: return@withContext emptyList()
            val payload = transport.getResponse(url, MAX_JSON_BYTES) ?: return@withContext emptyList()
            val docs = parseHints(payload.bytes.toString(Charsets.UTF_8))
            if (docs.isNotEmpty() || query.languageFilter == null) return@withContext docs
            // If language-scoped subject search was sparse, retry without language restriction for popularity hints.
            val fallbackUrl = buildHintsUrl(query.copy(languageFilter = null)) ?: return@withContext emptyList()
            if (fallbackUrl == url) return@withContext emptyList()
            val fallbackPayload = transport.getResponse(fallbackUrl, MAX_JSON_BYTES) ?: return@withContext emptyList()
            parseHints(fallbackPayload.bytes.toString(Charsets.UTF_8))
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Matches a LibGen search item against pre-fetched OpenLibrary popularity hints. */
    fun matchHint(
        title: String,
        authors: List<String>,
        isbns: List<String>,
        hints: List<PopularityHint>,
    ): PopularityHint? {
        if (hints.isEmpty()) return null
        val normalizedIsbns = isbns.mapNotNull(CatalogSearchNormalization::normalizeIsbn).toSet()
        if (normalizedIsbns.isNotEmpty()) {
            hints.firstOrNull { hint -> hint.isbns.any { it in normalizedIsbns } }?.let { return it }
        }
        val itemTitleTokens = tokenize(title)
        if (itemTitleTokens.isEmpty()) return null
        val itemAuthorTokens = tokenize(authors.joinToString(" "))

        var best: PopularityHint? = null
        var bestScore = 0.0
        for (hint in hints) {
            val titleScore = tokenSimilarity(itemTitleTokens, hint.titleTokens)
            if (titleScore < 0.55) continue
            val authorScore = if (itemAuthorTokens.isEmpty() || hint.authorTokens.isEmpty()) 0.5
            else tokenSimilarity(itemAuthorTokens, hint.authorTokens)
            val combined = titleScore * 0.72 + authorScore * 0.28
            if (combined >= 0.62 && combined > bestScore) {
                bestScore = combined
                best = hint
            }
        }
        return best
    }

    /**
     * Fetches cover image bytes from OpenLibrary using the strongest available key:
     * pre-matched [preMatchedCoverId] -> ISBN cover -> OpenLibrary title/author lookup.
     */
    suspend fun fetchCoverBytes(
        preMatchedCoverId: Int?,
        isbns: List<String>,
        title: String,
        authors: List<String>,
    ): ByteArray? =
        fetchDirectCoverBytes(preMatchedCoverId, isbns)
            ?: fetchSearchFallbackCoverBytes(title, authors)

    /**
     * Fast direct CDN cover lookup by pre-matched OpenLibrary `cover_i` or ISBN.
     * Uses its own concurrency pool so it never stalls behind slower search lookups.
     */
    suspend fun fetchDirectCoverBytes(
        preMatchedCoverId: Int?,
        isbns: List<String>,
    ): ByteArray? {
        if ((preMatchedCoverId == null || preMatchedCoverId <= 0) && isbns.isEmpty()) return null
        return directCoverSemaphore.withPermit {
            withContext(Dispatchers.IO) {
                try {
                    if (preMatchedCoverId != null && preMatchedCoverId > 0) {
                        fetchValidImage("${coversBaseUrl.trimEnd('/')}/b/id/$preMatchedCoverId-M.jpg?default=false")
                            ?.let { return@withContext it }
                    }
                    for (isbn in isbns.take(2)) {
                        val clean = CatalogSearchNormalization.normalizeIsbn(isbn) ?: continue
                        fetchValidImage("${coversBaseUrl.trimEnd('/')}/b/isbn/${encode(clean)}-M.jpg?default=false")
                            ?.let { return@withContext it }
                    }
                    null
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    /**
     * Fallback cover resolution via OpenLibrary `/search.json` title/author lookup.
     * Results (including misses) are LRU-cached to avoid repeated search queries.
     */
    suspend fun fetchSearchFallbackCoverBytes(
        title: String,
        authors: List<String>,
    ): ByteArray? {
        val cacheKey = "${cleanQueryText(title, 100).lowercase(Locale.ROOT)}\u0000${cleanAuthor(authors.firstOrNull().orEmpty()).lowercase(Locale.ROOT)}"
        val cachedCoverId = synchronized(lookupCacheLock) { titleCoverIdCache[cacheKey] }
        if (cachedCoverId != null) {
            if (cachedCoverId <= 0) return null
            return fetchDirectCoverBytes(cachedCoverId, emptyList())
        }

        val lookedUpCoverId = searchFallbackSemaphore.withPermit {
            withContext(Dispatchers.IO) {
                try {
                    lookupCoverIdByTitleAuthor(title, authors)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    null
                }
            }
        }

        synchronized(lookupCacheLock) {
            titleCoverIdCache[cacheKey] = lookedUpCoverId ?: -1
        }
        if (lookedUpCoverId == null || lookedUpCoverId <= 0) return null
        return fetchDirectCoverBytes(lookedUpCoverId, emptyList())
    }

    private suspend fun lookupCoverIdByTitleAuthor(title: String, authors: List<String>): Int? {
        val cleanTitle = cleanQueryText(title, 100)
        if (cleanTitle.length < 2) return null
        val root = baseUrl.trimEnd('/')
        val primaryAuthor = cleanAuthor(authors.firstOrNull().orEmpty())

        val docs = if (primaryAuthor.isNotBlank()) {
            val withAuthor = fetchSearchDocs(
                "$root/search.json?title=${encode(cleanTitle)}&author=${encode(primaryAuthor)}&fields=title,author_name,cover_i,edition_count&limit=5",
            )
            withAuthor.ifEmpty {
                fetchSearchDocs("$root/search.json?title=${encode(cleanTitle)}&fields=title,author_name,cover_i,edition_count&limit=5")
            }
        } else {
            fetchSearchDocs("$root/search.json?title=${encode(cleanTitle)}&fields=title,author_name,cover_i,edition_count&limit=5")
        }

        val candidates = docs.filter { it.coverId != null && it.coverId > 0 }
        if (candidates.isEmpty()) return null
        return matchHint(title, authors, emptyList(), candidates)?.coverId
    }

    private suspend fun fetchSearchDocs(url: String): List<PopularityHint> {
        val payload = transport.getResponse(url, MAX_JSON_BYTES) ?: return emptyList()
        return parseHints(payload.bytes.toString(Charsets.UTF_8))
    }

    private suspend fun fetchValidImage(url: String): ByteArray? {
        val payload = transport.getResponse(url, MAX_COVER_BYTES) ?: return null
        if (!payload.contentType.startsWith("image/")) return null
        if (payload.bytes.size < MIN_VALID_IMAGE_BYTES) return null
        return payload.bytes
    }

    internal fun buildHintsUrl(query: CatalogSearchQuery): String? {
        val root = baseUrl.trimEnd('/')
        val fields = "title,author_name,cover_i,edition_count,isbn"
        val olLang = query.languageFilter?.let(ISO_639_1_TO_OL_LANG::get)
        val langParam = olLang?.let { "&language=$it" }.orEmpty()
        return when (query.field) {
            CatalogSearchField.GENRE -> {
                val raw = (query.value as? CatalogSearchValue.Text)?.normalized ?: return null
                val preset = LibgenGenres.match(raw)
                val subject = preset?.openLibrarySubject ?: cleanQueryText(raw, 80)
                if (subject.isBlank()) null
                else "$root/search.json?subject=${encode(subject)}$langParam&sort=editions&fields=$fields&limit=20"
            }
            CatalogSearchField.TITLE -> {
                val raw = (query.value as? CatalogSearchValue.Text)?.normalized ?: return null
                val clean = cleanQueryText(raw, 100)
                if (clean.isBlank()) null
                else "$root/search.json?title=${encode(clean)}$langParam&sort=editions&fields=$fields&limit=15"
            }
            CatalogSearchField.AUTHOR -> {
                val raw = (query.value as? CatalogSearchValue.Text)?.normalized ?: return null
                val clean = cleanQueryText(raw, 80)
                if (clean.isBlank()) null
                else "$root/search.json?author=${encode(clean)}$langParam&sort=editions&fields=$fields&limit=15"
            }
            CatalogSearchField.ALL -> {
                val raw = (query.value as? CatalogSearchValue.Text)?.normalized ?: return null
                val clean = cleanQueryText(raw, 100)
                if (clean.isBlank()) null
                else "$root/search.json?q=${encode(clean)}$langParam&sort=editions&fields=$fields&limit=15"
            }
            CatalogSearchField.ISBN -> {
                val isbn = (query.value as? CatalogSearchValue.Isbn)?.canonical ?: return null
                "$root/search.json?isbn=${encode(isbn)}&fields=$fields&limit=5"
            }
            CatalogSearchField.YEAR, CatalogSearchField.LANGUAGE -> null
        }
    }

    internal fun parseHints(jsonText: String): List<PopularityHint> {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
        val docs = root.optJSONArray("docs") ?: return emptyList()
        val result = ArrayList<PopularityHint>(docs.length())
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val title = doc.optString("title").trim()
            if (title.isBlank()) continue
            val authors = doc.optJSONArray("author_name")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf(String::isNotBlank) }
            }.orEmpty()
            val isbns = doc.optJSONArray("isbn")?.let { arr ->
                (0 until minOf(arr.length(), 10))
                    .mapNotNull { idx -> CatalogSearchNormalization.normalizeIsbn(arr.optString(idx)) }
                    .toSet()
            }.orEmpty()
            result.add(
                PopularityHint(
                    title = title,
                    titleTokens = tokenize(title),
                    authorTokens = tokenize(authors.joinToString(" ")),
                    editionCount = doc.optInt("edition_count", 0).coerceAtLeast(0),
                    coverId = doc.optInt("cover_i", 0).takeIf { it > 0 },
                    isbns = isbns,
                ),
            )
        }
        return result
    }

    private fun tokenize(value: String): Set<String> =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .toSet()

    private fun tokenSimilarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.intersect(b).size.toDouble()
        val jaccard = inter / a.union(b).size.toDouble()
        val containment = inter / minOf(a.size, b.size).toDouble()
        return maxOf(jaccard, containment * 0.85)
    }

    private fun cleanQueryText(raw: String, maxLen: Int): String =
        raw.replace(Regex("[;:()\\[\\]{}\"]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(maxLen)

    private fun cleanAuthor(raw: String): String =
        cleanQueryText(raw.substringBefore(';').substringBefore('&').replace(',', ' '), 60)

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    companion object {
        private const val MAX_JSON_BYTES = 512 * 1024
        private const val MAX_COVER_BYTES = 2 * 1024 * 1024
        private const val MIN_VALID_IMAGE_BYTES = 256
        private const val MAX_TITLE_LOOKUP_CACHE = 200

        private val ISO_639_1_TO_OL_LANG = mapOf(
            "es" to "spa",
            "en" to "eng",
            "fr" to "fre",
            "de" to "ger",
            "it" to "ita",
            "pt" to "por",
        )
    }
}
