package com.example.readingapp.data.catalog

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        assertNotNull(edition.coverUrl)
        assertTrue(edition.files.any { it.mediaType == CatalogFormats.EPUB })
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

    @Test fun publicDomainBookWithoutEpubIsNotImportable() {
        val json = JSONObject(fullBook()).apply { getJSONObject("formats").remove(CatalogFormats.EPUB) }
        assertTrue(GutendexMapper.editionFromJson(source, json).importableFiles().isEmpty())
    }

    @Test fun missingMetadataStaysEmptyInsteadOfFabricated() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject("""{"id":1,"title":"T","formats":{}}"""))
        assertTrue(edition.authors.isEmpty())
        assertTrue(edition.languages.isEmpty())
        assertNull(edition.description)
        assertNull(edition.coverUrl)
        assertNull(edition.downloadCount)
    }

    @Test fun pageMapsResultsAndContinuation() {
        val json = JSONObject("""{"count":100,"next":"https://gutendex.com/books?page=2","results":[{"id":1,"title":"A","formats":{}},{"id":2,"title":"B","formats":{}}]}""")
        val page = GutendexMapper.pageFromJson(source, json)!!
        assertEquals(2, page.editions.size)
        assertEquals("https://gutendex.com/books?page=2", page.nextPage?.token)
    }

    @Test fun pageWithoutNextHasNullContinuation() {
        val json = JSONObject("""{"count":1,"results":[{"id":1,"title":"A","formats":{}}]}""")
        assertNull(GutendexMapper.pageFromJson(source, json)!!.nextPage)
    }

    @Test fun workIdentityMirrorsEditionForGutendex() {
        val edition = GutendexMapper.editionFromJson(source, JSONObject(fullBook()))
        assertEquals(edition.id, edition.toWork().id)
        assertEquals(edition.title, edition.toWork().title)
        assertEquals(edition.authors, edition.toWork().authors)
    }

    private fun fullBook() =
        """{"id":345,"title":"Dracula","authors":[{"name":"Stoker, Bram","birth_year":1847,"death_year":1912}],"summaries":["A Gothic horror novel"],"languages":["en"],"copyright":false,"media_type":"Text","formats":{"application/epub+zip":"https://www.gutenberg.org/ebooks/345.epub3.images","image/jpeg":"https://www.gutenberg.org/cache/epub/345/pg345.cover.medium.jpg","text/html":"https://www.gutenberg.org/ebooks/345.html.images"},"download_count":78131}"""

    private fun bookWithCopyright(copyright: String) =
        """{"id":1,"title":"T","copyright":$copyright,"formats":{"application/epub+zip":"https://example.com/t.epub"}}"""
}
