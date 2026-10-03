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
 */

/** Stable identifier for an external catalog source. */
data class CatalogSourceId(val value: String) {
    companion object {
        val GUTENDEX = CatalogSourceId("gutendex")
    }
}

/** User-facing identity of a catalog source; shown generically, never parsed by the UI. */
data class CatalogSource(val id: CatalogSourceId, val displayName: String)

/** Media types the app understands well enough to acquire and import. */
object CatalogFormats {
    const val EPUB = "application/epub+zip"
}

/** Optional behaviors a provider advertises. Unsupported operations fail as typed outcomes. */
data class CatalogCapabilities(
    val search: Boolean = false,
    val details: Boolean = false,
    val covers: Boolean = false,
    val editions: Boolean = false,
    val files: Boolean = false,
    val acquire: Boolean = false,
    val supportedFormats: Set<String> = emptySet(),
)

/** Normalized author. Gutendex supplies a name plus optional birth/death years and no author id. */
data class CatalogAuthor(val name: String, val birthYear: Int? = null, val deathYear: Int? = null)

enum class IdentifierScheme { ISBN, ISBN_10, ISBN_13, GUTENBERG_ID, OTHER }

data class CatalogIdentifier(val scheme: IdentifierScheme, val value: String)

/** A downloadable file the provider reports. [sizeBytes] and [hash] are absent when unreported. */
data class CatalogFile(
    val mediaType: String,
    val url: String,
    val sizeBytes: Long? = null,
    val hash: String? = null,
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
)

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
    val coverUrl: String?,
    val files: List<CatalogFile>,
    val copyright: CopyrightStatus,
    val downloadCount: Int?,
    /** Jurisdiction the public-domain evidence is scoped to (e.g. "US"); null when worldwide or unreported. */
    val rightsJurisdiction: String? = null,
) {
    /** The work-level view of this edition. */
    fun toWork(): CatalogWork = CatalogWork(sourceId, workId, title, authors)

    /** Files the app is allowed and able to import (public-domain EPUBs only). */
    fun importableFiles(): List<CatalogFile> =
        if (copyright != CopyrightStatus.PUBLIC_DOMAIN) emptyList()
        else files.filter { it.mediaType == CatalogFormats.EPUB }

    /** True when public-domain evidence is limited to a specific jurisdiction rather than worldwide. */
    val rightsAreJurisdictionLimited: Boolean
        get() = copyright == CopyrightStatus.PUBLIC_DOMAIN && !rightsJurisdiction.isNullOrBlank()
}

/** Opaque continuation for a page of search results (a provider continuation URL). */
data class CatalogPage(val token: String)

data class CatalogPageResult(val editions: List<CatalogEdition>, val nextPage: CatalogPage?)

/** A file acquired from a provider and ready for the normal import pipeline. */
data class AcquiredFile(val file: File, val mediaType: String, val bytes: Long, val hash: String?)
