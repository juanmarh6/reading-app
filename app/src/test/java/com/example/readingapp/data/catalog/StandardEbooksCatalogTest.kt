package com.example.readingapp.data.catalog

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StandardEbooksCatalogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val silentSink = CatalogDebug.Sink { _, _ -> }

    @Test
    fun `exposes source identity, capabilities, and strict UrlPolicy`() {
        val catalog = StandardEbooksCatalog(
            http = localHttpClient(),
            downloadDir = folder.newFolder("dl-caps"),
            debug = silentSink,
            coverHttp = localHttpClient(),
            coverDiskCache = null,
        )

        assertEquals(CatalogSourceId.STANDARD_EBOOKS, catalog.source.id)
        assertEquals("Standard Ebooks", catalog.source.displayName)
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

        val policy = StandardEbooksCatalog.POLICY
        assertEquals(5, policy.maxRedirects)
        assertNull(policy.reject("https://standardebooks.org/ebooks?query=sherlock"))
        assertNull(policy.reject("https://www.standardebooks.org/ebooks/arthur-conan-doyle/the-casebook-of-sherlock-holmes"))
        assertNotNull(policy.reject("http://standardebooks.org/ebooks"))
        assertNotNull(policy.reject("https://standardebooks.org:8443/ebooks"))
        assertNotNull(policy.reject("https://evil.example.com/ebooks"))
        assertNotNull(policy.reject("https://standardebooks.org.evil.com/ebooks"))
        assertNotNull(policy.reject("https://user:pass@standardebooks.org/ebooks"))

        assertEquals(policy, StandardEbooksCatalog.networkConfig().urlPolicy)
        assertNotNull(StandardEbooksCatalog.httpClient())
        assertNotNull(StandardEbooksCatalog.coverHttpClient())
    }

    @Test
    fun `rejects unsupported search fields without network calls`() = runBlocking {
        val requests = AtomicInteger(0)
        withLocalServer({
            requests.incrementAndGet()
            HttpReply(200, ByteArray(0))
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-unsupported"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val isbnQuery = CatalogSearchQuery(CatalogSearchField.ISBN, "9780140449136", CatalogSearchValue.Isbn("9780140449136"))
            val langQuery = CatalogSearchQuery(CatalogSearchField.LANGUAGE, "en", CatalogSearchValue.Language("en"))
            val yearQuery = CatalogSearchQuery(CatalogSearchField.YEAR, "1927", CatalogSearchValue.Year(1927))

            val isbnRes = catalog.search(isbnQuery, null, "req-isbn")
            val langRes = catalog.search(langQuery, null, "req-lang")
            val yearRes = catalog.search(yearQuery, null, "req-year")

            assertEquals(CatalogError.UnsupportedField(CatalogSearchField.ISBN, CatalogSourceId.STANDARD_EBOOKS), (isbnRes as CatalogResult.Failure).error)
            assertEquals(CatalogError.UnsupportedField(CatalogSearchField.LANGUAGE, CatalogSourceId.STANDARD_EBOOKS), (langRes as CatalogResult.Failure).error)
            assertEquals(CatalogError.UnsupportedField(CatalogSearchField.YEAR, CatalogSourceId.STANDARD_EBOOKS), (yearRes as CatalogResult.Failure).error)
            assertEquals(0, requests.get())
        }
    }

    @Test
    fun `parses search HTML, covers, and keeps results for es filter`() = runBlocking {
        val seenTargets = CopyOnWriteArrayList<String>()
        val searchHtml = """
            <!DOCTYPE html>
            <html lang="en-US">
            <body>
            <main class="ebooks">
              <ol class="ebooks-list grid">
                <li typeof="schema:Book" about="/ebooks/arthur-conan-doyle/the-casebook-of-sherlock-holmes">
                  <div class="thumbnail-container">
                    <picture>
                      <source srcset="/images/covers/doyle_casebook-cover@2x.avif 2x, /images/covers/doyle_casebook-cover.avif 1x" type="image/avif"/>
                      <source srcset="/images/covers/doyle_casebook-cover@2x.jpg 2x, /images/covers/doyle_casebook-cover.jpg 1x" type="image/jpeg"/>
                      <img src="/images/covers/doyle_casebook-cover.jpg" alt="" property="schema:image"/>
                    </picture>
                  </div>
                  <p><a href="/ebooks/arthur-conan-doyle/the-casebook-of-sherlock-holmes" property="schema:url"><span property="schema:name">The Casebook of <i>Sherlock</i> &amp; Holmes</span></a></p>
                  <p class="author">
                    <a href="/ebooks/arthur-conan-doyle" typeof="schema:Person" property="schema:author"><span property="schema:name">Arthur Conan Doyle</span></a>
                  </p>
                </li>
                <li about="/ebooks/gilbert-and-sullivan/the-mikado" typeof="schema:Book">
                  <div class="thumbnail-container">
                    <img src="/images/covers/gilbert_mikado-cover@2x.jpg" alt=""/>
                  </div>
                  <p><a href="/ebooks/gilbert-and-sullivan/the-mikado"><span property="schema:name">The Mikado&#8217;s Opera</span></a></p>
                  <p class="author">
                    <a href="/ebooks/w-s-gilbert"><span property="schema:name">W. S. Gilbert</span></a>,
                    <a href="/ebooks/arthur-sullivan"><span property="schema:name">Arthur Sullivan</span></a>
                  </p>
                </li>
                <li typeof="schema:Book" about="/ebooks/jane-austen/pride-and-prejudice">
                  <div class="thumbnail-container">
                    <picture>
                      <source srcset="/images/covers/austen_pride-cover@2x.avif 2x" type="image/avif"/>
                      <img src="/images/covers/austen_pride-cover.jpg" alt=""/>
                    </picture>
                  </div>
                  <p><a href="/ebooks/jane-austen/pride-and-prejudice"><span property="schema:name">Pride and Prejudice</span></a></p>
                  <p class="author"><a href="/ebooks/jane-austen"><span property="schema:name">Jane Austen</span></a></p>
                </li>
              </ol>
              <nav class="pagination">
                <a aria-disabled="true" rel="prev">Back</a>
                <a rel="next" href="/ebooks?query=sherlock&amp;page=2">Next</a>
              </nav>
            </main>
            </body>
            </html>
        """.trimIndent()

        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
        val requestedCovers = CopyOnWriteArrayList<String>()

        withLocalServer({ target ->
            seenTargets.add(target)
            when {
                target.startsWith("/ebooks?") -> HttpReply(200, searchHtml.toByteArray(Charsets.UTF_8), listOf("Content-Type" to "text/html; charset=utf-8"))
                target.startsWith("/images/covers/") -> {
                    requestedCovers.add(target)
                    HttpReply(200, jpegBytes, listOf("Content-Type" to "image/jpeg"))
                }
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-search"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            // Verify languageFilter="es" does NOT filter out English Standard Ebooks results.
            val query = CatalogSearchQuery(
                field = CatalogSearchField.ALL,
                original = "sherlock",
                value = CatalogSearchValue.Text("sherlock"),
                languageFilter = "es",
            )
            val result = (catalog.search(query, null, "req-1") as CatalogResult.Success).value

            assertEquals(listOf("/ebooks?query=sherlock"), seenTargets.toList())
            assertEquals(3, result.works.size)

            val first = result.works[0]
            assertEquals(CatalogSourceId.STANDARD_EBOOKS, first.sourceId)
            assertEquals("arthur-conan-doyle/the-casebook-of-sherlock-holmes", first.id)
            assertEquals("The Casebook of Sherlock & Holmes", first.title)
            assertEquals(listOf(CatalogAuthor("Arthur Conan Doyle")), first.authors)
            assertEquals("en", first.language)
            assertEquals("EPUB", first.formatLabel)
            assertNotNull(first.coverId)
            assertFalse("coverId must be opaque, not a raw URL", first.coverId!!.contains("/images/"))

            val second = result.works[1]
            assertEquals("gilbert-and-sullivan/the-mikado", second.id)
            assertEquals("The Mikado\u2019s Opera", second.title)
            assertEquals(listOf(CatalogAuthor("W. S. Gilbert"), CatalogAuthor("Arthur Sullivan")), second.authors)

            val third = result.works[2]
            assertEquals("jane-austen/pride-and-prejudice", third.id)
            assertEquals("Pride and Prejudice", third.title)

            // Verify cover URL extraction priorities: @2x.jpg from <source>, @2x.jpg from <img>, and .jpg fallback ignoring .avif.
            assertNotNull(catalog.fetchCover(first.coverId!!))
            assertNotNull(catalog.fetchCover(second.coverId!!))
            assertNotNull(catalog.fetchCover(third.coverId!!))
            assertEquals(
                listOf(
                    "/images/covers/doyle_casebook-cover@2x.jpg",
                    "/images/covers/gilbert_mikado-cover@2x.jpg",
                    "/images/covers/austen_pride-cover.jpg",
                ),
                requestedCovers.toList(),
            )

            // Next page token must be opaque.
            assertNotNull(result.nextPage)
            assertFalse("nextPage token must be opaque", result.nextPage!!.token.contains("page=2"))
        }
    }

    @Test
    fun `maps localized GENRE queries to English search terms`() {
        val sciFi = CatalogSearchQuery(CatalogSearchField.GENRE, "ciencia ficcion", CatalogSearchValue.Text("ciencia ficcion"))
        val historical = CatalogSearchQuery(CatalogSearchField.GENRE, "novela historica", CatalogSearchValue.Text("novela historica"))
        val mystery = CatalogSearchQuery(CatalogSearchField.GENRE, "misterio", CatalogSearchValue.Text("misterio"))
        val custom = CatalogSearchQuery(CatalogSearchField.GENRE, "gothic", CatalogSearchValue.Text("gothic"))
        val title = CatalogSearchQuery(CatalogSearchField.TITLE, "Moby Dick", CatalogSearchValue.Text("Moby Dick"))
        val author = CatalogSearchQuery(CatalogSearchField.AUTHOR, "Jane Austen", CatalogSearchValue.Text("Jane Austen"))

        assertEquals("/ebooks?query=science+fiction", StandardEbooksCatalog.buildSearchPath(sciFi))
        assertEquals("/ebooks?query=historical+fiction", StandardEbooksCatalog.buildSearchPath(historical))
        assertEquals("/ebooks?query=mystery", StandardEbooksCatalog.buildSearchPath(mystery))
        assertEquals("/ebooks?query=gothic", StandardEbooksCatalog.buildSearchPath(custom))
        assertEquals("/ebooks?query=Moby+Dick", StandardEbooksCatalog.buildSearchPath(title))
        assertEquals("/ebooks?query=Jane+Austen&page=2", StandardEbooksCatalog.buildSearchPath(author, pageNumber = 2))
    }

    @Test
    fun `follows opaque pagination token and rejects invalid tokens`() = runBlocking {
        val page1Html = """
            <html><body>
            <ol class="ebooks-list">
              <li typeof="schema:Book" about="/ebooks/h-g-wells/the-time-machine">
                <p><a href="/ebooks/h-g-wells/the-time-machine"><span property="schema:name">The Time Machine</span></a></p>
                <p class="author"><a href="/ebooks/h-g-wells"><span property="schema:name">H. G. Wells</span></a></p>
              </li>
            </ol>
            <nav class="pagination">
              <a href="/ebooks?query=wells&amp;page=2" rel="next">Next</a>
            </nav>
            </body></html>
        """.trimIndent()
        val page2Html = """
            <html><body>
            <ol class="ebooks-list">
              <li typeof="schema:Book" about="/ebooks/h-g-wells/the-war-of-the-worlds">
                <p><a href="/ebooks/h-g-wells/the-war-of-the-worlds"><span property="schema:name">The War of the Worlds</span></a></p>
                <p class="author"><a href="/ebooks/h-g-wells"><span property="schema:name">H. G. Wells</span></a></p>
              </li>
            </ol>
            <nav class="pagination">
              <a href="/ebooks?query=wells&amp;page=1" rel="prev">Back</a>
              <a aria-disabled="true" rel="next">Next</a>
            </nav>
            </body></html>
        """.trimIndent()

        val seenTargets = CopyOnWriteArrayList<String>()
        withLocalServer({ target ->
            seenTargets.add(target)
            when (target) {
                "/ebooks?query=wells" -> HttpReply(200, page1Html.toByteArray(Charsets.UTF_8))
                "/ebooks?query=wells&page=2" -> HttpReply(200, page2Html.toByteArray(Charsets.UTF_8))
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-page"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val query = CatalogSearchQuery(CatalogSearchField.AUTHOR, "wells", CatalogSearchValue.Text("wells"))
            val p1 = (catalog.search(query, null, "req-p1") as CatalogResult.Success).value
            assertEquals(listOf("h-g-wells/the-time-machine"), p1.works.map { it.id })
            assertNotNull(p1.nextPage)

            val p2 = (catalog.search(query, p1.nextPage, "req-p2") as CatalogResult.Success).value
            assertEquals(listOf("h-g-wells/the-war-of-the-worlds"), p2.works.map { it.id })
            assertNull("disabled rel=next without href must end pagination", p2.nextPage)
            assertEquals(listOf("/ebooks?query=wells", "/ebooks?query=wells&page=2"), seenTargets.toList())

            // Mismatched query with page token fails closed.
            val otherQuery = CatalogSearchQuery(CatalogSearchField.AUTHOR, "verne", CatalogSearchValue.Text("verne"))
            val mismatch = catalog.search(otherQuery, p1.nextPage, "req-mismatch")
            assertEquals(CatalogError.UnresolvedPage(p1.nextPage!!.token), (mismatch as CatalogResult.Failure).error)

            // Unknown token fails closed.
            val unknown = catalog.search(query, CatalogPage("nonexistent"), "req-unknown")
            assertEquals(CatalogError.UnresolvedPage("nonexistent"), (unknown as CatalogResult.Failure).error)
        }
    }

    @Test
    fun `resolveWork prefers standard epub and extracts description`() = runBlocking {
        val workId = "arthur-conan-doyle/the-casebook-of-sherlock-holmes"
        val epubBytes = minimalValidEpubBytes()
        val detailHtml = """
            <!DOCTYPE html>
            <html lang="en-US">
            <head>
              <meta name="description" content="Fallback meta description."/>
              <meta property="og:image" content="/images/covers/doyle_casebook-cover.jpg"/>
            </head>
            <body>
            <article class="ebook" typeof="schema:Book" about="/ebooks/$workId">
              <header>
                <h1 property="schema:name">The Casebook of Sherlock Holmes</h1>
                <p id="author"><a href="/ebooks/arthur-conan-doyle"><span property="schema:name">Arthur Conan Doyle</span></a></p>
              </header>
              <section id="description">
                <h2>Description</h2>
                <p><i>The Casebook of Sherlock Holmes</i> is the final collection of twelve short stories &amp; mysteries.</p>
                <p>Second paragraph should not replace the first.</p>
              </section>
              <section id="read-free">
                <ul class="download-list">
                  <li><a href="/ebooks/$workId/downloads/arthur-conan-doyle_the-casebook-of-sherlock-holmes.kepub.epub">kepub</a></li>
                  <li><a href="/ebooks/$workId/downloads/arthur-conan-doyle_the-casebook-of-sherlock-holmes_advanced.epub">Advanced epub</a></li>
                  <li><a href="/ebooks/$workId/downloads/arthur-conan-doyle_the-casebook-of-sherlock-holmes.azw3">azw3</a></li>
                  <li><a href="/ebooks/$workId/downloads/arthur-conan-doyle_the-casebook-of-sherlock-holmes.epub">Compatible epub</a></li>
                </ul>
              </section>
            </article>
            </body>
            </html>
        """.trimIndent()

        val downloadedTargets = CopyOnWriteArrayList<String>()
        withLocalServer({ target ->
            when (target) {
                "/ebooks/$workId" -> HttpReply(200, detailHtml.toByteArray(Charsets.UTF_8), listOf("Content-Type" to "text/html; charset=utf-8"))
                "/ebooks/$workId/downloads/arthur-conan-doyle_the-casebook-of-sherlock-holmes.epub" -> {
                    downloadedTargets.add(target)
                    HttpReply(200, epubBytes, listOf("Content-Type" to "application/epub+zip"))
                }
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-resolve"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            // Cold resolveWork without prior search succeeds cleanly.
            val detail = (catalog.resolveWork(workId, "req-res") as CatalogResult.Success).value
            assertEquals(workId, detail.work.id)
            assertEquals("The Casebook of Sherlock Holmes", detail.work.title)
            assertEquals(listOf(CatalogAuthor("Arthur Conan Doyle")), detail.work.authors)

            val edition = detail.editions.single()
            assertEquals(CatalogSourceId.STANDARD_EBOOKS, edition.sourceId)
            assertEquals(CopyrightStatus.PUBLIC_DOMAIN, edition.copyright)
            assertEquals("Standard Ebooks", edition.publisher)
            assertEquals(listOf("en"), edition.languages)
            assertEquals(
                "The Casebook of Sherlock Holmes is the final collection of twelve short stories & mysteries.",
                edition.description,
            )
            assertNotNull(edition.coverId)

            val location = edition.importableLocations().single()
            assertEquals("EPUB", location.displayLabel)
            assertFalse("location id must be opaque", location.id.contains(".epub"))
            assertEquals(listOf(location), edition.acquirableLocations())

            // Acquire downloads the standard .epub (NOT .kepub.epub or _advanced.epub) and validates it.
            val progressCalls = CopyOnWriteArrayList<Pair<Long, Long?>>()
            val acquired = (catalog.acquire(location) { rec, tot -> progressCalls.add(rec to tot) } as CatalogResult.Success).value
            assertEquals(
                listOf("/ebooks/$workId/downloads/arthur-conan-doyle_the-casebook-of-sherlock-holmes.epub"),
                downloadedTargets.toList(),
            )
            assertEquals(CatalogFormats.EPUB, acquired.mediaType)
            assertEquals(epubBytes.size.toLong(), acquired.bytes)
            assertTrue(acquired.file.isFile)
            assertTrue(progressCalls.isNotEmpty())
        }
    }

    @Test
    fun `selectPreferredEpubHref prefers standard epub and fallbacks`() {
        val withQueryParams = """
            <a href="/ebooks/a/b/downloads/a_b.kepub.epub?source=download">kepub</a>
            <a href="/ebooks/a/b/downloads/a_b_advanced.epub?source=download">advanced</a>
            <a href="/ebooks/a/b/downloads/a_b.epub?source=download">compatible</a>
        """.trimIndent()
        assertEquals(
            "/ebooks/a/b/downloads/a_b.epub?source=download",
            StandardEbooksCatalog.selectPreferredEpubHref(withQueryParams),
        )

        val onlyAdvancedAndKepub = """
            <a href="/ebooks/a/b/downloads/a_b.kepub.epub">kepub</a>
            <a href="/ebooks/a/b/downloads/a_b_advanced.epub">advanced</a>
        """.trimIndent()
        assertEquals(
            "/ebooks/a/b/downloads/a_b_advanced.epub",
            StandardEbooksCatalog.selectPreferredEpubHref(onlyAdvancedAndKepub),
        )

        val onlyKepub = """
            <a href="/ebooks/a/b/downloads/a_b.kepub.epub">kepub</a>
        """.trimIndent()
        assertEquals(
            "/ebooks/a/b/downloads/a_b.kepub.epub",
            StandardEbooksCatalog.selectPreferredEpubHref(onlyKepub),
        )

        val onlyAzw3 = """
            <a href="/ebooks/a/b/downloads/a_b.azw3">azw3</a>
        """.trimIndent()
        assertNull(StandardEbooksCatalog.selectPreferredEpubHref(onlyAzw3))
    }

    @Test
    fun `resolveWork falls back to meta description`() = runBlocking {
        val workId = "mary-shelley/frankenstein"
        val detailHtml = """
            <html>
            <head>
              <meta content="Mary Shelley&apos;s classic gothic novel." name="description"/>
            </head>
            <body>
              <h1 property="schema:name">Frankenstein</h1>
              <p class="author"><span property="schema:name">Mary Shelley</span></p>
              <a href="/ebooks/$workId/downloads/mary-shelley_frankenstein.epub">Download</a>
            </body>
            </html>
        """.trimIndent()

        withLocalServer({ target ->
            if (target == "/ebooks/$workId") {
                HttpReply(200, detailHtml.toByteArray(Charsets.UTF_8))
            } else {
                HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-meta"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val detail = (catalog.resolveWork(workId, "req-meta") as CatalogResult.Success).value
            assertEquals("Mary Shelley's classic gothic novel.", detail.editions.single().description)
        }
    }

    @Test
    fun `acquire rejects invalid EPUB payload and cleans up temp file`() = runBlocking {
        val workId = "herman-melville/moby-dick"
        val dlDir = folder.newFolder("dl-bad-epub")
        val detailHtml = """
            <html><body>
              <h1 property="schema:name">Moby-Dick</h1>
              <a href="/ebooks/$workId/downloads/herman-melville_moby-dick.epub">Download</a>
            </body></html>
        """.trimIndent()
        val bareZipWithoutContainer = writeZipBytes("chapter1.xhtml" to "<html/>")

        withLocalServer({ target ->
            when (target) {
                "/ebooks/$workId" -> HttpReply(200, detailHtml.toByteArray(Charsets.UTF_8))
                "/ebooks/$workId/downloads/herman-melville_moby-dick.epub" ->
                    HttpReply(200, bareZipWithoutContainer, listOf("Content-Type" to "application/epub+zip"))
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = dlDir,
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val detail = (catalog.resolveWork(workId, "req-bad") as CatalogResult.Success).value
            val location = detail.editions.single().importableLocations().single()

            val result = catalog.acquire(location) { _, _ -> }
            assertTrue("bare zip without OCF container.xml must fail EPUB validation", (result as CatalogResult.Failure).error is CatalogError.Parse)
            assertEquals("temp file must be deleted after failed validation", 0, dlDir.listFiles()?.size ?: 0)
        }
    }

    @Test
    fun `rejects unknown location and path traversal workId`() = runBlocking {
        val requests = AtomicInteger(0)
        withLocalServer({
            requests.incrementAndGet()
            HttpReply(200, ByteArray(0))
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-invalid"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val badResolve = catalog.resolveWork("../etc/passwd", "req-trav")
            assertTrue((badResolve as CatalogResult.Failure).error is CatalogError.Parse)

            val badAcquire = catalog.acquire(CatalogLocation("unknown-loc")) { _, _ -> }
            assertEquals(CatalogError.UnresolvedLocation("unknown-loc"), (badAcquire as CatalogResult.Failure).error)
            assertEquals(0, requests.get())
        }
    }

    @Test
    fun `fetchCover coalesces requests, caches to disk, checks magic`() = runBlocking {
        val validJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val coverHits = AtomicInteger(0)
        val cacheDir = folder.newFolder("dl-cover-cache")
        val searchHtml = """
            <html><body>
            <ol class="ebooks-list">
              <li typeof="schema:Book" about="/ebooks/oscar-wilde/the-picture-of-dorian-gray">
                <img src="/images/covers/wilde_dorian-cover@2x.jpg"/>
                <p><a href="/ebooks/oscar-wilde/the-picture-of-dorian-gray"><span property="schema:name">The Picture of Dorian Gray</span></a></p>
                <p class="author"><span property="schema:name">Oscar Wilde</span></p>
              </li>
              <li typeof="schema:Book" about="/ebooks/oscar-wilde/broken-cover">
                <img src="/images/covers/broken-cover.jpg"/>
                <p><a href="/ebooks/oscar-wilde/broken-cover"><span property="schema:name">Broken Cover Book</span></a></p>
                <p class="author"><span property="schema:name">Oscar Wilde</span></p>
              </li>
            </ol>
            </body></html>
        """.trimIndent()

        withLocalServer({ target ->
            when {
                target.startsWith("/ebooks") -> HttpReply(200, searchHtml.toByteArray(Charsets.UTF_8))
                target == "/images/covers/wilde_dorian-cover@2x.jpg" -> {
                    coverHits.incrementAndGet()
                    Thread.sleep(120)
                    HttpReply(200, validJpeg, listOf("Content-Type" to "image/jpeg"))
                }
                target == "/images/covers/broken-cover.jpg" ->
                    HttpReply(200, "<html>not an image</html>".toByteArray(Charsets.UTF_8), listOf("Content-Type" to "text/html"))
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = cacheDir,
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
            )

            val query = CatalogSearchQuery(CatalogSearchField.AUTHOR, "wilde", CatalogSearchValue.Text("wilde"))
            val works = (catalog.search(query, null, "req-c1") as CatalogResult.Success).value.works
            val validCoverId = works[0].coverId!!
            val brokenCoverId = works[1].coverId!!
            assertNotEquals(validCoverId, brokenCoverId)

            val concurrent = coroutineScope {
                val a = async { catalog.fetchCover(validCoverId) }
                val b = async { catalog.fetchCover(validCoverId) }
                listOf(a.await(), b.await())
            }
            assertNotNull(concurrent[0])
            assertNotNull(concurrent[1])
            assertEquals(validJpeg.size, concurrent[0]!!.size)
            assertEquals("concurrent cover requests must coalesce into one fetch", 1, coverHits.get())

            // Non-image HTML response is rejected.
            assertNull(catalog.fetchCover(brokenCoverId))

            // Cold catalog sharing disk cache serves cover with zero additional network requests.
            val coldCatalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = cacheDir,
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
            )
            coldCatalog.search(query, null, "req-c2")
            val fromDisk = coldCatalog.fetchCover(validCoverId)
            assertNotNull(fromDisk)
            assertEquals(validJpeg.size, fromDisk!!.size)
            assertEquals("cold start must hit disk cache", 1, coverHits.get())
        }
    }

    @Test
    fun `handles empty search results and rejects non-HTML response`() = runBlocking {
        withLocalServer({ target ->
            when (target) {
                "/ebooks?query=noresults" -> HttpReply(
                    200,
                    "<html><body><main><p class=\"no-results\">No ebooks matched your filters.</p></main></body></html>".toByteArray(Charsets.UTF_8),
                )
                "/ebooks?query=garbage" -> HttpReply(200, "plain non-html garbage".toByteArray(Charsets.UTF_8))
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = StandardEbooksCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-empty"),
                baseUrl = baseUrl,
                debug = silentSink,
                coverHttp = localHttpClient(),
                coverDiskCache = null,
            )

            val emptyQuery = CatalogSearchQuery(CatalogSearchField.ALL, "noresults", CatalogSearchValue.Text("noresults"))
            val emptyRes = (catalog.search(emptyQuery, null, "req-empty") as CatalogResult.Success).value
            assertTrue(emptyRes.works.isEmpty())
            assertNull(emptyRes.nextPage)

            val garbageQuery = CatalogSearchQuery(CatalogSearchField.ALL, "garbage", CatalogSearchValue.Text("garbage"))
            val garbageRes = catalog.search(garbageQuery, null, "req-garbage")
            assertTrue((garbageRes as CatalogResult.Failure).error is CatalogError.Parse)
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

    private fun minimalValidEpubBytes(): ByteArray = writeZipBytes(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to
            """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
        "OEBPS/content.opf" to
            """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Test EPUB</dc:title><dc:creator>Arthur Conan Doyle</dc:creator><dc:language>en</dc:language></metadata><manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>""",
        "OEBPS/ch1.xhtml" to "<html><body><p>Elementary.</p></body></html>",
    )

    private fun writeZipBytes(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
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
                            307 -> "Temporary Redirect"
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
