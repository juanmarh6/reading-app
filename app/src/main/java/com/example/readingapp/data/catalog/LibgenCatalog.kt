package com.example.readingapp.data.catalog

import com.example.readingapp.data.EpubBookParser
import com.example.readingapp.data.LocalBookImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ln

/**
 * Library Genesis (LibGen) catalog adapter implementing discovery (HTML search
 * on `/index.php`), resolution (cached search record enriched best-effort via
 * `/json.php`), cover loading (LibGen + OpenLibrary fallback matching the
 * library's cover pipeline), popularity-first ranking, and acquisition
 * (two-step `/ads.php?md5=...` -> `get.php` download into a temporary file).
 */
class LibgenCatalog internal constructor(
    private val http: CatalogHttpClient,
    private val downloadDir: File,
    private val disclaimerAccepted: () -> Boolean,
    private val mirrorBaseUrls: List<String> = DEFAULT_MIRRORS,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
    private val enricher: OpenLibraryCatalogEnricher? = OpenLibraryCatalogEnricher(),
    private val coverHttp: CatalogHttpClient = http,
    private val coverDiskCache: CatalogCoverDiskCache? = CatalogCoverDiskCache(File(downloadDir, "catalog_covers")),
    private val downloadHttp: CatalogHttpClient = http,
    private val overloadRetryBackoffsMs: LongArray = DEFAULT_OVERLOAD_BACKOFFS_MS,
) : CatalogAdapter {

    constructor(
        http: CatalogHttpClient,
        downloadDir: File,
        disclaimerAccepted: () -> Boolean,
        mirrorBaseUrls: List<String> = DEFAULT_MIRRORS,
        debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
    ) : this(
        http = http,
        downloadDir = downloadDir,
        disclaimerAccepted = disclaimerAccepted,
        mirrorBaseUrls = mirrorBaseUrls,
        debug = debug,
        enricher = OpenLibraryCatalogEnricher(),
        coverHttp = coverHttpClient(),
        coverDiskCache = CatalogCoverDiskCache(File(downloadDir, "catalog_covers")),
        downloadHttp = downloadHttpClient(),
    )

    init {
        require(mirrorBaseUrls.isNotEmpty()) { "mirrorBaseUrls must not be empty" }
    }

    private data class CachedItem(
        val item: LibgenHtmlParser.LibgenSearchItem,
        val mirrorBaseUrl: String,
        val openLibraryCoverId: Int? = null,
    )

    private data class CoverTarget(
        val libgenCoverUrl: String?,
        val openLibraryCoverId: Int?,
        val isbns: List<String>,
        val title: String,
        val authors: List<String>,
    )

    private data class ResolvedResource(
        val mediaType: String,
        val md5: String,
        val mirrorBaseUrl: String,
    )

    private data class PageContinuation(
        val query: CatalogSearchQuery,
        val mirrorBaseUrl: String,
        val pathAndQuery: String,
    )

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

    private sealed interface CoverFetchOutcome {
        data class Found(val bytes: ByteArray) : CoverFetchOutcome
        data object Missing : CoverFetchOutcome
        data object LeaderCancelled : CoverFetchOutcome
    }

    override val source: CatalogSource = CatalogSource(CatalogSourceId.LIBGEN, "LibGen")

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
    ): CatalogResult<CatalogPageResult> = coroutineScope {
        val started = System.nanoTime()
        if (!disclaimerAccepted()) {
            return@coroutineScope CatalogResult.Failure(CatalogError.NotEligible("libgen disclaimer not accepted"))
        }
        if (!capabilities.searchFields.supports(query.field)) {
            return@coroutineScope CatalogResult.Failure(CatalogError.UnsupportedField(query.field, source.id))
        }

        val continuation = page?.let { pageContinuations[it.token] }
        if (page != null && (continuation == null || continuation.query != query)) {
            return@coroutineScope CatalogResult.Failure(CatalogError.UnresolvedPage(page.token))
        }

        // Fetch OpenLibrary popularity & cover hints concurrently on page 1 so
        // LibGen latency is never increased while popular works rank first.
        val popularityHintsDeferred = if (page == null && enricher != null) {
            async { enricher.fetchPopularityHints(query) }
        } else null

        val langFilter = query.languageFilter
        val maxPagesToScan = if (langFilter != null) MAX_LANGUAGE_SCAN_PAGES else 1
        val collected = ArrayList<Pair<LibgenHtmlParser.LibgenSearchItem, String>>()
        val seenIds = HashSet<String>()
        var currentPath: String? = continuation?.pathAndQuery ?: buildSearchPath(query)
        var activeMirror: String? = continuation?.mirrorBaseUrl
        var nextPathAfterScan: String? = null

        for (pageScan in 0 until maxPagesToScan) {
            val path = currentPath ?: break
            currentCoroutineContext().ensureActive()
            val parsedWithMirror = fetchSearchPageWithMirrorFailover(
                pathAndQuery = path,
                maxBytes = MAX_HTML_BYTES,
                requestId = requestId,
                preferredMirror = activeMirror,
                startedNanos = started,
            )
            when (parsedWithMirror) {
                is CatalogResult.Failure -> {
                    if (collected.isNotEmpty()) break
                    popularityHintsDeferred?.cancel()
                    return@coroutineScope parsedWithMirror
                }
                is CatalogResult.Success -> {
                    val (mirror, parsed) = parsedWithMirror.value
                    activeMirror = mirror

                    val matching = if (langFilter == null) {
                        parsed.items
                    } else {
                        parsed.items.filter { item -> langFilter in item.languageCodes }
                    }
                    for (item in matching) {
                        if (seenIds.add(item.workId)) {
                            collected.add(item to mirror)
                        }
                    }

                    nextPathAfterScan = parsed.nextPagePath
                    currentPath = parsed.nextPagePath
                    if (langFilter == null || collected.size >= MIN_LANGUAGE_FILTER_RESULTS || currentPath == null) {
                        break
                    }
                }
            }
        }

        val popularityHints = if (popularityHintsDeferred != null) {
            val waited = withTimeoutOrNull(POPULARITY_HINTS_WAIT_MS) { popularityHintsDeferred.await() }
            if (waited == null) popularityHintsDeferred.cancel()
            waited.orEmpty()
        } else {
            emptyList()
        }
        val ranked = rankByPopularityAndQuality(collected, query, popularityHints)
        val deduplicated = deduplicateEditions(ranked)

        trimCacheIfNeeded()
        val works = deduplicated.map { entry ->
            cachedItems[entry.item.workId] = CachedItem(entry.item, entry.mirror, entry.openLibraryCoverId)
            val coverId = registerCover(entry.item, entry.mirror, entry.openLibraryCoverId)
            toCatalogWork(entry.item, coverId)
        }

        val finalMirror = activeMirror
        val nextPage = if (nextPathAfterScan != null && finalMirror != null) {
            val token = opaqueToken(
                "page",
                source.id.value,
                query.field.name,
                query.value.toString(),
                query.languageFilter.orEmpty(),
                nextPathAfterScan,
            )
            pageContinuations[token] = PageContinuation(query, finalMirror, nextPathAfterScan)
            CatalogPage(token)
        } else null

        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "libgen_search_done", "requestId" to requestId,
            "works" to works.size, "hasNext" to (nextPage != null),
            "olHints" to popularityHints.size,
            "durationMs" to ((System.nanoTime() - started) / 1_000_000),
        ))
        CatalogResult.Success(CatalogPageResult(works, nextPage))
    }

    override suspend fun resolveWork(workId: String, requestId: String): CatalogResult<CatalogWorkDetail> {
        if (!disclaimerAccepted()) {
            return CatalogResult.Failure(CatalogError.NotEligible("libgen disclaimer not accepted"))
        }
        val cached = cachedItems[workId]
            ?: return CatalogResult.Failure(CatalogError.Parse("work not found in session cache"))

        // Best-effort enrichment via /json.php?object=e&ids=<editionId>; bounded timeout so slow mirrors never stall detail view.
        val enriched = cached.item.editionId?.let { editionId ->
            withTimeoutOrNull(RESOLVE_ENRICH_TIMEOUT_MS) {
                val url = "${cached.mirrorBaseUrl.trimEnd('/')}/json.php?object=e&ids=$editionId"
                when (val res = http.get(url, CatalogLimits.MAX_JSON_BYTES, requestId)) {
                    is CatalogResult.Success ->
                        LibgenHtmlParser.parseEditionDetails(res.value.body.toString(Charsets.UTF_8), editionId)
                    is CatalogResult.Failure -> null
                }
            }
        }

        val coverId = registerCover(cached.item, cached.mirrorBaseUrl, cached.openLibraryCoverId)
        val edition = buildEdition(cached.item, enriched, cached.mirrorBaseUrl, coverId)
        return CatalogResult.Success(CatalogWorkDetail(toCatalogWork(cached.item, coverId), listOf(edition)))
    }

    override suspend fun acquire(
        location: CatalogLocation,
        onProgress: (Long, Long?) -> Unit,
    ): CatalogResult<AcquiredFile> {
        if (!disclaimerAccepted()) {
            return CatalogResult.Failure(CatalogError.NotEligible("libgen disclaimer not accepted"))
        }
        val resolved = locations[location.id]
            ?: return CatalogResult.Failure(CatalogError.UnresolvedLocation(location.id))
        if (resolved.mediaType !in CatalogFormats.SUPPORTED_APP_FORMATS) {
            return CatalogResult.Failure(CatalogError.NotEligible("unsupported media type: ${resolved.mediaType}"))
        }

        val requestId = CatalogDebug.newRequestId()
        val adsPath = "/ads.php?md5=${resolved.md5}"
        val orderedMirrors = orderedMirrorsStartingWith(resolved.mirrorBaseUrl)
        var bestError: CatalogError? = null

        val maxAttemptsPerMirror = 1 + overloadRetryBackoffsMs.size

        for (mirror in orderedMirrors) {
            var mirrorDownloadRetries = 0
            for (attempt in 0 until maxAttemptsPerMirror) {
                currentCoroutineContext().ensureActive()
                val adsUrl = "${mirror.trimEnd('/')}$adsPath"
                val adsResult = http.get(adsUrl, MAX_HTML_BYTES, requestId)
                val adsHtml = when (adsResult) {
                    is CatalogResult.Success -> adsResult.value.body.toString(Charsets.UTF_8)
                    is CatalogResult.Failure -> {
                        bestError = preferMoreInformativeError(bestError, adsResult.error)
                        val retryableAds = (adsResult.error is CatalogError.Http && adsResult.error.status in 500..599) ||
                            (adsResult.error is CatalogError.Network && adsResult.error.failure == NetworkFailure.TIMEOUT)
                        if (retryableAds && attempt < overloadRetryBackoffsMs.size) {
                            delay(overloadRetryBackoffsMs[attempt])
                            continue
                        }
                        if (shouldFailover(adsResult.error)) break else return adsResult
                    }
                }

                if (isServerOverloadHtml(adsHtml)) {
                    bestError = preferMoreInformativeError(bestError, CatalogError.Http(503, adsHtml.length))
                    debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                        "phase" to "libgen_ads_overload",
                        "requestId" to requestId,
                        "attempt" to (attempt + 1),
                    ))
                    if (attempt < overloadRetryBackoffsMs.size) {
                        delay(overloadRetryBackoffsMs[attempt])
                        continue
                    }
                    break
                }

                val downloadUrl = LibgenHtmlParser.parseDownloadLink(adsHtml, mirror, resolved.md5)
                if (downloadUrl == null) {
                    bestError = preferMoreInformativeError(bestError, CatalogError.Parse("missing get.php download link on ads page"))
                    break
                }

                if (!downloadDir.exists()) downloadDir.mkdirs()
                val ext = if (resolved.mediaType == CatalogFormats.PDF) "pdf" else "epub"
                val tempFile = File(downloadDir, "libgen-${UUID.randomUUID()}.$ext")
                val downloaded = try {
                    downloadHttp.download(downloadUrl, tempFile, CatalogLimits.MAX_EPUB_BYTES, onProgress = onProgress)
                } catch (c: CancellationException) {
                    tempFile.delete()
                    throw c
                }

                when (downloaded) {
                    is CatalogResult.Failure -> {
                        tempFile.delete()
                        bestError = preferMoreInformativeError(bestError, downloaded.error)
                        val retryableDownload = (downloaded.error is CatalogError.Http && downloaded.error.status in 500..599) ||
                            (downloaded.error is CatalogError.Network && downloaded.error.failure != NetworkFailure.REDIRECT)
                        if (retryableDownload && mirrorDownloadRetries < overloadRetryBackoffsMs.size && attempt < overloadRetryBackoffsMs.size) {
                            mirrorDownloadRetries++
                            delay(overloadRetryBackoffsMs[attempt])
                            continue
                        }
                        if (shouldFailover(downloaded.error)) break else return downloaded
                    }
                    is CatalogResult.Success -> {
                        val fileResult = downloaded.value
                        val contentType = fileResult.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
                        if (contentType == "text/html" || !isValidPayload(tempFile, resolved.mediaType)) {
                            val snippet = runCatching {
                                tempFile.inputStream().use { input ->
                                    val buf = ByteArray(512)
                                    val n = input.read(buf)
                                    if (n > 0) String(buf, 0, n, Charsets.UTF_8) else ""
                                }
                            }.getOrDefault("")
                            tempFile.delete()
                            if (isServerOverloadHtml(snippet)) {
                                bestError = preferMoreInformativeError(bestError, CatalogError.Http(503, snippet.length))
                                if (mirrorDownloadRetries == 0 && attempt < overloadRetryBackoffsMs.size) {
                                    mirrorDownloadRetries++
                                    delay(overloadRetryBackoffsMs[attempt])
                                    continue
                                }
                            } else {
                                bestError = preferMoreInformativeError(bestError, CatalogError.Parse("downloaded payload is not a valid $ext file"))
                            }
                            break
                        }
                        rememberHealthyMirror(mirror)
                        return CatalogResult.Success(
                            AcquiredFile(
                                file = tempFile,
                                mediaType = resolved.mediaType,
                                bytes = fileResult.bytes,
                                hash = resolved.md5,
                            ),
                        )
                    }
                }
            }
        }

        return CatalogResult.Failure(
            bestError ?: CatalogError.Network("no reachable LibGen mirror", NetworkFailure.CONNECTION),
        )
    }

    /**
     * Loads a cover image using:
     *  1. In-memory LRU byte cache and bounded on-disk cache,
     *  2. In-flight request deduplication (coalescing concurrent requests for the same coverId),
     *  3. Pre-matched OpenLibrary `cover_i` (fastest direct CDN),
     *  4. Parallel race between LibGen native cover URL and OpenLibrary direct ISBN cover,
     *  5. OpenLibrary title+author lookup fallback.
     */
    override suspend fun fetchCover(coverId: String): ByteArray? {
        if (!disclaimerAccepted()) return null
        synchronized(coverCacheLock) {
            coverCache[coverId]?.let { return it }
            if (missingCovers.containsKey(coverId)) return null
        }

        val target = coverTargets[coverId] ?: return null

        // Check disk cache off the main thread before opening any network socket.
        if (coverDiskCache != null) {
            val diskBytes = withContext(Dispatchers.IO) { coverDiskCache.get(coverId) }
            if (diskBytes != null && isLikelyImageBytes(diskBytes)) {
                return cacheCoverInMemory(coverId, diskBytes)
            }
        }

        // Deduplicate concurrent fetches for the same coverId across list/detail/scroll.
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
        // 1. Pre-matched OpenLibrary cover_i (zero search calls, direct CDN fetch).
        if (target.openLibraryCoverId != null && enricher != null) {
            enricher.fetchDirectCoverBytes(target.openLibraryCoverId, emptyList())
                ?.takeIf(::isLikelyImageBytes)
                ?.let { return it }
        }

        // 2. Direct cover fetch: if both LibGen URL and ISBNs exist, race them concurrently
        // so a dead/slow LibGen fictioncovers server never stalls OpenLibrary's fast ISBN CDN.
        val hasLibgen = target.libgenCoverUrl != null
        val hasIsbnFallback = enricher != null && target.isbns.isNotEmpty()
        val directBytes = when {
            hasLibgen && hasIsbnFallback -> raceDirectCoverSources(target)
            hasLibgen -> fetchLibgenCoverBytes(target.libgenCoverUrl!!)
            hasIsbnFallback -> enricher!!.fetchDirectCoverBytes(null, target.isbns)?.takeIf(::isLikelyImageBytes)
            else -> null
        }
        if (directBytes != null) return directBytes

        // 3. OpenLibrary fallback by title + author search (only when direct sources missed).
        if (enricher != null) {
            enricher.fetchSearchFallbackCoverBytes(target.title, target.authors)
                ?.takeIf(::isLikelyImageBytes)
                ?.let { return it }
        }
        return null
    }

    private suspend fun raceDirectCoverSources(target: CoverTarget): ByteArray? = coroutineScope {
        val libgenUrl = target.libgenCoverUrl ?: return@coroutineScope null
        val activeEnricher = enricher ?: return@coroutineScope null
        val resultChannel = kotlinx.coroutines.channels.Channel<ByteArray?>(capacity = 2)
        val libgenJob = async {
            val bytes = fetchLibgenCoverBytes(libgenUrl)
            resultChannel.trySend(bytes)
            bytes
        }
        val isbnJob = async {
            val bytes = activeEnricher.fetchDirectCoverBytes(null, target.isbns)?.takeIf(::isLikelyImageBytes)
            resultChannel.trySend(bytes)
            bytes
        }
        try {
            repeat(2) {
                val candidate = resultChannel.receive()
                if (candidate != null) {
                    libgenJob.cancel()
                    isbnJob.cancel()
                    return@coroutineScope candidate
                }
            }
            null
        } finally {
            libgenJob.cancel()
            isbnJob.cancel()
            resultChannel.close()
        }
    }

    private suspend fun fetchLibgenCoverBytes(url: String): ByteArray? {
        val res = coverHttp.get(url, MAX_COVER_BYTES, CatalogDebug.newRequestId())
        if (res is CatalogResult.Success) {
            val contentType = res.value.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (contentType.startsWith("image/") && isLikelyImageBytes(res.value.body)) {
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

    private fun registerCover(
        item: LibgenHtmlParser.LibgenSearchItem,
        mirrorBaseUrl: String,
        openLibraryCoverId: Int?,
    ): String {
        val rawPath = item.coverPath?.trim()?.takeIf(String::isNotBlank)
        val libgenUrl = rawPath?.let { path ->
            when {
                path.startsWith("https://", ignoreCase = true) || path.startsWith("http://", ignoreCase = true) -> path
                path.startsWith("/") -> "${mirrorBaseUrl.trimEnd('/')}$path"
                else -> "${mirrorBaseUrl.trimEnd('/')}/$path"
            }
        }
        val coverId = opaqueToken("cover", item.workId, libgenUrl.orEmpty(), openLibraryCoverId?.toString().orEmpty())
        coverTargets[coverId] = CoverTarget(
            libgenCoverUrl = libgenUrl,
            openLibraryCoverId = openLibraryCoverId,
            isbns = item.isbns,
            title = item.title,
            authors = item.authors,
        )
        return coverId
    }

    private data class RankedEntry(
        val item: LibgenHtmlParser.LibgenSearchItem,
        val mirror: String,
        val score: Double,
        val openLibraryCoverId: Int?,
    )

    private fun rankByPopularityAndQuality(
        items: List<Pair<LibgenHtmlParser.LibgenSearchItem, String>>,
        query: CatalogSearchQuery,
        hints: List<OpenLibraryCatalogEnricher.PopularityHint>,
    ): List<RankedEntry> {
        val frequencyByWork = HashMap<String, Int>()
        for ((item, _) in items) {
            val key = normalizedWorkKey(item)
            frequencyByWork[key] = (frequencyByWork[key] ?: 0) + 1
        }

        val queryText = (query.value as? CatalogSearchValue.Text)?.normalized.orEmpty()
        val queryNorm = normalizeForScoring(queryText)
        val queryTokens = queryNorm.split(' ').filter { it.length >= 2 }.toSet()

        return items.mapIndexed { originalIndex, (item, mirror) ->
            val hint = enricher?.matchHint(item.title, item.authors, item.isbns, hints)
            val score = computePopularityScore(
                item = item,
                query = query,
                queryNorm = queryNorm,
                queryTokens = queryTokens,
                workFrequency = frequencyByWork[normalizedWorkKey(item)] ?: 1,
                hint = hint,
            )
            // Tiny tie-breaker preserving original order when scores match.
            RankedEntry(item, mirror, score - originalIndex * 0.0001, hint?.coverId)
        }.sortedByDescending { it.score }
    }

    private fun computePopularityScore(
        item: LibgenHtmlParser.LibgenSearchItem,
        query: CatalogSearchQuery,
        queryNorm: String,
        queryTokens: Set<String>,
        workFrequency: Int,
        hint: OpenLibraryCatalogEnricher.PopularityHint?,
    ): Double {
        var score = when (item.extension?.lowercase(Locale.ROOT)) {
            "epub" -> 1000.0
            "pdf" -> 850.0
            else -> 0.0
        }

        // OpenLibrary global edition_count popularity signal (strongest popularity indicator).
        if (hint != null) {
            if (hint.editionCount > 0) {
                score += minOf(ln(hint.editionCount + 1.0) * 95.0, 550.0)
            }
            if (hint.coverId != null) {
                score += 25.0
            }
        }

        // LibGen multi-upload frequency signal (popular books appear across multiple editions/uploads).
        if (workFrequency > 1) {
            score += minOf((workFrequency - 1) * 45.0, 180.0)
        }

        // Query relevance for title/general searches.
        if (query.field == CatalogSearchField.ALL || query.field == CatalogSearchField.TITLE) {
            val titleNorm = normalizeForScoring(item.title)
            if (queryNorm.isNotBlank()) {
                if (titleNorm == queryNorm) {
                    score += 220.0
                } else if (titleNorm.startsWith(queryNorm)) {
                    score += 120.0
                } else if (titleNorm.contains(queryNorm)) {
                    score += 75.0
                }
                if (queryTokens.isNotEmpty()) {
                    val titleTokens = titleNorm.split(' ').filter { it.length >= 2 }.toSet()
                    if (titleTokens.isNotEmpty()) {
                        val overlap = queryTokens.intersect(titleTokens).size.toDouble() / queryTokens.size.toDouble()
                        score += overlap * 90.0
                    }
                }
            }
        }

        // Editorial metadata completeness.
        if (item.isbns.isNotEmpty()) score += 55.0
        if (!item.publisher.isNullOrBlank()) score += 35.0
        if (!item.year.isNullOrBlank()) score += 15.0
        if (item.authors.isNotEmpty()) score += 15.0

        // Penalize obvious samplers/summaries/spam anthologies unless explicitly searched.
        val titleLower = normalizeForScoring(item.title)
        if (SPAM_TITLE_MARKERS.any { marker -> titleLower.contains(marker) && !queryNorm.contains(marker) }) {
            score -= 90.0
        }

        return score
    }

    /** Collapses identical `(title, author, extension)` duplicates within a page, keeping the top-scored copy. */
    private fun deduplicateEditions(ranked: List<RankedEntry>): List<RankedEntry> {
        val seen = HashSet<String>()
        return ranked.filter { entry ->
            val key = "${normalizedWorkKey(entry.item)}\u0000${entry.item.extension.orEmpty()}"
            seen.add(key)
        }
    }

    private fun normalizedWorkKey(item: LibgenHtmlParser.LibgenSearchItem): String {
        val title = normalizeForScoring(item.title)
        val author = normalizeForScoring(item.authors.firstOrNull().orEmpty())
        return "$title\u0000$author"
    }

    private fun normalizeForScoring(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    private suspend fun fetchSearchPageWithMirrorFailover(
        pathAndQuery: String,
        maxBytes: Long,
        requestId: String,
        preferredMirror: String?,
        startedNanos: Long,
    ): CatalogResult<Pair<String, LibgenHtmlParser.LibgenSearchPage>> {
        val mirrors = orderedMirrorsStartingWith(preferredMirror)
        var bestError: CatalogError? = null
        val transientRetryMirrors = LinkedHashSet<String>()

        suspend fun attemptMirror(mirror: String): CatalogResult<LibgenHtmlParser.LibgenSearchPage>? {
            currentCoroutineContext().ensureActive()
            val url = "${mirror.trimEnd('/')}$pathAndQuery"
            return when (val result = http.get(url, maxBytes, requestId)) {
                is CatalogResult.Success -> {
                    val html = result.value.body.toString(Charsets.UTF_8)
                    if (isServerOverloadHtml(html)) {
                        bestError = preferMoreInformativeError(bestError, CatalogError.Http(503, html.length))
                        transientRetryMirrors.add(mirror)
                        null
                    } else {
                        try {
                            val parsed = LibgenHtmlParser.parseSearchPage(html)
                            rememberHealthyMirror(mirror)
                            CatalogResult.Success(parsed)
                        } catch (e: LibgenHtmlParser.LibgenParseException) {
                            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                                "phase" to "libgen_parse_error", "requestId" to requestId,
                                "reason" to CatalogDebug.sanitizeMessage(e.message ?: "parse error"),
                                "durationMs" to ((System.nanoTime() - startedNanos) / 1_000_000),
                            ))
                            bestError = preferMoreInformativeError(
                                bestError,
                                CatalogError.Parse(e.message ?: "invalid libgen search HTML"),
                            )
                            null
                        }
                    }
                }
                is CatalogResult.Failure -> {
                    bestError = preferMoreInformativeError(bestError, result.error)
                    if (isTransientRetryableError(result.error)) {
                        transientRetryMirrors.add(mirror)
                    }
                    if (!shouldFailover(result.error)) result else null
                }
            }
        }

        // Pass 1: fast failover across every mirror so a healthy mirror answers without delay.
        for (mirror in mirrors) {
            when (val outcome = attemptMirror(mirror)) {
                is CatalogResult.Success -> return CatalogResult.Success(mirror to outcome.value)
                is CatalogResult.Failure -> return outcome
                null -> Unit
            }
        }

        // Pass 2: if all mirrors failed, retry only mirrors that returned a transient
        // 5xx / timeout / MySQL overload once after a short backoff.
        if (transientRetryMirrors.isNotEmpty() && overloadRetryBackoffsMs.isNotEmpty()) {
            delay(overloadRetryBackoffsMs[0])
            val retryList = transientRetryMirrors.toList()
            for (mirror in retryList) {
                when (val outcome = attemptMirror(mirror)) {
                    is CatalogResult.Success -> return CatalogResult.Success(mirror to outcome.value)
                    is CatalogResult.Failure -> return outcome
                    null -> Unit
                }
            }
        }

        return CatalogResult.Failure(
            bestError ?: CatalogError.Network("no reachable LibGen mirror", NetworkFailure.CONNECTION),
        )
    }

    private fun isTransientRetryableError(error: CatalogError): Boolean =
        (error is CatalogError.Http && error.status in 500..599) ||
            (error is CatalogError.Network && error.failure == NetworkFailure.TIMEOUT)

    /**
     * Prevents dead fallback mirrors (e.g. DNS-failing hosts) from overwriting a
     * higher-signal error (such as HTTP 503 overload, timeout, or invalid file)
     * already observed on a reachable mirror.
     */
    private fun preferMoreInformativeError(previous: CatalogError?, candidate: CatalogError): CatalogError {
        if (previous == null) return candidate
        return if (errorSignalPriority(candidate) >= errorSignalPriority(previous)) candidate else previous
    }

    private fun errorSignalPriority(error: CatalogError): Int = when (error) {
        is CatalogError.Http,
        is CatalogError.Parse,
        is CatalogError.SizeExceeded,
        is CatalogError.PolicyViolation,
        is CatalogError.NotEligible -> 4
        is CatalogError.Network -> when (error.failure) {
            NetworkFailure.TIMEOUT -> 3
            NetworkFailure.REDIRECT, NetworkFailure.OTHER -> 2
            NetworkFailure.CONNECTION -> 1
        }
        is CatalogError.Io -> 2
        else -> 1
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
        is CatalogError.Http -> error.status in 500..599 || error.status == 403 || error.status == 429
        else -> false
    }

    private fun buildEdition(
        item: LibgenHtmlParser.LibgenSearchItem,
        detail: LibgenHtmlParser.LibgenEditionDetail?,
        mirrorBaseUrl: String,
        coverId: String?,
    ): CatalogEdition {
        val title = detail?.title?.takeIf(String::isNotBlank) ?: item.title
        val authors = item.authors.map { CatalogAuthor(it) }.ifEmpty {
            detail?.author?.takeIf(String::isNotBlank)?.let { listOf(CatalogAuthor(it)) }.orEmpty()
        }
        val publisher = item.publisher ?: detail?.publisher
        val year = item.year ?: detail?.year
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

        val descriptionParts = buildList {
            val series = item.series ?: detail?.series?.takeIf { !it.equals(title, ignoreCase = true) }
            if (!series.isNullOrBlank()) add(series)
            val editionText = detail?.edition?.takeIf(String::isNotBlank)
            if (editionText != null) add(editionText)
            val pages = item.pages ?: detail?.pages
            if (!pages.isNullOrBlank()) add("$pages p.")
            val commentary = detail?.commentary?.takeIf(String::isNotBlank)
            if (commentary != null) add(commentary)
        }

        val mediaType = item.extension?.let(EXTENSION_MEDIA_TYPES::get)
        val files = if (mediaType != null) {
            val fileLocations = if (mediaType in CatalogFormats.SUPPORTED_APP_FORMATS && item.md5 != null) {
                val locationId = opaqueToken("loc", item.workId, mediaType, item.md5)
                locations[locationId] = ResolvedResource(mediaType, item.md5, mirrorBaseUrl)
                val label = listOfNotNull(item.extension.uppercase(Locale.ROOT), item.sizeLabel)
                    .joinToString(" · ")
                listOf(CatalogLocation(locationId, displayLabel = label, sizeBytes = item.sizeBytes, hash = item.md5))
            } else {
                emptyList()
            }
            listOf(CatalogFile(mediaType, sizeBytes = item.sizeBytes, hash = item.md5, locations = fileLocations))
        } else {
            emptyList()
        }

        return CatalogEdition(
            sourceId = CatalogSourceId.LIBGEN,
            id = item.editionId ?: item.workId,
            workId = item.workId,
            title = title,
            authors = authors,
            languages = languages,
            identifiers = identifiers,
            publisher = publisher,
            year = year,
            description = descriptionParts.joinToString(" · ").ifBlank { null },
            coverId = coverId,
            files = files,
            copyright = CopyrightStatus.UNKNOWN,
            downloadCount = null,
            rightsJurisdiction = null,
        )
    }

    private fun toCatalogWork(item: LibgenHtmlParser.LibgenSearchItem, coverId: String?): CatalogWork =
        CatalogWork(
            sourceId = CatalogSourceId.LIBGEN,
            id = item.workId,
            title = item.title,
            authors = item.authors.map { CatalogAuthor(it) },
            formatLabel = item.extension?.uppercase(Locale.ROOT),
            year = item.year,
            language = item.languageRaw,
            sizeLabel = item.sizeLabel,
            coverId = coverId,
        )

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
        const val MAX_HTML_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_CACHE_ENTRIES = 80
        private const val MAX_CACHED_ITEMS = 600
        private const val MAX_CACHED_PAGES = 100
        private const val MAX_LANGUAGE_SCAN_PAGES = 3
        private const val MIN_LANGUAGE_FILTER_RESULTS = 8
        private const val POPULARITY_HINTS_WAIT_MS = 1_500L
        private const val RESOLVE_ENRICH_TIMEOUT_MS = 2_500L

        private val SPAM_TITLE_MARKERS = listOf("sampler", "summary", "resumen", "study guide", "guia de estudio")

        private val DEFAULT_OVERLOAD_BACKOFFS_MS = longArrayOf(500L, 1_300L)

        private val SERVER_OVERLOAD_MARKERS = listOf(
            "max_user_connections",
            "could not connect to the database",
            "too many connections",
            "error establishing a database connection",
            "service temporarily unavailable",
            "welcome to nginx!",
        )

        internal fun isServerOverloadHtml(html: String): Boolean {
            if (html.isBlank()) return false
            val sample = html.take(2048).lowercase(Locale.ROOT)
            return SERVER_OVERLOAD_MARKERS.any { sample.contains(it) }
        }

        /** Curated LibGen+ mirrors sharing the `/index.php`, `/json.php`, `/ads.php`, `/get.php` interface. */
        val DEFAULT_MIRRORS: List<String> = listOf(
            "https://libgen.vg",
            "https://libgen.li",
            "https://libgen.bz",
            "https://libgen.la",
        )

        /**
         * Strict HTTPS/443 transport policy for LibGen mirrors and their official
         * file-delivery CDN redirects (`booksdl.*`). Every redirect hop is
         * re-validated against this allow-list.
         */
        val POLICY = UrlPolicy(
            allowedSchemes = setOf("https"),
            allowedHosts = setOf(
                "libgen.vg",
                "libgen.li",
                "libgen.bz",
                "libgen.la",
                "booksdl.lc",
                "booksdl.org",
                "booksdl.bz",
                "download.booksdl.org",
            ),
            allowedHostSuffixes = setOf(
                ".booksdl.lc",
                ".booksdl.org",
                ".booksdl.bz",
                ".libgen.vg",
                ".libgen.li",
                ".libgen.bz",
                ".libgen.la",
            ),
            allowedPorts = setOf(443),
            maxRedirects = 5,
        )

        private val EXTENSION_MEDIA_TYPES: Map<String, String> = mapOf(
            "epub" to CatalogFormats.EPUB,
            "pdf" to CatalogFormats.PDF,
            "mobi" to "application/x-mobipocket-ebook",
            "azw3" to "application/vnd.amazon.ebook",
            "djvu" to "image/vnd.djvu",
            "cbz" to "application/vnd.comicbook+zip",
            "fb2" to "application/x-fictionbook+xml",
        )

        fun networkConfig(): CatalogNetworkConfig = CatalogNetworkConfig(
            connectTimeoutMs = 8_000,
            readTimeoutMs = 25_000,
            urlPolicy = POLICY,
            retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
            acceptHeader = "text/html, application/json, application/epub+zip, application/pdf, application/octet-stream, image/*, */*;q=0.8",
        )

        fun httpClient(): CatalogHttpClient = CatalogHttpClient(networkConfig())

        /** Dedicated download transport with a longer read timeout for slower LibGen CDN streams. */
        fun downloadHttpClient(): CatalogHttpClient = CatalogHttpClient(
            networkConfig().copy(
                connectTimeoutMs = 10_000,
                readTimeoutMs = 45_000,
            ),
        )

        /** Fast-failing HTTP client specifically for cover thumbnails so broken image mirrors fail quickly. */
        fun coverHttpClient(): CatalogHttpClient = CatalogHttpClient(
            networkConfig().copy(
                connectTimeoutMs = 3_500,
                readTimeoutMs = 5_000,
            ),
        )

        internal fun buildSearchPath(query: CatalogSearchQuery): String {
            val rawValue = when (val v = query.value) {
                is CatalogSearchValue.Text -> v.normalized
                is CatalogSearchValue.Isbn -> v.canonical
                is CatalogSearchValue.Year -> v.year.toString()
                is CatalogSearchValue.Language -> v.code
            }
            if (query.field == CatalogSearchField.GENRE) {
                val preset = LibgenGenres.match(rawValue)
                val searchTerm = preset?.queryTermFor(query.languageFilter) ?: rawValue
                val topics = preset?.topics ?: listOf("f", "l")
                val encoded = URLEncoder.encode(searchTerm, Charsets.UTF_8.name())
                val topicParams = topics.joinToString("") { "&topics%5B%5D=$it" }
                return "/index.php?req=$encoded" +
                    "&objects%5B%5D=f&objects%5B%5D=e&objects%5B%5D=s&objects%5B%5D=a&objects%5B%5D=p&objects%5B%5D=w" +
                    "$topicParams&res=25&covers=on"
            }
            val encoded = URLEncoder.encode(rawValue, Charsets.UTF_8.name())
            val columnParam = when (query.field) {
                CatalogSearchField.TITLE -> "&columns%5B%5D=t"
                CatalogSearchField.AUTHOR -> "&columns%5B%5D=a"
                CatalogSearchField.ISBN -> "&columns%5B%5D=i"
                CatalogSearchField.YEAR -> "&columns%5B%5D=y"
                CatalogSearchField.ALL, CatalogSearchField.GENRE, CatalogSearchField.LANGUAGE -> ""
            }
            return "/index.php?req=$encoded$columnParam" +
                "&objects%5B%5D=f&objects%5B%5D=e&objects%5B%5D=s&objects%5B%5D=a&objects%5B%5D=p&objects%5B%5D=w" +
                "&topics%5B%5D=l&topics%5B%5D=f&res=25&covers=on"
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
