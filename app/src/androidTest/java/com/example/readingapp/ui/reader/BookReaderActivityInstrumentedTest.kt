package com.example.readingapp.ui.reader

import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.platform.ComposeView
import com.example.readingapp.Book
import com.example.readingapp.ReadingDatabase
import com.github.barteksc.pdfviewer.PDFView
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BookReaderActivityInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dao get() = ReadingDatabase.get(context).books()

    @Test
    fun pdfViewRestoresAndPersistsAccurateZeroBasedPage() = runBlocking {
        val id = "pdf-reader-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.pdf")
        createPdf(file)
        dao.put(Book(id, "Reader PDF fixture", "", file.absolutePath, "pdf", currentPage = 0))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(
                Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id)
            )
            try {
                val pdf = awaitView<PDFView>(scenario)
                assertEquals(2, pdf.pageCount)
                assertEquals(0, pdf.currentPage)
                InstrumentationRegistry.getInstrumentation().runOnMainSync { pdf.jumpTo(1) }
                waitFor { runBlocking { dao.getById(id)?.currentPage == 1 } }
                val updated = dao.getById(id)!!
                assertEquals(1, updated.currentPage)
                val locator = Locator.fromJSON(JSONObject(updated.readiumLocatorJson!!)) ?: error("Missing PDF locator")
                assertTrue(locator.locations.fragments.contains("page=2"))
                scenario.recreate()
                val restoredPdf = awaitView<PDFView>(scenario)
                waitFor { restoredPdf.currentPage == 1 }
                assertEquals(1, restoredPdf.currentPage)
                scenario.close()
            } finally {
                runCatching { scenario.close() }
            }
        } finally {
            dao.deleteById(id)
            file.delete()
        }
    }

    @Test
    fun epubNavigatorRestoresLocatorAndWritesCurrentLocation() = runBlocking {
        val id = "epub-reader-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        val restored = Locator(
            href = "OEBPS/chapter1.xhtml",
            type = "application/xhtml+xml",
            title = "Chapter One",
            locations = Locator.Locations(progression = .25)
        )
        dao.put(Book(id, "Reader EPUB fixture", "", file.absolutePath, "epub", readiumLocatorJson = restored.toJSON().toString()))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(
                Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id)
            )
            try {
                val fragment = awaitFragment(scenario)
                assertNotNull(fragment.view)
                waitFor { runBlocking { dao.getById(id)?.readiumLocatorJson != null } }
                val persisted = Locator.fromJSON(JSONObject(dao.getById(id)!!.readiumLocatorJson!!)) ?: error("Missing EPUB locator")
                assertTrue(persisted.href.contains("chapter1"))
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                dispatchTapThroughWindow(scenario, webView, .85f, .5f)
                waitFor { currentHref(fragment).contains("chapter2") }
                waitFor { runBlocking { dao.getById(id)?.readiumLocatorJson?.contains("chapter2") == true } }
                scenario.recreate()
                val restoredFragment = awaitFragment(scenario)
                waitFor { currentHref(restoredFragment).contains("chapter2") }
                assertTrue(currentHref(restoredFragment).contains("chapter2"))
                scenario.close()
            } finally {
                runCatching { scenario.close() }
            }
        } finally {
            dao.deleteById(id)
            file.delete()
        }
    }

    @Test
    fun legacyEpubChapterAndOffsetRestoreThroughNativeNavigator() = runBlocking {
        val id = "epub-legacy-restore-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        dao.put(Book(id, "Legacy EPUB fixture", "", file.absolutePath, "epub", currentPage = 1, readerOffset = .4f))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(
                Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id)
            )
            try {
                val fragment = awaitFragment(scenario)
                waitFor { fragment.currentLocator.value.href.contains("chapter2") }
                val restored = fragment.currentLocator.value
                assertTrue(restored.href.contains("chapter2"))
                assertEquals(.4, restored.locations.progression!!, .02)
                waitFor { runBlocking { dao.getById(id)?.readiumLocatorJson != null } }
                val savedLegacyConversion = Locator.fromJSON(JSONObject(dao.getById(id)!!.readiumLocatorJson!!))
                    ?: error("Missing locator derived from legacy EPUB fields")
                assertTrue(savedLegacyConversion.href.contains("chapter2"))
                assertEquals(.4, savedLegacyConversion.locations.progression!!, .02)
                scenario.close()
            } finally {
                runCatching { scenario.close() }
            }
        } finally {
            dao.deleteById(id)
            file.delete()
        }
    }

    @Test
    fun pdfSwipeReachesNativeViewWhenComposeControlsAreGone() = runBlocking {
        val id = "pdf-gesture-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.pdf")
        createPdf(file)
        dao.put(Book(id, "PDF gesture fixture", "", file.absolutePath, "pdf"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id))
            try {
                val pdf = awaitView<PDFView>(scenario)
                val overlay = awaitView<ComposeView>(scenario) { it is ComposeView && it.visibility == View.GONE }
                assertEquals(View.GONE, overlay.visibility)
                awaitPdfSwipeToPage(scenario, pdf, 1)
                assertEquals(1, pdf.currentPage)
                dispatchTapThroughWindow(scenario, pdf, .5f, .5f)
                waitFor { visibilityOf(overlay) == View.VISIBLE }
                awaitPdfSwipeToPage(scenario, pdf, 0)
                assertEquals(0, pdf.currentPage)
            } finally { scenario.close() }
        } finally { dao.deleteById(id); file.delete() }
    }

    @Test
    fun epubNativeTapRevealsOverlayAndEdgeTapNavigates() = runBlocking {
        val id = "epub-gesture-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        dao.put(Book(id, "EPUB gesture fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id))
            try {
                val fragment = awaitFragment(scenario)
                val overlay = awaitView<ComposeView>(scenario) { it is ComposeView && it.visibility == View.GONE }
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                repeat(3) { if (visibilityOf(overlay) != View.VISIBLE) dispatchTapThroughWindow(scenario, webView, .5f, .5f); waitBriefly { visibilityOf(overlay) == View.VISIBLE } }
                waitFor { visibilityOf(overlay) == View.VISIBLE }
                repeat(3) { if (visibilityOf(overlay) != View.GONE) dispatchTapThroughWindow(scenario, webView, .5f, .5f); waitBriefly { visibilityOf(overlay) == View.GONE } }
                waitFor { visibilityOf(overlay) == View.GONE }
                repeat(3) { if (!currentHref(fragment).contains("chapter2")) dispatchTapThroughWindow(scenario, webView, .85f, .5f); waitBriefly { currentHref(fragment).contains("chapter2") } }
                waitFor { currentHref(fragment).contains("chapter2") }
                assertTrue(currentHref(fragment).contains("chapter2"))
            } finally { scenario.close() }
        } finally { dao.deleteById(id); file.delete() }
    }

    @Test
    fun singlePagePdfKeepsProgressFiniteAndAtZero() = runBlocking {
        val id = "pdf-single-page-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.pdf")
        createPdf(file, pageCount = 1)
        dao.put(Book(id, "Single page PDF", "", file.absolutePath, "pdf"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id))
            try {
                val pdf = awaitView<PDFView>(scenario)
                assertEquals(1, pdf.pageCount)
                InstrumentationRegistry.getInstrumentation().runOnMainSync { pdf.jumpTo(0) }
                waitFor { runBlocking { dao.getById(id)?.readiumLocatorJson != null } }
                val saved = dao.getById(id)!!
                assertEquals(0, saved.currentPage)
                assertTrue(saved.progress.isFinite())
                assertEquals(0f, saved.progress, .0001f)
            } finally { scenario.close() }
        } finally { dao.deleteById(id); file.delete() }
    }

    private fun createPdf(file: File, pageCount: Int = 2) {
        val pdf = PdfDocument()
        try {
            repeat(pageCount) { index ->
                val page = pdf.startPage(PdfDocument.PageInfo.Builder(612, 792, index + 1).create())
                page.canvas.drawText("Fixture page ${index + 1}", 48f, 72f, Paint())
                pdf.finishPage(page)
            }
            file.outputStream().use(pdf::writeTo)
        } finally { pdf.close() }
    }

    private fun createEpub(file: File) {
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putText("mimetype", "application/epub+zip", stored = true)
            zip.putText("META-INF/container.xml", """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            zip.putText("OEBPS/content.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">reader-it</dc:identifier><dc:title>Reader fixture</dc:title><dc:language>es</dc:language></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="c1" href="chapter1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="chapter2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            zip.putText("OEBPS/nav.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="chapter1.xhtml">Chapter One</a></li><li><a href="chapter2.xhtml">Chapter Two</a></li></ol></nav></body></html>""")
            zip.putText("OEBPS/chapter1.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter One</title></head><body><h1>Chapter One</h1><p>First fixture page content.</p></body></html>""")
            zip.putText("OEBPS/chapter2.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter Two</title></head><body><h1>Chapter Two</h1><p>Second fixture page content.</p></body></html>""")
        }
    }

    private fun ZipOutputStream.putText(path: String, content: String, stored: Boolean = false) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        val entry = ZipEntry(path)
        if (stored) {
            entry.method = ZipEntry.STORED
            entry.size = bytes.size.toLong()
            entry.compressedSize = bytes.size.toLong()
            entry.crc = CRC32().apply { update(bytes) }.value
        }
        putNextEntry(entry)
        write(bytes)
        closeEntry()
    }

    private fun <T : View> awaitView(
        scenario: ActivityScenario<BookReaderActivity>,
        predicate: (View) -> Boolean = { it is PDFView && it.pageCount > 0 }
    ): T {
        var found: View? = null
        waitFor {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                found = findView(scenario, predicate)
            }
            found != null
        }
        @Suppress("UNCHECKED_CAST")
        return found as T
    }

    private fun awaitReadyEpubWebView(
        scenario: ActivityScenario<BookReaderActivity>,
        fragment: EpubNavigatorFragment,
        expectedChapter: String
    ): WebView {
        val webView = awaitView<WebView>(scenario) { it is WebView && it.width > 0 && it.height > 0 }
        waitFor {
            var ready = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                ready = webView.progress == 100 && fragment.currentLocator.value.href.contains(expectedChapter)
            }
            ready
        }
        return webView
    }

    private fun visibilityOf(view: View): Int {
        var visibility = View.VISIBLE
        InstrumentationRegistry.getInstrumentation().runOnMainSync { visibility = view.visibility }
        return visibility
    }

    private fun currentHref(fragment: EpubNavigatorFragment): String {
        var href = ""
        InstrumentationRegistry.getInstrumentation().runOnMainSync { href = fragment.currentLocator.value.href }
        return href
    }

    private fun dispatchTapThroughWindow(
        scenario: ActivityScenario<BookReaderActivity>, view: View, xFraction: Float, yFraction: Float
    ) {
        dispatchGestureThroughWindow(scenario, view, xFraction, yFraction, xFraction, yFraction)
    }

    private fun awaitPdfSwipeToPage(scenario: ActivityScenario<BookReaderActivity>, pdf: PDFView, targetPage: Int) {
        val currentPage = viewValue { pdf.currentPage }
        val up = targetPage > currentPage
        repeat(3) {
            if (viewValue { pdf.currentPage } == targetPage) return
            dispatchGestureThroughWindow(scenario, pdf, .5f, if (up) .78f else .22f,
                .5f, if (up) .22f else .78f)
            waitBriefly { viewValue { pdf.currentPage } == targetPage }
        }
    }

    private fun dispatchGestureThroughWindow(
        scenario: ActivityScenario<BookReaderActivity>,
        target: View,
        startXFraction: Float,
        startYFraction: Float,
        endXFraction: Float,
        endYFraction: Float
    ) {
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val targetLocation = IntArray(2)
            val decorLocation = IntArray(2)
            target.getLocationOnScreen(targetLocation)
            decor.getLocationOnScreen(decorLocation)
            val startX = targetLocation[0] - decorLocation[0] + target.width * startXFraction
            val startY = targetLocation[1] - decorLocation[1] + target.height * startYFraction
            val endX = targetLocation[0] - decorLocation[0] + target.width * endXFraction
            val endY = targetLocation[1] - decorLocation[1] + target.height * endYFraction
            val downTime = android.os.SystemClock.uptimeMillis()
            fun dispatch(action: Int, eventTime: Long, x: Float, y: Float) {
                val event = android.view.MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
                try { decor.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            dispatch(android.view.MotionEvent.ACTION_DOWN, downTime, startX, startY)
            repeat(12) { index ->
                Thread.sleep(16)
                val fraction = (index + 1) / 12f
                dispatch(android.view.MotionEvent.ACTION_MOVE, android.os.SystemClock.uptimeMillis(),
                    startX + (endX - startX) * fraction, startY + (endY - startY) * fraction)
            }
            Thread.sleep(16)
            dispatch(android.view.MotionEvent.ACTION_UP, android.os.SystemClock.uptimeMillis(), endX, endY)
        }
    }

    private fun <T> viewValue(value: () -> T): T {
        var result: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = value() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun waitBriefly(assertion: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            if (assertion()) return true
            Thread.sleep(75)
        }
        return assertion()
    }

    private fun findView(scenario: ActivityScenario<BookReaderActivity>, predicate: (View) -> Boolean): View? {
        var result: View? = null
        scenario.onActivity { activity ->
            fun visit(view: View): View? {
                if (predicate(view)) return view
                if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))?.let { return it }
                return null
            }
            result = visit(activity.window.decorView)
        }
        return result
    }

    private fun awaitFragment(scenario: ActivityScenario<BookReaderActivity>): EpubNavigatorFragment {
        var result: EpubNavigatorFragment? = null
        waitFor {
            scenario.onActivity { activity -> result = activity.supportFragmentManager.fragments.filterIsInstance<EpubNavigatorFragment>().firstOrNull() }
            result?.view != null
        }
        return result!!
    }

    private fun waitFor(assertion: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            if (assertion()) return
            Thread.sleep(100)
        }
        assertTrue("Timed out waiting for reader state", assertion())
    }
}
