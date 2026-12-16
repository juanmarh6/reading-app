package com.example.readingapp.data.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LibgenHtmlParserTest {

    @Test
    fun `parses libgen table rows including tooltips, doubled quotes, series, isbns and pagination`() {
        val html = """
            <!DOCTYPE html>
            <html><head><title>Library Genesis</title></head><body>
            <table id="tablelibgen" class="table">
              <thead><tr>
                <th>ID</th><th>Author(s)</th><th>Publisher</th><th>Year</th>
                <th>Language</th><th>Pages</th><th>Size</th><th>Ext.</th><th>Mirrors</th>
              </tr></thead>
              <tbody>
                <tr>
                  <td>
                    <b>Don Quijote de la Mancha #2</b><br>
                    <a data-toggle="tooltip" title="Add/Edit : 2023-07-13<br>Cervantes - Don Quijote (LJ Veen)" href="edition.php?id=145772950">Don Quijote &amp; Sancho <i></i></a><br>
                    <a data-toggle="tooltip" title="ISBN" href="edition.php?id=145772950"><i><font color="green"> 0-306-40615-2; 978-0-306-40615-7</font></a></i>
                    <nobr><span class="badge badge-secondary"">f 6102583</span></nobr>
                  </td>
                  <td>Miguel de Cervantes; Don Quijote &amp; Sancho</td>
                  <td>Editorial Planeta</td>
                  <td><nobr>2023</nobr></td>
                  <td>Spanish</td>
                  <td>512</td>
                  <td><nobr><a href="/file.php?id=102022266">979 kB</a></nobr></td>
                  <td>epub</td>
                  <td><nobr>
                    <a title="libgen" href="/ads.php?md5=25d14fdbcd597d4bb6999f0b6fe46d8a"><span class="badge">1</span></a>
                    <a title="other" href="https://example.invalid/book/25d14fdbcd597d4bb6999f0b6fe46d8a">2</a>
                  </nobr></td>
                </tr>
                <tr>
                  <td>
                    <a title="Add/Edit : 2024<br>Clean Architecture" href="edition.php?id=208330259">Clean Architecture</a>
                  </td>
                  <td>Robert C. Martin</td>
                  <td>Prentice Hall</td>
                  <td><nobr>2017</nobr></td>
                  <td>English</td>
                  <td>0</td>
                  <td><nobr><a href="/file.php?id=115697968">5.5 MB</a></nobr></td>
                  <td>PDF</td>
                  <td><a href="/ads.php?md5=6992b9586a4d045a25b6f8bdcb2dc804">1</a></td>
                </tr>
              </tbody>
            </table>
            <script>
              Paginator("paginator_example_top", 12, 25, 1, "/index.php?req=Don+Quijote&topics%5B%5D=l&res=25&page=" );
            </script>
            </body></html>
        """.trimIndent()

        val page = LibgenHtmlParser.parseSearchPage(html)

        assertEquals(2, page.items.size)
        assertEquals(1, page.currentPage)
        assertEquals(12, page.totalPages)
        assertEquals("/index.php?req=Don+Quijote&topics%5B%5D=l&res=25&page=2", page.nextPagePath)

        val first = page.items[0]
        assertEquals("102022266", first.workId)
        assertEquals("145772950", first.editionId)
        assertEquals("102022266", first.fileId)
        assertEquals("Don Quijote & Sancho", first.title)
        assertEquals("Don Quijote de la Mancha #2", first.series)
        assertEquals(listOf("Miguel de Cervantes"), first.authors)
        assertEquals("Editorial Planeta", first.publisher)
        assertEquals("2023", first.year)
        assertEquals("Spanish", first.languageRaw)
        assertEquals(listOf("es"), first.languageCodes)
        assertEquals("512", first.pages)
        assertEquals("979 kB", first.sizeLabel)
        assertEquals(979L * 1024L, first.sizeBytes)
        assertEquals("epub", first.extension)
        assertEquals("25d14fdbcd597d4bb6999f0b6fe46d8a", first.md5)
        assertEquals(listOf("0306406152", "9780306406157"), first.isbns)

        val second = page.items[1]
        assertEquals("115697968", second.workId)
        assertEquals("Clean Architecture", second.title)
        assertNull(second.pages) // "0" is treated as unreported
        assertEquals("pdf", second.extension)
        assertEquals(listOf("en"), second.languageCodes)
        assertEquals((5.5 * 1024 * 1024).toLong(), second.sizeBytes)
    }

    @Test
    fun `parses explicit zero-result page as empty without continuation`() {
        val html = """
            <html><head><title>Library Genesis</title></head><body>
            <div>Files <span class="badge">0</span></div>
            <table id="tablelibgen"><tr><th>ID</th><th>Author</th><th>Pub</th><th>Year</th><th>Lang</th><th>Pages</th><th>Size</th><th>Ext</th><th>Mirrors</th></tr></table>
            </body></html>
        """.trimIndent()

        val page = LibgenHtmlParser.parseSearchPage(html)

        assertTrue(page.items.isEmpty())
        assertNull(page.nextPagePath)
    }

    @Test
    fun `fails closed on challenge or missing table pages`() {
        assertThrows(LibgenHtmlParser.LibgenParseException::class.java) {
            LibgenHtmlParser.parseSearchPage("<html><title>Just a moment...</title><div>cf-browser-verification</div></html>")
        }
        assertThrows(LibgenHtmlParser.LibgenParseException::class.java) {
            LibgenHtmlParser.parseSearchPage("<html><body><p>Service error</p></body></html>")
        }
    }

    @Test
    fun `extracts get php download link from ads page and decodes html entities`() {
        val adsHtml = """
            <html><body>
              <table><tr>
                <td bgcolor="#A9F5BC"><a href="get.php?md5=5f4bd0b00db4564bdbc63740d7ab9092&amp;key=V83M0G6POFXQ746E"><h2>GET</h2></a></td>
              </tr></table>
            </body></html>
        """.trimIndent()

        val link = LibgenHtmlParser.parseDownloadLink(
            adsHtml = adsHtml,
            baseOrigin = "https://libgen.vg",
            expectedMd5 = "5f4bd0b00db4564bdbc63740d7ab9092",
        )

        assertEquals("https://libgen.vg/get.php?md5=5f4bd0b00db4564bdbc63740d7ab9092&key=V83M0G6POFXQ746E", link)
    }

    @Test
    fun `rejects javascript or mismatched md5 download links`() {
        val badLinks = """
            <a href="javascript:alert(1)">GET</a>
            <a href="http://libgen.vg/get.php?md5=5f4bd0b00db4564bdbc63740d7ab9092&key=ABC">downgrade</a>
            <a href="get.php?md5=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa&key=ABC">wrong md5</a>
        """.trimIndent()

        assertNull(
            LibgenHtmlParser.parseDownloadLink(
                adsHtml = badLinks,
                baseOrigin = "https://libgen.vg",
                expectedMd5 = "5f4bd0b00db4564bdbc63740d7ab9092",
            ),
        )
    }

    @Test
    fun `parses identity-keyed json edition details and handles empty array`() {
        val json = """
            {"206128864":{"title":"Pride and Prejudice","author":"Jane Austen","publisher":"Penguin","year":"2023","series_name":"Classics","edition":"2nd","pages":"432","commentary":"Annotated edition"}}
        """.trimIndent()

        val detail = LibgenHtmlParser.parseEditionDetails(json, "206128864")
        assertNotNull(detail)
        assertEquals("Pride and Prejudice", detail?.title)
        assertEquals("Penguin", detail?.publisher)
        assertEquals("Annotated edition", detail?.commentary)

        assertNull(LibgenHtmlParser.parseEditionDetails("[]", "206128864"))
        assertNull(LibgenHtmlParser.parseEditionDetails("{}", "206128864"))
        assertNull(LibgenHtmlParser.parseEditionDetails(json, "999999"))
    }

    @Test
    fun `parses 10-cell table when covers=on is enabled and extracts coverPath`() {
        val html = """
            <html><head><title>Library Genesis</title></head><body>
            <table id="tablelibgen">
              <tr><th></th><th>ID</th><th>Author</th><th>Pub</th><th>Year</th><th>Lang</th><th>Pages</th><th>Size</th><th>Ext</th><th>Mirrors</th></tr>
              <tr>
                <td><a href="edition.php?id=5807148"><img src="/fictioncovers/2046000/81f83ab48fe42820c6b2ca89e47db904_small.jpg" style="max-height:70px"></a></td>
                <td><a href="edition.php?id=5807148">Don Quijote</a></td>
                <td>Cervantes</td><td>Cátedra</td><td>2009</td><td>Spanish</td><td>800</td>
                <td><a href="/file.php?id=6057876">979 kB</a></td><td>epub</td>
                <td><a href="/ads.php?md5=81f83ab48fe42820c6b2ca89e47db904">1</a></td>
              </tr>
            </table></body></html>
        """.trimIndent()

        val page = LibgenHtmlParser.parseSearchPage(html)
        assertEquals(1, page.items.size)
        val item = page.items.single()
        assertEquals("6057876", item.workId)
        assertEquals("Don Quijote", item.title)
        assertEquals("Cervantes", item.authors.single())
        assertEquals("epub", item.extension)
        assertEquals("/fictioncovers/2046000/81f83ab48fe42820c6b2ca89e47db904_small.jpg", item.coverPath)
    }
}
