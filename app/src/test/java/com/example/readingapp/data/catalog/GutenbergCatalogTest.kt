package com.example.readingapp.data.catalog

import com.example.readingapp.data.EpubBookParser
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GutenbergCatalogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val silentSink = CatalogDebug.Sink { _, _ -> }

    @Test
    fun `advertises Gutenberg capabilities and enforces strict HTTPS UrlPolicy`() {
        val catalog = GutenbergCatalog(
            http = GutenbergCatalog.httpClient(),
            downloadDir = folder.newFolder("gutenberg-caps"),
            debug = silentSink,
        )

        assertEquals(CatalogSourceId.GUTENBERG, catalog.source.id)
        assertEquals("Project Gutenberg", catalog.source.displayName)
        assertTrue(catalog.capabilities.search)
        assertTrue(catalog.capabilities.resolve)
        assertTrue(catalog.capabilities.acquire)
        assertEquals(setOf(CatalogFormats.EPUB), catalog.capabilities.supportedFormats)
        assertEquals(
            setOf(
                CatalogSearchField.ALL,
                CatalogSearchField.TITLE,
                CatalogSearchField.AUTHOR,
                CatalogSearchField.GENRE,
            ),
            catalog.capabilities.searchFields.supportedFields,
        )

        // Production URL policy checks
        assertNull(GutenbergCatalog.POLICY.reject("https://www.gutenberg.org/ebooks/search/?query=quijote"))
        assertNull(GutenbergCatalog.POLICY.reject("https://gutenberg.org/ebooks/2000.epub3.images"))
        assertNull(GutenbergCatalog.POLICY.reject("https://aleph.gutenberg.org/cache/epub/2000/pg2000.cover.medium.jpg"))
        assertNotNull(GutenbergCatalog.POLICY.reject("http://www.gutenberg.org/ebooks/2000"))
        assertNotNull(GutenbergCatalog.POLICY.reject("https://www.gutenberg.org:8443/ebooks/2000"))
        assertNotNull(GutenbergCatalog.POLICY.reject("https://gutendex.com/books?search=quijote"))
        assertNotNull(GutenbergCatalog.POLICY.reject("https://evilgutenberg.org/ebooks/2000"))
        assertNotNull(GutenbergCatalog.POLICY.reject("https://user:pass@www.gutenberg.org/ebooks/2000"))
        assertEquals(5, GutenbergCatalog.POLICY.maxRedirects)
        assertNotNull(GutenbergCatalog.coverHttpClient())
    }

    @Test
    fun `builds Gutenberg search queries for ALL, TITLE, AUTHOR, GENRE, and languageFilter`() {
        val allQuery = CatalogSearchQuery(CatalogSearchField.ALL, "Don Quijote", CatalogSearchValue.Text("Don Quijote"))
        assertEquals("Don Quijote", GutenbergCatalog.buildGutenbergQuery(allQuery))

        val allSpanish = CatalogSearchQuery(CatalogSearchField.ALL, "Don Quijote", CatalogSearchValue.Text("Don Quijote"), languageFilter = "es")
        assertEquals("Don Quijote l.es", GutenbergCatalog.buildGutenbergQuery(allSpanish))

        val singleTitle = CatalogSearchQuery(CatalogSearchField.TITLE, "Quijote", CatalogSearchValue.Text("Quijote"))
        assertEquals("t.Quijote", GutenbergCatalog.buildGutenbergQuery(singleTitle))

        val multiTitle = CatalogSearchQuery(CatalogSearchField.TITLE, "Don Quijote", CatalogSearchValue.Text("Don Quijote"), languageFilter = "es")
        assertEquals("""t."Don Quijote" l.es""", GutenbergCatalog.buildGutenbergQuery(multiTitle))

        val singleAuthor = CatalogSearchQuery(CatalogSearchField.AUTHOR, "Cervantes", CatalogSearchValue.Text("Cervantes"), languageFilter = "es")
        assertEquals("a.Cervantes l.es", GutenbergCatalog.buildGutenbergQuery(singleAuthor))

        val multiAuthor = CatalogSearchQuery(CatalogSearchField.AUTHOR, "Miguel de Cervantes", CatalogSearchValue.Text("Miguel de Cervantes"), languageFilter = "fr")
        assertEquals("""a."Miguel de Cervantes" l.fr""", GutenbergCatalog.buildGutenbergQuery(multiAuthor))

        // Single-word matched genre uses s.<term>
        val fantasyEs = CatalogSearchQuery(CatalogSearchField.GENRE, "fantasy", CatalogSearchValue.Text("fantasy"), languageFilter = "es")
        assertEquals("s.fantasia l.es", GutenbergCatalog.buildGutenbergQuery(fantasyEs))

        // Multi-word matched genre uses plain term
        val scifiEn = CatalogSearchQuery(CatalogSearchField.GENRE, "scifi", CatalogSearchValue.Text("scifi"), languageFilter = "en")
        assertEquals("science fiction l.en", GutenbergCatalog.buildGutenbergQuery(scifiEn))

        val romanceEs = CatalogSearchQuery(CatalogSearchField.GENRE, "romance", CatalogSearchValue.Text("romance"), languageFilter = "es")
        assertEquals("novela romantica l.es", GutenbergCatalog.buildGutenbergQuery(romanceEs))

        // Unmatched raw genre: single-word uses s.<term>, multi-word uses plain term
        val rawSingle = CatalogSearchQuery(CatalogSearchField.GENRE, "gothic", CatalogSearchValue.Text("gothic"), languageFilter = "en")
        assertEquals("s.gothic l.en", GutenbergCatalog.buildGutenbergQuery(rawSingle))

        val rawMulti = CatalogSearchQuery(CatalogSearchField.GENRE, "gothic fiction", CatalogSearchValue.Text("gothic fiction"), languageFilter = "en")
        assertEquals("gothic fiction l.en", GutenbergCatalog.buildGutenbergQuery(rawMulti))

        // Search path includes submit_search=Go%21 and optional start_index
        val pathPage1 = GutenbergCatalog.buildSearchPath(multiTitle)
        assertTrue(pathPage1.startsWith("/ebooks/search/?query="))
        assertTrue(pathPage1.endsWith("&submit_search=Go%21"))
        assertFalse(pathPage1.contains("start_index"))

        val pathPage2 = GutenbergCatalog.buildSearchPath(multiTitle, startIndex = 26)
        assertTrue(pathPage2.endsWith("&submit_search=Go%21&start_index=26"))
        val decodedQuery = URLDecoder.decode(
            pathPage2.substringAfter("query=").substringBefore("&"),
            Charsets.UTF_8.name(),
        )
        assertEquals("""t."Don Quijote" l.es""", decodedQuery)
    }

    @Test
    fun `rejects unsupported search fields without network traffic`() = runBlocking {
        val requests = AtomicInteger(0)
        withLocalServer({ _ ->
            requests.incrementAndGet()
            HttpReply(200, ByteArray(0))
        }) { baseUrl ->
            val catalog = GutenbergCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-unsupported"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val isbnQuery = CatalogSearchQuery(CatalogSearchField.ISBN, "9780140449136", CatalogSearchValue.Isbn("9780140449136"))
            val langQuery = CatalogSearchQuery(CatalogSearchField.LANGUAGE, "es", CatalogSearchValue.Language("es"))
            val yearQuery = CatalogSearchQuery(CatalogSearchField.YEAR, "1605", CatalogSearchValue.Year(1605))

            assertTrue((catalog.search(isbnQuery, null, "req-isbn") as CatalogResult.Failure).error is CatalogError.UnsupportedField)
            assertTrue((catalog.search(langQuery, null, "req-lang") as CatalogResult.Failure).error is CatalogError.UnsupportedField)
            assertTrue((catalog.search(yearQuery, null, "req-year") as CatalogResult.Failure).error is CatalogError.UnsupportedField)
            assertEquals(0, requests.get())
        }
    }

    @Test
    fun `parses booklink HTML with Spanish titles, HTML entities, download counts, covers, and pagination`() {
        val html = """
            <!DOCTYPE html>
            <html>
            <body>
            <ul class="results">
              <li class="statusline">
                <div class="padded">
                  <span>Displaying results 1-25</span>
                  <span class="links">
                    <a title="Go to the next page of results." accesskey="+" href="/ebooks/search/?query=quijote&amp;submit_search=Go%21&amp;start_index=26">Next</a>
                  </span>
                </div>
              </li>
              <li class="booklink">
                <a class="link" href="/ebooks/2000" accesskey="1">
                  <span class="cell leftcell with-cover">
                    <img class="cover-thumb" src="/cache/epub/2000/pg2000.cover.small.jpg" alt="">
                  </span>
                  <span class="cell content">
                    <span class="title">Don Quijote (Spanish)</span>
                    <span class="subtitle">Miguel de Cervantes Saavedra</span>
                    <span class="extra">12021 downloads</span>
                  </span>
                </a>
              </li>
              <li class="booklink">
                <a class="link" href="/ebooks/135" accesskey="2">
                  <span class="cell leftcell with-cover">
                    <img src="/cache/epub/135/pg135.cover.small.jpg" class="cover-thumb" alt="">
                  </span>
                  <span class="cell content">
                    <span class="title">Les Mis&eacute;rables &amp; Co. (French)</span>
                    <span class="subtitle">Victor Hugo</span>
                    <span class="extra">4,532 downloads</span>
                  </span>
                </a>
              </li>
              <li class="booklink">
                <a class="link" href="/ebooks/11" accesskey="3">
                  <span class="cell leftcell without-cover"></span>
                  <span class="cell content">
                    <span class="title">Alice&#39;s Adventures &#x2014; Espa&#241;a (Illustrated)</span>
                    <span class="extra">1 download</span>
                  </span>
                </a>
              </li>
            </ul>
            </body>
            </html>
        """.trimIndent()

        val parsed = GutenbergCatalog.parseSearchPage(html, currentStartIndex = 1)
        assertNotNull(parsed)
        assertEquals(26, parsed!!.nextStartIndex)
        assertEquals(3, parsed.books.size)

        val quijote = parsed.books[0]
        assertEquals("2000", quijote.id)
        assertEquals("Don Quijote", quijote.title)
        assertEquals(listOf("Miguel de Cervantes Saavedra"), quijote.authors)
        assertEquals("es", quijote.language)
        assertEquals(12021, quijote.downloadCount)
        assertEquals("/cache/epub/2000/pg2000.cover.medium.jpg", quijote.coverPathOrUrl)

        val miserables = parsed.books[1]
        assertEquals("135", miserables.id)
        assertEquals("Les Misérables & Co.", miserables.title)
        assertEquals(listOf("Victor Hugo"), miserables.authors)
        assertEquals("fr", miserables.language)
        assertEquals(4532, miserables.downloadCount)
        assertEquals("/cache/epub/135/pg135.cover.medium.jpg", miserables.coverPathOrUrl)

        val alice = parsed.books[2]
        assertEquals("11", alice.id)
        assertEquals("Alice's Adventures — España (Illustrated)", alice.title)
        assertTrue(alice.authors.isEmpty())
        assertNull(alice.language)
        assertEquals(1, alice.downloadCount)
        assertEquals("/cache/epub/11/pg11.cover.medium.jpg", alice.coverPathOrUrl)

        // Ensure no double-unescaping for &amp;lt;
        assertEquals("&lt;tag&gt;", GutenbergCatalog.decodeHtmlEntities("&amp;lt;tag&amp;gt;"))
    }

    @Test
    fun `detects pagination via rel=next and statusline higher start_index, and stops on last page`() {
        val relNextHtml = """
            <html><head><link rel="next" href="/ebooks/search/?query=poe&amp;start_index=51"></head>
            <body><ul><li class="booklink"><a href="/ebooks/932"><span class="title">The Fall</span></a></li></ul></body></html>
        """.trimIndent()
        assertEquals(51, GutenbergCatalog.parseSearchPage(relNextHtml, currentStartIndex = 26)?.nextStartIndex)

        val statuslineOnlyHtml = """
            <html><body>
            <ul>
              <li class="statusline">
                <a href="/ebooks/search/?query=poe&amp;start_index=1">Prev</a>
                <a href="/ebooks/search/?query=poe&amp;start_index=51">More</a>
                <a href="/ebooks/search/?query=poe&amp;start_index=76">Later</a>
              </li>
              <li class="booklink"><a href="/ebooks/932"><span class="title">The Fall</span></a></li>
            </ul>
            </body></html>
        """.trimIndent()
        assertEquals(51, GutenbergCatalog.parseSearchPage(statuslineOnlyHtml, currentStartIndex = 26)?.nextStartIndex)

        val lastPageHtml = """
            <html><body>
            <ul>
              <li class="statusline">
                <a href="/ebooks/search/?query=poe&amp;start_index=1">Prev</a>
                <a href="/ebooks/search/?query=poe&amp;start_index=26">Prev2</a>
              </li>
              <li class="booklink"><a href="/ebooks/932"><span class="title">The Fall</span></a></li>
            </ul>
            </body></html>
        """.trimIndent()
        assertNull(GutenbergCatalog.parseSearchPage(lastPageHtml, currentStartIndex = 51)?.nextStartIndex)

        // Valid empty HTML page returns empty results; non-HTML garbage returns null (Parse error)
        val emptyPage = GutenbergCatalog.parseSearchPage("<html><body><p>No records found.</p></body></html>")
        assertNotNull(emptyPage)
        assertTrue(emptyPage!!.books.isEmpty())
        assertNull(emptyPage.nextStartIndex)

        assertNull(GutenbergCatalog.parseSearchPage("plain garbage not html"))
    }

    @Test
    fun `end-to-end search, pagination, zero-roundtrip resolve, and replay protection`() = runBlocking {
        val seenTargets = CopyOnWriteArrayList<String>()

        withLocalServer({ target ->
            seenTargets.add(target)
            when {
                target.contains("start_index=26") -> HttpReply(
                    status = 200,
                    body = """
                        <html><body>
                        <ul class="results">
                          <li class="statusline">
                            <a title="Go to the previous page of results." href="/ebooks/search/?query=quijote&amp;start_index=1">Prev</a>
                          </li>
                          <li class="booklink">
                            <a class="link" href="/ebooks/2001">
                              <span class="title">Novelas Ejemplares (Spanish)</span>
                              <span class="subtitle">Miguel de Cervantes</span>
                              <span class="extra">890 downloads</span>
                            </a>
                          </li>
                        </ul>
                        </body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target.startsWith("/ebooks/search/") -> HttpReply(
                    status = 200,
                    body = """
                        <html><body>
                        <ul class="results">
                          <li class="statusline">
                            <a title="Go to the next page of results." href="/ebooks/search/?query=quijote&amp;submit_search=Go%21&amp;start_index=26">Next</a>
                          </li>
                          <li class="booklink">
                            <a class="link" href="/ebooks/2000">
                              <img class="cover-thumb" src="/cache/epub/2000/pg2000.cover.small.jpg">
                              <span class="title">Don Quijote (Spanish)</span>
                              <span class="subtitle">Miguel de Cervantes Saavedra</span>
                              <span class="extra">12021 downloads</span>
                            </a>
                          </li>
                        </ul>
                        </body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = GutenbergCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-e2e"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Quijote", CatalogSearchValue.Text("Quijote"), languageFilter = "es")
            val page1 = (catalog.search(query, null, "req-p1") as CatalogResult.Success).value
            assertEquals(1, page1.works.size)
            val work = page1.works.single()
            assertEquals("2000", work.id)
            assertEquals("Don Quijote", work.title)
            assertEquals("EPUB", work.formatLabel)
            assertEquals("es", work.language)
            assertNotNull(work.coverId)
            assertFalse(work.coverId!!.contains("http"))

            val nextPage = page1.nextPage
            assertNotNull(nextPage)
            assertFalse("page token must be opaque, not a URL", nextPage!!.token.contains("http") || nextPage.token.contains("start_index"))

            // Resolve cached work requires 0 extra network calls
            val hitsBeforeResolve = seenTargets.size
            val detail = (catalog.resolveWork("2000", "req-resolve") as CatalogResult.Success).value
            assertEquals("resolveWork must not perform extra HTTP round-trips", hitsBeforeResolve, seenTargets.size)

            val edition = detail.editions.single()
            assertEquals(CopyrightStatus.PUBLIC_DOMAIN, edition.copyright)
            assertEquals("US", edition.rightsJurisdiction)
            assertEquals(12021, edition.downloadCount)
            assertEquals(listOf("es"), edition.languages)
            assertEquals(listOf(CatalogIdentifier(IdentifierScheme.GUTENBERG_ID, "2000")), edition.identifiers)
            assertEquals(1, edition.importableLocations().size)
            assertEquals(1, edition.acquirableLocations().size)

            // Resolve uncached numeric Gutenberg ID also succeeds with 0 network calls
            val directDetail = (catalog.resolveWork("1342", "req-direct") as CatalogResult.Success).value
            assertEquals(hitsBeforeResolve, seenTargets.size)
            assertEquals("1342", directDetail.editions.single().id)
            assertEquals(CopyrightStatus.PUBLIC_DOMAIN, directDetail.editions.single().copyright)
            assertEquals(1, directDetail.editions.single().importableLocations().size)

            // Invalid uncached work ID fails cleanly
            assertTrue((catalog.resolveWork("not-numeric", "req-bad-id") as CatalogResult.Failure).error is CatalogError.Parse)
            assertTrue((catalog.resolveWork("0", "req-zero-id") as CatalogResult.Failure).error is CatalogError.Parse)

            // Pagination page 2
            val page2 = (catalog.search(query, nextPage, "req-p2") as CatalogResult.Success).value
            assertEquals(listOf("2001"), page2.works.map { it.id })
            assertNull(page2.nextPage)
            assertTrue(seenTargets.last().contains("start_index=26"))

            // Continuation token cannot be replayed against a different query
            val otherQuery = CatalogSearchQuery(CatalogSearchField.TITLE, "Other", CatalogSearchValue.Text("Other"))
            val replay = catalog.search(otherQuery, nextPage, "req-replay")
            assertTrue((replay as CatalogResult.Failure).error is CatalogError.UnresolvedPage)
        }
    }

    @Test
    fun `acquire falls back from epub3 404 to epub images and validates EPUB`() = runBlocking {
        val epubBytes = minimalValidEpubBytes()
        val requestedPaths = CopyOnWriteArrayList<String>()

        withLocalServer({ target ->
            requestedPaths.add(target)
            when (target) {
                "/ebooks/2000.epub3.images" -> HttpReply(404, "Not found".toByteArray())
                "/ebooks/2000.epub.images" -> HttpReply(
                    status = 200,
                    body = epubBytes,
                    headers = listOf("Content-Type" to "application/epub+zip"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val downloadDir = folder.newFolder("dl-fallback-404")
            val catalog = GutenbergCatalog(
                http = localHttpClient(),
                downloadDir = downloadDir,
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val detail = (catalog.resolveWork("2000", "req-r") as CatalogResult.Success).value
            val location = detail.editions.single().importableLocations().single()

            val progressUpdates = CopyOnWriteArrayList<Pair<Long, Long?>>()
            val acquired = (catalog.acquire(location) { received, total ->
                progressUpdates.add(received to total)
            } as CatalogResult.Success).value

            assertEquals(listOf("/ebooks/2000.epub3.images", "/ebooks/2000.epub.images"), requestedPaths)
            assertEquals(CatalogFormats.EPUB, acquired.mediaType)
            assertEquals(epubBytes.size.toLong(), acquired.bytes)
            assertTrue(acquired.file.isFile)
            EpubBookParser.requireValidEpub(acquired.file)
            assertTrue(progressUpdates.isNotEmpty())
        }
    }

    @Test
    fun `acquire falls back to epub noimages when earlier payloads are invalid or 404 and cleans up bad temp files`() = runBlocking {
        val validEpub = minimalValidEpubBytes()
        val bareZip = bareZipWithoutContainerBytes()
        val requestedPaths = CopyOnWriteArrayList<String>()

        withLocalServer({ target ->
            requestedPaths.add(target)
            when (target) {
                "/ebooks/42.epub3.images" -> HttpReply(
                    status = 200,
                    body = bareZip,
                    headers = listOf("Content-Type" to "application/epub+zip"),
                )
                "/ebooks/42.epub.images" -> HttpReply(
                    status = 200,
                    body = "<html><body>Rate limited</body></html>".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                "/ebooks/42.epub.noimages" -> HttpReply(
                    status = 200,
                    body = validEpub,
                    headers = listOf("Content-Type" to "application/epub+zip"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val downloadDir = folder.newFolder("dl-fallback-noimages")
            val catalog = GutenbergCatalog(
                http = localHttpClient(),
                downloadDir = downloadDir,
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val location = (catalog.resolveWork("42", "req-r42") as CatalogResult.Success)
                .value.editions.single().importableLocations().single()

            val acquired = (catalog.acquire(location) { _, _ -> } as CatalogResult.Success).value
            assertEquals(
                listOf("/ebooks/42.epub3.images", "/ebooks/42.epub.images", "/ebooks/42.epub.noimages"),
                requestedPaths,
            )
            assertTrue(acquired.file.isFile)
            EpubBookParser.requireValidEpub(acquired.file)

            // Only the single valid downloaded EPUB file should remain in downloadDir
            val remaining = downloadDir.listFiles().orEmpty().filter { it.isFile }
            assertEquals(listOf(acquired.file), remaining)
        }
    }

    @Test
    fun `acquire rejects invalid EPUB across all fallbacks, cleans temp files, and rejects unknown locations`() = runBlocking {
        val bareZip = bareZipWithoutContainerBytes()

        withLocalServer({ _ ->
            HttpReply(
                status = 200,
                body = bareZip,
                headers = listOf("Content-Type" to "application/epub+zip"),
            )
        }) { baseUrl ->
            val downloadDir = folder.newFolder("dl-invalid-all")
            val catalog = GutenbergCatalog(
                http = localHttpClient(),
                downloadDir = downloadDir,
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val unresolved = catalog.acquire(CatalogLocation("unknown-loc")) { _, _ -> }
            assertTrue((unresolved as CatalogResult.Failure).error is CatalogError.UnresolvedLocation)

            val location = (catalog.resolveWork("99", "req-r99") as CatalogResult.Success)
                .value.editions.single().importableLocations().single()

            val failure = catalog.acquire(location) { _, _ -> } as CatalogResult.Failure
            assertTrue(failure.error is CatalogError.Parse)
            assertEquals(
                "no corrupt temp files should remain after failed acquisition",
                0,
                downloadDir.listFiles().orEmpty().count { it.isFile },
            )
        }
    }

    @Test
    fun `fetchCover validates bytes, deduplicates, and caches on disk`() = runBlocking {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val coverHits = AtomicInteger(0)
        val requestedCovers = CopyOnWriteArrayList<String>()

        withLocalServer({ target ->
            when {
                target.startsWith("/ebooks/search/") -> HttpReply(
                    status = 200,
                    body = """
                        <html><body><ul>
                          <li class="booklink">
                            <a href="/ebooks/2000">
                              <img class="cover-thumb" src="/cache/epub/2000/pg2000.cover.small.jpg">
                              <span class="title">Don Quijote</span>
                            </a>
                          </li>
                          <li class="booklink">
                            <a href="/ebooks/2001">
                              <img class="cover-thumb" src="/cache/epub/2001/pg2001.cover.small.jpg">
                              <span class="title">Bad Cover Book</span>
                            </a>
                          </li>
                        </ul></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html"),
                )
                target == "/cache/epub/2000/pg2000.cover.medium.jpg" -> {
                    requestedCovers.add(target)
                    coverHits.incrementAndGet()
                    Thread.sleep(40)
                    HttpReply(200, fakeJpeg, listOf("Content-Type" to "image/jpeg"))
                }
                target == "/cache/epub/2001/pg2001.cover.medium.jpg" -> {
                    requestedCovers.add(target)
                    HttpReply(200, "not-an-image".toByteArray(), listOf("Content-Type" to "image/jpeg"))
                }
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val cacheDir = folder.newFolder("gutenberg-cover-cache")
            val diskCache = CatalogCoverDiskCache(cacheDir)
            val catalog = GutenbergCatalog(
                http = localHttpClient(),
                downloadDir = cacheDir,
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = diskCache,
            )

            val query = CatalogSearchQuery(CatalogSearchField.ALL, "Quijote", CatalogSearchValue.Text("Quijote"))
            val works = (catalog.search(query, null, "req-c1") as CatalogResult.Success).value.works
            val goodCoverId = works[0].coverId!!
            val badCoverId = works[1].coverId!!

            // Concurrent fetches coalesce into a single HTTP request to the upgraded medium cover URL
            val results = coroutineScope {
                val a = async { catalog.fetchCover(goodCoverId) }
                val b = async { catalog.fetchCover(goodCoverId) }
                listOf(a.await(), b.await())
            }
            assertNotNull(results[0])
            assertArrayEquals(fakeJpeg, results[0])
            assertArrayEquals(fakeJpeg, results[1])
            assertEquals(1, coverHits.get())
            assertTrue(requestedCovers.contains("/cache/epub/2000/pg2000.cover.medium.jpg"))

            // Invalid magic bytes are rejected
            assertNull(catalog.fetchCover(badCoverId))

            // New instance sharing disk cache serves cover with 0 additional network calls
            val coldCatalog = GutenbergCatalog(
                http = localHttpClient(),
                downloadDir = cacheDir,
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = CatalogCoverDiskCache(cacheDir),
            )
            coldCatalog.search(query, null, "req-c2")
            val fromDisk = coldCatalog.fetchCover(goodCoverId)
            assertNotNull(fromDisk)
            assertArrayEquals(fakeJpeg, fromDisk)
            assertEquals("cold start must hit disk cache with zero network requests", 1, coverHits.get())
        }
    }

    private data class HttpReply(
        val status: Int,
        val body: ByteArray,
        val headers: List<Pair<String, String>> = emptyList(),
    )

    private fun localHttpClient(): CatalogHttpClient = CatalogHttpClient(
        CatalogNetworkConfig(
            connectTimeoutMs = 3_000,
            readTimeoutMs = 5_000,
            urlPolicy = UrlPolicy(
                allowedSchemes = setOf("http"),
                allowedHosts = setOf("127.0.0.1"),
                allowedPorts = null,
            ),
            retryPolicy = CatalogRetryPolicy(maxAttempts = 1, backoffMs = 0),
        ),
        debug = silentSink,
    )

    private fun minimalValidEpubBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray(Charsets.US_ASCII))
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
                    .toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zip.write(
                """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Don Quijote</dc:title><dc:creator>Cervantes</dc:creator><dc:language>es</dc:language></metadata><manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>"""
                    .toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write("<html><body><p>En un lugar de la Mancha...</p></body></html>".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private fun bareZipWithoutContainerBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("index.html"))
            zip.write("<html><body>Not an EPUB</body></html>".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    private suspend fun withLocalServer(handler: (String) -> HttpReply, block: suspend (String) -> Unit) {
        val server = ServerSocket(0)
        val port = server.localPort
        val acceptThread = Thread {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                Thread {
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val requestLine = reader.readLine() ?: return@use
                        val target = requestLine.split(' ').getOrNull(1) ?: "/"
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val reply = handler(target)
                        val reason = when (reply.status) {
                            200 -> "OK"
                            302 -> "Found"
                            404 -> "Not Found"
                            503 -> "Service Unavailable"
                            else -> "Status"
                        }
                        val head = buildString {
                            append("HTTP/1.1 ").append(reply.status).append(' ').append(reason).append("\r\n")
                            append("Content-Length: ").append(reply.body.size).append("\r\n")
                            reply.headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                            append("Connection: close\r\n\r\n")
                        }
                        val out = s.getOutputStream()
                        out.write(head.toByteArray(Charsets.ISO_8859_1))
                        out.write(reply.body)
                        out.flush()
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        try {
            block("http://127.0.0.1:$port")
        } finally {
            runCatching { server.close() }
            acceptThread.join(2_000)
        }
    }
}
