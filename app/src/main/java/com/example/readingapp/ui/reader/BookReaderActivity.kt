package com.example.readingapp.ui.reader

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.View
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.example.readingapp.Book
import com.example.readingapp.BookDao
import com.example.readingapp.R
import com.example.readingapp.ReaderBookmark
import com.example.readingapp.ReaderPalette
import com.example.readingapp.ReaderPreferences
import com.example.readingapp.ReaderSettingsSnapshot
import com.example.readingapp.ReadingDatabase
import com.example.readingapp.isCurrentSearchRequest
import com.example.readingapp.readiumProgress
import com.github.barteksc.pdfviewer.PDFView
import org.readium.adapters.pdfium.document.PdfiumDocumentFactory
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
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
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.publication.services.search.SearchIterator
import org.readium.r2.shared.publication.services.search.isSearchable
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.streamer.Streamer

@OptIn(ExperimentalReadiumApi::class, Search::class)
class BookReaderActivity : FragmentActivity() {
    private lateinit var dao: BookDao
    private lateinit var preferences: ReaderPreferences
    private lateinit var host: FrameLayout
    private lateinit var navigatorContainer: FrameLayout
    private var publication: Publication? = null
    private var epubPositions: List<Locator> = emptyList()
    private var navigator: VisualNavigator? = null
    private var epubFragment: EpubNavigatorFragment? = null
    private var lastSubmittedEpubPrefs: EpubPreferences? = null
    private var book: Book? = null
    private var activeBookId: String? = null
    private var saveJob: Job? = null
    private var searchJob: Job? = null
    private var pinchPersistJob: Job? = null
    private var feedbackJob: Job? = null
    private var pendingPinchFontSize: Float? = null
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
    private var selectedKeepScreenOn by mutableStateOf(false)
    private var selectedPdfNightMode by mutableStateOf(false)
    private var selectedPdfHorizontal by mutableStateOf(false)
    private var appliedPdfHorizontal: Boolean? = null
    private var highContrast by mutableStateOf(false)
    private var supportsReflowPrefs by mutableStateOf(true)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<Locator>>(emptyList())
    private var searchInProgress by mutableStateOf(false)
    private var bookmarkItems by mutableStateOf<List<ReaderBookmark>>(emptyList())
    private var bookmarkFeedback by mutableStateOf<String?>(null)
    private var pdfTocLinks by mutableStateOf<List<Link>>(emptyList())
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
    private var collectorsStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Navigator fragments are recreated only after the Room-backed publication is reopened.
        super.onCreate(null)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        dao = ReadingDatabase.get(applicationContext).books()
        preferences = ReaderPreferences(applicationContext)
        previousOrientation = requestedOrientation
        previousKeepScreenOn = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        if (bookId.isNullOrBlank()) { finish(); return }
        activeBookId = bookId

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
                val isPdf = book?.format == "pdf"
                val effectivePalette = if (isPdf && selectedPdfNightMode) ReaderPalette.DARK else selectedPalette
                val chrome = readerChrome(effectivePalette, highContrast)
                val paper = readerPaper(effectivePalette, highContrast)
                LaunchedEffect(paper.background) {
                    val bgArgb = paper.background.toArgb()
                    host.setBackgroundColor(bgArgb)
                    navigatorContainer.setBackgroundColor(bgArgb)
                }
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
                    val chapterLabel = when {
                        isPdf && pdfPageCount > 0 -> getString(R.string.page_count, pdfPage + 1, pdfPageCount)
                        else -> chapterLabelFor(currentLocator)
                    }
                    val progressPercent = when {
                        isPdf && pdfPageCount > 0 -> ((pdfPage + 1) * 100 / pdfPageCount).coerceIn(0, 100)
                        else -> ((currentLocator?.locations?.totalProgression ?: currentLocator?.locations?.progression ?: 0.0) * 100).roundToInt().coerceIn(0, 100)
                    }
                    val canScrub = when {
                        isPdf -> pdfPageCount > 1
                        else -> epubPositions.size > 1 || (publication?.readingOrder?.size ?: 0) > 1
                    }
                    val activeLocatorJson = currentLocator?.toJSON()?.toString()
                    val isBookmarked = activeLocatorJson != null && bookmarkItems.any { it.locatorJson == activeLocatorJson }
                    val activeToc = if (isPdf) pdfTocLinks else publication?.tableOfContents.orEmpty()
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
                        pdfPage = pdfPage,
                        pdfPageCount = pdfPageCount,
                        canScrubProgress = canScrub,
                        canReturnPrevious = locatorHistorySize > 0,
                        isCurrentBookmarked = isBookmarked,
                        bookmarkFeedback = bookmarkFeedback,
                        toc = activeToc,
                        currentHref = currentLocator?.href,
                        bookmarks = bookmarkItems,
                        canBookmark = currentLocator != null,
                        searchAvailable = !isPdf && publication?.isSearchable == true,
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
                            keepScreenOn = selectedKeepScreenOn,
                            pdfNightMode = selectedPdfNightMode,
                            pdfHorizontal = selectedPdfHorizontal,
                        ),
                        onToggleControls = { controlsVisible = !controlsVisible; syncOverlayVisibility() },
                        onClosePanel = { closePanel() },
                        onBack = { finish() },
                        onRetry = {
                            val retryId = activeBookId ?: return@ReaderOverlay
                            lifecycleScope.launch { loadBook(retryId) }
                        },
                        onReturnPrevious = {
                            locatorHistory.pop()?.let { prev -> goToLocator(prev, addToHistory = false) }
                        },
                        onScrubProgress = { fraction -> scrubToProgress(fraction) },
                        onStepBackward = { stepBackward() },
                        onStepForward = { stepForward() },
                        onOpenNavigation = { tab -> navigationTab = tab; panel = ReaderPanel.Navigation; invalidateSearch() },
                        onOpenAppearance = { panel = ReaderPanel.Appearance; invalidateSearch() },
                        onNavTab = { tab -> navigationTab = tab; if (tab == ReaderNavTab.Search) invalidateSearch() },
                        onBookmark = { toggleCurrentBookmark() },
                        onOpenBookmark = { json ->
                            runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull()?.let(::goToLocator)
                            closePanel()
                        },
                        onRemoveBookmark = { json -> lifecycleScope.launch(Dispatchers.IO) { dao.removeBookmark(bookId, json) } },
                        onSelectLink = { link ->
                            if (isPdf) {
                                pdfLocatorFromLink(link)?.let(::goToLocator)
                            } else {
                                publication?.locatorFromLink(link)?.let(::goToLocator)
                            }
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
                        onPalette = { palette -> lifecycleScope.launch { preferences.setReaderTheme(palette) } },
                        onFontSizeDelta = { delta -> lifecycleScope.launch { preferences.setFontSize((selectedFontSize + delta).coerceIn(12f, 36f)) } },
                        onFontSizeCommit = { value -> lifecycleScope.launch { preferences.setFontSize(value.coerceIn(12f, 36f)) } },
                        onFontFamily = { family -> lifecycleScope.launch { preferences.setFontFamily(family) } },
                        onLineHeightCommit = { value -> lifecycleScope.launch { preferences.setLineHeight(value.coerceIn(1.1f, 2.2f)) } },
                        onPageMarginCommit = { value -> lifecycleScope.launch { preferences.setPageMargin(value.coerceIn(0f, 48f)) } },
                        onJustified = { justified -> lifecycleScope.launch { preferences.setJustified(justified) } },
                        onContinuousScroll = { scroll -> lifecycleScope.launch { preferences.setContinuousScroll(scroll) } },
                        onKeepScreenOn = { keep -> lifecycleScope.launch { preferences.setKeepScreenOn(keep) } },
                        onResetAppearance = { lifecycleScope.launch { preferences.resetReadingTypography() } },
                        onPdfNightMode = { enabled -> lifecycleScope.launch { preferences.setPdfNightMode(enabled) } },
                        onPdfHorizontal = { horizontal -> lifecycleScope.launch { preferences.setPdfHorizontal(horizontal) } },
                        onPdfFitWidth = {
                            pdfView?.let { view ->
                                view.resetZoomWithAnimation()
                                view.fitToWidth()
                            }
                        },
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
        val loaded = withContext(Dispatchers.IO) { dao.getById(bookId) }
        if (loaded == null) { status = ReaderStatus.Error; return }
        book = loaded
        val initialSettings = withContext(Dispatchers.IO) { preferences.readerSettings.first() }
        applySettingsSnapshot(initialSettings)

        if (!collectorsStarted) {
            collectorsStarted = true
            lifecycleScope.launch { dao.observeBookmarks(bookId).collectLatest { bookmarkItems = it } }
            lifecycleScope.launch {
                preferences.readerSettings.collectLatest { snapshot ->
                    applySettingsSnapshot(snapshot)
                }
            }
        }
        openBook(loaded, initialSettings)
    }

    private fun applySettingsSnapshot(snapshot: ReaderSettingsSnapshot) {
        selectedFontSize = snapshot.fontSize
        selectedPalette = snapshot.palette
        selectedFontFamily = snapshot.fontFamily
        selectedLineHeight = snapshot.lineHeightMultiplier
        selectedPageMargin = snapshot.pageMarginDp
        selectedJustified = snapshot.justifiedText
        selectedContinuousScroll = snapshot.continuousScroll
        selectedKeepScreenOn = snapshot.keepScreenAwake
        selectedPdfNightMode = snapshot.pdfNightMode
        selectedPdfHorizontal = snapshot.pdfHorizontal
        highContrast = snapshot.highContrast
        reduceMotion = snapshot.reduceMotion

        requestedOrientation = when (snapshot.readerOrientation) {
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (snapshot.keepScreenAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Apply live EPUB preference updates only when they differ from what was already submitted.
        val activeEpub = epubFragment
        if (activeEpub != null) {
            val nextPrefs = epubPreferencesFromSnapshot(snapshot, supportsReflowPrefs)
            if (nextPrefs != lastSubmittedEpubPrefs) {
                lastSubmittedEpubPrefs = nextPrefs
                activeEpub.submitPreferences(nextPrefs)
            }
        }

        // Apply live PDF preferences (GPU night mode filter and scroll direction) seamlessly.
        val activePdf = pdfView
        val currentBook = book
        if (activePdf != null && currentBook?.format == "pdf") {
            applyPdfNightFilter(activePdf, snapshot.pdfNightMode)
            if (appliedPdfHorizontal != null && appliedPdfHorizontal != snapshot.pdfHorizontal) {
                mountPdfView(currentBook, pdfPage, snapshot)
            }
        }
    }

    private suspend fun openBook(loaded: Book, initialSettings: ReaderSettingsSnapshot) {
        try {
            val file = File(loaded.filePath)
            val readable = withContext(Dispatchers.IO) { file.isFile && file.canRead() }
            require(readable)

            // Fast path for PDF: open PDFView directly without double-parsing via Readium Streamer/Pdfium.
            if (loaded.format.equals("pdf", ignoreCase = true)) {
                val initial = loaded.readiumLocatorJson?.let { runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull() }
                val restoredPage = initial?.locations?.fragments?.firstNotNullOfOrNull {
                    PAGE_FRAGMENT_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull()?.minus(1)
                } ?: loaded.currentPage
                supportsReflowPrefs = false
                currentLocator = initial ?: Locator(
                    href = file.name,
                    type = "application/pdf",
                    title = loaded.title,
                    locations = Locator.Locations(
                        fragments = listOf("page=${restoredPage.coerceAtLeast(0) + 1}"),
                        totalProgression = loaded.progress.toDouble(),
                    ),
                )
                mountPdfView(loaded, restoredPage.coerceAtLeast(0), initialSettings)
                status = ReaderStatus.Ready
                syncOverlayVisibility()
                return
            }

            // EPUB path via Readium Streamer + EpubNavigatorFragment.
            val opened = withContext(Dispatchers.IO) {
                Streamer(applicationContext)
                    .open(FileAsset(file), allowUserInteraction = false)
                    .getOrThrow()
            }
            publication = opened
            val reflowable = opened.metadata.presentation.layout != EpubLayout.FIXED
            supportsReflowPrefs = reflowable
            val initial = loaded.readiumLocatorJson?.let { runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull() }
                ?: legacyLocator(loaded, opened)
            require(opened.conformsTo(Publication.Profile.EPUB)) { "unsupported" }

            val initialPrefs = epubPreferencesFromSnapshot(initialSettings, reflowable)
            lastSubmittedEpubPrefs = initialPrefs
            val factory = EpubNavigatorFragment.createFactory(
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
                initialPreferences = initialPrefs,
            )

            supportFragmentManager.fragmentFactory = factory
            val fragment = factory.instantiate(classLoader, "org.readium.r2.navigator.epub.EpubNavigatorFragment") as VisualNavigator
            supportFragmentManager.beginTransaction().replace(navigatorContainer.id, fragment as androidx.fragment.app.Fragment).commitNow()
            navigator = fragment
            epubFragment = fragment as? EpubNavigatorFragment
            if (fragment is EpubNavigatorFragment && reflowable) {
                (navigatorContainer as PinchGestureContainer).enablePinch(
                    enabled = { status == ReaderStatus.Ready && supportsReflowPrefs },
                    onScale = ::applyReflowPinchScale,
                    onScaleEnd = ::flushPendingPinchFontSize,
                )
            }
            currentLocator = fragment.currentLocator.value

            // Compute positions asynchronously in the background for smooth progress scrubbing.
            lifecycleScope.launch(Dispatchers.IO) {
                epubPositions = runCatching { opened.positions() }.getOrDefault(emptyList())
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

    private fun mountPdfView(loaded: Book, restoredPage: Int, settings: ReaderSettingsSnapshot) {
        pdfView?.recycle()
        navigatorContainer.removeAllViews()
        val file = File(loaded.filePath)
        val view = PDFView(this, null).apply {
            contentDescription = getString(R.string.reader_pdf_content_description, loaded.title)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        var initialFitApplied = false
        pdfView = view
        appliedPdfHorizontal = settings.pdfHorizontal
        navigatorContainer.addView(view, FrameLayout.LayoutParams(-1, -1))

        val spacingPx = (12 * resources.displayMetrics.density).toInt()
        applyPdfNightFilter(view, settings.pdfNightMode)
        view.fromFile(file)
            .defaultPage(restoredPage.coerceAtLeast(0))
            .enableSwipe(true)
            .enableDoubletap(true)
            .enableAntialiasing(true)
            .swipeHorizontal(settings.pdfHorizontal)
            .spacing(spacingPx)
            .onLoad { count ->
                pdfPageCount = count
            }
            .onPageChange { page, count ->
                pdfPage = page
                pdfPageCount = count
                val progression = page.toDouble() / (count - 1).coerceAtLeast(1)
                val locator = Locator(
                    href = file.name,
                    type = "application/pdf",
                    title = loaded.title,
                    locations = Locator.Locations(
                        fragments = listOf("page=${page + 1}"),
                        totalProgression = progression,
                    ),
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

        // Extract PDF outline in the background and close immediately so no extra native memory stays resident.
        if (pdfTocLinks.isEmpty()) {
            lifecycleScope.launch(Dispatchers.IO) {
                val toc = runCatching {
                    val doc = PdfiumDocumentFactory(applicationContext).open(file, password = null)
                    try {
                        val outline = doc.outline
                        fun convertOutline(items: List<org.readium.r2.shared.util.pdf.PdfDocument.OutlineNode>): List<Link> =
                            items.map { node ->
                                Link(
                                    href = "${file.name}#page=${node.pageNumber}",
                                    title = node.title,
                                    type = "application/pdf",
                                    children = convertOutline(node.children),
                                )
                            }
                        convertOutline(outline)
                    } finally {
                        runCatching { doc.close() }
                    }
                }.getOrDefault(emptyList())
                if (toc.isNotEmpty()) {
                    withContext(Dispatchers.Main) { pdfTocLinks = toc }
                }
            }
        }
    }

    private fun applyPdfNightFilter(view: PDFView, nightMode: Boolean) {
        if (nightMode) {
            val matrix = android.graphics.ColorMatrix(
                floatArrayOf(
                    -1f, 0f, 0f, 0f, 235f,
                    0f, -1f, 0f, 0f, 235f,
                    0f, 0f, -1f, 0f, 235f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            val paint = android.graphics.Paint().apply {
                colorFilter = android.graphics.ColorMatrixColorFilter(matrix)
            }
            view.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            view.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun pdfLocatorFromLink(link: Link): Locator? {
        val pageNum = PAGE_FRAGMENT_REGEX.find(link.href)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val totalPages = pdfPageCount.coerceAtLeast(1)
        val zeroBased = (pageNum - 1).coerceIn(0, totalPages - 1)
        return Locator(
            href = link.href.substringBefore('#'),
            type = "application/pdf",
            title = link.title ?: book?.title,
            locations = Locator.Locations(
                fragments = listOf("page=${zeroBased + 1}"),
                totalProgression = zeroBased.toDouble() / (totalPages - 1).coerceAtLeast(1),
            ),
        )
    }

    private fun epubPreferencesFromSnapshot(snapshot: ReaderSettingsSnapshot, reflowable: Boolean): EpubPreferences {
        val paper = readerPaper(snapshot.palette, snapshot.highContrast)
        val base = EpubPreferences(
            theme = when (snapshot.palette) {
                ReaderPalette.SEPIA -> org.readium.r2.navigator.preferences.Theme.SEPIA
                ReaderPalette.DARK, ReaderPalette.AMOLED -> org.readium.r2.navigator.preferences.Theme.DARK
                ReaderPalette.LIGHT -> org.readium.r2.navigator.preferences.Theme.LIGHT
            },
            backgroundColor = org.readium.r2.navigator.preferences.Color(paper.background.toArgb()),
            textColor = org.readium.r2.navigator.preferences.Color(paper.foreground.toArgb()),
        )
        if (!reflowable) return base.copy(publisherStyles = true)
        return base.copy(
            fontFamily = when (snapshot.fontFamily) {
                "serif" -> org.readium.r2.navigator.preferences.FontFamily.SERIF
                "sans" -> org.readium.r2.navigator.preferences.FontFamily.SANS_SERIF
                else -> org.readium.r2.navigator.preferences.FontFamily("system-ui")
            },
            fontSize = (snapshot.fontSize / 18.0).coerceIn(.5, 2.5),
            lineHeight = snapshot.lineHeightMultiplier.toDouble(),
            pageMargins = (snapshot.pageMarginDp / 18.0).toDouble(),
            textAlign = if (snapshot.justifiedText) org.readium.r2.navigator.preferences.TextAlign.JUSTIFY else org.readium.r2.navigator.preferences.TextAlign.START,
            publisherStyles = false,
            scroll = snapshot.continuousScroll,
            columnCount = org.readium.r2.navigator.preferences.ColumnCount.ONE,
        )
    }

    private fun scrubToProgress(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        if (book?.format.equals("pdf", ignoreCase = true)) {
            val view = pdfView ?: return
            if (view.pageCount <= 0) return
            val targetPage = (clamped * (view.pageCount - 1)).roundToInt().coerceIn(0, view.pageCount - 1)
            val previous = currentLocator
            if (previous != null && targetPage != pdfPage) {
                locatorHistory.push(previous)
            }
            view.jumpTo(targetPage, false)
            return
        }
        val positions = epubPositions
        if (positions.isNotEmpty()) {
            val idx = (clamped * (positions.size - 1)).roundToInt().coerceIn(0, positions.lastIndex)
            goToLocator(positions[idx])
            return
        }
        val pub = publication ?: return
        val order = pub.readingOrder
        if (order.isEmpty()) return
        val idx = (clamped * (order.size - 1)).roundToInt().coerceIn(0, order.lastIndex)
        pub.locatorFromLink(order[idx])?.let(::goToLocator)
    }

    private fun stepBackward() {
        if (book?.format.equals("pdf", ignoreCase = true)) {
            pdfView?.let { view -> view.jumpTo((view.currentPage - 1).coerceAtLeast(0)) }
        } else {
            navigator?.goBackward(true) {}
        }
    }

    private fun stepForward() {
        if (book?.format.equals("pdf", ignoreCase = true)) {
            pdfView?.let { view -> view.jumpTo((view.currentPage + 1).coerceAtMost((view.pageCount - 1).coerceAtLeast(0))) }
        } else {
            navigator?.goForward(true) {}
        }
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
        val page = locator.locations.fragments.firstNotNullOfOrNull { PAGE_FRAGMENT_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull()?.minus(1) }
        dao.updateReadiumPosition(book.id, json, progression,
            page ?: index.coerceAtLeast(0), locator.locations.progression?.toFloat()?.coerceIn(0f, 1f) ?: book.readerOffset)
    }

    private fun toggleCurrentBookmark() {
        val currentBook = book ?: return
        val locator = currentLocator ?: return
        val locatorJson = locator.toJSON().toString()
        val exists = bookmarkItems.any { it.locatorJson == locatorJson }
        if (exists) {
            lifecycleScope.launch(Dispatchers.IO) {
                dao.removeBookmark(currentBook.id, locatorJson)
            }
            showBookmarkFeedback(getString(R.string.reader_bookmark_removed))
        } else {
            val label = if (currentBook.format.equals("pdf", ignoreCase = true) && pdfPageCount > 0) {
                getString(R.string.page_count, pdfPage + 1, pdfPageCount)
            } else {
                locator.title?.takeIf { it.isNotBlank() } ?: chapterLabelFor(locator)
            }
            lifecycleScope.launch(Dispatchers.IO) {
                dao.putBookmark(ReaderBookmark(currentBook.id, locatorJson, label))
            }
            showBookmarkFeedback(getString(R.string.reader_bookmark_saved))
        }
    }

    private fun showBookmarkFeedback(message: String) {
        feedbackJob?.cancel()
        bookmarkFeedback = message
        feedbackJob = lifecycleScope.launch {
            delay(2_800)
            bookmarkFeedback = null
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
            PAGE_FRAGMENT_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull()?.minus(1)
        } ?: return
        val previous = currentLocator
        if (addToHistory && previous != null && previous.toJSON().toString() != locator.toJSON().toString()) {
            locatorHistory.push(previous)
        }
        pdfView?.let { view ->
            view.jumpTo(page.coerceIn(0, (view.pageCount - 1).coerceAtLeast(0)))
        }
    }

    private fun applyReflowPinchScale(scaleFactor: Float) {
        if (status != ReaderStatus.Ready || !supportsReflowPrefs) return
        val nextSize = scaledReaderFontSize(selectedFontSize, scaleFactor)
        if (nextSize != selectedFontSize) {
            selectedFontSize = nextSize
            pendingPinchFontSize = nextSize
            pinchPersistJob?.cancel()
            pinchPersistJob = lifecycleScope.launch {
                delay(120)
                val toSave = pendingPinchFontSize ?: return@launch
                pendingPinchFontSize = null
                preferences.setFontSize(toSave)
            }
        }
    }

    private fun flushPendingPinchFontSize() {
        val toSave = pendingPinchFontSize ?: return
        pendingPinchFontSize = null
        pinchPersistJob?.cancel()
        pinchPersistJob = lifecycleScope.launch {
            preferences.setFontSize(toSave)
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
        flushPendingPinchFontSize()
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
        pinchPersistJob?.cancel()
        feedbackJob?.cancel()
        overlayView = null
        epubFragment = null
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

    companion object {
        const val EXTRA_BOOK_ID = "book_id"
        private val PAGE_FRAGMENT_REGEX = Regex("(?:^|[?&#])page=(\\d+)")
    }
}

internal class PinchGestureContainer(context: android.content.Context) : FrameLayout(context) {
    private var pinchEnabled: (() -> Boolean)? = null
    private var onScale: ((Float) -> Unit)? = null
    private var onScaleEnd: (() -> Unit)? = null
    private var pinchCaptured = false
    private var previousSpan = 0f

    fun enablePinch(enabled: () -> Boolean, onScale: (Float) -> Unit, onScaleEnd: () -> Unit = {}) {
        pinchEnabled = enabled
        this.onScale = onScale
        this.onScaleEnd = onScaleEnd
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
            onScaleEnd?.invoke()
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
