package com.example.readingapp.ui.catalog

import com.example.readingapp.Book
import com.example.readingapp.data.catalog.AcquiredFile
import com.example.readingapp.data.catalog.CatalogCapabilities
import com.example.readingapp.data.catalog.CatalogEdition
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogFormats
import com.example.readingapp.data.catalog.CatalogLocation
import com.example.readingapp.data.catalog.CatalogPage
import com.example.readingapp.data.catalog.CatalogPageResult
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchQuery
import com.example.readingapp.data.catalog.CatalogSource
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWorkDetail
import com.example.readingapp.data.catalog.CopyrightStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class CatalogDownloadManagerTest {

    private val sampleEdition = CatalogEdition(
        sourceId = CatalogSourceId.LIBGEN,
        id = "ed-1",
        workId = "work-1",
        title = "Don Quijote",
        authors = emptyList(),
        languages = listOf("es"),
        identifiers = emptyList(),
        publisher = null,
        year = "1605",
        description = null,
        coverId = null,
        files = emptyList(),
        copyright = CopyrightStatus.UNKNOWN,
        downloadCount = null,
    )

    private val sampleLocation = CatalogLocation("loc-1", displayLabel = "EPUB")

    @Test
    fun `deduplicates concurrent starts and completes download independently of caller lifecycle`() = runBlocking {
        val acquireCalls = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()
        val importedBook = Book("b1", "Don Quijote", "Cervantes", "/tmp/dq.epub", "epub")

        val repo = fakeRepository { onProgress ->
            acquireCalls.incrementAndGet()
            onProgress(50L, 100L)
            release.await()
            onProgress(100L, 100L)
            CatalogResult.Success(AcquiredFile(File("/tmp/dq.epub"), CatalogFormats.EPUB, 100L, null))
        }

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = CatalogDownloadManager(repo, managerScope) { _, _ -> importedBook }

            // Start twice while in flight; only one download should execute.
            manager.start(sampleEdition, sampleLocation)
            manager.start(sampleEdition, sampleLocation)

            awaitCondition { manager.taskFor(sampleEdition)?.progress == 0.5f }
            assertEquals(1, acquireCalls.get())
            assertEquals(CatalogDownloadStatus.DOWNLOADING, manager.taskFor(sampleEdition)?.status)

            // Simulate user navigating away while release completes in background.
            release.complete(Unit)
            awaitCondition { manager.taskFor(sampleEdition)?.status == CatalogDownloadStatus.COMPLETED }

            val finished = manager.taskFor(sampleEdition)
            assertNotNull(finished)
            assertEquals(importedBook, finished?.importedBook)
            assertEquals(1f, finished?.progress)
        } finally {
            managerScope.cancel()
        }
    }

    @Test
    fun `explicit cancel stops active download and clears task state`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val repo = fakeRepository { _ ->
            started.complete(Unit)
            delay(10_000)
            CatalogResult.Failure(CatalogError.Network("unreachable"))
        }

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = CatalogDownloadManager(repo, managerScope) { _, _ -> null }
            manager.start(sampleEdition, sampleLocation)
            started.await()
            assertEquals(CatalogDownloadStatus.DOWNLOADING, manager.taskFor(sampleEdition)?.status)

            manager.cancel(sampleEdition)
            awaitCondition { manager.taskFor(sampleEdition) == null }
            assertNull(manager.taskFor(sampleEdition))
        } finally {
            managerScope.cancel()
        }
    }

    @Test
    fun `failed download transitions to FAILED and can be retried`() = runBlocking {
        val attempts = AtomicInteger(0)
        val importedBook = Book("b2", "Don Quijote", "Cervantes", "/tmp/dq2.epub", "epub")
        val repo = fakeRepository { _ ->
            if (attempts.incrementAndGet() == 1) {
                CatalogResult.Failure(CatalogError.Network("timeout"))
            } else {
                CatalogResult.Success(AcquiredFile(File("/tmp/dq2.epub"), CatalogFormats.EPUB, 200L, null))
            }
        }

        val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = CatalogDownloadManager(repo, managerScope) { _, _ -> importedBook }
            manager.start(sampleEdition, sampleLocation)
            awaitCondition { manager.taskFor(sampleEdition)?.status == CatalogDownloadStatus.FAILED }
            assertEquals(CatalogDownloadPhase.FAILED, manager.taskFor(sampleEdition)?.phase)

            manager.retry(CatalogDownloadManager.editionKey(sampleEdition.sourceId, sampleEdition.workId, sampleEdition.id))
            awaitCondition { manager.taskFor(sampleEdition)?.status == CatalogDownloadStatus.COMPLETED }
            assertEquals(2, attempts.get())
            assertEquals(importedBook, manager.taskFor(sampleEdition)?.importedBook)
            assertEquals(CatalogDownloadPhase.COMPLETED, manager.taskFor(sampleEdition)?.phase)

            val key = CatalogDownloadManager.editionKey(sampleEdition.sourceId, sampleEdition.workId, sampleEdition.id)
            manager.dismissBanner(key)
            assertEquals(true, manager.taskFor(sampleEdition)?.bannerDismissed)

            manager.clearFinished()
            assertNull(manager.taskFor(sampleEdition))
        } finally {
            managerScope.cancel()
        }
    }

    @Test
    fun `formats bytes into human-readable B, KB and MB labels`() {
        assertEquals("512 B", CatalogDownloadManager.formatBytes(512L))
        assertEquals("10 KB", CatalogDownloadManager.formatBytes(10 * 1024L))
        val mbLabel = CatalogDownloadManager.formatBytes(2L * 1024L * 1024L + 512L * 1024L)
        assert(mbLabel.endsWith("MB") && mbLabel.startsWith("2")) { "Unexpected MB format: $mbLabel" }
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(15)
        }
        assert(predicate()) { "Condition not satisfied within ${timeoutMs}ms" }
    }

    private fun fakeRepository(
        acquireBlock: suspend ((Long, Long?) -> Unit) -> CatalogResult<AcquiredFile>,
    ): CatalogRepository = object : CatalogRepository {
        override fun sources(): List<CatalogSource> = listOf(CatalogSource(CatalogSourceId.LIBGEN, "LibGen"))
        override fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities = CatalogCapabilities(acquire = true)
        override suspend fun search(sourceId: CatalogSourceId, query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> =
            CatalogResult.Success(CatalogPageResult(emptyList(), null))
        override suspend fun resolveWork(sourceId: CatalogSourceId, workId: String, requestId: String): CatalogResult<CatalogWorkDetail> =
            CatalogResult.Failure(CatalogError.Unsupported("resolve", sourceId))
        override suspend fun acquire(sourceId: CatalogSourceId, location: CatalogLocation, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile> =
            acquireBlock(onProgress)
    }
}
