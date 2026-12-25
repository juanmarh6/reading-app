package com.example.readingapp.ui.catalog

import com.example.readingapp.data.catalog.AcquiredFile
import com.example.readingapp.data.catalog.CatalogCapabilities
import com.example.readingapp.data.catalog.CatalogDebug
import com.example.readingapp.data.catalog.CatalogEdition
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogErrorKind
import com.example.readingapp.data.catalog.CatalogLocation
import com.example.readingapp.data.catalog.CatalogPage
import com.example.readingapp.data.catalog.CatalogPageResult
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchCapabilities
import com.example.readingapp.data.catalog.CatalogSearchField
import com.example.readingapp.data.catalog.CatalogSearchQuery
import com.example.readingapp.data.catalog.CatalogSource
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWork
import com.example.readingapp.data.catalog.CatalogWorkDetail
import com.example.readingapp.data.catalog.CopyrightStatus
import com.example.readingapp.data.catalog.NetworkFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CatalogSearchStateHolderTest {
    private val sourceId = CatalogSourceId("test")

    private fun work(title: String) = CatalogWork(sourceId, title, title, emptyList())

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun titles(holder: CatalogSearchStateHolder) = holder.state.value.works.map { it.title }

    @Test fun submitReplacesPriorResults() {
        val repo = FakeRepo()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        holder.submit("a")
        assertEquals("a", holder.state.value.submittedQuery)
        assertEquals(listOf("a"), titles(holder))
        assertFalse(holder.state.value.loading)

        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("b")), null)) }
        holder.submit("b")
        assertEquals("b", holder.state.value.submittedQuery)
        assertEquals(listOf("b"), titles(holder))
        assertFalse(holder.state.value.loading)
    }

    @Test fun newSubmitSupersedesPendingOldCompletion() {
        val repo = FakeRepo()
        val gate = CompletableDeferred<CatalogResult<CatalogPageResult>>()
        repo.handler = { _, _ -> gate.await() }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        holder.submit("a")
        val firstId = holder.state.value.requestId
        assertNotNull(firstId)
        assertTrue(holder.state.value.loading)

        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("b")), null)) }
        holder.submit("b")
        val secondId = holder.state.value.requestId
        assertEquals("b", holder.state.value.submittedQuery)
        assertEquals(listOf("b"), titles(holder))
        assertFalse(holder.state.value.loading)
        assertNull(holder.state.value.errorKind)
        assertTrue(firstId != secondId)

        // The old completion must not overwrite the newer result.
        gate.complete(CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)))
        assertEquals(listOf("b"), titles(holder))
        assertEquals("b", holder.state.value.submittedQuery)
        assertFalse(holder.state.value.loading)
    }

    @Test fun clearCancelsPendingAndClearsResults() {
        val repo = FakeRepo()
        val gate = CompletableDeferred<CatalogResult<CatalogPageResult>>()
        repo.handler = { _, _ -> gate.await() }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        holder.submit("a")
        assertTrue(holder.state.value.loading)

        holder.clear()
        assertFalse(holder.state.value.loading)
        assertEquals("", holder.state.value.submittedQuery)
        assertTrue(titles(holder).isEmpty())
        assertNull(holder.state.value.errorKind)

        gate.complete(CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)))
        assertTrue(titles(holder).isEmpty())
        assertFalse(holder.state.value.loading)
    }

    @Test fun editingQueryToDifferentValueClearsResults() {
        val repo = FakeRepo()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        holder.submit("a")
        assertEquals(listOf("a"), titles(holder))

        holder.onQueryChanged("al")
        assertTrue(titles(holder).isEmpty())
        assertEquals("", holder.state.value.submittedQuery)
        assertNull(holder.state.value.errorKind)
    }

    @Test fun trailingWhitespaceDoesNotClearResults() {
        val repo = FakeRepo()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        holder.submit("a")
        holder.onQueryChanged("a ")
        assertEquals(listOf("a"), titles(holder))
    }

    @Test fun clearingQueryToBlankClearsResults() {
        val repo = FakeRepo()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        holder.submit("a")
        holder.onQueryChanged("")
        assertTrue(titles(holder).isEmpty())
        assertFalse(holder.state.value.loading)
    }

    @Test fun httpFailureClassifiesAndCompletesLoading() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Failure(CatalogError.Http(500, 0)) }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.submit("a")
        assertEquals(CatalogErrorKind.HTTP, holder.state.value.errorKind)
        assertFalse(holder.state.value.loading)
    }

    @Test fun timeoutClassifiesAsTimeout() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Failure(CatalogError.Network("timeout", NetworkFailure.TIMEOUT)) }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.submit("a")
        assertEquals(CatalogErrorKind.TIMEOUT, holder.state.value.errorKind)
        assertFalse(holder.state.value.loading)
    }

    @Test fun emptySuccessIsNotError() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(emptyList(), null)) }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.submit("a")
        assertNull(holder.state.value.errorKind)
        assertTrue(titles(holder).isEmpty())
        assertFalse(holder.state.value.loading)
        assertEquals("a", holder.state.value.submittedQuery)
    }

    @Test fun loadMoreAppendsResults() {
        val repo = FakeRepo()
        repo.handler = { _, page ->
            if (page == null) {
                CatalogResult.Success(CatalogPageResult(listOf(work("a")), CatalogPage("page-token-2")))
            } else {
                CatalogResult.Success(CatalogPageResult(listOf(work("b")), null))
            }
        }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.submit("a")
        assertEquals(listOf("a"), titles(holder))
        assertEquals("page-token-2", holder.state.value.nextPage?.token)

        holder.loadMore()
        assertEquals(listOf("a", "b"), titles(holder))
        assertNull(holder.state.value.nextPage)
        assertFalse(holder.state.value.loadingMore)
    }

    @Test fun consecutivePagesAppendAndAdvanceContinuation() {
        val repo = FakeRepo()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, page ->
            when (page) {
                null -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), CatalogPage("t2")))
                "t2" -> CatalogResult.Success(CatalogPageResult(listOf(work("b")), CatalogPage("t3")))
                "t3" -> CatalogResult.Success(CatalogPageResult(listOf(work("c")), null))
                else -> CatalogResult.Failure(CatalogError.UnresolvedPage(page!!))
            }
        }
        holder.submit("a")
        assertEquals(listOf("a"), titles(holder))
        assertEquals("t2", holder.state.value.nextPage?.token)

        holder.loadMore()
        assertEquals(listOf("a", "b"), titles(holder))
        assertEquals("t3", holder.state.value.nextPage?.token)

        holder.loadMore()
        assertEquals(listOf("a", "b", "c"), titles(holder))
        assertNull(holder.state.value.nextPage)
    }

    @Test fun overlappingIdentityDedupIsStableFirstWins() {
        val repo = FakeRepo()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, page ->
            if (page == null) {
                CatalogResult.Success(CatalogPageResult(listOf(work("a"), work("b")), CatalogPage("t2")))
            } else {
                CatalogResult.Success(CatalogPageResult(listOf(work("b"), work("c")), null))
            }
        }
        holder.submit("a")
        assertEquals(listOf("a", "b"), titles(holder))
        holder.loadMore()
        assertEquals(listOf("a", "b", "c"), titles(holder))
    }

    @Test fun equalIdsFromDifferentSourceIdsRemainDistinct() {
        val repo = FakeRepo()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        val other = CatalogSourceId("other")
        repo.handler = { _, page ->
            if (page == null) {
                CatalogResult.Success(CatalogPageResult(listOf(CatalogWork(sourceId, "1", "first", emptyList())), CatalogPage("t2")))
            } else {
                CatalogResult.Success(CatalogPageResult(listOf(CatalogWork(other, "1", "second", emptyList())), null))
            }
        }
        holder.submit("a")
        assertEquals(listOf("first"), titles(holder))
        holder.loadMore()
        // Same id "1" but a different source identity must remain distinct.
        assertEquals(listOf("first", "second"), titles(holder))
    }

    @Test fun pageOneWorksAndTokenSurvivePageTwoFailureAndRetryReusesFailedPage() {
        val repo = FakeRepo()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        var failLoadMore = true
        repo.handler = { _, page ->
            if (page == null) {
                CatalogResult.Success(CatalogPageResult(listOf(work("a")), CatalogPage("t2")))
            } else if (failLoadMore) {
                CatalogResult.Failure(CatalogError.Network("timeout", NetworkFailure.TIMEOUT))
            } else {
                CatalogResult.Success(CatalogPageResult(listOf(work("b")), null))
            }
        }
        holder.submit("a")
        assertEquals(listOf("a"), titles(holder))
        assertEquals("t2", holder.state.value.nextPage?.token)

        holder.loadMore()
        // Failure retains page-one works and the continuation token; marks an error.
        assertEquals(listOf("a"), titles(holder))
        assertEquals("t2", holder.state.value.nextPage?.token)
        assertEquals(CatalogErrorKind.TIMEOUT, holder.state.value.errorKind)

        failLoadMore = false
        holder.retry()
        assertEquals(listOf("a", "b"), titles(holder))
        assertNull(holder.state.value.nextPage)
        assertNull(holder.state.value.errorKind)
        // Retry must reuse the failed continuation (loadMore), never restart page one.
        assertEquals(listOf(null, "t2", "t2"), repo.pageTokens)
    }

    @Test fun loadMoreSupersededByNewSubmitDoesNotAppendStaleWorks() {
        val repo = FakeRepo()
        val gate = CompletableDeferred<CatalogResult<CatalogPageResult>>()
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, page ->
            if (page == null) CatalogResult.Success(CatalogPageResult(listOf(work("a")), CatalogPage("t2")))
            else gate.await()
        }
        holder.submit("a")
        assertEquals(listOf("a"), titles(holder))

        holder.loadMore()
        assertTrue(holder.state.value.loadingMore)

        repo.handler = { _, page ->
            if (page == null) CatalogResult.Success(CatalogPageResult(listOf(work("b")), null))
            else gate.await()
        }
        holder.submit("b")
        assertEquals(listOf("b"), titles(holder))
        assertFalse(holder.state.value.loadingMore)

        // A stale loadMore completion must not append or clear the newer state.
        gate.complete(CatalogResult.Success(CatalogPageResult(listOf(work("stale")), null)))
        assertEquals(listOf("b"), titles(holder))
        assertEquals("b", holder.state.value.submittedQuery)
    }

    @Test fun submitLogsSanitizedQueryAndCompletion() {
        val sink = RecordingSink()
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId, sink)
        holder.submit("ali\nce")
        val joined = sink.events.joinToString("\n")
        assertTrue(joined.contains("phase=state_submit"))
        assertTrue(joined.contains("requestId="))
        assertTrue(joined.contains("provider=test"))
        assertTrue(joined.contains("query=ali?ce"))
        assertFalse(joined.contains("ali\nce"))
        assertTrue(joined.contains("phase=state_done"))
        assertTrue(joined.contains("result=success"))
        assertTrue(joined.contains("kind=none"))
    }

    @Test fun errorThenRetryRecovers() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Failure(CatalogError.Network("timeout", NetworkFailure.TIMEOUT)) }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.submit("a")
        assertEquals(CatalogErrorKind.TIMEOUT, holder.state.value.errorKind)

        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        holder.retry()
        assertNull(holder.state.value.errorKind)
        assertEquals(listOf("a"), titles(holder))
        assertFalse(holder.state.value.loading)
    }

    @Test fun orderProvidersPlacesZLibraryFirstUnlessOutOfQuota() {
        val mixed = listOf(
            CatalogSourceId.INTERNET_ARCHIVE,
            CatalogSourceId.GUTENBERG,
            CatalogSourceId.LIBGEN,
            CatalogSourceId.ZLIBRARY,
            CatalogSourceId.STANDARD_EBOOKS,
        )

        assertEquals(
            listOf(
                CatalogSourceId.ZLIBRARY,
                CatalogSourceId.LIBGEN,
                CatalogSourceId.STANDARD_EBOOKS,
                CatalogSourceId.GUTENBERG,
                CatalogSourceId.INTERNET_ARCHIVE,
            ),
            orderProvidersForMultiSearch(mixed, zlibraryQuotaExhausted = false),
        )

        assertEquals(
            listOf(
                CatalogSourceId.LIBGEN,
                CatalogSourceId.STANDARD_EBOOKS,
                CatalogSourceId.GUTENBERG,
                CatalogSourceId.INTERNET_ARCHIVE,
                CatalogSourceId.ZLIBRARY,
            ),
            orderProvidersForMultiSearch(mixed, zlibraryQuotaExhausted = true),
        )
    }

    @Test fun multiProviderStreamsFastProviderImmediatelyWhileSlowLoads() {
        val zlibGate = CompletableDeferred<CatalogResult<CatalogPageResult>>()
        val libgenGate = CompletableDeferred<CatalogResult<CatalogPageResult>>()
        val repo = MultiFakeRepo(
            handlers = mapOf(
                CatalogSourceId.ZLIBRARY to { _, _ -> zlibGate.await() },
                CatalogSourceId.LIBGEN to { _, _ -> libgenGate.await() },
            ),
        )
        val holder = CatalogSearchStateHolder(
            repository = repo,
            scope = testScope(),
            sourceId = CatalogSourceId.ZLIBRARY,
            initialSearchAll = true,
            initialMultiSearchSources = listOf(CatalogSourceId.ZLIBRARY, CatalogSourceId.LIBGEN),
        )

        holder.submit("dune")
        assertTrue(holder.state.value.searchAllProviders)
        assertTrue(holder.state.value.loading)
        assertEquals(2, holder.state.value.providerSections.size)
        assertTrue(holder.state.value.providerSections.all { it.loading })

        // Z-Library finishes first while LibGen is still in flight.
        zlibGate.complete(
            CatalogResult.Success(
                CatalogPageResult(
                    works = listOf(CatalogWork(CatalogSourceId.ZLIBRARY, "z1", "Dune (Z-Lib)", emptyList())),
                    nextPage = CatalogPage("z-p2"),
                ),
            ),
        )
        val midState = holder.state.value
        assertTrue("top-level loading stays true until all providers finish", midState.loading)
        assertFalse(midState.providerSections[0].loading)
        assertEquals(listOf("Dune (Z-Lib)"), midState.providerSections[0].works.map { it.title })
        assertTrue(midState.providerSections[1].loading)

        // LibGen finishes next.
        libgenGate.complete(
            CatalogResult.Success(
                CatalogPageResult(
                    works = listOf(CatalogWork(CatalogSourceId.LIBGEN, "l1", "Dune (LibGen)", emptyList())),
                    nextPage = null,
                ),
            ),
        )
        val doneState = holder.state.value
        assertFalse(doneState.loading)
        assertFalse(doneState.providerSections[1].loading)
        assertEquals(listOf("Dune (LibGen)"), doneState.providerSections[1].works.map { it.title })
    }

    @Test fun multiProviderIsolatesFailureAndRetriesSingleProviderOnly() {
        var libgenAttempts = 0
        var zlibAttempts = 0
        val repo = MultiFakeRepo(
            handlers = mapOf(
                CatalogSourceId.ZLIBRARY to { _, _ ->
                    zlibAttempts++
                    CatalogResult.Success(
                        CatalogPageResult(listOf(CatalogWork(CatalogSourceId.ZLIBRARY, "z1", "Quijote", emptyList())), null),
                    )
                },
                CatalogSourceId.LIBGEN to { _, _ ->
                    libgenAttempts++
                    if (libgenAttempts == 1) {
                        CatalogResult.Failure(CatalogError.Network("timeout", NetworkFailure.TIMEOUT))
                    } else {
                        CatalogResult.Success(
                            CatalogPageResult(listOf(CatalogWork(CatalogSourceId.LIBGEN, "l1", "Quijote LG", emptyList())), null),
                        )
                    }
                },
            ),
        )
        val holder = CatalogSearchStateHolder(
            repository = repo,
            scope = testScope(),
            sourceId = CatalogSourceId.ZLIBRARY,
            initialSearchAll = true,
            initialMultiSearchSources = listOf(CatalogSourceId.ZLIBRARY, CatalogSourceId.LIBGEN),
        )

        holder.submit("quijote")
        assertEquals(1, zlibAttempts)
        assertEquals(1, libgenAttempts)
        assertEquals(listOf("Quijote"), holder.state.value.providerSections[0].works.map { it.title })
        assertEquals(CatalogErrorKind.TIMEOUT, holder.state.value.providerSections[1].errorKind)

        holder.retryProvider(CatalogSourceId.LIBGEN)
        assertEquals("healthy provider must not be re-fetched", 1, zlibAttempts)
        assertEquals(2, libgenAttempts)
        assertNull(holder.state.value.providerSections[1].errorKind)
        assertEquals(listOf("Quijote LG"), holder.state.value.providerSections[1].works.map { it.title })
    }

    @Test fun multiProviderDrillDownReusesCachedResultsAndQuotaReorderUpdatesSections() {
        var zlibHits = 0
        var libgenHits = 0
        val repo = MultiFakeRepo(
            handlers = mapOf(
                CatalogSourceId.ZLIBRARY to { _, _ ->
                    zlibHits++
                    CatalogResult.Success(
                        CatalogPageResult(
                            listOf(CatalogWork(CatalogSourceId.ZLIBRARY, "z1", "Z Book", emptyList())),
                            CatalogPage("z-next"),
                        ),
                    )
                },
                CatalogSourceId.LIBGEN to { _, _ ->
                    libgenHits++
                    CatalogResult.Success(
                        CatalogPageResult(
                            listOf(CatalogWork(CatalogSourceId.LIBGEN, "l1", "LG Book", emptyList())),
                            CatalogPage("lg-next"),
                        ),
                    )
                },
            ),
        )
        val holder = CatalogSearchStateHolder(
            repository = repo,
            scope = testScope(),
            sourceId = CatalogSourceId.ZLIBRARY,
            initialSearchAll = true,
            initialMultiSearchSources = listOf(CatalogSourceId.ZLIBRARY, CatalogSourceId.LIBGEN),
        )

        holder.submit("book")
        assertEquals(listOf(CatalogSourceId.ZLIBRARY, CatalogSourceId.LIBGEN), holder.state.value.providerSections.map { it.sourceId })

        // Quota exhausted -> updateMultiSearchSources reorders sections immediately with zero extra calls.
        holder.updateMultiSearchSources(listOf(CatalogSourceId.LIBGEN, CatalogSourceId.ZLIBRARY))
        assertEquals(listOf(CatalogSourceId.LIBGEN, CatalogSourceId.ZLIBRARY), holder.state.value.providerSections.map { it.sourceId })
        assertEquals(1, zlibHits)
        assertEquals(1, libgenHits)

        // Drilling down into LibGen reuses cached works + nextPage with zero extra calls.
        holder.selectSource(CatalogSourceId.LIBGEN)
        assertFalse(holder.state.value.searchAllProviders)
        assertEquals(CatalogSourceId.LIBGEN, holder.state.value.selectedSourceId)
        assertEquals(listOf("LG Book"), holder.state.value.works.map { it.title })
        assertEquals(CatalogPage("lg-next"), holder.state.value.nextPage)
        assertEquals("drill-down must reuse cached results", 1, libgenHits)
    }

    private class MultiFakeRepo(
        private val handlers: Map<CatalogSourceId, suspend (CatalogSearchQuery, String?) -> CatalogResult<CatalogPageResult>>,
        private val fieldsBySource: Map<CatalogSourceId, Set<CatalogSearchField>> = emptyMap(),
    ) : CatalogRepository {
        override fun sources(): List<CatalogSource> = handlers.keys.map { CatalogSource(it, it.value) }
        override fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities = CatalogCapabilities(
            search = true,
            searchFields = CatalogSearchCapabilities(fieldsBySource[sourceId] ?: setOf(CatalogSearchField.ALL, CatalogSearchField.TITLE)),
        )
        override suspend fun search(sourceId: CatalogSourceId, query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> =
            handlers[sourceId]?.invoke(query, page?.token)
                ?: CatalogResult.Failure(CatalogError.Unsupported("search", sourceId))
        override suspend fun resolveWork(sourceId: CatalogSourceId, workId: String, requestId: String) =
            CatalogResult.Success(CatalogWorkDetail(CatalogWork(sourceId, workId, workId, emptyList()), emptyList()))
        override suspend fun acquire(sourceId: CatalogSourceId, location: CatalogLocation, onProgress: (Long, Long?) -> Unit) =
            CatalogResult.Success(AcquiredFile(File("x"), "epub", 0, null))
    }

    private class RecordingSink : CatalogDebug.Sink {
        val events = mutableListOf<String>()
        override fun log(level: CatalogDebug.Level, event: String) { events += event }
    }

    private class FakeRepo : CatalogRepository {
        var handler: suspend (CatalogSearchQuery, String?) -> CatalogResult<CatalogPageResult> =
            { _, _ -> CatalogResult.Success(CatalogPageResult(emptyList(), null)) }
        val requestIds = mutableListOf<String>()
        val pageTokens = mutableListOf<String?>()

        override suspend fun search(sourceId: CatalogSourceId, query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> {
            requestIds += requestId
            pageTokens += page?.token
            return handler(query, page?.token)
        }

        override fun sources(): List<CatalogSource> = listOf(CatalogSource(CatalogSourceId("test"), "test"))
        override fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities =
            CatalogCapabilities(search = true, searchFields = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL)))
        override suspend fun resolveWork(sourceId: CatalogSourceId, workId: String, requestId: String) =
            CatalogResult.Success(CatalogWorkDetail(CatalogWork(sourceId, workId, workId, emptyList()), emptyList()))
        override suspend fun acquire(sourceId: CatalogSourceId, location: CatalogLocation, onProgress: (Long, Long?) -> Unit) =
            CatalogResult.Success(AcquiredFile(File("x"), "epub", 0, null))
    }
}
