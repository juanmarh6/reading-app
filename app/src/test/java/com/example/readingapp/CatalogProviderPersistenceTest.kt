package com.example.readingapp

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.readingapp.data.catalog.CatalogAdapter
import com.example.readingapp.data.catalog.CatalogCapabilities
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogLocation
import com.example.readingapp.data.catalog.CatalogPage
import com.example.readingapp.data.catalog.CatalogPageResult
import com.example.readingapp.data.catalog.CatalogProviderRegistry
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchField
import com.example.readingapp.data.catalog.CatalogSearchQuery
import com.example.readingapp.data.catalog.CatalogSearchValue
import com.example.readingapp.data.catalog.CatalogSource
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWorkDetail
import com.example.readingapp.data.catalog.DefaultCatalogRepository
import com.example.readingapp.data.catalog.ProviderAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Persistence contract for the catalog provider preference, exercised through the
 * production storage path (`ReaderPreferences` flow and setter) on an isolated
 * file-backed DataStore. A missing key means "no choice yet" and resolves to the
 * registry defaults; an explicitly empty value means "no provider desired" and
 * must survive reopening the store instead of falling back to defaults.
 *
 * The store scope is cancelled and joined before the same file is reopened, so a
 * passing test cannot be explained by an in-memory cache.
 */
class CatalogProviderPersistenceTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val providersKey = stringPreferencesKey("catalog_providers")

    private suspend fun <T> withStore(
        file: File,
        block: suspend (DataStore<Preferences>, ReaderPreferences) -> T,
    ): T {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val store = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        return try {
            block(store, ReaderPreferences(store))
        } finally {
            scope.coroutineContext[Job]?.cancelAndJoin()
        }
    }

    @Test
    fun `fresh store resolves to registry defaults with gutendex operational`() = runBlocking {
        val file = File(folder.root, "fresh.preferences_pb")

        val selection = withStore(file) { _, prefs -> prefs.catalogProviders.first() }

        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.desired)
        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.operational)
        assertEquals(
            ProviderAvailability.OPERATIONAL,
            CatalogProviderRegistry.descriptor(CatalogSourceId.GUTENDEX)?.availability,
        )
        assertTrue(CatalogProviderRegistry.descriptor(CatalogSourceId.GUTENDEX)?.selectedByDefault == true)
    }

    @Test
    fun `explicitly empty selection survives reopening the store`() = runBlocking {
        val file = File(folder.root, "empty.preferences_pb")

        withStore(file) { _, prefs -> prefs.setCatalogProviderEnabled(CatalogSourceId.GUTENDEX, false) }

        val reopened = withStore(file) { _, prefs -> prefs.catalogProviders.first() }

        assertTrue(reopened.desired.isEmpty())
        assertTrue(reopened.operational.isEmpty())
    }

    @Test
    fun `toggling one provider preserves the other provider and unrelated reader keys`() = runBlocking {
        val file = File(folder.root, "isolation.preferences_pb")

        withStore(file) { _, prefs ->
            prefs.setFontSize(24f)
            prefs.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
        }

        withStore(file) { _, prefs ->
            val selection = prefs.catalogProviders.first()
            assertEquals(setOf(CatalogSourceId.GUTENDEX, CatalogSourceId.LIBGEN), selection.desired)
            assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.operational)
            assertEquals(24f, prefs.fontSize.first())
        }
    }

    @Test
    fun `saved libgen intent survives reopen but never becomes operational`() = runBlocking {
        val file = File(folder.root, "pending.preferences_pb")

        withStore(file) { _, prefs ->
            prefs.setCatalogProviderEnabled(CatalogSourceId.GUTENDEX, false)
            prefs.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
        }

        val selection = withStore(file) { _, prefs -> prefs.catalogProviders.first() }

        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.desired)
        assertTrue(selection.operational.isEmpty())
        assertEquals(
            ProviderAvailability.PENDING_INTEGRATION,
            CatalogProviderRegistry.descriptor(CatalogSourceId.LIBGEN)?.availability,
        )
        assertFalse(CatalogProviderRegistry.isOperational(CatalogSourceId.LIBGEN))

        val adapter = RecordingAdapter(CatalogSource(CatalogSourceId.GUTENDEX, "Gutendex"))
        val repository = DefaultCatalogRepository(listOf(adapter))
        val result = repository.search(
            CatalogSourceId.LIBGEN,
            CatalogSearchQuery(CatalogSearchField.ALL, "dune", CatalogSearchValue.Text("dune")),
            requestId = "pending-libgen",
        )

        assertTrue(result is CatalogResult.Failure)
        assertTrue((result as CatalogResult.Failure).error is CatalogError.Unsupported)
        assertEquals("a pending provider must never reach an adapter", 0, adapter.searches)
    }

    @Test
    fun `unknown stored ids are dropped and never resurrect as providers`() = runBlocking {
        val file = File(folder.root, "stale.preferences_pb")

        withStore(file) { store, _ ->
            store.edit { it[providersKey] = " gutendex , bogus ,mirror, " }
        }

        val selection = withStore(file) { _, prefs -> prefs.catalogProviders.first() }

        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.desired)
        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.operational)
    }

    @Test
    fun `toggling an unknown provider leaves the persisted selection untouched`() = runBlocking {
        val file = File(folder.root, "noop.preferences_pb")

        withStore(file) { _, prefs ->
            prefs.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
            prefs.setCatalogProviderEnabled(CatalogSourceId("bogus"), true)
        }

        val selection = withStore(file) { _, prefs -> prefs.catalogProviders.first() }

        assertEquals(setOf(CatalogSourceId.GUTENDEX, CatalogSourceId.LIBGEN), selection.desired)
        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.operational)
    }

    /** Minimal adapter whose search counter proves no request is ever routed to it. */
    private class RecordingAdapter(override val source: CatalogSource) : CatalogAdapter {
        var searches = 0
        override val capabilities = CatalogCapabilities(search = true)

        override suspend fun search(query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> {
            searches++
            return CatalogResult.Success(CatalogPageResult(emptyList(), null))
        }

        override suspend fun resolveWork(workId: String, requestId: String): CatalogResult<CatalogWorkDetail> =
            CatalogResult.Failure(CatalogError.Unsupported("resolve", source.id))

        override suspend fun acquire(location: CatalogLocation, onProgress: (Long, Long?) -> Unit): CatalogResult<com.example.readingapp.data.catalog.AcquiredFile> =
            CatalogResult.Failure(CatalogError.Unsupported("acquire", source.id))
    }
}
