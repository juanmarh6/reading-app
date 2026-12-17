package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRegistryTest {

    @Test
    fun `registry exposes libgen and zlibrary in stable order`() {
        assertEquals(
            listOf(CatalogSourceId.LIBGEN, CatalogSourceId.ZLIBRARY),
            CatalogProviderRegistry.providers.map { it.id },
        )
    }

    @Test
    fun `libgen and zlibrary descriptors declare expected capabilities and defaults`() {
        val libgen = CatalogProviderRegistry.descriptor(CatalogSourceId.LIBGEN)
        val zlibrary = CatalogProviderRegistry.descriptor(CatalogSourceId.ZLIBRARY)

        assertEquals(ProviderAvailability.OPERATIONAL, libgen?.availability)
        assertFalse(libgen?.selectedByDefault ?: true)
        assertTrue(libgen?.requiresDisclaimer == true)
        assertFalse(libgen?.requiresCredentials ?: true)
        assertTrue(CatalogProviderRegistry.isOperational(CatalogSourceId.LIBGEN))

        assertEquals(ProviderAvailability.OPERATIONAL, zlibrary?.availability)
        assertFalse(zlibrary?.selectedByDefault ?: true)
        assertFalse(zlibrary?.requiresDisclaimer ?: true)
        assertTrue(zlibrary?.requiresCredentials == true)
        assertTrue(CatalogProviderRegistry.isOperational(CatalogSourceId.ZLIBRARY))

        assertTrue(CatalogProviderRegistry.defaults().isEmpty())
    }

    @Test
    fun `unknown and removed provider identities have no descriptor`() {
        assertNull(CatalogProviderRegistry.descriptor(CatalogSourceId("unknown-source")))
        assertNull(CatalogProviderRegistry.descriptor(CatalogSourceId("gutendex")))
    }

    @Test
    fun `absent stored preference resolves to registry defaults`() {
        val selection = CatalogProviderRegistry.decode(null)

        assertTrue(selection.desired.isEmpty())
        assertTrue(selection.operational.isEmpty())
    }

    @Test
    fun `stored selection preserves libgen and drops removed or unknown providers`() {
        val selection = CatalogProviderRegistry.decode("gutendex,libgen")

        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.desired)
        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.operational)
    }

    @Test
    fun `explicitly empty storage means no provider desired`() {
        assertTrue(CatalogProviderRegistry.decode("").desired.isEmpty())
    }

    @Test
    fun `unknown and malformed stored identities are dropped`() {
        val selection = CatalogProviderRegistry.decode(" libgen , bogus ,LibGen, ,")

        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.desired)
    }

    @Test
    fun `stored values containing only unknown identities degrade to no selection`() {
        assertTrue(CatalogProviderRegistry.decode("bogus,mirror,gutendex").desired.isEmpty())
    }

    @Test
    fun `encoding is deterministic in registry order and drops unknown identities`() {
        assertEquals("libgen", CatalogProviderRegistry.encode(setOf(CatalogSourceId.LIBGEN)))
        assertEquals("zlibrary", CatalogProviderRegistry.encode(setOf(CatalogSourceId.ZLIBRARY)))
        assertEquals(
            "libgen,zlibrary",
            CatalogProviderRegistry.encode(setOf(CatalogSourceId.ZLIBRARY, CatalogSourceId.LIBGEN)),
        )
        assertEquals("", CatalogProviderRegistry.encode(emptySet()))
        assertEquals("", CatalogProviderRegistry.encode(setOf(CatalogSourceId("bogus"))))
    }

    @Test
    fun `decode and encode round trip the desired selection`() {
        val desired = setOf(CatalogSourceId.LIBGEN, CatalogSourceId.ZLIBRARY)

        assertEquals(desired, CatalogProviderRegistry.decode(CatalogProviderRegistry.encode(desired)).desired)
    }
}
