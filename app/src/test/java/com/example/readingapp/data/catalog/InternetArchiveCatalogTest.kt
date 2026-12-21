package com.example.readingapp.data.catalog

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class InternetArchiveCatalogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val silentSink = CatalogDebug.Sink { _, _ -> }

    @Test
    fun `advertises Internet Archive source identity, capabilities, and strict HTTPS policy`() {
        val catalog = InternetArchiveCatalog(
            http = InternetArchiveCatalog.httpClient(),
            downloadDir = folder.newFolder("ia-caps"),
            debug = silentSink,
        )

        assertEquals(CatalogSourceId.INTERNET_ARCHIVE, catalog.source.id)
        assertEquals("Internet Archive", catalog.source.displayName)
        assertTrue(catalog.capabilities.search)
        assertTrue(catalog.capabilities.resolve)
        assertTrue(catalog.capabilities.acquire)
        assertEquals(CatalogFormats.SUPPORTED_APP_FORMATS, catalog.capabilities.supportedFormats)
        assertEquals(
            setOf(
                CatalogSearchField.ALL,
                CatalogSearchField.TITLE,
                CatalogSearchField.AUTHOR,
                CatalogSearchField.GENRE,
                CatalogSearchField.YEAR,
                CatalogSearchField.ISBN,
            ),
            catalog.capabilities.searchFields.supportedFields,
        )

        // Production UrlPolicy: HTTPS/443 archive.org and *.archive.org only.
        assertNull(InternetArchiveCatalog.POLICY.reject("https://archive.org/advancedsearch.php?q=test&output=json"))
        assertNull(InternetArchiveCatalog.POLICY.reject("https://ia801234.us.archive.org/12/items/book/book.epub"))
        assertNull(InternetArchiveCatalog.POLICY.reject("https://dn790001.ca.archive.org/0/items/book/book.pdf"))
        assertNotNull(InternetArchiveCatalog.POLICY.reject("http://archive.org/advancedsearch.php"))
        assertNotNull(InternetArchiveCatalog.POLICY.reject("https://archive.org:8443/advancedsearch.php"))
        assertNotNull(InternetArchiveCatalog.POLICY.reject("https://evilarchive.org/download/a/b.epub"))
        assertNotNull(InternetArchiveCatalog.POLICY.reject("https://evil.example.com/book.epub"))
        assertEquals(5, InternetArchiveCatalog.POLICY.maxRedirects)

        // Built search URL must be accepted verbatim by the production UrlPolicy.
        val sampleQuery = CatalogSearchQuery(CatalogSearchField.TITLE, "Don Quijote", CatalogSearchValue.Text("Don Quijote"), languageFilter = "es")
        val builtUrl = InternetArchiveCatalog.buildSearchUrl(query = sampleQuery, page = 1)
        assertNull("search URL must pass strict UrlPolicy", InternetArchiveCatalog.POLICY.reject(builtUrl))
    }

    @Test
    fun `builds Lucene queries for all supported fields, language filters, and open-book exclusions`() {
        val baseFilter =
            """mediatype:texts AND (format:EPUB OR format:"Text PDF") AND -collection:inlibrary AND -collection:printdisabled AND -collection:lending"""

        val titleEs = InternetArchiveCatalog.buildLuceneQuery(
            CatalogSearchQuery(CatalogSearchField.TITLE, "Don Quijote", CatalogSearchValue.Text("Don Quijote"), languageFilter = "es"),
        )
        assertEquals("title:(Don Quijote) AND language:(spa OR Spanish) AND $baseFilter", titleEs)

        val authorEn = InternetArchiveCatalog.buildLuceneQuery(
            CatalogSearchQuery(CatalogSearchField.AUTHOR, "Jane Austen", CatalogSearchValue.Text("Jane Austen"), languageFilter = "en"),
        )
        assertEquals("creator:(Jane Austen) AND language:(eng OR English) AND $baseFilter", authorEn)

        val yearFr = InternetArchiveCatalog.buildLuceneQuery(
            CatalogSearchQuery(CatalogSearchField.YEAR, "1862", CatalogSearchValue.Year(1862), languageFilter = "fr"),
        )
        assertEquals("year:1862 AND language:(fre OR French) AND $baseFilter", yearFr)

        val isbnDe = InternetArchiveCatalog.buildLuceneQuery(
            CatalogSearchQuery(CatalogSearchField.ISBN, "978-0-14-044913-6", CatalogSearchValue.Isbn("9780140449136"), languageFilter = "de"),
        )
        assertEquals("isbn:9780140449136 AND language:(ger OR German) AND $baseFilter", isbnDe)

        val allIt = InternetArchiveCatalog.buildLuceneQuery(
            CatalogSearchQuery(CatalogSearchField.ALL, "Divina Commedia", CatalogSearchValue.Text("Divina Commedia"), languageFilter = "it"),
        )
        assertEquals("(Divina Commedia) AND language:(ita OR Italian) AND $baseFilter", allIt)

        val genrePt = InternetArchiveCatalog.buildLuceneQuery(
            CatalogSearchQuery(CatalogSearchField.GENRE, "Ciencia ficción", CatalogSearchValue.Text("Ciencia ficción"), languageFilter = "pt"),
        )
        assertEquals("subject:(ficcao cientifica) AND language:(por OR Portuguese) AND $baseFilter", genrePt)

        val genreEs = InternetArchiveCatalog.buildLuceneQuery(
            CatalogSearchQuery(CatalogSearchField.GENRE, "Romance", CatalogSearchValue.Text("Romance"), languageFilter = "es"),
        )
        assertEquals("subject:(novela romantica) AND language:(spa OR Spanish) AND $baseFilter", genreEs)

        val customGenreNoLang = InternetArchiveCatalog.buildLuceneQuery(
            CatalogSearchQuery(CatalogSearchField.GENRE, "steampunk", CatalogSearchValue.Text("steampunk"), languageFilter = null),
        )
        assertEquals("subject:(steampunk) AND $baseFilter", customGenreNoLang)
    }

    @Test
    fun `sanitizes Lucene special characters in user search input and encodes URL parameters properly`() {
        val tricky = CatalogSearchQuery(
            CatalogSearchField.TITLE,
            "Book (Vol. 1): \"Special\" + [Test]?",
            CatalogSearchValue.Text("Book (Vol. 1): \"Special\" + [Test]?"),
        )
        val lucene = InternetArchiveCatalog.buildLuceneQuery(tricky)
        assertTrue(lucene.startsWith("title:(Book Vol. 1 Special Test) AND "))

        val url = InternetArchiveCatalog.buildSearchUrl(query = tricky, page = 2)
        assertTrue(url.startsWith("https://archive.org/advancedsearch.php?"))
        assertTrue(url.contains("output=json"))
        assertTrue(url.contains("rows=24"))
        assertTrue(url.contains("page=2"))
        assertTrue(url.contains("sort%5B%5D=downloads+desc"))
        assertTrue(url.contains("fl%5B%5D=identifier,title,creator,year,language,format,downloads,publisher,description"))
        assertNull(InternetArchiveCatalog.POLICY.reject(url))
    }

    @Test
    fun `rejects unsupported LANGUAGE search field without making network calls`() = runBlocking {
        val requests = AtomicInteger(0)
        withLocalServer({ _ ->
            requests.incrementAndGet()
            HttpReply(200, ByteArray(0))
        }) { baseUrl ->
            val catalog = newTestCatalog(baseUrl, folder.newFolder("dl-unsupported"))
            val langQuery = CatalogSearchQuery(CatalogSearchField.LANGUAGE, "es", CatalogSearchValue.Language("es"))
            val res = catalog.search(langQuery, null, "req-lang")
            assertTrue((res as CatalogResult.Failure).error is CatalogError.UnsupportedField)
            assertEquals(0, requests.get())
        }
    }

    @Test
    fun `selects clean EPUB and standard PDF while rejecting encrypted, private, and meta files`() {
        val filesJson = """
            {
              "result": [
                {"name": "quijote_meta.xml", "source": "metadata", "format": "Metadata", "size": "2048"},
                {"name": "quijote_meta.epub", "source": "metadata", "format": "EPUB", "size": "15000"},
                {"name": "meta.epub", "source": "derivative", "format": "EPUB", "size": "15000"},
                {"name": "quijote_encrypted.epub", "source": "derivative", "format": "ACS Encrypted EPUB", "size": "900000"},
                {"name": "quijote_private.epub", "source": "original", "format": "EPUB", "size": "950000", "private": "true"},
                {"name": "quijote_daisy.epub", "source": "derivative", "format": "EPUB", "size": "500000"},
                {"name": "quijote.epub", "source": "derivative", "format": "EPUB", "size": "845123", "md5": "epubmd5hash"},
                {"name": "quijote_encrypted.pdf", "source": "derivative", "format": "ACS Encrypted PDF", "size": "4000000"},
                {"name": "quijote_bw.pdf", "source": "derivative", "format": "Grayscale LuraTech PDF", "size": "2100000"},
                {"name": "quijote_text.pdf", "source": "derivative", "format": "Additional Text PDF", "size": "4500000"},
                {"name": "quijote.pdf", "source": "derivative", "format": "Text PDF", "size": "3500000", "md5": "pdfmd5hash"}
              ]
            }
        """.trimIndent()

        val selected = InternetArchiveCatalog.selectBestFiles("quijote", filesJson)
        assertEquals(2, selected.size)
        assertEquals(CatalogFormats.EPUB, selected[0].mediaType)
        assertEquals("quijote.epub", selected[0].fileName)
        assertEquals(845123L, selected[0].sizeBytes)
        assertEquals("epubmd5hash", selected[0].hash)

        assertEquals(CatalogFormats.PDF, selected[1].mediaType)
        assertEquals("quijote.pdf", selected[1].fileName)
        assertEquals(3500000L, selected[1].sizeBytes)
        assertEquals("pdfmd5hash", selected[1].hash)
    }

    @Test
    fun `falls back to _text pdf over _bw pdf when standard pdf is absent and allows titles containing meta`() {
        val filesJson = """
            {
              "result": [
                {"name": "metamorphosis.epub", "source": "original", "format": "EPUB", "size": "120000"},
                {"name": "metamorphosis_bw.pdf", "source": "derivative", "format": "Grayscale PDF", "size": "1000000"},
                {"name": "metamorphosis_text.pdf", "source": "derivative", "format": "Additional Text PDF", "size": "2000000"},
                {"name": "metamorphosis_encrypted.pdf", "source": "derivative", "format": "LCP Encrypted PDF", "size": "2500000"}
              ]
            }
        """.trimIndent()

        val selected = InternetArchiveCatalog.selectBestFiles("metamorphosis", filesJson)
        assertEquals(2, selected.size)
        assertEquals("metamorphosis.epub", selected[0].fileName)
        assertEquals("metamorphosis_text.pdf", selected[1].fileName)
    }

    @Test
    fun `end-to-end search parsing, pagination, resolveWork with spaces in filename, and EPUB plus PDF acquisition`() = runBlocking {
        val epubBytes = minimalValidEpubBytes()
        val pdfBytes = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".toByteArray(Charsets.ISO_8859_1)
        val seenRequests = CopyOnWriteArrayList<String>()

        withLocalServer({ target ->
            seenRequests.add(target)
            when {
                target.startsWith("/advancedsearch.php") && target.contains("page=1") -> HttpReply(
                    status = 200,
                    body = """
                        {
                          "response": {
                            "numFound": 3,
                            "start": 0,
                            "docs": [
                              {
                                "identifier": "donquijote1905",
                                "title": "Don Quijote de la Mancha",
                                "creator": ["Cervantes Saavedra, Miguel de", "Doré, Gustave"],
                                "year": 1905,
                                "language": ["spa", "Spanish"],
                                "format": ["EPUB", "Text PDF", "DjVu"],
                                "downloads": 98765,
                                "publisher": "Madrid : Imprenta Real",
                                "description": ["<p>Novela clásica.</p>", "Edición ilustrada."]
                              },
                              {
                                "identifier": "novelas_ejemplares",
                                "title": "Novelas ejemplares",
                                "creator": "Cervantes",
                                "year": "1912",
                                "language": "spa",
                                "format": ["Text PDF", "Metadata"],
                                "downloads": 1200,
                                "publisher": ["Barcelona"]
                              }
                            ]
                          }
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                target.startsWith("/advancedsearch.php") && target.contains("page=2") -> HttpReply(
                    status = 200,
                    body = """
                        {
                          "response": {
                            "numFound": 3,
                            "start": 2,
                            "docs": [
                              {
                                "identifier": "persiles_1920",
                                "title": "Los trabajos de Persiles",
                                "creator": "Cervantes",
                                "year": "1920",
                                "language": "spa",
                                "format": "EPUB",
                                "downloads": 500
                              }
                            ]
                          }
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                target == "/metadata/donquijote1905/files" -> HttpReply(
                    status = 200,
                    body = """
                        {
                          "result": [
                            {"name": "Don Quijote (1905).epub", "source": "derivative", "format": "EPUB", "size": "${epubBytes.size}", "md5": "abc123"},
                            {"name": "donquijote1905_encrypted.epub", "source": "derivative", "format": "ACS Encrypted EPUB", "size": "999999"},
                            {"name": "Don Quijote (1905).pdf", "source": "derivative", "format": "Text PDF", "size": "${pdfBytes.size}", "md5": "def456"}
                          ]
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                target == "/download/donquijote1905/Don%20Quijote%20%281905%29.epub" -> HttpReply(
                    status = 302,
                    body = ByteArray(0),
                    headers = listOf("Location" to "/cdn/quijote.epub"),
                )
                target == "/cdn/quijote.epub" -> HttpReply(
                    status = 200,
                    body = epubBytes,
                    headers = listOf("Content-Type" to "application/epub+zip"),
                )
                target == "/download/donquijote1905/Don%20Quijote%20%281905%29.pdf" -> HttpReply(
                    status = 200,
                    body = pdfBytes,
                    headers = listOf("Content-Type" to "application/pdf"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val dlDir = folder.newFolder("dl-e2e")
            val catalog = newTestCatalog(baseUrl, dlDir)
            val query = CatalogSearchQuery(CatalogSearchField.AUTHOR, "Cervantes", CatalogSearchValue.Text("Cervantes"), languageFilter = "es")

            // Page 1: 2 of 3 docs -> nextPage must be present.
            val page1 = (catalog.search(query, null, "req-p1") as CatalogResult.Success).value
            assertEquals(2, page1.works.size)
            assertEquals("donquijote1905", page1.works[0].id)
            assertEquals("Don Quijote de la Mancha", page1.works[0].title)
            assertEquals(listOf("Cervantes Saavedra, Miguel de", "Doré, Gustave"), page1.works[0].authors.map { it.name })
            assertEquals("EPUB", page1.works[0].formatLabel)
            assertEquals("1905", page1.works[0].year)
            assertEquals("spa", page1.works[0].language)
            assertNotNull(page1.works[0].coverId)

            assertEquals("novelas_ejemplares", page1.works[1].id)
            assertEquals("PDF", page1.works[1].formatLabel)
            assertNotNull("page 1 should have a continuation token", page1.nextPage)

            // Continuation token cannot be replayed against a different query.
            val otherQuery = CatalogSearchQuery(CatalogSearchField.TITLE, "Other", CatalogSearchValue.Text("Other"))
            val replay = catalog.search(otherQuery, page1.nextPage, "req-replay")
            assertTrue((replay as CatalogResult.Failure).error is CatalogError.UnresolvedPage)

            // Page 2: start=2 + docs=1 == numFound=3 -> nextPage must be null.
            val page2 = (catalog.search(query, page1.nextPage, "req-p2") as CatalogResult.Success).value
            assertEquals(1, page2.works.size)
            assertEquals("persiles_1920", page2.works[0].id)
            assertEquals("EPUB", page2.works[0].formatLabel)
            assertNull("final page should have no nextPage", page2.nextPage)

            // Resolve work: uses cached metadata + PUBLIC_DOMAIN + EPUB and PDF locations.
            val detail = (catalog.resolveWork("donquijote1905", "req-res") as CatalogResult.Success).value
            val edition = detail.editions.single()
            assertEquals(CopyrightStatus.PUBLIC_DOMAIN, edition.copyright)
            assertEquals("Don Quijote de la Mancha", edition.title)
            assertEquals("Madrid : Imprenta Real", edition.publisher)
            assertEquals("1905", edition.year)
            assertEquals(98765, edition.downloadCount)
            assertEquals(listOf("spa", "Spanish"), edition.languages)
            assertTrue(edition.description?.contains("Novela clásica.") == true)
            assertFalse("HTML tags should be stripped from description", edition.description?.contains("<p>") == true)

            // Both EPUB and PDF are directly acquirable without ownership attestation.
            val acquirable = edition.acquirableLocations(userOwnershipAttested = false)
            assertEquals(2, acquirable.size)
            val epubLocation = edition.importableLocations().single()
            val pdfLocation = acquirable.first { it.id != epubLocation.id }

            // Acquire EPUB (follows 302 redirect and validates ZIP/OPF).
            val acquiredEpub = (catalog.acquire(epubLocation) { _, _ -> } as CatalogResult.Success).value
            assertEquals(CatalogFormats.EPUB, acquiredEpub.mediaType)
            assertEquals(epubBytes.size.toLong(), acquiredEpub.bytes)
            assertEquals("abc123", acquiredEpub.hash)
            assertTrue(acquiredEpub.file.isFile)

            // Acquire PDF (validates %PDF- header).
            val acquiredPdf = (catalog.acquire(pdfLocation) { _, _ -> } as CatalogResult.Success).value
            assertEquals(CatalogFormats.PDF, acquiredPdf.mediaType)
            assertEquals(pdfBytes.size.toLong(), acquiredPdf.bytes)
            assertEquals("def456", acquiredPdf.hash)
            assertTrue(acquiredPdf.file.isFile)
        }
    }

    @Test
    fun `rejects invalid EPUB or HTML error body during acquire and cleans up temp file`() = runBlocking {
        val dlDir = folder.newFolder("dl-invalid")
        withLocalServer({ target ->
            when (target) {
                "/metadata/brokenbook/files" -> HttpReply(
                    status = 200,
                    body = """
                        {
                          "result": [
                            {"name": "brokenbook.epub", "format": "EPUB", "size": "1024"},
                            {"name": "brokenbook.pdf", "format": "Text PDF", "size": "1024"}
                          ]
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                "/download/brokenbook/brokenbook.epub" -> HttpReply(
                    status = 200,
                    body = "<html><body>Temporarily unavailable</body></html>".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "text/html; charset=utf-8"),
                )
                "/download/brokenbook/brokenbook.pdf" -> HttpReply(
                    status = 200,
                    body = "not a real pdf payload".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/pdf"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = newTestCatalog(baseUrl, dlDir)
            val edition = (catalog.resolveWork("brokenbook", "req-r") as CatalogResult.Success).value.editions.single()
            val locs = edition.acquirableLocations()
            assertEquals(2, locs.size)

            val epubFail = catalog.acquire(locs[0]) { _, _ -> }
            assertTrue((epubFail as CatalogResult.Failure).error is CatalogError.Parse)

            val pdfFail = catalog.acquire(locs[1]) { _, _ -> }
            assertTrue((pdfFail as CatalogResult.Failure).error is CatalogError.Parse)

            val unknownFail = catalog.acquire(CatalogLocation("nonexistent")) { _, _ -> }
            assertTrue((unknownFail as CatalogResult.Failure).error is CatalogError.UnresolvedLocation)

            assertEquals("failed temp downloads must be cleaned up", 0, dlDir.listFiles()?.size ?: 0)
        }
    }

    @Test
    fun `fetchCover validates bytes, deduplicates, and caches on disk`() = runBlocking {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val coverHits = AtomicInteger(0)
        val badCoverHits = AtomicInteger(0)

        withLocalServer({ target ->
            when {
                target.startsWith("/advancedsearch.php") -> HttpReply(
                    status = 200,
                    body = """
                        {
                          "response": {
                            "numFound": 2,
                            "start": 0,
                            "docs": [
                              {"identifier": "good_cover_book", "title": "Good Cover", "format": ["EPUB"]},
                              {"identifier": "bad_cover_book", "title": "Bad Cover", "format": ["EPUB"]}
                            ]
                          }
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                target == "/services/img/good_cover_book" -> {
                    coverHits.incrementAndGet()
                    Thread.sleep(50)
                    HttpReply(200, fakePng, listOf("Content-Type" to "image/png"))
                }
                target == "/services/img/bad_cover_book" -> {
                    badCoverHits.incrementAndGet()
                    HttpReply(200, "not-an-image".toByteArray(Charsets.UTF_8), listOf("Content-Type" to "image/png"))
                }
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val cacheDir = folder.newFolder("ia-cover-cache")
            val diskCache = CatalogCoverDiskCache(cacheDir)
            val catalog = newTestCatalog(baseUrl, folder.newFolder("dl-cov"), coverDiskCache = diskCache)

            val query = CatalogSearchQuery(CatalogSearchField.ALL, "Cover", CatalogSearchValue.Text("Cover"))
            val works = (catalog.search(query, null, "req-cov") as CatalogResult.Success).value.works
            val goodCoverId = works[0].coverId!!
            val badCoverId = works[1].coverId!!

            // Concurrent fetches coalesce to a single network call.
            val concurrent = coroutineScope {
                val a = async { catalog.fetchCover(goodCoverId) }
                val b = async { catalog.fetchCover(goodCoverId) }
                listOf(a.await(), b.await())
            }
            assertNotNull(concurrent[0])
            assertNotNull(concurrent[1])
            assertEquals(fakePng.size, concurrent[0]!!.size)
            assertEquals(1, coverHits.get())

            // Non-image payload rejected by magic-byte check and cached as missing.
            assertNull(catalog.fetchCover(badCoverId))
            assertNull(catalog.fetchCover(badCoverId))
            assertEquals(1, badCoverHits.get())

            // Cold instance with same disk cache serves cover with zero extra network calls.
            val coldCatalog = newTestCatalog(baseUrl, folder.newFolder("dl-cov-2"), coverDiskCache = CatalogCoverDiskCache(cacheDir))
            coldCatalog.search(query, null, "req-cov-2")
            val fromDisk = coldCatalog.fetchCover(goodCoverId)
            assertNotNull(fromDisk)
            assertEquals(fakePng.size, fromDisk!!.size)
            assertEquals("disk cache hit should avoid network fetch", 1, coverHits.get())
        }
    }

    @Test
    fun `returns CatalogError Parse on malformed search or metadata JSON`() = runBlocking {
        withLocalServer({ target ->
            when {
                target.startsWith("/advancedsearch.php") -> HttpReply(
                    status = 200,
                    body = """{"unexpected": true}""".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                target == "/metadata/badjson/files" -> HttpReply(
                    status = 200,
                    body = "not valid json".toByteArray(Charsets.UTF_8),
                    headers = listOf("Content-Type" to "application/json"),
                )
                else -> HttpReply(404, ByteArray(0))
            }
        }) { baseUrl ->
            val catalog = newTestCatalog(baseUrl, folder.newFolder("dl-parse-err"))
            val query = CatalogSearchQuery(CatalogSearchField.ALL, "test", CatalogSearchValue.Text("test"))
            val searchErr = catalog.search(query, null, "req-pe1")
            assertTrue((searchErr as CatalogResult.Failure).error is CatalogError.Parse)

            val resolveErr = catalog.resolveWork("badjson", "req-pe2")
            assertTrue((resolveErr as CatalogResult.Failure).error is CatalogError.Parse)
        }
    }

    private fun newTestCatalog(
        baseUrl: String,
        downloadDir: File,
        coverDiskCache: CatalogCoverDiskCache? = null,
    ): InternetArchiveCatalog {
        val client = localHttpClient()
        return InternetArchiveCatalog(
            http = client,
            downloadDir = downloadDir,
            baseUrl = baseUrl,
            coverHttp = client,
            coverDiskCache = coverDiskCache,
            debug = silentSink,
        )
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
                            302 -> "Found"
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
