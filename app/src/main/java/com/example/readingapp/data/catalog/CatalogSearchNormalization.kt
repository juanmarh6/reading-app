package com.example.readingapp.data.catalog

import java.text.Normalizer
import java.time.Year
import java.util.IllformedLocaleException
import java.util.Locale

/**
 * Pure, provider-neutral normalization and validation of structured search input.
 *
 * Each normalizer is deterministic and side-effect free, so tests exercise the
 * exact model the UI and adapters will consume. Normalizers preserve the
 * original input on the returned query and only ever emit canonical values; a
 * malformed ISBN/language/year produces a typed [CatalogSearchValidation.Invalid]
 * instead of silently becoming a different field.
 */
object CatalogSearchNormalization {

    /**
     * Generic plausibility bounds for a publication year, independent of any
     * provider's catalog history. The lower bound is [MIN_PUBLICATION_YEAR] = 1,
     * the smallest positive calendar year; the upper bound is the next calendar
     * year (see [isValidPublicationYear]), so already-announced books remain
     * searchable while zero, negative, and far-future values are rejected. The
     * single-year model is extensible to a year range without changing this
     * contract.
     */
    const val MIN_PUBLICATION_YEAR = 1

    /**
     * Normalizes [input] for [field] into a validated [CatalogSearchQuery], or a
     * typed [CatalogSearchValidation.Invalid] when the input is malformed.
     */
    fun normalize(
        field: CatalogSearchField,
        input: String,
        languageFilter: String? = null,
    ): CatalogSearchValidation {
        val normalizedLang = languageFilter?.takeIf(String::isNotBlank)?.let(::normalizeLanguage)
        return when (field) {
            CatalogSearchField.ALL,
            CatalogSearchField.GENRE,
            CatalogSearchField.TITLE,
            CatalogSearchField.AUTHOR -> CatalogSearchValidation.Valid(
                CatalogSearchQuery(field, input, CatalogSearchValue.Text(normalizeText(input)), normalizedLang),
            )
            CatalogSearchField.ISBN -> normalizeIsbn(input)?.let { canonical ->
                CatalogSearchValidation.Valid(
                    CatalogSearchQuery(field, input, CatalogSearchValue.Isbn(canonical), normalizedLang),
                )
            } ?: CatalogSearchValidation.Invalid(
                CatalogSearchFieldError.InvalidIsbn(field, input, "malformed ISBN"),
            )
            CatalogSearchField.LANGUAGE -> normalizeLanguage(input)?.let { code ->
                CatalogSearchValidation.Valid(
                    CatalogSearchQuery(field, input, CatalogSearchValue.Language(code), normalizedLang),
                )
            } ?: CatalogSearchValidation.Invalid(
                CatalogSearchFieldError.InvalidLanguage(field, input, "invalid language tag"),
            )
            CatalogSearchField.YEAR -> normalizeYear(input)?.let { year ->
                CatalogSearchValidation.Valid(
                    CatalogSearchQuery(field, input, CatalogSearchValue.Year(year), normalizedLang),
                )
            } ?: CatalogSearchValidation.Invalid(
                CatalogSearchFieldError.InvalidYear(field, input, "invalid publication year"),
            )
        }
    }

    /**
     * Trims leading/trailing Unicode whitespace, collapses interior whitespace
     * runs to a single space, and applies NFC Unicode normalization. Diacritics
     * (precomposed or combining) are preserved, never stripped, and multi-word
     * names survive intact.
     */
    fun normalizeText(input: String): String {
        val nfc = Normalizer.normalize(input, Normalizer.Form.NFC)
        val sb = StringBuilder(nfc.length)
        var pendingSpace = false
        for (c in nfc) {
            if (c.isWhitespace() || java.lang.Character.isSpaceChar(c)) {
                pendingSpace = true
            } else {
                if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                sb.append(c)
                pendingSpace = false
            }
        }
        return sb.toString()
    }

    /**
     * Validates an ISBN-10 (including a trailing `X`/`x` check digit) or ISBN-13
     * after stripping the permitted space/hyphen separators. ISBN grammar is
     * ASCII digits only (plus the trailing `X` check digit for ISBN-10); Unicode
     * digits such as full-width forms are rejected. The returned canonical value
     * has no separators and an uppercase `X`; malformed length, alphabet, or
     * checksum yields `null`.
     */
    fun normalizeIsbn(input: String): String? {
        val cleaned = input.filter { it != ' ' && it != '-' }
        return when {
            cleaned.length == 10 && isValidIsbn10(cleaned) -> cleaned.uppercase(Locale.ROOT)
            cleaned.length == 13 && isValidIsbn13(cleaned) -> cleaned
            else -> null
        }
    }

    private fun isValidIsbn10(cleaned: String): Boolean {
        if (cleaned.length != 10) return false
        var sum = 0
        for (i in 0 until 10) {
            val c = cleaned[i]
            val digit = when {
                c in '0'..'9' -> c - '0'
                i == 9 && (c == 'X' || c == 'x') -> 10
                else -> return false
            }
            sum += (10 - i) * digit
        }
        return sum % 11 == 0
    }

    private fun isValidIsbn13(cleaned: String): Boolean {
        if (cleaned.length != 13) return false
        var sum = 0
        for (i in 0 until 13) {
            val c = cleaned[i]
            if (c !in '0'..'9') return false
            sum += if (i % 2 == 0) c - '0' else (c - '0') * 3
        }
        return sum % 10 == 0
    }

    /**
     * Canonicalizes a BCP-47 language tag via the platform and yields an
     * assigned ISO 639-1 two-letter primary language code (for example `es-ES`
     * -> `es`). The tag must be well-formed and its primary subtag must be an
     * assigned ISO 639-1 code; syntactically valid but unassigned codes such as
     * `zz` are rejected. Provider-level support of specific codes is decided
     * later (CSS-2) against the adapter's own supported-language set.
     */
    fun normalizeLanguage(input: String): String? {
        val tag = input.trim()
        if (tag.isEmpty()) return null
        val locale = try {
            Locale.Builder().setLanguageTag(tag).build()
        } catch (_: IllformedLocaleException) {
            return null
        }
        val language = locale.language
        if (language.length != 2 || !language.all { it.isLetter() }) return null
        val code = language.lowercase(Locale.ROOT)
        if (code !in ISO_639_1_CODES) return null
        return code
    }

    /** Assigned ISO 639-1 two-letter language codes, lowercased for O(1) membership. */
    private val ISO_639_1_CODES: Set<String> = Locale.getISOLanguages().toHashSet()

    /**
     * Validates a single positive publication year within
     * [[MIN_PUBLICATION_YEAR], [currentYear] + 1]. Rejects non-numeric input,
     * ranges (single-year only this iteration), and out-of-range or far-future
     * values. The upper bound includes next year so announced-but-unreleased
     * books remain searchable; it is a generic plausibility bound, not a
     * provider-specific catalog window. [currentYear] defaults to the current
     * calendar year and is injectable so boundary tests are deterministic and
     * independent of the wall clock.
     */
    fun normalizeYear(input: String, currentYear: Int = Year.now().value): Int? {
        val year = input.trim().toIntOrNull() ?: return null
        return year.takeIf { isValidPublicationYear(it, currentYear) }
    }

    /** True when [year] is a defensible publication year (not an author lifetime year). */
    fun isValidPublicationYear(year: Int, currentYear: Int = Year.now().value): Boolean =
        year >= MIN_PUBLICATION_YEAR && year <= currentYear + 1
}
