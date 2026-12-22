package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRegistryTest {

    @Test
    fun `registry exposes open catalogs, libgen, and zlibrary in stable order`() {
        assertEquals(
            listOf(
                CatalogSourceId.INTERNET_ARCHIVE,
                CatalogSourceId.GUTENBERG,
                CatalogSourceId.STANDARD_EBOOKS,
                CatalogSourceId.LIBGEN,
                CatalogSourceId.ZLIBRARY,
            ),
            CatalogProviderRegistry.providers.map { it.id },
        )
    }

    @Test
    fun `open catalogs are selected by default while libgen requires disclaimer and zlibrary requires credentials`() {
        val libgen = CatalogProviderRegistry.descriptor(CatalogSourceId.LIBGEN)
        assertEquals(ProviderAvailability.OPERATIONAL, libgen?.availability)
        assertFalse(libgen?.selectedByDefault ?: true)
        assertTrue(libgen?.requiresDisclaimer == true)
        assertFalse(libgen?.requiresCredentials ?: true)
        assertTrue(CatalogProviderRegistry.isOperational(CatalogSourceId.LIBGEN))

        val zlibrary = CatalogProviderRegistry.descriptor(CatalogSourceId.ZLIBRARY)
        assertEquals(ProviderAvailability.OPERATIONAL, zlibrary?.availability)
        assertFalse(zlibrary?.selectedByDefault ?: true)
        assertFalse(zlibrary?.requiresDisclaimer ?: true)
        assertTrue(zlibrary?.requiresCredentials == true)
        assertTrue(CatalogProviderRegistry.isOperational(CatalogSourceId.ZLIBRARY))

        assertEquals(
            setOf(
                CatalogSourceId.INTERNET_ARCHIVE,
                CatalogSourceId.GUTENBERG,
                CatalogSourceId.STANDARD_EBOOKS,
            ),
            CatalogProviderRegistry.defaults(),
        )
        CatalogProviderRegistry.defaults().forEach { id ->
            val desc = CatalogProviderRegistry.descriptor(id)
            assertEquals(ProviderAvailability.OPERATIONAL, desc?.availability)
            assertFalse(desc?.requiresDisclaimer ?: true)
            assertFalse(desc?.requiresCredentials ?: true)
        }
    }

    @Test
    fun `unknown and removed provider identities have no descriptor`() {
        assertNull(CatalogProviderRegistry.descriptor(CatalogSourceId("unknown-source")))
        assertNull(CatalogProviderRegistry.descriptor(CatalogSourceId("gutendex")))
    }

    @Test
    fun `absent stored preference resolves to open catalog defaults`() {
        val selection = CatalogProviderRegistry.decode(null)

        assertEquals(CatalogProviderRegistry.defaults(), selection.desired)
        assertEquals(CatalogProviderRegistry.defaults(), selection.operational)
    }

    @Test
    fun `stored selection preserves known providers and drops removed or unknown providers`() {
        val selection = CatalogProviderRegistry.decode("gutendex,libgen,gutenberg")

        assertEquals(setOf(CatalogSourceId.GUTENBERG, CatalogSourceId.LIBGEN), selection.desired)
        assertEquals(setOf(CatalogSourceId.GUTENBERG, CatalogSourceId.LIBGEN), selection.operational)
    }

    @Test
    fun `explicitly empty storage means no provider desired`() {
        assertTrue(CatalogProviderRegistry.decode("").desired.isEmpty())
    }

    @Test
    fun `unknown and malformed stored identities are dropped`() {
        val selection = CatalogProviderRegistry.decode(" libgen , bogus ,LibGen, internet_archive ,")

        assertEquals(setOf(CatalogSourceId.INTERNET_ARCHIVE, CatalogSourceId.LIBGEN), selection.desired)
    }

    @Test
    fun `stored values containing only unknown identities degrade to no selection`() {
        assertTrue(CatalogProviderRegistry.decode("bogus,mirror,gutendex").desired.isEmpty())
    }

    @Test
    fun `encoding is deterministic in registry order and drops unknown identities`() {
        assertEquals(
            "internet_archive,gutenberg,libgen,zlibrary",
            CatalogProviderRegistry.encode(
                setOf(
                    CatalogSourceId.ZLIBRARY,
                    CatalogSourceId.LIBGEN,
                    CatalogSourceId.GUTENBERG,
                    CatalogSourceId.INTERNET_ARCHIVE,
                ),
            ),
        )
        assertEquals("", CatalogProviderRegistry.encode(emptySet()))
        assertEquals("", CatalogProviderRegistry.encode(setOf(CatalogSourceId("bogus"))))
    }

    @Test
    fun `decode and encode round trip the desired selection`() {
        val desired = setOf(
            CatalogSourceId.INTERNET_ARCHIVE,
            CatalogSourceId.STANDARD_EBOOKS,
            CatalogSourceId.LIBGEN,
            CatalogSourceId.ZLIBRARY,
        )

        assertEquals(desired, CatalogProviderRegistry.decode(CatalogProviderRegistry.encode(desired)).desired)
    }
}
