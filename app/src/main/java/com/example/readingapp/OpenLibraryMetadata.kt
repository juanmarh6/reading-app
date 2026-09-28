package com.example.readingapp

import android.content.Context
import android.net.Uri
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

class OpenLibraryMetadata(private val context: Context) {
    suspend fun enrich(book: Book): BookMetadata? = withContext(Dispatchers.IO) {
        runCatching {
            val edition = book.isbn?.let { fetchJson("https://openlibrary.org/isbn/${Uri.encode(it)}.json") }
            val title = book.title.takeUnless { it == "Untitled book" }.orEmpty()
            val queryAuthor = book.author.takeUnless { it == "Unknown author" }.orEmpty()
            val candidates = search(title, queryAuthor)
            val selection = selectCandidate(book.id, title, queryAuthor, book.isbn, edition, candidates)
                ?: return@runCatching null
            val doc = selection.edition ?: selection.candidate ?: return@runCatching null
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
                title = doc.optString("title").takeIf(String::isNotBlank) ?: searchDoc?.optString("title")?.takeIf(String::isNotBlank), author = remoteAuthor,
                isbn = doc.optJSONArray("isbn_13")?.optString(0)?.takeIf(String::isNotBlank)
                    ?: doc.optJSONArray("isbn_10")?.optString(0)?.takeIf(String::isNotBlank)
                    ?: searchDoc?.optJSONArray("isbn")?.optString(0)?.takeIf(String::isNotBlank),
                coverUrl = coverUrl, publisher = doc.optJSONArray("publishers")?.optString(0)?.takeIf(String::isNotBlank)
                    ?: searchDoc?.optJSONArray("publisher")?.optString(0)?.takeIf(String::isNotBlank),
                description = doc.opt("description")?.let { if (it is JSONObject) it.optString("value") else it.toString() }?.takeIf(String::isNotBlank),
                year = doc.optString("publish_date").takeIf(String::isNotBlank)
                    ?: searchDoc?.optInt("first_publish_year", 0)?.takeIf { it > 0 }?.toString()
            )
        }.getOrNull()
    }

    suspend fun cacheCover(url: String?, id: String): String? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank()) return@withContext null
        runCatching {
            val response = getResponse(url, MAX_COVER_BYTES) ?: return@runCatching null
            if (!response.contentType.startsWith("image/")) return@runCatching null
            val bytes = response.bytes
            if (bytes.isEmpty()) return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val pixels = bounds.outWidth.toLong() * bounds.outHeight
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || pixels > MAX_COVER_PIXELS) return@runCatching null
            val sample = calculateInSampleSize(bounds.outWidth, bounds.outHeight, 1024, 1400)
            File(context.filesDir, "covers").mkdirs()
            val target = File(context.filesDir, "covers/$id.jpg")
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }) ?: return@runCatching null
            try { target.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) } }
            finally { bitmap.recycle() }
            target.absolutePath
        }.onFailure { File(context.filesDir, "covers/$id.jpg").delete() }.getOrNull()
    }

    private fun search(title: String, author: String): List<JSONObject> {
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

    private fun fetchJson(address: String): JSONObject? = getBytes(address, MAX_JSON_BYTES)?.toString(Charsets.UTF_8)?.let(::JSONObject)

    private data class HttpPayload(val bytes: ByteArray, val contentType: String)

    private fun getResponse(address: String, maxBytes: Int): HttpPayload? {
        val connection = URL(address).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 3500; connection.readTimeout = 4500; connection.setRequestProperty("User-Agent", "ReadingApp/1.0")
            if (connection.responseCode !in 200..299 || connection.contentLengthLong > maxBytes) return null
            val type = connection.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024)); val buffer = ByteArray(8 * 1024)
                while (true) { val count = input.read(buffer); if (count < 0) break; if (output.size() + count > maxBytes) return null; output.write(buffer, 0, count) }
                output.toByteArray()
            }
            HttpPayload(bytes, type)
        } finally { connection.disconnect() }
    }

    private fun getBytes(address: String, maxBytes: Int): ByteArray? {
        val connection = URL(address).openConnection() as HttpURLConnection
        return try {
            connection.connectTimeout = 3500; connection.readTimeout = 4500; connection.setRequestProperty("User-Agent", "ReadingApp/1.0")
            if (connection.responseCode !in 200..299 || connection.contentLengthLong > maxBytes) return null
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
                val buffer = ByteArray(8 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > maxBytes) return null
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally { connection.disconnect() }
    }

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
