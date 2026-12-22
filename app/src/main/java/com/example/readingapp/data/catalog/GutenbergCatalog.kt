package com.example.readingapp.data.catalog

import com.example.readingapp.data.EpubBookParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Project Gutenberg catalog adapter talking directly to `https://www.gutenberg.org`
 * (avoiding slow/flaky third-party mirrors such as gutendex.com).
 *
 * Implements discovery (HTML search on `/ebooks/search/`), zero-round-trip
 * resolution into public-domain EPUB editions, EPUB acquisition with format
 * fallback (`.epub3.images` -> `.epub.images` -> `.epub.noimages`) and strict
 * [EpubBookParser.requireValidEpub] validation, plus disk+memory cached cover
 * fetching.
 */
class GutenbergCatalog internal constructor(
    private val http: CatalogHttpClient,
    private val downloadDir: File,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
    private val coverHttp: CatalogHttpClient = http,
    private val coverDiskCache: CatalogCoverDiskCache?,
) : CatalogAdapter {

    constructor(
        http: CatalogHttpClient = httpClient(),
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
        coverDiskCache = CatalogCoverDiskCache(File(downloadDir, "gutenberg_covers")),
    )

    internal data class ParsedBook(
        val id: String,
        val title: String,
        val authors: List<String>,
        val language: String?,
        val downloadCount: Int?,
        val coverPathOrUrl: String,
    )

    internal data class ParsedSearchPage(
        val books: List<ParsedBook>,
        val nextStartIndex: Int?,
    )

    private data class ResolvedEpub(
        val bookId: String,
        val candidateUrls: List<String>,
    )

    private data class PageContinuation(
        val query: CatalogSearchQuery,
        val startIndex: Int,
    )

    private sealed interface CoverFetchOutcome {
        data class Found(val bytes: ByteArray) : CoverFetchOutcome
        data object Missing : CoverFetchOutcome
        data object LeaderCancelled : CoverFetchOutcome
    }

    private val cachedItems = ConcurrentHashMap<String, ParsedBook>()
    private val locations = ConcurrentHashMap<String, ResolvedEpub>()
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

    override val source: CatalogSource = CatalogSource(CatalogSourceId.GUTENBERG, "Project Gutenberg")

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

        val continuation = page?.let { pageContinuations[it.token] }
        if (page != null && (continuation == null || continuation.query != query)) {
            return CatalogResult.Failure(CatalogError.UnresolvedPage(page.token))
        }

        val currentStartIndex = continuation?.startIndex ?: 1
        val path = buildSearchPath(query, continuation?.startIndex)
        val url = "${baseUrl.trimEnd('/')}$path"

        val response = when (val res = http.get(url, MAX_HTML_BYTES, requestId)) {
            is CatalogResult.Failure -> return res
            is CatalogResult.Success -> res.value
        }

        val html = response.body.toString(Charsets.UTF_8)
        val parsed = parseSearchPage(html, currentStartIndex = currentStartIndex, languageFallback = query.languageFilter)
            ?: run {
                debug.log(
                    CatalogDebug.Level.WARN,
                    CatalogDebug.event(
                        "phase" to "gutenberg_parse_error",
                        "requestId" to requestId,
                        "reason" to "unexpected_non_html_body",
                        "durationMs" to ((System.nanoTime() - started) / 1_000_000),
                    ),
                )
                return CatalogResult.Failure(CatalogError.Parse("invalid Project Gutenberg search HTML"))
            }

        trimCachesIfNeeded()
        val works = parsed.books.map { book ->
            cachedItems[book.id] = book
            val coverId = registerCover(book.id, book.coverPathOrUrl)
            toCatalogWork(book, coverId)
        }

        val nextPage = parsed.nextStartIndex?.let { nextIndex ->
            val token = opaqueToken(
                "page",
                source.id.value,
                query.field.name,
                query.value.toString(),
                query.languageFilter.orEmpty(),
                nextIndex.toString(),
            )
            pageContinuations[token] = PageContinuation(query, nextIndex)
            CatalogPage(token)
        }

        debug.log(
            CatalogDebug.Level.INFO,
            CatalogDebug.event(
                "phase" to "gutenberg_search_done",
                "requestId" to requestId,
                "works" to works.size,
                "hasNext" to (nextPage != null),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ),
        )
        return CatalogResult.Success(CatalogPageResult(works, nextPage))
    }

    override suspend fun resolveWork(workId: String, requestId: String): CatalogResult<CatalogWorkDetail> {
        val trimmedId = workId.trim()
        val book = cachedItems[trimmedId] ?: run {
            if (!isNumericGutenbergId(trimmedId)) {
                return CatalogResult.Failure(CatalogError.Parse("invalid Gutenberg work id"))
            }
            ParsedBook(
                id = trimmedId,
                title = "Project Gutenberg #$trimmedId",
                authors = emptyList(),
                language = null,
                downloadCount = null,
                coverPathOrUrl = defaultCoverPath(trimmedId),
            )
        }

        val coverId = registerCover(book.id, book.coverPathOrUrl)
        val locationId = opaqueToken("loc", source.id.value, book.id, CatalogFormats.EPUB)
        locations[locationId] = ResolvedEpub(
            bookId = book.id,
            candidateUrls = epubCandidateUrls(book.id),
        )

        val location = CatalogLocation(
            id = locationId,
            displayLabel = "EPUB",
        )
        val file = CatalogFile(
            mediaType = CatalogFormats.EPUB,
            locations = listOf(location),
        )
        val edition = CatalogEdition(
            sourceId = CatalogSourceId.GUTENBERG,
            id = book.id,
            workId = book.id,
            title = book.title,
            authors = book.authors.map { CatalogAuthor(it) },
            languages = listOfNotNull(book.language),
            identifiers = listOf(CatalogIdentifier(IdentifierScheme.GUTENBERG_ID, book.id)),
            publisher = "Project Gutenberg",
            year = null,
            description = null,
            coverId = coverId,
            files = listOf(file),
            copyright = CopyrightStatus.PUBLIC_DOMAIN,
            downloadCount = book.downloadCount,
            rightsJurisdiction = "US",
        )

        return CatalogResult.Success(
            CatalogWorkDetail(
                work = toCatalogWork(book, coverId),
                editions = listOf(edition),
            ),
        )
    }

    override suspend fun acquire(
        location: CatalogLocation,
        onProgress: (Long, Long?) -> Unit,
    ): CatalogResult<AcquiredFile> {
        val resolved = locations[location.id]
            ?: return CatalogResult.Failure(CatalogError.UnresolvedLocation(location.id))

        if (!downloadDir.exists()) downloadDir.mkdirs()

        var lastError: CatalogError = CatalogError.Parse("no valid EPUB available for Gutenberg #${resolved.bookId}")

        for (candidateUrl in resolved.candidateUrls) {
            currentCoroutineContext().ensureActive()
            val tempFile = File(downloadDir, "gutenberg-${resolved.bookId}-${UUID.randomUUID()}.epub")
            val downloaded = try {
                http.download(
                    url = candidateUrl,
                    destination = tempFile,
                    maxBytes = CatalogLimits.MAX_EPUB_BYTES,
                    onProgress = onProgress,
                )
            } catch (c: CancellationException) {
                tempFile.delete()
                throw c
            }

            when (downloaded) {
                is CatalogResult.Failure -> {
                    tempFile.delete()
                    lastError = downloaded.error
                    if (shouldFallbackOnDownloadError(downloaded.error)) {
                        continue
                    }
                    return downloaded
                }
                is CatalogResult.Success -> {
                    val fileResult = downloaded.value
                    val contentType = fileResult.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                    if (contentType == "text/html") {
                        tempFile.delete()
                        lastError = CatalogError.Parse("downloaded payload is HTML, not a valid EPUB")
                        continue
                    }
                    val validationError = runCatching {
                        EpubBookParser.requireValidEpub(tempFile)
                    }.exceptionOrNull()
                    if (validationError != null) {
                        tempFile.delete()
                        lastError = CatalogError.Parse(validationError.message ?: "downloaded payload is not a valid EPUB")
                        continue
                    }
                    return CatalogResult.Success(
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

        return CatalogResult.Failure(lastError)
    }

    override suspend fun fetchCover(coverId: String): ByteArray? {
        synchronized(coverCacheLock) {
            coverCache[coverId]?.let { return it }
            if (missingCovers.containsKey(coverId)) return null
        }

        val url = coverUrls[coverId]
            ?: coverId.trim().takeIf(::isNumericGutenbergId)?.let { resolveUrl(defaultCoverPath(it)) }
            ?: return null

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
                val bytes = fetchCoverBytes(url)
                if (bytes != null) {
                    cacheCover(coverId, bytes)
                    mine.complete(CoverFetchOutcome.Found(bytes))
                    return bytes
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

    private suspend fun fetchCoverBytes(url: String): ByteArray? {
        val res = coverHttp.get(url, MAX_COVER_BYTES, CatalogDebug.newRequestId())
        if (res is CatalogResult.Success) {
            val contentType = res.value.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (contentType.startsWith("text/")) return null
            if (isLikelyImageBytes(res.value.body)) {
                return res.value.body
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

    private fun registerCover(bookId: String, pathOrUrl: String): String {
        val fullUrl = resolveUrl(pathOrUrl)
        val coverId = opaqueToken("gutenberg-cover", bookId, fullUrl)
        coverUrls[coverId] = fullUrl
        return coverId
    }

    private fun resolveUrl(pathOrUrl: String): String {
        val trimmed = pathOrUrl.trim()
        return when {
            trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("/") -> "${baseUrl.trimEnd('/')}$trimmed"
            else -> "${baseUrl.trimEnd('/')}/$trimmed"
        }
    }

    private fun epubCandidateUrls(bookId: String): List<String> {
        val base = baseUrl.trimEnd('/')
        return listOf(
            "$base/ebooks/$bookId.epub3.images",
            "$base/ebooks/$bookId.epub.images",
            "$base/ebooks/$bookId.epub.noimages",
        )
    }

    private fun toCatalogWork(book: ParsedBook, coverId: String?): CatalogWork =
        CatalogWork(
            sourceId = CatalogSourceId.GUTENBERG,
            id = book.id,
            title = book.title,
            authors = book.authors.map { CatalogAuthor(it) },
            formatLabel = "EPUB",
            year = null,
            language = book.language,
            sizeLabel = null,
            coverId = coverId,
        )

    private fun shouldFallbackOnDownloadError(error: CatalogError): Boolean =
        error is CatalogError.Http && (error.status == 404 || error.status == 410)

    private fun trimCachesIfNeeded() {
        if (cachedItems.size > MAX_CACHED_ITEMS) cachedItems.clear()
        if (locations.size > MAX_CACHED_ITEMS) locations.clear()
        if (pageContinuations.size > MAX_CACHED_PAGES) pageContinuations.clear()
        if (coverUrls.size > MAX_CACHED_ITEMS) coverUrls.clear()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://www.gutenberg.org"
        const val MAX_HTML_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_CACHE_ENTRIES = 80
        private const val MAX_CACHED_ITEMS = 600
        private const val MAX_CACHED_PAGES = 100

        /**
         * Strict HTTPS/443 transport policy for Project Gutenberg and its
         * `*.gutenberg.org` subdomains. Every redirect hop is re-checked.
         */
        val POLICY = UrlPolicy(
            allowedSchemes = setOf("https"),
            allowedHosts = setOf("www.gutenberg.org", "gutenberg.org"),
            allowedHostSuffixes = setOf(".gutenberg.org"),
            allowedPorts = setOf(443),
            maxRedirects = 5,
        )

        fun networkConfig(): CatalogNetworkConfig = CatalogNetworkConfig(
            connectTimeoutMs = 10_000,
            readTimeoutMs = 20_000,
            urlPolicy = POLICY,
            retryPolicy = CatalogRetryPolicy(maxAttempts = 2, backoffMs = 300),
            acceptHeader = "text/html, application/epub+zip, application/octet-stream, image/*, */*;q=0.8",
        )

        fun httpClient(): CatalogHttpClient = CatalogHttpClient(networkConfig())

        fun coverHttpClient(): CatalogHttpClient = CatalogHttpClient(
            networkConfig().copy(
                connectTimeoutMs = 4_000,
                readTimeoutMs = 8_000,
                retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
            ),
        )

        internal fun buildGutenbergQuery(query: CatalogSearchQuery): String {
            val rawValue = when (val v = query.value) {
                is CatalogSearchValue.Text -> v.normalized
                is CatalogSearchValue.Isbn -> v.canonical
                is CatalogSearchValue.Year -> v.year.toString()
                is CatalogSearchValue.Language -> v.code
            }.trim()

            val base = when (query.field) {
                CatalogSearchField.ALL -> rawValue
                CatalogSearchField.TITLE -> formatPrefixedTerm("t", rawValue)
                CatalogSearchField.AUTHOR -> formatPrefixedTerm("a", rawValue)
                CatalogSearchField.GENRE -> {
                    val genreTerm = (LibgenGenres.match(rawValue)?.queryTermFor(query.languageFilter) ?: rawValue).trim()
                    when {
                        genreTerm.isEmpty() -> ""
                        genreTerm.any { it.isWhitespace() } -> genreTerm
                        else -> "s.$genreTerm"
                    }
                }
                CatalogSearchField.ISBN,
                CatalogSearchField.LANGUAGE,
                CatalogSearchField.YEAR -> rawValue
            }

            val lang = query.languageFilter?.trim()?.takeIf(String::isNotEmpty)
            return when {
                base.isNotEmpty() && lang != null -> "$base l.$lang"
                lang != null -> "l.$lang"
                else -> base
            }
        }

        internal fun buildSearchPath(query: CatalogSearchQuery, startIndex: Int? = null): String {
            val encoded = URLEncoder.encode(buildGutenbergQuery(query), Charsets.UTF_8.name())
            val pagination = if (startIndex != null && startIndex > 1) "&start_index=$startIndex" else ""
            return "/ebooks/search/?query=$encoded&submit_search=Go%21$pagination"
        }

        private fun formatPrefixedTerm(prefix: String, raw: String): String {
            val cleaned = raw.replace("\"", "").trim()
            if (cleaned.isEmpty()) return ""
            return if (cleaned.any { it.isWhitespace() }) {
                "$prefix.\"$cleaned\""
            } else {
                "$prefix.$cleaned"
            }
        }

        internal fun parseSearchPage(
            html: String,
            currentStartIndex: Int = 1,
            languageFallback: String? = null,
        ): ParsedSearchPage? {
            val books = ArrayList<ParsedBook>()
            val seenIds = HashSet<String>()

            for (match in BOOKLINK_LI_REGEX.findAll(html)) {
                val block = match.groupValues[1]
                val bookId = EBOOK_HREF_REGEX.find(block)?.groupValues?.get(1) ?: continue
                if (!seenIds.add(bookId)) continue

                val rawTitle = TITLE_SPAN_REGEX.find(block)
                    ?.groupValues?.get(1)
                    ?.let(::cleanHtmlText)
                    ?.takeIf(String::isNotBlank)
                    ?: continue

                val (cleanTitle, titleLangHint) = extractTitleAndLanguageHint(rawTitle)

                val authors = SUBTITLE_SPAN_REGEX.find(block)
                    ?.groupValues?.get(1)
                    ?.let(::cleanHtmlText)
                    ?.takeIf(String::isNotBlank)
                    ?.split(';')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()

                val downloadCount = EXTRA_SPAN_REGEX.find(block)
                    ?.groupValues?.get(1)
                    ?.let(::cleanHtmlText)
                    ?.let(::parseDownloadCount)

                val coverPathOrUrl = extractCoverThumbUrl(block)
                    ?.let(::upgradeCoverThumbnailUrl)
                    ?: defaultCoverPath(bookId)

                books.add(
                    ParsedBook(
                        id = bookId,
                        title = cleanTitle,
                        authors = authors,
                        language = titleLangHint ?: languageFallback,
                        downloadCount = downloadCount,
                        coverPathOrUrl = coverPathOrUrl,
                    ),
                )
            }

            if (books.isEmpty() && !looksLikeHtmlDocument(html)) {
                return null
            }

            val nextStartIndex = extractNextStartIndex(html, currentStartIndex)
            return ParsedSearchPage(books = books, nextStartIndex = nextStartIndex)
        }

        private fun looksLikeHtmlDocument(html: String): Boolean =
            HTML_DOCUMENT_MARKER_REGEX.containsMatchIn(html)

        private fun extractTitleAndLanguageHint(rawTitle: String): Pair<String, String?> {
            val match = TRAILING_LANG_HINT_REGEX.find(rawTitle) ?: return rawTitle to null
            val candidateTitle = match.groupValues[1].trim()
            val candidateLang = match.groupValues[2].trim().lowercase(Locale.ROOT)
            val isoCode = LANGUAGE_HINT_CODES[candidateLang] ?: return rawTitle to null
            if (candidateTitle.isEmpty()) return rawTitle to null
            return candidateTitle to isoCode
        }

        private fun parseDownloadCount(extraText: String): Int? {
            val rawNumber = DOWNLOAD_COUNT_REGEX.find(extraText)?.groupValues?.get(1) ?: return null
            val digitsOnly = rawNumber.filter { it.isDigit() }
            return digitsOnly.toIntOrNull()
        }

        private fun extractCoverThumbUrl(block: String): String? {
            for (imgMatch in IMG_TAG_REGEX.findAll(block)) {
                val tag = imgMatch.value
                val classes = CLASS_ATTR_REGEX.find(tag)?.groupValues?.get(1).orEmpty()
                val hasCoverThumbClass = classes.split(WHITESPACE_REGEX).any { it.equals("cover-thumb", ignoreCase = true) }
                if (!hasCoverThumbClass) continue
                val src = SRC_ATTR_REGEX.find(tag)?.groupValues?.get(1)
                    ?.let(::decodeHtmlEntities)
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
                if (src != null) return src
            }
            return null
        }

        internal fun upgradeCoverThumbnailUrl(url: String): String =
            url.replace(SMALL_COVER_SUFFIX_REGEX, ".cover.medium.jpg")

        private fun defaultCoverPath(bookId: String): String =
            "/cache/epub/$bookId/pg$bookId.cover.medium.jpg"

        private fun extractNextStartIndex(html: String, currentStartIndex: Int): Int? {
            // 1. Explicit rel="next" on <a> or <link>
            for (tagMatch in LINK_OR_ANCHOR_TAG_REGEX.findAll(html)) {
                val tag = tagMatch.value
                if (!REL_NEXT_REGEX.containsMatchIn(tag)) continue
                val index = extractStartIndexFromHref(tag)
                if (index != null && index > currentStartIndex) return index
            }

            // 2. Gutenberg's next-page anchor title ("Go to the next page of results.")
            for (tagMatch in ANCHOR_TAG_REGEX.findAll(html)) {
                val tag = tagMatch.value
                if (!TITLE_NEXT_PAGE_REGEX.containsMatchIn(tag)) continue
                val index = extractStartIndexFromHref(tag)
                if (index != null && index > currentStartIndex) return index
            }

            // 3. Higher start_index link inside .statusline
            val higherIndices = ArrayList<Int>()
            for (statusMatch in STATUSLINE_BLOCK_REGEX.findAll(html)) {
                val block = statusMatch.groupValues[2]
                for (tagMatch in ANCHOR_TAG_REGEX.findAll(block)) {
                    val index = extractStartIndexFromHref(tagMatch.value)
                    if (index != null && index > currentStartIndex) {
                        higherIndices.add(index)
                    }
                }
            }
            return higherIndices.minOrNull()
        }

        private fun extractStartIndexFromHref(tag: String): Int? {
            val href = HREF_ATTR_REGEX.find(tag)?.groupValues?.get(1)?.let(::decodeHtmlEntities) ?: return null
            return START_INDEX_PARAM_REGEX.find(href)?.groupValues?.get(1)?.toIntOrNull()
        }

        private fun cleanHtmlText(fragment: String): String =
            decodeHtmlEntities(fragment.replace(HTML_TAG_REGEX, " "))
                .replace(WHITESPACE_REGEX, " ")
                .trim()

        internal fun decodeHtmlEntities(input: String): String {
            if (!input.contains('&')) return input
            return HTML_ENTITY_REGEX.replace(input) { match ->
                val entity = match.groupValues[1]
                when {
                    entity.startsWith("#x", ignoreCase = true) -> {
                        val cp = entity.substring(2).toIntOrNull(16)
                        if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
                    }
                    entity.startsWith("#") -> {
                        val cp = entity.substring(1).toIntOrNull(10)
                        if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
                    }
                    else -> NAMED_HTML_ENTITIES[entity] ?: match.value
                }
            }
        }

        private fun isNumericGutenbergId(value: String): Boolean =
            value.isNotEmpty() && value.all { it in '0'..'9' } && value.any { it != '0' }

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

        private fun opaqueToken(vararg parts: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            parts.forEach { part ->
                digest.update(part.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            return digest.digest().take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        private val BOOKLINK_LI_REGEX = Regex(
            """<li\b[^>]*\bclass\s*=\s*["'][^"']*\bbooklink\b[^"']*["'][^>]*>(.*?)</li>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val EBOOK_HREF_REGEX = Regex(
            """\bhref\s*=\s*["'](?:/ebooks/|https?://(?:www\.)?gutenberg\.org/ebooks/)(\d+)["'#?/]""",
            RegexOption.IGNORE_CASE,
        )
        private val TITLE_SPAN_REGEX = Regex(
            """<span\b[^>]*\bclass\s*=\s*["'][^"']*\btitle\b[^"']*["'][^>]*>(.*?)</span>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val SUBTITLE_SPAN_REGEX = Regex(
            """<span\b[^>]*\bclass\s*=\s*["'][^"']*\bsubtitle\b[^"']*["'][^>]*>(.*?)</span>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val EXTRA_SPAN_REGEX = Regex(
            """<span\b[^>]*\bclass\s*=\s*["'][^"']*\bextra\b[^"']*["'][^>]*>(.*?)</span>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val IMG_TAG_REGEX = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val CLASS_ATTR_REGEX = Regex("""\bclass\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        private val SRC_ATTR_REGEX = Regex("""\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val HREF_ATTR_REGEX = Regex("""\bhref\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val SMALL_COVER_SUFFIX_REGEX = Regex("""\.cover\.small\.jpg(?=$|[?#])""", RegexOption.IGNORE_CASE)
        private val DOWNLOAD_COUNT_REGEX = Regex("""(\d[\d,.\s]*)\s*downloads?\b""", RegexOption.IGNORE_CASE)
        private val TRAILING_LANG_HINT_REGEX = Regex("""^(.*\S)\s+\(([A-Za-zÀ-ÿ]+)\)$""")
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val WHITESPACE_REGEX = Regex("""\s+""")
        private val HTML_ENTITY_REGEX = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""")
        private val HTML_DOCUMENT_MARKER_REGEX = Regex("""<!doctype\s+html|<html\b|<body\b|<ul\b|<div\b""", RegexOption.IGNORE_CASE)
        private val LINK_OR_ANCHOR_TAG_REGEX = Regex("""<(?:a|link)\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val ANCHOR_TAG_REGEX = Regex("""<a\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val REL_NEXT_REGEX = Regex("""\brel\s*=\s*["'][^"']*\bnext\b[^"']*["']""", RegexOption.IGNORE_CASE)
        private val TITLE_NEXT_PAGE_REGEX = Regex("""\btitle\s*=\s*["'][^"']*next\s+page[^"']*["']""", RegexOption.IGNORE_CASE)
        private val STATUSLINE_BLOCK_REGEX = Regex(
            """<(li|div)\b[^>]*\bclass\s*=\s*["'][^"']*\bstatusline\b[^"']*["'][^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val START_INDEX_PARAM_REGEX = Regex("""(?:[?&])start_index=(\d+)""", RegexOption.IGNORE_CASE)

        private val LANGUAGE_HINT_CODES = mapOf(
            "spanish" to "es",
            "español" to "es",
            "english" to "en",
            "french" to "fr",
            "français" to "fr",
            "german" to "de",
            "deutsch" to "de",
            "italian" to "it",
            "italiano" to "it",
            "portuguese" to "pt",
            "português" to "pt",
            "dutch" to "nl",
            "russian" to "ru",
            "latin" to "la",
            "greek" to "el",
            "chinese" to "zh",
            "japanese" to "ja",
            "finnish" to "fi",
            "swedish" to "sv",
            "danish" to "da",
            "norwegian" to "no",
            "polish" to "pl",
            "catalan" to "ca",
            "hungarian" to "hu",
            "czech" to "cs",
            "esperanto" to "eo",
        )

        private val NAMED_HTML_ENTITIES = mapOf(
            "amp" to "&",
            "lt" to "<",
            "gt" to ">",
            "quot" to "\"",
            "apos" to "'",
            "nbsp" to " ",
            "mdash" to "—",
            "ndash" to "–",
            "hellip" to "…",
            "lsquo" to "‘",
            "rsquo" to "’",
            "ldquo" to "“",
            "rdquo" to "”",
            "laquo" to "«",
            "raquo" to "»",
            "iexcl" to "¡",
            "iquest" to "¿",
            "aacute" to "á",
            "eacute" to "é",
            "iacute" to "í",
            "oacute" to "ó",
            "uacute" to "ú",
            "ntilde" to "ñ",
            "uuml" to "ü",
            "Aacute" to "Á",
            "Eacute" to "É",
            "Iacute" to "Í",
            "Oacute" to "Ó",
            "Uacute" to "Ú",
            "Ntilde" to "Ñ",
            "Uuml" to "Ü",
            "agrave" to "à",
            "egrave" to "è",
            "igrave" to "ì",
            "ograve" to "ò",
            "ugrave" to "ù",
            "ccedil" to "ç",
            "Ccedil" to "Ç",
            "acirc" to "â",
            "ecirc" to "ê",
            "icirc" to "î",
            "ocirc" to "ô",
            "ucirc" to "û",
            "auml" to "ä",
            "euml" to "ë",
            "iuml" to "ï",
            "ouml" to "ö",
            "szlig" to "ß",
            "atilde" to "ã",
            "otilde" to "õ",
        )
    }
}
