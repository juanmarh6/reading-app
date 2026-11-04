package com.example.readingapp.data.catalog

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

/**
 * Pure, fixture-backed metadata mapper for Library Genesis (LibGen) book records.
 *
 * This is **not** a [CatalogAdapter]. It performs no I/O, holds no endpoint, and
 * exposes no resolvable location: the live LibGen endpoint, host/mirror set,
 * wire schema version, query contract, pagination, resolver templates, redirect
 * behavior, and per-item rights evidence are all **unverified** for this slice
 * (see `odd/tasks/libgen-provider.md`). It only normalizes a representative
 * community-shaped book record — a flat JSON object with `id`, `title`,
 * `author`, `publisher`, `year`, `language`, `size`, `extension`, `md5` — into
 * the shared provider-neutral catalog models.
 *
 * Deliberate honesty rules:
 *  - [SEARCH_FIELDS] declares **no** field. Structured query parameters are not
 *    verified, so every query representation is refused rather than rewritten
 *    to combined `ALL` semantics.
 *  - Rights are never inferred: every edition is [CopyrightStatus.UNKNOWN] with
 *    no jurisdiction, so nothing is importable.
 *  - Files carry declared format/hash metadata but **no** [CatalogLocation];
 *    link resolution and acquisition are out of scope.
 *  - The provider link/filename fields (`mirror`, `mirrors`, `coverurl`,
 *    `filename`) are never read, so no normalized model carries a location or
 *    an acquisition reference from them.
 *  - Descriptive strings (`title`, `author`, `publisher`, `size`) are
 *    **untrusted provider text** passed through as reported. They are not
 *    sanitized, and a URL appearing inside one is never treated as a location.
 *  - Missing or malformed optional fields stay null/empty rather than being
 *    fabricated. A malformed required identity fails the parse.
 */
object LibgenMetadataMapper {

    /** Stable source identity for the additional LibGen provider. */
    val SOURCE_ID: CatalogSourceId = CatalogSourceId("libgen")

    /** User-facing source identity; display only, never parsed. */
    val SOURCE: CatalogSource = CatalogSource(SOURCE_ID, "Library Genesis")

    /**
     * Declared structured-search capability for the fixture slice.
     *
     * `NONE` is intentional: no LibGen query parameter name, encoding, field
     * projection, or pagination contract is verified. Callers must report each
     * selected field as unsupported/unverified; never fall back to `ALL`.
     */
    val SEARCH_FIELDS: CatalogSearchCapabilities = CatalogSearchCapabilities.NONE

    /**
     * Normalized media type for extensions whose mapping is unambiguous.
     * Unrecognized extensions are reported verbatim through
     * [LibgenAvailability.declaredExtension] instead of being guessed.
     */
    private val EXTENSION_MEDIA_TYPES: Map<String, String> = mapOf(
        "epub" to CatalogFormats.EPUB,
        "pdf" to "application/pdf",
        "mobi" to "application/x-mobipocket-ebook",
        "azw3" to "application/vnd.amazon.ebook",
        "djvu" to "image/vnd.djvu",
        "cbz" to "application/vnd.comicbook+zip",
        "fb2" to "application/x-fictionbook+xml",
    )

    private val MD5_HEX = Regex("^[0-9a-f]{32}$")
    private val DIGITS = Regex("^[0-9]+$")

    /**
     * Thrown when a page element is not a JSON object. The page fails closed
     * instead of silently dropping a malformed record.
     */
    class MalformedRecordException(val index: Int) :
        IllegalArgumentException("record at index $index is not a JSON object")

    /**
     * Thrown when a record lacks a positive integral LibGen id. No placeholder
     * `"0"` identity is ever fabricated, because distinct malformed records
     * would collapse into one identity.
     */
    class MalformedIdException :
        IllegalArgumentException("libgen id is missing or not a positive integer")

    /** Every record in [json], failing closed on a non-object element. */
    fun recordsFromJson(json: JSONArray): List<JSONObject> =
        (0 until json.length()).map { index ->
            json.optJSONObject(index) ?: throw MalformedRecordException(index)
        }

    /** Discovery-level summaries for a fixture page; no files, no links. */
    fun worksFromJson(json: JSONArray): List<CatalogWork> =
        recordsFromJson(json).map(::workFromJson)

    /** A discovery summary that keeps only identity, title, and reported authors. */
    fun workFromJson(record: JSONObject): CatalogWork =
        CatalogWork(SOURCE_ID, requiredId(record), titleOf(record), authorsOf(record))

    /**
     * One normalized edition for a single record.
     *
     * `workId` mirrors the edition id because the representative shape is flat
     * (no work/edition grouping). Rights stay [CopyrightStatus.UNKNOWN] and no
     * file carries a location.
     */
    fun editionFromJson(record: JSONObject): CatalogEdition {
        val id = requiredId(record)
        val availability = availabilityFromJson(record)
        return CatalogEdition(
            sourceId = SOURCE_ID,
            id = id,
            workId = id,
            title = titleOf(record),
            authors = authorsOf(record),
            languages = languagesOf(record),
            identifiers = listOf(CatalogIdentifier(IdentifierScheme.OTHER, id)),
            publisher = stringOrNull(record, "publisher"),
            year = stringOrNull(record, "year"),
            // The representative shape documents no description field.
            description = null,
            // Cover resolution is excluded from this slice.
            coverId = null,
            files = availability.mediaType?.let { mediaType ->
                listOf(CatalogFile(mediaType, hash = availability.md5, locations = emptyList()))
            }.orEmpty(),
            copyright = CopyrightStatus.UNKNOWN,
            downloadCount = null,
            rightsJurisdiction = null,
        )
    }

    /**
     * Provider-declared format/availability for one record. This is a snapshot
     * of what the provider claims, not proof that a file exists or may be
     * acquired: [supportedByApp] is true only for an EPUB declaration, and
     * [declaredSize] is retained verbatim because the unit convention is
     * unverified.
     */
    fun availabilityFromJson(record: JSONObject): LibgenAvailability {
        val declaredExtension = stringOrNull(record, "extension")?.lowercase()
        val mediaType = declaredExtension?.let(EXTENSION_MEDIA_TYPES::get)
        return LibgenAvailability(
            declaredExtension = declaredExtension,
            mediaType = mediaType,
            supportedByApp = mediaType == CatalogFormats.EPUB,
            declaredSize = stringOrNull(record, "size"),
            md5 = stringOrNull(record, "md5")?.lowercase()?.takeIf(MD5_HEX::matches),
        )
    }

    private fun titleOf(record: JSONObject): String = stringOrNull(record, "title").orEmpty()

    /**
     * The provider reports a single author field. It is preserved as reported
     * (trimmed) rather than split on separators, whose meaning is unverified.
     */
    private fun authorsOf(record: JSONObject): List<CatalogAuthor> =
        stringOrNull(record, "author")?.let { listOf(CatalogAuthor(it)) }.orEmpty()

    /**
     * Only an ISO 639-1/BCP-47 code is normalized. Declared language *names*
     * (for example `English`) are treated as unknown instead of being guessed,
     * because the name-to-code convention is unverified.
     */
    private fun languagesOf(record: JSONObject): List<String> =
        stringOrNull(record, "language")
            ?.let { CatalogSearchNormalization.normalizeLanguage(it) }
            ?.let { listOf(it) }
            .orEmpty()

    /**
     * The required positive integral id as a canonical decimal string.
     *
     * Accepts a JSON string of ASCII digits or an integral JSON number. Any
     * other type, a non-integral/overflowing number, zero, or a negative value
     * throws [MalformedIdException].
     */
    private fun requiredId(record: JSONObject): String {
        val raw = record.opt("id") ?: throw MalformedIdException()
        if (raw === JSONObject.NULL) throw MalformedIdException()
        val id = when (raw) {
            is String -> raw.trim().takeIf(DIGITS::matches)?.toLongOrNull()
            is Number -> exactPositiveLong(raw)
            else -> null
        } ?: throw MalformedIdException()
        if (id <= 0L) throw MalformedIdException()
        return id.toString()
    }

    /**
     * The exact value of [number] when it is a positive integer within `Long`
     * range, otherwise null.
     *
     * org.json may hand back `Integer`, `Long`, `BigInteger`, `Double`, `Float`,
     * or `BigDecimal`. Converting through `Double` would silently round
     * identities above 2^53 (merging distinct records) and saturate values
     * above `Long.MAX_VALUE`, so the value is converted exactly and rejected
     * unless it is integral and in range. A `Double`/`Float` is also rejected
     * once it exceeds its own exact-integral bound (2^53 - 1 / 2^24 - 1):
     * beyond that its canonical decimal form is a renamed identity, not an
     * approximation to accept.
     */
    private fun exactPositiveLong(number: Number): Long? {
        if (number is Double || number is Float) {
            val value = number.toDouble()
            val largestExact = if (number is Float) LARGEST_EXACT_FLOAT else LARGEST_EXACT_DOUBLE
            if (!value.isFinite() || value <= 0.0 || value % 1.0 != 0.0 || value > largestExact) {
                return null
            }
            return value.toLong()
        }
        val exact: BigDecimal = runCatching {
            when (number) {
                is BigDecimal -> number
                is BigInteger -> BigDecimal(number)
                is Byte, is Short, is Int, is Long -> BigDecimal.valueOf(number.toLong())
                else -> BigDecimal(number.toString())
            }
        }.getOrNull() ?: return null
        if (exact.signum() <= 0) return null
        val integral = runCatching { exact.toBigIntegerExact() }.getOrNull() ?: return null
        return integral.takeIf { it.bitLength() < Long.SIZE_BITS }?.toLong()
    }

    /** Largest exactly representable integral magnitude of a `Double` (2^53 - 1). */
    private const val LARGEST_EXACT_DOUBLE: Double = 9007199254740991.0

    /** Largest exactly representable integral magnitude of a `Float` (2^24 - 1). */
    private const val LARGEST_EXACT_FLOAT: Double = 16777215.0

    /**
     * A trimmed string for [key], or null when the value is absent, JSON null,
     * blank, or not a string/number. A malformed optional value is treated as
     * absent rather than throwing, so one odd metadata field cannot fail the
     * whole record.
     */
    private fun stringOrNull(record: JSONObject, key: String): String? {
        val raw = record.opt(key) ?: return null
        if (raw === JSONObject.NULL) return null
        val text = when (raw) {
            is String -> raw
            is Number -> raw.toString()
            else -> return null
        }.trim()
        return text.ifBlank { null }
    }
}

/**
 * Provider-declared availability for one LibGen record. It has no URL,
 * filename, or location **field**: acquisition remains disabled until per-item
 * rights evidence and a verified resolver exist. `declaredSize` is untrusted
 * provider text and is never interpreted as a location.
 */
data class LibgenAvailability(
    /** Declared extension as reported (lowercased), or null when absent. */
    val declaredExtension: String?,
    /** Normalized media type for a recognized extension, or null when unrecognized. */
    val mediaType: String?,
    /** True only when the declared format is one the app can import (EPUB). */
    val supportedByApp: Boolean,
    /** Human-readable declared size retained verbatim; units are unverified. */
    val declaredSize: String?,
    /** Lowercase 32-hex MD5 when the declaration is well formed, else null. */
    val md5: String?,
)
