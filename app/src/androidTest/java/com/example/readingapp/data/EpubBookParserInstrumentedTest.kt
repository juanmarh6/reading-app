package com.example.readingapp.data

import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class EpubBookParserInstrumentedTest {
    @Test
    fun parsesChapterUsingAndroidXmlAndHtmlImplementations() {
        val fixtureText = "Android parser regression fixture text"
        val epub = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "parser-regression.epub")

        try {
            ZipOutputStream(epub.outputStream()).use { zip ->
                zip.putTextEntry(
                    "META-INF/container.xml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                        <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                          <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                        </container>""".trimIndent(),
                )
                zip.putTextEntry(
                    "OEBPS/content.opf",
                    """<?xml version="1.0" encoding="UTF-8"?>
                        <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id">
                          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                            <dc:identifier id="book-id">fixture-id</dc:identifier>
                            <dc:title>Parser regression fixture</dc:title>
                          </metadata>
                          <manifest>
                            <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                          </manifest>
                          <spine><itemref idref="chapter"/></spine>
                        </package>""".trimIndent(),
                )
                zip.putTextEntry(
                    "OEBPS/chapter.xhtml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                        <html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter</title></head>
                        <body><p>$fixtureText</p></body></html>""".trimIndent(),
                )
            }

            val chapters = EpubBookParser.chapters(epub)

            assertEquals(1, chapters.size)
            assertTrue(chapters.single().contains(fixtureText))
        } finally {
            epub.delete()
        }
    }

    @Test
    fun opensPdfFromAppPrivateFilePath() {
        val pdf = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "reader-path-regression.pdf")
        val document = PdfDocument()
        try {
            val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
            page.canvas.drawText("PDF path regression", 48f, 72f, Paint())
            document.finishPage(page)
            pdf.outputStream().use(document::writeTo)

            assertTrue(pdf.isFile && pdf.canRead() && pdf.length() > 0)
            ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    assertEquals(1, renderer.pageCount)
                    renderer.openPage(0).use { renderedPage -> assertTrue(renderedPage.width > 0 && renderedPage.height > 0) }
                }
            }

            val coverPath = PdfCoverExtractor.extractFirstPageCover(pdf)
            assertTrue("PDF first-page cover should be extracted", !coverPath.isNullOrBlank())
            val coverFile = File(coverPath!!)
            assertTrue("Extracted PDF cover file must exist and be non-empty", coverFile.isFile && coverFile.length() > 100L)
            coverFile.delete()
        } finally {
            document.close()
            pdf.delete()
        }
    }

    private fun ZipOutputStream.putTextEntry(path: String, content: String) {
        putNextEntry(ZipEntry(path))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }
}
