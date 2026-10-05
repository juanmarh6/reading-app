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

    // --- CSS-1: structured search query domain ---

    @Test fun searchFieldExposesSixProviderNeutralFields() {
        assertEquals(
            listOf(
                CatalogSearchField.ALL,
                CatalogSearchField.TITLE,
                CatalogSearchField.AUTHOR,
                CatalogSearchField.ISBN,
                CatalogSearchField.LANGUAGE,
                CatalogSearchField.YEAR,
            ),
            CatalogSearchField.values().toList(),
        )
    }

    @Test fun searchQuerySeparatesOriginalFromNormalizedValue() {
        val query = CatalogSearchQuery(CatalogSearchField.ALL, "  hello  ", CatalogSearchValue.Text("hello"))
        assertEquals(CatalogSearchField.ALL, query.field)
        assertEquals("  hello  ", query.original)
        assertEquals(CatalogSearchValue.Text("hello"), query.value)
    }

    @Test fun searchValueCarriesFieldAppropriatePayloads() {
        assertEquals("0306406152", CatalogSearchValue.Isbn("0306406152").canonical)
        assertEquals("es", CatalogSearchValue.Language("es").code)
        assertEquals(2000, CatalogSearchValue.Year(2000).year)
        assertEquals("hello", CatalogSearchValue.Text("hello").normalized)
    }

    @Test fun searchValidationCarriesTypedError() {
        val invalid = CatalogSearchValidation.Invalid(
            CatalogSearchFieldError.InvalidYear(CatalogSearchField.YEAR, "9999", "invalid publication year"),
        )
        assertTrue(invalid.error is CatalogSearchFieldError.InvalidYear)
        assertEquals(CatalogSearchField.YEAR, invalid.error.field)
        assertEquals("9999", invalid.error.input)
    }

    @Test fun capabilitiesCanDifferPerProvider() {
        val allOnly = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL))
        val allAndLanguage = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE))
        assertTrue(allOnly.supports(CatalogSearchField.ALL))
        assertFalse(allOnly.supports(CatalogSearchField.LANGUAGE))
        assertTrue(allAndLanguage.supports(CatalogSearchField.LANGUAGE))
        assertFalse(allAndLanguage.supports(CatalogSearchField.ISBN))
    }

    @Test fun emptyCapabilitiesSupportNothing() {
        val none = CatalogSearchCapabilities(emptySet())
        assertFalse(none.supports(CatalogSearchField.ALL))
        assertFalse(none.supports(CatalogSearchField.TITLE))
    }
}
