package com.example.readingapp.data.catalog

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Locale

/**
 * Pure JSON parser for Z-Library's `/eapi/` wire payloads.
 *
 * Isolates all JSON schema parsing, HTML entity unescaping, language mapping,
 * and identifier extraction so it can be thoroughly unit-tested offline.
 */
object ZLibraryParser {

    data class ZLibraryBook(
        val id: String,
        val hash: String,
        val title: String,
        val authors: List<String>,
        val year: String?,
        val publisher: String?,
        val languageRaw: String?,
        val languageCodes: List<String>,
        val extension: String?,
        val sizeBytes: Long?,
        val sizeLabel: String?,
        val coverUrl: String?,
        val isbns: List<String>,
        val pages: String?,
        val series: String?,
        val edition: String?,
        val description: String?,
        val md5: String?,
        val sha256: String?,
    ) {
        /** Stable work identity combining Z-Library's numeric book id and hash. */
        val workId: String get() = "$id:$hash"
    }

    data class ZLibrarySearchPage(
        val items: List<ZLibraryBook>,
        val currentPage: Int,
        val totalPages: Int?,
    ) {
        val hasNextPage: Boolean
            get() = when {
                items.isEmpty() -> false
                totalPages != null -> currentPage < totalPages
                else -> items.size >= DEFAULT_PAGE_SIZE
            }
    }

    sealed interface ZLibraryAuthResult {
        data class Success(val session: ZLibrarySession) : ZLibraryAuthResult
        data class Failure(val message: String, val isInvalidCredentials: Boolean = false) : ZLibraryAuthResult
    }

    sealed interface ZLibraryFileLinkResult {
        data class Success(
            val downloadLink: String,
            val extension: String?,
            val description: String?,
            val author: String?,
        ) : ZLibraryFileLinkResult

        data class Failure(
            val message: String,
            val isAuthError: Boolean = false,
            val isLimitReached: Boolean = false,
        ) : ZLibraryFileLinkResult
    }

    const val DEFAULT_PAGE_SIZE = 25

    private val ISO_TO_ZLIB_LANGUAGE: Map<String, String> = mapOf(
        "es" to "spanish",
        "en" to "english",
        "fr" to "french",
        "de" to "german",
        "it" to "italian",
        "pt" to "portuguese",
        "ru" to "russian",
        "nl" to "dutch",
        "pl" to "polish",
        "ca" to "catalan",
        "ja" to "japanese",
        "zh" to "chinese",
        "ar" to "arabic",
    )

    fun toZLibraryLanguageParam(isoCode: String?): String? {
        val normalized = isoCode?.trim()?.lowercase(Locale.ROOT)?.takeIf(String::isNotEmpty) ?: return null
        return ISO_TO_ZLIB_LANGUAGE[normalized]
    }

    fun parseLoginResponse(json: String, mirrorDomain: String? = null): ZLibraryAuthResult {
        val root = parseObject(json) ?: return ZLibraryAuthResult.Failure("Invalid server response")
        if (!isSuccess(root)) {
            val error = root.optNonBlankString("error")
                ?: root.optNonBlankString("message")
                ?: "Authentication failed"
            val invalidCreds = error.contains("incorrect", ignoreCase = true) ||
                error.contains("invalid", ignoreCase = true) ||
                error.contains("password", ignoreCase = true) ||
                error.contains("email", ignoreCase = true) ||
                error.contains("not found", ignoreCase = true)
            return ZLibraryAuthResult.Failure(cleanText(error), isInvalidCredentials = invalidCreds)
        }
        val user = root.optJSONObject("user")
            ?: return ZLibraryAuthResult.Failure("Missing user object in login response")
        val userId = extractIdString(user, "id") ?: extractIdString(user, "userid")
        val userKey = user.optNonBlankString("remix_userkey")
        if (userId.isNullOrBlank() || userKey.isNullOrBlank()) {
            return ZLibraryAuthResult.Failure("Incomplete session tokens in login response")
        }
        return ZLibraryAuthResult.Success(
            ZLibrarySession(
                userId = userId,
                userKey = userKey,
                email = user.optNonBlankString("email").orEmpty(),
                name = cleanText(user.optNonBlankString("name").orEmpty()),
                domain = mirrorDomain,
                downloadsToday = user.optNullableInt("downloads_today"),
                downloadsLimit = user.optNullableInt("downloads_limit"),
            ),
        )
    }

    fun parseProfileResponse(
        json: String,
        fallbackUserId: String,
        fallbackUserKey: String,
        mirrorDomain: String? = null,
    ): ZLibraryAuthResult {
        val root = parseObject(json) ?: return ZLibraryAuthResult.Failure("Invalid profile response")
        if (!isSuccess(root)) {
            val error = root.optNonBlankString("error") ?: "Session expired or invalid"
            return ZLibraryAuthResult.Failure(cleanText(error), isInvalidCredentials = true)
        }
        val user = root.optJSONObject("user")
            ?: return ZLibraryAuthResult.Failure("Missing user object in profile response")
        val userId = extractIdString(user, "id") ?: extractIdString(user, "userid") ?: fallbackUserId
        val userKey = user.optNonBlankString("remix_userkey") ?: fallbackUserKey
        if (userId.isBlank() || userKey.isBlank()) {
            return ZLibraryAuthResult.Failure("Invalid session tokens", isInvalidCredentials = true)
        }
        return ZLibraryAuthResult.Success(
            ZLibrarySession(
                userId = userId,
                userKey = userKey,
                email = user.optNonBlankString("email").orEmpty(),
                name = cleanText(user.optNonBlankString("name").orEmpty()),
                domain = mirrorDomain,
                downloadsToday = user.optNullableInt("downloads_today"),
                downloadsLimit = user.optNullableInt("downloads_limit"),
            ),
        )
    }

    fun parseSearchResponse(json: String, requestedPage: Int): ZLibrarySearchPage {
        val root = parseObject(json) ?: throw ZLibraryParseException("malformed JSON object")
        if (!isSuccess(root)) {
            val error = root.optNonBlankString("error") ?: "search failed"
            throw ZLibraryApiException(cleanText(error))
        }
        val booksArray = root.optJSONArray("books") ?: JSONArray()
        val items = ArrayList<ZLibraryBook>(booksArray.length())
        for (i in 0 until booksArray.length()) {
            val obj = booksArray.optJSONObject(i) ?: continue
            parseBookObject(obj)?.let { items.add(it) }
        }
        val pagination = root.optJSONObject("pagination")
        val currentPage = pagination?.optNullableInt("current") ?: requestedPage
        val totalPages = pagination?.optNullableInt("total_pages")
            ?: pagination?.optNullableInt("totalPages")
            ?: root.optNullableInt("totalPages")
        return ZLibrarySearchPage(
            items = items,
            currentPage = currentPage,
            totalPages = totalPages,
        )
    }

    fun parseBookDetailResponse(json: String): ZLibraryBook? {
        val root = parseObject(json) ?: return null
        if (!isSuccess(root)) return null
        val bookObj = root.optJSONObject("book") ?: return null
        return parseBookObject(bookObj)
    }

    fun parseFileDownloadResponse(json: String): ZLibraryFileLinkResult {
        val root = parseObject(json) ?: return ZLibraryFileLinkResult.Failure("Invalid file response")
        if (!isSuccess(root)) {
            val error = root.optNonBlankString("error") ?: "Download unavailable"
            return classifyFileError(cleanText(error))
        }
        val fileObj = root.optJSONObject("file")
            ?: return ZLibraryFileLinkResult.Failure("Missing file object in download response")
        if (fileObj.has("allowDownload") && !fileObj.optBoolean("allowDownload", true)) {
            val msg = fileObj.optNonBlankString("disallowDownloadMessage")
                ?: "Daily download limit reached or file restricted"
            return classifyFileError(cleanText(msg), forceLimitHint = true)
        }
        val downloadLink = fileObj.optNonBlankString("downloadLink")
            ?: fileObj.optNonBlankString("download_link")
            ?: return ZLibraryFileLinkResult.Failure("Missing download link")
        return ZLibraryFileLinkResult.Success(
            downloadLink = downloadLink,
            extension = fileObj.optNonBlankString("extension")?.lowercase(Locale.ROOT),
            description = fileObj.optNonBlankString("description")?.let(::cleanText),
            author = fileObj.optNonBlankString("author")?.let(::cleanText),
        )
    }

    private fun classifyFileError(message: String, forceLimitHint: Boolean = false): ZLibraryFileLinkResult.Failure {
        val lower = message.lowercase(Locale.ROOT)
        val isAuth = lower.contains("login") || lower.contains("sign in") || lower.contains("unauthorized")
        val isLimit = forceLimitHint ||
            lower.contains("limit") ||
            lower.contains("daily") ||
            lower.contains("24 hours") ||
            lower.contains("downloads")
        return ZLibraryFileLinkResult.Failure(
            message = message,
            isAuthError = isAuth,
            isLimitReached = isLimit,
        )
    }

    internal fun parseBookObject(obj: JSONObject): ZLibraryBook? {
        val id = extractIdString(obj, "id") ?: return null
        val hash = obj.optNonBlankString("hash") ?: return null
        val title = cleanText(obj.optNonBlankString("title").orEmpty())
        val rawAuthor = cleanText(obj.optNonBlankString("author").orEmpty())
        val authors = splitAuthors(rawAuthor)
        val year = obj.optYearString("year")
        val publisher = obj.optNonBlankString("publisher")?.let(::cleanText)?.takeIf(String::isNotBlank)
        val languageRaw = obj.optNonBlankString("language")?.let(::cleanText)?.takeIf(String::isNotBlank)
        val languageCodes = if (languageRaw != null) LibgenHtmlParser.normalizeLanguages(languageRaw) else emptyList()
        val extension = obj.optNonBlankString("extension")?.lowercase(Locale.ROOT)
        val sizeBytes = obj.optNullableLong("filesize")?.takeIf { it > 0L }
        val sizeLabel = obj.optNonBlankString("filesizeString")
            ?: sizeBytes?.let(::formatSizeBytes)
        val rawCover = obj.optNonBlankString("cover")
        val coverUrl = rawCover?.takeIf { url ->
            (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true)) &&
                !url.contains("cover-not-exists", ignoreCase = true)
        }
        val identifierRaw = listOfNotNull(
            obj.optNonBlankString("isbn"),
            obj.optNonBlankString("identifier"),
        ).joinToString(",")
        val isbns = extractIsbns(identifierRaw)
        val pages = obj.optPositiveIntString("pages")
        val series = obj.optNonBlankString("series")?.let(::cleanText)?.takeIf(String::isNotBlank)
        val edition = obj.optNonBlankString("edition")?.let(::cleanText)?.takeIf(String::isNotBlank)
        val description = obj.optNonBlankString("description")?.let(::cleanHtmlDescription)?.takeIf(String::isNotBlank)
        val md5 = obj.optNonBlankString("md5")?.lowercase(Locale.ROOT)?.takeIf { MD5_REGEX.matches(it) }
        val sha256 = obj.optNonBlankString("sha256")?.lowercase(Locale.ROOT)?.takeIf { SHA256_REGEX.matches(it) }

        return ZLibraryBook(
            id = id,
            hash = hash,
            title = title,
            authors = authors,
            year = year,
            publisher = publisher,
            languageRaw = languageRaw,
            languageCodes = languageCodes,
            extension = extension,
            sizeBytes = sizeBytes,
            sizeLabel = sizeLabel,
            coverUrl = coverUrl,
            isbns = isbns,
            pages = pages,
            series = series,
            edition = edition,
            description = description,
            md5 = md5,
            sha256 = sha256,
        )
    }

    internal fun splitAuthors(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(Regex("\\s*[;,]\\s*"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    internal fun extractIsbns(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(Regex("[,;\\s]+"))
            .map { token -> token.filter { it.isDigit() || it == 'X' || it == 'x' }.uppercase(Locale.ROOT) }
            .filter { it.length == 13 && it.all(Char::isDigit) || (it.length == 10 && it.dropLast(1).all(Char::isDigit)) }
            .distinct()
    }

    internal fun cleanText(raw: String): String =
        unescapeHtmlEntities(raw).replace(Regex("\\s+"), " ").trim()

    internal fun cleanHtmlDescription(raw: String): String {
        val withNewlines = raw
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p\\s*>"), "\n\n")
            .replace(Regex("<[^>]+>"), "")
        return unescapeHtmlEntities(withNewlines)
            .replace(Regex("[ \\t\\r]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun unescapeHtmlEntities(input: String): String {
        var result = input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
        result = NUMERIC_ENTITY_REGEX.replace(result) { match ->
            val code = match.groupValues[1].toIntOrNull()
            if (code != null && code in 32..0x10FFFF) {
                String(Character.toChars(code))
            } else {
                match.value
            }
        }
        return result
    }

    private fun formatSizeBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }

    private fun parseObject(json: String): JSONObject? = try {
        JSONObject(json)
    } catch (_: JSONException) {
        null
    }

    private fun isSuccess(obj: JSONObject): Boolean {
        val raw = obj.opt("success") ?: return false
        return when (raw) {
            is Boolean -> raw
            is Number -> raw.toInt() == 1
            is String -> raw == "1" || raw.equals("true", ignoreCase = true)
            else -> false
        }
    }

    private fun extractIdString(obj: JSONObject, key: String): String? {
        val raw = obj.opt(key) ?: return null
        if (raw == JSONObject.NULL) return null
        val text = when (raw) {
            is Number -> raw.toLong().toString()
            is String -> raw.trim()
            else -> return null
        }
        return text.takeIf { it.isNotEmpty() && it != "0" }
    }

    private fun JSONObject.optNonBlankString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val raw = opt(key) ?: return null
        val value = raw.toString().trim()
        return value.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }

    private fun JSONObject.optNullableInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        val raw = opt(key) ?: return null
        return when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
            else -> null
        }
    }

    private fun JSONObject.optNullableLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        val raw = opt(key) ?: return null
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
    }

    private fun JSONObject.optYearString(key: String): String? {
        val num = optNullableInt(key) ?: return optNonBlankString(key)?.takeIf { it.length == 4 && it.all(Char::isDigit) }
        return if (num in 1000..2100) num.toString() else null
    }

    private fun JSONObject.optPositiveIntString(key: String): String? {
        val num = optNullableInt(key) ?: return null
        return if (num > 0) num.toString() else null
    }

    class ZLibraryParseException(message: String) : Exception(message)
    class ZLibraryApiException(message: String) : Exception(message)

    private val MD5_REGEX = Regex("^[0-9a-f]{32}$")
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val NUMERIC_ENTITY_REGEX = Regex("&#(\\d{2,7});")
}
