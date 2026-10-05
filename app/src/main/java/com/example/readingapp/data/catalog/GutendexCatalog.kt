package com.example.readingapp.data.catalog

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Gutendex (Project Gutenberg) catalog adapter.
 *
 * Gutendex exposes one flat record per book with no separate work/edition
 * grouping, no ISBN/publisher/year, no author identifiers, and no file size or
 * hash. This adapter maps that honestly: discovery returns [CatalogWork]
 * summaries, resolution returns one [CatalogEdition] per work (with
 * [CatalogEdition.workId] mirroring the edition id), and each file exposes an
 * opaque [CatalogLocation] rather than a download URL. The adapter owns both URL
 * construction and opaque-id resolution: during resolution it registers each
 * provider-reported URL under a one-way opaque id, and acquisition looks the id
 * up to reconstruct the URL. No UI/domain model ever holds a raw URL, and none
 * is synthesized from book ids.
 *
 * Only public-domain EPUB files are offered for acquisition. The production
 * [CatalogNetworkConfig] carries the strict host/port policy plus the bounded
 * timeout retry already implied by the pre-existing production behavior.
 */
class GutendexCatalog(
    private val http: CatalogHttpClient,
    private val downloadDir: File,
    private val baseUrl: String = "https://gutendex.com",
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
) : CatalogAdapter {

    /**
     * A provider-reported resource behind an opaque location id. [copyright] is
     * the rights status reported alongside the resource, so acquisition can
     * refuse a copyrighted/unknown-rights resource even if the caller bypassed
     * the model-level importable-files gate.
     */
    private data class ResolvedResource(val mediaType: String, val url: String, val copyright: CopyrightStatus)

    /** Opaque id -> resource, populated during resolution; bounded by resolved works per session. */
    private val locations = ConcurrentHashMap<String, ResolvedResource>()

    /**
     * A continuation entry bound to the full query that produced it. The token is
     * derived from `(sourceId, query identity, url)`, where query identity is the
     * selected field plus canonical value plus original display input, so a token
     * can never be replayed against a different field, value, original, or source.
     */
    private data class PageContinuation(val query: CatalogSearchQuery, val url: String)

    /** Opaque page token -> query-bound continuation, populated during search and consumed on the next search. */
    private val pageUrls = ConcurrentHashMap<String, PageContinuation>()

    companion object {
        /**
         * Production transport policy: HTTPS only, port 443 only, restricted to
         * the Gutendex API host and Project Gutenberg's download/cover hosts. The
         * [UrlPolicy] re-validates every redirect hop and every continuation URL
         * against this list, so anything outside it is rejected (fail closed).
         */
        val POLICY = UrlPolicy(
            allowedSchemes = setOf("https"),
            allowedHosts = setOf("gutendex.com", "www.gutenberg.org", "gutenberg.org"),
            allowedPorts = setOf(443),
        )

        /**
         * Production network config: 10s connect / 20s read (unchanged defaults),
         * the strict policy, and a bounded single retry for TIMEOUT-classified
         * idempotent JSON GET failures (the observed occurrence was a
         * response-header timeout).
         */
        fun networkConfig(): CatalogNetworkConfig = CatalogNetworkConfig(
            urlPolicy = POLICY,
            retryPolicy = CatalogRetryPolicy(maxAttempts = 2, backoffMs = 300),
        )

        /** Builds a production transport bound to [networkConfig]. */
        fun httpClient(): CatalogHttpClient = CatalogHttpClient(networkConfig())
    }

    override val source = CatalogSource(CatalogSourceId.GUTENDEX, "Gutendex")
    override val capabilities = CatalogCapabilities(
        search = true,
        resolve = true,
        acquire = true,
        supportedFormats = setOf(CatalogFormats.EPUB),
        searchFields = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE)),
    )

    override suspend fun search(query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> {
        val started = System.nanoTime()
        // Defense in depth: reject an unsupported field even when the caller
        // bypassed the repository-level capability guard. Never rewrite a
        // selected field into combined search.
        if (!capabilities.searchFields.supports(query.field)) {
            val error = CatalogError.UnsupportedField(query.field, source.id)
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "provider_search_end", "requestId" to requestId,
                "field" to query.field.name, "result" to "failure",
                "error" to CatalogDebug.errorLabel(error),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ))
            return CatalogResult.Failure(error)
        }
        val continuation = page?.let { pageUrls[it.token] }
        if (page != null && (continuation == null || continuation.query != query)) {
            val error = CatalogError.UnresolvedPage(page.token)
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "provider_search_end", "requestId" to requestId,
                "result" to "failure", "error" to CatalogDebug.errorLabel(error),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ))
            return CatalogResult.Failure(error)
        }
        val url = continuation?.url
            ?: "$baseUrl/books?${GutendexMapper.searchQueryString(query)}"
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "provider_search_start",
            "requestId" to requestId,
            "provider" to source.id.value,
            "query" to CatalogDebug.sanitizeQuery(query.original),
            "field" to query.field.name,
            "url" to CatalogDebug.sanitizeUrl(url),
        ))
        val result = when (val jsonResult = fetchJson(url, requestId)) {
            is CatalogResult.Failure -> jsonResult
            is CatalogResult.Success -> mapPage(jsonResult.value, query, requestId)
        }
        val durationMs = (System.nanoTime() - started) / 1_000_000
        when (val r = result) {
            is CatalogResult.Success -> debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                "phase" to "provider_search_end", "requestId" to requestId,
                "result" to "success", "works" to r.value.works.size, "durationMs" to durationMs,
            ))
            is CatalogResult.Failure -> debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "provider_search_end", "requestId" to requestId,
                "result" to "failure", "error" to CatalogDebug.errorLabel(r.error), "durationMs" to durationMs,
            ))
        }
        return result
    }

    /**
     * Translates a parsed search envelope into a [CatalogPageResult], registering
     * the raw continuation URL under an opaque token in [pageUrls]. A valid JSON
     * object missing the required `results` array is reported as a typed parse
     * failure rather than a successful empty page.
     */
    private fun mapPage(json: JSONObject, query: CatalogSearchQuery, requestId: String): CatalogResult<CatalogPageResult> =
        try {
            val page = GutendexMapper.pageFromJson(source, json)
            val nextPage = page.nextUrl?.let { raw ->
                val token = GutendexMapper.pageToken(query, source.id, raw)
                pageUrls[token] = PageContinuation(query, raw)
                CatalogPage(token)
            }
            debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                "phase" to "provider_map", "requestId" to requestId, "works" to page.works.size,
            ))
            CatalogResult.Success(CatalogPageResult(page.works, nextPage))
        } catch (e: GutendexMapper.MissingResultsException) {
            val error = CatalogError.Parse(e.message ?: "missing required field 'results'")
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "provider_map", "requestId" to requestId,
                "result" to "failure", "error" to CatalogDebug.errorLabel(error),
            ))
            CatalogResult.Failure(error)
        } catch (e: GutendexMapper.MalformedIdException) {
            val error = CatalogError.Parse(e.message ?: "malformed work id")
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "provider_map", "requestId" to requestId,
                "result" to "failure", "error" to CatalogDebug.errorLabel(error),
            ))
            CatalogResult.Failure(error)
        }

    /**
     * Resolves a selected work into its editions by fetching the book detail.
     * Gutendex maps each work to exactly one edition; the fetched JSON also
     * populates the opaque-location registry so a later [acquire] can reconstruct
     * the provider URL without ever exposing it to the UI.
     */
    override suspend fun resolveWork(workId: String, requestId: String): CatalogResult<CatalogWorkDetail> {
        val started = System.nanoTime()
        val url = "$baseUrl/books/$workId"
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "provider_resolve_start",
            "requestId" to requestId,
            "provider" to source.id.value,
            "workId" to workId,
            "url" to CatalogDebug.sanitizeUrl(url),
        ))
        val result = when (val jsonResult = fetchJson(url, requestId)) {
            is CatalogResult.Failure -> jsonResult
            is CatalogResult.Success -> {
                try {
                    val edition = GutendexMapper.editionFromJson(source, jsonResult.value)
                    registerLocations(jsonResult.value, edition.id, edition.copyright)
                    if (edition.title.isBlank()) {
                        CatalogResult.Failure(CatalogError.Parse("missing book identity"))
                    } else {
                        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                            "phase" to "provider_map", "requestId" to requestId,
                            "editions" to 1, "files" to edition.files.size,
                        ))
                        CatalogResult.Success(CatalogWorkDetail(edition.toWork(), listOf(edition)))
                    }
                } catch (e: GutendexMapper.MalformedIdException) {
                    CatalogResult.Failure(CatalogError.Parse(e.message ?: "malformed book id"))
                }
            }
        }
        val durationMs = (System.nanoTime() - started) / 1_000_000
        when (val r = result) {
            is CatalogResult.Success -> debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                "phase" to "provider_resolve_end", "requestId" to requestId,
                "result" to "success", "editions" to r.value.editions.size, "durationMs" to durationMs,
            ))
            is CatalogResult.Failure -> debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "provider_resolve_end", "requestId" to requestId,
                "result" to "failure", "error" to CatalogDebug.errorLabel(r.error), "durationMs" to durationMs,
            ))
        }
        return result
    }

    override suspend fun acquire(location: CatalogLocation, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile> {
        val resolved = locations[location.id]
            ?: return CatalogResult.Failure(CatalogError.UnresolvedLocation(location.id))
        // Defense in depth: refuse a resource resolved from a copyrighted or
        // unknown-rights edition before any network or filesystem effect, even
        // when the caller bypassed the model-level importable-files gate.
        if (resolved.copyright != CopyrightStatus.PUBLIC_DOMAIN) {
            return CatalogResult.Failure(CatalogError.NotEligible("work is not public domain"))
        }
        if (resolved.mediaType != CatalogFormats.EPUB) {
            return CatalogResult.Failure(CatalogError.NotEligible("unsupported format ${resolved.mediaType}"))
        }
        downloadDir.mkdirs()
        val temp = File(downloadDir, "download-${UUID.randomUUID()}.part")
        try {
            return when (val result = http.download(resolved.url, temp, CatalogLimits.MAX_EPUB_BYTES, location.hash, onProgress)) {
                is CatalogResult.Failure -> { temp.delete(); result }
                is CatalogResult.Success -> {
                    val final = File(downloadDir, "${UUID.randomUUID()}.epub")
                    try {
                        if (!temp.renameTo(final)) {
                            temp.copyTo(final, overwrite = true)
                            temp.delete()
                        }
                    } catch (e: Exception) {
                        // Promotion fallback must not leave a partial final `.epub` behind.
                        final.delete()
                        temp.delete()
                        return CatalogResult.Failure(CatalogError.Io(e.message ?: "promote download failed"))
                    }
                    CatalogResult.Success(AcquiredFile(final, resolved.mediaType, result.value.bytes, result.value.sha256))
                }
            }
        } catch (c: CancellationException) {
            temp.delete()
            throw c
        } catch (e: Exception) {
            temp.delete()
            return CatalogResult.Failure(CatalogError.Io(e.message ?: "acquire failed"))
        }
    }

    /**
     * Registers every provider-reported URL under its one-way edition-scoped
     * opaque id, carrying the edition's rights status. Registration fails closed:
     * a later resolve of the same edition+URL identity can never relax a
     * restrictive (non-public-domain) status into public-domain eligibility, so
     * an eligible registration can never upgrade a restricted opaque token.
     */
    private fun registerLocations(json: JSONObject, editionId: String, copyright: CopyrightStatus) {
        val formats = json.optJSONObject("formats") ?: return
        val keys = formats.keys()
        while (keys.hasNext()) {
            val mediaType = keys.next()
            val url = formats.optString(mediaType).trim()
            if (url.isNotBlank()) {
                val id = GutendexMapper.locationId(source.id, editionId, url)
                locations.merge(id, ResolvedResource(mediaType, url, copyright)) { existing, incoming ->
                    // Fail closed: never let a later registration upgrade a
                    // restrictive record to public-domain eligibility.
                    if (existing.copyright != CopyrightStatus.PUBLIC_DOMAIN && incoming.copyright == CopyrightStatus.PUBLIC_DOMAIN) {
                        existing
                    } else {
                        incoming
                    }
                }
            }
        }
    }

    private suspend fun fetchJson(url: String, requestId: String): CatalogResult<JSONObject> =
        when (val result = http.get(url, CatalogLimits.MAX_JSON_BYTES, requestId)) {
            is CatalogResult.Failure -> result
            is CatalogResult.Success -> runCatching { JSONObject(result.value.body.toString(Charsets.UTF_8)) }
                .fold(
                    onSuccess = { CatalogResult.Success(it) },
                    onFailure = {
                        debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                            "phase" to "provider_parse_fail", "requestId" to requestId,
                            "exception" to CatalogDebug.describeThrowable(it),
                            "stack" to CatalogDebug.stackTrace(it),
                        ))
                        CatalogResult.Failure(CatalogError.Parse(it.message ?: "invalid JSON"))
                    },
                )
        }
}

/**
 * Adapter-internal translation of one search envelope: normalized works plus the
 * raw continuation URL. The raw URL is transient and adapter-owned — the adapter
 * registers it under an opaque token ([GutendexMapper.pageToken]) before it ever
 * reaches a normalized model, so no [CatalogPage] or [CatalogPageResult] carries a URL.
 */
data class GutendexPage(val works: List<CatalogWork>, val nextUrl: String?)

/** Pure translation from Gutendex wire JSON to normalized models; unit-tested in isolation. */
object GutendexMapper {
    const val EPUB_MEDIA_TYPE = CatalogFormats.EPUB

    /** Project Gutenberg's `copyright=false` is a US determination, not worldwide clearance. */
    const val US_JURISDICTION = "US"

    /**
     * Thrown when a valid JSON object lacks the required `results` search field.
     * The adapter reports this as a typed parse failure rather than normalizing
     * it to a successful empty page.
     */
    class MissingResultsException : IllegalArgumentException("search envelope missing required 'results' field")

    /**
     * Thrown when a work/edition record lacks a positive numeric Gutenberg id.
     * The adapter reports this as a typed parse failure rather than fabricating
     * a shared `"0"` identity (which would collapse distinct malformed records).
     */
    class MalformedIdException : IllegalArgumentException("work/edition id is missing or not a positive integer")

    /**
     * One-way opaque id for a provider resource location, scoped to the edition
     * that reported it. Two distinct editions sharing the same raw URL therefore
     * receive distinct tokens, so a public-domain edition can never reuse (or
     * upgrade) a restricted token minted for another edition. The UI treats the
     * id as an opaque token and can never recover the URL or edition; the adapter
     * registers the URL under this id during resolution and resolves it back
     * during acquisition.
     */
    fun locationId(sourceId: CatalogSourceId, editionId: String, url: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("location:${sourceId.value}\u0000$editionId\u0000$url".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /**
     * One-way opaque token for a provider continuation URL, namespaced so it can
     * never collide with a [locationId]. The adapter registers the URL under this
     * token during search and resolves it back on the next search.
     */
    fun pageToken(url: String): String =
        MessageDigest.getInstance("SHA-256").digest("page:$url".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /**
     * Query-bound continuation token: the same continuation URL under a different
     * query yields a different token, so a token can never be replayed across
     * queries. The adapter stores the raw URL privately under this token.
     */
    fun pageToken(query: String, url: String): String = pageToken("$query\u0000$url")

    /**
     * Encodes the canonical query value into the exact Gutendex query string for
     * the two supported fields. [CatalogSearchField.ALL] canonical text maps to
     * the `search` parameter; [CatalogSearchField.LANGUAGE] canonical ISO 639-1
     * code maps to the native `languages` parameter. Any other field is
     * unsupported and must be rejected before this point, so reaching here with
     * one is a bug. Encoding stays adapter-owned.
     */
    fun searchQueryString(query: CatalogSearchQuery): String = when (query.field) {
        CatalogSearchField.ALL -> "search=${URLEncoder.encode((query.value as CatalogSearchValue.Text).normalized, "UTF-8")}"
        CatalogSearchField.LANGUAGE -> "languages=${URLEncoder.encode((query.value as CatalogSearchValue.Language).code, "UTF-8")}"
        else -> throw IllegalArgumentException("unsupported Gutendex search field: ${query.field}")
    }

    /**
     * Query-bound continuation token keyed by source, selected field, canonical
     * value, original display input, and raw URL. Two different queries (any of
     * field, value, or original) or a different source yield different tokens, so
     * a token can never be replayed against another query or adapter.
     */
    fun pageToken(query: CatalogSearchQuery, sourceId: CatalogSourceId, url: String): String =
        pageToken("${sourceId.value}\u0000${queryIdentity(query)}\u0000$url")

    /** A stable string for the full identity of a [CatalogSearchQuery] (field, canonical value, original). */
    private fun queryIdentity(query: CatalogSearchQuery): String = when (val value = query.value) {
        is CatalogSearchValue.Text -> "${query.field.name}\u0000text\u0000${value.normalized}\u0000${query.original}"
        is CatalogSearchValue.Language -> "${query.field.name}\u0000lang\u0000${value.code}\u0000${query.original}"
        is CatalogSearchValue.Isbn -> "${query.field.name}\u0000isbn\u0000${value.canonical}\u0000${query.original}"
        is CatalogSearchValue.Year -> "${query.field.name}\u0000year\u0000${value.year}\u0000${query.original}"
    }

    /**
     * Parses a search envelope into normalized works plus the raw continuation
     * URL (adapter-internal, kept out of normalized models). Throws
     * [MissingResultsException] when the envelope lacks `results`.
     */
    fun pageFromJson(source: CatalogSource, json: JSONObject): GutendexPage {
        val results = json.optJSONArray("results")
            ?: throw MissingResultsException()
        val works = (0 until results.length())
            .mapNotNull(results::optJSONObject)
            .map { workFromJson(source, it) }
        val nextUrl = json.optString("next").takeIf { it.isNotBlank() }
        return GutendexPage(works, nextUrl)
    }

    /** A discovery-level work summary: identity and title/authors only, no files. */
    fun workFromJson(source: CatalogSource, json: JSONObject): CatalogWork {
        val id = requiredId(json)
        return CatalogWork(source.id, id, json.optString("title").trim(), parseAuthors(json))
    }

    fun editionFromJson(source: CatalogSource, json: JSONObject): CatalogEdition {
        val id = requiredId(json)
        val title = json.optString("title").trim()
        val authors = parseAuthors(json)
        val languages = json.optJSONArray("languages")?.let { array ->
            (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }
        }.orEmpty()
        val copyright = copyrightStatus(json.opt("copyright"))
        val formats = json.optJSONObject("formats")
        val files = formats?.let { mapFiles(it, source.id, id) }.orEmpty()
        val coverUrl = formats?.optString("image/jpeg")?.takeIf { it.isNotBlank() }
        val description = json.optJSONArray("summaries")?.optString(0)?.takeIf { it.isNotBlank() }
        return CatalogEdition(
            sourceId = source.id,
            id = id,
            workId = id,
            title = title,
            authors = authors,
            languages = languages,
            identifiers = listOf(CatalogIdentifier(IdentifierScheme.GUTENBERG_ID, id)),
            publisher = null,
            year = null,
            description = description,
            coverId = coverUrl?.let { locationId(source.id, id, it) },
            files = files,
            copyright = copyright,
            downloadCount = json.optInt("download_count", 0).takeIf { it > 0 },
            rightsJurisdiction = if (copyright == CopyrightStatus.PUBLIC_DOMAIN) US_JURISDICTION else null,
        )
    }

    fun mapFiles(formats: JSONObject, sourceId: CatalogSourceId, editionId: String): List<CatalogFile> {
        val result = mutableListOf<CatalogFile>()
        val keys = formats.keys()
        while (keys.hasNext()) {
            val mediaType = keys.next()
            val url = formats.optString(mediaType).trim()
            if (url.isNotBlank()) {
                result += CatalogFile(mediaType, locations = listOf(CatalogLocation(locationId(sourceId, editionId, url))))
            }
        }
        return result
    }

    private fun parseAuthors(json: JSONObject): List<CatalogAuthor> =
        json.optJSONArray("authors")?.let { array ->
            (0 until array.length()).mapNotNull(array::optJSONObject).mapNotNull { author ->
                author.optString("name").takeIf { it.isNotBlank() }?.let { name ->
                    CatalogAuthor(
                        name,
                        author.optInt("birth_year", 0).takeIf { it > 0 },
                        author.optInt("death_year", 0).takeIf { it > 0 },
                    )
                }
            }
        }.orEmpty()

    /**
     * Gutendex reports `copyright` as boolean|null. `false` maps to public domain
     * but is US-scoped evidence (see [US_JURISDICTION]); null (unknown) is treated
     * as ineligible for acquisition.
     */
    fun copyrightStatus(raw: Any?): CopyrightStatus = when (raw) {
        true -> CopyrightStatus.COPYRIGHTED
        false -> CopyrightStatus.PUBLIC_DOMAIN
        else -> CopyrightStatus.UNKNOWN
    }

    /**
     * The required positive numeric Gutenberg id, or [MalformedIdException] for a
     * missing, non-integral, or non-positive value. No `"0"` identity is ever
     * fabricated: a malformed record fails the whole parse instead of collapsing
     * into a shared placeholder key.
     */
    private fun requiredId(json: JSONObject): String {
        val raw = json.opt("id")
        val id = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> throw MalformedIdException()
        }
        if (id <= 0) throw MalformedIdException()
        return id.toString()
    }
}
