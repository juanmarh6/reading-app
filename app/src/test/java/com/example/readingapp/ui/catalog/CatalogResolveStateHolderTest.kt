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

class CatalogResolveStateHolderTest {
    private val sourceId = CatalogSourceId("test")

    private fun edition(title: String) = CatalogEdition(
        sourceId, title, title, title, emptyList(), emptyList(), emptyList(),
        null, null, null, null, emptyList(), CopyrightStatus.PUBLIC_DOMAIN, null,
    )

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Test fun resolveSuccessPopulatesEditionsAndClearsLoading() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Success(CatalogWorkDetail(work("a"), listOf(edition("a")))) }
        val holder = CatalogResolveStateHolder(repo, testScope(), sourceId)
        holder.resolve("a")
        assertFalse(holder.state.value.loading)
        assertEquals(listOf("a"), holder.state.value.editions.map { it.title })
        assertNull(holder.state.value.errorKind)
        assertEquals("a", holder.state.value.workId)
    }

    @Test fun resolveFailureClassifiesAndClearsLoading() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Failure(CatalogError.Http(404, 0)) }
        val holder = CatalogResolveStateHolder(repo, testScope(), sourceId)
        holder.resolve("a")
        assertEquals(CatalogErrorKind.HTTP, holder.state.value.errorKind)
        assertFalse(holder.state.value.loading)
        assertTrue(holder.state.value.editions.isEmpty())
    }

    @Test fun timeoutClassifiesAsTimeout() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Failure(CatalogError.Network("timeout", NetworkFailure.TIMEOUT)) }
        val holder = CatalogResolveStateHolder(repo, testScope(), sourceId)
        holder.resolve("a")
        assertEquals(CatalogErrorKind.TIMEOUT, holder.state.value.errorKind)
        assertFalse(holder.state.value.loading)
    }

    @Test fun newResolveSupersedesPendingOldCompletion() {
        val repo = FakeRepo()
        val gate = CompletableDeferred<CatalogResult<CatalogWorkDetail>>()
        repo.handler = { _, _ -> gate.await() }
        val holder = CatalogResolveStateHolder(repo, testScope(), sourceId)

        holder.resolve("a")
        val firstId = holder.state.value.requestId
        assertNotNull(firstId)
        assertTrue(holder.state.value.loading)

        repo.handler = { _, _ -> CatalogResult.Success(CatalogWorkDetail(work("b"), listOf(edition("b")))) }
        holder.resolve("b")
        assertEquals("b", holder.state.value.workId)
        assertEquals(listOf("b"), holder.state.value.editions.map { it.title })
        assertFalse(holder.state.value.loading)
        assertTrue(firstId != holder.state.value.requestId)

        gate.complete(CatalogResult.Success(CatalogWorkDetail(work("a"), listOf(edition("a")))))
        assertEquals(listOf("b"), holder.state.value.editions.map { it.title })
        assertFalse(holder.state.value.loading)
    }

    @Test fun emptyEditionsIsNotAnError() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Success(CatalogWorkDetail(work("a"), emptyList())) }
        val holder = CatalogResolveStateHolder(repo, testScope(), sourceId)
        holder.resolve("a")
        assertNull(holder.state.value.errorKind)
        assertTrue(holder.state.value.editions.isEmpty())
        assertFalse(holder.state.value.loading)
    }

    @Test fun errorThenRetryRecovers() {
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Failure(CatalogError.Parse("bad")) }
        val holder = CatalogResolveStateHolder(repo, testScope(), sourceId)
        holder.resolve("a")
        assertEquals(CatalogErrorKind.PARSE, holder.state.value.errorKind)

        repo.handler = { _, _ -> CatalogResult.Success(CatalogWorkDetail(work("a"), listOf(edition("a")))) }
        holder.retry()
        assertNull(holder.state.value.errorKind)
        assertEquals(listOf("a"), holder.state.value.editions.map { it.title })
        assertFalse(holder.state.value.loading)
    }

    @Test fun resolveLogsProviderAndRequestId() {
        val sink = RecordingSink()
        val repo = FakeRepo()
        repo.handler = { _, _ -> CatalogResult.Success(CatalogWorkDetail(work("a"), listOf(edition("a")))) }
        val holder = CatalogResolveStateHolder(repo, testScope(), sourceId, sink)
        holder.resolve("a")
        val joined = sink.events.joinToString("\n")
        assertTrue(joined.contains("phase=state_resolve"))
        assertTrue(joined.contains("requestId="))
        assertTrue(joined.contains("provider=test"))
        assertTrue(joined.contains("workId=a"))
        assertTrue(joined.contains("phase=state_done"))
        assertTrue(joined.contains("result=success"))
    }

    private fun work(title: String) = CatalogWork(sourceId, title, title, emptyList())

    private class RecordingSink : CatalogDebug.Sink {
        val events = mutableListOf<String>()
        override fun log(level: CatalogDebug.Level, event: String) { events += event }
    }

    private class FakeRepo : CatalogRepository {
        var handler: suspend (String, String?) -> CatalogResult<CatalogWorkDetail> =
            { _, _ -> CatalogResult.Success(CatalogWorkDetail(CatalogWork(CatalogSourceId("test"), "a", "a", emptyList()), emptyList())) }
        val requestIds = mutableListOf<String>()

        override suspend fun resolveWork(sourceId: CatalogSourceId, workId: String, requestId: String): CatalogResult<CatalogWorkDetail> {
            requestIds += requestId
            return handler(workId, requestId)
        }

        override suspend fun search(sourceId: CatalogSourceId, query: CatalogSearchQuery, page: CatalogPage?, requestId: String) =
            CatalogResult.Success(CatalogPageResult(emptyList(), null))

        override fun sources(): List<CatalogSource> = listOf(CatalogSource(CatalogSourceId("test"), "test"))
        override fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities? = CatalogCapabilities(resolve = true)
        override suspend fun acquire(sourceId: CatalogSourceId, location: CatalogLocation, onProgress: (Long, Long?) -> Unit) =
            CatalogResult.Success(AcquiredFile(File("x"), "epub", 0, null))
    }
}
