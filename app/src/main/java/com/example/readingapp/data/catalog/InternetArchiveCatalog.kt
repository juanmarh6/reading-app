package com.example.readingapp.data.catalog

import com.example.readingapp.data.EpubBookParser
import com.example.readingapp.data.LocalBookImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Internet Archive (`archive.org`) catalog adapter implementing open-book
 * discovery via `/advancedsearch.php`, file resolution via `/metadata/<id>/files`,
 * direct EPUB/PDF acquisition via `/download/<id>/<file>`, and cover loading via
 * `/services/img/<id>` backed by in-memory LRU + optional disk cache.
 *
 * Search queries strictly exclude borrow-only/DRM collections (`inlibrary`,
 * `printdisabled`, `lending`) and require open EPUB or Text PDF formats so
 * discovered items can be downloaded directly without lending gates.
 */
class InternetArchiveCatalog internal constructor(
    private val http: CatalogHttpClient,
    private val downloadDir: File,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val coverHttp: CatalogHttpClient,
    private val coverDiskCache: CatalogCoverDiskCache?,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
) : CatalogAdapter {

    constructor(
        http: CatalogHttpClient,
        downloadDir: File,
        baseUrl: String = DEFAULT_BASE_URL,
        debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
    ) : this(
        http = http,
        downloadDir = downloadDir,
        baseUrl = baseUrl,
        coverHttp = coverHttpClient(),
        coverDiskCache = CatalogCoverDiskCache(File(downloadDir, "ia_catalog_covers")),
        debug = debug,
    )

    private data class CachedWorkMeta(
        val identifier: String,
        val title: String,
        val authors: List<CatalogAuthor>,
        val year: String?,
        val languages: List<String>,
        val publisher: String?,
        val description: String?,
        val downloadCount: Int?,
        val formatLabel: String,
        val coverId: String,
    )

    internal data class SelectedFile(
        val fileName: String,
        val mediaType: String,
        val sizeBytes: Long?,
        val hash: String?,
    )

    private data class ResolvedResource(
        val mediaType: String,
        val downloadUrl: String,
        val hash: String?,
    )

    private data class PageContinuation(
        val query: CatalogSearchQuery,
        val page: Int,
    )

    private sealed interface CoverFetchOutcome {
        data class Found(val bytes: ByteArray) : CoverFetchOutcome
        data object Missing : CoverFetchOutcome
        data object LeaderCancelled : CoverFetchOutcome
    }

    private val cachedItems = ConcurrentHashMap<String, CachedWorkMeta>()
    private val locations = ConcurrentHashMap<String, ResolvedResource>()
    private val pageContinuations = ConcurrentHashMap<String, PageContinuation>()
    private val coverTargets = ConcurrentHashMap<String, String>()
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

    override val source: CatalogSource = CatalogSource(CatalogSourceId.INTERNET_ARCHIVE, "Internet Archive")

    override val capabilities: CatalogCapabilities = CatalogCapabilities(
        search = true,
        resolve = true,
        acquire = true,
        supportedFormats = CatalogFormats.SUPPORTED_APP_FORMATS,
        searchFields = CatalogSearchCapabilities(
            setOf(
                CatalogSearchField.ALL,
                CatalogSearchField.TITLE,
                CatalogSearchField.AUTHOR,
                CatalogSearchField.GENRE,
                CatalogSearchField.YEAR,
                CatalogSearchField.ISBN,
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

        val pageNumber = if (page == null) {
            1
        } else {
            val continuation = pageContinuations[page.token]
            if (continuation == null || continuation.query != query) {
                return CatalogResult.Failure(CatalogError.UnresolvedPage(page.token))
            }
            continuation.page
        }

        val url = buildSearchUrl(baseUrl, query, pageNumber)
        val response = when (val res = http.get(url, CatalogLimits.MAX_JSON_BYTES, requestId)) {
            is CatalogResult.Failure -> return res
            is CatalogResult.Success -> res.value
        }

        val parsed = try {
            parseSearchResponse(response.body.toString(Charsets.UTF_8), pageNumber)
        } catch (e: JSONException) {
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "ia_search_parse_error", "requestId" to requestId,
                "reason" to CatalogDebug.sanitizeMessage(e.message ?: "invalid json"),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ))
            return CatalogResult.Failure(CatalogError.Parse("invalid Internet Archive search JSON"))
        }

        trimCachesIfNeeded()
        val works = parsed.items.map { meta ->
            cachedItems[meta.identifier] = meta
            coverTargets[meta.coverId] = meta.identifier
            meta.toCatalogWork()
        }

        val nextPage = if (parsed.docsCount > 0 && parsed.start + parsed.docsCount < parsed.numFound) {
            val nextPageNumber = pageNumber + 1
            val token = opaqueToken(
                "page",
                source.id.value,
                query.field.name,
                query.value.toString(),
                query.languageFilter.orEmpty(),
                nextPageNumber.toString(),
            )
            pageContinuations[token] = PageContinuation(query, nextPageNumber)
            CatalogPage(token)
        } else {
            null
        }

        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "ia_search_done", "requestId" to requestId,
            "page" to pageNumber, "works" to works.size,
            "numFound" to parsed.numFound, "hasNext" to (nextPage != null),
            "durationMs" to ((System.nanoTime() - started) / 1_000_000),
        ))
        return CatalogResult.Success(CatalogPageResult(works, nextPage))
    }

    override suspend fun resolveWork(workId: String, requestId: String): CatalogResult<CatalogWorkDetail> {
        val started = System.nanoTime()
        val cleanId = workId.trim()
        if (cleanId.isEmpty() || cleanId.contains('/') || cleanId.contains("..")) {
            return CatalogResult.Failure(CatalogError.Parse("invalid Internet Archive identifier"))
        }

        val url = "${baseUrl.trimEnd('/')}/metadata/${urlEncodePathSegment(cleanId)}/files"
        val response = when (val res = http.get(url, MAX_METADATA_JSON_BYTES, requestId)) {
            is CatalogResult.Failure -> return res
            is CatalogResult.Success -> res.value
        }

        val selectedFiles = try {
            selectBestFiles(cleanId, response.body.toString(Charsets.UTF_8))
        } catch (e: JSONException) {
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "ia_resolve_parse_error", "requestId" to requestId,
                "workId" to cleanId,
                "reason" to CatalogDebug.sanitizeMessage(e.message ?: "invalid json"),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ))
            return CatalogResult.Failure(CatalogError.Parse("invalid Internet Archive metadata JSON"))
        }

        val cached = cachedItems[cleanId]
        val coverId = cached?.coverId ?: opaqueToken("cover", source.id.value, cleanId)
        coverTargets[coverId] = cleanId

        val encodedWorkId = urlEncodePathSegment(cleanId)
        val catalogFiles = selectedFiles.map { file ->
            val downloadUrl = "${baseUrl.trimEnd('/')}/download/$encodedWorkId/${urlEncodePathSegment(file.fileName)}"
            val locationId = opaqueToken("loc", source.id.value, cleanId, file.mediaType, file.fileName)
            locations[locationId] = ResolvedResource(
                mediaType = file.mediaType,
                downloadUrl = downloadUrl,
                hash = file.hash,
            )
            val formatLabel = if (file.mediaType == CatalogFormats.EPUB) "EPUB" else "PDF"
            val sizeLabel = file.sizeBytes?.let(::formatSizeLabel)
            val displayLabel = listOfNotNull(formatLabel, sizeLabel).joinToString(" · ")
            CatalogFile(
                mediaType = file.mediaType,
                sizeBytes = file.sizeBytes,
                hash = file.hash,
                locations = listOf(
                    CatalogLocation(
                        id = locationId,
                        displayLabel = displayLabel,
                        sizeBytes = file.sizeBytes,
                        hash = file.hash,
                    ),
                ),
            )
        }

        val edition = CatalogEdition(
            sourceId = CatalogSourceId.INTERNET_ARCHIVE,
            id = cleanId,
            workId = cleanId,
            title = cached?.title ?: cleanId,
            authors = cached?.authors ?: emptyList(),
            languages = cached?.languages ?: emptyList(),
            identifiers = listOf(CatalogIdentifier(IdentifierScheme.OTHER, cleanId)),
            publisher = cached?.publisher,
            year = cached?.year,
            description = cached?.description,
            coverId = coverId,
            files = catalogFiles,
            copyright = CopyrightStatus.PUBLIC_DOMAIN,
            downloadCount = cached?.downloadCount,
            rightsJurisdiction = null,
        )

        val work = cached?.toCatalogWork() ?: CatalogWork(
            sourceId = CatalogSourceId.INTERNET_ARCHIVE,
            id = cleanId,
            title = edition.title,
            authors = edition.authors,
            formatLabel = selectedFiles.firstOrNull()?.let {
                if (it.mediaType == CatalogFormats.EPUB) "EPUB" else "PDF"
            },
            coverId = coverId,
        )

        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "ia_resolve_done", "requestId" to requestId,
            "workId" to cleanId, "files" to catalogFiles.size,
            "durationMs" to ((System.nanoTime() - started) / 1_000_000),
        ))
        return CatalogResult.Success(CatalogWorkDetail(work, listOf(edition)))
    }

    override suspend fun acquire(
        location: CatalogLocation,
        onProgress: (Long, Long?) -> Unit,
    ): CatalogResult<AcquiredFile> {
        val resolved = locations[location.id]
            ?: return CatalogResult.Failure(CatalogError.UnresolvedLocation(location.id))
        if (resolved.mediaType !in CatalogFormats.SUPPORTED_APP_FORMATS) {
            return CatalogResult.Failure(CatalogError.NotEligible("unsupported media type: ${resolved.mediaType}"))
        }

        if (!downloadDir.exists()) downloadDir.mkdirs()
        val ext = if (resolved.mediaType == CatalogFormats.PDF) "pdf" else "epub"
        val tempFile = File(downloadDir, "ia-${UUID.randomUUID()}.$ext")
        val downloaded = try {
            http.download(resolved.downloadUrl, tempFile, CatalogLimits.MAX_EPUB_BYTES, onProgress = onProgress)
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
                if (contentType == "text/html" || !isValidPayload(tempFile, resolved.mediaType)) {
                    tempFile.delete()
                    CatalogResult.Failure(CatalogError.Parse("downloaded payload is not a valid $ext file"))
                } else {
                    CatalogResult.Success(
                        AcquiredFile(
                            file = tempFile,
                            mediaType = resolved.mediaType,
                            bytes = fileResult.bytes,
                            hash = resolved.hash,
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

        val identifier = coverTargets[coverId] ?: return null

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
                val resolved = fetchCoverBytesFromNetwork(identifier)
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

    private suspend fun fetchCoverBytesFromNetwork(identifier: String): ByteArray? {
        val url = "${baseUrl.trimEnd('/')}/services/img/${urlEncodePathSegment(identifier)}"
        val res = coverHttp.get(url, MAX_COVER_BYTES, CatalogDebug.newRequestId())
        if (res is CatalogResult.Success) {
            val contentType = res.value.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val acceptableType = contentType.isEmpty() ||
                contentType.startsWith("image/") ||
                contentType == "application/octet-stream"
            if (acceptableType && isLikelyImageBytes(res.value.body)) {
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

    private data class ParsedSearchPage(
        val items: List<CachedWorkMeta>,
        val numFound: Int,
        val start: Int,
        val docsCount: Int,
    )

    private fun parseSearchResponse(json: String, pageNumber: Int): ParsedSearchPage {
        val root = JSONObject(json)
        val responseObj = root.optJSONObject("response")
            ?: throw JSONException("missing response object")
        val numFound = responseObj.optInt("numFound", 0).coerceAtLeast(0)
        val start = responseObj.optInt("start", (pageNumber - 1) * DEFAULT_ROWS).coerceAtLeast(0)
        val docs = responseObj.optJSONArray("docs")
            ?: throw JSONException("missing docs array")

        val items = ArrayList<CachedWorkMeta>(docs.length())
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val identifier = extractFirstString(doc, "identifier")?.takeIf(String::isNotBlank) ?: continue
            val title = extractFirstString(doc, "title")?.takeIf(String::isNotBlank) ?: identifier
            val authors = extractStringList(doc, "creator").map { CatalogAuthor(it) }
            val year = extractFirstString(doc, "year")
            val languages = extractStringList(doc, "language").distinct()
            val publisher = extractFirstString(doc, "publisher")
            val description = extractJoinedString(doc, "description")?.let(::stripHtmlTags)?.takeIf(String::isNotBlank)
            val formats = extractStringList(doc, "format")
            val formatLabel = if (formats.any { it.equals("EPUB", ignoreCase = true) }) "EPUB" else "PDF"
            val downloads = extractInt(doc, "downloads")
            val coverId = opaqueToken("cover", source.id.value, identifier)

            items.add(
                CachedWorkMeta(
                    identifier = identifier,
                    title = title,
                    authors = authors,
                    year = year,
                    languages = languages,
                    publisher = publisher,
                    description = description,
                    downloadCount = downloads,
                    formatLabel = formatLabel,
                    coverId = coverId,
                ),
            )
        }
        return ParsedSearchPage(
            items = items,
            numFound = numFound,
            start = start,
            docsCount = docs.length(),
        )
    }

    private fun CachedWorkMeta.toCatalogWork(): CatalogWork = CatalogWork(
        sourceId = CatalogSourceId.INTERNET_ARCHIVE,
        id = identifier,
        title = title,
        authors = authors,
        formatLabel = formatLabel,
        year = year,
        language = languages.firstOrNull(),
        sizeLabel = null,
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

    private fun trimCachesIfNeeded() {
        if (cachedItems.size > MAX_CACHED_ITEMS) cachedItems.clear()
        if (locations.size > MAX_CACHED_ITEMS) locations.clear()
        if (pageContinuations.size > MAX_CACHED_PAGES) pageContinuations.clear()
        if (coverTargets.size > MAX_CACHED_ITEMS) coverTargets.clear()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://archive.org"
        const val DEFAULT_ROWS = 24
        private const val MAX_METADATA_JSON_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_BYTES = 2L * 1024 * 1024
        private const val MAX_COVER_CACHE_ENTRIES = 80
        private const val MAX_CACHED_ITEMS = 600
        private const val MAX_CACHED_PAGES = 100

        private const val OPEN_BOOKS_FILTER =
            """mediatype:texts AND (format:EPUB OR format:"Text PDF") AND -collection:inlibrary AND -collection:printdisabled AND -collection:lending"""

        private const val SEARCH_FIELDS_PARAM =
            "identifier,title,creator,year,language,format,downloads,publisher,description"

        private val LANGUAGE_FILTER_MAP: Map<String, String> = mapOf(
            "es" to "(spa OR Spanish)",
            "en" to "(eng OR English)",
            "fr" to "(fre OR French)",
            "de" to "(ger OR German)",
            "it" to "(ita OR Italian)",
            "pt" to "(por OR Portuguese)",
        )

        private val LUCENE_SPECIAL_CHARS = Regex("""[+\-&|!(){}\[\]^"~*?:\\/]""")
        private val HTML_TAG_REGEX = Regex("<[^>]+>")

        /**
         * Strict HTTPS/443 transport policy for `archive.org` and its download
         * storage subdomains (`*.archive.org`). Every redirect hop is re-checked.
         */
        val POLICY = UrlPolicy(
            allowedSchemes = setOf("https"),
            allowedHosts = setOf("archive.org"),
            allowedHostSuffixes = setOf(".archive.org"),
            allowedPorts = setOf(443),
            maxRedirects = 5,
        )

        fun networkConfig(): CatalogNetworkConfig = CatalogNetworkConfig(
            connectTimeoutMs = 10_000,
            readTimeoutMs = 25_000,
            urlPolicy = POLICY,
            retryPolicy = CatalogRetryPolicy(maxAttempts = 2, backoffMs = 300),
            acceptHeader = "application/json, application/epub+zip, application/pdf, application/octet-stream, image/*, */*;q=0.8",
        )

        fun httpClient(): CatalogHttpClient = CatalogHttpClient(networkConfig())

        fun coverHttpClient(): CatalogHttpClient = CatalogHttpClient(
            networkConfig().copy(
                connectTimeoutMs = 4_000,
                readTimeoutMs = 6_000,
                retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
            ),
        )

        internal fun buildLuceneQuery(query: CatalogSearchQuery): String {
            val rawValue = when (val v = query.value) {
                is CatalogSearchValue.Text -> v.normalized
                is CatalogSearchValue.Isbn -> v.canonical
                is CatalogSearchValue.Year -> v.year.toString()
                is CatalogSearchValue.Language -> v.code
            }

            val fieldClause = when (query.field) {
                CatalogSearchField.GENRE -> {
                    val term = LibgenGenres.match(rawValue)?.queryTermFor(query.languageFilter) ?: rawValue
                    val clean = sanitizeLuceneTerm(term)
                    if (clean.isNotEmpty()) "subject:($clean)" else ""
                }
                CatalogSearchField.TITLE -> {
                    val clean = sanitizeLuceneTerm(rawValue)
                    if (clean.isNotEmpty()) "title:($clean)" else ""
                }
                CatalogSearchField.AUTHOR -> {
                    val clean = sanitizeLuceneTerm(rawValue)
                    if (clean.isNotEmpty()) "creator:($clean)" else ""
                }
                CatalogSearchField.YEAR -> "year:$rawValue"
                CatalogSearchField.ISBN -> "isbn:$rawValue"
                CatalogSearchField.ALL -> {
                    val clean = sanitizeLuceneTerm(rawValue)
                    if (clean.isNotEmpty()) "($clean)" else ""
                }
                CatalogSearchField.LANGUAGE -> ""
            }

            val languageClause = query.languageFilter
                ?.lowercase(Locale.ROOT)
                ?.let { code ->
                    val mapped = LANGUAGE_FILTER_MAP[code] ?: "(${sanitizeLuceneTerm(code)})"
                    "language:$mapped"
                }
                .orEmpty()

            return listOf(fieldClause, languageClause, OPEN_BOOKS_FILTER)
                .filter(String::isNotBlank)
                .joinToString(" AND ")
        }

        internal fun buildSearchUrl(
            baseUrl: String = DEFAULT_BASE_URL,
            query: CatalogSearchQuery,
            page: Int = 1,
        ): String {
            val encodedQuery = URLEncoder.encode(buildLuceneQuery(query), Charsets.UTF_8.name())
            return "${baseUrl.trimEnd('/')}/advancedsearch.php" +
                "?q=$encodedQuery" +
                "&fl%5B%5D=$SEARCH_FIELDS_PARAM" +
                "&sort%5B%5D=downloads+desc" +
                "&rows=$DEFAULT_ROWS" +
                "&page=$page" +
                "&output=json"
        }

        internal fun selectBestFiles(workId: String, filesJson: String): List<SelectedFile> {
            val root = JSONObject(filesJson)
            val resultArray = root.optJSONArray("result")
                ?: throw JSONException("missing result array in metadata files response")

            val workIdLower = workId.lowercase(Locale.ROOT)
            var bestEpub: Pair<Int, SelectedFile>? = null
            var bestPdf: Pair<Int, SelectedFile>? = null

            for (i in 0 until resultArray.length()) {
                val obj = resultArray.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                if (name.isEmpty() || name.contains("..")) continue
                if (isPrivateFile(obj)) continue

                val nameLower = name.lowercase(Locale.ROOT)
                val baseNameLower = nameLower.substringAfterLast('/')
                val formatLower = obj.optString("format", "").trim().lowercase(Locale.ROOT)
                val sourceLower = obj.optString("source", "").trim().lowercase(Locale.ROOT)

                if (isEncryptedOrMetadata(baseNameLower, formatLower, sourceLower)) continue

                val sizeBytes = parsePositiveLong(obj, "size")
                val hash = obj.optString("md5", "").trim().takeIf(String::isNotBlank)
                    ?: obj.optString("sha1", "").trim().takeIf(String::isNotBlank)

                when {
                    baseNameLower.endsWith(".epub") -> {
                        val score = scoreEpubCandidate(baseNameLower, workIdLower, formatLower, sourceLower, sizeBytes)
                        val candidate = SelectedFile(name, CatalogFormats.EPUB, sizeBytes, hash)
                        if (bestEpub == null || score > bestEpub!!.first) {
                            bestEpub = score to candidate
                        }
                    }
                    baseNameLower.endsWith(".pdf") -> {
                        val score = scorePdfCandidate(baseNameLower, workIdLower, formatLower, sourceLower, sizeBytes)
                        val candidate = SelectedFile(name, CatalogFormats.PDF, sizeBytes, hash)
                        if (bestPdf == null || score > bestPdf!!.first) {
                            bestPdf = score to candidate
                        }
                    }
                }
            }

            return listOfNotNull(bestEpub?.second, bestPdf?.second)
        }

        private fun isPrivateFile(obj: JSONObject): Boolean {
            if (!obj.has("private") || obj.isNull("private")) return false
            val raw = obj.opt("private")
            return when (raw) {
                is Boolean -> raw
                is String -> raw.equals("true", ignoreCase = true) || raw == "1"
                is Number -> raw.toInt() != 0
                else -> false
            }
        }

        private fun isEncryptedOrMetadata(baseNameLower: String, formatLower: String, sourceLower: String): Boolean {
            if (sourceLower == "metadata" || formatLower == "metadata") return true
            if (baseNameLower.contains("_encrypted") || baseNameLower.contains("encrypted")) return true
            if (formatLower.contains("encrypted") || formatLower.contains("lcp")) return true
            val stem = baseNameLower.substringBeforeLast('.')
            if (stem == "meta" || stem.endsWith("_meta") || stem.endsWith("-meta") ||
                stem.startsWith("meta_") || stem.startsWith("meta-")
            ) {
                return true
            }
            return false
        }

        private fun scoreEpubCandidate(
            baseNameLower: String,
            workIdLower: String,
            formatLower: String,
            sourceLower: String,
            sizeBytes: Long?,
        ): Int {
            var score = 100
            if (baseNameLower == "$workIdLower.epub") score += 25
            if (formatLower == "epub") score += 15
            if (sourceLower == "original") score += 10
            if (baseNameLower.contains("_daisy") || baseNameLower.contains("_hocr") || baseNameLower.contains("_abbyy")) {
                score -= 20
            }
            if (sizeBytes != null && sizeBytes > 0) score += 5
            return score
        }

        private fun scorePdfCandidate(
            baseNameLower: String,
            workIdLower: String,
            formatLower: String,
            sourceLower: String,
            sizeBytes: Long?,
        ): Int {
            var score = 100
            val isTextVariant = baseNameLower.endsWith("_text.pdf")
            val isBwVariant = baseNameLower.endsWith("_bw.pdf")
            val isImageVariant = baseNameLower.endsWith("_image.pdf") ||
                baseNameLower.endsWith("_img.pdf") ||
                baseNameLower.endsWith("_scan.pdf")
            val isCompressedVariant = baseNameLower.endsWith("_luratech.pdf") || baseNameLower.endsWith("_mrc.pdf")

            when {
                isImageVariant -> score -= 45
                isBwVariant -> score -= 40
                isTextVariant -> score -= 30
                isCompressedVariant -> score -= 20
                else -> score += 15
            }

            if (baseNameLower == "$workIdLower.pdf") score += 25
            if (formatLower == "text pdf" || formatLower == "pdf") score += 15
            if (sourceLower == "original") score += 10
            if (sizeBytes != null && sizeBytes > 0) score += 5
            return score
        }

        internal fun urlEncodePathSegment(segment: String): String =
            segment.split('/').joinToString("/") { part ->
                URLEncoder.encode(part, Charsets.UTF_8.name())
                    .replace("+", "%20")
                    .replace("%7E", "~")
            }

        private fun sanitizeLuceneTerm(raw: String): String =
            LUCENE_SPECIAL_CHARS.replace(raw, " ")
                .replace(Regex("\\s+"), " ")
                .trim()

        private fun extractStringList(obj: JSONObject, key: String): List<String> {
            if (!obj.has(key) || obj.isNull(key)) return emptyList()
            val value = obj.opt(key) ?: return emptyList()
            return when (value) {
                is JSONArray -> buildList {
                    for (i in 0 until value.length()) {
                        if (value.isNull(i)) continue
                        val s = value.opt(i)?.toString()?.trim().orEmpty()
                        if (s.isNotEmpty()) add(s)
                    }
                }
                else -> value.toString().trim().takeIf(String::isNotEmpty)?.let(::listOf).orEmpty()
            }
        }

        private fun extractFirstString(obj: JSONObject, key: String): String? =
            extractStringList(obj, key).firstOrNull()

        private fun extractJoinedString(obj: JSONObject, key: String): String? =
            extractStringList(obj, key).takeIf { it.isNotEmpty() }?.joinToString("\n")

        private fun extractInt(obj: JSONObject, key: String): Int? {
            if (!obj.has(key) || obj.isNull(key)) return null
            val value = obj.opt(key) ?: return null
            return when (value) {
                is Number -> value.toInt()
                is JSONArray -> if (value.length() > 0 && !value.isNull(0)) value.opt(0)?.toString()?.trim()?.toIntOrNull() else null
                else -> value.toString().trim().toIntOrNull()
            }
        }

        private fun parsePositiveLong(obj: JSONObject, key: String): Long? {
            if (!obj.has(key) || obj.isNull(key)) return null
            val raw = obj.opt(key) ?: return null
            val parsed = when (raw) {
                is Number -> raw.toLong()
                else -> raw.toString().trim().toLongOrNull()
            }
            return parsed?.takeIf { it > 0L }
        }

        private fun stripHtmlTags(raw: String): String =
            HTML_TAG_REGEX.replace(raw, " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace(Regex("[ \\t]+"), " ")
                .trim()

        private fun formatSizeLabel(bytes: Long): String = when {
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> "${bytes / 1024L} KB"
            else -> "$bytes B"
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
