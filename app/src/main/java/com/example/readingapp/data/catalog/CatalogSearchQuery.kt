package com.example.readingapp.data.catalog

/**
 * Provider-neutral structured search criteria.
 *
 * A search is expressed as one [CatalogSearchField] plus an immutable
 * [CatalogSearchQuery] that keeps the user's [CatalogSearchQuery.original]
 * display input separate from the validated, canonical [CatalogSearchQuery.value].
 * The canonical value is field-appropriate (text, ISBN, language code, or year)
 * and never a raw URL or wire parameter; provider adapters translate these types
 * into their own parameters (see CSS-2), so no UI or domain model ever constructs
 * a provider query string.
 */

/**
 * The search fields the catalog domain understands. Gutendex only honors [ALL]
 * and [LANGUAGE] this iteration; the remaining fields exist in the domain so
 * providers that do support them can be expressed without changing this type.
 */
enum class CatalogSearchField { ALL, GENRE, TITLE, AUTHOR, ISBN, LANGUAGE, YEAR }

/**
 * An immutable, validated search criterion for exactly one [field]. [original]
 * is the display input verbatim as the user typed it; [value] is the normalized
 * canonical form the provider searches on. The two are intentionally distinct so
 * the UI can echo what was entered while the adapter uses the canonical value.
 *
 * Construction is guarded: [value] must be the field-appropriate type and must
 * exactly equal the normalized form of [original], re-derived via the pure
 * field-specific normalizers (not the top-level [CatalogSearchNormalization.normalize],
 * to avoid recursion). A caller cannot bypass validation by building a mismatched
 * or invalid query directly, and [copy] re-runs the same check.
 */
data class CatalogSearchQuery(
    val field: CatalogSearchField,
    val original: String,
    val value: CatalogSearchValue,
    val languageFilter: String? = null,
) {
    init {
        val expected = when (field) {
            CatalogSearchField.ALL,
            CatalogSearchField.GENRE,
            CatalogSearchField.TITLE,
            CatalogSearchField.AUTHOR -> CatalogSearchValue.Text(
                CatalogSearchNormalization.normalizeText(original),
            )
            CatalogSearchField.ISBN -> CatalogSearchValue.Isbn(
                CatalogSearchNormalization.normalizeIsbn(original)
                    ?: throw IllegalArgumentException("original is not a valid ISBN: $original"),
            )
            CatalogSearchField.LANGUAGE -> CatalogSearchValue.Language(
                CatalogSearchNormalization.normalizeLanguage(original)
                    ?: throw IllegalArgumentException("original is not a valid language tag: $original"),
            )
            CatalogSearchField.YEAR -> CatalogSearchValue.Year(
                CatalogSearchNormalization.normalizeYear(original)
                    ?: throw IllegalArgumentException("original is not a valid publication year: $original"),
            )
        }
        require(value == expected) {
            "value $value does not match the normalized form of original '$original' for field $field"
        }
        if (languageFilter != null) {
            require(CatalogSearchNormalization.normalizeLanguage(languageFilter) == languageFilter) {
                "languageFilter must be a canonical ISO 639-1 code: $languageFilter"
            }
        }
    }
}

/**
 * Field-appropriate normalized value. Sealed so future criteria — publisher,
 * external identifiers, year ranges, provider-specific filters — are added as
 * new cases without disturbing existing call sites or the pagination contract.
 */
sealed class CatalogSearchValue {
    /** Normalized text for [CatalogSearchField.ALL], [CatalogSearchField.TITLE], and [CatalogSearchField.AUTHOR]. */
    data class Text(val normalized: String) : CatalogSearchValue()

    /** Canonical ISBN: permitted spaces/hyphens removed, uppercase `X`. */
    data class Isbn(val canonical: String) : CatalogSearchValue()

    /** ISO 639-1 two-letter language code canonicalized from a BCP-47 tag. */
    data class Language(val code: String) : CatalogSearchValue()

    /** A single validated publication year (not an author lifetime year). */
    data class Year(val year: Int) : CatalogSearchValue()
}

/**
 * Result of validating a field's input. Invalid input is a typed
 * [CatalogSearchValidation.Invalid] carrying a [CatalogSearchFieldError]; it is
 * never silently rewritten to another field (in particular, never to [ALL]).
 */
sealed class CatalogSearchValidation {
    data class Valid(val query: CatalogSearchQuery) : CatalogSearchValidation()
    data class Invalid(val error: CatalogSearchFieldError) : CatalogSearchValidation()
}

/**
 * Typed input error for a field that failed normalization. [field] records the
 * selected field (preserving intent), [input] the original text, and [reason] a
 * short human-readable explanation. The subtype distinguishes ISBN/language/year
 * failures so the UI can render a precise message.
 */
sealed class CatalogSearchFieldError(
    val field: CatalogSearchField,
    val input: String,
    val reason: String,
) {
    class InvalidIsbn(field: CatalogSearchField, input: String, reason: String) : CatalogSearchFieldError(field, input, reason)
    class InvalidLanguage(field: CatalogSearchField, input: String, reason: String) : CatalogSearchFieldError(field, input, reason)
    class InvalidYear(field: CatalogSearchField, input: String, reason: String) : CatalogSearchFieldError(field, input, reason)
}

/**
 * The set of search fields a provider actually honors. A provider may support
 * [CatalogSearchField.ALL], any individual field, or none; fields outside
 * [supportedFields] must be reported as unsupported rather than silently mapped
 * to combined semantics. This type is provider-neutral and is not yet wired into
 * any adapter's capability declaration (CSS-2).
 */
data class CatalogSearchCapabilities(
    val supportedFields: Set<CatalogSearchField>,
) {
    fun supports(field: CatalogSearchField): Boolean = field in supportedFields

    companion object {
        /** A provider that honors no search field (query-only browse, or unsupported). */
        val NONE = CatalogSearchCapabilities(emptySet())
    }
}
