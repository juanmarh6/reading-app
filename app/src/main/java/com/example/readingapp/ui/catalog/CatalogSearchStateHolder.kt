package com.example.readingapp.ui.catalog

import com.example.readingapp.data.catalog.CatalogDebug
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogErrorKind
import com.example.readingapp.data.catalog.CatalogPage
import com.example.readingapp.data.catalog.CatalogPageResult
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchField
import com.example.readingapp.data.catalog.CatalogSearchNormalization
import com.example.readingapp.data.catalog.CatalogSearchQuery
import com.example.readingapp.data.catalog.CatalogSearchValue
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWork
import com.example.readingapp.data.catalog.kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Immutable snapshot of the discovery search state rendered by [DiscoverScreen]. */
data class CatalogSearchUiState(
    val submittedQuery: String = "",
    val works: List<CatalogWork> = emptyList(),
    val nextPage: CatalogPage? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val errorKind: CatalogErrorKind? = null,
    /** True when the current error is a page-continuation failure (first-page works are still visible). */
    val pageError: Boolean = false,
    val requestId: String? = null,
)

/**
 * Owns the single in-flight search job for one catalog source. Every submission
 * generates a fresh request id and cancels/supersedes prior work, so an old
 * completion can never overwrite a newer query or clear. [CatalogSearchUiState.loading]
 * is cleared on every success, failure, and cancellation; cancellation is never
 * surfaced as an error.
 */
class CatalogSearchStateHolder(
    private val repository: CatalogRepository,
    private val scope: CoroutineScope,
    private val sourceId: CatalogSourceId,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
) {
    private val _state = MutableStateFlow(CatalogSearchUiState())
    val state: StateFlow<CatalogSearchUiState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var latestRequestId: String? = null

    fun submit(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isBlank()) { clear(); return }
        val requestId = CatalogDebug.newRequestId()
        activeJob?.cancel()
        activeJob = null
        latestRequestId = requestId
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_submit",
            "requestId" to requestId,
            "provider" to sourceId.value,
            "query" to CatalogDebug.sanitizeQuery(query),
        ))
        _state.update {
            it.copy(
                submittedQuery = query,
                works = emptyList(),
                nextPage = null,
                loading = true,
                loadingMore = false,
                errorKind = null,
                pageError = false,
                requestId = requestId,
            )
        }
        activeJob = scope.launch { runSearch(query, null, requestId) }
    }

    /**
     * Retries the failed operation: a page-continuation failure re-requests the
     * retained continuation (never page one), while an ordinary initial-search
     * failure restarts page one.
     */
    fun retry() {
        if (_state.value.pageError) loadMore() else submit(_state.value.submittedQuery)
    }

    fun clear() {
        val prior = _state.value.requestId
        cancelActive()
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event("phase" to "state_clear", "requestId" to (prior ?: "none")))
        _state.update { CatalogSearchUiState() }
    }

    /**
     * Called on every field edit. When the visible text no longer matches the
     * query that produced the current results, the results and any in-flight
     * request are dropped so stale results never appear beneath a different (or
     * cleared) query.
     */
    fun onQueryChanged(liveQuery: String) {
        val trimmed = liveQuery.trim()
        val current = _state.value
        if (current.submittedQuery.isNotBlank() && trimmed != current.submittedQuery) {
            val prior = current.requestId
            cancelActive()
            debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
                "phase" to "state_superseded",
                "requestId" to (prior ?: "none"),
                "query" to CatalogDebug.sanitizeQuery(trimmed),
            ))
            _state.update {
                it.copy(
                    submittedQuery = "",
                    works = emptyList(),
                    nextPage = null,
                    loading = false,
                    loadingMore = false,
                    errorKind = null,
                    pageError = false,
                    requestId = null,
                )
            }
        }
    }

    fun loadMore() {
        val current = _state.value
        val page = current.nextPage ?: return
        if (current.loading || current.loadingMore) return
        val requestId = CatalogDebug.newRequestId()
        activeJob?.cancel()
        activeJob = null
        latestRequestId = requestId
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_load_more",
            "requestId" to requestId,
            "provider" to sourceId.value,
            "page" to page.token,
        ))
        _state.update { it.copy(loadingMore = true, errorKind = null, pageError = false, requestId = requestId) }
        activeJob = scope.launch { runSearch(current.submittedQuery, page, requestId) }
    }

    private fun cancelActive() {
        activeJob?.cancel()
        activeJob = null
        latestRequestId = null
    }

    private fun isLatest(requestId: String): Boolean = requestId == latestRequestId

    private suspend fun runSearch(query: String, page: CatalogPage?, requestId: String) {
        val started = System.nanoTime()
        try {
            // CSS-2 boundary adaptation: the free-text submit path is the ALL field
            // for now. The query is built through the normalized model so its value
            // is canonical; CSS-3 adds field selection and validation.
            val searchQuery = CatalogSearchQuery(
                CatalogSearchField.ALL,
                query,
                CatalogSearchValue.Text(CatalogSearchNormalization.normalizeText(query)),
            )
            val result = repository.search(sourceId, searchQuery, page, requestId)
            if (!isLatest(requestId)) return
            when (result) {
                is CatalogResult.Success -> {
                    _state.update {
                        val merged = if (page == null) dedup(result.value.works) else appendDistinct(it.works, result.value.works)
                        it.copy(works = merged, nextPage = result.value.nextPage, pageError = false)
                    }
                    debug.log(CatalogDebug.Level.INFO, finishEvent(requestId, CatalogDebug.resultLabel(result), null, started))
                }
                is CatalogResult.Failure -> {
                    _state.update { it.copy(errorKind = result.error.kind(), pageError = page != null) }
                    debug.log(CatalogDebug.Level.WARN, finishEvent(requestId, CatalogDebug.resultLabel(result), result.error, started))
                }
            }
        } catch (c: CancellationException) {
            debug.log(CatalogDebug.Level.INFO, CatalogDebug.event("phase" to "state_cancel", "requestId" to requestId))
            throw c
        } catch (e: Exception) {
            if (isLatest(requestId)) {
                _state.update { it.copy(errorKind = CatalogErrorKind.UNKNOWN, pageError = page != null) }
                debug.log(CatalogDebug.Level.ERROR, CatalogDebug.event(
                    "phase" to "state_error", "requestId" to requestId,
                    "exception" to CatalogDebug.describeThrowable(e),
                    "stack" to CatalogDebug.stackTrace(e),
                ))
            }
        } finally {
            if (isLatest(requestId)) {
                _state.update { it.copy(loading = false, loadingMore = false) }
            }
        }
    }

    private fun finishEvent(requestId: String, result: String, error: CatalogError?, started: Long): String =
        CatalogDebug.event(
            "phase" to "state_done",
            "requestId" to requestId,
            "result" to result,
            "kind" to (error?.kind()?.name ?: "none"),
            "durationMs" to ((System.nanoTime() - started) / 1_000_000),
        )

    /** Stable first-seen dedup by normalized identity, preserving original order. */
    private fun dedup(works: List<CatalogWork>): List<CatalogWork> {
        val seen = HashSet<String>()
        return works.filter { seen.add(it.identityKey) }
    }

    /** Appends only works whose identity is not already present, preserving order. */
    private fun appendDistinct(existing: List<CatalogWork>, incoming: List<CatalogWork>): List<CatalogWork> {
        val seen = HashSet(existing.map { it.identityKey })
        return existing + incoming.filter { seen.add(it.identityKey) }
    }
}
