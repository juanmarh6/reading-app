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
