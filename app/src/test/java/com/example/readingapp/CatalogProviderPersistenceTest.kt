package com.example.readingapp

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.readingapp.data.catalog.CatalogProviderRegistry
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.LibgenDisclaimer
import com.example.readingapp.data.catalog.ProviderAvailability
import com.example.readingapp.data.catalog.ZLibrarySession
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
    fun `fresh store resolves to open catalog defaults until libgen disclaimer is accepted`() = runBlocking {
        val file = File(folder.root, "fresh.preferences_pb")

        val selection = withStore(file) { _, prefs -> prefs.catalogProviders.first() }
        val disclaimer = withStore(file) { _, prefs -> prefs.libgenDisclaimer.first() }

        assertEquals(CatalogProviderRegistry.defaults(), selection.desired)
        assertEquals(CatalogProviderRegistry.defaults(), selection.operational)
        assertFalse(CatalogSourceId.LIBGEN in selection.desired)
        assertFalse(disclaimer.isAccepted)
    }

    @Test
    fun `toggling libgen preserves unrelated reader keys`() = runBlocking {
        val file = File(folder.root, "isolation.preferences_pb")

        withStore(file) { _, prefs ->
            prefs.setFontSize(24f)
            prefs.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
        }

        withStore(file) { _, prefs ->
            val selection = prefs.catalogProviders.first()
            val expected = CatalogProviderRegistry.defaults() + CatalogSourceId.LIBGEN
            assertEquals(expected, selection.desired)
            assertEquals(expected, selection.operational)
            assertEquals(24f, prefs.fontSize.first())
        }
    }

    @Test
    fun `saved libgen intent survives reopen as operational while requiring disclaimer`() = runBlocking {
        val file = File(folder.root, "libgen.preferences_pb")

        withStore(file) { _, prefs ->
            prefs.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
        }

        val selection = withStore(file) { _, prefs -> prefs.catalogProviders.first() }
        val disclaimer = withStore(file) { _, prefs -> prefs.libgenDisclaimer.first() }

        val expected = CatalogProviderRegistry.defaults() + CatalogSourceId.LIBGEN
        assertEquals(expected, selection.desired)
        assertEquals(expected, selection.operational)
        assertEquals(
            ProviderAvailability.OPERATIONAL,
            CatalogProviderRegistry.descriptor(CatalogSourceId.LIBGEN)?.availability,
        )
        assertTrue(CatalogProviderRegistry.descriptor(CatalogSourceId.LIBGEN)?.requiresDisclaimer == true)
        assertFalse(disclaimer.isAccepted)
    }

    @Test
    fun `libgen disclaimer acceptance and revocation persist across store reopens`() = runBlocking {
        val file = File(folder.root, "disclaimer.preferences_pb")

        val initial = withStore(file) { _, prefs -> prefs.libgenDisclaimer.first() }
        assertFalse(initial.isAccepted)
        assertEquals(0, initial.acceptedVersion)

        withStore(file) { _, prefs -> prefs.acceptLibgenDisclaimer(timestampMs = 1_700_000_000_000L) }

        val accepted = withStore(file) { _, prefs -> prefs.libgenDisclaimer.first() }
        assertTrue(accepted.isAccepted)
        assertEquals(LibgenDisclaimer.CURRENT_VERSION, accepted.acceptedVersion)
        assertEquals(1_700_000_000_000L, accepted.acceptedAtEpochMs)

        withStore(file) { _, prefs -> prefs.revokeLibgenDisclaimer() }

        val revoked = withStore(file) { _, prefs -> prefs.libgenDisclaimer.first() }
        assertFalse(revoked.isAccepted)
        assertEquals(0, revoked.acceptedVersion)
    }

    @Test
    fun `unknown and removed stored ids are dropped and never resurrect as providers`() = runBlocking {
        val file = File(folder.root, "stale.preferences_pb")

        withStore(file) { store, _ ->
            store.edit { it[providersKey] = " gutendex , libgen , bogus ,mirror, " }
        }

        val selection = withStore(file) { _, prefs -> prefs.catalogProviders.first() }

        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.desired)
        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.operational)
    }

    @Test
    fun `toggling an unknown provider leaves the persisted selection untouched`() = runBlocking {
        val file = File(folder.root, "noop.preferences_pb")

        withStore(file) { _, prefs ->
            prefs.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
            prefs.setCatalogProviderEnabled(CatalogSourceId("bogus"), true)
        }

        val selection = withStore(file) { _, prefs -> prefs.catalogProviders.first() }
        val expected = CatalogProviderRegistry.defaults() + CatalogSourceId.LIBGEN

        assertEquals(expected, selection.desired)
        assertEquals(expected, selection.operational)
    }

    @Test
    fun `readerSettings snapshot reflects PDF preferences and typography reset`() = runBlocking {
        val file = File(folder.root, "reader-snapshot.preferences_pb")

        withStore(file) { _, prefs ->
            prefs.setFontSize(26f)
            prefs.setFontFamily("serif")
            prefs.setLineHeight(1.9f)
            prefs.setPageMargin(32f)
            prefs.setJustified(true)
            prefs.setContinuousScroll(false)
            prefs.setPdfNightMode(true)
            prefs.setPdfHorizontal(true)
            prefs.setReaderTheme(ReaderPalette.SEPIA)
        }

        val modified = withStore(file) { _, prefs -> prefs.readerSettings.first() }
        assertEquals(26f, modified.fontSize)
        assertEquals("serif", modified.fontFamily)
        assertEquals(1.9f, modified.lineHeightMultiplier)
        assertEquals(32f, modified.pageMarginDp)
        assertTrue(modified.justifiedText)
        assertFalse(modified.continuousScroll)
        assertTrue(modified.pdfNightMode)
        assertTrue(modified.pdfHorizontal)
        assertEquals(ReaderPalette.SEPIA, modified.palette)

        withStore(file) { _, prefs -> prefs.resetReadingTypography() }

        val reset = withStore(file) { _, prefs -> prefs.readerSettings.first() }
        assertEquals(18f, reset.fontSize)
        assertEquals("system", reset.fontFamily)
        assertEquals(1.55f, reset.lineHeightMultiplier)
        assertEquals(18f, reset.pageMarginDp)
        assertFalse(reset.justifiedText)
        assertTrue(reset.continuousScroll)
        // Non-typography settings remain intact on typography reset.
        assertTrue(reset.pdfNightMode)
        assertEquals(ReaderPalette.SEPIA, reset.palette)
    }

    @Test
    fun `zlibrary session save, quota update, and sign out persist across store reopens`() = runBlocking {
        val file = File(folder.root, "zlibrary.preferences_pb")

        val initial = withStore(file) { _, prefs -> prefs.zlibrarySession.first() }
        assertFalse(initial.isAuthenticated)

        val saved = ZLibrarySession(
            userId = "987654",
            userKey = "secret-key-token",
            email = "reader@example.com",
            name = "Reader",
            domain = "https://z-lib.fo",
            downloadsToday = 2,
            downloadsLimit = 10,
        )
        withStore(file) { _, prefs ->
            prefs.saveZLibrarySession(saved)
            prefs.setCatalogProviderEnabled(CatalogSourceId.ZLIBRARY, true)
        }

        val reloaded = withStore(file) { _, prefs -> prefs.zlibrarySession.first() }
        val providers = withStore(file) { _, prefs -> prefs.catalogProviders.first() }
        assertTrue(reloaded.isAuthenticated)
        assertEquals("987654", reloaded.userId)
        assertEquals("secret-key-token", reloaded.userKey)
        assertEquals("reader@example.com", reloaded.email)
        assertEquals("https://z-lib.fo", reloaded.domain)
        assertEquals(2, reloaded.downloadsToday)
        assertEquals(10, reloaded.downloadsLimit)
        assertEquals(8, reloaded.downloadsRemaining)
        assertEquals(CatalogProviderRegistry.defaults() + CatalogSourceId.ZLIBRARY, providers.desired)

        withStore(file) { _, prefs -> prefs.updateZLibraryQuota(downloadsToday = 3, downloadsLimit = 10) }
        val afterQuota = withStore(file) { _, prefs -> prefs.zlibrarySession.first() }
        assertEquals(3, afterQuota.downloadsToday)
        assertEquals("secret-key-token", afterQuota.userKey)

        withStore(file) { _, prefs ->
            prefs.clearZLibrarySession()
            prefs.setCatalogProviderEnabled(CatalogSourceId.ZLIBRARY, false)
        }
        val cleared = withStore(file) { _, prefs -> prefs.zlibrarySession.first() }
        assertFalse(cleared.isAuthenticated)
        assertEquals("", cleared.userId)
        assertEquals("", cleared.userKey)
    }

    @Test
    fun `catalog DoH preference defaults to true and persists across store reopens`() = runBlocking {
        val file = File(folder.root, "doh.preferences_pb")

        assertTrue(withStore(file) { _, prefs -> prefs.catalogDohEnabled.first() })

        withStore(file) { _, prefs -> prefs.setCatalogDohEnabled(false) }
        assertFalse(withStore(file) { _, prefs -> prefs.catalogDohEnabled.first() })

        withStore(file) { _, prefs -> prefs.setCatalogDohEnabled(true) }
        assertTrue(withStore(file) { _, prefs -> prefs.catalogDohEnabled.first() })
    }
}
