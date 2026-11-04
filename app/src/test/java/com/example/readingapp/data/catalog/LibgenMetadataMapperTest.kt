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
 * of an *assumed* flat community record shape, not observed live responses.
 * Their external provenance is **unverified**: no community project, document,
 * version, or commit is pinned (see the ODD's "Fixture provenance" section).
 * No endpoint, mirror, resolver, or live contract is exercised here.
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
    fun providerLinkAndFilenameFieldsNeverBecomeLocations() {
        val record = JSONObject(
            """
            {
              "id": "9",
              "title": "Link fields",
              "mirror": "https://mirror.example.invalid/get.php?md5=abc",
              "mirrors": ["https://other.example.invalid/get.php?md5=abc"],
              "coverurl": "https://covers.example.invalid/9.jpg",
              "filename": "book.epub",
              "extension": "epub"
            }
            """.trimIndent(),
        )
        val edition = LibgenMetadataMapper.editionFromJson(record)

        // Link, cover, and filename fields are not read by the mapper at all.
        assertNull(edition.coverId)
        assertTrue(edition.files.flatMap { it.locations }.isEmpty())
        assertTrue(edition.importableFiles().isEmpty())
        assertTrue(edition.importableLocations().isEmpty())
        assertFalse(edition.toString().contains("example.invalid"))
    }

    @Test
    fun descriptiveTextIsUntrustedProviderContentAndIsNeverALocation() {
        // The narrowed contract: descriptive strings are untrusted display text
        // passed through as reported. They are not sanitized, and a URL inside
        // one is never interpreted as a location or acquisition reference.
        val record = JSONObject(
            """{"id":"10","title":"See https://notes.example.invalid/x","author":"A. Author","extension":"epub"}""",
        )
        val edition = LibgenMetadataMapper.editionFromJson(record)

        assertEquals("See https://notes.example.invalid/x", edition.title)
        assertEquals(listOf("A. Author"), edition.authors.map { it.name })
        assertTrue(edition.files.all { it.locations.isEmpty() })
        assertTrue(edition.importableLocations().isEmpty())
        assertEquals(CopyrightStatus.UNKNOWN, edition.copyright)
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
    fun numericIdentitiesArePreservedExactlyBeyondDoublePrecision() {
        // 2^53 + 1 is not representable as a double; a lossy intermediate would
        // silently return 9007199254740992 and could merge distinct records.
        val beyondDoublePrecision =
            LibgenMetadataMapper.workFromJson(JSONObject("""{"id":9007199254740993,"title":"exact"}"""))

        assertEquals("9007199254740993", beyondDoublePrecision.id)

        // Long.MAX_VALUE is the largest identity this source may declare.
        val largest =
            LibgenMetadataMapper.workFromJson(JSONObject("""{"id":9223372036854775807,"title":"largest"}"""))

        assertEquals("9223372036854775807", largest.id)
    }

    @Test
    fun overflowingAndNonIntegralNumericIdentitiesFailClosed() {
        val invalidRecords = listOf(
            // Above Long.MAX_VALUE: must be rejected, never saturated to the maximum.
            """{"id":9223372036854775808,"title":"above long max"}""",
            """{"id":-9223372036854775809,"title":"below long min"}""",
            // Fractional beyond double precision: must be rejected, never truncated.
            """{"id":1.0000000000000000001,"title":"fractional beyond double"}""",
            // Exponent form that only resolves to an out-of-range integer.
            """{"id":1e19,"title":"exponent overflow"}""",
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
    fun editionIdentityUsesTheSameExactNumericParsing() {
        val edition =
            LibgenMetadataMapper.editionFromJson(JSONObject("""{"id":9007199254740993,"title":"exact"}"""))

        assertEquals("9007199254740993", edition.id)
        assertEquals("9007199254740993", edition.workId)
        assertEquals("9007199254740993", edition.identifiers.single().value)

        assertThrows(LibgenMetadataMapper.MalformedIdException::class.java) {
            LibgenMetadataMapper.editionFromJson(
                JSONObject("""{"id":9223372036854775808,"title":"overflow"}"""),
            )
        }
        assertThrows(LibgenMetadataMapper.MalformedIdException::class.java) {
            LibgenMetadataMapper.editionFromJson(
                JSONObject("""{"id":1.0000000000000000001,"title":"fractional"}"""),
            )
        }
    }

    @Test
    fun directDoubleIdentitiesAreExactOnlyUpToDoublePrecision() {
        // The largest integer a Double represents exactly is 2^53 - 1.
        assertEquals(
            "9007199254740991",
            LibgenMetadataMapper.workFromJson(
                JSONObject().put("id", 9007199254740991.0).put("title", "safe boundary"),
            ).id,
        )
        assertEquals(
            "345",
            LibgenMetadataMapper.workFromJson(
                JSONObject().put("id", 345.0).put("title", "integral"),
            ).id,
        )

        // 2^53 is integral but no longer exact. The reviewed identity below is
        // stored exactly as a Double, yet its canonical decimal form is
        // 1000000000000000100, so accepting either would rename a record.
        listOf(9007199254740992.0, 1000000000000000128.0).forEach { id ->
            assertThrows(
                "direct Double identity must fail closed: $id",
                LibgenMetadataMapper.MalformedIdException::class.java,
            ) {
                LibgenMetadataMapper.workFromJson(
                    JSONObject().put("id", id).put("title", "unsafe"),
                )
            }
        }
    }

    @Test
    fun directFloatIdentitiesAreExactOnlyUpToFloatPrecision() {
        // The largest integer a Float represents exactly is 2^24 - 1.
        assertEquals(
            "16777215",
            LibgenMetadataMapper.workFromJson(
                JSONObject().put("id", 16777215f).put("title", "safe boundary"),
            ).id,
        )
        assertThrows(
            "direct Float identity must fail closed: 16777216",
            LibgenMetadataMapper.MalformedIdException::class.java,
        ) {
            LibgenMetadataMapper.workFromJson(
                JSONObject().put("id", 16777216f).put("title", "unsafe"),
            )
        }
    }

    @Test
    fun editionIdentityPathRejectsUnsafeDirectDoublesToo() {
        assertEquals(
            "345",
            LibgenMetadataMapper.editionFromJson(
                JSONObject().put("id", 345.0).put("title", "integral"),
            ).id,
        )
        assertThrows(LibgenMetadataMapper.MalformedIdException::class.java) {
            LibgenMetadataMapper.editionFromJson(
                JSONObject().put("id", 1000000000000000128.0).put("title", "unsafe"),
            )
        }
    }

    @Test
    fun nonFiniteAndOutOfRangeDirectFloatingNumbersAreRejected() {
        // org.json refuses to store a non-finite number, so this contract is
        // asserted against the converter the required-id path delegates to.
        val exactPositiveLong = LibgenMetadataMapper::class.java
            .getDeclaredMethod("exactPositiveLong", Number::class.java)
            .apply { isAccessible = true }

        listOf(
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
            Float.NaN,
            Float.POSITIVE_INFINITY,
            -3.0,
            0.0,
            1.5,
            1e19,
        ).forEach { value ->
            assertNull(
                "floating value must not yield an identity: $value",
                exactPositiveLong.invoke(LibgenMetadataMapper, value),
            )
        }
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
