package com.example.readingapp.data.catalog

import com.example.readingapp.data.EpubBookParser
import com.example.readingapp.data.LocalBookImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Z-Library catalog adapter backed by its mobile JSON EAPI (`/eapi/`).
 *
 * Requires an authenticated [ZLibrarySession] (`remix_userid` + `remix_userkey`).
 * Supports structured search (`POST /eapi/book/search`), work resolution
 * (`GET /eapi/book/{id}/{hash}`), cover loading (`*.cdn-zlib.*` + OpenLibrary
 * fallback), and acquisition (`GET /eapi/book/{id}/{hash}/file` -> signed HTTPS
 * download with strict EPUB/PDF validation).
 */
class ZLibraryCatalog internal constructor(
    private val http: CatalogHttpClient,
    private val downloadHttp: CatalogHttpClient,
    private val downloadDir: File,
    private val sessionProvider: () -> ZLibrarySession,
    private val mirrorBaseUrls: List<String> = DEFAULT_MIRRORS,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
    private val enricher: OpenLibraryCatalogEnricher? = OpenLibraryCatalogEnricher(),
    private val coverHttp: CatalogHttpClient = coverHttpClient(),
    private val coverDiskCache: CatalogCoverDiskCache? = CatalogCoverDiskCache(File(downloadDir, "catalog_covers_zlib")),
    private val onDownloadCompleted: (() -> Unit)? = null,
) : CatalogAdapter {

    constructor(
        http: CatalogHttpClient = apiHttpClient(),
        downloadDir: File,
        sessionProvider: () -> ZLibrarySession,
        mirrorBaseUrls: List<String> = DEFAULT_MIRRORS,
        debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
        onDownloadCompleted: (() -> Unit)? = null,
    ) : this(
        http = http,
        downloadHttp = fileDownloadHttpClient(),
        downloadDir = downloadDir,
        sessionProvider = sessionProvider,
        mirrorBaseUrls = mirrorBaseUrls,
        debug = debug,
        enricher = OpenLibraryCatalogEnricher(),
        coverHttp = coverHttpClient(),
        coverDiskCache = CatalogCoverDiskCache(File(downloadDir, "catalog_covers_zlib")),
        onDownloadCompleted = onDownloadCompleted,
    )

    init {
        require(mirrorBaseUrls.isNotEmpty()) { "mirrorBaseUrls must not be empty" }
    }

    private data class CachedItem(
        val book: ZLibraryParser.ZLibraryBook,
        val mirrorBaseUrl: String,
    )

    private data class CoverTarget(
        val zlibCoverUrl: String?,
        val isbns: List<String>,
        val title: String,
        val authors: List<String>,
    )

    private data class ResolvedResource(
        val id: String,
        val hash: String,
        val mediaType: String,
        val mirrorBaseUrl: String,
        val expectedSha256: String?,
        val md5: String?,
    )

    private data class PageContinuation(
        val query: CatalogSearchQuery,
        val mirrorBaseUrl: String,
        val nextPageNumber: Int,
    )

    private sealed interface CoverFetchOutcome {
        data class Found(val bytes: ByteArray) : CoverFetchOutcome
        data object Missing : CoverFetchOutcome
        data object LeaderCancelled : CoverFetchOutcome
    }

    private val preferredMirrorIndex = AtomicInteger(0)
    private val cachedItems = ConcurrentHashMap<String, CachedItem>()
    private val locations = ConcurrentHashMap<String, ResolvedResource>()
    private val pageContinuations = ConcurrentHashMap<String, PageContinuation>()
    private val coverTargets = ConcurrentHashMap<String, CoverTarget>()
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

    override val source: CatalogSource = CatalogSource(CatalogSourceId.ZLIBRARY, "Z-Library")

    override val capabilities: CatalogCapabilities = CatalogCapabilities(
        search = true,
        resolve = true,
        acquire = true,
        supportedFormats = CatalogFormats.SUPPORTED_APP_FORMATS,
        searchFields = CatalogSearchCapabilities(
            setOf(
                CatalogSearchField.ALL,
                CatalogSearchField.GENRE,
                CatalogSearchField.TITLE,
                CatalogSearchField.AUTHOR,
                CatalogSearchField.ISBN,
                CatalogSearchField.YEAR,
            ),
        ),
    )

    override suspend fun search(
        query: CatalogSearchQuery,
        page: CatalogPage?,
        requestId: String,
    ): CatalogResult<CatalogPageResult> {
        val started = System.nanoTime()
        val session = sessionProvider()
        if (!session.isAuthenticated) {
            return CatalogResult.Failure(CatalogError.NotEligible("zlibrary account not signed in"))
        }
        if (!capabilities.searchFields.supports(query.field)) {
            return CatalogResult.Failure(CatalogError.UnsupportedField(query.field, source.id))
        }

        val continuation = page?.let { pageContinuations[it.token] }
        if (page != null && (continuation == null || continuation.query != query)) {
            return CatalogResult.Failure(CatalogError.UnresolvedPage(page.token))
        }

        val pageNumber = continuation?.nextPageNumber ?: 1
        val formFields = buildSearchFormFields(query, pageNumber)
        val preferredMirror = continuation?.mirrorBaseUrl ?: session.domain

        val responseWithMirror = postWithMirrorFailover(
            path = "/eapi/book/search",
            formFields = formFields,
            maxBytes = CatalogLimits.MAX_JSON_BYTES,
            requestId = requestId,
            extraHeaders = session.authHeaders(),
            preferredMirror = preferredMirror,
        )
        val (mirror, response) = when (responseWithMirror) {
            is CatalogResult.Failure -> return responseWithMirror
            is CatalogResult.Success -> responseWithMirror.value
        }

        val bodyText = response.body.toString(Charsets.UTF_8)
        val parsed = try {
            ZLibraryParser.parseSearchResponse(bodyText, requestedPage = pageNumber)
        } catch (e: ZLibraryParser.ZLibraryApiException) {
            val lower = e.message.orEmpty().lowercase(Locale.ROOT)
            if (lower.contains("login") || lower.contains("sign in") || lower.contains("access denied")) {
                return CatalogResult.Failure(CatalogError.NotEligible("zlibrary auth required"))
            }
            return CatalogResult.Failure(CatalogError.Parse(e.message ?: "zlibrary search error"))
        } catch (e: ZLibraryParser.ZLibraryParseException) {
            return CatalogResult.Failure(CatalogError.Parse(e.message ?: "invalid zlibrary search JSON"))
        }

        // Prefer app-supported formats (EPUB first, then PDF) while preserving Z-Library relevance order within ties.
        val sorted = parsed.items.sortedBy { item ->
            when (item.extension) {
                "epub" -> 0
                "pdf" -> 1
                else -> 2
            }
        }

        trimCacheIfNeeded()
        val works = sorted.map { item ->
            cachedItems[item.workId] = CachedItem(item, mirror)
            val coverId = registerCover(item)
            toCatalogWork(item, coverId)
        }

        val nextPage = if (parsed.hasNextPage) {
            val nextNum = parsed.currentPage + 1
            val token = opaqueToken(
                "zlib-page",
                query.field.name,
                query.value.toString(),
                query.languageFilter.orEmpty(),
                nextNum.toString(),
            )
            pageContinuations[token] = PageContinuation(query, mirror, nextNum)
            CatalogPage(token)
        } else null

        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "zlib_search_done", "requestId" to requestId,
            "works" to works.size, "page" to pageNumber, "hasNext" to (nextPage != null),
            "durationMs" to ((System.nanoTime() - started) / 1_000_000),
        ))
        return CatalogResult.Success(CatalogPageResult(works, nextPage))
    }

    override suspend fun resolveWork(workId: String, requestId: String): CatalogResult<CatalogWorkDetail> {
        val session = sessionProvider()
        if (!session.isAuthenticated) {
            return CatalogResult.Failure(CatalogError.NotEligible("zlibrary account not signed in"))
        }
        val cached = cachedItems[workId]
            ?: return CatalogResult.Failure(CatalogError.Parse("work not found in session cache"))

        // Best-effort enrichment via /eapi/book/{id}/{hash} to get full description, ISBNs, and SHA-256.
        val enriched = withTimeoutOrNull(RESOLVE_ENRICH_TIMEOUT_MS) {
            val url = "${cached.mirrorBaseUrl.trimEnd('/')}/eapi/book/${cached.book.id}/${cached.book.hash}"
            when (
                val res = http.get(
                    url = url,
                    maxBytes = CatalogLimits.MAX_JSON_BYTES,
                    requestId = requestId,
                    extraHeaders = session.authHeaders(),
                    acceptClientErrorBody = true,
                )
            ) {
                is CatalogResult.Success -> ZLibraryParser.parseBookDetailResponse(res.value.body.toString(Charsets.UTF_8))
                is CatalogResult.Failure -> null
            }
        }

        val merged = mergeBook(cached.book, enriched)
        val coverId = registerCover(merged)
        val edition = buildEdition(merged, cached.mirrorBaseUrl, coverId)
        return CatalogResult.Success(CatalogWorkDetail(toCatalogWork(merged, coverId), listOf(edition)))
    }

    override suspend fun acquire(
        location: CatalogLocation,
        onProgress: (Long, Long?) -> Unit,
    ): CatalogResult<AcquiredFile> {
        val session = sessionProvider()
        if (!session.isAuthenticated) {
            return CatalogResult.Failure(CatalogError.NotEligible("zlibrary account not signed in"))
        }
        val resolved = locations[location.id]
            ?: return CatalogResult.Failure(CatalogError.UnresolvedLocation(location.id))
        if (resolved.mediaType !in CatalogFormats.SUPPORTED_APP_FORMATS) {
            return CatalogResult.Failure(CatalogError.NotEligible("unsupported media type: ${resolved.mediaType}"))
        }

        val requestId = CatalogDebug.newRequestId()
        val filePath = "/eapi/book/${resolved.id}/${resolved.hash}/file"
        val orderedMirrors = orderedMirrorsStartingWith(resolved.mirrorBaseUrl)
        var lastError: CatalogError = CatalogError.Network("no reachable Z-Library mirror", NetworkFailure.CONNECTION)

        for (mirror in orderedMirrors) {
            currentCoroutineContext().ensureActive()
            val fileEndpointUrl = "${mirror.trimEnd('/')}$filePath"
            val metaRes = http.get(
                url = fileEndpointUrl,
                maxBytes = CatalogLimits.MAX_JSON_BYTES,
                requestId = requestId,
                extraHeaders = session.authHeaders(),
                acceptClientErrorBody = true,
            )
            val metaBody = when (metaRes) {
                is CatalogResult.Success -> metaRes.value.body.toString(Charsets.UTF_8)
                is CatalogResult.Failure -> {
                    lastError = metaRes.error
                    if (shouldFailover(metaRes.error)) continue else return metaRes
                }
            }

            val linkResult = ZLibraryParser.parseFileDownloadResponse(metaBody)
            val downloadUrl = when (linkResult) {
                is ZLibraryParser.ZLibraryFileLinkResult.Success -> linkResult.downloadLink
                is ZLibraryParser.ZLibraryFileLinkResult.Failure -> {
                    if (linkResult.isLimitReached) {
                        return CatalogResult.Failure(CatalogError.Http(429, 0))
                    }
                    if (linkResult.isAuthError) {
                        return CatalogResult.Failure(CatalogError.NotEligible("zlibrary login expired"))
                    }
                    lastError = CatalogError.Parse(linkResult.message)
                    continue
                }
            }

            if (!downloadDir.exists()) downloadDir.mkdirs()
            val ext = if (resolved.mediaType == CatalogFormats.PDF) "pdf" else "epub"
            val tempFile = File(downloadDir, "zlibrary-${UUID.randomUUID()}.$ext")
            val downloaded = try {
                downloadHttp.download(
                    url = downloadUrl,
                    destination = tempFile,
                    maxBytes = CatalogLimits.MAX_EPUB_BYTES,
                    expectedSha256 = resolved.expectedSha256,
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
                    if (shouldFailover(downloaded.error)) continue else return downloaded
                }
                is CatalogResult.Success -> {
                    val fileResult = downloaded.value
                    val contentType = fileResult.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                    if (contentType == "text/html" || !isValidPayload(tempFile, resolved.mediaType)) {
                        tempFile.delete()
                        lastError = CatalogError.Parse("downloaded payload is not a valid $ext file")
                        continue
                    }
                    rememberHealthyMirror(mirror)
                    onDownloadCompleted?.invoke()
                    return CatalogResult.Success(
                        AcquiredFile(
                            file = tempFile,
                            mediaType = resolved.mediaType,
                            bytes = fileResult.bytes,
                            hash = resolved.expectedSha256 ?: resolved.md5,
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

        val target = coverTargets[coverId] ?: return null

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
                val resolved = resolveCoverFromNetwork(target)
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

    private suspend fun resolveCoverFromNetwork(target: CoverTarget): ByteArray? {
        if (target.zlibCoverUrl != null) {
            val res = coverHttp.get(target.zlibCoverUrl, MAX_COVER_BYTES, CatalogDebug.newRequestId())
            if (res is CatalogResult.Success) {
                val contentType = res.value.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if ((contentType.startsWith("image/") || contentType.isEmpty()) && isLikelyImageBytes(res.value.body)) {
                    return res.value.body
                }
            }
        }
        if (enricher != null && target.isbns.isNotEmpty()) {
            enricher.fetchDirectCoverBytes(null, target.isbns)
                ?.takeIf(::isLikelyImageBytes)
                ?.let { return it }
        }
        if (enricher != null) {
            enricher.fetchSearchFallbackCoverBytes(target.title, target.authors)
                ?.takeIf(::isLikelyImageBytes)
                ?.let { return it }
        }
        return null
    }

    private fun registerCover(item: ZLibraryParser.ZLibraryBook): String {
        val coverId = opaqueToken("zlib-cover", item.workId, item.coverUrl.orEmpty())
        coverTargets[coverId] = CoverTarget(
            zlibCoverUrl = item.coverUrl,
            isbns = item.isbns,
            title = item.title,
            authors = item.authors,
        )
        return coverId
    }

    private fun mergeBook(
        base: ZLibraryParser.ZLibraryBook,
        detail: ZLibraryParser.ZLibraryBook?,
    ): ZLibraryParser.ZLibraryBook {
        if (detail == null) return base
        return base.copy(
            title = detail.title.ifBlank { base.title },
            authors = detail.authors.ifEmpty { base.authors },
            year = detail.year ?: base.year,
            publisher = detail.publisher ?: base.publisher,
            languageRaw = detail.languageRaw ?: base.languageRaw,
            languageCodes = detail.languageCodes.ifEmpty { base.languageCodes },
            extension = detail.extension ?: base.extension,
            sizeBytes = detail.sizeBytes ?: base.sizeBytes,
            sizeLabel = detail.sizeLabel ?: base.sizeLabel,
            coverUrl = detail.coverUrl ?: base.coverUrl,
            isbns = (detail.isbns + base.isbns).distinct(),
            pages = detail.pages ?: base.pages,
            series = detail.series ?: base.series,
            edition = detail.edition ?: base.edition,
            description = detail.description ?: base.description,
            md5 = detail.md5 ?: base.md5,
            sha256 = detail.sha256 ?: base.sha256,
        )
    }

    private fun buildEdition(
        item: ZLibraryParser.ZLibraryBook,
        mirrorBaseUrl: String,
        coverId: String?,
    ): CatalogEdition {
        val languages = item.languageCodes.ifEmpty {
            item.languageRaw?.let { listOf(it) }.orEmpty()
        }
        val identifiers = buildList {
            for (isbn in item.isbns) {
                val scheme = if (isbn.length == 13) IdentifierScheme.ISBN_13 else IdentifierScheme.ISBN_10
                add(CatalogIdentifier(scheme, isbn))
            }
            add(CatalogIdentifier(IdentifierScheme.OTHER, item.workId))
        }
        val metaNotes = buildList {
            item.series?.takeIf { !it.equals(item.title, ignoreCase = true) }?.let(::add)
            item.edition?.let(::add)
            item.pages?.let { add("$it p.") }
        }
        val fullDescription = buildList {
            item.description?.let(::add)
            if (metaNotes.isNotEmpty()) add(metaNotes.joinToString(" · "))
        }.joinToString("\n\n").ifBlank { null }

        val mediaType = item.extension?.let(EXTENSION_MEDIA_TYPES::get)
        val files = if (mediaType != null) {
            val fileLocations = if (mediaType in CatalogFormats.SUPPORTED_APP_FORMATS) {
                val locationId = opaqueToken("zlib-loc", item.workId, mediaType)
                locations[locationId] = ResolvedResource(
                    id = item.id,
                    hash = item.hash,
                    mediaType = mediaType,
                    mirrorBaseUrl = mirrorBaseUrl,
                    expectedSha256 = item.sha256,
                    md5 = item.md5,
                )
                val label = listOfNotNull(item.extension.uppercase(Locale.ROOT), item.sizeLabel)
                    .joinToString(" · ")
                listOf(
                    CatalogLocation(
                        id = locationId,
                        displayLabel = label,
                        sizeBytes = item.sizeBytes,
                        hash = item.sha256 ?: item.md5,
                    ),
                )
            } else {
                emptyList()
            }
            listOf(CatalogFile(mediaType, sizeBytes = item.sizeBytes, hash = item.sha256 ?: item.md5, locations = fileLocations))
        } else {
            emptyList()
        }

        return CatalogEdition(
            sourceId = CatalogSourceId.ZLIBRARY,
            id = item.workId,
            workId = item.workId,
            title = item.title,
            authors = item.authors.map { CatalogAuthor(it) },
            languages = languages,
            identifiers = identifiers,
            publisher = item.publisher,
            year = item.year,
            description = fullDescription,
            coverId = coverId,
            files = files,
            copyright = CopyrightStatus.UNKNOWN,
            downloadCount = null,
            rightsJurisdiction = null,
        )
    }

    private fun toCatalogWork(item: ZLibraryParser.ZLibraryBook, coverId: String?): CatalogWork =
        CatalogWork(
            sourceId = CatalogSourceId.ZLIBRARY,
            id = item.workId,
            title = item.title,
            authors = item.authors.map { CatalogAuthor(it) },
            formatLabel = item.extension?.uppercase(Locale.ROOT),
            year = item.year,
            language = item.languageRaw,
            sizeLabel = item.sizeLabel,
            coverId = coverId,
        )

    private suspend fun postWithMirrorFailover(
        path: String,
        formFields: List<Pair<String, String>>,
        maxBytes: Long,
        requestId: String,
        extraHeaders: Map<String, String>,
        preferredMirror: String?,
    ): CatalogResult<Pair<String, CatalogHttpClient.Response>> {
        val mirrors = orderedMirrorsStartingWith(preferredMirror)
        var lastFailure: CatalogResult.Failure =
            CatalogResult.Failure(CatalogError.Network("no reachable Z-Library mirror", NetworkFailure.CONNECTION))

        for (mirror in mirrors) {
            currentCoroutineContext().ensureActive()
            val url = "${mirror.trimEnd('/')}$path"
            when (
                val result = http.postForm(
                    url = url,
                    formFields = formFields,
                    maxBytes = maxBytes,
                    requestId = requestId,
                    extraHeaders = extraHeaders,
                    acceptClientErrorBody = true,
                )
            ) {
                is CatalogResult.Success -> {
                    rememberHealthyMirror(mirror)
                    return CatalogResult.Success(mirror to result.value)
                }
                is CatalogResult.Failure -> {
                    lastFailure = result
                    if (!shouldFailover(result.error)) return result
                }
            }
        }
        return lastFailure
    }

    private fun orderedMirrorsStartingWith(preferred: String?): List<String> {
        val start = preferredMirrorIndex.get().coerceIn(0, mirrorBaseUrls.lastIndex)
        val rotated = List(mirrorBaseUrls.size) { offset ->
            mirrorBaseUrls[(start + offset) % mirrorBaseUrls.size]
        }
        return if (preferred != null && preferred in mirrorBaseUrls) {
            listOf(preferred) + rotated.filterNot { it == preferred }
        } else {
            rotated
        }
    }

    private fun rememberHealthyMirror(mirror: String) {
        val idx = mirrorBaseUrls.indexOf(mirror)
        if (idx >= 0) preferredMirrorIndex.set(idx)
    }

    private fun shouldFailover(error: CatalogError): Boolean = when (error) {
        is CatalogError.Network -> true
        is CatalogError.Http -> error.status in 500..599
        else -> false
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

    private fun isValidPayload(file: File, mediaType: String): Boolean = runCatching {
        when (mediaType) {
            CatalogFormats.EPUB -> {
                EpubBookParser.requireValidEpub(file)
                true
            }
            CatalogFormats.PDF -> {
                LocalBookImporter.requireValidPdf(file)
                true
            }
            else -> false
        }
    }.getOrDefault(false)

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

    private fun trimCacheIfNeeded() {
        if (cachedItems.size > MAX_CACHED_ITEMS) cachedItems.clear()
        if (locations.size > MAX_CACHED_ITEMS) locations.clear()
        if (pageContinuations.size > MAX_CACHED_PAGES) pageContinuations.clear()
        if (coverTargets.size > MAX_CACHED_ITEMS) coverTargets.clear()
    }

    companion object {
        private const val MAX_COVER_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_CACHE_ENTRIES = 80
        private const val MAX_CACHED_ITEMS = 600
        private const val MAX_CACHED_PAGES = 100
        private const val RESOLVE_ENRICH_TIMEOUT_MS = 2_500L

        /** Public Z-Library signup / access entry URL opened in the user's browser. */
        const val SIGNUP_URL = "https://z-lib.fo/#registration"

        /** Active Z-Library EAPI mirrors in failover priority order. */
        val DEFAULT_MIRRORS: List<String> = listOf(
            "https://z-lib.fo",
            "https://zlib.bz",
            "https://z-library.sk",
            "https://1lib.sk",
            "https://z-lib.gd",
            "https://z-lib.fm",
            "https://z-library.im",
        )

        /**
         * Strict HTTPS/443 host allow-list for authenticated EAPI requests so
         * user credentials and session tokens are never sent to untrusted hosts.
         */
        val API_POLICY = UrlPolicy(
            allowedSchemes = setOf("https"),
            allowedHosts = setOf(
                "z-lib.fo",
                "zlib.bz",
                "z-library.sk",
                "1lib.sk",
                "z-lib.gd",
                "z-lib.fm",
                "z-library.im",
                "z-lib.gs",
                "z-lib.gl",
                "singlelogin.re",
            ),
            allowedHostSuffixes = setOf(
                ".z-lib.fo",
                ".zlib.bz",
                ".z-library.sk",
                ".1lib.sk",
                ".z-lib.gd",
                ".z-lib.fm",
                ".z-library.im",
            ),
            allowedPorts = setOf(443),
            maxRedirects = 5,
        )

        /**
         * HTTPS/443 policy for signed file downloads and cover CDN hosts returned
         * by authenticated EAPI responses (no credentials are attached to these requests).
         */
        val MEDIA_CDN_POLICY = UrlPolicy(
            allowedSchemes = setOf("https"),
            allowedHosts = null,
            allowedPorts = setOf(443),
            maxRedirects = 5,
        )

        private val EXTENSION_MEDIA_TYPES: Map<String, String> = mapOf(
            "epub" to CatalogFormats.EPUB,
            "pdf" to CatalogFormats.PDF,
            "mobi" to "application/x-mobipocket-ebook",
            "azw3" to "application/vnd.amazon.ebook",
            "djvu" to "image/vnd.djvu",
            "fb2" to "application/x-fictionbook+xml",
        )

        fun apiNetworkConfig(): CatalogNetworkConfig = CatalogNetworkConfig(
            connectTimeoutMs = 8_000,
            readTimeoutMs = 20_000,
            userAgent = "ZlibAndroid/1.0 (ReadingApp)",
            urlPolicy = API_POLICY,
            retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
            acceptHeader = "application/json, */*;q=0.8",
        )

        fun apiHttpClient(): CatalogHttpClient = CatalogHttpClient(apiNetworkConfig())

        fun fileDownloadHttpClient(): CatalogHttpClient = CatalogHttpClient(
            CatalogNetworkConfig(
                connectTimeoutMs = 10_000,
                readTimeoutMs = 30_000,
                userAgent = "ZlibAndroid/1.0 (ReadingApp)",
                urlPolicy = MEDIA_CDN_POLICY,
                retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
                acceptHeader = "application/epub+zip, application/pdf, application/octet-stream, */*;q=0.8",
            ),
        )

        fun coverHttpClient(): CatalogHttpClient = CatalogHttpClient(
            CatalogNetworkConfig(
                connectTimeoutMs = 3_500,
                readTimeoutMs = 5_000,
                userAgent = "ZlibAndroid/1.0 (ReadingApp)",
                urlPolicy = MEDIA_CDN_POLICY,
                retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
                acceptHeader = "image/*, */*;q=0.8",
            ),
        )

        internal fun buildSearchFormFields(query: CatalogSearchQuery, page: Int): List<Pair<String, String>> {
            val fields = mutableListOf<Pair<String, String>>()
            val rawValue = when (val v = query.value) {
                is CatalogSearchValue.Text -> v.normalized
                is CatalogSearchValue.Isbn -> v.canonical
                is CatalogSearchValue.Year -> v.year.toString()
                is CatalogSearchValue.Language -> v.code
            }
            when (query.field) {
                CatalogSearchField.GENRE -> {
                    val preset = LibgenGenres.match(rawValue)
                    val term = preset?.queryTermFor(query.languageFilter) ?: rawValue
                    fields += "message" to term
                }
                CatalogSearchField.YEAR -> {
                    fields += "message" to ""
                    fields += "yearFrom" to rawValue
                    fields += "yearTo" to rawValue
                }
                CatalogSearchField.ALL,
                CatalogSearchField.TITLE,
                CatalogSearchField.AUTHOR,
                CatalogSearchField.ISBN,
                CatalogSearchField.LANGUAGE -> {
                    fields += "message" to rawValue
                }
            }
            val zlibLang = ZLibraryParser.toZLibraryLanguageParam(query.languageFilter)
            if (zlibLang != null) {
                fields += "languages[]" to zlibLang
            }
            fields += "extensions[]" to "epub"
            fields += "extensions[]" to "pdf"
            fields += "order" to "popular"
            fields += "page" to page.coerceAtLeast(1).toString()
            fields += "limit" to ZLibraryParser.DEFAULT_PAGE_SIZE.toString()
            return fields
        }

        private fun opaqueToken(vararg parts: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            parts.forEach { part ->
                digest.update(part.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            return digest.digest().take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}
