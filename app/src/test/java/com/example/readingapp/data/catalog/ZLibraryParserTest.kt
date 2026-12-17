package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZLibraryParserTest {

    @Test
    fun `parseLoginResponse extracts session tokens, profile, and quota`() {
        val json = """
            {
              "success": 1,
              "user": {
                "id": 42019,
                "email": "alice@example.com",
                "name": "Alice &amp; Bob",
                "remix_userkey": "abc123token",
                "downloads_today": 3,
                "downloads_limit": 10
              }
            }
        """.trimIndent()

        val result = ZLibraryParser.parseLoginResponse(json, mirrorDomain = "https://z-lib.fo")
        assertTrue(result is ZLibraryParser.ZLibraryAuthResult.Success)
        val session = (result as ZLibraryParser.ZLibraryAuthResult.Success).session
        assertTrue(session.isAuthenticated)
        assertEquals("42019", session.userId)
        assertEquals("abc123token", session.userKey)
        assertEquals("alice@example.com", session.email)
        assertEquals("Alice & Bob", session.name)
        assertEquals("https://z-lib.fo", session.domain)
        assertEquals(3, session.downloadsToday)
        assertEquals(10, session.downloadsLimit)
        assertEquals(7, session.downloadsRemaining)
    }

    @Test
    fun `parseLoginResponse classifies incorrect password error`() {
        val json = """{"success":0,"error":"Incorrect email or password"}"""

        val result = ZLibraryParser.parseLoginResponse(json)
        assertTrue(result is ZLibraryParser.ZLibraryAuthResult.Failure)
        val failure = result as ZLibraryParser.ZLibraryAuthResult.Failure
        assertTrue(failure.isInvalidCredentials)
        assertEquals("Incorrect email or password", failure.message)
    }

    @Test
    fun `parseSearchResponse parses books, unescapes entities, filters placeholder covers, and handles pagination`() {
        val json = """
            {
              "success": 1,
              "books": [
                {
                  "id": 128370132,
                  "hash": "1cc817",
                  "title": "Dune &amp; Messiah",
                  "author": "Frank Herbert, Brian Herbert",
                  "year": 1965,
                  "publisher": "Chilton Books",
                  "language": "Spanish",
                  "extension": "EPUB",
                  "filesize": 1572864,
                  "filesizeString": "1.5 MB",
                  "cover": "https://s3proxy.cdn-zlib.sk/covers300/book.jpg",
                  "identifier": "9780441172719, 0441172717",
                  "pages": 412,
                  "md5": "965c101ab9528b4aaf229a794eae26fb",
                  "sha256": "a7f8d32ca92215d7fcdc8e3f6ddee73cebf4c1653d387802ee38606979e11427"
                },
                {
                  "id": 222,
                  "hash": "abc999",
                  "title": "No Cover Book",
                  "author": "Anon",
                  "year": 0,
                  "extension": "pdf",
                  "filesize": 20480,
                  "cover": "https://z-lib.fo/img/cover-not-exists.png"
                }
              ],
              "pagination": {
                "current": 1,
                "total_pages": 4
              }
            }
        """.trimIndent()

        val page = ZLibraryParser.parseSearchResponse(json, requestedPage = 1)
        assertEquals(2, page.items.size)
        assertEquals(1, page.currentPage)
        assertEquals(4, page.totalPages)
        assertTrue(page.hasNextPage)

        val first = page.items[0]
        assertEquals("128370132:1cc817", first.workId)
        assertEquals("Dune & Messiah", first.title)
        assertEquals(listOf("Frank Herbert", "Brian Herbert"), first.authors)
        assertEquals("1965", first.year)
        assertEquals("Chilton Books", first.publisher)
        assertEquals(listOf("es"), first.languageCodes)
        assertEquals("epub", first.extension)
        assertEquals(1572864L, first.sizeBytes)
        assertEquals("1.5 MB", first.sizeLabel)
        assertEquals("https://s3proxy.cdn-zlib.sk/covers300/book.jpg", first.coverUrl)
        assertEquals(listOf("9780441172719", "0441172717"), first.isbns)
        assertEquals("412", first.pages)

        val second = page.items[1]
        assertNull(second.year)
        assertNull(second.coverUrl)
        assertEquals("20 KB", second.sizeLabel)
    }

    @Test
    fun `parseBookDetailResponse strips HTML tags from description`() {
        val json = """
            {
              "success": 1,
              "book": {
                "id": 99,
                "hash": "deadbeef",
                "title": "Clean Architecture",
                "author": "Robert C. Martin",
                "description": "<p>First paragraph &amp; intro.</p><p>Second <b>bold</b> line.<br/>Third line.</p>",
                "extension": "epub"
              }
            }
        """.trimIndent()

        val book = ZLibraryParser.parseBookDetailResponse(json)
        assertEquals("First paragraph & intro.\n\nSecond bold line.\nThird line.", book?.description)
    }

    @Test
    fun `parseFileDownloadResponse handles success, daily limit, and auth error`() {
        val okJson = """
            {
              "success": 1,
              "file": {
                "downloadLink": "https://dl.cdn-zlib.sk/files/book.epub?sig=1",
                "extension": "epub",
                "description": "Dune",
                "author": "Frank Herbert",
                "allowDownload": true
              }
            }
        """.trimIndent()
        val ok = ZLibraryParser.parseFileDownloadResponse(okJson)
        assertTrue(ok is ZLibraryParser.ZLibraryFileLinkResult.Success)
        assertEquals("https://dl.cdn-zlib.sk/files/book.epub?sig=1", (ok as ZLibraryParser.ZLibraryFileLinkResult.Success).downloadLink)

        val limitJson = """
            {
              "success": 1,
              "file": {
                "allowDownload": false,
                "disallowDownloadMessage": "Daily limit reached (10 downloads per 24 hours)"
              }
            }
        """.trimIndent()
        val limit = ZLibraryParser.parseFileDownloadResponse(limitJson)
        assertTrue(limit is ZLibraryParser.ZLibraryFileLinkResult.Failure)
        assertTrue((limit as ZLibraryParser.ZLibraryFileLinkResult.Failure).isLimitReached)
        assertFalse(limit.isAuthError)

        val authJson = """{"success":0,"error":"Please login"}"""
        val auth = ZLibraryParser.parseFileDownloadResponse(authJson)
        assertTrue(auth is ZLibraryParser.ZLibraryFileLinkResult.Failure)
        assertTrue((auth as ZLibraryParser.ZLibraryFileLinkResult.Failure).isAuthError)
    }

    @Test
    fun `toZLibraryLanguageParam maps supported ISO codes`() {
        assertEquals("spanish", ZLibraryParser.toZLibraryLanguageParam("es"))
        assertEquals("english", ZLibraryParser.toZLibraryLanguageParam("EN"))
        assertNull(ZLibraryParser.toZLibraryLanguageParam(null))
        assertNull(ZLibraryParser.toZLibraryLanguageParam("unknown"))
    }
}
