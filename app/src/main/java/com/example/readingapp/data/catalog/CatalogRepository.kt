package com.example.readingapp.data.catalog

import java.io.File

/**
 * Boundary between the UI and external book catalogs. Screens depend only on
 * this interface; provider-specific adapters implement [CatalogAdapter] and are
 * wired through [DefaultCatalogRepository].
 */
interface CatalogRepository {
    fun sources(): List<CatalogSource>
    fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities?

    suspend fun search(sourceId: CatalogSourceId, query: String, page: CatalogPage? = null): CatalogResult<CatalogPageResult>
    suspend fun details(sourceId: CatalogSourceId, editionId: String): CatalogResult<CatalogEdition>
    suspend fun acquire(sourceId: CatalogSourceId, file: CatalogFile, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile>
}

/** Provider-specific implementation seam. One adapter per source. */
interface CatalogAdapter {
    val source: CatalogSource
    val capabilities: CatalogCapabilities

    suspend fun search(query: String, page: CatalogPage?): CatalogResult<CatalogPageResult>
    suspend fun details(editionId: String): CatalogResult<CatalogEdition>
    suspend fun acquire(file: CatalogFile, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile>
}

/** Routes operations to the adapter owning each source and guards unsupported operations. */
class DefaultCatalogRepository(private val adapters: List<CatalogAdapter>) : CatalogRepository {
    private val byId = adapters.associateBy { it.source.id }

    override fun sources(): List<CatalogSource> = adapters.map { it.source }

    override fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities? = byId[sourceId]?.capabilities

    override suspend fun search(sourceId: CatalogSourceId, query: String, page: CatalogPage?): CatalogResult<CatalogPageResult> {
        val adapter = byId[sourceId] ?: return CatalogResult.Failure(CatalogError.Unsupported("search", sourceId))
        if (!adapter.capabilities.search) return CatalogResult.Failure(CatalogError.Unsupported("search", sourceId))
        return adapter.search(query, page)
    }

    override suspend fun details(sourceId: CatalogSourceId, editionId: String): CatalogResult<CatalogEdition> {
        val adapter = byId[sourceId] ?: return CatalogResult.Failure(CatalogError.Unsupported("details", sourceId))
        if (!adapter.capabilities.details) return CatalogResult.Failure(CatalogError.Unsupported("details", sourceId))
        return adapter.details(editionId)
    }

    override suspend fun acquire(sourceId: CatalogSourceId, file: CatalogFile, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile> {
        val adapter = byId[sourceId] ?: return CatalogResult.Failure(CatalogError.Unsupported("acquire", sourceId))
        if (!adapter.capabilities.acquire) return CatalogResult.Failure(CatalogError.Unsupported("acquire", sourceId))
        return adapter.acquire(file, onProgress)
    }
}

/** Defaults for the shared transport; also used by adapters to bound their own reads. */
object CatalogLimits {
    const val MAX_JSON_BYTES = 1_000_000L
    const val MAX_EPUB_BYTES = 128L * 1024 * 1024
}
