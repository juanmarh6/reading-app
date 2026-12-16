package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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

    @Test fun searchFieldExposesSevenProviderNeutralFields() {
        assertEquals(
            listOf(
                CatalogSearchField.ALL,
                CatalogSearchField.GENRE,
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

    // --- CSS-1c: constructor invariant (field/value must match and equal the normalized original) ---

    @Test fun queryConstructorRejectsFieldValueMismatch() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.ISBN, "0-306-40615-2", CatalogSearchValue.Text("0306406152"))
        }
    }

    @Test fun queryConstructorRejectsCanonicalInconsistency() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.ISBN, "0-306-40615-2", CatalogSearchValue.Isbn("030640615X"))
        }
    }

    @Test fun queryConstructorRejectsInvalidOriginal() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.ISBN, "not-an-isbn", CatalogSearchValue.Isbn("whatever"))
        }
    }

    @Test fun queryConstructorRejectsWrongTextNormalization() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.TITLE, "  hello  ", CatalogSearchValue.Text("hello world"))
        }
    }

    @Test fun queryCopyRevalidates() {
        val query = CatalogSearchQuery(CatalogSearchField.ALL, "  hello  ", CatalogSearchValue.Text("hello"))
        val copied = query.copy(field = CatalogSearchField.TITLE)
        assertEquals(CatalogSearchField.TITLE, copied.field)
        assertThrows(IllegalArgumentException::class.java) {
            query.copy(value = CatalogSearchValue.Year(2000))
        }
    }

    // --- CSS-1c: constructor invariant coverage for LANGUAGE and YEAR ---

    @Test fun queryConstructorRejectsLanguageValueMismatch() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.LANGUAGE, "es", CatalogSearchValue.Year(2026))
        }
    }

    @Test fun queryConstructorRejectsInvalidLanguageOriginal() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.LANGUAGE, "zz", CatalogSearchValue.Language("zz"))
        }
    }

    @Test fun queryConstructorRejectsYearValueMismatch() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.YEAR, "2026", CatalogSearchValue.Language("es"))
        }
    }

    @Test fun queryConstructorRejectsInvalidYearOriginal() {
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.YEAR, "9999", CatalogSearchValue.Year(9999))
        }
    }

    @Test fun queryConstructorRejectsYearCanonicalMismatch() {
        // Original normalizes to 2026; a different canonical year must fail fast.
        assertThrows(IllegalArgumentException::class.java) {
            CatalogSearchQuery(CatalogSearchField.YEAR, "2026", CatalogSearchValue.Year(2027))
        }
    }

    @Test fun queryCopyWithInvalidOriginalRevalidates() {
        val query = CatalogSearchQuery(CatalogSearchField.LANGUAGE, "es", CatalogSearchValue.Language("es"))
        assertThrows(IllegalArgumentException::class.java) {
            query.copy(original = "zz")
        }
    }

    @Test fun languageConstructorAcceptsNormalizedEsEs() {
        val query = CatalogSearchQuery(CatalogSearchField.LANGUAGE, "es-ES", CatalogSearchValue.Language("es"))
        assertEquals(CatalogSearchField.LANGUAGE, query.field)
        assertEquals("es-ES", query.original)
        assertEquals(CatalogSearchValue.Language("es"), query.value)
    }

    @Test fun yearConstructorAcceptsNormalized2026() {
        val query = CatalogSearchQuery(CatalogSearchField.YEAR, "2026", CatalogSearchValue.Year(2026))
        assertEquals(CatalogSearchField.YEAR, query.field)
        assertEquals("2026", query.original)
        assertEquals(CatalogSearchValue.Year(2026), query.value)
    }

    // --- CSS-2: CatalogCapabilities advertises query fields independently of the search operation ---

    @Test fun capabilitiesDefaultToNoQueryFields() {
        val caps = CatalogCapabilities()
        assertFalse(caps.searchFields.supports(CatalogSearchField.ALL))
        assertFalse(caps.searchFields.supports(CatalogSearchField.LANGUAGE))
        assertFalse(caps.searchFields.supports(CatalogSearchField.TITLE))
    }

    @Test fun capabilitiesExposeSearchFieldsIndependentlyOfSearchOperation() {
        val caps = CatalogCapabilities(
            search = true,
            searchFields = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL, CatalogSearchField.LANGUAGE)),
        )
        assertTrue(caps.search)
        assertTrue(caps.searchFields.supports(CatalogSearchField.ALL))
        assertTrue(caps.searchFields.supports(CatalogSearchField.LANGUAGE))
        assertFalse(caps.searchFields.supports(CatalogSearchField.ISBN))
        assertFalse(caps.searchFields.supports(CatalogSearchField.YEAR))
    }

    @Test fun searchEnabledWithoutDeclaredFieldsSupportsNoQueryField() {
        val caps = CatalogCapabilities(search = true)
        assertTrue(caps.search)
        assertFalse(caps.searchFields.supports(CatalogSearchField.ALL))
    }
}
