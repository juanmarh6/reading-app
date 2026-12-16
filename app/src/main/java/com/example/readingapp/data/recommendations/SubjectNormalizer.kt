package com.example.readingapp.data.recommendations

import java.text.Normalizer
import java.util.Locale

/**
 * Shared normalization helpers for book subjects/genres, languages, authors,
 * and titles across EPUB parsing, OpenLibrary metadata enrichment, and the
 * local/external recommendation engines.
 */
object SubjectNormalizer {

    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")
    private val WHITESPACE = Regex("\\s+")
    private val DIGITS_ONLY = Regex("^[0-9\\s\\-.,]+$")

    private val GENERIC_OR_NOISY_EXACT = setOf(
        "fiction",
        "nonfiction",
        "non-fiction",
        "general",
        "books",
        "book",
        "literature",
        "novels",
        "novel",
        "stories",
        "story",
        "ebook",
        "ebooks",
        "accessible book",
        "protected daisy",
        "in library",
        "lending library",
        "overdrive",
        "large type books",
        "open library staff picks",
        "internet archive wishlist",
        "new york times bestseller",
        "new york times reviewed",
        "bestsellers",
        "popular",
        "classic",
        "classics",
        "reading level",
        "spanish language",
        "english language",
        "french language",
        "german language",
        "italian language",
        "portuguese language",
    )

    private val NOISY_PREFIXES = listOf(
        "nyt:",
        "award:",
        "series:",
        "collection:",
        "reading level",
        "lexile",
        "accelerated reader",
        "translations into ",
        "open library ",
        "internet archive ",
        "long now ",
        "staff picks",
        "fictitious character",
        "juvenile ",
        "accessible ",
        "protected ",
        "lending ",
    )

    private val NOISY_CONTAINS = listOf(
        "protected daisy",
        "accessible book",
        "in library",
        "overdrive",
        "bestseller",
        "reading level",
        "large type",
        "translations into",
        "study guides",
        "bibliography",
        "catalogs",
    )

    private val LANGUAGE_MAP = mapOf(
        "es" to "es", "spa" to "es", "esp" to "es", "spanish" to "es", "espanol" to "es", "castilian" to "es",
        "en" to "en", "eng" to "en", "english" to "en", "ingles" to "en",
        "fr" to "fr", "fra" to "fr", "fre" to "fr", "french" to "fr", "frances" to "fr",
        "de" to "de", "deu" to "de", "ger" to "de", "german" to "de", "aleman" to "de",
        "it" to "it", "ita" to "it", "italian" to "it", "italiano" to "it",
        "pt" to "pt", "por" to "pt", "portuguese" to "pt", "portugues" to "pt",
        "ca" to "ca", "cat" to "ca", "catalan" to "ca",
        "gl" to "gl", "glg" to "gl", "galician" to "gl",
        "eu" to "eu", "eus" to "eu", "baq" to "eu", "basque" to "eu",
        "ru" to "ru", "rus" to "ru", "russian" to "ru",
        "ja" to "ja", "jpn" to "ja", "japanese" to "ja",
        "zh" to "zh", "zho" to "zh", "chi" to "zh", "chinese" to "zh",
    )

    private val OPEN_LIBRARY_LANG_CODE = mapOf(
        "es" to "spa",
        "en" to "eng",
        "fr" to "fra",
        "de" to "ger",
        "it" to "ita",
        "pt" to "por",
        "ca" to "cat",
        "ru" to "rus",
        "ja" to "jpn",
        "zh" to "chi",
    )

    /** Normalizes any language code or name into a canonical 2-letter ISO 639-1 code. */
    fun normalizeLanguage(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = stripDiacritics(raw)
            .lowercase(Locale.ROOT)
            .substringAfterLast('/') // handles "/languages/spa"
            .substringBefore('-')
            .substringBefore('_')
            .trim()
        return LANGUAGE_MAP[cleaned]
    }

    /** Maps a normalized 2-letter ISO 639-1 code to OpenLibrary's 3-letter query code. */
    fun toOpenLibraryLanguage(isoCode: String?): String? =
        isoCode?.let { OPEN_LIBRARY_LANG_CODE[it.lowercase(Locale.ROOT)] }

    /**
     * Filters and cleans raw subject/genre tags (from EPUB metadata or OpenLibrary),
     * removing library catalog noise and deduplicating case-insensitively.
     */
    fun cleanSubjects(raw: Collection<String>, maxCount: Int = 12): List<String> {
        if (raw.isEmpty() || maxCount <= 0) return emptyList()
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>(minOf(raw.size, maxCount))
        for (entry in raw) {
            val parts = entry.split('|', ';')
            for (part in parts) {
                val cleaned = cleanSingleSubject(part) ?: continue
                val key = normalizeKey(cleaned)
                if (key.isEmpty() || !seen.add(key)) continue
                result.add(cleaned)
                if (result.size >= maxCount) return result
            }
        }
        return result
    }

    private fun cleanSingleSubject(raw: String): String? {
        var text = raw.replace('|', ' ')
            .replace(WHITESPACE, " ")
            .trim()
            .trim('.', ',', ':', '-', ' ')
        if (text.isBlank()) return null
        if (':' in text || '=' in text || '/' in text) return null

        // OpenLibrary often formats hierarchical headings like "Science fiction -- Fiction"
        if ("--" in text) {
            val head = text.substringBefore("--").trim()
            if (head.length >= 3) text = head
        }
        // Handle BISAC-like "Fiction, science fiction" -> "science fiction"
        if (text.lowercase(Locale.ROOT).startsWith("fiction, ")) {
            text = text.substring("fiction, ".length).trim()
        }
        if (text.length < 3 || text.length > 40) return null
        if (DIGITS_ONLY.matches(text)) return null

        val lower = stripDiacritics(text).lowercase(Locale.ROOT)
        if (lower in GENERIC_OR_NOISY_EXACT) return null
        if (NOISY_PREFIXES.any { lower.startsWith(it) }) return null
        if (NOISY_CONTAINS.any { it in lower }) return null

        return text.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
    }

    fun encodeSubjects(subjects: List<String>): String? {
        val cleaned = cleanSubjects(subjects)
        return if (cleaned.isEmpty()) null else cleaned.joinToString("|")
    }

    fun decodeSubjects(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return cleanSubjects(raw.split('|'))
    }

    fun stripDiacritics(value: String): String =
        DIACRITICS.replace(Normalizer.normalize(value, Normalizer.Form.NFD), "")

    fun normalizeKey(value: String): String =
        NON_ALNUM.replace(stripDiacritics(value).lowercase(Locale.ROOT), " ")
            .replace(WHITESPACE, " ")
            .trim()

    /**
     * Normalizes an author name so "Herbert, Frank" and "Frank Herbert" resolve to the same key.
     * Returns empty string for unknown/blank authors.
     */
    fun primaryAuthorKey(author: String?): String {
        if (author.isNullOrBlank()) return ""
        val trimmed = author.trim()
        if (trimmed.equals("Unknown author", ignoreCase = true) ||
            trimmed.equals("Autor desconocido", ignoreCase = true)
        ) {
            return ""
        }
        val firstAuthor = trimmed
            .substringBefore(';')
            .substringBefore('&')
            .substringBefore(" and ")
            .substringBefore(" y ")
            .trim()
        val reordered = if (firstAuthor.count { it == ',' } == 1) {
            val (last, first) = firstAuthor.split(',', limit = 2)
            "${first.trim()} ${last.trim()}".trim()
        } else {
            firstAuthor
        }
        return normalizeKey(reordered)
    }

    /** Formats an author name cleanly for display ("Herbert, Frank" -> "Frank Herbert"). */
    fun displayAuthorName(author: String): String {
        val firstAuthor = author.trim()
            .substringBefore(';')
            .substringBefore('&')
            .trim()
        return if (firstAuthor.count { it == ',' } == 1) {
            val (last, first) = firstAuthor.split(',', limit = 2)
            "${first.trim()} ${last.trim()}".trim()
        } else {
            firstAuthor
        }
    }

    /** Extracts a 4-digit publication year (1400..2100) from strings like "1965", "June 1965", "c1999". */
    fun parseYear(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val match = Regex("(?:1[4-9][0-9]{2}|20[0-9]{2})").find(raw) ?: return null
        return match.value.toIntOrNull()?.takeIf { it in 1400..2100 }
    }

    /** Stable deduplication key combining normalized title and primary author. */
    fun titleAuthorKey(title: String, author: String?): String {
        val t = normalizeTitleForMatch(title)
        val a = primaryAuthorKey(author)
        return if (a.isEmpty()) t else "$t|$a"
    }

    /** Strips subtitle after ':' or '(' so "Dune: 40th Anniversary Edition" matches "Dune". */
    fun normalizeTitleForMatch(title: String): String {
        val main = title
            .substringBefore(':')
            .substringBefore('(')
            .substringBefore('[')
            .trim()
        return normalizeKey(main.ifBlank { title })
    }
}
