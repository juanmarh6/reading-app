package com.example.readingapp.data.catalog

import com.example.readingapp.OpenLibraryHttpTransport
import com.example.readingapp.OpenLibraryUrlPolicy
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LibgenCatalogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val silentSink = CatalogDebug.Sink { _, _ -> }

    @Test
    fun `refuses search, resolve and acquire without disclaimer acceptance and makes zero network requests`() = runBlocking {
        val requests = AtomicInteger(0)
        withLocalServer({ _ ->
            requests.incrementAndGet()
            HttpReply(200, ByteArray(0))
        }) { baseUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-blocked"),
                disclaimerAccepted = { false },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
            )

            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Dune", CatalogSearchValue.Text("Dune"))
            val searchResult = catalog.search(query, null, "req-1")
            val resolveResult = catalog.resolveWork("123", "req-2")
            val acquireResult = catalog.acquire(CatalogLocation("loc-1")) { _, _ -> }

            assertTrue((searchResult as CatalogResult.Failure).error is CatalogError.NotEligible)
            assertTrue((resolveResult as CatalogResult.Failure).error is CatalogError.NotEligible)
            assertTrue((acquireResult as CatalogResult.Failure).error is CatalogError.NotEligible)
            assertEquals("no network call may occur before disclaimer acceptance", 0, requests.get())
        }
    }

    @Test
    fun `end-to-end search, ranking, resolve, and 307-redirected EPUB and PDF acquisition`() = runBlocking {
        val epubBytes = minimalValidEpubBytes()
        val pdfBytes = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
        val epubMd5 = "5f4bd0b00db4564bdbc63740d7ab9092"
        val pdfMd5 = "8b2e666687f8b360eddac7b881fdaf1f"

        withLocalServer({ target ->
            when {
                target.startsWith("/index.php") -> HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th>ID</th><th>Author</th><th>Pub</th><th>Year</th><th>Lang</th><th>Pages</th><th>Size</th><th>Ext</th><th>Mirrors</th></tr>
                          <tr>
                            <td><a href="edition.php?id=101">Mobi Edition</a></td>
                            <td>Cervantes</td><td></td><td>2010</td><td>Spanish</td><td>300</td>
                            <td><a href="/file.php?id=1001">400 kB</a></td><td>mobi</td>
                            <td><a href="/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa">1</a></td>
                          </tr>
                          <tr>
                            <td><a href="edition.php?id=102">PDF Edition</a></td>
                            <td>Cervantes</td><td>Castalia</td><td>2020</td><td>Spanish</td><td>600</td>
                            <td><a href="/file.php?id=1002">2 MB</a></td><td>pdf</td>
                            <td><a href="/ads.php?md5=$pdfMd5">1</a></td>
                          </tr>
                          <tr>
                            <td><a href="edition.php?id=103">EPUB Edition</a></td>
                            <td>Cervantes</td><td>Cátedra</td><td>2023</td><td>Spanish</td><td>580</td>
                            <td><a href="/file.php?id=1003">900 kB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=$epubMd5">1</a></td>
                          </tr>
                        </table>
                        <script>Paginator("paginator_example_top", 2, 25, 1, "/index.php?req=Quijote&res=25&page=");</script>
                        </body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target.startsWith("/json.php") -> HttpReply(
                    status = 200,
                    body = """{"103":{"title":"EPUB Edition","publisher":"Cátedra","year":"2023","commentary":"Edición anotada"}}"""
                        .toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                target.startsWith("/ads.php") -> {
                    val md5 = if (target.contains(pdfMd5)) pdfMd5 else epubMd5
                    HttpReply(
                        status = 200,
                        body = """<html><body><a href="get.php?md5=$md5&amp;key=TESTKEY123"><h2>GET</h2></a></body></html>"""
                            .toByteArray(Charsets.UTF_8),
                        headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                    )
                }
                target.startsWith("/get.php") -> {
                    val location = if (target.contains(pdfMd5)) "/cdn/book.pdf" else "/cdn/book.epub"
                    HttpReply(307, ByteArray(0), listOf("Location" to location))
                }
                target == "/cdn/book.epub" -> HttpReply(
                    status = 200,
                    body = epubBytes,
                    headers = listOf("Content-Type" to "application/octet-stream"),
                )
                target == "/cdn/book.pdf" -> HttpReply(
                    status = 200,
                    body = pdfBytes,
                    headers = listOf("Content-Type" to "application/pdf"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-ok"),
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
            )

            val query = CatalogSearchQuery(CatalogSearchField.ALL, "Quijote", CatalogSearchValue.Text("Quijote"))
            val pageResult = (catalog.search(query, null, "req-search") as CatalogResult.Success).value

            // Ranked EPUB first, then PDF, then unsupported MOBI.
            assertEquals(listOf("1003", "1002", "1001"), pageResult.works.map { it.id })
            assertEquals("EPUB", pageResult.works[0].formatLabel)
            assertEquals("PDF", pageResult.works[1].formatLabel)
            assertEquals("MOBI", pageResult.works[2].formatLabel)
            assertNotNull(pageResult.nextPage)

            // Resolve EPUB edition and verify enriched metadata + opaque location.
            val epubDetail = (catalog.resolveWork("1003", "req-resolve-epub") as CatalogResult.Success).value
            val epubEdition = epubDetail.editions.single()
            assertEquals(CopyrightStatus.UNKNOWN, epubEdition.copyright)
            assertTrue("public-domain-only gate stays empty", epubEdition.importableLocations().isEmpty())
            val epubLocation = epubEdition.acquirableLocations(userOwnershipAttested = true).single()
            assertTrue(epubEdition.description?.contains("Edición anotada") == true)

            // Acquire EPUB through /ads.php -> /get.php -> 307 -> /cdn/book.epub.
            val acquiredEpub = (catalog.acquire(epubLocation) { _, _ -> } as CatalogResult.Success).value
            assertEquals(CatalogFormats.EPUB, acquiredEpub.mediaType)
            assertEquals(epubBytes.size.toLong(), acquiredEpub.bytes)
            assertEquals(epubMd5, acquiredEpub.hash)
            assertTrue(acquiredEpub.file.isFile)

            // Resolve and acquire PDF edition too.
            val pdfEdition = (catalog.resolveWork("1002", "req-resolve-pdf") as CatalogResult.Success).value.editions.single()
            val pdfLocation = pdfEdition.acquirableLocations(userOwnershipAttested = true).single()
            val acquiredPdf = (catalog.acquire(pdfLocation) { _, _ -> } as CatalogResult.Success).value
            assertEquals(CatalogFormats.PDF, acquiredPdf.mediaType)
            assertEquals(pdfBytes.size.toLong(), acquiredPdf.bytes)
            assertTrue(acquiredPdf.file.isFile)

            // Unsupported MOBI edition exposes no acquirable location.
            val mobiEdition = (catalog.resolveWork("1001", "req-resolve-mobi") as CatalogResult.Success).value.editions.single()
            assertTrue(mobiEdition.acquirableLocations(userOwnershipAttested = true).isEmpty())

            // Continuation token cannot be replayed against a different query.
            val otherQuery = CatalogSearchQuery(CatalogSearchField.TITLE, "Other", CatalogSearchValue.Text("Other"))
            val replay = catalog.search(otherQuery, pageResult.nextPage, "req-replay")
            assertTrue((replay as CatalogResult.Failure).error is CatalogError.UnresolvedPage)
        }
    }

    @Test
    fun `fails over to healthy mirror on HTTP 503 and remembers healthy mirror`() = runBlocking {
        val brokenHits = AtomicInteger(0)
        val healthyHits = AtomicInteger(0)

        withLocalServer({ _ ->
            brokenHits.incrementAndGet()
            HttpReply(503, ByteArray(0))
        }) { brokenUrl ->
            withLocalServer({ _ ->
                healthyHits.incrementAndGet()
                val html = """
                    <html><head><title>Library Genesis</title></head><body>
                    <table id="tablelibgen">
                      <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                      <tr>
                        <td><a href="edition.php?id=55">Found Book</a></td>
                        <td>Author</td><td>Pub</td><td>2024</td><td>English</td><td>200</td>
                        <td><a href="/file.php?id=555">1 MB</a></td><td>epub</td>
                        <td><a href="/ads.php?md5=5f4bd0b00db4564bdbc63740d7ab9092">1</a></td>
                      </tr>
                    </table></body></html>
                """.trimIndent().toByteArray(Charsets.UTF_8)
                HttpReply(200, html, listOf("Content-Type" to "text/html; charset=utf-8"))
            }) { healthyUrl ->
                val catalog = LibgenCatalog(
                    http = localHttpClient(),
                    downloadDir = folder.newFolder("dl-failover"),
                    disclaimerAccepted = { true },
                    mirrorBaseUrls = listOf(brokenUrl, healthyUrl),
                    debug = silentSink,
                    enricher = null,
                )

                val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Found", CatalogSearchValue.Text("Found"))
                val first = catalog.search(query, null, "req-f1") as CatalogResult.Success
                assertEquals(1, first.value.works.size)
                assertEquals(1, brokenHits.get())
                assertEquals(1, healthyHits.get())

                // Second search goes straight to healthy mirror without re-hitting the broken one.
                val second = catalog.search(query, null, "req-f2") as CatalogResult.Success
                assertEquals(1, second.value.works.size)
                assertEquals(1, brokenHits.get())
                assertEquals(2, healthyHits.get())
            }
        }
    }

    @Test
    fun `rejects unsupported language field and validates production url policy`() = runBlocking {
        val catalog = LibgenCatalog(
            http = LibgenCatalog.httpClient(),
            downloadDir = folder.newFolder("dl-policy"),
            disclaimerAccepted = { true },
            debug = silentSink,
        )

        val langQuery = CatalogSearchQuery(CatalogSearchField.LANGUAGE, "es", CatalogSearchValue.Language("es"))
        val res = catalog.search(langQuery, null, "req-lang")
        assertTrue((res as CatalogResult.Failure).error is CatalogError.UnsupportedField)

        assertNull(LibgenCatalog.POLICY.reject("https://libgen.vg/index.php?req=test"))
        assertNull(LibgenCatalog.POLICY.reject("https://cdn5.booksdl.lc/get.php?md5=abc&key=123"))
        assertNotNull(LibgenCatalog.POLICY.reject("http://libgen.vg/index.php"))
        assertNotNull(LibgenCatalog.POLICY.reject("https://evil.example.com/get.php"))
        assertNotNull(LibgenCatalog.POLICY.reject("https://evilbooksdl.lc/get.php"))
    }

    @Test
    fun `rejects HTML error body disguised as download and cleans up temp file`() = runBlocking {
        val md5 = "5f4bd0b00db4564bdbc63740d7ab9092"
        val dlDir = folder.newFolder("dl-html-reject")
        withLocalServer({ target ->
            when {
                target.startsWith("/index.php") -> HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=77">Corrupt Download</a></td>
                            <td>Author</td><td></td><td>2022</td><td>English</td><td>100</td>
                            <td><a href="/file.php?id=777">1 MB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=$md5">1</a></td>
                          </tr>
                        </table></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target.startsWith("/ads.php") -> HttpReply(
                    status = 200,
                    body = """<a href="get.php?md5=$md5&key=KEY">GET</a>""".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target.startsWith("/get.php") -> HttpReply(
                    status = 200,
                    body = "<html><body>Key expired</body></html>".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = dlDir,
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
            )

            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Corrupt", CatalogSearchValue.Text("Corrupt"))
            catalog.search(query, null, "r1")
            val edition = (catalog.resolveWork("777", "r2") as CatalogResult.Success).value.editions.single()
            val loc = edition.acquirableLocations(userOwnershipAttested = true).single()

            val acquired = catalog.acquire(loc) { _, _ -> }
            assertTrue((acquired as CatalogResult.Failure).error is CatalogError.Parse)
            assertEquals("temp file must be deleted on rejected payload", 0, dlDir.listFiles()?.size ?: 0)
        }
    }

    @Test
    fun `exposes opaque coverId from 10-cell search and fetches and caches cover bytes`() = runBlocking {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val coverHits = AtomicInteger(0)
        withLocalServer({ target ->
            when {
                target.startsWith("/index.php") -> HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th></th><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=88"><img src="/covers/88_small.jpg"></a></td>
                            <td><a href="edition.php?id=88">Cover Book</a></td>
                            <td>Author</td><td>Pub</td><td>2024</td><td>Spanish</td><td>120</td>
                            <td><a href="/file.php?id=888">500 kB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=5f4bd0b00db4564bdbc63740d7ab9092">1</a></td>
                          </tr>
                        </table></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target == "/covers/88_small.jpg" -> {
                    coverHits.incrementAndGet()
                    HttpReply(200, fakeJpeg, listOf("Content-Type" to "image/jpeg"))
                }
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-cover"),
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
            )

            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Cover", CatalogSearchValue.Text("Cover"))
            val work = (catalog.search(query, null, "req-c1") as CatalogResult.Success).value.works.single()
            assertNotNull(work.coverId)

            val firstBytes = catalog.fetchCover(work.coverId!!)
            val secondBytes = catalog.fetchCover(work.coverId!!)
            assertNotNull(firstBytes)
            assertEquals(fakeJpeg.size, firstBytes!!.size)
            assertEquals(fakeJpeg.size, secondBytes!!.size)
            assertEquals("second fetch should come from cache", 1, coverHits.get())
        }
    }

    @Test
    fun `genre queries route to localized LibGen terms and topic collections with covers enabled`() {
        val romanceEs = LibgenCatalog.buildSearchPath(
            CatalogSearchQuery(CatalogSearchField.GENRE, "Romance", CatalogSearchValue.Text("Romance"), languageFilter = "es"),
        )
        assertTrue(romanceEs.contains("req=novela+romantica"))
        assertTrue(romanceEs.contains("topics%5B%5D=f"))
        assertTrue(romanceEs.contains("covers=on"))

        val romanceEn = LibgenCatalog.buildSearchPath(
            CatalogSearchQuery(CatalogSearchField.GENRE, "Romance", CatalogSearchValue.Text("Romance"), languageFilter = "en"),
        )
        assertTrue(romanceEn.contains("req=romance"))
        assertTrue(romanceEn.contains("topics%5B%5D=f"))

        val eroticEs = LibgenCatalog.buildSearchPath(
            CatalogSearchQuery(CatalogSearchField.GENRE, "Romance erótico", CatalogSearchValue.Text("Romance erótico"), languageFilter = "es"),
        )
        assertTrue(eroticEs.contains("req=novela+erotica"))
        assertTrue(eroticEs.contains("topics%5B%5D=f"))

        val eroticEn = LibgenCatalog.buildSearchPath(
            CatalogSearchQuery(CatalogSearchField.GENRE, "Romance erótico", CatalogSearchValue.Text("Romance erótico"), languageFilter = "en"),
        )
        assertTrue(eroticEn.contains("req=erotic+romance"))
        assertTrue(eroticEn.contains("topics%5B%5D=f"))

        val comicsPath = LibgenCatalog.buildSearchPath(
            CatalogSearchQuery(CatalogSearchField.GENRE, "Cómics", CatalogSearchValue.Text("Cómics"), languageFilter = "es"),
        )
        assertTrue(comicsPath.contains("req=comic"))
        assertTrue(comicsPath.contains("topics%5B%5D=c"))

        val historyPath = LibgenCatalog.buildSearchPath(
            CatalogSearchQuery(CatalogSearchField.GENRE, "Historia", CatalogSearchValue.Text("Historia"), languageFilter = "es"),
        )
        assertTrue(historyPath.contains("req=historia"))
        assertTrue(historyPath.contains("topics%5B%5D=l"))

        val customPath = LibgenCatalog.buildSearchPath(
            CatalogSearchQuery(CatalogSearchField.GENRE, "distopia", CatalogSearchValue.Text("distopia"), languageFilter = "es"),
        )
        assertTrue(customPath.contains("req=distopia"))
        assertTrue(customPath.contains("topics%5B%5D=f"))
        assertTrue(customPath.contains("topics%5B%5D=l"))
    }

    @Test
    fun `language filter keeps only matching language and scans next page when page 1 has too few matches`() = runBlocking {
        val hits = AtomicInteger(0)
        withLocalServer({ target ->
            hits.incrementAndGet()
            if (target.contains("page=2")) {
                HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=201">Dune Edición Español</a></td>
                            <td>Frank Herbert</td><td>Debolsillo</td><td>2021</td><td>Spanish</td><td>700</td>
                            <td><a href="/file.php?id=2001">2 MB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=5f4bd0b00db4564bdbc63740d7ab9092">1</a></td>
                          </tr>
                        </table></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
            } else {
                HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=101">Dune English</a></td>
                            <td>Frank Herbert</td><td>Ace</td><td>2020</td><td>English</td><td>680</td>
                            <td><a href="/file.php?id=1001">2 MB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=8b2e666687f8b360eddac7b881fdaf1f">1</a></td>
                          </tr>
                        </table>
                        <script>Paginator("paginator_example_top", 2, 25, 1, "/index.php?req=Dune&res=25&page=");</script>
                        </body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
            }
        }) { baseUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-lang"),
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
            )

            val esQuery = CatalogSearchQuery(CatalogSearchField.ALL, "Dune", CatalogSearchValue.Text("Dune"), languageFilter = "es")
            val result = (catalog.search(esQuery, null, "req-lang-scan") as CatalogResult.Success).value

            assertEquals(2, hits.get())
            assertEquals(listOf("2001"), result.works.map { it.id })
            assertEquals("Spanish", result.works.single().language)
        }
    }

    @Test
    fun `ranks popular OpenLibrary editions first and falls back to OpenLibrary cover when LibGen cover is 0 bytes`() = runBlocking {
        val validJpeg = ByteArray(300) { idx ->
            when (idx) {
                0 -> 0xFF.toByte()
                1 -> 0xD8.toByte()
                298 -> 0xFF.toByte()
                299 -> 0xD9.toByte()
                else -> 0x20.toByte()
            }
        }
        withLocalServer({ target ->
            when {
                target.startsWith("/index.php") -> HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th></th><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=1"><img src="/fictioncovers/empty.jpg"></a></td>
                            <td><a href="edition.php?id=1">Obscure Self Published Novel</a></td>
                            <td>Unknown Writer</td><td></td><td>2026</td><td>Spanish</td><td>100</td>
                            <td><a href="/file.php?id=11">500 kB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa">1</a></td>
                          </tr>
                          <tr>
                            <td><a href="edition.php?id=2"><img src="/fictioncovers/empty.jpg"></a></td>
                            <td><a href="edition.php?id=2">Cincuenta sombras de Grey</a></td>
                            <td>E. L. James</td><td>Grijalbo</td><td>2012</td><td>Spanish</td><td>540</td>
                            <td><a href="/file.php?id=22">1 MB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=5f4bd0b00db4564bdbc63740d7ab9092">1</a></td>
                          </tr>
                        </table></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                // Reproduces real libgen.vg 0-byte fictioncovers response!
                target == "/fictioncovers/empty.jpg" -> HttpReply(
                    status = 200,
                    body = ByteArray(0),
                    headers = listOf("Content-Type" to "image/jpeg"),
                )
                target.startsWith("/search.json") -> HttpReply(
                    status = 200,
                    body = """
                        {"docs":[
                          {"title":"Cincuenta sombras de Grey","author_name":["E. L. James"],"cover_i":7777,"edition_count":250}
                        ]}
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                target.startsWith("/b/id/7777-M.jpg") -> HttpReply(
                    status = 200,
                    body = validJpeg,
                    headers = listOf("Content-Type" to "image/jpeg"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val port = baseUrl.substringAfterLast(':').toInt()
            val loopbackEnricher = OpenLibraryCatalogEnricher(
                transport = OpenLibraryHttpTransport(
                    urlPolicy = OpenLibraryUrlPolicy(
                        allowedSchemes = setOf("http"),
                        allowedHosts = setOf("127.0.0.1"),
                        allowedDomains = emptySet(),
                        allowedPorts = setOf(port),
                    ),
                    connectTimeoutMs = 2_000,
                    readTimeoutMs = 3_000,
                ),
                baseUrl = baseUrl,
                coversBaseUrl = baseUrl,
            )
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-pop"),
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = loopbackEnricher,
            )

            val query = CatalogSearchQuery(CatalogSearchField.GENRE, "Romance erótico", CatalogSearchValue.Text("Romance erótico"), languageFilter = "es")
            val result = (catalog.search(query, null, "req-pop") as CatalogResult.Success).value

            // Popular edition (edition_count=250) jumps to #1 ahead of obscure 2026 upload.
            assertEquals(listOf("22", "11"), result.works.map { it.id })
            val coverId = result.works.first().coverId
            assertNotNull(coverId)

            // Fetching cover recovers cleanly from LibGen's 0-byte cover via OpenLibrary!
            val coverBytes = catalog.fetchCover(coverId!!)
            assertNotNull(coverBytes)
            assertEquals(validJpeg.size, coverBytes!!.size)
        }
    }

    @Test
    fun `coalesces concurrent cover fetches into a single network request and persists to disk cache`() = runBlocking {
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val coverHits = AtomicInteger(0)
        val cacheDir = folder.newFolder("dl-coalesce")
        withLocalServer({ target ->
            when {
                target.startsWith("/index.php") -> HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th></th><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=99"><img src="/covers/99.jpg"></a></td>
                            <td><a href="edition.php?id=99">Concurrent Cover Book</a></td>
                            <td>Author</td><td>Pub</td><td>2024</td><td>Spanish</td><td>120</td>
                            <td><a href="/file.php?id=999">500 kB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=5f4bd0b00db4564bdbc63740d7ab9092">1</a></td>
                          </tr>
                        </table></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target == "/covers/99.jpg" -> {
                    coverHits.incrementAndGet()
                    Thread.sleep(150)
                    HttpReply(200, fakeJpeg, listOf("Content-Type" to "image/jpeg"))
                }
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = cacheDir,
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
            )

            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Concurrent", CatalogSearchValue.Text("Concurrent"))
            val work = (catalog.search(query, null, "req-co1") as CatalogResult.Success).value.works.single()
            val coverId = work.coverId!!

            val results = coroutineScope {
                val a = async { catalog.fetchCover(coverId) }
                val b = async { catalog.fetchCover(coverId) }
                listOf(a.await(), b.await())
            }
            assertNotNull(results[0])
            assertNotNull(results[1])
            assertEquals("concurrent callers must share one network fetch", 1, coverHits.get())

            // New catalog instance pointing to the same disk cache directory hits disk with 0 network calls!
            val coldCatalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = cacheDir,
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
            )
            coldCatalog.search(query, null, "req-co2")
            val fromDisk = coldCatalog.fetchCover(coverId)
            assertNotNull(fromDisk)
            assertEquals(fakeJpeg.size, fromDisk!!.size)
            assertEquals("cold start should serve cover from disk cache", 1, coverHits.get())
        }
    }

    @Test
    fun `acquire retries transient MySQL max_user_connections overload on same mirror and succeeds`() = runBlocking {
        val md5 = "e7c75dc2964ce80c19cb69140aae8614"
        val validEpub = minimalValidEpubBytes()
        val adsCalls = AtomicInteger(0)
        withLocalServer({ target ->
            when {
                target.startsWith("/index.php") -> HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=91">Dune</a></td>
                            <td>Frank Herbert</td><td>Nova</td><td>1965</td><td>Spanish</td><td>600</td>
                            <td><a href="/file.php?id=911">1 MB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=$md5">1</a></td>
                          </tr>
                        </table></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target.startsWith("/ads.php") -> {
                    if (adsCalls.incrementAndGet() == 1) {
                        HttpReply(
                            status = 200,
                            body = """<div class="alert alert-danger">Could not connect to the database 3306. User 'libgen_get' has exceeded the 'max_user_connections' resource (current value: 80)</div>""".toByteArray(Charsets.UTF_8),
                            headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                        )
                    } else {
                        HttpReply(
                            status = 200,
                            body = """<a href="get.php?md5=$md5&key=OKKEY">GET</a>""".toByteArray(Charsets.UTF_8),
                            headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                        )
                    }
                }
                target.startsWith("/get.php") -> HttpReply(
                    status = 200,
                    body = validEpub,
                    headers = listOf("Content-Type" to "application/octet-stream"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-overload-retry"),
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
                overloadRetryBackoffsMs = longArrayOf(0L, 0L),
            )
            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Dune", CatalogSearchValue.Text("Dune"))
            catalog.search(query, null, "req-ov1")
            val edition = (catalog.resolveWork("911", "req-ov2") as CatalogResult.Success).value.editions.single()
            val loc = edition.acquirableLocations(userOwnershipAttested = true).single()

            val result = catalog.acquire(loc) { _, _ -> }
            assertTrue("Expected retry after transient DB overload to succeed", result is CatalogResult.Success)
            assertEquals(2, adsCalls.get())
            (result as CatalogResult.Success).value.file.delete()
        }
    }

    @Test
    fun `persistent MySQL overload surfaces SERVER_BUSY error kind`() = runBlocking {
        val md5 = "e7c75dc2964ce80c19cb69140aae8614"
        withLocalServer({ target ->
            when {
                target.startsWith("/index.php") -> HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=92">Saturated Book</a></td>
                            <td>Author</td><td>Pub</td><td>2020</td><td>Spanish</td><td>300</td>
                            <td><a href="/file.php?id=922">1 MB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=$md5">1</a></td>
                          </tr>
                        </table></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target.startsWith("/ads.php") -> HttpReply(
                    status = 200,
                    body = """<div class="alert alert-danger">User 'libgen_get' has exceeded the 'max_user_connections' resource</div>""".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-overload-busy"),
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(baseUrl),
                debug = silentSink,
                enricher = null,
                overloadRetryBackoffsMs = longArrayOf(0L),
            )
            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Saturated", CatalogSearchValue.Text("Saturated"))
            catalog.search(query, null, "req-b1")
            val edition = (catalog.resolveWork("922", "req-b2") as CatalogResult.Success).value.editions.single()
            val loc = edition.acquirableLocations(userOwnershipAttested = true).single()

            val result = catalog.acquire(loc) { _, _ -> }
            assertTrue(result is CatalogResult.Failure)
            assertEquals(CatalogErrorKind.SERVER_BUSY, (result as CatalogResult.Failure).error.kind())
        }
    }

    @Test
    fun `dead fallback mirror does not overwrite primary SERVER_BUSY error`() = runBlocking {
        val md5 = "e7c75dc2964ce80c19cb69140aae8614"
        // Allocate and immediately close a local port to simulate an unreachable fallback mirror.
        val deadPort = ServerSocket(0).use { it.localPort }
        withLocalServer({ target ->
            when {
                target.startsWith("/index.php") -> HttpReply(
                    status = 200,
                    body = """
                        <html><head><title>Library Genesis</title></head><body>
                        <table id="tablelibgen">
                          <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                          <tr>
                            <td><a href="edition.php?id=93">Busy Book</a></td>
                            <td>Author</td><td>Pub</td><td>2021</td><td>Spanish</td><td>300</td>
                            <td><a href="/file.php?id=933">1 MB</a></td><td>epub</td>
                            <td><a href="/ads.php?md5=$md5">1</a></td>
                          </tr>
                        </table></body></html>
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                target.startsWith("/ads.php") -> HttpReply(
                    status = 200,
                    body = """<div class="alert alert-danger">User 'libgen_get' has exceeded the 'max_user_connections' resource</div>""".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { primaryUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-preserve-busy"),
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(primaryUrl, "http://127.0.0.1:$deadPort"),
                debug = silentSink,
                enricher = null,
                overloadRetryBackoffsMs = longArrayOf(0L),
            )
            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Busy", CatalogSearchValue.Text("Busy"))
            catalog.search(query, null, "req-p1")
            val edition = (catalog.resolveWork("933", "req-p2") as CatalogResult.Success).value.editions.single()
            val loc = edition.acquirableLocations(userOwnershipAttested = true).single()

            val result = catalog.acquire(loc) { _, _ -> }
            assertTrue(result is CatalogResult.Failure)
            assertEquals(
                "Dead fallback mirror must not mask SERVER_BUSY from primary mirror",
                CatalogErrorKind.SERVER_BUSY,
                (result as CatalogResult.Failure).error.kind(),
            )
        }
    }

    @Test
    fun `default mirror list excludes dead libgen gs domain`() {
        assertTrue(LibgenCatalog.DEFAULT_MIRRORS.contains("https://libgen.vg"))
        assertTrue(LibgenCatalog.DEFAULT_MIRRORS.contains("https://libgen.li"))
        assertTrue(LibgenCatalog.DEFAULT_MIRRORS.contains("https://libgen.bz"))
        assertTrue(LibgenCatalog.DEFAULT_MIRRORS.contains("https://libgen.la"))
        assertTrue("Dead libgen.gs mirror must be removed", LibgenCatalog.DEFAULT_MIRRORS.none { it.contains("libgen.gs") })
    }

    @Test
    fun `search fails over when primary mirror returns challenge or broken HTML instead of aborting with Parse`() = runBlocking {
        val badHits = AtomicInteger(0)
        val healthyHits = AtomicInteger(0)
        withLocalServer({ _ ->
            badHits.incrementAndGet()
            HttpReply(
                status = 200,
                body = "<html><head><title>Just a moment...</title></head><body>cf-browser-verification</body></html>".toByteArray(Charsets.UTF_8),
                headers = listOf("Content-Type" to "text/html; charset=utf-8"),
            )
        }) { challengeUrl ->
            withLocalServer({ _ ->
                healthyHits.incrementAndGet()
                val html = """
                    <html><head><title>Library Genesis</title></head><body>
                    <table id="tablelibgen">
                      <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                      <tr>
                        <td><a href="edition.php?id=301">Recovered Book</a></td>
                        <td>Author</td><td>Pub</td><td>2024</td><td>Spanish</td><td>250</td>
                        <td><a href="/file.php?id=3001">1 MB</a></td><td>epub</td>
                        <td><a href="/ads.php?md5=5f4bd0b00db4564bdbc63740d7ab9092">1</a></td>
                      </tr>
                    </table></body></html>
                """.trimIndent().toByteArray(Charsets.UTF_8)
                HttpReply(200, html, listOf("Content-Type" to "text/html; charset=utf-8"))
            }) { healthyUrl ->
                val catalog = LibgenCatalog(
                    http = localHttpClient(),
                    downloadDir = folder.newFolder("dl-parse-failover"),
                    disclaimerAccepted = { true },
                    mirrorBaseUrls = listOf(challengeUrl, healthyUrl),
                    debug = silentSink,
                    enricher = null,
                )

                val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Recovered", CatalogSearchValue.Text("Recovered"))
                val res = catalog.search(query, null, "req-pf") as CatalogResult.Success
                assertEquals(listOf("3001"), res.value.works.map { it.id })
                assertEquals(1, badHits.get())
                assertEquals(1, healthyHits.get())
            }
        }
    }

    @Test
    fun `search retries transient HTTP 503 on sole reachable mirror after fallback mirrors fail`() = runBlocking {
        val primaryHits = AtomicInteger(0)
        val deadPort = ServerSocket(0).use { it.localPort }
        withLocalServer({ _ ->
            if (primaryHits.incrementAndGet() == 1) {
                HttpReply(503, "busy".toByteArray(Charsets.UTF_8))
            } else {
                val html = """
                    <html><head><title>Library Genesis</title></head><body>
                    <table id="tablelibgen">
                      <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                      <tr>
                        <td><a href="edition.php?id=401">Retry Success Book</a></td>
                        <td>Author</td><td>Pub</td><td>2024</td><td>Spanish</td><td>300</td>
                        <td><a href="/file.php?id=4001">1 MB</a></td><td>epub</td>
                        <td><a href="/ads.php?md5=5f4bd0b00db4564bdbc63740d7ab9092">1</a></td>
                      </tr>
                    </table></body></html>
                """.trimIndent().toByteArray(Charsets.UTF_8)
                HttpReply(200, html, listOf("Content-Type" to "text/html; charset=utf-8"))
            }
        }) { primaryUrl ->
            val catalog = LibgenCatalog(
                http = localHttpClient(),
                downloadDir = folder.newFolder("dl-search-retry"),
                disclaimerAccepted = { true },
                mirrorBaseUrls = listOf(primaryUrl, "http://127.0.0.1:$deadPort"),
                debug = silentSink,
                enricher = null,
                overloadRetryBackoffsMs = longArrayOf(0L),
            )

            val query = CatalogSearchQuery(CatalogSearchField.TITLE, "Retry", CatalogSearchValue.Text("Retry"))
            val res = catalog.search(query, null, "req-sr") as CatalogResult.Success
            assertEquals(listOf("4001"), res.value.works.map { it.id })
            assertEquals(2, primaryHits.get())
        }
    }

    @Test
    fun `search fails over on HTTP 403 WAF block to healthy mirror`() = runBlocking {
        val blockedHits = AtomicInteger(0)
        val healthyHits = AtomicInteger(0)
        withLocalServer({ _ ->
            blockedHits.incrementAndGet()
            HttpReply(403, "Forbidden".toByteArray(Charsets.UTF_8))
        }) { wafUrl ->
            withLocalServer({ _ ->
                healthyHits.incrementAndGet()
                val html = """
                    <html><head><title>Library Genesis</title></head><body>
                    <table id="tablelibgen">
                      <tr><th>ID</th><th>A</th><th>P</th><th>Y</th><th>L</th><th>Pg</th><th>S</th><th>E</th><th>M</th></tr>
                      <tr>
                        <td><a href="edition.php?id=501">WAF Bypassed Book</a></td>
                        <td>Author</td><td>Pub</td><td>2024</td><td>Spanish</td><td>320</td>
                        <td><a href="/file.php?id=5001">1 MB</a></td><td>epub</td>
                        <td><a href="/ads.php?md5=5f4bd0b00db4564bdbc63740d7ab9092">1</a></td>
                      </tr>
                    </table></body></html>
                """.trimIndent().toByteArray(Charsets.UTF_8)
                HttpReply(200, html, listOf("Content-Type" to "text/html; charset=utf-8"))
            }) { healthyUrl ->
                val catalog = LibgenCatalog(
                    http = localHttpClient(),
                    downloadDir = folder.newFolder("dl-403-failover"),
                    disclaimerAccepted = { true },
                    mirrorBaseUrls = listOf(wafUrl, healthyUrl),
                    debug = silentSink,
                    enricher = null,
                )

                val query = CatalogSearchQuery(CatalogSearchField.TITLE, "WAF", CatalogSearchValue.Text("WAF"))
                val res = catalog.search(query, null, "req-403") as CatalogResult.Success
                assertEquals(listOf("5001"), res.value.works.map { it.id })
                assertEquals(1, blockedHits.get())
                assertEquals(1, healthyHits.get())
            }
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
                """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Test EPUB</dc:title><dc:creator>Cervantes</dc:creator></metadata><manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/></spine></package>"""
                    .toByteArray(Charsets.UTF_8),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zip.write("<html><body><p>Hola</p></body></html>".toByteArray(Charsets.UTF_8))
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
