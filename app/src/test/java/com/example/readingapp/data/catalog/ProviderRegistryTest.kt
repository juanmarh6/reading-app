package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderRegistryTest {

    @Test
    fun `registry exposes the finite provider set in stable order`() {
        assertEquals(
            listOf(CatalogSourceId.GUTENDEX, CatalogSourceId.LIBGEN),
            CatalogProviderRegistry.providers.map { it.id },
        )
    }

    @Test
    fun `gutendex is operational and selected by default`() {
        val descriptor = CatalogProviderRegistry.descriptor(CatalogSourceId.GUTENDEX)

        assertEquals(ProviderAvailability.OPERATIONAL, descriptor?.availability)
        assertTrue(descriptor?.selectedByDefault == true)
        assertTrue(CatalogProviderRegistry.defaults().contains(CatalogSourceId.GUTENDEX))
    }

    @Test
    fun `libgen is pending runtime integration and not selected by default`() {
        val descriptor = CatalogProviderRegistry.descriptor(CatalogSourceId.LIBGEN)

        assertEquals(ProviderAvailability.PENDING_INTEGRATION, descriptor?.availability)
        assertFalse(descriptor?.selectedByDefault ?: true)
        assertFalse(CatalogProviderRegistry.defaults().contains(CatalogSourceId.LIBGEN))
        assertFalse(CatalogProviderRegistry.isOperational(CatalogSourceId.LIBGEN))
        assertTrue(CatalogProviderRegistry.isOperational(CatalogSourceId.GUTENDEX))
    }

    @Test
    fun `unknown provider identity has no descriptor`() {
        assertNull(CatalogProviderRegistry.descriptor(CatalogSourceId("unknown-source")))
    }

    @Test
    fun `absent stored preference resolves to registry defaults`() {
        val selection = CatalogProviderRegistry.decode(null)

        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.desired)
        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.operational)
    }

    @Test
    fun `stored selection preserves user intent including pending providers`() {
        val selection = CatalogProviderRegistry.decode("gutendex,libgen")

        assertEquals(setOf(CatalogSourceId.GUTENDEX, CatalogSourceId.LIBGEN), selection.desired)
        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.operational)
    }

    @Test
    fun `storage for a pending provider never becomes operational`() {
        val selection = CatalogProviderRegistry.decode("libgen")

        assertEquals(setOf(CatalogSourceId.LIBGEN), selection.desired)
        assertTrue(selection.operational.isEmpty())
    }

    @Test
    fun `explicitly empty storage means no provider desired`() {
        assertTrue(CatalogProviderRegistry.decode("").desired.isEmpty())
    }

    @Test
    fun `unknown and malformed stored identities are dropped`() {
        val selection = CatalogProviderRegistry.decode(" gutendex , bogus ,Gutendex, ,")

        assertEquals(setOf(CatalogSourceId.GUTENDEX), selection.desired)
    }

    @Test
    fun `stored values containing only unknown identities degrade to no selection`() {
        assertTrue(CatalogProviderRegistry.decode("bogus,mirror").desired.isEmpty())
    }

    @Test
    fun `encoding is deterministic in registry order and drops unknown identities`() {
        assertEquals(
            "gutendex,libgen",
            CatalogProviderRegistry.encode(setOf(CatalogSourceId.LIBGEN, CatalogSourceId.GUTENDEX)),
        )
        assertEquals("", CatalogProviderRegistry.encode(emptySet()))
        assertEquals("", CatalogProviderRegistry.encode(setOf(CatalogSourceId("bogus"))))
    }

    @Test
    fun `decode and encode round trip the desired selection`() {
        val desired = setOf(CatalogSourceId.GUTENDEX, CatalogSourceId.LIBGEN)

        assertEquals(desired, CatalogProviderRegistry.decode(CatalogProviderRegistry.encode(desired)).desired)
    }
}
