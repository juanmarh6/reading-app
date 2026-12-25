package com.example.readingapp.ui.catalog

import com.example.readingapp.data.catalog.CatalogDebug
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogErrorKind
import com.example.readingapp.data.catalog.CatalogPage
import com.example.readingapp.data.catalog.CatalogPageResult
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchField
import com.example.readingapp.data.catalog.CatalogSearchFieldError
import com.example.readingapp.data.catalog.CatalogSearchNormalization
import com.example.readingapp.data.catalog.CatalogSearchQuery
import com.example.readingapp.data.catalog.CatalogSearchValidation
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

/**
 * Per-provider state slice rendered inside multi-provider ("Todos") search mode.
 * Each section resolves independently so fast providers render immediately while
 * slower or failing providers never block the rest of the screen.
 */
data class ProviderSearchSection(
    val sourceId: CatalogSourceId,
    val works: List<CatalogWork> = emptyList(),
    val nextPage: CatalogPage? = null,
    val loading: Boolean = false,
    val errorKind: CatalogErrorKind? = null,
    val unsupportedField: Boolean = false,
)

/**
 * Deterministic priority ordering for multi-provider search and provider chips:
 * Z-Library is always first unless its daily download quota is exhausted
 * (`downloadsRemaining == 0`), in which case it moves behind LibGen and the
 * open catalogs so immediately downloadable providers stay on top.
 */
fun orderProvidersForMultiSearch(
    sourceIds: List<CatalogSourceId>,
    zlibraryQuotaExhausted: Boolean,
): List<CatalogSourceId> {
    val distinct = sourceIds.distinct()
    fun priority(id: CatalogSourceId): Int = when (id) {
        CatalogSourceId.ZLIBRARY -> if (zlibraryQuotaExhausted) 50 else 0
        CatalogSourceId.LIBGEN -> 10
        CatalogSourceId.STANDARD_EBOOKS -> 20
        CatalogSourceId.GUTENBERG -> 30
        CatalogSourceId.INTERNET_ARCHIVE -> 40
        else -> 45
    }
    return distinct.sortedWith(compareBy<CatalogSourceId> { priority(it) }.thenBy { distinct.indexOf(it) })
}

/**
 * Immutable snapshot of the discovery search state rendered by [DiscoverScreen].
 *
 * [selectedField] is the criterion the user picked, [supportedFields] the fields
 * the selected provider (or union of ready providers in multi-search mode)
 * actually honors, and [activeQuery] the validated query that produced the
 * current results (null before a successful submission and after any criteria
 * change). [submittedQuery] keeps the user's display input verbatim while
 * [activeQuery] carries the canonical value sent to the provider.
 */
data class CatalogSearchUiState(
    val selectedSourceId: CatalogSourceId = CatalogSourceId.INTERNET_ARCHIVE,
    /** True when searching across all ready providers in parallel ("Todos" mode). */
    val searchAllProviders: Boolean = false,
    val providerSections: List<ProviderSearchSection> = emptyList(),
    val submittedQuery: String = "",
    val selectedField: CatalogSearchField = CatalogSearchField.ALL,
    val selectedLanguage: String? = null,
    val supportedFields: Set<CatalogSearchField> = emptySet(),
    val activeQuery: CatalogSearchQuery? = null,
    /** Typed error for the last rejected input; submission never happened. */
    val validationError: CatalogSearchFieldError? = null,
    /** Set when the selected field is not advertised by the provider (typed, visible, never a fallback). */
    val unsupportedField: CatalogSearchField? = null,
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
 * Owns in-flight search jobs for either one catalog source or all ready sources
 * in parallel ([CatalogSearchUiState.searchAllProviders]). Every submission
 * generates a fresh request id and cancels/supersedes prior work, so an old
 * completion can never overwrite a newer query or clear. [CatalogSearchUiState.loading]
 * is cleared on every success, failure, and cancellation; cancellation is never
 * surfaced as an error.
 *
 * Structured criteria (CSS-3): the field selector is driven by the provider's
 * declared capabilities, input is validated through [CatalogSearchNormalization]
 * before any request is issued, the validated [CatalogSearchQuery] is retained so
 * pagination/retry reuse the exact field and canonical value, and changing the
 * field cancels in-flight work and clears results, errors, and continuation
 * tokens. A field the provider does not honor is reported as
 * [CatalogSearchUiState.unsupportedField]; it is never rewritten to
 * [CatalogSearchField.ALL].
 */
class CatalogSearchStateHolder(
    private val repository: CatalogRepository,
    private val scope: CoroutineScope,
    sourceId: CatalogSourceId,
    private val debug: CatalogDebug.Sink = CatalogDebug.AndroidLogSink,
    initialLanguage: String? = null,
    initialSearchAll: Boolean = false,
    initialMultiSearchSources: List<CatalogSourceId> = emptyList(),
) {
    private var currentSourceId: CatalogSourceId = sourceId
    private var multiSearchSources: List<CatalogSourceId> = initialMultiSearchSources.distinct()
    private var supportedFields: Set<CatalogSearchField> =
        computeSupportedFields(initialSearchAll, sourceId, multiSearchSources)

    private val _state = MutableStateFlow(
        CatalogSearchUiState(
            selectedSourceId = sourceId,
            searchAllProviders = initialSearchAll,
            supportedFields = supportedFields,
            selectedLanguage = initialLanguage?.let(CatalogSearchNormalization::normalizeLanguage),
        ),
    )
    val state: StateFlow<CatalogSearchUiState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var latestRequestId: String? = null
    private val providerRetryJobs = HashMap<CatalogSourceId, Job>()

    private fun computeSupportedFields(
        searchAll: Boolean,
        singleSource: CatalogSourceId,
        multiSources: List<CatalogSourceId>,
    ): Set<CatalogSearchField> {
        if (!searchAll) {
            return repository.capabilities(singleSource)?.searchFields?.supportedFields ?: emptySet()
        }
        val targets = multiSources.ifEmpty { listOf(singleSource) }
        val union = LinkedHashSet<CatalogSearchField>()
        for (id in targets) {
            repository.capabilities(id)?.searchFields?.supportedFields?.let(union::addAll)
        }
        return union
    }

    /**
     * Updates the ordered list of ready providers used in multi-provider ("Todos")
     * mode. If multi-search results are already visible, reorders sections immediately
     * (e.g. when Z-Library's daily quota runs out after a download) without forcing
     * a redundant network reload.
     */
    fun updateMultiSearchSources(sourceIds: List<CatalogSourceId>) {
        val cleaned = sourceIds.distinct()
        if (cleaned == multiSearchSources) return
        multiSearchSources = cleaned
        val prev = _state.value
        if (!prev.searchAllProviders) return
        supportedFields = computeSupportedFields(true, currentSourceId, multiSearchSources)
        val existingById = prev.providerSections.associateBy { it.sourceId }
        val reorderedSections = if (prev.providerSections.isEmpty()) {
            emptyList()
        } else {
            val ordered = multiSearchSources.mapNotNull { existingById[it] }
            val extras = prev.providerSections.filter { sec -> multiSearchSources.none { it == sec.sourceId } }
            ordered + extras
        }
        _state.update {
            it.copy(
                supportedFields = supportedFields,
                providerSections = reorderedSections,
                unsupportedField = if (it.selectedField in supportedFields) null else it.selectedField,
            )
        }
    }

    /**
     * Switches to multi-provider ("Todos") search mode across [sourceIds].
     * If a valid search query is currently active, runs it in parallel across all
     * eligible providers right away.
     */
    fun selectAllSources(sourceIds: List<CatalogSourceId>, autoSearch: Boolean = true) {
        val cleaned = sourceIds.distinct()
        val prev = _state.value
        if (prev.searchAllProviders && cleaned == multiSearchSources) return
        val prior = prev.requestId
        cancelActive()
        multiSearchSources = cleaned
        supportedFields = computeSupportedFields(true, currentSourceId, multiSearchSources)
        val nextField = if (prev.selectedField in supportedFields) {
            prev.selectedField
        } else if (CatalogSearchField.ALL in supportedFields) {
            CatalogSearchField.ALL
        } else {
            prev.selectedField
        }
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_source_changed",
            "requestId" to (prior ?: "none"),
            "provider" to "all",
            "count" to multiSearchSources.size,
        ))
        val active = prev.activeQuery
        _state.update {
            it.copy(
                searchAllProviders = true,
                providerSections = emptyList(),
                selectedField = nextField,
                supportedFields = supportedFields,
                works = emptyList(),
                nextPage = null,
                loading = false,
                loadingMore = false,
                errorKind = null,
                pageError = false,
                validationError = null,
                unsupportedField = if (nextField in supportedFields) null else nextField,
                requestId = null,
            )
        }
        if (autoSearch && active != null && active.original.isNotBlank() && multiSearchSources.isNotEmpty()) {
            val revalidated = CatalogSearchNormalization.normalize(nextField, active.original, prev.selectedLanguage)
            if (revalidated is CatalogSearchValidation.Valid && revalidated.query.field in supportedFields) {
                startMultiSearch(revalidated.query)
            }
        }
    }

    /**
     * Switches to a single catalog provider, updating supported search criteria.
     * When drilling down from multi-provider ("Todos") mode into a provider whose
     * section already completed for the current query, reuses those results and
     * continuation token immediately without issuing a duplicate search request.
     */
    fun selectSource(newSourceId: CatalogSourceId, autoSearch: Boolean = true) {
        val prev = _state.value
        if (!prev.searchAllProviders && currentSourceId == newSourceId) return
        val prior = prev.requestId
        val cachedSection = if (prev.searchAllProviders) {
            prev.providerSections.firstOrNull { sec ->
                sec.sourceId == newSourceId && !sec.loading && sec.errorKind == null && !sec.unsupportedField
            }
        } else null
        cancelActive()
        currentSourceId = newSourceId
        supportedFields = computeSupportedFields(false, newSourceId, multiSearchSources)
        val nextField = if (prev.selectedField in supportedFields) {
            prev.selectedField
        } else if (CatalogSearchField.ALL in supportedFields) {
            CatalogSearchField.ALL
        } else {
            prev.selectedField
        }
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_source_changed",
            "requestId" to (prior ?: "none"),
            "provider" to newSourceId.value,
        ))
        val active = prev.activeQuery
        if (cachedSection != null && active != null && nextField == prev.selectedField && nextField in supportedFields) {
            _state.update {
                it.copy(
                    selectedSourceId = newSourceId,
                    searchAllProviders = false,
                    providerSections = emptyList(),
                    selectedField = nextField,
                    supportedFields = supportedFields,
                    submittedQuery = active.original,
                    activeQuery = active,
                    works = cachedSection.works,
                    nextPage = cachedSection.nextPage,
                    loading = false,
                    loadingMore = false,
                    errorKind = null,
                    pageError = false,
                    validationError = null,
                    unsupportedField = null,
                    requestId = null,
                )
            }
            return
        }
        _state.update {
            it.copy(
                selectedSourceId = newSourceId,
                searchAllProviders = false,
                providerSections = emptyList(),
                selectedField = nextField,
                supportedFields = supportedFields,
                works = emptyList(),
                nextPage = null,
                loading = false,
                loadingMore = false,
                errorKind = null,
                pageError = false,
                validationError = null,
                unsupportedField = if (nextField in supportedFields) null else nextField,
                requestId = null,
            )
        }
        if (autoSearch && active != null && active.original.isNotBlank()) {
            val revalidated = CatalogSearchNormalization.normalize(nextField, active.original, prev.selectedLanguage)
            if (revalidated is CatalogSearchValidation.Valid && revalidated.query.field in supportedFields) {
                startSearch(revalidated.query)
            }
        }
    }

    /**
     * Validates [rawQuery] for the selected field, then either reports a typed
     * validation error, reports an unsupported criterion, or starts the search.
     * Blank text criteria keep the historical clear behavior; a blank typed
     * criterion (ISBN/language/year) is a validation error, not a clear.
     */
    fun submit(rawQuery: String) {
        val display = rawQuery.trim()
        val current = _state.value
        val field = current.selectedField
        if (display.isBlank() && field.isTextLike()) { clear(); return }
        when (val validation = CatalogSearchNormalization.normalize(field, display, current.selectedLanguage)) {
            is CatalogSearchValidation.Invalid -> rejectInvalid(validation.error)
            is CatalogSearchValidation.Valid -> {
                val query = validation.query
                if (!supportedFields.contains(query.field)) {
                    rejectUnsupported(query.field)
                } else if (current.searchAllProviders && multiSearchSources.isNotEmpty()) {
                    startMultiSearch(query)
                } else {
                    startSearch(query)
                }
            }
        }
    }

    /**
     * Selects a criteria field. Results, errors, and the continuation token
     * belong to the previous criterion, so they are dropped and any in-flight
     * request is cancelled. A field the provider does not honor is still
     * recorded and surfaced as [CatalogSearchUiState.unsupportedField] rather
     * than silently mapped onto ALL; the selector disables it in the UI.
     */
    fun selectField(field: CatalogSearchField) {
        if (_state.value.selectedField == field) return
        val prior = _state.value.requestId
        cancelActive()
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_field_changed",
            "requestId" to (prior ?: "none"),
            "provider" to if (_state.value.searchAllProviders) "all" else currentSourceId.value,
            "field" to field.name,
        ))
        _state.update {
            it.copy(
                selectedField = field,
                submittedQuery = "",
                activeQuery = null,
                works = emptyList(),
                providerSections = emptyList(),
                nextPage = null,
                loading = false,
                loadingMore = false,
                errorKind = null,
                pageError = false,
                validationError = null,
                unsupportedField = if (field in supportedFields) null else field,
                requestId = null,
            )
        }
    }

    /** Switches to [field] and immediately submits [rawQuery]. */
    fun submitInField(field: CatalogSearchField, rawQuery: String) {
        selectField(field)
        submit(rawQuery)
    }

    /**
     * Updates the active language filter (`null` for all languages, or an ISO 639-1
     * code such as `"es"`). If a search is currently active, re-runs it immediately
     * with the new language filter.
     */
    fun selectLanguage(languageCode: String?) {
        val normalized = languageCode?.let(CatalogSearchNormalization::normalizeLanguage)
        val current = _state.value
        if (current.selectedLanguage == normalized) return
        val active = current.activeQuery
        if (active != null && supportedFields.contains(active.field)) {
            _state.update { it.copy(selectedLanguage = normalized) }
            val updatedQuery = active.copy(languageFilter = normalized)
            if (current.searchAllProviders && multiSearchSources.isNotEmpty()) {
                startMultiSearch(updatedQuery)
            } else {
                startSearch(updatedQuery)
            }
        } else {
            _state.update { it.copy(selectedLanguage = normalized) }
        }
    }

    /**
     * Retries the failed operation: in single-provider mode a page-continuation
     * failure re-requests the retained continuation while an initial failure
     * resubmits the query; in multi-provider mode retries failed provider sections.
     */
    fun retry() {
        val current = _state.value
        if (current.searchAllProviders) {
            val failedSources = current.providerSections.filter { it.errorKind != null }.map { it.sourceId }
            if (failedSources.isNotEmpty()) {
                failedSources.forEach(::retryProvider)
            } else {
                current.activeQuery?.let { query ->
                    if (supportedFields.contains(query.field) && multiSearchSources.isNotEmpty()) {
                        startMultiSearch(query)
                    }
                }
            }
            return
        }
        if (current.pageError) {
            loadMore()
            return
        }
        current.activeQuery?.let { query ->
            if (supportedFields.contains(query.field)) startSearch(query)
        }
    }

    /** Retries a single failed provider section in multi-provider mode without touching other sections. */
    fun retryProvider(sourceId: CatalogSourceId) {
        val current = _state.value
        if (!current.searchAllProviders) return
        val query = current.activeQuery ?: return
        val requestId = latestRequestId ?: return
        if (repository.capabilities(sourceId)?.searchFields?.supports(query.field) != true) return

        providerRetryJobs.remove(sourceId)?.cancel()
        updateSection(requestId, sourceId) {
            it.copy(loading = true, errorKind = null, unsupportedField = false)
        }
        providerRetryJobs[sourceId] = scope.launch {
            runProviderSearch(sourceId, query, requestId)
        }
    }

    fun clear() {
        val prior = _state.value.requestId
        cancelActive()
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event("phase" to "state_clear", "requestId" to (prior ?: "none")))
        _state.update {
            CatalogSearchUiState(
                selectedSourceId = it.selectedSourceId,
                searchAllProviders = it.searchAllProviders,
                selectedField = it.selectedField,
                selectedLanguage = it.selectedLanguage,
                supportedFields = supportedFields,
                // Clearing the text does not make an unhonored criterion supported.
                unsupportedField = it.selectedField.takeIf { field -> field !in supportedFields },
            )
        }
    }

    /**
     * Called on every field edit. When the visible text no longer matches the
     * query that produced the current results, the results and any in-flight
     * request are dropped so stale results never appear beneath a different (or
     * cleared) query. Editing also clears a stale validation error.
     */
    fun onQueryChanged(liveQuery: String) {
        val trimmed = liveQuery.trim()
        val current = _state.value
        val active = current.activeQuery
        val invalidated = active != null && trimmed != active.original.trim()
        if (invalidated) {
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
                    activeQuery = null,
                    works = emptyList(),
                    providerSections = emptyList(),
                    nextPage = null,
                    loading = false,
                    loadingMore = false,
                    errorKind = null,
                    pageError = false,
                    validationError = null,
                    requestId = null,
                )
            }
        } else if (current.validationError != null) {
            _state.update { it.copy(validationError = null) }
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.searchAllProviders) return
        val page = current.nextPage ?: return
        val query = current.activeQuery ?: return
        if (current.loading || current.loadingMore) return
        val requestId = CatalogDebug.newRequestId()
        activeJob?.cancel()
        activeJob = null
        latestRequestId = requestId
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_load_more",
            "requestId" to requestId,
            "provider" to currentSourceId.value,
            "field" to query.field.name,
            "page" to page.token,
        ))
        _state.update { it.copy(loadingMore = true, errorKind = null, pageError = false, requestId = requestId) }
        activeJob = scope.launch { runSearch(query, page, requestId) }
    }

    private fun rejectInvalid(error: CatalogSearchFieldError) {
        cancelActive()
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_invalid",
            "provider" to if (_state.value.searchAllProviders) "all" else currentSourceId.value,
            "field" to error.field.name,
            "reason" to error.reason,
        ))
        _state.update {
            it.copy(
                submittedQuery = "",
                activeQuery = null,
                works = emptyList(),
                providerSections = emptyList(),
                nextPage = null,
                loading = false,
                loadingMore = false,
                errorKind = null,
                pageError = false,
                validationError = error,
                unsupportedField = null,
                requestId = null,
            )
        }
    }

    private fun rejectUnsupported(field: CatalogSearchField) {
        cancelActive()
        debug.log(CatalogDebug.Level.WARN, CatalogDebug.event(
            "phase" to "state_unsupported_field",
            "provider" to if (_state.value.searchAllProviders) "all" else currentSourceId.value,
            "field" to field.name,
        ))
        _state.update {
            it.copy(
                submittedQuery = "",
                activeQuery = null,
                works = emptyList(),
                providerSections = emptyList(),
                nextPage = null,
                loading = false,
                loadingMore = false,
                errorKind = null,
                pageError = false,
                validationError = null,
                unsupportedField = field,
                requestId = null,
            )
        }
    }

    private fun startSearch(query: CatalogSearchQuery) {
        val requestId = CatalogDebug.newRequestId()
        cancelActive()
        latestRequestId = requestId
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_submit",
            "requestId" to requestId,
            "provider" to currentSourceId.value,
            "field" to query.field.name,
            "query" to CatalogDebug.sanitizeQuery(query.original),
        ))
        _state.update {
            it.copy(
                submittedQuery = query.original,
                selectedField = query.field,
                activeQuery = query,
                works = emptyList(),
                providerSections = emptyList(),
                nextPage = null,
                loading = true,
                loadingMore = false,
                errorKind = null,
                pageError = false,
                validationError = null,
                unsupportedField = null,
                requestId = requestId,
            )
        }
        activeJob = scope.launch { runSearch(query, null, requestId) }
    }

    private fun startMultiSearch(query: CatalogSearchQuery) {
        val targets = multiSearchSources.ifEmpty { listOf(currentSourceId) }
        val requestId = CatalogDebug.newRequestId()
        cancelActive()
        latestRequestId = requestId
        debug.log(CatalogDebug.Level.INFO, CatalogDebug.event(
            "phase" to "state_submit_multi",
            "requestId" to requestId,
            "providers" to targets.joinToString(",") { it.value },
            "field" to query.field.name,
            "query" to CatalogDebug.sanitizeQuery(query.original),
        ))

        val initialSections = targets.map { id ->
            val supportsField = repository.capabilities(id)?.searchFields?.supports(query.field) == true
            ProviderSearchSection(
                sourceId = id,
                loading = supportsField,
                unsupportedField = !supportsField,
            )
        }

        _state.update {
            it.copy(
                searchAllProviders = true,
                submittedQuery = query.original,
                selectedField = query.field,
                activeQuery = query,
                works = emptyList(),
                providerSections = initialSections,
                nextPage = null,
                loading = initialSections.any { sec -> sec.loading },
                loadingMore = false,
                errorKind = null,
                pageError = false,
                validationError = null,
                unsupportedField = null,
                requestId = requestId,
            )
        }

        val eligible = initialSections.filter { it.loading }.map { it.sourceId }
        if (eligible.isEmpty()) return

        activeJob = scope.launch {
            for (sourceId in eligible) {
                launch {
                    runProviderSearch(sourceId, query, requestId)
                }
            }
        }
    }

    private suspend fun runProviderSearch(
        sourceId: CatalogSourceId,
        query: CatalogSearchQuery,
        requestId: String,
    ) {
        val started = System.nanoTime()
        val providerRequestId = "$requestId:${sourceId.value}"
        try {
            val result = repository.search(sourceId, query, null, providerRequestId)
            if (!isLatest(requestId)) return
            when (result) {
                is CatalogResult.Success -> {
                    updateSection(requestId, sourceId) {
                        it.copy(
                            works = dedup(result.value.works),
                            nextPage = result.value.nextPage,
                            loading = false,
                            errorKind = null,
                        )
                    }
                    debug.log(CatalogDebug.Level.INFO, finishEvent(providerRequestId, CatalogDebug.resultLabel(result), null, started))
                }
                is CatalogResult.Failure -> {
                    updateSection(requestId, sourceId) {
                        it.copy(
                            loading = false,
                            errorKind = result.error.kind(),
                        )
                    }
                    debug.log(CatalogDebug.Level.WARN, finishEvent(providerRequestId, CatalogDebug.resultLabel(result), result.error, started))
                }
            }
        } catch (c: CancellationException) {
            debug.log(CatalogDebug.Level.INFO, CatalogDebug.event("phase" to "state_cancel", "requestId" to providerRequestId))
            throw c
        } catch (e: Exception) {
            if (isLatest(requestId)) {
                updateSection(requestId, sourceId) {
                    it.copy(loading = false, errorKind = CatalogErrorKind.UNKNOWN)
                }
                debug.log(CatalogDebug.Level.ERROR, CatalogDebug.event(
                    "phase" to "state_error", "requestId" to providerRequestId,
                    "exception" to CatalogDebug.describeThrowable(e),
                    "stack" to CatalogDebug.stackTrace(e),
                ))
            }
        }
    }

    private fun updateSection(
        requestId: String,
        sourceId: CatalogSourceId,
        transform: (ProviderSearchSection) -> ProviderSearchSection,
    ) {
        if (!isLatest(requestId)) return
        _state.update { current ->
            if (current.requestId != requestId) return@update current
            val updated = current.providerSections.map { sec ->
                if (sec.sourceId == sourceId) transform(sec) else sec
            }
            current.copy(
                providerSections = updated,
                loading = updated.any { it.loading },
            )
        }
    }

    private fun cancelActive() {
        activeJob?.cancel()
        activeJob = null
        providerRetryJobs.values.forEach { it.cancel() }
        providerRetryJobs.clear()
        latestRequestId = null
    }

    private fun isLatest(requestId: String): Boolean = requestId == latestRequestId

    private suspend fun runSearch(query: CatalogSearchQuery, page: CatalogPage?, requestId: String) {
        val started = System.nanoTime()
        try {
            val result = repository.search(currentSourceId, query, page, requestId)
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

/** True for the free-text criteria ([CatalogSearchField.ALL], TITLE, AUTHOR). */
private fun CatalogSearchField.isTextLike(): Boolean = when (this) {
    CatalogSearchField.ALL,
    CatalogSearchField.GENRE,
    CatalogSearchField.TITLE,
    CatalogSearchField.AUTHOR -> true
    CatalogSearchField.ISBN,
    CatalogSearchField.LANGUAGE,
    CatalogSearchField.YEAR -> false
}
