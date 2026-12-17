package com.example.readingapp

import android.content.Context
import android.graphics.BitmapFactory
import com.example.readingapp.data.recommendations.SubjectNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

class OpenLibraryMetadata internal constructor(
    private val context: Context?,
    private val transport: OpenLibraryHttpTransport,
    private val baseUrl: String = "https://openlibrary.org",
    private val coversBaseUrl: String = "https://covers.openlibrary.org",
) {
    constructor(context: Context) : this(context, OpenLibraryHttpTransport())

    suspend fun enrich(book: Book): BookMetadata? = withContext(Dispatchers.IO) {
        try {
            val cleanIsbn = book.isbn?.filter { it.isLetterOrDigit() }?.takeIf { it.length == 10 || it.length == 13 }
            val edition = cleanIsbn?.let { fetchJson("${baseUrl.trimEnd('/')}/isbn/${encodeQuery(it)}.json") }
            val title = book.title.takeUnless { it.isBlank() || it == "Untitled book" }.orEmpty().trim()
            val queryAuthor = book.author.takeUnless { it.isBlank() || it == "Unknown author" }.orEmpty().trim()
            val candidates = if (edition != null) emptyList() else search(title, queryAuthor)
            val selection = selectCandidate(book.id, title, queryAuthor, cleanIsbn, edition, candidates)
                ?: return@withContext null
            val doc = selection.edition ?: selection.candidate ?: return@withContext null
            val searchDoc = selection.candidate

            // Fetch the work record (for description/subjects) and author record in parallel when missing.
            val workKey = doc.optJSONArray("works")?.optJSONObject(0)?.optString("key")?.takeIf { it.startsWith("/works/") }
                ?: doc.optString("key").takeIf { it.startsWith("/works/") }
                ?: searchDoc?.optString("key")?.takeIf { it.startsWith("/works/") }
            var description = extractDescription(doc)
            val initialSubjects = extractSubjects(doc).ifEmpty { searchDoc?.let(::extractSubjects).orEmpty() }
            val authorRef = doc.optJSONArray("authors")?.optJSONObject(0)
            val rawAuthorKey = authorRef?.optString("key")?.takeIf { it.startsWith("/authors/") }
                ?: authorRef?.optJSONObject("author")?.optString("key")?.takeIf { it.startsWith("/authors/") }
                ?: searchDoc?.optJSONArray("author_key")?.optString(0)?.takeIf(String::isNotBlank)
                    ?.let { if (it.startsWith("/authors/")) it else "/authors/$it" }
            val existingAuthor = authorRef?.optString("name")?.takeIf(String::isNotBlank)
                ?: searchDoc?.optJSONArray("author_name")?.optString(0)?.takeIf(String::isNotBlank)

            val (workJson, fetchedAuthor) = coroutineScope {
                val workDeferred = if ((description == null || initialSubjects.isEmpty()) && workKey != null) {
                    async { fetchJson("${baseUrl.trimEnd('/')}$workKey.json") }
                } else null
                val authorDeferred = if (existingAuthor == null && rawAuthorKey != null) {
                    async { fetchJson("${baseUrl.trimEnd('/')}$rawAuthorKey.json")?.optString("name")?.takeIf(String::isNotBlank) }
                } else null
                workDeferred?.await() to authorDeferred?.await()
            }
            if (description == null) {
                description = workJson?.let(::extractDescription)
            }
            val workAuthorKey = workJson?.optJSONArray("authors")?.optJSONObject(0)
                ?.optJSONObject("author")?.optString("key")?.takeIf { it.startsWith("/authors/") }
            val authorKey = rawAuthorKey ?: workAuthorKey
            val remoteAuthor = existingAuthor ?: fetchedAuthor
            val subjects = SubjectNormalizer.cleanSubjects(
                initialSubjects + workJson?.let(::extractSubjects).orEmpty(),
            )
            val language = extractLanguage(doc)
                ?: searchDoc?.let(::extractLanguage)
                ?: workJson?.let(::extractLanguage)

            val resolvedIsbn = doc.optJSONArray("isbn_13")?.optString(0)?.takeIf(String::isNotBlank)
                ?: doc.optJSONArray("isbn_10")?.optString(0)?.takeIf(String::isNotBlank)
                ?: searchDoc?.optJSONArray("isbn")?.optString(0)?.takeIf(String::isNotBlank)
                ?: cleanIsbn

            val coverId = doc.optJSONArray("covers")?.optInt(0, 0)?.takeIf { it > 0 }
                ?: workJson?.optJSONArray("covers")?.optInt(0, 0)?.takeIf { it > 0 }
                ?: doc.optInt("covers", 0).takeIf { it > 0 }
                ?: doc.optInt("cover_i", 0).takeIf { it > 0 }
                ?: searchDoc?.optInt("cover_i", 0)?.takeIf { it > 0 }
            val coverUrl = coverId?.let { "${coversBaseUrl.trimEnd('/')}/b/id/$it-L.jpg" }
                ?: resolvedIsbn?.let { "${coversBaseUrl.trimEnd('/')}/b/isbn/${encodeQuery(it)}-L.jpg?default=false" }

            val pageCount = doc.optInt("number_of_pages", 0).takeIf { it > 0 }
                ?: searchDoc?.optInt("number_of_pages_median", 0)?.takeIf { it > 0 }
                ?: workJson?.optInt("number_of_pages", 0)?.takeIf { it > 0 }

            runCatching {
                android.util.Log.i("ReadingMetadata", "bookId=${book.id} result=${if (selection.exactIsbn) "isbn_exact" else "title_author_confident"}")
            }
            BookMetadata(
                title = doc.optString("title").takeIf(String::isNotBlank)
                    ?: workJson?.optString("title")?.takeIf(String::isNotBlank)
                    ?: searchDoc?.optString("title")?.takeIf(String::isNotBlank),
                author = remoteAuthor,
                isbn = resolvedIsbn,
                coverUrl = coverUrl,
                publisher = doc.optJSONArray("publishers")?.optString(0)?.takeIf(String::isNotBlank)
                    ?: searchDoc?.optJSONArray("publisher")?.optString(0)?.takeIf(String::isNotBlank),
                description = description,
                year = doc.optString("publish_date").takeIf(String::isNotBlank)
                    ?: searchDoc?.optInt("first_publish_year", 0)?.takeIf { it > 0 }?.toString(),
                subjects = subjects,
                language = language,
                workKey = workKey,
                authorKey = authorKey,
                pageCount = pageCount,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun cacheCover(url: String?, id: String): String? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank()) return@withContext null
        try {
            val response = getResponse(url, MAX_COVER_BYTES) ?: return@withContext null
            if (!response.contentType.startsWith("image/")) return@withContext null
            saveCoverBytes(response.bytes, id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Decodes, downsamples, and saves raw cover image bytes into app-private `covers/$id.jpg`. */
    suspend fun saveCoverBytes(bytes: ByteArray?, id: String): String? = withContext(Dispatchers.IO) {
        if (bytes == null || bytes.isEmpty()) return@withContext null
        var target: File? = null
        var startedWrite = false
        try {
            val ctx = context ?: return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val pixels = bounds.outWidth.toLong() * bounds.outHeight
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || pixels > MAX_COVER_PIXELS) return@withContext null
            val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, 1024, 1400)
            File(ctx.filesDir, "covers").mkdirs()
            val coverFile = File(ctx.filesDir, "covers/$id.jpg")
            target = coverFile
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }) ?: return@withContext null
            try {
                startedWrite = true
                coverFile.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
            } finally {
                bitmap.recycle()
            }
            coverFile.absolutePath
        } catch (e: CancellationException) {
            if (startedWrite) target?.delete()
            throw e
        } catch (_: Exception) {
            if (startedWrite) target?.delete()
            null
        }
    }

    private suspend fun search(title: String, author: String): List<JSONObject> {
        if (title.isBlank()) return emptyList()
        val cleanTitle = cleanQuerySegment(title, 120)
        val primaryAuthor = cleanAuthorForSearch(author)
        val root = baseUrl.trimEnd('/')
        if (primaryAuthor.isNotBlank()) {
            val byTitleAndAuthor = fetchSearchDocs(
                "$root/search.json?title=${encodeQuery(cleanTitle)}&author=${encodeQuery(primaryAuthor)}&limit=8",
            )
            if (byTitleAndAuthor.isNotEmpty()) return byTitleAndAuthor
        }
        return fetchSearchDocs("$root/search.json?title=${encodeQuery(cleanTitle)}&limit=8")
    }

    private suspend fun fetchSearchDocs(url: String): List<JSONObject> {
        val response = fetchJson(url) ?: return emptyList()
        val docs = response.optJSONArray("docs") ?: return emptyList()
        return (0 until docs.length()).mapNotNull(docs::optJSONObject)
    }

    private data class Selection(val edition: JSONObject?, val candidate: JSONObject?, val exactIsbn: Boolean)

    private fun selectCandidate(bookId: String, title: String, author: String, isbn: String?, edition: JSONObject?, docs: List<JSONObject>): Selection? {
        val matches = docs.map { doc -> doc to catalogMatch(doc) }
        val exact = edition?.let(::catalogMatch)
        val chosen = chooseCatalogCandidate(title, author, isbn, matches.map { it.second }, exact)
        if (chosen != null) {
            if (exact != null && chosen == exact) return Selection(edition, null, true)
            return Selection(null, matches.firstOrNull { it.second == chosen }?.first, false)
        }
        // When OpenLibrary returns multiple editions of the same book (very common),
        // chooseCatalogCandidate rejects them due to the margin check; pick the richest
        // high-confidence match if all top contenders represent the same book.
        val bestSameWork = pickBestEditionMatch(title, author, matches)
        if (bestSameWork != null) return Selection(null, bestSameWork, false)

        runCatching { android.util.Log.w("ReadingMetadata", "bookId=$bookId reason=no_confident_catalog_match") }
        return null
    }

    private fun pickBestEditionMatch(
        title: String,
        author: String,
        matches: List<Pair<JSONObject, CatalogMatch>>,
    ): JSONObject? {
        if (matches.isEmpty()) return null
        val targetTitleTokens = tokenize(title)
        if (targetTitleTokens.isEmpty()) return null
        val targetAuthorTokens = if (author.isBlank() || author == "Unknown author") emptySet() else tokenize(author)

        val scored = matches.map { (doc, match) ->
            val candTitleTokens = tokenize(match.title)
            val titleScore = tokenContainmentOrJaccard(targetTitleTokens, candTitleTokens)
            val authorScore = if (targetAuthorTokens.isEmpty()) 0.6
            else tokenContainmentOrJaccard(targetAuthorTokens, tokenize(match.author.orEmpty()))
            val combined = titleScore * 0.72 + authorScore * 0.28
            val richness = (if (match.coverId != null) 4 else 0) +
                (if (doc.optInt("first_publish_year", 0) > 0) 2 else 0) +
                (if (doc.optJSONArray("publisher")?.length() ?: 0 > 0) 1 else 0) +
                (if (match.isbn != null) 1 else 0)
            Triple(doc, combined, richness)
        }.filter { it.second >= 0.65 }

        if (scored.isEmpty()) return null
        val maxScore = scored.maxOf { it.second }
        val topTier = scored.filter { maxScore - it.second <= 0.12 }
        return topTier.maxWithOrNull(compareBy<Triple<JSONObject, Double, Int>> { it.third }.thenBy { it.second })?.first
    }

    private fun tokenize(value: String): Set<String> =
        value.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .toSet()

    private fun tokenContainmentOrJaccard(target: Set<String>, candidate: Set<String>): Double {
        if (target.isEmpty() || candidate.isEmpty()) return 0.0
        val inter = target.intersect(candidate).size.toDouble()
        val jaccard = inter / target.union(candidate).size.toDouble()
        val containment = inter / minOf(target.size, candidate.size).toDouble()
        return maxOf(jaccard, containment * 0.85)
    }

    private fun extractDescription(obj: JSONObject): String? {
        val raw = obj.opt("description") ?: return null
        if (raw === JSONObject.NULL) return null
        val text = when (raw) {
            is JSONObject -> raw.optString("value")
            else -> raw.toString()
        }.trim()
        return text.ifBlank { null }
    }

    private fun extractSubjects(obj: JSONObject): List<String> {
        val array = obj.optJSONArray("subjects") ?: obj.optJSONArray("subject") ?: return emptyList()
        val raw = (0 until minOf(array.length(), 25)).mapNotNull { idx ->
            array.optString(idx).takeIf(String::isNotBlank)
        }
        return SubjectNormalizer.cleanSubjects(raw)
    }

    private fun extractLanguage(obj: JSONObject): String? {
        val languages = obj.optJSONArray("languages")
        if (languages != null) {
            for (i in 0 until languages.length()) {
                val entry = languages.opt(i)
                val raw = when (entry) {
                    is JSONObject -> entry.optString("key")
                    else -> entry?.toString()
                }
                SubjectNormalizer.normalizeLanguage(raw)?.let { return it }
            }
        }
        val langArray = obj.optJSONArray("language")
        if (langArray != null) {
            for (i in 0 until langArray.length()) {
                SubjectNormalizer.normalizeLanguage(langArray.optString(i))?.let { return it }
            }
        }
        return null
    }

    private fun cleanQuerySegment(raw: String, maxLen: Int): String =
        raw.replace(Regex("[;:()\\[\\]{}\"]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(maxLen)

    private fun cleanAuthorForSearch(raw: String): String {
        val first = raw.substringBefore(';').substringBefore('&').trim()
        return cleanQuerySegment(first.replace(',', ' '), 80)
    }

    private fun encodeQuery(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun catalogMatch(doc: JSONObject): CatalogMatch {
        val isbnArray = doc.optJSONArray("isbn_13") ?: doc.optJSONArray("isbn_10") ?: doc.optJSONArray("isbn")
        val authors = doc.optJSONArray("author_name")
        val author = authors?.optString(0)?.takeIf(String::isNotBlank)
            ?: doc.optJSONArray("authors")?.optJSONObject(0)?.optString("name")?.takeIf(String::isNotBlank)
        return CatalogMatch(doc.optString("title"), author, isbnArray?.optString(0)?.takeIf(String::isNotBlank), doc.optInt("cover_i", 0).takeIf { it > 0 }, doc.optString("key").takeIf(String::isNotBlank))
    }

    private suspend fun fetchJson(address: String): JSONObject? =
        getBytes(address, MAX_JSON_BYTES)?.toString(Charsets.UTF_8)?.let(::JSONObject)

    internal suspend fun getResponse(address: String, maxBytes: Int): OpenLibraryHttpPayload? =
        transport.getResponse(address, maxBytes)

    internal suspend fun getBytes(address: String, maxBytes: Int): ByteArray? =
        transport.getBytes(address, maxBytes)

    private fun calculateInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= reqWidth && height / (sample * 2) >= reqHeight) sample *= 2
        return sample
    }

    private companion object {
        const val MAX_JSON_BYTES = 1_000_000
        const val MAX_COVER_BYTES = 8_000_000
        const val MAX_COVER_PIXELS = 40_000_000L
    }
}

internal data class OpenLibraryHttpPayload(val bytes: ByteArray, val contentType: String)

internal class OpenLibraryUrlPolicy(
    allowedSchemes: Set<String> = setOf("https"),
    allowedHosts: Set<String> = emptySet(),
    allowedDomains: Set<String> = DEFAULT_ALLOWED_DOMAINS,
    private val allowedPorts: Set<Int>? = setOf(443),
    val maxRedirects: Int = MAX_REDIRECTS,
) {
    private val normalizedSchemes = allowedSchemes.mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }
    private val normalizedHosts = allowedHosts.mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }
    private val normalizedDomains = allowedDomains.mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }

    init {
        require(maxRedirects >= 0) { "maxRedirects must be non-negative" }
    }

    /** Returns a rejection reason, or null when the URL is allowed. */
    fun reject(url: String): String? {
        val parsed = runCatching { URI(url) }.getOrNull() ?: return "malformed URL"
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return "missing scheme"
        if (scheme !in normalizedSchemes) return "disallowed scheme: $scheme"
        if (parsed.rawUserInfo != null || parsed.rawAuthority?.contains('@') == true) {
            return "credentials in URL"
        }
        val host = parsed.host?.lowercase(Locale.ROOT) ?: return "missing host"
        if (!isHostAllowed(host)) return "disallowed host: $host"
        val port = when {
            parsed.port != -1 -> parsed.port
            scheme == "https" -> 443
            scheme == "http" -> 80
            else -> return "unsupported default port for scheme: $scheme"
        }
        if (allowedPorts != null && port !in allowedPorts) return "disallowed port: $port"
        return null
    }

    private fun isHostAllowed(host: String): Boolean {
        if (host.isEmpty() || host.startsWith('.') || host.endsWith('.') || ".." in host) return false
        if (host in normalizedHosts) return true
        return normalizedDomains.any { domain ->
            host == domain || host.endsWith(".$domain")
        }
    }

    companion object {
        const val MAX_REDIRECTS = 5
        val DEFAULT_ALLOWED_DOMAINS: Set<String> = setOf("openlibrary.org", "archive.org")
        val PRODUCTION: OpenLibraryUrlPolicy = OpenLibraryUrlPolicy()
    }
}

internal class OpenLibraryHttpTransport(
    private val urlPolicy: OpenLibraryUrlPolicy = OpenLibraryUrlPolicy.PRODUCTION,
    private val connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = READ_TIMEOUT_MS,
) {
    suspend fun getResponse(address: String, maxBytes: Int): OpenLibraryHttpPayload? {
        if (maxBytes < 0) return null
        var current = address
        for (hop in 0..urlPolicy.maxRedirects) {
            currentCoroutineContext().ensureActive()
            if (urlPolicy.reject(current) != null) return null

            val connection = try {
                URI(current).toURL().openConnection() as? HttpURLConnection ?: return null
            } catch (_: Exception) {
                return null
            }

            var nextLocation: String? = null
            var keepAliveReusable = false
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                connection.setRequestProperty("User-Agent", USER_AGENT)

                val status = connection.responseCode
                when {
                    status in 300..399 -> {
                        val location = connection.getHeaderField("Location")?.trim()
                        if (location.isNullOrEmpty() || hop == urlPolicy.maxRedirects) return null
                        nextLocation = URL(URL(current), location).toString()
                    }
                    status !in 200..299 -> return null
                    connection.contentLengthLong > maxBytes -> return null
                    else -> {
                        val type = connection.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                        val bytes = readBoundedBytes(connection, maxBytes) ?: return null
                        keepAliveReusable = true
                        return OpenLibraryHttpPayload(bytes, type)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                return null
            } finally {
                if (!keepAliveReusable) {
                    connection.disconnect()
                }
            }

            current = nextLocation ?: return null
        }
        return null
    }

    suspend fun getBytes(address: String, maxBytes: Int): ByteArray? = getResponse(address, maxBytes)?.bytes

    private suspend fun readBoundedBytes(connection: HttpURLConnection, maxBytes: Int): ByteArray? {
        return connection.inputStream.use { input ->
            val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
            val buffer = ByteArray(8 * 1024)
            var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    companion object {
        const val CONNECT_TIMEOUT_MS = 8_000
        const val READ_TIMEOUT_MS = 12_000
        const val USER_AGENT = "ReadingApp/1.0"
    }
}
