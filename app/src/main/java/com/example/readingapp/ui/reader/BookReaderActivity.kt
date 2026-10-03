package com.example.readingapp.ui.reader

import android.os.Bundle
import android.view.View
import android.content.pm.ActivityInfo
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import com.github.barteksc.pdfviewer.PDFView
import androidx.lifecycle.lifecycleScope
import com.example.readingapp.Book
import com.example.readingapp.BookDao
import com.example.readingapp.isCurrentSearchRequest
import com.example.readingapp.readiumProgress
import com.example.readingapp.R
import com.example.readingapp.ReaderBookmark
import com.example.readingapp.ReaderPalette
import com.example.readingapp.ReaderPreferences
import com.example.readingapp.ReadingDatabase
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import org.readium.adapters.pdfium.document.PdfiumDocumentFactory
import org.readium.r2.navigator.VisualNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.Search
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.asset.FileAsset
import org.readium.r2.shared.publication.epub.EpubLayout
import org.readium.r2.shared.publication.presentation.presentation
import org.readium.r2.streamer.Streamer
import org.readium.r2.shared.publication.services.search.SearchIterator
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.publication.services.search.isSearchable

@OptIn(ExperimentalReadiumApi::class, Search::class)
class BookReaderActivity : FragmentActivity() {
    private lateinit var dao: BookDao
    private lateinit var host: FrameLayout
    private lateinit var navigatorContainer: FrameLayout
    private var publication: Publication? = null
    private var navigator: VisualNavigator? = null
    private var book: Book? = null
    private var saveJob: Job? = null
    private var searchJob: Job? = null
    private var controlsVisible by mutableStateOf(false)
    private var status by mutableStateOf(ReaderStatus.Loading)
    private var panel by mutableStateOf(ReaderPanel.None)
    private var navigationTab by mutableStateOf(ReaderNavTab.Contents)
    private var selectedFontSize by mutableFloatStateOf(18f)
    private var selectedPalette by mutableStateOf(ReaderPalette.LIGHT)
    private var selectedFontFamily by mutableStateOf("system")
    private var selectedLineHeight by mutableFloatStateOf(1.55f)
    private var selectedPageMargin by mutableFloatStateOf(18f)
    private var selectedJustified by mutableStateOf(false)
    private var selectedContinuousScroll by mutableStateOf(true)
    private var highContrast by mutableStateOf(false)
    private var supportsReflowPrefs by mutableStateOf(true)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<Locator>>(emptyList())
    private var searchInProgress by mutableStateOf(false)
    private var bookmarkItems by mutableStateOf<List<ReaderBookmark>>(emptyList())
    private var reduceMotion by mutableStateOf(false)
    private var previousOrientation: Int = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var previousKeepScreenOn: Boolean = false
    private var pdfView: PDFView? = null
    private var overlayView: ComposeView? = null
    private var pdfPage by mutableIntStateOf(0)
    private var pdfPageCount by mutableIntStateOf(0)
    private var currentLocator by mutableStateOf<Locator?>(null)
    private var searchGeneration = 0L
    private var locatorHistorySize by mutableIntStateOf(0)
    private val locatorHistory = ReaderLocatorHistory { locatorHistorySize = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Navigator fragments are recreated only after the Room-backed publication is reopened.
        super.onCreate(null)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        dao = ReadingDatabase.get(applicationContext).books()
        previousOrientation = requestedOrientation
        previousKeepScreenOn = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        if (bookId.isNullOrBlank()) { finish(); return }

        host = FrameLayout(this)
        navigatorContainer = PinchGestureContainer(this).apply { id = View.generateViewId() }
        host.addView(navigatorContainer, FrameLayout.LayoutParams(-1, -1))
        val overlay = ComposeView(this).apply {
            isClickable = false
            isFocusable = false
            setContent {
                SideEffect {
                    syncOverlayVisibility()
                }
                val chrome = readerChrome(selectedPalette, highContrast)
                val immersive = status == ReaderStatus.Ready && !controlsVisible && panel == ReaderPanel.None
                LaunchedEffect(chrome.isLight, immersive) {
                    applyReaderSystemBars(chrome.isLight, immersive)
                }
                MaterialTheme(colorScheme = readerColorScheme(chrome)) {
                    BackHandler {
                        when {
                            panel != ReaderPanel.None -> {
                                closePanel()
                            }
                            else -> {
                                val previousLocator = locatorHistory.pop()
                                when {
                                    previousLocator != null -> {
                                        goToLocator(previousLocator, addToHistory = false)
                                    }
                                    controlsVisible -> {
                                        controlsVisible = false
                                    }
                                    else -> {
                                        finish()
                                    }
                                }
                            }
                        }
                    }
                    val isPdf = book?.format == "pdf"
                    val chapterLabel = when {
                        isPdf && pdfPageCount > 0 -> getString(R.string.page_count, pdfPage + 1, pdfPageCount)
                        else -> chapterLabelFor(currentLocator)
                    }
                    val progressPercent = when {
                        isPdf && pdfPageCount > 0 -> ((pdfPage + 1) * 100 / pdfPageCount).coerceIn(0, 100)
                        else -> ((currentLocator?.locations?.totalProgression ?: currentLocator?.locations?.progression ?: 0.0) * 100).roundToInt().coerceIn(0, 100)
                    }
                    ReaderOverlay(
                        status = status,
                        title = book?.title.orEmpty(),
                        chrome = chrome,
                        reduceMotion = reduceMotion,
                        isPdf = isPdf,
                        supportsReflowPrefs = supportsReflowPrefs,
                        controlsVisible = controlsVisible,
                        panel = panel,
                        navTab = navigationTab,
                        chapterLabel = chapterLabel,
                        progressPercent = progressPercent,
                        toc = publication?.tableOfContents.orEmpty(),
                        currentHref = currentLocator?.href,
                        bookmarks = bookmarkItems,
                        canBookmark = currentLocator != null,
                        searchAvailable = publication?.isSearchable == true,
                        searchQuery = searchQuery,
                        searchResults = searchResults,
                        searchInProgress = searchInProgress,
                        appearance = ReaderAppearanceState(
                            fontSize = selectedFontSize,
                            palette = selectedPalette,
                            fontFamily = selectedFontFamily,
                            lineHeight = selectedLineHeight,
                            pageMarginDp = selectedPageMargin,
                            justified = selectedJustified,
                            continuousScroll = selectedContinuousScroll,
                        ),
                        onToggleControls = { controlsVisible = !controlsVisible; syncOverlayVisibility() },
                        onClosePanel = { closePanel() },
                        onBack = { finish() },
                        onOpenNavigation = { tab -> navigationTab = tab; panel = ReaderPanel.Navigation; invalidateSearch() },
                        onOpenAppearance = { panel = ReaderPanel.Appearance; invalidateSearch() },
                        onNavTab = { tab -> navigationTab = tab; if (tab == ReaderNavTab.Search) invalidateSearch() },
                        onBookmark = { saveCurrentBookmark(); navigationTab = ReaderNavTab.Bookmarks; panel = ReaderPanel.Navigation; invalidateSearch() },
                        onOpenBookmark = { json ->
                            runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull()?.let(::goToLocator)
                            closePanel()
                        },
                        onRemoveBookmark = { json -> lifecycleScope.launch(Dispatchers.IO) { dao.removeBookmark(bookId, json) } },
                        onSelectLink = { link ->
                            publication?.locatorFromLink(link)?.let(::goToLocator)
                            closePanel()
                        },
                        onOpenSearchResult = { locator ->
                            goToLocator(locator)
                            closePanel()
                        },
                        onSearchQuery = { query ->
                            searchQuery = query
                            invalidateSearch()
                            searchResults = emptyList()
                        },
                        onSearchSubmit = { search(searchQuery) },
                        onPalette = { palette -> lifecycleScope.launch { ReaderPreferences(applicationContext).setReaderTheme(palette) } },
                        onFontSizeDelta = { delta -> lifecycleScope.launch { ReaderPreferences(applicationContext).setFontSize((selectedFontSize + delta).coerceIn(12f, 36f)) } },
                        onFontSizeCommit = { value -> lifecycleScope.launch { ReaderPreferences(applicationContext).setFontSize(value.coerceIn(12f, 36f)) } },
                        onFontFamily = { family -> lifecycleScope.launch { ReaderPreferences(applicationContext).setFontFamily(family) } },
                        onLineHeightCommit = { value -> lifecycleScope.launch { ReaderPreferences(applicationContext).setLineHeight(value.coerceIn(1.1f, 2.2f)) } },
                        onPageMarginCommit = { value -> lifecycleScope.launch { ReaderPreferences(applicationContext).setPageMargin(value.coerceIn(0f, 48f)) } },
                        onJustified = { justified -> lifecycleScope.launch { ReaderPreferences(applicationContext).setJustified(justified) } },
                        onContinuousScroll = { scroll -> lifecycleScope.launch { ReaderPreferences(applicationContext).setContinuousScroll(scroll) } },
                    )
                }
            }
        }
        overlayView = overlay
        host.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(host)
        lifecycleScope.launch { loadBook(bookId) }
    }

    private fun applyReaderSystemBars(isLight: Boolean, immersive: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = isLight
        controller.isAppearanceLightNavigationBars = isLight
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersive) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private suspend fun loadBook(bookId: String) {
        status = ReaderStatus.Loading
        val loaded = withContext(Dispatchers.IO) { ReadingDatabase.get(applicationContext).books().getById(bookId) }
        if (loaded == null) { status = ReaderStatus.Error; return }
        book = loaded
        lifecycleScope.launch { dao.observeBookmarks(bookId).collectLatest { bookmarkItems = it } }
        val preferences = ReaderPreferences(applicationContext)
        lifecycleScope.launch { preferences.fontSize.collectLatest { selectedFontSize = it } }
        lifecycleScope.launch { preferences.readerTheme.collectLatest { colors -> selectedPalette = ReaderPalette.entries.firstOrNull { it.colors == colors } ?: ReaderPalette.LIGHT } }
        lifecycleScope.launch { preferences.fontFamily.collectLatest { selectedFontFamily = it } }
        lifecycleScope.launch { preferences.lineHeightMultiplier.collectLatest { selectedLineHeight = it } }
        lifecycleScope.launch { preferences.pageMarginDp.collectLatest { selectedPageMargin = it } }
        lifecycleScope.launch { preferences.justifiedText.collectLatest { selectedJustified = it } }
        lifecycleScope.launch { preferences.continuousScroll.collectLatest { selectedContinuousScroll = it } }
        lifecycleScope.launch { preferences.highContrast.collectLatest { highContrast = it } }
        lifecycleScope.launch {
            combine(preferences.readerOrientation, preferences.keepScreenAwake, preferences.reduceMotion) { orientation, keepOn, motion ->
                Triple(orientation, keepOn, motion)
            }.collectLatest { (orientation, keepOn, motion) ->
                requestedOrientation = when (orientation) {
                    "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                reduceMotion = motion
            }
        }
        openBook(loaded)
    }

    private suspend fun openBook(loaded: Book) {
        try {
            val opened = withContext(Dispatchers.IO) {
                val file = File(loaded.filePath)
                require(file.isFile && file.canRead())
                Streamer(applicationContext, pdfFactory = PdfiumDocumentFactory(applicationContext))
                    .open(FileAsset(file), allowUserInteraction = false)
                    .getOrThrow()
            }
            publication = opened
            val reflowable = opened.metadata.presentation.layout != EpubLayout.FIXED
            supportsReflowPrefs = reflowable
            val initial = loaded.readiumLocatorJson?.let { runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull() }
                ?: legacyLocator(loaded, opened)
            val factory = when {
                opened.conformsTo(Publication.Profile.EPUB) -> {
                    val preferences = ReaderPreferences(applicationContext)
                    val prefs = withContext(Dispatchers.IO) { epubPreferences(preferences, reflowable) }
                    EpubNavigatorFragment.createFactory(
                        publication = opened,
                        initialLocator = initial,
                        listener = object : EpubNavigatorFragment.Listener {
                            override fun shouldJumpToLink(link: Link): Boolean {
                                val source = currentLocator
                                val destination = opened.locatorFromLink(link)
                                val shouldSave = source != null && destination != null &&
                                    source.toJSON().toString() != destination.toJSON().toString()
                                if (shouldSave) locatorHistory.push(source!!)
                                return true
                            }

                            override fun onTap(point: android.graphics.PointF): Boolean {
                                val width = navigatorContainer.width.toFloat().coerceAtLeast(1f)
                                if (point.x < width * .2f) navigator?.goBackward(true) {}
                                else if (point.x > width * .8f) navigator?.goForward(true) {}
                                else { controlsVisible = !controlsVisible; syncOverlayVisibility() }
                                return true
                            }
                        },
                        initialPreferences = prefs
                    )
                }
                opened.conformsTo(Publication.Profile.PDF) -> {
                    val firstLink = opened.readingOrder.firstOrNull() ?: error("unsupported")
                    val restoredPage = initial?.locations?.fragments?.firstNotNullOfOrNull { Regex("page=(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull()?.minus(1) }
                        ?: loaded.currentPage
                    val view = PDFView(this, null).apply {
                        contentDescription = getString(R.string.reader_pdf_content_description, loaded.title)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    }
                    var initialFitApplied = false
                    pdfView = view
                    navigatorContainer.addView(view, FrameLayout.LayoutParams(-1, -1))
                    view.fromFile(File(loaded.filePath))
                        .defaultPage(restoredPage.coerceAtLeast(0))
                        .enableSwipe(true)
                        .enableDoubletap(true)
                        .swipeHorizontal(false)
                        .spacing((12 * resources.displayMetrics.density).toInt())
                        .onLoad { count -> pdfPageCount = count }
                        .onPageChange { page, count ->
                            pdfPage = page
                            pdfPageCount = count
                            val progression = page.toDouble() / (count - 1).coerceAtLeast(1)
                            val locator = Locator(
                                href = firstLink.href,
                                type = firstLink.type ?: "application/pdf",
                                title = loaded.title,
                                locations = Locator.Locations(fragments = listOf("page=${page + 1}"), totalProgression = progression)
                            )
                            currentLocator = locator
                            saveLocatorDebounced(loaded, locator)
                        }
                        .onRender { _, _, _ ->
                            if (!initialFitApplied) {
                                initialFitApplied = true
                                view.fitToWidth()
                                view.jumpTo(restoredPage.coerceIn(0, (view.pageCount - 1).coerceAtLeast(0)), false)
                            }
                        }
                        .onTap { event ->
                            val fraction = event.x / view.width.coerceAtLeast(1).toFloat()
                            if (fraction in .2f.. .8f) { controlsVisible = !controlsVisible; syncOverlayVisibility() }
                            else if (fraction < .2f) view.jumpTo((view.currentPage - 1).coerceAtLeast(0))
                            else view.jumpTo((view.currentPage + 1).coerceAtMost(view.pageCount - 1))
                            true
                        }
                        .onError { status = ReaderStatus.Error }
                        .load()
                    currentLocator = initial
                    status = ReaderStatus.Ready
                    syncOverlayVisibility()
                    return
                }
                else -> error("unsupported")
            }
            supportFragmentManager.fragmentFactory = factory
            val fragment = factory.instantiate(classLoader, "org.readium.r2.navigator.epub.EpubNavigatorFragment") as VisualNavigator
            supportFragmentManager.beginTransaction().replace(navigatorContainer.id, fragment as androidx.fragment.app.Fragment).commitNow()
            navigator = fragment
            if (fragment is EpubNavigatorFragment && reflowable) {
                (navigatorContainer as PinchGestureContainer).enablePinch(
                    enabled = { status == ReaderStatus.Ready && supportsReflowPrefs },
                    onScale = ::applyReflowPinchScale
                )
            }
            currentLocator = fragment.currentLocator.value
            if (fragment is EpubNavigatorFragment) {
                val prefs = ReaderPreferences(applicationContext)
                lifecycleScope.launch {
                    combine(prefs.fontSize, prefs.readerTheme, prefs.fontFamily, prefs.lineHeightMultiplier,
                        prefs.pageMarginDp, prefs.justifiedText, prefs.continuousScroll, prefs.highContrast) { values -> values }
                        .collectLatest {
                            val submitted = epubPreferences(prefs, reflowable)
                            fragment.submitPreferences(submitted)
                        }
                }
            }
            lifecycleScope.launch {
                fragment.currentLocator.collectLatest { locator ->
                    currentLocator = locator
                    saveLocatorDebounced(loaded, locator)
                }
            }
            status = ReaderStatus.Ready
            syncOverlayVisibility()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = ReaderStatus.Error
        }
    }

    private suspend fun epubPreferences(prefs: ReaderPreferences, reflowable: Boolean): EpubPreferences {
        val theme = prefs.readerTheme.first()
        val palette = ReaderPalette.entries.firstOrNull { it.colors == theme } ?: ReaderPalette.LIGHT
        val paper = readerPaper(palette, prefs.highContrast.first())
        val base = EpubPreferences(
            theme = when (ReaderPaletteName.from(theme)) {
                "SEPIA" -> org.readium.r2.navigator.preferences.Theme.SEPIA
                "DARK", "AMOLED" -> org.readium.r2.navigator.preferences.Theme.DARK
                else -> org.readium.r2.navigator.preferences.Theme.LIGHT
            },
            backgroundColor = org.readium.r2.navigator.preferences.Color(paper.background.toArgb()),
            textColor = org.readium.r2.navigator.preferences.Color(paper.foreground.toArgb()),
        )
        if (!reflowable) return base.copy(publisherStyles = true)
        val fontSize = prefs.fontSize.first()
        val family = prefs.fontFamily.first()
        return base.copy(
            fontFamily = when (family) {
                "serif" -> org.readium.r2.navigator.preferences.FontFamily.SERIF
                "sans" -> org.readium.r2.navigator.preferences.FontFamily.SANS_SERIF
                else -> org.readium.r2.navigator.preferences.FontFamily("system-ui")
            },
            fontSize = (fontSize / 18.0).coerceIn(.5, 2.5),
            lineHeight = prefs.lineHeightMultiplier.first().toDouble(),
            pageMargins = (prefs.pageMarginDp.first() / 18.0).toDouble(),
            textAlign = if (prefs.justifiedText.first()) org.readium.r2.navigator.preferences.TextAlign.JUSTIFY else org.readium.r2.navigator.preferences.TextAlign.START,
            publisherStyles = false,
            scroll = prefs.continuousScroll.first(),
            columnCount = org.readium.r2.navigator.preferences.ColumnCount.ONE
        )
    }

    private fun chapterLabelFor(locator: Locator?): String {
        val pub = publication ?: return getString(R.string.reader_untitled_chapter)
        locator?.title?.takeIf { it.isNotBlank() }?.let { return it }
        val href = locator?.href
        if (href != null) {
            findLinkTitle(pub.tableOfContents, href)?.let { return it }
        }
        val index = pub.readingOrder.indexOfFirst { it.href == href }
        return if (index >= 0) getString(R.string.reader_chapter_number, index + 1) else getString(R.string.reader_untitled_chapter)
    }

    private fun findLinkTitle(links: List<Link>, href: String): String? {
        val target = href.substringBefore('#')
        for (link in links) {
            if (link.href.substringBefore('#') == target) return link.title?.takeIf { it.isNotBlank() }
            findLinkTitle(link.children, href)?.let { return it }
        }
        return null
    }

    private fun legacyLocator(book: Book, publication: Publication): Locator? {
        val link = publication.readingOrder.getOrNull(book.currentPage.coerceAtLeast(0)) ?: publication.readingOrder.firstOrNull() ?: return null
        val base = publication.locatorFromLink(link) ?: return null
        return if (book.format == "pdf") base.copy(locations = Locator.Locations(
            fragments = listOf("page=${book.currentPage + 1}"), totalProgression = book.progress.toDouble()
        )) else base.copy(locations = base.locations.copy(progression = book.readerOffset?.toDouble() ?: 0.0))
    }

    private fun saveLocatorDebounced(book: Book, locator: Locator) {
        saveJob?.cancel()
        saveJob = lifecycleScope.launch {
            delay(300)
            persistLocator(book, locator)
        }
    }

    private suspend fun persistLocator(book: Book, locator: Locator) {
        val json = locator.toJSON().toString()
        val index = publication?.readingOrder?.indexOfFirst { it.href == locator.href }?.takeIf { it >= 0 } ?: 0
        val count = publication?.readingOrder?.size ?: 0
        val progression = readiumProgress(book.format, locator.locations.totalProgression,
            index, locator.locations.progression, count)
        val page = locator.locations.fragments.firstNotNullOfOrNull { Regex("(?:^|[?&])page=(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull()?.minus(1) }
        dao.updateReadiumPosition(book.id, json, progression,
            page ?: index.coerceAtLeast(0), locator.locations.progression?.toFloat()?.coerceIn(0f, 1f) ?: book.readerOffset)
    }

    private fun saveCurrentBookmark() {
        val currentBook = book ?: return
        val locator = currentLocator ?: return
        val label = locator.title?.takeIf { it.isNotBlank() } ?: chapterLabelFor(locator)
        lifecycleScope.launch(Dispatchers.IO) {
            dao.putBookmark(ReaderBookmark(currentBook.id, locator.toJSON().toString(), label))
        }
    }

    private fun closePanel() {
        panel = ReaderPanel.None
        invalidateSearch()
    }

    private fun invalidateSearch() {
        searchGeneration++
        searchJob?.cancel()
        searchJob = null
        searchInProgress = false
    }

    private fun syncOverlayVisibility() {
        val hidden = status == ReaderStatus.Ready && !controlsVisible && panel == ReaderPanel.None && locatorHistorySize == 0
        overlayView?.visibility = if (hidden) View.GONE else View.VISIBLE
    }

    private fun goToLocator(locator: Locator, addToHistory: Boolean = true) {
        val visualNavigator = navigator
        if (visualNavigator != null) {
            val previous = currentLocator
            if (addToHistory && previous != null && previous.toJSON().toString() != locator.toJSON().toString()) {
                locatorHistory.push(previous)
            }
            visualNavigator.go(locator, true)
            return
        }
        val page = locator.locations.fragments.firstNotNullOfOrNull {
            Regex("(?:^|[?&])page=(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull()?.minus(1)
        } ?: return
        pdfView?.let { view ->
            view.jumpTo(page.coerceIn(0, (view.pageCount - 1).coerceAtLeast(0)))
        }
    }

    private fun applyReflowPinchScale(scaleFactor: Float) {
        if (status != ReaderStatus.Ready || !supportsReflowPrefs) return
        val nextSize = scaledReaderFontSize(selectedFontSize, scaleFactor)
        if (nextSize != selectedFontSize) {
            selectedFontSize = nextSize
            lifecycleScope.launch {
                ReaderPreferences(applicationContext).setFontSize(nextSize)
            }
        }
    }

    @OptIn(Search::class)
    private fun search(query: String) {
        searchJob?.cancel()
        val token = ++searchGeneration
        searchJob = lifecycleScope.launch {
            val activePublication = publication ?: return@launch
            if (!isCurrentSearchRequest(token, searchGeneration, query, searchQuery)) return@launch
            searchResults = emptyList()
            if (query.isBlank()) { searchInProgress = false; return@launch }
            searchInProgress = true
            var iterator: SearchIterator? = null
            try {
                iterator = activePublication.search(query).getOrThrow()
                var collected = emptyList<Locator>()
                while (collected.size < 100) {
                    val page = iterator.next().getOrThrow() ?: break
                    currentCoroutineContext().ensureActive()
                    if (!isCurrentSearchRequest(token, searchGeneration, query, searchQuery)) break
                    collected = collected + page.locators
                    searchResults = collected
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (isCurrentSearchRequest(token, searchGeneration, query, searchQuery)) searchResults = emptyList()
            } finally {
                if (isCurrentSearchRequest(token, searchGeneration, query, searchQuery)) searchInProgress = false
                iterator?.close()
            }
        }
    }

    override fun onStop() {
        val pendingSave = saveJob
        pendingSave?.cancel()
        saveJob = null
        val currentBook = book
        val locator = currentLocator
        if (pendingSave != null || (currentBook != null && locator != null)) {
            runCatching {
                runBlocking {
                    withTimeout(1_500) {
                        pendingSave?.cancelAndJoin()
                        if (currentBook != null && locator != null) withContext(Dispatchers.IO) { persistLocator(currentBook, locator) }
                    }
                }
            }
        }
        super.onStop()
    }

    override fun onDestroy() {
        saveJob?.cancel()
        searchJob?.cancel()
        overlayView = null
        publication?.close()
        pdfView?.recycle()
        requestedOrientation = previousOrientation
        if (previousKeepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Leave the system bars visible and un-tinted for the next screen instead of keeping the reader's immersive state.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            show(WindowInsetsCompat.Type.systemBars())
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        super.onDestroy()
    }

    companion object { const val EXTRA_BOOK_ID = "book_id" }
}

internal class PinchGestureContainer(context: android.content.Context) : FrameLayout(context) {
    private var pinchEnabled: (() -> Boolean)? = null
    private var onScale: ((Float) -> Unit)? = null
    private var pinchCaptured = false
    private var previousSpan = 0f

    fun enablePinch(enabled: () -> Boolean, onScale: (Float) -> Unit) {
        pinchEnabled = enabled
        this.onScale = onScale
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (pinchEnabled?.invoke() == true && onScale != null) {
            if (event.actionMasked == android.view.MotionEvent.ACTION_POINTER_DOWN && event.pointerCount >= 2) {
                pinchCaptured = true
                previousSpan = pointerSpan(event)
            } else if (event.actionMasked == android.view.MotionEvent.ACTION_MOVE && event.pointerCount >= 2) {
                val span = pointerSpan(event)
                if (!pinchCaptured) pinchCaptured = true
                if (previousSpan > 0f && span > 0f) {
                    val scaleFactor = span / previousSpan
                    if (kotlin.math.abs(scaleFactor - 1f) >= .01f) {
                        onScale?.invoke(scaleFactor)
                    }
                }
                previousSpan = span
            } else if (event.actionMasked == android.view.MotionEvent.ACTION_POINTER_UP) {
                previousSpan = 0f
            }
        }
        val handled = super.dispatchTouchEvent(event)
        if (pinchCaptured && (event.actionMasked == android.view.MotionEvent.ACTION_UP || event.actionMasked == android.view.MotionEvent.ACTION_CANCEL)) {
            pinchCaptured = false
            previousSpan = 0f
        }
        return handled
    }

    private fun pointerSpan(event: android.view.MotionEvent): Float =
        kotlin.math.hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))

    override fun onInterceptTouchEvent(event: android.view.MotionEvent): Boolean =
        pinchCaptured || super.onInterceptTouchEvent(event)

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean =
        if (pinchCaptured) true else super.onTouchEvent(event)
}

internal class ReaderLocatorHistory(private val onSizeChanged: (Int) -> Unit = {}) {
    private val entries = ArrayDeque<Locator>()
    val isEmpty: Boolean get() = entries.isEmpty()

    fun push(locator: Locator) {
        entries.addLast(locator)
        onSizeChanged(entries.size)
    }

    fun pop(): Locator? {
        if (entries.isEmpty()) return null
        val locator = entries.removeLast()
        onSizeChanged(entries.size)
        return locator
    }
}

internal fun scaledReaderFontSize(current: Float, scaleFactor: Float): Float =
    (current * scaleFactor).coerceIn(12f, 36f)

private object ReaderPaletteName { fun from(theme: com.example.readingapp.ReaderTheme) = if (theme.background == 0xFF000000) "AMOLED" else if (theme.background == 0xFF252525) "DARK" else if (theme.background == 0xFFF0E2C4) "SEPIA" else "LIGHT" }
