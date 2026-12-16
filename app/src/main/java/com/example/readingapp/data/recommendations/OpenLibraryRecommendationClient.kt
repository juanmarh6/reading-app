package com.example.readingapp.data.recommendations

import com.example.readingapp.OpenLibraryHttpTransport
import com.example.readingapp.OpenLibraryUrlPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder

/** Raw candidate work returned by OpenLibrary search endpoints. */
data class OpenLibraryCandidateWork(
    val workKey: String?,
    val title: String,
    val author: String,
    val coverId: Int?,
    val year: String?,
    val editionCount: Int,
    val subjects: List<String>,
    val languages: Set<String>,
)

/** Abstraction for fetching external recommendation candidates (enables deterministic unit tests). */
interface ExternalRecommendationSource {
    suspend fun searchByAuthor(authorName: String, language: String? = null, limit: Int = 12): List<OpenLibraryCandidateWork>
    suspend fun searchBySubject(subject: String, language: String? = null, limit: Int = 14): List<OpenLibraryCandidateWork>
    suspend fun fetchCoverBytes(coverId: Int): ByteArray?
}

/**
 * OpenLibrary client dedicated to external discovery recommendations.
 * Uses [OpenLibraryHttpTransport] with strict URL policy and bounded timeouts.
 */
internal class OpenLibraryRecommendationClient(
    private val transport: OpenLibraryHttpTransport = OpenLibraryHttpTransport(
        urlPolicy = OpenLibraryUrlPolicy.PRODUCTION,
        connectTimeoutMs = 3_500,
        readTimeoutMs = 5_500,
    ),
    private val baseUrl: String = "https://openlibrary.org",
    private val coversBaseUrl: String = "https://covers.openlibrary.org",
) : ExternalRecommendationSource {

    private val coverSemaphore = Semaphore(4)

    override suspend fun searchByAuthor(
        authorName: String,
        language: String?,
        limit: Int,
    ): List<OpenLibraryCandidateWork> = withContext(Dispatchers.IO) {
        val cleanAuthor = authorName.trim()
        if (cleanAuthor.isEmpty()) return@withContext emptyList()
        val olLang = SubjectNormalizer.toOpenLibraryLanguage(language)
        val langParam = if (olLang != null) "&language=${encode(olLang)}" else ""
        val url = "${baseUrl.trimEnd('/')}/search.json?author=${encode(cleanAuthor)}$langParam&sort=editions&limit=$limit&fields=$SEARCH_FIELDS"
        val scoped = fetchWorks(url)
        if (scoped.size >= 3 || olLang == null) return@withContext scoped
        val fallbackUrl = "${baseUrl.trimEnd('/')}/search.json?author=${encode(cleanAuthor)}&sort=editions&limit=$limit&fields=$SEARCH_FIELDS"
        val broad = fetchWorks(fallbackUrl)
        mergeUnique(scoped, broad)
    }

    override suspend fun searchBySubject(
        subject: String,
        language: String?,
        limit: Int,
    ): List<OpenLibraryCandidateWork> = withContext(Dispatchers.IO) {
        val cleanSubject = subject.trim()
        if (cleanSubject.isEmpty()) return@withContext emptyList()
        val olLang = SubjectNormalizer.toOpenLibraryLanguage(language)
        val langParam = if (olLang != null) "&language=${encode(olLang)}" else ""
        val url = "${baseUrl.trimEnd('/')}/search.json?subject=${encode(cleanSubject)}$langParam&sort=editions&limit=$limit&fields=$SEARCH_FIELDS"
        val scoped = fetchWorks(url)
        if (scoped.size >= 4 || olLang == null) return@withContext scoped
        val fallbackUrl = "${baseUrl.trimEnd('/')}/search.json?subject=${encode(cleanSubject)}&sort=editions&limit=$limit&fields=$SEARCH_FIELDS"
        val broad = fetchWorks(fallbackUrl)
        mergeUnique(scoped, broad)
    }

    override suspend fun fetchCoverBytes(coverId: Int): ByteArray? {
        if (coverId <= 0) return null
        return coverSemaphore.withPermit {
            withContext(Dispatchers.IO) {
                try {
                    val url = "${coversBaseUrl.trimEnd('/')}/b/id/$coverId-M.jpg?default=false"
                    val payload = transport.getResponse(url, MAX_COVER_BYTES) ?: return@withContext null
                    if (!payload.contentType.startsWith("image/") || payload.bytes.size < 256) {
                        return@withContext null
                    }
                    payload.bytes
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    private suspend fun fetchWorks(url: String): List<OpenLibraryCandidateWork> {
        try {
            val payload = transport.getResponse(url, MAX_JSON_BYTES) ?: return emptyList()
            return parseSearchResponse(payload.bytes.toString(Charsets.UTF_8))
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            return emptyList()
        }
    }

    internal fun parseSearchResponse(json: String): List<OpenLibraryCandidateWork> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val docs = root.optJSONArray("docs") ?: return emptyList()
        val results = ArrayList<OpenLibraryCandidateWork>(docs.length())
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val title = doc.optString("title").trim()
            val author = doc.optJSONArray("author_name")?.optString(0)?.trim().orEmpty()
            if (title.isBlank() || author.isBlank()) continue
            val workKey = doc.optString("key").takeIf { it.startsWith("/works/") }
            val coverId = doc.optInt("cover_i", 0).takeIf { it > 0 }
            val year = doc.optInt("first_publish_year", 0).takeIf { it > 0 }?.toString()
            val editionCount = doc.optInt("edition_count", 1).coerceAtLeast(1)

            val rawSubjects = doc.optJSONArray("subject")?.let { arr ->
                (0 until minOf(arr.length(), 18)).mapNotNull { idx ->
                    arr.optString(idx).takeIf(String::isNotBlank)
                }
            }.orEmpty()
            val subjects = SubjectNormalizer.cleanSubjects(rawSubjects, maxCount = 8)

            val languages = doc.optJSONArray("language")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    SubjectNormalizer.normalizeLanguage(arr.optString(idx))
                }.toSet()
            }.orEmpty()

            results.add(
                OpenLibraryCandidateWork(
                    workKey = workKey,
                    title = title,
                    author = author,
                    coverId = coverId,
                    year = year,
                    editionCount = editionCount,
                    subjects = subjects,
                    languages = languages,
                ),
            )
        }
        return results
    }

    private fun mergeUnique(
        primary: List<OpenLibraryCandidateWork>,
        secondary: List<OpenLibraryCandidateWork>,
    ): List<OpenLibraryCandidateWork> {
        val seen = LinkedHashSet<String>()
        val merged = ArrayList<OpenLibraryCandidateWork>(primary.size + secondary.size)
        for (item in primary + secondary) {
            val key = item.workKey ?: SubjectNormalizer.titleAuthorKey(item.title, item.author)
            if (seen.add(key)) merged.add(item)
        }
        return merged
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private companion object {
        const val SEARCH_FIELDS = "key,title,author_name,cover_i,first_publish_year,edition_count,subject,language"
        const val MAX_JSON_BYTES = 1_000_000
        const val MAX_COVER_BYTES = 2_000_000
    }
}
