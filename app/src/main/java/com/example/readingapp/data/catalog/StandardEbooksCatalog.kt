package com.example.readingapp.data.catalog

import com.example.readingapp.data.EpubBookParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Standard Ebooks catalog adapter against the public web catalog at
 * `https://standardebooks.org` (HTML `/ebooks?query=...` discovery, per-work
 * `/ebooks/<author>/<slug>` resolution, cover loading, and direct `.epub`
 * acquisition validated with [EpubBookParser.requireValidEpub]).
 *
 * Uses the public web catalog rather than `/feeds/opds` (which requires a
 * Patrons Circle login). All Standard Ebooks editions are US public-domain
 * English editions formatted as EPUB.
 */
class StandardEbooksCatalog internal constructor(
    private val http: CatalogHttpClient,
    private val downloadDir: File,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
    private val coverHttp: CatalogHttpClient = http,
    private val coverDiskCache: CatalogCoverDiskCache?,
) : CatalogAdapter {

    constructor(
        http: CatalogHttpClient,
        downloadDir: File,
        baseUrl: String = DEFAULT_BASE_URL,
        debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
        coverHttp: CatalogHttpClient = coverHttpClient(),
    ) : this(
        http = http,
        downloadDir = downloadDir,
        baseUrl = baseUrl,
        debug = debug,
        coverHttp = coverHttp,
        coverDiskCache = CatalogCoverDiskCache(File(downloadDir, "catalog_covers")),
    )

    private val normalizedBaseUrl: String = baseUrl.trimEnd('/')

    private data class CachedWork(
        val workId: String,
        val title: String,
        val authors: List<String>,
        val coverUrl: String?,
    )

    private data class ResolvedResource(
        val url: String,
        val mediaType: String,
    )

    private data class PageContinuation(
        val query: CatalogSearchQuery,
        val nextUrl: String,
    )

    private sealed interface CoverFetchOutcome {
        data class Found(val bytes: ByteArray) : CoverFetchOutcome
        data object Missing : CoverFetchOutcome
        data object LeaderCancelled : CoverFetchOutcome
    }

    private val cachedWorks = ConcurrentHashMap<String, CachedWork>()
    private val locations = ConcurrentHashMap<String, ResolvedResource>()
    private val pageContinuations = ConcurrentHashMap<String, PageContinuation>()
    private val coverUrls = ConcurrentHashMap<String, String>()
    private val coverCacheLock = Any()
    private val coverCache = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean =
            size > MAX_COVER_CACHE_ENTRIES
    }
    private val missingCovers = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_CACHED_ITEMS
    }
    private val inFlightCovers = ConcurrentHashMap<String, CompletableDeferred<CoverFetchOutcome>>()

    override val source: CatalogSource = CatalogSource(CatalogSourceId.STANDARD_EBOOKS, "Standard Ebooks")

    override val capabilities: CatalogCapabilities = CatalogCapabilities(
        search = true,
        resolve = true,
        acquire = true,
        supportedFormats = setOf(CatalogFormats.EPUB),
        searchFields = CatalogSearchCapabilities(
            setOf(
                CatalogSearchField.ALL,
                CatalogSearchField.TITLE,
                CatalogSearchField.AUTHOR,
                CatalogSearchField.GENRE,
            ),
        ),
    )

    override suspend fun search(
        query: CatalogSearchQuery,
        page: CatalogPage?,
        requestId: String,
    ): CatalogResult<CatalogPageResult> {
        val started = System.nanoTime()
        if (!capabilities.searchFields.supports(query.field)) {
            return CatalogResult.Failure(CatalogError.UnsupportedField(query.field, source.id))
        }

        val requestUrl = if (page != null) {
            val continuation = pageContinuations[page.token]
            if (continuation == null || continuation.query != query) {
                return CatalogResult.Failure(CatalogError.UnresolvedPage(page.token))
            }
            continuation.nextUrl
        } else {
            "$normalizedBaseUrl${buildSearchPath(query)}"
        }

        val response = when (val result = http.get(requestUrl, MAX_HTML_BYTES, requestId)) {
            is CatalogResult.Failure -> return result
            is CatalogResult.Success -> result.value
        }

        val html = response.body.toString(Charsets.UTF_8)
        val parsed = try {
            parseSearchPage(html)
        } catch (e: StandardEbooksParseException) {
            debug.log(
                CatalogDebug.Level.WARN,
                CatalogDebug.event(
                    "phase" to "standard_ebooks_parse_error",
                    "requestId" to requestId,
                    "reason" to CatalogDebug.sanitizeMessage(e.message ?: "parse error"),
                    "durationMs" to ((System.nanoTime() - started) / 1_000_000),
                ),
            )
            return CatalogResult.Failure(CatalogError.Parse(e.message ?: "invalid Standard Ebooks HTML"))
        }

        trimCacheIfNeeded()
        val seenIds = HashSet<String>()
        val works = parsed.items.mapNotNull { item ->
            if (!seenIds.add(item.workId)) return@mapNotNull null
            val resolvedCoverUrl = item.coverPath?.let { resolveUrl(requestUrl, it) }
            cachedWorks[item.workId] = CachedWork(
                workId = item.workId,
                title = item.title,
                authors = item.authors,
                coverUrl = resolvedCoverUrl,
            )
            val coverId = resolvedCoverUrl?.let { registerCover(item.workId, it) }
            CatalogWork(
                sourceId = CatalogSourceId.STANDARD_EBOOKS,
                id = item.workId,
                title = item.title,
                authors = item.authors.map { CatalogAuthor(it) },
                formatLabel = "EPUB",
                year = null,
                language = "en",
                sizeLabel = null,
                coverId = coverId,
            )
        }

        val nextPage = parsed.nextPageHref?.let { href ->
            val resolvedNextUrl = resolveUrl(requestUrl, href)
            if (resolvedNextUrl != null) {
                val token = opaqueToken(
                    "page",
                    source.id.value,
                    query.field.name,
                    query.value.toString(),
                    query.languageFilter.orEmpty(),
                    resolvedNextUrl,
                )
                pageContinuations[token] = PageContinuation(query, resolvedNextUrl)
                CatalogPage(token)
            } else {
                null
            }
        }

        debug.log(
            CatalogDebug.Level.INFO,
            CatalogDebug.event(
                "phase" to "standard_ebooks_search_done",
                "requestId" to requestId,
                "works" to works.size,
                "hasNext" to (nextPage != null),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ),
        )
        return CatalogResult.Success(CatalogPageResult(works, nextPage))
    }

    override suspend fun resolveWork(workId: String, requestId: String): CatalogResult<CatalogWorkDetail> {
        val normalizedWorkId = normalizeWorkId(workId)
            ?: return CatalogResult.Failure(CatalogError.Parse("invalid Standard Ebooks work id"))

        val detailUrl = "$normalizedBaseUrl/ebooks/$normalizedWorkId"
        val response = when (val result = http.get(detailUrl, MAX_HTML_BYTES, requestId)) {
            is CatalogResult.Failure -> return result
            is CatalogResult.Success -> result.value
        }

        val html = response.body.toString(Charsets.UTF_8)
        val parsed = try {
            parseWorkDetailPage(html)
        } catch (e: StandardEbooksParseException) {
            return CatalogResult.Failure(CatalogError.Parse(e.message ?: "invalid Standard Ebooks detail HTML"))
        }

        val cached = cachedWorks[normalizedWorkId]
        val title = parsed.title?.takeIf(String::isNotBlank)
            ?: cached?.title
            ?: return CatalogResult.Failure(CatalogError.Parse("missing title on Standard Ebooks work page"))
        val authors = parsed.authors.ifEmpty { cached?.authors.orEmpty() }
        val resolvedCoverUrl = parsed.coverPath?.let { resolveUrl(detailUrl, it) } ?: cached?.coverUrl
        val coverId = resolvedCoverUrl?.let { registerCover(normalizedWorkId, it) }

        val files = parsed.epubHref?.let { href ->
            val downloadUrl = resolveUrl(detailUrl, href)
            if (downloadUrl != null) {
                val locationId = opaqueToken("loc", normalizedWorkId, downloadUrl)
                locations[locationId] = ResolvedResource(downloadUrl, CatalogFormats.EPUB)
                listOf(
                    CatalogFile(
                        mediaType = CatalogFormats.EPUB,
                        sizeBytes = null,
                        hash = null,
                        locations = listOf(CatalogLocation(id = locationId, displayLabel = "EPUB")),
                    ),
                )
            } else {
                emptyList()
            }
        }.orEmpty()

        val work = CatalogWork(
            sourceId = CatalogSourceId.STANDARD_EBOOKS,
            id = normalizedWorkId,
            title = title,
            authors = authors.map { CatalogAuthor(it) },
            formatLabel = "EPUB",
            year = null,
            language = "en",
            sizeLabel = null,
            coverId = coverId,
        )

        val edition = CatalogEdition(
            sourceId = CatalogSourceId.STANDARD_EBOOKS,
            id = normalizedWorkId,
            workId = normalizedWorkId,
            title = title,
            authors = authors.map { CatalogAuthor(it) },
            languages = listOf("en"),
            identifiers = listOf(CatalogIdentifier(IdentifierScheme.OTHER, normalizedWorkId)),
            publisher = "Standard Ebooks",
            year = null,
            description = parsed.description,
            coverId = coverId,
            files = files,
            copyright = CopyrightStatus.PUBLIC_DOMAIN,
            downloadCount = null,
            rightsJurisdiction = null,
        )

        return CatalogResult.Success(CatalogWorkDetail(work, listOf(edition)))
    }

    override suspend fun acquire(
        location: CatalogLocation,
        onProgress: (Long, Long?) -> Unit,
    ): CatalogResult<AcquiredFile> {
        val resolved = locations[location.id]
            ?: return CatalogResult.Failure(CatalogError.UnresolvedLocation(location.id))
        if (resolved.mediaType != CatalogFormats.EPUB) {
            return CatalogResult.Failure(CatalogError.NotEligible("unsupported media type: ${resolved.mediaType}"))
        }

        if (!downloadDir.exists()) downloadDir.mkdirs()
        val tempFile = File(downloadDir, "standard-ebooks-${UUID.randomUUID()}.epub")
        val downloaded = try {
            http.download(resolved.url, tempFile, CatalogLimits.MAX_EPUB_BYTES, onProgress = onProgress)
        } catch (c: CancellationException) {
            tempFile.delete()
            throw c
        }

        return when (downloaded) {
            is CatalogResult.Failure -> {
                tempFile.delete()
                downloaded
            }
            is CatalogResult.Success -> {
                val fileResult = downloaded.value
                val contentType = fileResult.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                val validEpub = contentType != "text/html" && runCatching {
                    EpubBookParser.requireValidEpub(tempFile)
                    true
                }.getOrDefault(false)
                if (!validEpub) {
                    tempFile.delete()
                    CatalogResult.Failure(CatalogError.Parse("downloaded payload is not a valid EPUB file"))
                } else {
                    CatalogResult.Success(
                        AcquiredFile(
                            file = tempFile,
                            mediaType = CatalogFormats.EPUB,
                            bytes = fileResult.bytes,
                            hash = fileResult.sha256,
                        ),
                    )
                }
            }
        }
    }

    override suspend fun fetchCover(coverId: String): ByteArray? {
        synchronized(coverCacheLock) {
            coverCache[coverId]?.let { return it }
            if (missingCovers.containsKey(coverId)) return null
        }

        val url = coverUrls[coverId] ?: return null

        if (coverDiskCache != null) {
            val diskBytes = withContext(Dispatchers.IO) { coverDiskCache.get(coverId) }
            if (diskBytes != null && isLikelyImageBytes(diskBytes)) {
                return cacheCoverInMemory(coverId, diskBytes)
            }
        }

        while (true) {
            currentCoroutineContext().ensureActive()
            val mine = CompletableDeferred<CoverFetchOutcome>()
            val existing = inFlightCovers.putIfAbsent(coverId, mine)
            if (existing != null) {
                return when (val outcome = existing.await()) {
                    is CoverFetchOutcome.Found -> outcome.bytes
                    CoverFetchOutcome.Missing -> null
                    CoverFetchOutcome.LeaderCancelled -> continue
                }
            }

            try {
                val resolved = fetchCoverFromNetwork(url)
                if (resolved != null) {
                    cacheCover(coverId, resolved)
                    mine.complete(CoverFetchOutcome.Found(resolved))
                    return resolved
                }
                synchronized(coverCacheLock) {
                    missingCovers[coverId] = true
                }
                mine.complete(CoverFetchOutcome.Missing)
                return null
            } catch (c: CancellationException) {
                mine.complete(CoverFetchOutcome.LeaderCancelled)
                throw c
            } catch (_: Exception) {
                mine.complete(CoverFetchOutcome.Missing)
                return null
            } finally {
                inFlightCovers.remove(coverId, mine)
            }
        }
    }

    private suspend fun fetchCoverFromNetwork(url: String): ByteArray? {
        val response = coverHttp.get(url, MAX_COVER_BYTES, CatalogDebug.newRequestId())
        if (response is CatalogResult.Success) {
            val contentType = response.value.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val allowedContentType = contentType.isEmpty() ||
                contentType.startsWith("image/") ||
                contentType == "application/octet-stream"
            if (allowedContentType && isLikelyImageBytes(response.value.body)) {
                return response.value.body
            }
        }
        return null
    }

    private fun cacheCoverInMemory(coverId: String, bytes: ByteArray): ByteArray {
        synchronized(coverCacheLock) {
            coverCache[coverId] = bytes
        }
        return bytes
    }

    private suspend fun cacheCover(coverId: String, bytes: ByteArray): ByteArray {
        cacheCoverInMemory(coverId, bytes)
        if (coverDiskCache != null) {
            withContext(Dispatchers.IO) { coverDiskCache.put(coverId, bytes) }
        }
        return bytes
    }

    private fun registerCover(workId: String, coverUrl: String): String {
        val coverId = opaqueToken("cover", workId, coverUrl)
        coverUrls[coverId] = coverUrl
        return coverId
    }

    private fun trimCacheIfNeeded() {
        if (cachedWorks.size > MAX_CACHED_ITEMS) cachedWorks.clear()
        if (locations.size > MAX_CACHED_ITEMS) locations.clear()
        if (pageContinuations.size > MAX_CACHED_PAGES) pageContinuations.clear()
        if (coverUrls.size > MAX_CACHED_ITEMS) coverUrls.clear()
    }

    internal data class ParsedSearchItem(
        val workId: String,
        val title: String,
        val authors: List<String>,
        val coverPath: String?,
    )

    internal data class ParsedSearchPage(
        val items: List<ParsedSearchItem>,
        val nextPageHref: String?,
    )

    internal data class ParsedWorkDetail(
        val title: String?,
        val authors: List<String>,
        val description: String?,
        val coverPath: String?,
        val epubHref: String?,
    )

    internal class StandardEbooksParseException(message: String) : IllegalArgumentException(message)

    companion object {
        const val DEFAULT_BASE_URL = "https://standardebooks.org"
        const val MAX_HTML_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_CACHE_ENTRIES = 80
        private const val MAX_CACHED_ITEMS = 600
        private const val MAX_CACHED_PAGES = 100

        /**
         * Strict HTTPS/443 transport policy for `standardebooks.org`. Every
         * redirect hop is re-validated against this allow-list.
         */
        val POLICY = UrlPolicy(
            allowedSchemes = setOf("https"),
            allowedHosts = setOf("standardebooks.org", "www.standardebooks.org"),
            allowedPorts = setOf(443),
            maxRedirects = 5,
        )

        fun networkConfig(): CatalogNetworkConfig = CatalogNetworkConfig(
            connectTimeoutMs = 10_000,
            readTimeoutMs = 20_000,
            urlPolicy = POLICY,
            retryPolicy = CatalogRetryPolicy(maxAttempts = 2, backoffMs = 300),
            acceptHeader = "text/html, application/xhtml+xml, application/epub+zip, image/*, */*;q=0.8",
        )

        fun httpClient(): CatalogHttpClient = CatalogHttpClient(networkConfig())

        fun coverHttpClient(): CatalogHttpClient = CatalogHttpClient(
            networkConfig().copy(
                connectTimeoutMs = 5_000,
                readTimeoutMs = 8_000,
                retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
                acceptHeader = "image/jpeg, image/png, image/webp, image/*, */*;q=0.8",
            ),
        )

        internal fun buildSearchPath(query: CatalogSearchQuery, pageNumber: Int? = null): String {
            val rawValue = when (val v = query.value) {
                is CatalogSearchValue.Text -> v.normalized
                is CatalogSearchValue.Isbn -> v.canonical
                is CatalogSearchValue.Year -> v.year.toString()
                is CatalogSearchValue.Language -> v.code
            }
            val effectiveTerm = if (query.field == CatalogSearchField.GENRE) {
                LibgenGenres.match(rawValue)?.queryTermFor("en") ?: rawValue
            } else {
                rawValue
            }.trim()

            val params = ArrayList<String>(2)
            if (effectiveTerm.isNotEmpty()) {
                params.add("query=${URLEncoder.encode(effectiveTerm, Charsets.UTF_8.name())}")
            }
            if (pageNumber != null && pageNumber > 1) {
                params.add("page=$pageNumber")
            }
            return if (params.isEmpty()) "/ebooks" else "/ebooks?${params.joinToString("&")}"
        }

        internal fun parseSearchPage(html: String): ParsedSearchPage {
            if (html.isBlank() || '<' !in html) {
                throw StandardEbooksParseException("empty or non-HTML search response")
            }
            val items = ArrayList<ParsedSearchItem>()
            for (li in findElements(html, "li")) {
                val typeOf = li.attributes["typeof"]?.lowercase(Locale.ROOT).orEmpty()
                if (!typeOf.split(WHITESPACE_REGEX).contains("schema:book")) continue
                val about = li.attributes["about"] ?: continue
                val workId = normalizeWorkId(about) ?: continue

                val authorBlocks = findElements(li.innerHtml, "p")
                    .filter { p -> hasCssClass(p.attributes["class"], "author") }

                val authors = extractNamesFromBlocks(authorBlocks)
                val title = extractWorkTitle(li.innerHtml, authorBlocks) ?: continue
                val coverPath = extractBestCoverUrl(li.innerHtml)

                items.add(
                    ParsedSearchItem(
                        workId = workId,
                        title = title,
                        authors = authors,
                        coverPath = coverPath,
                    ),
                )
            }

            val nextPageHref = extractNextPageHref(html)
            return ParsedSearchPage(items = items, nextPageHref = nextPageHref)
        }

        internal fun parseWorkDetailPage(html: String): ParsedWorkDetail {
            if (html.isBlank() || '<' !in html) {
                throw StandardEbooksParseException("empty or non-HTML work detail response")
            }

            val title = extractDetailTitle(html)
            val authorBlocks = findElements(html, "p").filter { p ->
                p.attributes["id"]?.equals("author", ignoreCase = true) == true ||
                    hasCssClass(p.attributes["class"], "author")
            }
            val authors = extractNamesFromBlocks(authorBlocks)
            val description = extractDescription(html)
            val coverPath = extractBestCoverUrl(html) ?: extractMetaContent(html, property = "og:image")
            val epubHref = selectPreferredEpubHref(html)

            return ParsedWorkDetail(
                title = title,
                authors = authors,
                description = description,
                coverPath = coverPath,
                epubHref = epubHref,
            )
        }

        internal fun selectPreferredEpubHref(html: String): String? {
            val candidates = LinkedHashSet<String>()
            for (tag in findOpenTags(html, "a")) {
                val href = tag.attributes["href"]?.trim()?.takeIf(String::isNotBlank) ?: continue
                if (EPUB_DOWNLOAD_HREF_REGEX.matches(href)) {
                    candidates.add(href)
                }
            }
            if (candidates.isEmpty()) return null

            return candidates.minByOrNull { href ->
                val pathLower = href.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
                when {
                    pathLower.endsWith(".kepub.epub") -> 2
                    pathLower.endsWith("_advanced.epub") -> 1
                    else -> 0
                }
            }
        }

        internal fun normalizeWorkId(raw: String): String? {
            var cleaned = decodeHtmlEntities(raw).trim()
            if (cleaned.startsWith("/ebooks/", ignoreCase = true)) {
                cleaned = cleaned.substring("/ebooks/".length)
            } else if (cleaned.startsWith("ebooks/", ignoreCase = true)) {
                cleaned = cleaned.substring("ebooks/".length)
            }
            cleaned = cleaned.trim('/')
            if (cleaned.isEmpty()) return null
            if ("://" in cleaned || '?' in cleaned || '#' in cleaned || cleaned.any { it.isWhitespace() || it.isISOControl() }) {
                return null
            }
            val segments = cleaned.split('/')
            if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
            return cleaned
        }

        private fun extractWorkTitle(liInnerHtml: String, authorBlocks: List<HtmlElement>): String? {
            val spans = findElements(liInnerHtml, "span")
                .filter { span -> span.attributes["property"]?.equals("schema:name", ignoreCase = true) == true }
            val nonAuthorSpan = spans.firstOrNull { span ->
                authorBlocks.none { block -> span.startIndex >= block.startIndex && span.endIndex <= block.endIndex }
            } ?: spans.firstOrNull()
            return nonAuthorSpan?.let { cleanHtmlText(it.innerHtml) }?.takeIf(String::isNotBlank)
        }

        private fun extractNamesFromBlocks(blocks: List<HtmlElement>): List<String> {
            val names = LinkedHashSet<String>()
            for (block in blocks) {
                val schemaSpans = findElements(block.innerHtml, "span")
                    .filter { it.attributes["property"]?.equals("schema:name", ignoreCase = true) == true }
                if (schemaSpans.isNotEmpty()) {
                    for (span in schemaSpans) {
                        val name = cleanHtmlText(span.innerHtml)
                        if (name.isNotBlank()) names.add(name)
                    }
                } else {
                    val fallback = cleanHtmlText(block.innerHtml)
                    if (fallback.isNotBlank()) names.add(fallback)
                }
            }
            return names.toList()
        }

        private fun extractDetailTitle(html: String): String? {
            val h1s = findElements(html, "h1")
            val schemaH1 = h1s.firstOrNull { it.attributes["property"]?.equals("schema:name", ignoreCase = true) == true }
            val chosen = schemaH1 ?: h1s.firstOrNull()
            val fromH1 = chosen?.let { cleanHtmlText(it.innerHtml) }?.takeIf(String::isNotBlank)
            if (fromH1 != null) return fromH1
            return extractMetaContent(html, property = "og:title")?.takeIf(String::isNotBlank)
        }

        private fun extractDescription(html: String): String? {
            val descriptionSection = findElements(html, "section")
                .firstOrNull { it.attributes["id"]?.equals("description", ignoreCase = true) == true }
            if (descriptionSection != null) {
                val firstParagraph = findElements(descriptionSection.innerHtml, "p")
                    .map { cleanHtmlText(it.innerHtml) }
                    .firstOrNull(String::isNotBlank)
                if (firstParagraph != null) return firstParagraph

                val withoutHeadings = HEADING_TAG_REGEX.replace(descriptionSection.innerHtml, " ")
                val sectionText = cleanHtmlText(withoutHeadings)
                if (sectionText.isNotBlank()) return sectionText
            }
            return extractMetaContent(html, name = "description")?.takeIf(String::isNotBlank)
        }

        private fun extractMetaContent(html: String, name: String? = null, property: String? = null): String? {
            for (tag in findOpenTags(html, "meta")) {
                val matchesName = name != null && tag.attributes["name"]?.equals(name, ignoreCase = true) == true
                val matchesProp = property != null && tag.attributes["property"]?.equals(property, ignoreCase = true) == true
                if (matchesName || matchesProp) {
                    val content = tag.attributes["content"]?.let(::normalizeWhitespace)?.takeIf(String::isNotBlank)
                    if (content != null) return content
                }
            }
            return null
        }

        private fun extractNextPageHref(html: String): String? {
            for (tag in findOpenTags(html, "a")) {
                val rel = tag.attributes["rel"]?.lowercase(Locale.ROOT).orEmpty()
                if (!rel.split(WHITESPACE_REGEX).contains("next")) continue
                if (tag.attributes["aria-disabled"]?.equals("true", ignoreCase = true) == true) continue
                val href = tag.attributes["href"]?.trim()?.takeIf(String::isNotBlank) ?: continue
                return href
            }
            return null
        }

        private fun extractBestCoverUrl(fragmentHtml: String): String? {
            val imgSrcCandidates = ArrayList<String>()
            val srcsetCandidates = ArrayList<String>()

            for (img in findOpenTags(fragmentHtml, "img")) {
                img.attributes["src"]?.trim()?.takeIf(::isSupportedCoverCandidate)?.let(imgSrcCandidates::add)
                img.attributes["srcset"]?.let { srcset ->
                    parseSrcsetUrls(srcset).filter(::isSupportedCoverCandidate).forEach(srcsetCandidates::add)
                }
            }
            for (sourceTag in findOpenTags(fragmentHtml, "source")) {
                val mime = sourceTag.attributes["type"]?.lowercase(Locale.ROOT).orEmpty()
                if (mime.contains("avif") || mime.contains("svg")) continue
                sourceTag.attributes["srcset"]?.let { srcset ->
                    parseSrcsetUrls(srcset).filter(::isSupportedCoverCandidate).forEach(srcsetCandidates::add)
                }
            }

            val allCandidates = imgSrcCandidates + srcsetCandidates
            if (allCandidates.isEmpty()) return null

            // Prefer cover URLs under /images/covers/ when present; fall back to any image candidate.
            val coverScoped = allCandidates.filter { "/images/covers/" in it.lowercase(Locale.ROOT) }
            val pool = coverScoped.ifEmpty { allCandidates }
            val imgScoped = imgSrcCandidates.filter { it in pool }

            return imgScoped.firstOrNull { isRetinaJpeg(it) }
                ?: pool.firstOrNull { isRetinaJpeg(it) }
                ?: imgScoped.firstOrNull { isJpegUrl(it) }
                ?: pool.firstOrNull { isJpegUrl(it) }
                ?: imgScoped.firstOrNull()
                ?: pool.firstOrNull()
        }

        private fun parseSrcsetUrls(srcset: String): List<String> =
            srcset.split(',')
                .mapNotNull { entry ->
                    entry.trim().split(WHITESPACE_REGEX).firstOrNull()?.takeIf(String::isNotBlank)
                }

        private fun isSupportedCoverCandidate(url: String): Boolean {
            if (url.isBlank() || url.startsWith("data:", ignoreCase = true)) return false
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            return path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png") || path.endsWith(".webp")
        }

        private fun isJpegUrl(url: String): Boolean {
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            return path.endsWith(".jpg") || path.endsWith(".jpeg")
        }

        private fun isRetinaJpeg(url: String): Boolean {
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            return path.endsWith("@2x.jpg") || path.endsWith("@2x.jpeg")
        }

        private fun resolveUrl(contextUrl: String, href: String): String? = runCatching {
            URL(URL(contextUrl), href).toString()
        }.getOrNull()

        private fun isLikelyImageBytes(bytes: ByteArray): Boolean {
            if (bytes.size < 4) return false
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            val isJpeg = b0 == 0xFF && b1 == 0xD8
            val isPng = b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47
            val isGif = b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38
            val isWebp = b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46
            return isJpeg || isPng || isGif || isWebp
        }

        private fun hasCssClass(classAttr: String?, expected: String): Boolean =
            classAttr?.split(WHITESPACE_REGEX)?.any { it.equals(expected, ignoreCase = true) } == true

        private data class HtmlOpenTag(
            val startIndex: Int,
            val endIndex: Int,
            val selfClosing: Boolean,
            val attributes: Map<String, String>,
        )

        private data class HtmlElement(
            val startIndex: Int,
            val endIndex: Int,
            val attributes: Map<String, String>,
            val innerHtml: String,
        )

        /** Quote-aware scan of opening `<tagName ...>` tags. */
        private fun findOpenTags(html: String, tagName: String): List<HtmlOpenTag> {
            val results = ArrayList<HtmlOpenTag>()
            val lower = html.lowercase(Locale.ROOT)
            val needle = "<${tagName.lowercase(Locale.ROOT)}"
            var cursor = 0
            while (cursor < html.length) {
                val openStart = lower.indexOf(needle, cursor)
                if (openStart < 0) break
                val afterName = openStart + needle.length
                if (afterName < html.length && !isTagNameDelimiter(html[afterName])) {
                    cursor = afterName
                    continue
                }
                val openEnd = findTagClose(html, afterName)
                if (openEnd < 0) break
                val rawAttrs = html.substring(afterName, openEnd)
                val selfClosing = rawAttrs.trimEnd().endsWith('/')
                val attrSlice = if (selfClosing) rawAttrs.trimEnd().dropLast(1) else rawAttrs
                results.add(
                    HtmlOpenTag(
                        startIndex = openStart,
                        endIndex = openEnd + 1,
                        selfClosing = selfClosing,
                        attributes = parseAttributes(attrSlice),
                    ),
                )
                cursor = openEnd + 1
            }
            return results
        }

        /** Quote-aware, nesting-aware extraction of `<tagName ...>...</tagName>` elements. */
        private fun findElements(html: String, tagName: String): List<HtmlElement> {
            val results = ArrayList<HtmlElement>()
            val lower = html.lowercase(Locale.ROOT)
            val target = tagName.lowercase(Locale.ROOT)
            val openNeedle = "<$target"
            val closeNeedle = "</$target"
            var cursor = 0

            while (cursor < html.length) {
                val openStart = lower.indexOf(openNeedle, cursor)
                if (openStart < 0) break
                val afterOpenName = openStart + openNeedle.length
                if (afterOpenName < html.length && !isTagNameDelimiter(html[afterOpenName])) {
                    cursor = afterOpenName
                    continue
                }
                val openEnd = findTagClose(html, afterOpenName)
                if (openEnd < 0) break
                val rawAttrs = html.substring(afterOpenName, openEnd)
                val selfClosing = rawAttrs.trimEnd().endsWith('/')
                val attrs = parseAttributes(if (selfClosing) rawAttrs.trimEnd().dropLast(1) else rawAttrs)
                if (selfClosing) {
                    results.add(HtmlElement(openStart, openEnd + 1, attrs, ""))
                    cursor = openEnd + 1
                    continue
                }

                var depth = 1
                var scan = openEnd + 1
                var matchedCloseStart = -1
                var matchedCloseEnd = -1
                while (scan < html.length && depth > 0) {
                    val nextOpen = findNextTagStart(lower, openNeedle, scan)
                    val nextClose = findNextTagStart(lower, closeNeedle, scan)
                    if (nextClose < 0) break
                    if (nextOpen in 0 until nextClose) {
                        val nestedEnd = findTagClose(html, nextOpen + openNeedle.length)
                        if (nestedEnd < 0) break
                        val nestedRaw = html.substring(nextOpen + openNeedle.length, nestedEnd)
                        if (!nestedRaw.trimEnd().endsWith('/')) {
                            depth++
                        }
                        scan = nestedEnd + 1
                    } else {
                        val closeEnd = findTagClose(html, nextClose + closeNeedle.length)
                        if (closeEnd < 0) break
                        depth--
                        if (depth == 0) {
                            matchedCloseStart = nextClose
                            matchedCloseEnd = closeEnd + 1
                        }
                        scan = closeEnd + 1
                    }
                }

                if (matchedCloseStart >= 0) {
                    results.add(
                        HtmlElement(
                            startIndex = openStart,
                            endIndex = matchedCloseEnd,
                            attributes = attrs,
                            innerHtml = html.substring(openEnd + 1, matchedCloseStart),
                        ),
                    )
                    cursor = matchedCloseEnd
                } else {
                    cursor = openEnd + 1
                }
            }
            return results
        }

        private fun findNextTagStart(lowerHtml: String, needle: String, startIndex: Int): Int {
            var pos = startIndex
            while (pos < lowerHtml.length) {
                val idx = lowerHtml.indexOf(needle, pos)
                if (idx < 0) return -1
                val after = idx + needle.length
                if (after >= lowerHtml.length || isTagNameDelimiter(lowerHtml[after])) {
                    return idx
                }
                pos = after
            }
            return -1
        }

        private fun isTagNameDelimiter(ch: Char): Boolean =
            ch.isWhitespace() || ch == '>' || ch == '/'

        private fun findTagClose(html: String, startIndex: Int): Int {
            var quote: Char? = null
            var i = startIndex
            while (i < html.length) {
                val c = html[i]
                if (quote != null) {
                    if (c == quote) quote = null
                } else {
                    when (c) {
                        '"', '\'' -> quote = c
                        '>' -> return i
                    }
                }
                i++
            }
            return -1
        }

        private fun parseAttributes(raw: String): Map<String, String> {
            val attrs = LinkedHashMap<String, String>()
            var i = 0
            val n = raw.length
            while (i < n) {
                while (i < n && raw[i].isWhitespace()) i++
                if (i >= n) break
                val nameStart = i
                while (i < n && !raw[i].isWhitespace() && raw[i] != '=' && raw[i] != '/') i++
                val name = raw.substring(nameStart, i).lowercase(Locale.ROOT)
                if (name.isEmpty()) {
                    i++
                    continue
                }
                while (i < n && raw[i].isWhitespace()) i++
                if (i < n && raw[i] == '=') {
                    i++
                    while (i < n && raw[i].isWhitespace()) i++
                    if (i < n && (raw[i] == '"' || raw[i] == '\'')) {
                        val quote = raw[i++]
                        val valueStart = i
                        while (i < n && raw[i] != quote) i++
                        val value = decodeHtmlEntities(raw.substring(valueStart, i))
                        if (i < n && raw[i] == quote) i++
                        attrs[name] = value
                    } else {
                        val valueStart = i
                        while (i < n && !raw[i].isWhitespace()) i++
                        attrs[name] = decodeHtmlEntities(raw.substring(valueStart, i))
                    }
                } else {
                    attrs[name] = ""
                }
            }
            return attrs
        }

        private fun cleanHtmlText(html: String): String {
            val withoutTags = stripTags(html)
            return normalizeWhitespace(decodeHtmlEntities(withoutTags))
        }

        private fun stripTags(html: String): String {
            val sb = StringBuilder(html.length)
            var i = 0
            while (i < html.length) {
                if (html[i] == '<') {
                    val close = findTagClose(html, i + 1)
                    if (close >= 0) {
                        i = close + 1
                        continue
                    }
                }
                sb.append(html[i])
                i++
            }
            return sb.toString()
        }

        private fun normalizeWhitespace(text: String): String =
            text.replace('\u00A0', ' ').replace(WHITESPACE_REGEX, " ").trim()

        internal fun decodeHtmlEntities(input: String): String {
            if ('&' !in input) return input
            return ENTITY_REGEX.replace(input) { match ->
                val token = match.groupValues[1]
                when {
                    token.startsWith("#x", ignoreCase = true) -> {
                        val code = token.substring(2).toIntOrNull(16)
                        if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
                    }
                    token.startsWith("#") -> {
                        val code = token.substring(1).toIntOrNull()
                        if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
                    }
                    else -> NAMED_ENTITIES[token] ?: match.value
                }
            }
        }

        private fun opaqueToken(vararg parts: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            parts.forEach { part ->
                digest.update(part.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            return digest.digest().take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val HEADING_TAG_REGEX = Regex("(?is)<h[1-6]\\b[^>]*>.*?</h[1-6]>")
        private val EPUB_DOWNLOAD_HREF_REGEX = Regex("(?i)^(?:/ebooks/|https?://[^/]+/ebooks/)[^\"'#?]+/downloads/[^\"'#?]+\\.epub(?:\\?.*)?$")
        private val ENTITY_REGEX = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
        private val NAMED_ENTITIES = mapOf(
            "amp" to "&",
            "lt" to "<",
            "gt" to ">",
            "quot" to "\"",
            "apos" to "'",
            "nbsp" to " ",
            "mdash" to "\u2014",
            "ndash" to "\u2013",
            "rsquo" to "\u2019",
            "lsquo" to "\u2018",
            "rdquo" to "\u201D",
            "ldquo" to "\u201C",
            "hellip" to "\u2026",
            "eacute" to "\u00E9",
            "egrave" to "\u00E8",
            "aacute" to "\u00E1",
            "iacute" to "\u00ED",
            "oacute" to "\u00F3",
            "uacute" to "\u00FA",
            "ntilde" to "\u00F1",
            "uuml" to "\u00FC",
        )
    }
}
