package com.example.readingapp.ui.reader

import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.compose.ui.platform.ComposeView
import com.example.readingapp.Book
import com.example.readingapp.ReaderBookmark
import com.example.readingapp.ReadingDatabase
import com.github.barteksc.pdfviewer.PDFView
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.asset.FileAsset
import org.readium.r2.shared.publication.epub.EpubLayout
import org.readium.r2.shared.publication.presentation.presentation
import org.readium.r2.streamer.Streamer
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import android.util.Log

@RunWith(AndroidJUnit4::class)
class BookReaderActivityInstrumentedTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dao get() = ReadingDatabase.get(context).books()

    @Test
    fun reflowableEpubPinchDispatchChangesPersistedFontSize() = runBlocking {
        val id = "epub-pinch-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        val layout = openFixtureLayout(file)
        assertEquals("Fixture must be explicitly reflowable", EpubLayout.REFLOWABLE as EpubLayout?, layout)
        Log.i("ReaderInstrumentation", "Readium fixture layout=$layout (reflowable)")
        val preferences = com.example.readingapp.ReaderPreferences(context)
        dao.put(Book(id, "EPUB pinch fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id))
            try {
                val fragment = awaitFragment(scenario)
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                val before = preferences.fontSize.first()
                dispatchPinchThroughWindow(scenario, webView)
                val changed = waitForResult { runBlocking { preferences.fontSize.first() != before } }
                val after = preferences.fontSize.first()
                Log.i("ReaderInstrumentation", "Pinch diagnostic: href=${currentHref(fragment)}, layout=reflowable EPUB, fontSize=$before->$after; persisted preference change proves the scale-event path received the synthetic multi-pointer sequence, not physical pinch usability.")
                assertTrue("Valid synthetic two-pointer stream did not change persisted fontSize ($before->$after)", changed)
            } finally { scenario.close() }
        } finally { dao.deleteById(id); file.delete() }
    }

    @Test
    fun epubNoteLinkBackRestoresExactOriginThenExits() = runBlocking {
        val id = "epub-note-back-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        val layout = openFixtureLayout(file)
        assertEquals("Fixture must be explicitly reflowable", EpubLayout.REFLOWABLE as EpubLayout?, layout)
        Log.i("ReaderInstrumentation", "Readium fixture layout=$layout (reflowable)")
        dao.put(Book(id, "EPUB note-link fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id))
            try {
                val fragment = awaitFragment(scenario)
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                waitFor {
                    val initial = viewValue { fragment.currentLocator.value }
                    initial.locations.position != null && initial.locations.totalProgression != null
                }
                val origin = viewValue { fragment.currentLocator.value }
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    webView.evaluateJavascript("document.getElementById('note-link').click()", null)
                }
                waitFor { currentHref(fragment).contains("chapter2") }
                val destination = viewValue { fragment.currentLocator.value }
                assertNotEquals(origin.toJSON().toString(), destination.toJSON().toString())

                executeBackAndWait()
                var finishing = true
                var destroyed = true
                scenario.onActivity { finishing = it.isFinishing; destroyed = it.isDestroyed }
                assertTrue("Activity finished after first Back", !finishing && !destroyed)
                waitFor { currentHref(fragment).contains("chapter1") }
                val returned = viewValue { fragment.currentLocator.value }
                assertEquals("Activity stayed alive but locator did not return to exact origin", origin.toJSON().toString(), returned.toJSON().toString())

                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                executeBackAndWait()
                waitForResult {
                    var finishingNow = false
                    var destroyedNow = false
                    runCatching { scenario.onActivity { finishingNow = it.isFinishing; destroyedNow = it.isDestroyed } }
                    scenario.state != androidx.lifecycle.Lifecycle.State.RESUMED || finishingNow || destroyedNow
                }
                val exitState = scenario.state
                var exitFinishing = false
                var exitDestroyed = false
                runCatching { scenario.onActivity { exitFinishing = it.isFinishing; exitDestroyed = it.isDestroyed } }
                Log.i("ReaderInstrumentation", "Second Back lifecycle: state=$exitState finishing=$exitFinishing destroyed=$exitDestroyed")
                assertTrue("Second Back did not exit reader: state=$exitState finishing=$exitFinishing destroyed=$exitDestroyed",
                    exitFinishing || exitDestroyed || exitState != androidx.lifecycle.Lifecycle.State.RESUMED)
            } finally { runCatching { scenario.close() } }
        } finally { dao.deleteById(id); file.delete() }
    }

    @Test
    fun epubContentsJumpBackRestoresExactOrigin() = runBlocking {
        val id = "epub-toc-back-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        dao.put(Book(id, "EPUB contents fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id))
            try {
                val fragment = awaitFragment(scenario)
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                waitFor {
                    val locator = viewValue { fragment.currentLocator.value }
                    locator.locations.position != null && locator.locations.totalProgression != null
                }
                val origin = viewValue { fragment.currentLocator.value }
                dispatchTapThroughWindow(scenario, webView, .5f, .5f)
                awaitView<ComposeView>(scenario) { it is ComposeView && it.visibility == View.VISIBLE }
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                waitFor { device.findObject(By.text(context.getString(com.example.readingapp.R.string.reader_action_index))) != null }
                device.findObject(By.text(context.getString(com.example.readingapp.R.string.reader_action_index))).click()
                waitFor { device.findObject(By.text("Chapter Two")) != null }
                device.findObject(By.text("Chapter Two")).click()
                waitFor { currentHref(fragment).contains("chapter2") }
                val destination = viewValue { fragment.currentLocator.value }
                assertNotEquals(origin.toJSON().toString(), destination.toJSON().toString())

                executeBackAndWait()
                var finishing = true
                var destroyed = true
                scenario.onActivity { finishing = it.isFinishing; destroyed = it.isDestroyed }
                assertTrue("Activity finished after Back from contents jump", !finishing && !destroyed)
                waitFor { currentHref(fragment).contains("chapter1") }
                val returned = viewValue { fragment.currentLocator.value }
                assertEquals("First Back after contents jump did not restore exact origin", origin.toJSON().toString(), returned.toJSON().toString())
                scenario.close()
            } finally { runCatching { scenario.close() } }
        } finally { dao.deleteById(id); file.delete() }
    }

    @Test
    fun epubBookmarkJumpBackRestoresExactOrigin() = runBlocking {
        val id = "epub-bookmark-back-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        dao.put(Book(id, "EPUB bookmark fixture", "", file.absolutePath, "epub"))
        val destination = fixtureLocator(file, "chapter2.xhtml")
        assertTrue("Fixture TOC locator has unexpected Chapter Two href: ${destination.href}", destination.href.endsWith("OEBPS/chapter2.xhtml"))
        dao.putBookmark(ReaderBookmark(id, destination.toJSON().toString(), "Chapter Two"))
        try {
            assertTrue(
                "Seeded bookmark was not persisted in Room",
                dao.observeBookmarks(id).first().any { it.locatorJson == destination.toJSON().toString() },
            )
            val scenario = ActivityScenario.launch<BookReaderActivity>(Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id))
            try {
                val fragment = awaitFragment(scenario)
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                waitFor {
                    val locator = viewValue { fragment.currentLocator.value }
                    locator.locations.position != null && locator.locations.totalProgression != null
                }
                val origin = viewValue { fragment.currentLocator.value }
                assertTrue("Reader did not settle at Chapter One", origin.href.contains("chapter1"))
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

                dispatchTapThroughWindow(scenario, webView, .5f, .5f)
                awaitView<ComposeView>(scenario) { it is ComposeView && it.visibility == View.VISIBLE }
                device.findObject(By.text(context.getString(com.example.readingapp.R.string.reader_action_index))).click()
                device.findObject(By.text(context.getString(com.example.readingapp.R.string.reader_tab_bookmarks))).click()
                waitFor { device.findObject(By.text("Chapter Two")) != null }
                assertNotNull("Seeded Room bookmark is not visible in the bookmarks UI", device.findObject(By.text("Chapter Two")))
                device.findObject(By.text("Chapter Two")).click()
                waitFor {
                    viewValue { fragment.currentLocator.value }.toJSON().toString() != origin.toJSON().toString()
                }
                val arrived = viewValue { fragment.currentLocator.value }
                assertNotEquals("Bookmark selection did not change the current locator", origin.toJSON().toString(), arrived.toJSON().toString())
                assertTrue("Bookmark selection did not navigate to Chapter Two", arrived.href.contains("chapter2"))

                executeBackAndWait()
                var finishing = true
                var destroyed = true
                scenario.onActivity { finishing = it.isFinishing; destroyed = it.isDestroyed }
                assertTrue("Activity finished after Back from bookmark jump", !finishing && !destroyed)
                waitFor { currentHref(fragment).contains("chapter1") }
                val returned = viewValue { fragment.currentLocator.value }
                assertEquals("Bookmark jump Back did not restore exact origin", origin.toJSON().toString(), returned.toJSON().toString())
            } finally { runCatching { scenario.close() } }
        } finally { dao.deleteById(id); file.delete() }
    }

    @Test
    fun locatorHistoryRestoresExactLocatorAndBoundsPinchFontSize() {
        val locator = Locator(
            href = "OEBPS/chapter1.xhtml",
            type = "application/xhtml+xml",
            title = "Chapter One",
            locations = Locator.Locations(progression = .4375, totalProgression = .21875),
        )
        val history = ReaderLocatorHistory()
        history.push(locator)

        assertEquals(locator.toJSON().toString(), history.pop()?.toJSON().toString())
        assertEquals(null, history.pop())
        assertEquals(36f, scaledReaderFontSize(35f, 1.5f), .001f)
        assertEquals(12f, scaledReaderFontSize(13f, .5f), .001f)
    }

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
        createEpub(file, longChapterTwo = true)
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
    fun epubControlOverlayTogglesWithoutRecreatingNavigator() = runBlocking {
        val id = "epub-remount-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        dao.put(Book(id, "EPUB remount fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(
                Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id)
            )
            try {
                val fragment = awaitFragment(scenario)
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                val overlay = awaitView<ComposeView>(scenario) { it is ComposeView }
                dispatchTapThroughWindow(scenario, webView, .5f, .5f)
                waitFor { visibilityOf(overlay) == View.VISIBLE }
                assertSame(fragment, awaitFragment(scenario))
                assertSame(webView, awaitView<WebView>(scenario) { it is WebView && it.width > 0 && it.height > 0 })
            } finally {
                runCatching { scenario.close() }
            }
        } finally {
            dao.deleteById(id)
            file.delete()
        }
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

    @Test
    fun epubTeleprompterAutoScrollsPausesOnTapAndResumesOnLightSwipe() = runBlocking {
        val id = "epub-teleprompter-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file, longChapterOne = true)
        dao.put(Book(id, "Teleprompter EPUB fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(
                Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id)
            )
            try {
                val fragment = awaitFragment(scenario)
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

                // Reveal reader controls and activate Teleprompter ("Auto")
                dispatchTapThroughWindow(scenario, webView, .5f, .5f)
                awaitView<ComposeView>(scenario) { it is ComposeView && it.visibility == View.VISIBLE }
                val autoLabel = context.getString(com.example.readingapp.R.string.reader_action_teleprompter)
                waitFor { device.findObject(By.text(autoLabel)) != null }
                device.findObject(By.text(autoLabel)).click()

                // Verify WebView scrolls automatically
                val startScrollY = viewValue { webView.scrollY }
                waitFor { viewValue { webView.scrollY } > startScrollY + 40 }

                // Tap screen once -> should pause immediately and show paused hint
                dispatchTapThroughWindow(scenario, webView, .5f, .5f)
                val pausedHint = context.getString(com.example.readingapp.R.string.teleprompter_status_paused_both)
                waitFor { device.findObject(By.text(pausedHint)) != null }
                val pausedScrollY = viewValue { webView.scrollY }
                Thread.sleep(350)
                val settledScrollY = viewValue { webView.scrollY }
                assertTrue("Expected teleprompter to remain paused (before=$pausedScrollY, after=$settledScrollY)",
                    kotlin.math.abs(settledScrollY - pausedScrollY) <= 4)

                // Double-tap -> should resume auto-scrolling immediately
                dispatchDoubleTapThroughWindow(scenario, webView, .5f, .5f)
                val afterDoubleTapScrollY = viewValue { webView.scrollY }
                waitFor { viewValue { webView.scrollY } > afterDoubleTapScrollY + 40 }

                // Tap to pause again, then light upward swipe -> should also resume auto-scrolling
                dispatchTapThroughWindow(scenario, webView, .5f, .5f)
                waitFor { device.findObject(By.text(pausedHint)) != null }
                dispatchGestureThroughWindow(scenario, webView, .5f, .62f, .5f, .48f)
                val afterSwipeScrollY = viewValue { webView.scrollY }
                waitFor { viewValue { webView.scrollY } > afterSwipeScrollY + 40 }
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
    fun pagedModeBlocksTeleprompterAndTurnsPagesWithCleanMenuDismiss() = runBlocking {
        val id = "epub-paged-mode-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        val preferences = com.example.readingapp.ReaderPreferences(context)
        val previousScrollPref = preferences.continuousScroll.first()
        preferences.setContinuousScroll(false)
        dao.put(Book(id, "Paged EPUB fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(
                Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id)
            )
            try {
                val fragment = awaitFragment(scenario)
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                val overlay = awaitView<ComposeView>(scenario) { it is ComposeView && it.visibility == View.GONE }
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

                // Tap center -> reveal menu; verify "Páginas" badge is visible and "Auto" is disabled
                dispatchTapThroughWindow(scenario, webView, .5f, .5f)
                waitFor { visibilityOf(overlay) == View.VISIBLE }
                val pagedBadge = context.getString(com.example.readingapp.R.string.reader_mode_badge_paged)
                waitFor { device.findObject(By.text(pagedBadge)) != null }
                val autoLabel = context.getString(com.example.readingapp.R.string.reader_action_teleprompter)
                val autoObj = device.findObject(By.text(autoLabel))
                assertNotNull("Expected Auto button in shelf", autoObj)
                // Tapping disabled Auto must keep controls open and not enter teleprompter
                autoObj.click()
                Thread.sleep(200)
                assertEquals(View.VISIBLE, visibilityOf(overlay))

                // Tap right edge WHILE menu is open -> must dismiss menu instead of turning page
                dispatchTapThroughWindow(scenario, webView, .90f, .5f)
                waitFor { visibilityOf(overlay) == View.GONE }
                assertTrue("Expected edge tap while menu open to stay on chapter1", currentHref(fragment).contains("chapter1"))

                // Now with menu closed, tap right edge -> turns to chapter2 with page-turn overlay
                repeat(3) {
                    if (!currentHref(fragment).contains("chapter2")) {
                        dispatchTapThroughWindow(scenario, webView, .90f, .5f)
                        waitBriefly { currentHref(fragment).contains("chapter2") }
                    }
                }
                waitFor { currentHref(fragment).contains("chapter2") }
                assertTrue(currentHref(fragment).contains("chapter2"))
                scenario.close()
            } finally {
                runCatching { scenario.close() }
            }
        } finally {
            preferences.setContinuousScroll(previousScrollPref)
            dao.deleteById(id)
            file.delete()
        }
    }

    @Test
    fun pagedModeUnifiedCurlDragsTurnForwardBackwardCancelAndBlockVerticalSwipe() = runBlocking {
        val id = "epub-curl-drags-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file)
        val preferences = com.example.readingapp.ReaderPreferences(context)
        val previousScrollPref = preferences.continuousScroll.first()
        val previousAnimPref = preferences.readerSettings.first().pageTurnAnimation
        preferences.setContinuousScroll(false)
        preferences.setPageTurnAnimation(PageTurnAnimationStyle.CURL.prefValue)
        dao.put(Book(id, "Paged curl drags fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(
                Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id)
            )
            try {
                val fragment = awaitFragment(scenario)
                awaitReadyEpubWebView(scenario, fragment, "chapter1")
                val readerSurface = awaitView<PinchGestureContainer>(scenario) { it is PinchGestureContainer && it.width > 0 && it.height > 0 }
                val curlOverlay = awaitView<PageTurnOverlayView>(scenario) { it is PageTurnOverlayView }

                // 1. Vertical upward swipe in paged mode must NOT turn page.
                dispatchGestureThroughWindow(scenario, readerSurface, .50f, .78f, .50f, .22f)
                Thread.sleep(350)
                assertTrue("Vertical swipe should stay on chapter1", currentHref(fragment).contains("chapter1"))
                assertEquals(View.GONE, visibilityOf(curlOverlay))

                // 2. Middle-edge interactive drag forward advances cleanly to chapter2 and hides overlay.
                dispatchGestureThroughWindow(scenario, readerSurface, .84f, .50f, .20f, .50f)
                waitFor { currentHref(fragment).contains("chapter2") && visibilityOf(curlOverlay) == View.GONE }

                // 3. Middle-edge backward pull-in drag returns cleanly to chapter1 and hides overlay.
                dispatchGestureThroughWindow(scenario, readerSurface, .16f, .50f, .82f, .50f)
                waitFor { currentHref(fragment).contains("chapter1") && visibilityOf(curlOverlay) == View.GONE }

                // 4. Short slow forward drag (< 24% width) cancels and reverts cleanly back to chapter1.
                dispatchGestureThroughWindow(scenario, readerSurface, .80f, .76f, .71f, .76f)
                waitFor { visibilityOf(curlOverlay) == View.GONE }
                Thread.sleep(250)
                assertTrue("Cancelled drag must stay on chapter1", currentHref(fragment).contains("chapter1"))

                // 5. Bottom-right corner drag forward advances cleanly to chapter2.
                dispatchGestureThroughWindow(scenario, readerSurface, .90f, .88f, .20f, .72f)
                waitFor { currentHref(fragment).contains("chapter2") && visibilityOf(curlOverlay) == View.GONE }
                scenario.close()
            } finally {
                runCatching { scenario.close() }
            }
        } finally {
            preferences.setContinuousScroll(previousScrollPref)
            preferences.setPageTurnAnimation(previousAnimPref)
            dao.deleteById(id)
            file.delete()
        }
    }

    @Test
    fun epubTeleprompterChapterAdvanceStartsGuideAtFirstLineWithoutTeleport() = runBlocking {
        val id = "epub-teleprompter-ch-entry-it-${System.currentTimeMillis()}"
        val file = File(context.filesDir, "$id.epub")
        createEpub(file, longChapterOne = false, longChapterTwo = true)
        val preferences = com.example.readingapp.ReaderPreferences(context)
        val previousScrollPref = preferences.continuousScroll.first()
        val previousSpeed = preferences.readerSettings.first().teleprompterSpeedDpPerSec
        preferences.setContinuousScroll(true)
        preferences.setTeleprompterSpeed(100f)
        dao.put(Book(id, "Teleprompter chapter entry fixture", "", file.absolutePath, "epub"))
        try {
            val scenario = ActivityScenario.launch<BookReaderActivity>(
                Intent(context, BookReaderActivity::class.java).putExtra(BookReaderActivity.EXTRA_BOOK_ID, id)
            )
            try {
                val fragment = awaitFragment(scenario)
                val webView = awaitReadyEpubWebView(scenario, fragment, "chapter1")
                val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

                // Reveal controls and activate Teleprompter on short Chapter 1 so it advances into Chapter 2.
                dispatchTapThroughWindow(scenario, webView, .5f, .5f)
                awaitView<ComposeView>(scenario) { it is ComposeView && it.visibility == View.VISIBLE }
                val autoLabel = context.getString(com.example.readingapp.R.string.reader_action_teleprompter)
                waitFor { device.findObject(By.text(autoLabel)) != null }
                device.findObject(By.text(autoLabel)).click()

                // Poll without waitForIdleSync() so we observe live frames while Choreographer + guide animate!
                val deadline = System.currentTimeMillis() + 15_000L
                while (System.currentTimeMillis() < deadline && !currentHref(fragment).contains("chapter2")) {
                    Thread.sleep(40)
                }
                assertTrue("Timed out waiting for chapter2", currentHref(fragment).contains("chapter2"))
                // Capture guide & scrollY across live frames right after Chapter 2 becomes active.
                val samples = mutableListOf<Pair<Float, Int>>()
                repeat(8) {
                    val guide = viewValue {
                        var g = -1f
                        scenario.onActivity { g = it.currentTeleprompterGuideFraction }
                        g
                    }
                    val scrollY = viewValue { findActiveEpubWebView(fragment.requireView())?.scrollY ?: -1 }
                    samples.add(guide to scrollY)
                    Thread.sleep(60)
                }
                val summary = samples.joinToString { (g, sy) -> "(g=${"%.3f".format(g)},y=$sy)" }
                Log.i("ReaderInstrumentation", "Ch2 live samples: $summary")
                val firstGuide = samples.first().first
                val lastGuide = samples.last().first
                val maxScrollDuringLeadIn = samples.maxOf { it.second }
                assertTrue("Expected guide to start near line 1 (< 0.18f), samples=$summary", firstGuide < 0.18f)
                assertTrue("Expected guide to glide smoothly downward without jumping straight to 0.30f, samples=$summary", lastGuide > firstGuide && lastGuide < 0.295f)
                assertTrue("Expected Chapter 2 to stay at top during lead-in (maxScroll=$maxScrollDuringLeadIn), samples=$summary", maxScrollDuringLeadIn <= 12)
                // Once lead-in finishes (~2.3s at 100 dp/s), Chapter 2 resumes scrolling smoothly.
                val scrollDeadline = System.currentTimeMillis() + 10_000L
                while (System.currentTimeMillis() < scrollDeadline &&
                    (viewValue { findActiveEpubWebView(fragment.requireView())?.scrollY ?: 0 }) <= 40
                ) {
                    Thread.sleep(80)
                }
                val finalScrollY = viewValue { findActiveEpubWebView(fragment.requireView())?.scrollY ?: 0 }
                assertTrue("Expected Chapter 2 to scroll after top lead-in completed (finalScrollY=$finalScrollY)", finalScrollY > 40)
                scenario.close()
            } finally {
                runCatching { scenario.close() }
            }
        } finally {
            preferences.setContinuousScroll(previousScrollPref)
            preferences.setTeleprompterSpeed(previousSpeed)
            dao.deleteById(id)
            file.delete()
        }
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

    private fun createEpub(file: File, longChapterTwo: Boolean = false, longChapterOne: Boolean = false) {
        val extraChapterOne = if (longChapterOne) {
            (1..60).joinToString("") { idx ->
                "<p>Paragraph $idx of chapter one with enough readable body text to span multiple viewport screens for teleprompter verification.</p>"
            }
        } else ""
        val extraParagraphs = if (longChapterTwo) {
            (1..60).joinToString("") { idx ->
                "<p>Paragraph $idx of chapter two with enough readable body text to span multiple viewport screens during scroll restoration.</p>"
            }
        } else ""
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putText("mimetype", "application/epub+zip", stored = true)
            zip.putText("META-INF/container.xml", """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            zip.putText("OEBPS/content.opf", """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" prefix="rendition: http://www.idpf.org/vocab/rendition/#" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">reader-it</dc:identifier><dc:title>Reader fixture</dc:title><dc:language>es</dc:language><meta property="rendition:layout">reflowable</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="c1" href="chapter1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="chapter2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            zip.putText("OEBPS/nav.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="chapter1.xhtml">Chapter One</a></li><li><a href="chapter2.xhtml">Chapter Two</a></li></ol></nav></body></html>""")
            zip.putText("OEBPS/chapter1.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter One</title></head><body><h1>Chapter One</h1><p>First fixture page content. <a id="note-link" href="chapter2.xhtml#note">Note</a></p>$extraChapterOne</body></html>""")
            zip.putText("OEBPS/chapter2.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Chapter Two</title></head><body><h1>Chapter Two</h1><aside id="note"><p>Fixture note.</p></aside><p>Second fixture page content.</p>$extraParagraphs</body></html>""")
        }
    }

    @OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)
    private fun openFixtureLayout(file: File): EpubLayout? = runBlocking {
        val publication = Streamer(context).open(FileAsset(file), allowUserInteraction = false).getOrThrow()
        publication.metadata.presentation.layout
    }

    @OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)
    private fun fixtureLocator(file: File, chapterHref: String): Locator = runBlocking {
        val publication = Streamer(context).open(FileAsset(file), allowUserInteraction = false).getOrThrow()
        val link = publication.readingOrder.first { it.href.endsWith(chapterHref) }
        publication.locatorFromLink(link) ?: error("No locator generated for fixture chapter $chapterHref")
    }

    private fun executeBackAndWait() {
        val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("input keyevent KEYCODE_BACK")
        android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() }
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

    private fun dispatchPinchThroughWindow(scenario: ActivityScenario<BookReaderActivity>, target: View) {
        val center = FloatArray(2)
        scenario.onActivity {
            val location = IntArray(2)
            target.getLocationOnScreen(location)
            center[0] = location[0] + target.width / 2f
            center[1] = location[1] + target.height / 2f
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val downTime = android.os.SystemClock.uptimeMillis()
        val properties = Array(2) { index -> MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun inject(action: Int, spread: Float, pointerCount: Int) {
            val coordinates = Array(pointerCount) { index -> MotionEvent.PointerCoords().apply {
                x = center[0] + if (index == 0) -spread else spread
                y = center[1]
                pressure = 1f
                size = 1f
            } }
            val motion = MotionEvent.obtain(
                downTime, android.os.SystemClock.uptimeMillis(), action, pointerCount,
                properties.take(pointerCount).toTypedArray(), coordinates, 0, 0, 1f, 1f,
                0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0
            )
            try { assertTrue("MotionEvent injection rejected action=$action", automation.injectInputEvent(motion, true)) }
            finally { motion.recycle() }
        }
        inject(MotionEvent.ACTION_DOWN, 24f, 1)
        inject(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 24f, 2)
        repeat(8) { index ->
            Thread.sleep(25)
            inject(MotionEvent.ACTION_MOVE, 24f + (index + 1) * 8f, 2)
        }
        inject(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 88f, 2)
        inject(MotionEvent.ACTION_UP, 88f, 1)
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

    private fun dispatchDoubleTapThroughWindow(
        scenario: ActivityScenario<BookReaderActivity>,
        target: View,
        xFraction: Float,
        yFraction: Float,
    ) {
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            val targetLocation = IntArray(2)
            val decorLocation = IntArray(2)
            target.getLocationOnScreen(targetLocation)
            decor.getLocationOnScreen(decorLocation)
            val x = targetLocation[0] - decorLocation[0] + target.width * xFraction
            val y = targetLocation[1] - decorLocation[1] + target.height * yFraction
            fun sendTap() {
                val downTime = android.os.SystemClock.uptimeMillis()
                val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
                try { decor.dispatchTouchEvent(down) } finally { down.recycle() }
                Thread.sleep(20)
                val up = MotionEvent.obtain(downTime, android.os.SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
                try { decor.dispatchTouchEvent(up) } finally { up.recycle() }
            }
            sendTap()
            Thread.sleep(80)
            sendTap()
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
        assertTrue("Timed out waiting for reader state", waitForResult(assertion))
    }

    private fun waitForResult(assertion: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadline) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            if (assertion()) return true
            Thread.sleep(100)
        }
        return assertion()
    }
}
