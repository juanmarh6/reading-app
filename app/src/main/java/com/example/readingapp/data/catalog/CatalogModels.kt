package com.example.readingapp.data.catalog

import java.io.File

/**
 * Normalized, provider-agnostic catalog models.
 *
 * These models never carry vendor-specific JSON or URL rules. Provider adapters
 * (see [GutendexCatalog]) translate their own wire format into these types and
 * advertise what they can do via [CatalogCapabilities]. The UI depends only on
 * [CatalogRepository] and these models, so a second provider can be added
 * without touching screens.
 *
 * Stage separation (provider-neutral, no local storage in any contract):
 *  - Discovery: [search] yields [CatalogWork] summaries — no files, no URLs.
 *  - Resolution: [CatalogRepository.resolveWork] turns a selected work into one
 *    or more [CatalogEdition]s, each carrying [CatalogFile]s that expose only
 *    opaque [CatalogLocation] references.
 *  - Acquisition: [CatalogRepository.acquire] downloads one provider-owned
 *    [CatalogLocation] into an [AcquiredFile] temp artifact.
 *  - Import: the caller-owned library import stage consumes [AcquiredFile];
 *    the catalog layer never writes to local storage itself.
 */

/** Stable identifier for an external catalog source. */
data class CatalogSourceId(val value: String) {
    companion object {
        val INTERNET_ARCHIVE = CatalogSourceId("internet_archive")
        val GUTENBERG = CatalogSourceId("gutenberg")
        val STANDARD_EBOOKS = CatalogSourceId("standard_ebooks")
        val LIBGEN = CatalogSourceId("libgen")
        val ZLIBRARY = CatalogSourceId("zlibrary")
    }
}

/** User-facing identity of a catalog source; shown generically, never parsed by the UI. */
data class CatalogSource(val id: CatalogSourceId, val displayName: String)

/** Media types the app understands well enough to acquire and import. */
object CatalogFormats {
    const val EPUB = "application/epub+zip"
    const val PDF = "application/pdf"
    val SUPPORTED_APP_FORMATS: Set<String> = setOf(EPUB, PDF)
}

/**
 * Optional behaviors a provider advertises. Unsupported operations fail as
 * typed outcomes rather than being assumed or silently skipped.
 *
 *  - [search]   discovery: search yields provider-neutral work summaries.
 *  - [resolve]  resolution: resolve a selected work into editions/files.
 *  - [acquire]  acquisition: download one provider-owned location to a temp file.
 */
data class CatalogCapabilities(
    val search: Boolean = false,
    val resolve: Boolean = false,
    val acquire: Boolean = false,
    val supportedFormats: Set<String> = emptySet(),
    /**
     * The search fields this provider actually honors, independent of the
     * boolean [search] operation support. Defaults to no fields: a provider that
     * does not explicitly list fields supports none, so a structured search for
     * any field is reported as an unsupported-field outcome rather than silently
     * mapped to combined semantics.
     */
    val searchFields: CatalogSearchCapabilities = CatalogSearchCapabilities.NONE,
)

/** Normalized author. Gutendex supplies a name plus optional birth/death years and no author id. */
data class CatalogAuthor(val name: String, val birthYear: Int? = null, val deathYear: Int? = null)

enum class IdentifierScheme { ISBN, ISBN_10, ISBN_13, GUTENBERG_ID, OTHER }

data class CatalogIdentifier(val scheme: IdentifierScheme, val value: String)

/**
 * An opaque, provider-owned location a file can be acquired from. The [id] is
 * resolved only by the adapter that produced it; the UI may show [displayLabel]
 * (or the file's normalized media type) but must never inspect or manufacture a
 * URL from it. Richer providers can report several locations per file (mirrors,
 * multiple origins); the UI picks one and hands it back to [CatalogRepository.acquire].
 */
data class CatalogLocation(
    val id: String,
    val displayLabel: String? = null,
    val sizeBytes: Long? = null,
    val hash: String? = null,
)

/**
 * A downloadable file the provider reports. It carries only normalized media
 * type and opaque [locations]; the final download URL is resolved by the owning
 * adapter during acquisition, so no UI/domain model ever holds a raw URL.
 * [sizeBytes] and [hash] are absent when unreported.
 */
data class CatalogFile(
    val mediaType: String,
    val sizeBytes: Long? = null,
    val hash: String? = null,
    val locations: List<CatalogLocation> = emptyList(),
)

/**
 * Whether a work is in the public domain, copyrighted, or the provider does not
 * report it. Public-domain evidence can be scoped to a single jurisdiction (for
 * example Project Gutenberg's `copyright=false`, which is a US determination),
 * so [CatalogEdition.rightsJurisdiction] carries that scope rather than claiming
 * worldwide clearance.
 */
enum class CopyrightStatus { UNKNOWN, PUBLIC_DOMAIN, COPYRIGHTED }

/**
 * Work-level identity. Gutendex collapses work and edition into a single record,
 * so its [id] mirrors the edition id; other providers may group editions under a
 * distinct work. Modeled explicitly so the distinction survives provider changes.
 */
data class CatalogWork(
    val sourceId: CatalogSourceId,
    val id: String,
    val title: String,
    val authors: List<CatalogAuthor>,
    val formatLabel: String? = null,
    val year: String? = null,
    val language: String? = null,
    val sizeLabel: String? = null,
    val coverId: String? = null,
) {
    /**
     * Stable identity key for dedup and list row keys: `(sourceId, id)`. Title
     * and author are never part of identity, and the same [id] from two
     * different sources remains distinct.
     */
    val identityKey: String get() = "${sourceId.value}\u0000$id"
}

/**
 * A provider edition. Missing metadata is preserved as empty/null rather than
 * fabricated; the UI decides how to render absence.
 */
data class CatalogEdition(
    val sourceId: CatalogSourceId,
    val id: String,
    val workId: String,
    val title: String,
    val authors: List<CatalogAuthor>,
    val languages: List<String>,
    val identifiers: List<CatalogIdentifier>,
    val publisher: String?,
    val year: String?,
    val description: String?,
    /**
     * Opaque, provider-owned cover reference. The owning adapter resolves this
     * id back to an actual cover resource privately; the UI must never inspect
     * or manufacture a URL from it. Null when the provider reports no cover.
     */
    val coverId: String?,
    val files: List<CatalogFile>,
    val copyright: CopyrightStatus,
    val downloadCount: Int?,
    /** Jurisdiction the public-domain evidence is scoped to (e.g. "US"); null when worldwide or unreported. */
    val rightsJurisdiction: String? = null,
) {
    /** The work-level view of this edition. */
    fun toWork(): CatalogWork = CatalogWork(sourceId, workId, title, authors, coverId = coverId)

    /** Files the app is allowed and able to import (public-domain EPUBs only). */
    fun importableFiles(): List<CatalogFile> =
        if (copyright != CopyrightStatus.PUBLIC_DOMAIN) emptyList()
        else files.filter { it.mediaType == CatalogFormats.EPUB }

    /** Opaque locations the app may acquire (public-domain EPUBs only). */
    fun importableLocations(): List<CatalogLocation> = importableFiles().flatMap { it.locations }

    /**
     * Files the app can acquire and import, supporting both EPUB and PDF.
     * Public-domain editions are eligible directly; editions without verified
     * public-domain status require explicit [userOwnershipAttested] confirmation.
     */
    fun acquirableFiles(userOwnershipAttested: Boolean = false): List<CatalogFile> =
        if (copyright != CopyrightStatus.PUBLIC_DOMAIN && !userOwnershipAttested) emptyList()
        else files.filter { it.mediaType in CatalogFormats.SUPPORTED_APP_FORMATS && it.locations.isNotEmpty() }

    /** Opaque locations eligible for acquisition under [acquirableFiles]. */
    fun acquirableLocations(userOwnershipAttested: Boolean = false): List<CatalogLocation> =
        acquirableFiles(userOwnershipAttested).flatMap { it.locations }

    /** True when public-domain evidence is limited to a specific jurisdiction rather than worldwide. */
    val rightsAreJurisdictionLimited: Boolean
        get() = copyright == CopyrightStatus.PUBLIC_DOMAIN && !rightsJurisdiction.isNullOrBlank()
}

/** The resolution of a selected work into its editions. Richer providers return many; Gutendex returns one. */
data class CatalogWorkDetail(val work: CatalogWork, val editions: List<CatalogEdition>)

/**
 * Opaque continuation for a page of search results. [token] is a provider-owned
 * reference that the owning adapter resolves back to its next-page URL on the
 * following search; it is never a URL and the UI must not inspect or manufacture
 * one.
 */
data class CatalogPage(val token: String)

/** A page of discovery results: provider-neutral work summaries plus an optional continuation. */
data class CatalogPageResult(val works: List<CatalogWork>, val nextPage: CatalogPage?)

/** A file acquired from a provider and ready for the normal import pipeline. */
data class AcquiredFile(val file: File, val mediaType: String, val bytes: Long, val hash: String?)
