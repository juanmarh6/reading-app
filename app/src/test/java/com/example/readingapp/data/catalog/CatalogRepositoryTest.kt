package com.example.readingapp.data.catalog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CatalogRepositoryTest {
    private val noCapabilities = FakeAdapter("nosearch", CatalogCapabilities())
    private val repo = DefaultCatalogRepository(listOf(noCapabilities))

    private fun allQuery(text: String) = CatalogSearchQuery(CatalogSearchField.ALL, text, CatalogSearchValue.Text(text))
    private fun languageQuery(code: String) = CatalogSearchQuery(CatalogSearchField.LANGUAGE, code, CatalogSearchValue.Language(code))

    @Test fun searchWithoutCapabilityFailsAsTypedUnsupported() {
        runBlocking {
            val result = repo.search(CatalogSourceId("nosearch"), allQuery("x"), requestId = "r1")
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.Unsupported)
        }
    }

    @Test fun resolveWorkWithoutCapabilityFailsAsTypedUnsupported() {
        runBlocking {
            val result = repo.resolveWork(CatalogSourceId("nosearch"), "1", "r1")
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.Unsupported)
        }
    }

    @Test fun resolveWorkFromUnknownSourceFailsAsTypedUnsupported() {
        runBlocking {
            val result = repo.resolveWork(CatalogSourceId("ghost"), "1", "r1")
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.Unsupported)
        }
    }

    @Test fun acquireWithoutCapabilityFailsAsTypedUnsupported() {
        runBlocking {
            val result = repo.acquire(CatalogSourceId("nosearch"), CatalogLocation("loc-1")) { _, _ -> }
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.Unsupported)
        }
    }

    @Test fun searchLogsProviderAndRequestIdAndPropagates() {
        val sink = RecordingSink()
        val adapter = RecordingAdapter()
        val loggingRepo = DefaultCatalogRepository(listOf(adapter), debug = sink)
        runBlocking {
            loggingRepo.search(CatalogSourceId("rec"), allQuery("x"), requestId = "req-9")
        }
        assertEquals("req-9", adapter.lastRequestId)
        val joined = sink.events.joinToString("\n")
        assertTrue(joined.contains("phase=repo_search_start"))
        assertTrue(joined.contains("provider=rec"))
        assertTrue(joined.contains("requestId=req-9"))
        assertTrue(joined.contains("phase=repo_search_end"))
        assertTrue(joined.contains("result=success"))
    }

    @Test fun searchWithUnsupportedFieldFailsAsTypedUnsupportedField() {
        val adapter = FakeAdapter(
            "allonly",
            CatalogCapabilities(search = true, searchFields = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL))),
        )
        val fieldRepo = DefaultCatalogRepository(listOf(adapter))
        runBlocking {
            val result = fieldRepo.search(CatalogSourceId("allonly"), languageQuery("es"), requestId = "r1")
            assertTrue(result is CatalogResult.Failure)
            val error = (result as CatalogResult.Failure).error
            assertTrue(error is CatalogError.UnsupportedField)
            assertEquals(CatalogSearchField.LANGUAGE, (error as CatalogError.UnsupportedField).field)
            assertEquals(CatalogSourceId("allonly"), error.sourceId)
        }
    }

    @Test fun searchWithSupportedFieldDelegatesAndReturnsSuccess() {
        val adapter = FakeAdapter(
            "allonly",
            CatalogCapabilities(search = true, searchFields = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL))),
        )
        val fieldRepo = DefaultCatalogRepository(listOf(adapter))
        runBlocking {
            val result = fieldRepo.search(CatalogSourceId("allonly"), allQuery("dracula"), requestId = "r1")
            assertTrue(result is CatalogResult.Success)
        }
    }

    @Test fun searchEnabledWithoutDeclaredFieldsRejectsEveryQueryField() {
        val adapter = FakeAdapter("nofields", CatalogCapabilities(search = true))
        val fieldRepo = DefaultCatalogRepository(listOf(adapter))
        runBlocking {
            val result = fieldRepo.search(CatalogSourceId("nofields"), allQuery("x"), requestId = "r1")
            assertTrue(result is CatalogResult.Failure)
            val error = (result as CatalogResult.Failure).error
            assertTrue(error is CatalogError.UnsupportedField)
            assertEquals(CatalogSearchField.ALL, (error as CatalogError.UnsupportedField).field)
        }
    }

    @Test fun resolveWorkDelegatesToAdapterAndLogsEditionCount() {
        val sink = RecordingSink()
        val adapter = RichAdapter()
        val repo = DefaultCatalogRepository(listOf(adapter), debug = sink)
        runBlocking {
            val result = repo.resolveWork(CatalogSourceId("rich"), "w1", "req-1")
            assertTrue(result is CatalogResult.Success)
            assertEquals(2, (result as CatalogResult.Success).value.editions.size)
        }
        val joined = sink.events.joinToString("\n")
        assertTrue(joined.contains("phase=repo_resolve_start"))
        assertTrue(joined.contains("phase=repo_resolve_end"))
        assertTrue(joined.contains("editions=2"))
    }

    /** A richer provider maps one work to several editions, each file exposing several opaque locations. */
    @Test fun richerProviderMapsOneWorkToMultipleEditionsAndLocations() {
        val repo = DefaultCatalogRepository(listOf(RichAdapter()))
        runBlocking {
            val result = repo.resolveWork(CatalogSourceId("rich"), "w1", "r1")
            val detail = (result as CatalogResult.Success).value
            assertEquals("w1", detail.work.id)
            assertEquals(2, detail.editions.size)
            val first = detail.editions.first()
            assertEquals(1, first.files.size)
            val locations = first.files.first().locations
            assertEquals(2, locations.size)
            // Locations are opaque: no URL is exposed in any UI-facing model.
            locations.forEach { loc ->
                assertTrue("location id must be opaque", !loc.id.startsWith("http"))
            }
        }
    }

    @Test fun acquireDelegatesOpaqueLocationToAdapter() {
        val adapter = RichAdapter()
        val repo = DefaultCatalogRepository(listOf(adapter))
        runBlocking {
            val location = CatalogLocation("loc-1", displayLabel = "Mirror A")
            val result = repo.acquire(CatalogSourceId("rich"), location) { _, _ -> }
            assertTrue(result is CatalogResult.Success)
            assertEquals("loc-1", adapter.lastAcquiredLocation)
        }
    }

    private class RecordingSink : CatalogDebug.Sink {
        val events = mutableListOf<String>()
        override fun log(level: CatalogDebug.Level, event: String) { events += event }
    }

    private class RecordingAdapter : CatalogAdapter {
        override val source = CatalogSource(CatalogSourceId("rec"), "rec")
        override val capabilities = CatalogCapabilities(
            search = true,
            searchFields = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL)),
        )
        var lastRequestId: String? = null

        override suspend fun search(query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> {
            lastRequestId = requestId
            return CatalogResult.Success(CatalogPageResult(emptyList(), null))
        }

        override suspend fun resolveWork(workId: String, requestId: String) =
            CatalogResult.Failure(CatalogError.Unsupported("resolve", CatalogSourceId("rec")))

        override suspend fun acquire(location: CatalogLocation, onProgress: (Long, Long?) -> Unit) =
            CatalogResult.Failure(CatalogError.Unsupported("acquire", CatalogSourceId("rec")))
    }

    /** A richer provider with resolve + acquire that yields several editions/locations. */
    private class RichAdapter : CatalogAdapter {
        override val source = CatalogSource(CatalogSourceId("rich"), "rich")
        override val capabilities = CatalogCapabilities(resolve = true, acquire = true)
        var lastAcquiredLocation: String? = null

        private fun edition(id: String): CatalogEdition = CatalogEdition(
            source.id, id, "w1", "Title $id", emptyList(), emptyList(), emptyList(),
            null, null, null, null,
            files = listOf(
                CatalogFile(
                    CatalogFormats.EPUB,
                    locations = listOf(CatalogLocation("loc-1", "Mirror A"), CatalogLocation("loc-2", "Mirror B")),
                )
            ),
            CopyrightStatus.PUBLIC_DOMAIN, null,
        )

        override suspend fun search(query: CatalogSearchQuery, page: CatalogPage?, requestId: String) =
            CatalogResult.Success(CatalogPageResult(listOf(CatalogWork(source.id, "w1", "Work", emptyList())), null))

        override suspend fun resolveWork(workId: String, requestId: String) =
            CatalogResult.Success(CatalogWorkDetail(CatalogWork(source.id, "w1", "Work", emptyList()), listOf(edition("e1"), edition("e2"))))

        override suspend fun acquire(location: CatalogLocation, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile> {
            lastAcquiredLocation = location.id
            return CatalogResult.Success(AcquiredFile(File("x"), "epub", 0, null))
        }
    }

    private class FakeAdapter(val id: String, val caps: CatalogCapabilities) : CatalogAdapter {
        override val source = CatalogSource(CatalogSourceId(id), id)
        override val capabilities = caps
        override suspend fun search(query: CatalogSearchQuery, page: CatalogPage?, requestId: String) =
            CatalogResult.Success(CatalogPageResult(emptyList(), null))

        override suspend fun resolveWork(workId: String, requestId: String) =
            CatalogResult.Success(
                CatalogWorkDetail(
                    CatalogWork(CatalogSourceId(id), "1", "T", emptyList()),
                    listOf(
                        CatalogEdition(
                            CatalogSourceId(id), "1", "1", "T", emptyList(), emptyList(), emptyList(),
                            null, null, null, null, emptyList(), CopyrightStatus.PUBLIC_DOMAIN, null,
                        )
                    ),
                )
            )

        override suspend fun acquire(location: CatalogLocation, onProgress: (Long, Long?) -> Unit) =
            CatalogResult.Success(AcquiredFile(File("x"), "epub", 0, null))
    }
}
