package com.example.readingapp.ui.catalog

import com.example.readingapp.data.catalog.AcquiredFile
import com.example.readingapp.data.catalog.CatalogCapabilities
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogErrorKind
import com.example.readingapp.data.catalog.CatalogLocation
import com.example.readingapp.data.catalog.CatalogPage
import com.example.readingapp.data.catalog.CatalogPageResult
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchCapabilities
import com.example.readingapp.data.catalog.CatalogSearchField
import com.example.readingapp.data.catalog.CatalogSearchFieldError
import com.example.readingapp.data.catalog.CatalogSearchQuery
import com.example.readingapp.data.catalog.CatalogSearchValue
import com.example.readingapp.data.catalog.CatalogSource
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWork
import com.example.readingapp.data.catalog.CatalogWorkDetail
import com.example.readingapp.data.catalog.NetworkFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * CSS-3 structured criteria behavior at the state/UI boundary: the selected
 * field is driven by provider capabilities, input is validated before any
 * request, the user's display input is preserved while the canonical value is
 * what reaches the repository, criteria changes cancel/clear stale state, and
 * pagination keeps the full structured query plus its page token.
 */
class CatalogSearchCriteriaStateTest {
    private val sourceId = CatalogSourceId("test")

    private fun work(title: String) = CatalogWork(sourceId, title, title, emptyList())

    private fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun titles(holder: CatalogSearchStateHolder) = holder.state.value.works.map { it.title }

    @Test fun defaultSelectionIsAllAndCapabilitiesComeFromRepository() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        assertEquals(CatalogSearchField.ALL, holder.state.value.selectedField)
        assertEquals(setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE), holder.state.value.supportedFields)
        assertNull(holder.state.value.activeQuery)
        assertNull(holder.state.value.validationError)
        assertNull(holder.state.value.unsupportedField)
    }

    @Test fun providerWithoutDeclaredFieldsSelectsNone() {
        val repo = FakeRepo(emptySet())
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        assertTrue(holder.state.value.supportedFields.isEmpty())
        assertEquals(
            CatalogSearchField.entries.map { it to false },
            catalogSearchFieldOptions(holder.state.value.supportedFields).map { it.field to it.enabled },
        )
    }

    @Test fun selectorOptionsReflectProviderCapabilitiesAndOrder() {
        val options = catalogSearchFieldOptions(setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE))

        assertEquals(CatalogSearchField.entries.map { it }, options.map { it.field })
        assertEquals(
            setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE),
            options.filter { it.enabled }.map { it.field }.toSet(),
        )
        assertFalse(options.first { it.field == CatalogSearchField.TITLE }.enabled)
        assertFalse(options.first { it.field == CatalogSearchField.ISBN }.enabled)
        assertFalse(options.first { it.field == CatalogSearchField.YEAR }.enabled)
    }

    @Test fun submitKeepsDisplayInputAndSendsNormalizedValue() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("dune")), null)) }

        holder.submit("  dune   messiah ")

        assertEquals("dune   messiah", holder.state.value.submittedQuery)
        assertEquals(CatalogSearchField.ALL, repo.queries.single().field)
        assertEquals(CatalogSearchValue.Text("dune messiah"), repo.queries.single().value)
        assertEquals(listOf("dune"), titles(holder))
    }

    @Test fun blankSubmitStillClearsExistingResults() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL))
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        holder.submit("a")
        assertEquals(listOf("a"), titles(holder))

        holder.submit("   ")
        assertTrue(titles(holder).isEmpty())
        assertEquals("", holder.state.value.submittedQuery)
        assertNull(holder.state.value.activeQuery)
    }

    @Test fun changingFieldClearsResultsErrorsAndContinuationToken() {
        // Both fields are supported so this test isolates the clear/cancel
        // semantics; unsupported-field handling has its own test below.
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.TITLE))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, page ->
            if (page == null) {
                CatalogResult.Success(CatalogPageResult(listOf(work("a")), CatalogPage("t2")))
            } else {
                CatalogResult.Failure(CatalogError.Network("timeout", NetworkFailure.TIMEOUT))
            }
        }
        holder.submit("a")
        holder.loadMore()
        assertEquals(listOf("a"), titles(holder))
        assertEquals("t2", holder.state.value.nextPage?.token)
        assertEquals(CatalogErrorKind.TIMEOUT, holder.state.value.errorKind)

        holder.selectField(CatalogSearchField.TITLE)

        assertEquals(CatalogSearchField.TITLE, holder.state.value.selectedField)
        assertTrue(titles(holder).isEmpty())
        assertNull(holder.state.value.nextPage)
        assertNull(holder.state.value.errorKind)
        assertNull(holder.state.value.requestId)
        assertNull(holder.state.value.activeQuery)
        assertEquals("", holder.state.value.submittedQuery)
        assertNull(holder.state.value.unsupportedField)
    }

    @Test fun changingFieldCancelsInFlightSearchAndIgnoresObsoleteCompletion() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.TITLE))
        val gate = CompletableDeferred<CatalogResult<CatalogPageResult>>()
        repo.handler = { _, _ -> gate.await() }
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        holder.submit("a")
        val obsoleteId = holder.state.value.requestId
        assertTrue(holder.state.value.loading)

        holder.selectField(CatalogSearchField.TITLE)
        val currentId = holder.state.value.requestId
        assertFalse(holder.state.value.loading)
        assertNull(currentId)
        assertNotEquals(obsoleteId, currentId)

        gate.complete(CatalogResult.Success(CatalogPageResult(listOf(work("stale")), CatalogPage("stale-token"))))
        assertTrue(titles(holder).isEmpty())
        assertNull(holder.state.value.nextPage)
        assertNull(holder.state.value.activeQuery)
        assertFalse(holder.state.value.loading)
    }

    @Test fun invalidIsbnIsReportedAndNeverSubmitted() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.ISBN))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.selectField(CatalogSearchField.ISBN)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        holder.submit("a")

        holder.submit("978-0-306-40615-8")

        val error = holder.state.value.validationError
        assertTrue(error is CatalogSearchFieldError.InvalidIsbn)
        assertEquals(CatalogSearchField.ISBN, error?.field)
        assertEquals("978-0-306-40615-8", error?.input)
        assertEquals(CatalogSearchField.ISBN, holder.state.value.selectedField)
        assertTrue(repo.requestIds.isEmpty())
        assertNull(holder.state.value.activeQuery)
        assertFalse(holder.state.value.loading)
        assertTrue(titles(holder).isEmpty())
    }

    @Test fun validIsbnKeepsTypedInputAndSendsCanonicalValue() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.ISBN))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.selectField(CatalogSearchField.ISBN)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(emptyList(), null)) }

        holder.submit("978-0-306-40615-7")

        assertNull(holder.state.value.validationError)
        assertEquals("978-0-306-40615-7", holder.state.value.submittedQuery)
        assertEquals(CatalogSearchField.ISBN, repo.queries.single().field)
        assertEquals(CatalogSearchValue.Isbn("9780306406157"), repo.queries.single().value)
    }

    @Test fun validLanguageTagSendsIsoCodeWhileDisplayKeepsOriginal() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.selectField(CatalogSearchField.LANGUAGE)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(emptyList(), null)) }

        holder.submit("es-ES")

        assertEquals("es-ES", holder.state.value.submittedQuery)
        assertEquals(CatalogSearchValue.Language("es"), repo.queries.single().value)
    }

    @Test fun invalidLanguageIsReportedAndNeverSubmitted() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.selectField(CatalogSearchField.LANGUAGE)

        holder.submit("zz")

        assertTrue(holder.state.value.validationError is CatalogSearchFieldError.InvalidLanguage)
        assertTrue(repo.requestIds.isEmpty())
        assertNull(holder.state.value.activeQuery)
    }

    @Test fun yearValidationAcceptsPlausibleSingleYearAndRejectsRanges() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.YEAR))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.selectField(CatalogSearchField.YEAR)
        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(emptyList(), null)) }

        holder.submit("1984-2000")
        assertTrue(holder.state.value.validationError is CatalogSearchFieldError.InvalidYear)
        assertTrue(repo.requestIds.isEmpty())

        holder.submit("1984")
        assertNull(holder.state.value.validationError)
        assertEquals(CatalogSearchValue.Year(1984), repo.queries.single().value)
    }

    @Test fun unsupportedSelectedFieldIsTypedAndNeverFallsBackToAll() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        holder.selectField(CatalogSearchField.LANGUAGE)
        assertEquals(CatalogSearchField.LANGUAGE, holder.state.value.selectedField)
        assertEquals(CatalogSearchField.LANGUAGE, holder.state.value.unsupportedField)

        holder.submit("es")

        assertEquals(CatalogSearchField.LANGUAGE, holder.state.value.selectedField)
        assertEquals(CatalogSearchField.LANGUAGE, holder.state.value.unsupportedField)
        assertNull(holder.state.value.activeQuery)
        assertNull(holder.state.value.validationError)
        assertTrue(repo.requestIds.isEmpty())
        assertTrue(titles(holder).isEmpty())
        assertFalse(holder.state.value.loading)
    }

    @Test fun clearKeepsUnsupportedSelectionTyped() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        holder.selectField(CatalogSearchField.LANGUAGE)
        assertEquals(CatalogSearchField.LANGUAGE, holder.state.value.unsupportedField)

        holder.clear()

        assertEquals(CatalogSearchField.LANGUAGE, holder.state.value.selectedField)
        assertEquals(CatalogSearchField.LANGUAGE, holder.state.value.unsupportedField)
        assertNull(holder.state.value.activeQuery)
    }

    @Test fun sourceRevertingToAllClearsUnsupportedMarker() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)

        holder.selectField(CatalogSearchField.LANGUAGE)
        assertEquals(CatalogSearchField.LANGUAGE, holder.state.value.unsupportedField)

        holder.selectField(CatalogSearchField.ALL)
        assertNull(holder.state.value.unsupportedField)
        assertEquals(CatalogSearchField.ALL, holder.state.value.selectedField)
    }

    @Test fun paginationReusesFullStructuredQueryAndPageToken() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.TITLE))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, page ->
            if (page == null) {
                CatalogResult.Success(CatalogPageResult(listOf(work("a")), CatalogPage("t2")))
            } else {
                CatalogResult.Success(CatalogPageResult(listOf(work("b")), null))
            }
        }

        holder.selectField(CatalogSearchField.TITLE)
        holder.submit("dune")
        holder.loadMore()

        assertEquals(listOf("dune", "dune"), repo.queries.map { it.original })
        assertTrue(repo.queries.all { it.field == CatalogSearchField.TITLE })
        assertEquals(CatalogSearchValue.Text("dune"), repo.queries[1].value)
        assertEquals(listOf(null, "t2"), repo.pageTokens)
        assertEquals(listOf("a", "b"), titles(holder))
    }

    @Test fun retryAfterFailureResubmitsTheRetainedStructuredQuery() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.TITLE))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        repo.handler = { _, _ -> CatalogResult.Failure(CatalogError.Network("timeout", NetworkFailure.TIMEOUT)) }

        holder.selectField(CatalogSearchField.TITLE)
        holder.submit("dune")
        assertEquals(CatalogErrorKind.TIMEOUT, holder.state.value.errorKind)

        repo.handler = { _, _ -> CatalogResult.Success(CatalogPageResult(listOf(work("a")), null)) }
        holder.retry()

        assertEquals(CatalogSearchField.TITLE, repo.queries.last().field)
        assertEquals("dune", repo.queries.last().original)
        assertEquals(listOf("a"), titles(holder))
    }

    @Test fun editingInputAfterValidationFailureClearsTheStaleError() {
        val repo = FakeRepo(setOf(CatalogSearchField.ALL, CatalogSearchField.ISBN))
        val holder = CatalogSearchStateHolder(repo, testScope(), sourceId)
        holder.selectField(CatalogSearchField.ISBN)

        holder.submit("978-0-306-40615-8")
        assertTrue(holder.state.value.validationError is CatalogSearchFieldError.InvalidIsbn)

        holder.onQueryChanged("978-0-306-40615-")

        assertNull(holder.state.value.validationError)
        assertEquals(CatalogSearchField.ISBN, holder.state.value.selectedField)
    }

    private class FakeRepo(
        private val supportedFields: Set<CatalogSearchField>,
    ) : CatalogRepository {
        var handler: suspend (CatalogSearchQuery, String?) -> CatalogResult<CatalogPageResult> =
            { _, _ -> CatalogResult.Success(CatalogPageResult(emptyList(), null)) }
        val requestIds = mutableListOf<String>()
        val pageTokens = mutableListOf<String?>()
        val queries = mutableListOf<CatalogSearchQuery>()

        override suspend fun search(sourceId: CatalogSourceId, query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> {
            requestIds += requestId
            pageTokens += page?.token
            queries += query
            return handler(query, page?.token)
        }

        override fun sources(): List<CatalogSource> = listOf(CatalogSource(CatalogSourceId("test"), "test"))

        override fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities =
            CatalogCapabilities(search = true, searchFields = CatalogSearchCapabilities(supportedFields))

        override suspend fun resolveWork(sourceId: CatalogSourceId, workId: String, requestId: String) =
            CatalogResult.Success(CatalogWorkDetail(CatalogWork(sourceId, workId, workId, emptyList()), emptyList()))

        override suspend fun acquire(sourceId: CatalogSourceId, location: CatalogLocation, onProgress: (Long, Long?) -> Unit) =
            CatalogResult.Success(AcquiredFile(File("x"), "epub", 0, null))
    }
}
