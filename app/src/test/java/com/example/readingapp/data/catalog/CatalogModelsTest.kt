package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guardrails for the provider-neutral model contract: UI-facing file/location
 * models must never expose a raw download URL, and files may carry multiple
 * provider-owned opaque locations.
 */
class CatalogModelsTest {

    @Test fun catalogFileHasNoUrlProperty() {
        val names = CatalogFile::class.java.declaredFields.map { it.name }
        assertFalse("CatalogFile must not expose a URL", names.contains("url"))
        assertTrue(names.contains("locations"))
    }

    @Test fun catalogLocationHasNoUrlProperty() {
        val names = CatalogLocation::class.java.declaredFields.map { it.name }
        assertFalse("CatalogLocation must not expose a URL", names.contains("url"))
        assertTrue(names.contains("id"))
    }

    @Test fun catalogWorkHasNoFileOrUrlProperties() {
        val names = CatalogWork::class.java.declaredFields.map { it.name }
        assertFalse(names.contains("url"))
        assertFalse(names.contains("files"))
        assertTrue(names.contains("id"))
        assertTrue(names.contains("title"))
    }

    @Test fun catalogEditionHasNoUrlPropertyAndOpaqueCover() {
        val names = CatalogEdition::class.java.declaredFields.map { it.name }
        assertFalse("CatalogEdition must not expose a cover URL", names.contains("coverUrl"))
        assertFalse(names.contains("url"))
        assertTrue("cover must be an opaque id", names.contains("coverId"))
    }

    @Test fun catalogPageCarriesOnlyAnOpaqueToken() {
        val names = CatalogPage::class.java.declaredFields.map { it.name }
        assertTrue("continuation must expose an opaque token", names.contains("token"))
        assertFalse("continuation must not expose a URL", names.contains("url"))
        assertTrue(names.none { it.contains("url", ignoreCase = true) })
    }

    @Test fun catalogPageResultHasNoUrlField() {
        val names = CatalogPageResult::class.java.declaredFields.map { it.name }
        assertFalse(names.contains("url"))
        assertTrue(names.contains("works"))
        assertTrue(names.contains("nextPage"))
    }

    @Test fun fileSupportsMultipleOpaqueLocations() {
        val file = CatalogFile(
            CatalogFormats.EPUB,
            locations = listOf(CatalogLocation("a", "Mirror A"), CatalogLocation("b", "Mirror B")),
        )
        assertEquals(2, file.locations.size)
        assertTrue(file.locations.all { it.id.isNotBlank() })
    }

    @Test fun opaqueLocationCarriesDisplayLabelAndOptionalHash() {
        val location = CatalogLocation("a", displayLabel = "Mirror A", hash = "abc123", sizeBytes = 42)
        assertEquals("Mirror A", location.displayLabel)
        assertEquals("abc123", location.hash)
        assertEquals(42L, location.sizeBytes)
    }
}
