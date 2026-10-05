package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic coverage for the provider-neutral search normalization layer.
 * Proves, per field: model, original/canonical separation, Unicode/multi-term
 * author text normalization, ISBN-10 (valid/X/invalid), ISBN-13
 * (valid/formatting/checksum/invalid), BCP-47 language (es/en + invalid tags),
 * and YEAR (valid + boundary failures). Invalid ISBN/language/year must never be
 * rewritten to a different field.
 */
class CatalogSearchNormalizationTest {

    // --- Text (ALL / TITLE / AUTHOR) ---

    @Test fun textTrimsAndCollapsesWhitespace() {
        assertEquals(
            "Gabriel García Márquez",
            CatalogSearchNormalization.normalizeText("  Gabriel   García \n\t Márquez  "),
        )
    }

    @Test fun textNormalizesUnicodePreservingDiacritics() {
        // Decomposed 'e' + combining acute normalizes to the precomposed 'é',
        // and the precomposed form round-trips unchanged: diacritics are kept.
        assertEquals("café", CatalogSearchNormalization.normalizeText("cafe\u0301"))
        assertEquals("café", CatalogSearchNormalization.normalizeText("caf\u00E9"))
    }

    @Test fun textPreservesMultiwordAuthorName() {
        assertEquals(
            "Gabriel García Márquez",
            CatalogSearchNormalization.normalizeText("Gabriel García Márquez"),
        )
    }

    @Test fun textFieldsProduceTextValue() {
        val result = CatalogSearchNormalization.normalize(CatalogSearchField.AUTHOR, "  Borges  ")
        assertTrue(result is CatalogSearchValidation.Valid)
        val query = (result as CatalogSearchValidation.Valid).query
        assertEquals(CatalogSearchField.AUTHOR, query.field)
        assertEquals(CatalogSearchValue.Text("Borges"), query.value)
        assertEquals("  Borges  ", query.original)
    }

    // --- ISBN-10 ---

    @Test fun isbn10Valid() {
        assertEquals("0306406152", CatalogSearchNormalization.normalizeIsbn("0-306-40615-2"))
    }

    @Test fun isbn10ValidWithX() {
        assertEquals("080442957X", CatalogSearchNormalization.normalizeIsbn("0-8044-2957-X"))
        assertEquals("080442957X", CatalogSearchNormalization.normalizeIsbn("0-8044-2957-x"))
    }

    @Test fun isbn10InvalidChecksum() {
        assertNull(CatalogSearchNormalization.normalizeIsbn("0-306-40615-3"))
    }

    @Test fun isbn10InvalidLength() {
        assertNull(CatalogSearchNormalization.normalizeIsbn("030640615"))
        assertNull(CatalogSearchNormalization.normalizeIsbn("0-306-40615-22"))
    }

    @Test fun isbn10InvalidAlphabet() {
        assertNull(CatalogSearchNormalization.normalizeIsbn("0-306-40615-A"))
    }

    // --- ISBN-13 ---

    @Test fun isbn13Valid() {
        assertEquals("9780306406157", CatalogSearchNormalization.normalizeIsbn("978-0-306-40615-7"))
    }

    @Test fun isbn13FormattingSpacesAndHyphens() {
        assertEquals("9780306406157", CatalogSearchNormalization.normalizeIsbn("978 0 306 40615 7"))
        assertEquals("9780306406157", CatalogSearchNormalization.normalizeIsbn("978-0-306-40615-7"))
    }

    @Test fun isbn13InvalidChecksum() {
        assertNull(CatalogSearchNormalization.normalizeIsbn("978-0-306-40615-8"))
    }

    @Test fun isbn13InvalidLength() {
        assertNull(CatalogSearchNormalization.normalizeIsbn("978030640615"))
    }

    @Test fun isbn13RejectsX() {
        assertNull(CatalogSearchNormalization.normalizeIsbn("978030640615X"))
    }

    @Test fun isbn13RejectsFullWidthDigits() {
        // Full-width digits are not valid ISBN-13 grammar (ASCII digits only).
        val fullWidth = "9780306406157".map { (it - '0' + 0xFF10).toChar() }.joinToString("")
        assertNull(CatalogSearchNormalization.normalizeIsbn(fullWidth))
        val result = CatalogSearchNormalization.normalize(CatalogSearchField.ISBN, fullWidth)
        assertTrue(result is CatalogSearchValidation.Invalid)
        assertTrue((result as CatalogSearchValidation.Invalid).error is CatalogSearchFieldError.InvalidIsbn)
    }

    @Test fun isbn10RejectsFullWidthDigits() {
        // Full-width digits are not valid ISBN-10 grammar (ASCII digits + trailing X).
        val fullWidth = "0306406152".map { (it - '0' + 0xFF10).toChar() }.joinToString("")
        assertNull(CatalogSearchNormalization.normalizeIsbn(fullWidth))
    }

    @Test fun isbnQueryPreservesOriginalInputSeparateFromCanonical() {
        val result = CatalogSearchNormalization.normalize(CatalogSearchField.ISBN, "0-306-40615-2")
        assertTrue(result is CatalogSearchValidation.Valid)
        val query = (result as CatalogSearchValidation.Valid).query
        assertEquals("0-306-40615-2", query.original)
        assertEquals(CatalogSearchValue.Isbn("0306406152"), query.value)
    }

    // --- Language (BCP-47) ---

    @Test fun languageEs() {
        assertEquals("es", CatalogSearchNormalization.normalizeLanguage("es"))
    }

    @Test fun languageEn() {
        assertEquals("en", CatalogSearchNormalization.normalizeLanguage("en"))
    }

    @Test fun languageRegionYieldsPrimaryCode() {
        assertEquals("es", CatalogSearchNormalization.normalizeLanguage("es-ES"))
        assertEquals("en", CatalogSearchNormalization.normalizeLanguage("en-US"))
    }

    @Test fun languageCanonicalizesCase() {
        assertEquals("es", CatalogSearchNormalization.normalizeLanguage("ES"))
    }

    @Test fun languageRejectsInvalidTags() {
        assertNull(CatalogSearchNormalization.normalizeLanguage("not_a_tag"))
        assertNull(CatalogSearchNormalization.normalizeLanguage("123"))
        assertNull(CatalogSearchNormalization.normalizeLanguage("e"))
        assertNull(CatalogSearchNormalization.normalizeLanguage("es_ES"))
        assertNull(CatalogSearchNormalization.normalizeLanguage(""))
        assertNull(CatalogSearchNormalization.normalizeLanguage("   "))
    }

    @Test fun languageRejectsUnassignedIsoCode() {
        assertNull(CatalogSearchNormalization.normalizeLanguage("zz"))
        val result = CatalogSearchNormalization.normalize(CatalogSearchField.LANGUAGE, "zz")
        assertTrue(result is CatalogSearchValidation.Invalid)
        assertTrue((result as CatalogSearchValidation.Invalid).error is CatalogSearchFieldError.InvalidLanguage)
    }

    // --- Year ---

    @Test fun yearOneIsAccepted() {
        assertEquals(1, CatalogSearchNormalization.normalizeYear("1"))
    }

    @Test fun yearValidTypical() {
        assertEquals(2000, CatalogSearchNormalization.normalizeYear("2000"))
    }

    @Test fun yearNextCalendarYearIsAccepted() {
        val nextYear = java.time.Year.now().value + 1
        assertEquals(nextYear, CatalogSearchNormalization.normalizeYear(nextYear.toString()))
    }

    @Test fun yearBeyondNextYearRejected() {
        val beyondNextYear = java.time.Year.now().value + 2
        assertNull(CatalogSearchNormalization.normalizeYear(beyondNextYear.toString()))
    }

    @Test fun yearRejectsZero() {
        assertNull(CatalogSearchNormalization.normalizeYear("0"))
    }

    @Test fun yearRejectsNegative() {
        assertNull(CatalogSearchNormalization.normalizeYear("-500"))
    }

    @Test fun yearRejectsFarFuture() {
        assertNull(CatalogSearchNormalization.normalizeYear("9999"))
    }

    @Test fun yearRejectsNonNumericAndRanges() {
        assertNull(CatalogSearchNormalization.normalizeYear("abc"))
        assertNull(CatalogSearchNormalization.normalizeYear("1990-2000"))
        assertNull(CatalogSearchNormalization.normalizeYear("19th century"))
    }

    // --- Year: deterministic reference-year normalization (clock-independent) ---

    @Test fun yearWithFixedReferenceAcceptsLowerBound() {
        assertEquals(1, CatalogSearchNormalization.normalizeYear("1", currentYear = REFERENCE_YEAR))
    }

    @Test fun yearWithFixedReferenceAcceptsReferenceAndNextYear() {
        assertEquals(
            REFERENCE_YEAR,
            CatalogSearchNormalization.normalizeYear(REFERENCE_YEAR.toString(), currentYear = REFERENCE_YEAR),
        )
        assertEquals(
            REFERENCE_YEAR + 1,
            CatalogSearchNormalization.normalizeYear((REFERENCE_YEAR + 1).toString(), currentYear = REFERENCE_YEAR),
        )
    }

    @Test fun yearWithFixedReferenceRejectsZeroNegativeNonNumericAndBeyondNextYear() {
        assertNull(CatalogSearchNormalization.normalizeYear("0", currentYear = REFERENCE_YEAR))
        assertNull(CatalogSearchNormalization.normalizeYear("-500", currentYear = REFERENCE_YEAR))
        assertNull(CatalogSearchNormalization.normalizeYear("abc", currentYear = REFERENCE_YEAR))
        assertNull(CatalogSearchNormalization.normalizeYear((REFERENCE_YEAR + 2).toString(), currentYear = REFERENCE_YEAR))
    }

    // --- Invalid input never falls back to ALL ---

    @Test fun invalidIsbnDoesNotFallBackToAll() {
        val result = CatalogSearchNormalization.normalize(CatalogSearchField.ISBN, "0-306-40615-3")
        assertTrue(result is CatalogSearchValidation.Invalid)
        val invalid = result as CatalogSearchValidation.Invalid
        assertEquals(CatalogSearchField.ISBN, invalid.error.field)
        assertEquals("0-306-40615-3", invalid.error.input)
        assertTrue(invalid.error is CatalogSearchFieldError.InvalidIsbn)
    }

    @Test fun invalidLanguageDoesNotFallBackToAll() {
        val result = CatalogSearchNormalization.normalize(CatalogSearchField.LANGUAGE, "es_ES")
        assertTrue(result is CatalogSearchValidation.Invalid)
        val invalid = result as CatalogSearchValidation.Invalid
        assertEquals(CatalogSearchField.LANGUAGE, invalid.error.field)
        assertTrue(invalid.error is CatalogSearchFieldError.InvalidLanguage)
    }

    @Test fun invalidYearDoesNotFallBackToAll() {
        val result = CatalogSearchNormalization.normalize(CatalogSearchField.YEAR, "9999")
        assertTrue(result is CatalogSearchValidation.Invalid)
        val invalid = result as CatalogSearchValidation.Invalid
        assertEquals(CatalogSearchField.YEAR, invalid.error.field)
        assertTrue(invalid.error is CatalogSearchFieldError.InvalidYear)
    }

    private companion object {
        /** Fixed reference year so boundary tests never depend on the wall clock. */
        const val REFERENCE_YEAR = 2000
    }
}
