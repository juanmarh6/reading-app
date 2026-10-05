package com.example.readingapp.data.catalog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GutendexMappingTest {
    private val source = CatalogSource(CatalogSourceId.GUTENDEX, "Gutendex")

    @Test fun mapsFullBookToNormalizedEdition() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(fullBook()))
        assertEquals("345", edition.id)
        assertEquals("345", edition.workId)
        assertEquals("Dracula", edition.title)
        assertEquals(listOf("Stoker, Bram"), edition.authors.map { it.name })
        assertEquals(1847, edition.authors.single().birthYear)
        assertEquals(1912, edition.authors.single().deathYear)
        assertEquals(listOf("en"), edition.languages)
        assertEquals(CopyrightStatus.PUBLIC_DOMAIN, edition.copyright)
        assertEquals(IdentifierScheme.GUTENBERG_ID, edition.identifiers.single().scheme)
        assertEquals("345", edition.identifiers.single().value)
        assertNull(edition.publisher)
        assertNull(edition.year)
        assertTrue(edition.description!!.contains("Gothic"))
        assertEquals(78131, edition.downloadCount)
        assertNotNull(edition.coverId)
        assertFalse("cover id must be opaque, not a URL", edition.coverId!!.startsWith("http"))
        assertFalse(edition.coverId!!.contains("://"))
        assertTrue(edition.files.any { it.mediaType == CatalogFormats.EPUB })
    }

    @Test fun filesExposeOpaqueLocationsNotUrls() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(fullBook()))
        val epub = edition.files.first { it.mediaType == CatalogFormats.EPUB }
        assertEquals(1, epub.locations.size)
        val location = epub.locations.single()
        // Opaque: the id must not look like (or contain) a URL.
        assertTrue(location.id.isNotBlank())
        assertTrue(!location.id.startsWith("http"))
        assertTrue(!location.id.contains("://"))
        assertTrue(!location.id.contains("gutenberg.org"))
    }

    @Test fun locationIdIsEditionScopedOpaqueAndDeterministic() {
        val url = "https://www.gutenberg.org/ebooks/345.epub3.images"
        val sourceId = CatalogSourceId.GUTENDEX
        val first = GutendexMapper.locationId(sourceId, "345", url)
        val second = GutendexMapper.locationId(sourceId, "345", url)
        assertEquals(first, second)
        // The same URL under a different edition must never share an id.
        assertTrue(first != GutendexMapper.locationId(sourceId, "999", url))
        // The same edition+url under a different source stays distinct.
        assertTrue(first != GutendexMapper.locationId(CatalogSourceId("other"), "345", url))
        assertFalse(first.startsWith("http"))
        assertFalse(first.contains("://"))
    }

    @Test fun distinctEditionsSharingUrlHaveDistinctOpaqueLocationIds() {
        val sharedUrl = "https://www.gutenberg.org/ebooks/shared.epub"
        val copyrighted = GutendexMapper.editionFromJson(source, JSONObject(bookWithCopyrightAndUrl("1", "true", sharedUrl)))
        val publicDomain = GutendexMapper.editionFromJson(source, JSONObject(bookWithCopyrightAndUrl("2", "false", sharedUrl)))
        val restrictedId = copyrighted.files.first { it.mediaType == CatalogFormats.EPUB }.locations.single().id
        val eligibleId = publicDomain.files.first { it.mediaType == CatalogFormats.EPUB }.locations.single().id
        assertTrue("same URL across editions must not share a location id", restrictedId != eligibleId)
        assertTrue(!restrictedId.contains("://"))
        assertTrue(!eligibleId.contains("://"))
    }

    @Test fun copyrightTrueMapsToCopyrightedAndIsNotImportable() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(bookWithCopyright("true")))
        assertEquals(CopyrightStatus.COPYRIGHTED, edition.copyright)
        assertNull(edition.rightsJurisdiction)
        assertTrue(!edition.rightsAreJurisdictionLimited)
        assertTrue(edition.importableFiles().isEmpty())
    }

    @Test fun missingCopyrightMapsToUnknownAndIsNotImportable() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(bookWithCopyright("null")))
        assertEquals(CopyrightStatus.UNKNOWN, edition.copyright)
        assertNull(edition.rightsJurisdiction)
        assertTrue(!edition.rightsAreJurisdictionLimited)
        assertTrue(edition.importableFiles().isEmpty())
    }

    @Test fun publicDomainIsUsScopedAndJurisdictionLimited() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(fullBook()))
        assertEquals(CopyrightStatus.PUBLIC_DOMAIN, edition.copyright)
        assertEquals("US", edition.rightsJurisdiction)
        assertTrue(edition.rightsAreJurisdictionLimited)
        // Still importable, but the jurisdiction scope is preserved for the UI.
        assertEquals(listOf(CatalogFormats.EPUB), edition.importableFiles().map { it.mediaType })
    }

    @Test fun onlyPublicDomainEpubIsImportable() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(fullBook()))
        assertEquals(listOf(CatalogFormats.EPUB), edition.importableFiles().map { it.mediaType })
    }

    @Test fun importableLocationsAreOpaqueEpubLocationsOnly() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(fullBook()))
        val locations = edition.importableLocations()
        assertEquals(1, locations.size)
        assertTrue(locations.all { !it.id.contains("://") })
    }

    @Test fun publicDomainBookWithoutEpubIsNotImportable() {
        val json = JSONObject(fullBook()).apply { getJSONObject("formats").remove(CatalogFormats.EPUB) }
        assertTrue(GutendexMapper.editionFromJson(source, json).importableFiles().isEmpty())
    }

    @Test fun missingMetadataStaysEmptyInsteadOfFabricated() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject("""{"id":1,"title":"T","formats":{}}"""))
        assertTrue(edition.authors.isEmpty())
        assertTrue(edition.languages.isEmpty())
        assertNull(edition.description)
        assertNull(edition.coverId)
        assertNull(edition.downloadCount)
    }

    @Test fun pageMapsWorksAndOpaqueContinuation() {
        val json = JSONObject("""{"count":100,"next":"https://gutendex.com/books?page=2","results":[{"id":1,"title":"A","formats":{}},{"id":2,"title":"B","formats":{}}]}""")
        val page = GutendexMapper.pageFromJson(source, json)
        assertEquals(2, page.works.size)
        assertEquals(listOf("A", "B"), page.works.map { it.title })
        // The raw URL stays adapter-internal; the adapter registers it under an opaque token.
        assertEquals("https://gutendex.com/books?page=2", page.nextUrl)
        val token = GutendexMapper.pageToken(page.nextUrl!!)
        assertFalse(token.startsWith("http"))
        assertFalse(token.contains("://"))
        assertFalse(token.contains("gutendex.com"))
    }

    @Test fun pageWithoutNextHasNullContinuation() {
        val json = JSONObject("""{"count":1,"results":[{"id":1,"title":"A","formats":{}}]}""")
        assertNull(GutendexMapper.pageFromJson(source, json).nextUrl)
    }

    @Test fun pageWithoutResultsThrowsInsteadOfEmptySuccess() {
        val json = JSONObject("""{"detail":"unavailable"}""")
        assertThrows(GutendexMapper.MissingResultsException::class.java) {
            GutendexMapper.pageFromJson(source, json)
        }
    }

    @Test fun emptyResultsIsASuccessfulEmptyPage() {
        val json = JSONObject("""{"count":0,"results":[]}""")
        val page = GutendexMapper.pageFromJson(source, json)
        assertTrue(page.works.isEmpty())
        assertNull(page.nextUrl)
    }

    @Test fun pageTokenIsOpaqueAndDeterministic() {
        val url = "https://gutendex.com/books?page=2"
        val first = GutendexMapper.pageToken(url)
        val second = GutendexMapper.pageToken(url)
        assertEquals(first, second)
        assertFalse(first.startsWith("http"))
        assertFalse(first.contains("://"))
        assertTrue(first != GutendexMapper.pageToken("https://gutendex.com/books?page=3"))
        // Page tokens are namespaced so they cannot collide with location ids.
        assertTrue(first != GutendexMapper.locationId(CatalogSourceId.GUTENDEX, "1", url))
    }

    @Test fun workSummaryCarriesIdentityButNoFiles() {
        val json = JSONObject("""{"id":345,"title":"Dracula","authors":[{"name":"Stoker, Bram"}]}""")
        val work = GutendexMapper.workFromJson(source, json)
        assertEquals("345", work.id)
        assertEquals("Dracula", work.title)
        assertEquals(listOf("Stoker, Bram"), work.authors.map { it.name })
        assertEquals(source.id, work.sourceId)
    }

    @Test fun workIdentityMirrorsEditionForGutendex() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(fullBook()))
        assertEquals(edition.id, edition.toWork().id)
        assertEquals(edition.title, edition.toWork().title)
        assertEquals(edition.authors, edition.toWork().authors)
    }

    @Test fun workMissingIdThrowsMalformedId() {
        assertThrows(GutendexMapper.MalformedIdException::class.java) {
            GutendexMapper.workFromJson(source, JSONObject("""{"title":"T"}"""))
        }
    }

    @Test fun workNonPositiveIdThrowsMalformedId() {
        assertThrows(GutendexMapper.MalformedIdException::class.java) {
            GutendexMapper.workFromJson(source, JSONObject("""{"id":0,"title":"T"}"""))
        }
        assertThrows(GutendexMapper.MalformedIdException::class.java) {
            GutendexMapper.workFromJson(source, JSONObject("""{"id":-5,"title":"T"}"""))
        }
    }

    @Test fun workNonNumericIdThrowsMalformedId() {
        assertThrows(GutendexMapper.MalformedIdException::class.java) {
            GutendexMapper.workFromJson(source, JSONObject("""{"id":"345","title":"T"}"""))
        }
    }

    @Test fun editionMissingIdThrowsMalformedId() {
        assertThrows(GutendexMapper.MalformedIdException::class.java) {
            GutendexMapper.editionFromJson(source, JSONObject("""{"title":"T","formats":{}}"""))
        }
    }

    @Test fun pageWithMalformedIdRecordThrowsMalformedId() {
        val json = JSONObject("""{"results":[{"id":1,"title":"A"},{"title":"missing id"}]}""")
        assertThrows(GutendexMapper.MalformedIdException::class.java) {
            GutendexMapper.pageFromJson(source, json)
        }
    }

    @Test fun pageTokenIsQueryBoundAndOpaque() {
        val url = "https://gutendex.com/books?page=2"
        val forAlice = GutendexMapper.pageToken("alice", url)
        val forDracula = GutendexMapper.pageToken("dracula", url)
        assertEquals(forAlice, GutendexMapper.pageToken("alice", url))
        assertTrue(forAlice != forDracula)
        assertFalse(forAlice.startsWith("http"))
        assertFalse(forAlice.contains("://"))
        assertTrue(forAlice != GutendexMapper.pageToken(url))
    }

    private fun fullBook() =
        """{"id":345,"title":"Dracula","authors":[{"name":"Stoker, Bram","birth_year":1847,"death_year":1912}],"summaries":["A Gothic horror novel"],"languages":["en"],"copyright":false,"media_type":"Text","formats":{"application/epub+zip":"https://www.gutenberg.org/ebooks/345.epub3.images","image/jpeg":"https://www.gutenberg.org/cache/epub/345/pg345.cover.medium.jpg","text/html":"https://www.gutenberg.org/ebooks/345.html.images"},"download_count":78131}"""

    private fun bookWithCopyright(copyright: String) =
        """{"id":1,"title":"T","copyright":$copyright,"formats":{"application/epub+zip":"https://example.com/t.epub"}}"""

    private fun bookWithCopyrightAndUrl(id: String, copyright: String, url: String) =
        """{"id":$id,"title":"T","copyright":$copyright,"formats":{"application/epub+zip":"$url"}}"""
}
