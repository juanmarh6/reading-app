package com.example.readingapp.ui.catalog

import com.example.readingapp.data.catalog.CatalogDebug
import com.example.readingapp.data.catalog.CatalogEdition
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogErrorKind
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Immutable snapshot of the work-resolution (detail) state rendered by the detail screen. */
data class CatalogResolveUiState(
    val workId: String? = null,
    val editions: List<CatalogEdition> = emptyList(),
    val loading: Boolean = false,
    val errorKind: CatalogErrorKind? = null,
    val requestId: String? = null,
)

/**
 * Owns the single in-flight resolution job for a selected work. Mirroring
 * [CatalogSearchStateHolder], every resolve generates a fresh request id and
 * supersedes prior work, so a stale completion can never overwrite a newer
 * selection. Loading is cleared on every success, failure, and cancellation;
 * cancellation is never surfaced as an error.
 */
class CatalogResolveStateHolder(
    private val repository: CatalogRepository,
    private val scope: CoroutineScope,
    private val sourceId: CatalogSourceId,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
) {
    private val _state = MutableStateFlow(CatalogResolveUiState())
    val state: StateFlow<CatalogResolveUiState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var latestRequestId: String? = null

    fun resolve(workId: String) {
        val requestId = CatalogDebug.newRequestId()
        activeJob?.cancel()
        activeJob = null
        latestRequestId = requestId
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_resolve",
            "requestId" to requestId,
            "provider" to sourceId.value,
            "workId" to workId,
        ))
        _state.update {
            it.copy(
                workId = workId,
                editions = emptyList(),
                loading = true,
                errorKind = null,
                requestId = requestId,
            )
        }
        activeJob = scope.launch { runResolve(workId, requestId) }
    }

    fun retry() {
        _state.value.workId?.let(::resolve)
    }

    private fun isLatest(requestId: String): Boolean = requestId == latestRequestId

    private suspend fun runResolve(workId: String, requestId: String) {
        val started = System.nanoTime()
        try {
            val result = repository.resolveWork(sourceId, workId, requestId)
            if (!isLatest(requestId)) return
            when (result) {
                is CatalogResult.Success -> {
                    _state.update { it.copy(editions = result.value.editions) }
                    debug.log(CatalogDebug.Level.INFO, finishEvent(requestId, CatalogDebug.resultLabel(result), null, started))
                }
                is CatalogResult.Failure -> {
                    _state.update { it.copy(errorKind = result.error.kind()) }
                    debug.log(CatalogDebug.Level.WARN, finishEvent(requestId, CatalogDebug.resultLabel(result), result.error, started))
                }
            }
        } catch (c: CancellationException) {
            debug.log(CatalogDebug.Level.INFO, CatalogDebug.event("phase" to "state_cancel", "requestId" to requestId))
            throw c
        } catch (e: Exception) {
            if (isLatest(requestId)) {
                _state.update { it.copy(errorKind = CatalogErrorKind.UNKNOWN) }
                debug.log(CatalogDebug.Level.ERROR, CatalogDebug.event(
                    "phase" to "state_error", "requestId" to requestId,
                    "exception" to CatalogDebug.describeThrowable(e),
                    "stack" to CatalogDebug.stackTrace(e),
                ))
            }
        } finally {
            if (isLatest(requestId)) {
                _state.update { it.copy(loading = false) }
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
}
