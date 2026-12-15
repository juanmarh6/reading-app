package com.example.readingapp

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
import java.util.Locale

class OpenLibraryMetadata internal constructor(
    private val context: Context?,
    private val transport: OpenLibraryHttpTransport,
) {
    constructor(context: Context) : this(context, OpenLibraryHttpTransport())

    suspend fun enrich(book: Book): BookMetadata? = withContext(Dispatchers.IO) {
        try {
            val edition = book.isbn?.let { fetchJson("https://openlibrary.org/isbn/${Uri.encode(it)}.json") }
            val title = book.title.takeUnless { it == "Untitled book" }.orEmpty()
            val queryAuthor = book.author.takeUnless { it == "Unknown author" }.orEmpty()
            val candidates = search(title, queryAuthor)
            val selection = selectCandidate(book.id, title, queryAuthor, book.isbn, edition, candidates)
                ?: return@withContext null
            val doc = selection.edition ?: selection.candidate ?: return@withContext null
            val searchDoc = selection.candidate
            val authorRef = doc.optJSONArray("authors")?.optJSONObject(0)
            val authorKey = authorRef?.optString("key")?.takeIf { it.startsWith("/authors/") }
            val remoteAuthor = authorRef?.optString("name")?.takeIf(String::isNotBlank)
                ?: authorKey?.let { fetchJson("https://openlibrary.org${it}.json")?.optString("name")?.takeIf(String::isNotBlank) }
                ?: searchDoc?.optJSONArray("author_name")?.optString(0)?.takeIf(String::isNotBlank)
            val covers = doc.optJSONArray("covers")
            val coverId = covers?.optInt(0, 0)?.takeIf { it > 0 }
                ?: doc.optInt("covers", 0).takeIf { it > 0 }
                ?: doc.optInt("cover_i", 0).takeIf { it > 0 }
                ?: searchDoc?.optInt("cover_i", 0)?.takeIf { it > 0 }
            val coverUrl = coverId?.let { "https://covers.openlibrary.org/b/id/$it-L.jpg" }
            android.util.Log.i("ReadingMetadata", "bookId=${book.id} result=${if (selection.exactIsbn) "isbn_exact" else "title_author_confident"}")
            BookMetadata(
                title = doc.optString("title").takeIf(String::isNotBlank) ?: searchDoc?.optString("title")?.takeIf(String::isNotBlank),
                author = remoteAuthor,
                isbn = doc.optJSONArray("isbn_13")?.optString(0)?.takeIf(String::isNotBlank)
                    ?: doc.optJSONArray("isbn_10")?.optString(0)?.takeIf(String::isNotBlank)
                    ?: searchDoc?.optJSONArray("isbn")?.optString(0)?.takeIf(String::isNotBlank),
                coverUrl = coverUrl,
                publisher = doc.optJSONArray("publishers")?.optString(0)?.takeIf(String::isNotBlank)
                    ?: searchDoc?.optJSONArray("publisher")?.optString(0)?.takeIf(String::isNotBlank),
                description = doc.opt("description")?.let { if (it is JSONObject) it.optString("value") else it.toString() }?.takeIf(String::isNotBlank),
                year = doc.optString("publish_date").takeIf(String::isNotBlank)
                    ?: searchDoc?.optInt("first_publish_year", 0)?.takeIf { it > 0 }?.toString()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun cacheCover(url: String?, id: String): String? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank()) return@withContext null
        var target: File? = null
        var startedWrite = false
        try {
            val response = getResponse(url, MAX_COVER_BYTES) ?: return@withContext null
            if (!response.contentType.startsWith("image/")) return@withContext null
            val bytes = response.bytes
            if (bytes.isEmpty()) return@withContext null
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
        val query = "title:${title.take(100)}${if (author.isNotBlank()) " author:${author.take(80)}" else ""}"
        val response = fetchJson("https://openlibrary.org/search.json?q=${Uri.encode(query)}&limit=8") ?: return emptyList()
        val docs = response.optJSONArray("docs") ?: return emptyList()
        return (0 until docs.length()).mapNotNull(docs::optJSONObject)
    }

    private data class Selection(val edition: JSONObject?, val candidate: JSONObject?, val exactIsbn: Boolean)

    private fun selectCandidate(bookId: String, title: String, author: String, isbn: String?, edition: JSONObject?, docs: List<JSONObject>): Selection? {
        val matches = docs.map { doc -> doc to catalogMatch(doc) }
        val exact = edition?.let(::catalogMatch)
        val chosen = chooseCatalogCandidate(title, author, isbn, matches.map { it.second }, exact)
            ?: run { android.util.Log.w("ReadingMetadata", "bookId=$bookId reason=no_confident_catalog_match"); return null }
        if (exact != null && chosen == exact) return Selection(edition, null, true)
        return Selection(null, matches.firstOrNull { it.second == chosen }?.first, false)
    }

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
                        return OpenLibraryHttpPayload(bytes, type)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                return null
            } finally {
                connection.disconnect()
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
        const val CONNECT_TIMEOUT_MS = 3500
        const val READ_TIMEOUT_MS = 4500
        const val USER_AGENT = "ReadingApp/1.0"
    }
}
