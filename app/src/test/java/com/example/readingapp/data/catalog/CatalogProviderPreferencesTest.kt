package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogProviderPreferencesTest {

    private fun persistedAfterToggle(
        current: Set<CatalogSourceId>,
        id: CatalogSourceId,
        enabled: Boolean,
    ): CatalogProviderRegistry.CatalogProviderSelection {
        val desired = CatalogProviderPreferences.toggle(current, id, enabled)
        return CatalogProviderRegistry.decode(CatalogProviderRegistry.encode(desired))
    }

    @Test
    fun `enabling a pending provider is persisted as intent and stays non operational`() {
        val selection = persistedAfterToggle(CatalogProviderRegistry.defaults(), CatalogSourceId.LIBGEN, true)

        assertEquals(setOf(CatalogSourceId.GUTENDEX, CatalogSourceId.LIBGEN), selection.desired)
        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.operational)
    }

    @Test
    fun `disabling the default provider stores an explicit empty preference`() {
        val selection = persistedAfterToggle(CatalogProviderRegistry.defaults(), CatalogSourceId.GUTENDEX, false)

        assertTrue(selection.desired.isEmpty())
        assertTrue(selection.operational.isEmpty())
    }

    @Test
    fun `toggling an unknown identity leaves the desired set untouched`() {
        val current = setOf(CatalogSourceId.GUTENDEX)

        assertEquals(current, CatalogProviderPreferences.toggle(current, CatalogSourceId("bogus"), true))
        assertEquals(current, CatalogProviderPreferences.toggle(current, CatalogSourceId("bogus"), false))
    }

    @Test
    fun `toggles are idempotent per provider`() {
        val enabled = CatalogProviderPreferences.toggle(
            CatalogProviderRegistry.defaults(), CatalogSourceId.LIBGEN, true,
        )
        val enabledAgain = CatalogProviderPreferences.toggle(enabled, CatalogSourceId.LIBGEN, true)
        val disabled = CatalogProviderPreferences.toggle(enabledAgain, CatalogSourceId.LIBGEN, false)

        assertEquals(setOf(CatalogSourceId.GUTENDEX, CatalogSourceId.LIBGEN), enabledAgain)
        assertEquals(CatalogProviderRegistry.defaults(), disabled)
    }

    @Test
    fun `persisted pending preference survives a round trip without becoming operational`() {
        val withPending = CatalogProviderPreferences.toggle(
            CatalogProviderRegistry.defaults(), CatalogSourceId.LIBGEN, true,
        )
        val stored = CatalogProviderRegistry.encode(
            CatalogProviderPreferences.toggle(withPending, CatalogSourceId.GUTENDEX, false),
        )

        assertEquals("libgen", stored)
        val selection = CatalogProviderRegistry.decode(stored)
        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.desired)
        assertTrue(selection.operational.isEmpty())
        assertFalse(CatalogProviderRegistry.isOperational(CatalogSourceId.LIBGEN))
    }
}
