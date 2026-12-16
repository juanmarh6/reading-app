package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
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
    fun `enabling libgen is persisted and becomes operational`() {
        val selection = persistedAfterToggle(CatalogProviderRegistry.defaults(), CatalogSourceId.LIBGEN, true)

        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.desired)
        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.operational)
    }

    @Test
    fun `disabling libgen stores an explicit empty preference`() {
        val selection = persistedAfterToggle(setOf(CatalogSourceId.LIBGEN), CatalogSourceId.LIBGEN, false)

        assertTrue(selection.desired.isEmpty())
        assertTrue(selection.operational.isEmpty())
    }

    @Test
    fun `toggling an unknown identity leaves the desired set untouched`() {
        val current = setOf(CatalogSourceId.LIBGEN)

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

        assertEquals(setOf(CatalogSourceId.LIBGEN), enabledAgain)
        assertTrue(disabled.isEmpty())
    }

    @Test
    fun `persisted libgen preference survives a round trip as operational`() {
        val stored = CatalogProviderRegistry.encode(
            CatalogProviderPreferences.toggle(CatalogProviderRegistry.defaults(), CatalogSourceId.LIBGEN, true),
        )

        assertEquals("libgen", stored)
        val selection = CatalogProviderRegistry.decode(stored)
        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.desired)
        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.operational)
        assertTrue(CatalogProviderRegistry.isOperational(CatalogSourceId.LIBGEN))
    }
}
