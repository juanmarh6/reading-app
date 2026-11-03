package com.example.readingapp.data.catalog

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the pure, fixture-backed LibGen metadata mapper.
 *
 * Fixtures under `app/src/test/resources/catalog/libgen/` are **representative**
 * of a documented community JSON shape (flat book objects), not observed live
 * responses. No endpoint, mirror, resolver, or live contract is exercised here.
 */
class LibgenMetadataMapperTest {

    @Test
    fun fixturePageMapsEveryRecordToAWorkSummary() {
        val works = LibgenMetadataMapper.worksFromJson(bookRecords())

        assertEquals(3, works.size)
        assertEquals(listOf("1588523", "2048311", "77"), works.map { it.id })
        assertEquals(
            listOf(
                "Clean Code: A Handbook of Agile Software Craftsmanship",
                "Structure and Interpretation of Computer Programs",
                "Untitled Draft",
            ),
            works.map { it.title },
        )
        assertTrue(works.all { it.sourceId == LibgenMetadataMapper.SOURCE_ID })
    }

    @Test
    fun fullRecordNormalizesMetadataWithoutFabrication() {
        val edition = LibgenMetadataMapper.editionFromJson(bookRecords().getJSONObject(0))

        assertEquals("1588523", edition.id)
        assertEquals("1588523", edition.workId)
        assertEquals("Clean Code: A Handbook of Agile Software Craftsmanship", edition.title)
        assertEquals(listOf("Robert C. Martin"), edition.authors.map { it.name })
        assertEquals("Prentice Hall", edition.publisher)
        assertEquals("2008", edition.year)
        assertEquals(listOf("en"), edition.languages)
        assertEquals(listOf(CatalogIdentifier(IdentifierScheme.OTHER, "1588523")), edition.identifiers)
        assertNull(edition.description)
        assertNull(edition.coverId)
        assertNull(edition.downloadCount)
        assertEquals(edition.id, edition.toWork().id)
        assertEquals(edition.title, edition.toWork().title)
    }

    @Test
    fun declaredEpubAvailabilityIsReportedButNeverAcquirable() {
        val edition = LibgenMetadataMapper.editionFromJson(bookRecords().getJSONObject(0))
        val availability = LibgenMetadataMapper.availabilityFromJson(bookRecords().getJSONObject(0))

        assertEquals("epub", availability.declaredExtension)
        assertEquals(CatalogFormats.EPUB, availability.mediaType)
        assertTrue(availability.supportedByApp)
        assertEquals("4 Mb", availability.declaredSize)
        assertEquals("0f2c6e3b8a1d4f5c9b7a6d3e2f1a0b9c", availability.md5)
        assertEquals(listOf(CatalogFormats.EPUB), edition.files.map { it.mediaType })
        assertEquals("0f2c6e3b8a1d4f5c9b7a6d3e2f1a0b9c", edition.files.single().hash)

        // Rights are unreported by this source: unknown, no jurisdiction claim.
        assertEquals(CopyrightStatus.UNKNOWN, edition.copyright)
        assertNull(edition.rightsJurisdiction)
        assertFalse(edition.rightsAreJurisdictionLimited)

        // No resolver/link stage exists, so nothing is importable or acquirable.
        assertTrue(edition.files.all { it.locations.isEmpty() })
        assertTrue(edition.importableFiles().isEmpty())
        assertTrue(edition.importableLocations().isEmpty())
    }

    @Test
    fun providerLinkFieldsNeverLeakIntoNormalizedModels() {
        val record = bookRecords().getJSONObject(0)
        val edition = LibgenMetadataMapper.editionFromJson(record)

        assertNull(edition.coverId)
        assertTrue(edition.files.flatMap { it.locations }.isEmpty())
        val rendered = edition.toString()
        assertFalse("mirror/cover URLs must never reach normalized models", rendered.contains("://"))
        assertFalse(rendered.contains("mirror.example.invalid"))
        assertFalse(rendered.contains("covers.example.invalid"))
    }

    @Test
    fun malformedOrMissingIdentitiesFailInsteadOfFabricatingAPlaceholder() {
        val invalidRecords = listOf(
            """{"title":"no id"}""",
            """{"id":null,"title":"json null id"}""",
            """{"id":"","title":"blank id"}""",
            """{"id":"abc","title":"non numeric id"}""",
            """{"id":"12a","title":"partially numeric id"}""",
            """{"id":0,"title":"zero id"}""",
            """{"id":-3,"title":"negative id"}""",
            """{"id":1.5,"title":"fractional id"}""",
            """{"id":true,"title":"boolean id"}""",
            """{"id":[1],"title":"array id"}""",
            """{"id":{"value":1},"title":"object id"}""",
        )

        invalidRecords.forEach { body ->
            assertThrows(
                "record should fail closed: $body",
                LibgenMetadataMapper.MalformedIdException::class.java,
            ) {
                LibgenMetadataMapper.workFromJson(JSONObject(body))
            }
        }
    }

    @Test
    fun integralIdentitiesAreCanonicalizedWithoutPlaceholders() {
        val numeric = LibgenMetadataMapper.workFromJson(JSONObject("""{"id":345,"title":"numeric"}"""))
        val padded = LibgenMetadataMapper.workFromJson(JSONObject("""{"id":" 00345 ","title":"padded"}"""))

        assertEquals("345", numeric.id)
        assertEquals("345", padded.id)
        assertEquals(numeric.identityKey, padded.identityKey)
    }

    @Test
    fun unsupportedPageElementFailsClosedWithItsIndex() {
        val page = JSONArray("""[{"id":"1","title":"ok"},42,{"id":"3","title":"other"}]""")

        val failure = assertThrows(LibgenMetadataMapper.MalformedRecordException::class.java) {
            LibgenMetadataMapper.worksFromJson(page)
        }

        assertEquals(1, failure.index)
    }

    @Test
    fun missingAndBlankOptionalFieldsStayEmpty() {
        val record = bookRecords().getJSONObject(2)
        val edition = LibgenMetadataMapper.editionFromJson(record)
        val availability = LibgenMetadataMapper.availabilityFromJson(record)

        assertEquals("77", edition.id)
        assertEquals("Untitled Draft", edition.title)
        assertTrue(edition.authors.isEmpty())
        assertTrue(edition.languages.isEmpty())
        assertNull(edition.publisher)
        assertNull(edition.year)
        assertTrue(edition.files.isEmpty())
        assertEquals(CopyrightStatus.UNKNOWN, edition.copyright)
        assertTrue(edition.importableFiles().isEmpty())
        assertTrue(edition.importableLocations().isEmpty())

        assertNull(availability.declaredExtension)
        assertNull(availability.mediaType)
        assertFalse(availability.supportedByApp)
        assertNull(availability.declaredSize)
        assertNull(availability.md5)
    }

    @Test
    fun unverifiedLanguageNamesAndMalformedHashesAreNotGuessed() {
        val record = bookRecords().getJSONObject(1)
        val edition = LibgenMetadataMapper.editionFromJson(record)
        val availability = LibgenMetadataMapper.availabilityFromJson(record)

        // "English" is a language name, not a code; it is not reverse-mapped.
        assertTrue(edition.languages.isEmpty())
        assertEquals("1985", edition.year)
        assertEquals("pdf", availability.declaredExtension)
        assertEquals("application/pdf", availability.mediaType)
        assertFalse(availability.supportedByApp)
        assertNull(availability.md5)
        assertEquals(listOf("application/pdf"), edition.files.map { it.mediaType })
        assertTrue(edition.files.all { it.locations.isEmpty() })
    }

    @Test
    fun uppercaseDeclaredExtensionIsNormalized() {
        val record = singleRecord()
        val availability = LibgenMetadataMapper.availabilityFromJson(record)
        val edition = LibgenMetadataMapper.editionFromJson(record)

        assertEquals("345", edition.id)
        assertEquals("1897", edition.year)
        assertEquals(listOf("en"), edition.languages)
        assertEquals("epub", availability.declaredExtension)
        assertEquals(CatalogFormats.EPUB, availability.mediaType)
        assertTrue(availability.supportedByApp)
        assertEquals("0123456789abcdef0123456789abcdef", availability.md5)
        assertEquals("0123456789abcdef0123456789abcdef", edition.files.single().hash)
    }

    @Test
    fun everyStructuredQueryRepresentationIsUnverifiedNeverAll() {
        val fields = CatalogSearchField.values().toList()

        assertEquals(6, fields.size)
        assertTrue(LibgenMetadataMapper.SEARCH_FIELDS.supportedFields.isEmpty())
        fields.forEach { field ->
            assertFalse("$field must be reported unsupported, never rewritten", LibgenMetadataMapper.SEARCH_FIELDS.supports(field))
        }
        // Combined ALL semantics are also refused rather than used as a fallback.
        assertFalse(LibgenMetadataMapper.SEARCH_FIELDS.supports(CatalogSearchField.ALL))
    }

    private fun bookRecords(): JSONArray =
        JSONArray(readFixture("book-records-representative.json"))

    private fun readFixture(name: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("catalog/libgen/$name")) {
            "missing fixture catalog/libgen/$name"
        }.bufferedReader().use { it.readText() }

    @Suppress("unused")
    private fun singleRecord(): JSONObject = JSONObject(readFixture("single-record-representative.json"))
}
