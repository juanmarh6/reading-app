package com.example.readingapp.data.catalog

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.UUID

/**
 * Gutendex (Project Gutenberg) catalog adapter.
 *
 * Gutendex exposes one flat record per book with no separate work/edition
 * grouping, no ISBN/publisher/year, no author identifiers, and no file size or
 * hash. This adapter maps that honestly: [CatalogEdition.workId] mirrors the
 * edition id, absent fields stay null/empty, and only public-domain EPUB files
 * are offered for acquisition. Download URLs are taken verbatim from the
 * provider's `formats` map; none are synthesized from book ids.
 */
class GutendexCatalog(
    private val http: CatalogHttpClient,
    private val downloadDir: File,
    private val baseUrl: String = "https://gutendex.com",
) : CatalogAdapter {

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

        /** Builds a production transport bound to the strict provider host/port policy. */
        fun httpClient(): CatalogHttpClient = CatalogHttpClient(policy = POLICY)
    }

    override val source = CatalogSource(CatalogSourceId.GUTENDEX, "Gutendex")
    override val capabilities = CatalogCapabilities(
        search = true,
        details = true,
        covers = true,
        editions = false,
        files = true,
        acquire = true,
        supportedFormats = setOf(CatalogFormats.EPUB),
    )

    override suspend fun search(query: String, page: CatalogPage?): CatalogResult<CatalogPageResult> {
        val url = page?.token ?: "$baseUrl/books?search=${URLEncoder.encode(query, "UTF-8")}"
        val json = when (val result = fetchJson(url)) {
            is CatalogResult.Failure -> return result
            is CatalogResult.Success -> result.value
        }
        return CatalogResult.Success(GutendexMapper.pageFromJson(source, json) ?: CatalogPageResult(emptyList(), null))
    }

    override suspend fun details(editionId: String): CatalogResult<CatalogEdition> {
        val json = when (val result = fetchJson("$baseUrl/books/$editionId")) {
            is CatalogResult.Failure -> return result
            is CatalogResult.Success -> result.value
        }
        val edition = GutendexMapper.editionFromJson(source, json)
        return if (edition.id.isBlank() || edition.title.isBlank()) {
            CatalogResult.Failure(CatalogError.Parse("missing book identity"))
        } else {
            CatalogResult.Success(edition)
        }
    }

    override suspend fun acquire(file: CatalogFile, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile> {
        if (file.mediaType != CatalogFormats.EPUB) {
            return CatalogResult.Failure(CatalogError.NotEligible("unsupported format ${file.mediaType}"))
        }
        downloadDir.mkdirs()
        val temp = File(downloadDir, "download-${UUID.randomUUID()}.part")
        try {
            return when (val result = http.download(file.url, temp, CatalogLimits.MAX_EPUB_BYTES, file.hash, onProgress)) {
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
                    CatalogResult.Success(AcquiredFile(final, file.mediaType, result.value.bytes, result.value.sha256))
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

    private suspend fun fetchJson(url: String): CatalogResult<JSONObject> =
        when (val result = http.get(url, CatalogLimits.MAX_JSON_BYTES)) {
            is CatalogResult.Failure -> result
            is CatalogResult.Success -> runCatching { JSONObject(result.value.body.toString(Charsets.UTF_8)) }
                .fold(
                    onSuccess = { CatalogResult.Success(it) },
                    onFailure = { CatalogResult.Failure(CatalogError.Parse(it.message ?: "invalid JSON")) },
                )
        }
}

/** Pure translation from Gutendex wire JSON to normalized models; unit-tested in isolation. */
object GutendexMapper {
    const val EPUB_MEDIA_TYPE = CatalogFormats.EPUB

    /** Project Gutenberg's `copyright=false` is a US determination, not worldwide clearance. */
    const val US_JURISDICTION = "US"

    fun pageFromJson(source: CatalogSource, json: JSONObject): CatalogPageResult? {
        val results = json.optJSONArray("results") ?: return null
        val editions = (0 until results.length())
            .mapNotNull(results::optJSONObject)
            .map { editionFromJson(source, it) }
        val next = json.optString("next").takeIf { it.isNotBlank() }
        return CatalogPageResult(editions, next?.let { CatalogPage(it) })
    }

    fun editionFromJson(source: CatalogSource, json: JSONObject): CatalogEdition {
        val id = json.optInt("id", 0).toString()
        val title = json.optString("title").trim()
        val authors = json.optJSONArray("authors")?.let { array ->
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
        val languages = json.optJSONArray("languages")?.let { array ->
            (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }
        }.orEmpty()
        val copyright = copyrightStatus(json.opt("copyright"))
        val formats = json.optJSONObject("formats")
        val files = formats?.let(::mapFiles).orEmpty()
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
            coverUrl = coverUrl,
            files = files,
            copyright = copyright,
            downloadCount = json.optInt("download_count", 0).takeIf { it > 0 },
            rightsJurisdiction = if (copyright == CopyrightStatus.PUBLIC_DOMAIN) US_JURISDICTION else null,
        )
    }

    fun mapFiles(formats: JSONObject): List<CatalogFile> {
        val result = mutableListOf<CatalogFile>()
        val keys = formats.keys()
        while (keys.hasNext()) {
            val mediaType = keys.next()
            val url = formats.optString(mediaType).trim()
            if (url.isNotBlank()) result += CatalogFile(mediaType, url)
        }
        return result
    }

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
}
