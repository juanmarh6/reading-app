package com.example.readingapp.data.catalog

import java.io.File

/**
 * Boundary between the UI and external book catalogs. Screens depend only on
 * this interface; provider-specific adapters implement [CatalogAdapter] and are
 * wired through [DefaultCatalogRepository].
 *
 * The boundary separates four stages:
 *  - Discovery: [search] yields provider-neutral [CatalogWork] summaries.
 *  - Resolution: [resolveWork] turns a selected work into editions/files with
 *    opaque [CatalogLocation] references.
 *  - Acquisition: [acquire] downloads one provider-owned location to a temp file.
 *  - Import: owned by the caller (MainActivity/library); never part of these
 *    contracts, and no local storage is written here.
 */
interface CatalogRepository {
    fun sources(): List<CatalogSource>
    fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities?

    suspend fun search(sourceId: CatalogSourceId, query: CatalogSearchQuery, page: CatalogPage? = null, requestId: String): CatalogResult<CatalogPageResult>
    suspend fun resolveWork(sourceId: CatalogSourceId, workId: String, requestId: String): CatalogResult<CatalogWorkDetail>
    suspend fun acquire(sourceId: CatalogSourceId, location: CatalogLocation, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile>
    suspend fun fetchCover(sourceId: CatalogSourceId, coverId: String): ByteArray? = null
}

/** Provider-specific implementation seam. One adapter per source. */
interface CatalogAdapter {
    val source: CatalogSource
    val capabilities: CatalogCapabilities

    suspend fun search(query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult>
    suspend fun resolveWork(workId: String, requestId: String): CatalogResult<CatalogWorkDetail>
    suspend fun acquire(location: CatalogLocation, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile>
    suspend fun fetchCover(coverId: String): ByteArray? = null
}

/** Routes operations to the adapter owning each source and guards unsupported operations. */
class DefaultCatalogRepository(
    private val adapters: List<CatalogAdapter>,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
) : CatalogRepository {
    private val byId = adapters.associateBy { it.source.id }

    override fun sources(): List<CatalogSource> = adapters.map { it.source }

    override fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities? = byId[sourceId]?.capabilities

    override suspend fun search(sourceId: CatalogSourceId, query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> {
        val started = System.nanoTime()
        val adapter = byId[sourceId]
        if (adapter == null || !adapter.capabilities.search) {
            val error = CatalogError.Unsupported("search", sourceId)
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "repo_search_end", "requestId" to requestId, "provider" to sourceId.value,
                "result" to "failure", "error" to CatalogDebug.errorLabel(error),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ))
            return CatalogResult.Failure(error)
        }
        if (!adapter.capabilities.searchFields.supports(query.field)) {
            val error = CatalogError.UnsupportedField(query.field, sourceId)
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "repo_search_end", "requestId" to requestId, "provider" to sourceId.value,
                "field" to query.field.name, "result" to "failure", "error" to CatalogDebug.errorLabel(error),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ))
            return CatalogResult.Failure(error)
        }
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "repo_search_start", "requestId" to requestId, "provider" to sourceId.value,
            "page" to (page?.token ?: "none"),
        ))
        val result = adapter.search(query, page, requestId)
        val durationMs = (System.nanoTime() - started) / 1_000_000
        when (val r = result) {
            is CatalogResult.Success -> debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                "phase" to "repo_search_end", "requestId" to requestId, "provider" to sourceId.value,
                "result" to "success", "works" to r.value.works.size, "durationMs" to durationMs,
            ))
            is CatalogResult.Failure -> debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "repo_search_end", "requestId" to requestId, "provider" to sourceId.value,
                "result" to "failure", "error" to CatalogDebug.errorLabel(r.error), "durationMs" to durationMs,
            ))
        }
        return result
    }

    override suspend fun resolveWork(sourceId: CatalogSourceId, workId: String, requestId: String): CatalogResult<CatalogWorkDetail> {
        val started = System.nanoTime()
        val adapter = byId[sourceId]
        if (adapter == null || !adapter.capabilities.resolve) {
            val error = CatalogError.Unsupported("resolve", sourceId)
            debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "repo_resolve_end", "requestId" to requestId, "provider" to sourceId.value,
                "workId" to workId, "result" to "failure", "error" to CatalogDebug.errorLabel(error),
                "durationMs" to ((System.nanoTime() - started) / 1_000_000),
            ))
            return CatalogResult.Failure(error)
        }
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "repo_resolve_start", "requestId" to requestId, "provider" to sourceId.value,
            "workId" to workId,
        ))
        val result = adapter.resolveWork(workId, requestId)
        val durationMs = (System.nanoTime() - started) / 1_000_000
        when (val r = result) {
            is CatalogResult.Success -> debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                "phase" to "repo_resolve_end", "requestId" to requestId, "provider" to sourceId.value,
                "result" to "success", "editions" to r.value.editions.size, "durationMs" to durationMs,
            ))
            is CatalogResult.Failure -> debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
                "phase" to "repo_resolve_end", "requestId" to requestId, "provider" to sourceId.value,
                "result" to "failure", "error" to CatalogDebug.errorLabel(r.error), "durationMs" to durationMs,
            ))
        }
        return result
    }

    override suspend fun acquire(sourceId: CatalogSourceId, location: CatalogLocation, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile> {
        val adapter = byId[sourceId] ?: return CatalogResult.Failure(CatalogError.Unsupported("acquire", sourceId))
        if (!adapter.capabilities.acquire) return CatalogResult.Failure(CatalogError.Unsupported("acquire", sourceId))
        return adapter.acquire(location, onProgress)
    }

    override suspend fun fetchCover(sourceId: CatalogSourceId, coverId: String): ByteArray? =
        byId[sourceId]?.fetchCover(coverId)
}

/** Defaults for the shared transport; also used by adapters to bound their own reads. */
object CatalogLimits {
    const val MAX_JSON_BYTES = 1_000_000L
    const val MAX_EPUB_BYTES = 128L * 1024 * 1024
}
