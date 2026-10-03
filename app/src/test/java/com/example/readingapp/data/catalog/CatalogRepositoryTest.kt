package com.example.readingapp.data.catalog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CatalogRepositoryTest {
    private val noSearch = FakeAdapter("nosearch", CatalogCapabilities())
    private val repo = DefaultCatalogRepository(listOf(noSearch))

    @Test fun searchWithoutCapabilityFailsAsTypedUnsupported() {
        runBlocking {
            val result = repo.search(CatalogSourceId("nosearch"), "x")
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.Unsupported)
        }
    }

    @Test fun unknownSourceFailsAsTypedUnsupported() {
        runBlocking {
            val result = repo.details(CatalogSourceId("ghost"), "1")
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.Unsupported)
        }
    }

    @Test fun acquireWithoutCapabilityFailsAsTypedUnsupported() {
        runBlocking {
            val result = repo.acquire(CatalogSourceId("nosearch"), CatalogFile(CatalogFormats.EPUB, "https://gutendex.com/x")) { _, _ -> }
            assertTrue(result is CatalogResult.Failure)
            assertTrue((result as CatalogResult.Failure).error is CatalogError.Unsupported)
        }
    }

    private class FakeAdapter(val id: String, val caps: CatalogCapabilities) : CatalogAdapter {
        override val source = CatalogSource(CatalogSourceId(id), id)
        override val capabilities = caps
        override suspend fun search(query: String, page: CatalogPage?) =
            CatalogResult.Success(CatalogPageResult(emptyList(), null))

        override suspend fun details(editionId: String) =
            CatalogResult.Success(
                CatalogEdition(
                    CatalogSourceId(id), "1", "1", "T", emptyList(), emptyList(), emptyList(),
                    null, null, null, null, emptyList(), CopyrightStatus.PUBLIC_DOMAIN, null,
                )
            )

        override suspend fun acquire(file: CatalogFile, onProgress: (Long, Long?) -> Unit) =
            CatalogResult.Success(AcquiredFile(File("x"), "epub", 0, null))
    }
}
