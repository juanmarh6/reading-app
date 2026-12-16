package com.example.readingapp.ui.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.SystemClock
import android.view.ActionMode
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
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
import com.example.readingapp.ReaderHighlight
import com.example.readingapp.ReaderPalette
import com.example.readingapp.ReaderPreferences
import com.example.readingapp.ReaderSettingsSnapshot
import com.example.readingapp.ReadingDatabase
import com.example.readingapp.isCurrentSearchRequest
import com.example.readingapp.readiumProgress
import com.github.barteksc.pdfviewer.PDFView
import org.readium.adapters.pdfium.document.PdfiumDocumentFactory
import java.io.File
import java.util.UUID
import kotlin.math.abs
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
import org.readium.r2.navigator.DecorableNavigator
import org.readium.r2.navigator.ExperimentalDecorator
import org.readium.r2.navigator.VisualNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.html.HtmlDecorationTemplates
import org.readium.r2.navigator.util.BaseActionModeCallback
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

@OptIn(ExperimentalReadiumApi::class, Search::class, ExperimentalDecorator::class)
class BookReaderActivity : FragmentActivity() {
    private lateinit var dao: BookDao
    private lateinit var preferences: ReaderPreferences
    private lateinit var host: FrameLayout
    private lateinit var navigatorContainer: FrameLayout
    private lateinit var pageTurnOverlay: PageTurnOverlayView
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
    private var selectedPageTurnAnimation by mutableStateOf(PageTurnAnimationStyle.CURL.prefValue)
    private var selectedVolumeKeyPageTurn by mutableStateOf(false)
    private var appliedPdfHorizontal: Boolean? = null
    private var interactiveDragDirection: PageTurnDirection? = null
    private var interactiveOriginPdfPage: Int = -1

    private val isPagedMode: Boolean
        get() = if (book?.format.equals("pdf", ignoreCase = true)) {
            selectedPdfHorizontal
        } else {
            !selectedContinuousScroll || !supportsReflowPrefs
        }
    private var highContrast by mutableStateOf(false)
    private var supportsReflowPrefs by mutableStateOf(true)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<Locator>>(emptyList())
    private var searchInProgress by mutableStateOf(false)
    private var bookmarkItems by mutableStateOf<List<ReaderBookmark>>(emptyList())
    private var highlightItems by mutableStateOf<List<ReaderHighlight>>(emptyList())
    private var lastHighlightColor by mutableStateOf(AnnotationColor.YELLOW)
    private var bookmarkFeedback by mutableStateOf<String?>(null)
    private var bookmarkFeedbackCanAddNote by mutableStateOf(false)
    private var lastSavedBookmarkLocatorJson: String? = null
    private var editingHighlight by mutableStateOf<HighlightEditorState?>(null)
    private var editingBookmark by mutableStateOf<ReaderBookmark?>(null)
    private var textSelectionActive = false
    private var decorationListener: DecorableNavigator.Listener? = null
    private var teleprompterStatus by mutableStateOf(TeleprompterStatus.Off)
    private var teleprompterConfig by mutableStateOf(TeleprompterConfig())
    private var teleprompterSettingsOpen by mutableStateOf(false)
    private var teleprompterGuideFraction by mutableFloatStateOf(TeleprompterMath.GUIDE_REST_FRACTION)
    internal val currentTeleprompterGuideFraction: Float get() = teleprompterGuideFraction
    private var teleprompterHint by mutableStateOf<String?>(null)
    private var teleprompterHintJob: Job? = null
    private var pendingPausedTapJob: Job? = null
    private var overlayHideJob: Job? = null
    private var lastTeleprompterTapConsumedMs = 0L
    private val pixelStepAccumulator = PixelStepAccumulator()
    private var chapterBottomStallMs = 0L
    private var confirmedRunwayKey: String? = null
    private var pendingRunwayKey: String? = null
    private var runwayWaitMs = 0L
    private var chapterAdvancePending = false
    private var chapterAdvanceWaitMs = 0L
    private var chapterAdvanceOriginHref: String? = null
    private var chapterAdvanceOriginWebViewId = 0
    private var guideLeadInStartScrollY = 0
    private var pdfTileRefreshAccumMs = 0L
    private var pdfBottomStallMs = 0L
    private lateinit var teleprompterDriver: TeleprompterScrollDriver
    private lateinit var teleprompterGestures: TeleprompterGestureClassifier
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
        val density = resources.displayMetrics.density
        val viewConfig = ViewConfiguration.get(this)
        teleprompterGestures = TeleprompterGestureClassifier(
            touchSlopPx = viewConfig.scaledTouchSlop.toFloat(),
            resumeSwipeThresholdPx = TeleprompterMath.RESUME_SWIPE_THRESHOLD_DP * density,
            doubleTapSlopPx = viewConfig.scaledDoubleTapSlop.toFloat().coerceAtLeast(80f * density),
        )
        teleprompterDriver = TeleprompterScrollDriver(
            density = density,
            speedDpPerSec = { teleprompterConfig.speedDpPerSec },
            reduceMotion = { reduceMotion },
            onScrollDelta = ::performTeleprompterScrollStep,
        )
        navigatorContainer = PinchGestureContainer(this).apply {
            id = View.generateViewId()
            setTeleprompterTouchListener(
                listener = ::handleTeleprompterTouchEvent,
                shouldCaptureDoubleTap = ::shouldCaptureTeleprompterDoubleTap,
            )
            setInteractivePageTurnCallbacks(
                isEnabled = {
                    val isPdfZoomed = book?.format.equals("pdf", ignoreCase = true) && (pdfView?.zoom ?: 1f) > 1.05f
                    status == ReaderStatus.Ready &&
                        isPagedMode &&
                        !isPdfZoomed &&
                        !reduceMotion &&
                        !controlsVisible &&
                        panel == ReaderPanel.None &&
                        editingHighlight == null &&
                        editingBookmark == null &&
                        !textSelectionActive &&
                        teleprompterStatus == TeleprompterStatus.Off &&
                        PageTurnAnimationStyle.fromPref(selectedPageTurnAnimation) != PageTurnAnimationStyle.NONE
                },
                onBegin = ::beginInteractivePageTurn,
                onMove = { x, y -> pageTurnOverlay.updateInteractiveTouch(x, y) },
                onEnd = ::finishInteractivePageTurn,
                onQuickFlick = { dir, yFraction -> turnPage(dir, touchYFraction = yFraction) },
            )
        }
        host.addView(navigatorContainer, FrameLayout.LayoutParams(-1, -1))
        pageTurnOverlay = PageTurnOverlayView(this)
        host.addView(pageTurnOverlay, FrameLayout.LayoutParams(-1, -1))
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    editingHighlight != null -> closeHighlightEditor()
                    editingBookmark != null -> closeBookmarkEditor()
                    panel != ReaderPanel.None -> closePanel()
                    teleprompterSettingsOpen -> {
                        teleprompterSettingsOpen = false
                        syncTeleprompterDriver()
                    }
                    teleprompterStatus != TeleprompterStatus.Off -> exitTeleprompter()
                    else -> {
                        val previousLocator = locatorHistory.pop()
                        when {
                            previousLocator != null -> goToLocator(previousLocator, addToHistory = false)
                            controlsVisible -> {
                                controlsVisible = false
                                syncOverlayVisibility()
                                syncTeleprompterDriver()
                            }
                            else -> finish()
                        }
                    }
                }
            }
        })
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
                val immersive = status == ReaderStatus.Ready &&
                    !controlsVisible &&
                    panel == ReaderPanel.None &&
                    editingHighlight == null &&
                    editingBookmark == null
                LaunchedEffect(chrome.isLight, immersive) {
                    applyReaderSystemBars(chrome.isLight, immersive)
                }
                MaterialTheme(colorScheme = readerColorScheme(chrome)) {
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
                    val currentPageNotesCount = if (isPdf) {
                        ReaderAnnotations.highlightsForPdfPage(highlightItems, pdfPage).size
                    } else {
                        0
                    }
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
                        bookmarkFeedbackCanAddNote = bookmarkFeedbackCanAddNote,
                        toc = activeToc,
                        currentHref = currentLocator?.href,
                        bookmarks = bookmarkItems,
                        highlights = highlightItems,
                        currentPageNotesCount = currentPageNotesCount,
                        canBookmark = currentLocator != null,
                        editingHighlight = editingHighlight,
                        editingBookmark = editingBookmark,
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
                            pageTurnAnimation = selectedPageTurnAnimation,
                            volumeKeyPageTurn = selectedVolumeKeyPageTurn,
                        ),
                        teleprompterStatus = teleprompterStatus,
                        teleprompterConfig = teleprompterConfig,
                        teleprompterSettingsOpen = teleprompterSettingsOpen,
                        teleprompterGuideFractionProvider = { teleprompterGuideFraction },
                        teleprompterHint = teleprompterHint,
                        onToggleControls = {
                            controlsVisible = !controlsVisible
                            syncOverlayVisibility()
                            syncTeleprompterDriver()
                        },
                        onClosePanel = { closePanel() },
                        onDismissAllOverlays = { dismissAllOverlays() },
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
                        onOpenNavigation = { tab ->
                            navigationTab = tab
                            panel = ReaderPanel.Navigation
                            teleprompterSettingsOpen = false
                            invalidateSearch()
                            syncTeleprompterDriver()
                        },
                        onOpenAppearance = {
                            panel = ReaderPanel.Appearance
                            teleprompterSettingsOpen = false
                            invalidateSearch()
                            syncTeleprompterDriver()
                        },
                        onToggleTeleprompter = { toggleTeleprompterFromShelf() },
                        onTeleprompterTogglePlayPause = {
                            if (teleprompterStatus == TeleprompterStatus.Playing) {
                                pauseTeleprompter(haptic = true)
                            } else {
                                resumeTeleprompter(haptic = true)
                            }
                        },
                        onTeleprompterSpeedLive = { speed ->
                            teleprompterConfig = teleprompterConfig.copy(speedDpPerSec = TeleprompterMath.clampSpeed(speed))
                        },
                        onTeleprompterSpeedCommit = { speed ->
                            val clamped = TeleprompterMath.clampSpeed(speed)
                            teleprompterConfig = teleprompterConfig.copy(speedDpPerSec = clamped)
                            lifecycleScope.launch { preferences.setTeleprompterSpeed(clamped) }
                        },
                        onTeleprompterSpeedStep = { deltaSteps ->
                            val next = TeleprompterMath.stepSpeed(teleprompterConfig.speedDpPerSec, deltaSteps)
                            teleprompterConfig = teleprompterConfig.copy(speedDpPerSec = next)
                            lifecycleScope.launch { preferences.setTeleprompterSpeed(next) }
                        },
                        onTeleprompterTapToPause = { enabled ->
                            teleprompterConfig = teleprompterConfig.copy(tapToPause = enabled)
                            lifecycleScope.launch { preferences.setTeleprompterTapToPause(enabled) }
                        },
                        onTeleprompterDoubleTapToResume = { enabled ->
                            teleprompterConfig = teleprompterConfig.copy(doubleTapToResume = enabled)
                            lifecycleScope.launch { preferences.setTeleprompterDoubleTapToResume(enabled) }
                        },
                        onTeleprompterSwipeToResume = { enabled ->
                            teleprompterConfig = teleprompterConfig.copy(swipeToResume = enabled)
                            lifecycleScope.launch { preferences.setTeleprompterSwipeToResume(enabled) }
                        },
                        onTeleprompterGuide = { enabled ->
                            teleprompterConfig = teleprompterConfig.copy(guideEnabled = enabled)
                            lifecycleScope.launch { preferences.setTeleprompterGuideEnabled(enabled) }
                        },
                        onTeleprompterToggleSettings = { open ->
                            teleprompterSettingsOpen = open
                        },
                        onTeleprompterOpenReaderMenu = {
                            teleprompterSettingsOpen = false
                            controlsVisible = true
                            syncOverlayVisibility()
                            syncTeleprompterDriver()
                        },
                        onTeleprompterExit = { exitTeleprompter() },
                        onNavTab = { tab -> navigationTab = tab; if (tab == ReaderNavTab.Search) invalidateSearch() },
                        onBookmark = { toggleCurrentBookmark() },
                        onAddNoteToRecentBookmark = { openRecentBookmarkEditor() },
                        onOpenBookmark = { json ->
                            runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull()?.let(::goToLocator)
                            closePanel()
                        },
                        onEditBookmark = { item -> openBookmarkEditor(item) },
                        onSaveBookmarkEdit = { title, note, color -> saveBookmarkEdit(title, note, color) },
                        onDeleteEditingBookmark = { deleteEditingBookmark() },
                        onCloseBookmarkEditor = { closeBookmarkEditor() },
                        onRemoveBookmark = { json -> lifecycleScope.launch(Dispatchers.IO) { dao.removeBookmark(bookId, json) } },
                        onAddPageNote = { openNewPageNoteEditor() },
                        onOpenHighlight = { json ->
                            runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull()?.let(::goToLocator)
                            closePanel()
                        },
                        onEditHighlight = { item -> openHighlightEditor(item) },
                        onPreviewHighlightStyle = { color, style -> previewHighlightStyle(color, style) },
                        onSaveHighlightEdit = { note, color, style -> saveHighlightEdit(note, color, style) },
                        onCopyQuote = { text -> copyTextToClipboard(text) },
                        onShareHighlight = { item -> shareQuote(item.selectedText, item.note) },
                        onShareDraft = { quote, note -> shareQuote(quote, note) },
                        onRemoveHighlight = { id -> removeHighlight(id) },
                        onDeleteEditingHighlight = { deleteEditingHighlight() },
                        onCloseHighlightEditor = { closeHighlightEditor() },
                        onExportAnnotations = { exportAllAnnotations() },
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
                        onPageTurnAnimation = { style ->
                            selectedPageTurnAnimation = style
                            lifecycleScope.launch { preferences.setPageTurnAnimation(style) }
                        },
                        onVolumeKeyPageTurn = { enabled ->
                            selectedVolumeKeyPageTurn = enabled
                            lifecycleScope.launch { preferences.setVolumeKeyPageTurn(enabled) }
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
                dao.observeHighlights(bookId).collectLatest { items ->
                    highlightItems = items
                    syncEpubDecorations()
                }
            }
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
        selectedPageTurnAnimation = snapshot.pageTurnAnimation
        selectedVolumeKeyPageTurn = snapshot.volumeKeyPageTurn
        lastHighlightColor = AnnotationColor.fromId(snapshot.lastHighlightColor)
        highContrast = snapshot.highContrast
        reduceMotion = snapshot.reduceMotion
        teleprompterConfig = TeleprompterConfig(
            speedDpPerSec = snapshot.teleprompterSpeedDpPerSec,
            tapToPause = snapshot.teleprompterTapToPause,
            doubleTapToResume = snapshot.teleprompterDoubleTapToResume,
            swipeToResume = snapshot.teleprompterSwipeToResume,
            guideEnabled = snapshot.teleprompterGuideEnabled,
        )
        if (isPagedMode && teleprompterStatus != TeleprompterStatus.Off) {
            exitTeleprompter()
        }

        requestedOrientation = when (snapshot.readerOrientation) {
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        syncKeepScreenOn()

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
                syncOverlayVisibility(immediate = true)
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
            val epubConfig = EpubNavigatorFragment.Configuration(
                decorationTemplates = HtmlDecorationTemplates.defaultTemplates(
                    lineWeight = 3,
                    cornerRadius = 4,
                    alpha = 0.34,
                ),
                selectionActionModeCallback = createEpubSelectionActionModeCallback(),
            )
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
                        val height = navigatorContainer.height.toFloat().coerceAtLeast(1f)
                        handleReaderContentTap(
                            xFraction = point.x / width,
                            yFraction = point.y / height,
                        )
                        return true
                    }
                },
                config = epubConfig,
                initialPreferences = initialPrefs,
            )

            supportFragmentManager.fragmentFactory = factory
            val fragment = factory.instantiate(classLoader, "org.readium.r2.navigator.epub.EpubNavigatorFragment") as VisualNavigator
            supportFragmentManager.beginTransaction().replace(navigatorContainer.id, fragment as androidx.fragment.app.Fragment).commitNow()
            navigator = fragment
            epubFragment = fragment as? EpubNavigatorFragment
            epubFragment?.let { activeEpub ->
                decorationListener?.let { activeEpub.removeDecorationListener(it) }
                val listener = object : DecorableNavigator.Listener {
                    override fun onDecorationActivated(event: DecorableNavigator.OnActivatedEvent): Boolean {
                        val matched = highlightItems.firstOrNull { it.id == event.decoration.id } ?: return false
                        openHighlightEditor(matched)
                        return true
                    }
                }
                decorationListener = listener
                activeEpub.addDecorationListener(ReaderAnnotations.HIGHLIGHTS_DECORATION_GROUP, listener)
                syncEpubDecorations()
            }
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
                    val hrefChanged = currentLocator?.href != locator.href
                    currentLocator = locator
                    saveLocatorDebounced(loaded, locator)
                    if (hrefChanged && teleprompterStatus != TeleprompterStatus.Off) {
                        val activeWebView = findActiveEpubWebView(navigatorContainer)
                        val atTop = chapterAdvancePending ||
                            (locator.locations.progression ?: 0.0) <= 0.02 ||
                            (activeWebView?.scrollY ?: 0) <= 4
                        guideLeadInStartScrollY = if (atTop) 0 else (activeWebView?.scrollY ?: 0)
                        teleprompterGuideFraction = TeleprompterMath.initialGuideFraction(atPageTop = atTop)
                        chapterBottomStallMs = 0L
                        runwayWaitMs = 0L
                        if (supportsReflowPrefs) {
                            activeWebView?.let { webView ->
                                ensureEpubRunwayInjected(webView, epubRunwayKey(webView, locator.href))
                            }
                        }
                    }
                }
            }
            status = ReaderStatus.Ready
            syncOverlayVisibility(immediate = true)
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
                val width = view.width.coerceAtLeast(1).toFloat()
                val height = view.height.coerceAtLeast(1).toFloat()
                handleReaderContentTap(
                    xFraction = event.x / width,
                    yFraction = event.y / height,
                )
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

    private fun handleReaderContentTap(xFraction: Float, yFraction: Float) {
        if (SystemClock.uptimeMillis() - lastTeleprompterTapConsumedMs < 400L) return

        // If the reader menu is already open, tapping anywhere on the book dismisses it cleanly.
        if (controlsVisible) {
            controlsVisible = false
            syncOverlayVisibility()
            syncTeleprompterDriver()
            return
        }

        // While Teleprompter is active, single taps on the body never flash full reader bars;
        // only the top strip (or the explicit Menu button on the floating bar) opens reader controls.
        if (teleprompterStatus != TeleprompterStatus.Off) {
            if (yFraction <= 0.14f) {
                teleprompterSettingsOpen = false
                controlsVisible = true
                syncOverlayVisibility()
                syncTeleprompterDriver()
            }
            return
        }

        // In paged mode, give generous edge tap zones (28%, expanding to 38% in the bottom third
        // so one-handed thumb tapping in the bottom-right is effortless with zero dead gaps).
        val edgeThreshold = when {
            !isPagedMode -> 0.20f
            yFraction >= 0.65f -> 0.38f
            else -> 0.28f
        }
        when {
            xFraction < edgeThreshold -> turnPage(PageTurnDirection.BACKWARD, touchYFraction = yFraction)
            xFraction > 1f - edgeThreshold -> turnPage(PageTurnDirection.FORWARD, touchYFraction = yFraction)
            else -> {
                controlsVisible = true
                syncOverlayVisibility()
                syncTeleprompterDriver()
            }
        }
    }

    private fun canTurnPageInDirection(direction: PageTurnDirection): Boolean {
        val isPdf = book?.format.equals("pdf", ignoreCase = true)
        if (isPdf) {
            val view = pdfView ?: return false
            if (view.pageCount <= 1) return false
            return when (direction) {
                PageTurnDirection.BACKWARD -> view.currentPage > 0
                PageTurnDirection.FORWARD -> view.currentPage < view.pageCount - 1
            }
        }
        if (navigator == null) return false
        return when (direction) {
            PageTurnDirection.BACKWARD -> {
                val atStart = (currentLocator?.locations?.totalProgression ?: 1.0) <= 0.0001 &&
                    (currentLocator?.locations?.progression ?: 1.0) <= 0.0001
                !atStart
            }
            PageTurnDirection.FORWARD -> (currentLocator?.locations?.totalProgression ?: 0.0) < 0.99999
        }
    }

    private fun beginInteractivePageTurn(
        direction: PageTurnDirection,
        startX: Float,
        startY: Float,
        x: Float,
        y: Float,
    ): Boolean {
        if (!canTurnPageInDirection(direction)) return false
        val isPdf = book?.format.equals("pdf", ignoreCase = true)
        val effectivePalette = if (isPdf && selectedPdfNightMode) ReaderPalette.DARK else selectedPalette
        val paper = readerPaper(effectivePalette, highContrast)
        val chrome = readerChrome(effectivePalette, highContrast)
        val started = pageTurnOverlay.beginInteractiveTurn(
            sourceView = navigatorContainer,
            style = PageTurnAnimationStyle.fromPref(selectedPageTurnAnimation),
            direction = direction,
            startX = startX,
            startY = startY,
            touchX = x,
            touchY = y,
            paperBgArgb = paper.background.toArgb(),
            lightTheme = chrome.isLight,
        ) {
            if (isPdf) {
                val view = pdfView ?: return@beginInteractiveTurn
                interactiveOriginPdfPage = view.currentPage
                val target = when (direction) {
                    PageTurnDirection.BACKWARD -> (view.currentPage - 1).coerceAtLeast(0)
                    PageTurnDirection.FORWARD -> (view.currentPage + 1).coerceAtMost((view.pageCount - 1).coerceAtLeast(0))
                }
                view.jumpTo(target, false)
            } else {
                when (direction) {
                    PageTurnDirection.BACKWARD -> navigator?.goBackward(animated = false) {}
                    PageTurnDirection.FORWARD -> navigator?.goForward(animated = false) {}
                }
            }
        }
        if (started) {
            interactiveDragDirection = direction
        }
        return started
    }

    private fun finishInteractivePageTurn(commit: Boolean, velocityXPxPerSec: Float) {
        val direction = interactiveDragDirection ?: return
        interactiveDragDirection = null
        val originPdf = interactiveOriginPdfPage
        interactiveOriginPdfPage = -1
        pageTurnOverlay.finishInteractiveTurn(
            commit = commit,
            velocityXPxPerSec = velocityXPxPerSec,
        ) { onReverted ->
            if (book?.format.equals("pdf", ignoreCase = true)) {
                if (originPdf >= 0) pdfView?.jumpTo(originPdf, false)
                onReverted()
            } else {
                val nav = navigator
                if (nav == null) {
                    onReverted()
                } else {
                    when (direction) {
                        PageTurnDirection.BACKWARD -> nav.goForward(animated = false) { onReverted() }
                        PageTurnDirection.FORWARD -> nav.goBackward(animated = false) { onReverted() }
                    }
                }
            }
        }
    }

    private fun turnPage(direction: PageTurnDirection, touchYFraction: Float = 0.78f) {
        val isPdf = book?.format.equals("pdf", ignoreCase = true)
        if (isPdf) {
            val view = pdfView ?: return
            val targetPage = when (direction) {
                PageTurnDirection.BACKWARD -> (view.currentPage - 1).coerceAtLeast(0)
                PageTurnDirection.FORWARD -> (view.currentPage + 1).coerceAtMost((view.pageCount - 1).coerceAtLeast(0))
            }
            if (targetPage == view.currentPage) return
            if (isPagedMode) {
                runPageTurnAnimation(direction, touchYFraction) { onReady ->
                    view.jumpTo(targetPage, false)
                    onReady()
                }
            } else {
                view.jumpTo(targetPage)
            }
            return
        }

        val nav = navigator ?: return
        if (isPagedMode) {
            if (!canTurnPageInDirection(direction)) return
            runPageTurnAnimation(direction, touchYFraction) { onReady ->
                when (direction) {
                    PageTurnDirection.BACKWARD -> nav.goBackward(animated = false) { onReady() }
                    PageTurnDirection.FORWARD -> nav.goForward(animated = false) { onReady() }
                }
            }
        } else {
            when (direction) {
                PageTurnDirection.BACKWARD -> nav.goBackward(true) {}
                PageTurnDirection.FORWARD -> nav.goForward(true) {}
            }
        }
    }

    private fun runPageTurnAnimation(
        direction: PageTurnDirection,
        touchYFraction: Float = 0.78f,
        commitPageChange: (onReady: () -> Unit) -> Unit,
    ) {
        val isPdf = book?.format.equals("pdf", ignoreCase = true)
        val effectivePalette = if (isPdf && selectedPdfNightMode) ReaderPalette.DARK else selectedPalette
        val paper = readerPaper(effectivePalette, highContrast)
        val chrome = readerChrome(effectivePalette, highContrast)
        pageTurnOverlay.animateTurn(
            sourceView = navigatorContainer,
            style = PageTurnAnimationStyle.fromPref(selectedPageTurnAnimation),
            direction = direction,
            paperBgArgb = paper.background.toArgb(),
            lightTheme = chrome.isLight,
            reduceMotion = reduceMotion,
            touchYFraction = touchYFraction,
            onCommitPageChange = commitPageChange,
        )
    }

    private fun stepBackward() {
        turnPage(PageTurnDirection.BACKWARD)
    }

    private fun stepForward() {
        turnPage(PageTurnDirection.FORWARD)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (status == ReaderStatus.Ready &&
            isPagedMode &&
            selectedVolumeKeyPageTurn &&
            panel == ReaderPanel.None &&
            !controlsVisible
        ) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    turnPage(PageTurnDirection.FORWARD)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    turnPage(PageTurnDirection.BACKWARD)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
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
            lastSavedBookmarkLocatorJson = null
            showBookmarkFeedback(getString(R.string.reader_bookmark_removed), canAddNote = false)
        } else {
            val label = currentPositionLabel(currentBook, locator)
            lifecycleScope.launch(Dispatchers.IO) {
                dao.putBookmark(ReaderBookmark(currentBook.id, locatorJson, label))
            }
            lastSavedBookmarkLocatorJson = locatorJson
            showBookmarkFeedback(getString(R.string.reader_bookmark_saved), canAddNote = true)
        }
    }

    private fun currentPositionLabel(currentBook: Book, locator: Locator): String =
        if (currentBook.format.equals("pdf", ignoreCase = true) && pdfPageCount > 0) {
            getString(R.string.page_count, pdfPage + 1, pdfPageCount)
        } else {
            locator.title?.takeIf { it.isNotBlank() } ?: chapterLabelFor(locator)
        }

    private fun showBookmarkFeedback(message: String, canAddNote: Boolean = false) {
        feedbackJob?.cancel()
        bookmarkFeedback = message
        bookmarkFeedbackCanAddNote = canAddNote
        syncOverlayVisibility()
        feedbackJob = lifecycleScope.launch {
            delay(if (canAddNote) 4_200L else 2_800L)
            bookmarkFeedback = null
            bookmarkFeedbackCanAddNote = false
            syncOverlayVisibility()
        }
    }

    private fun createEpubSelectionActionModeCallback(): ActionMode.Callback = object : BaseActionModeCallback() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            textSelectionActive = true
            menu.add(Menu.NONE, MENU_ID_HIGHLIGHT, 0, getString(R.string.annotation_action_highlight))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(Menu.NONE, MENU_ID_UNDERLINE, 1, getString(R.string.annotation_action_underline))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(Menu.NONE, MENU_ID_NOTE, 2, getString(R.string.annotation_action_note))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(Menu.NONE, MENU_ID_COPY, 3, getString(R.string.annotation_action_copy))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            menu.add(Menu.NONE, MENU_ID_SHARE, 4, getString(R.string.annotation_action_share))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val actionId = item.itemId
            if (actionId !in setOf(MENU_ID_HIGHLIGHT, MENU_ID_UNDERLINE, MENU_ID_NOTE, MENU_ID_COPY, MENU_ID_SHARE)) {
                return false
            }
            lifecycleScope.launch {
                val activeEpub = epubFragment ?: return@launch
                val selection = activeEpub.currentSelection()
                activeEpub.clearSelection()
                mode.finish()
                val locator = selection?.locator ?: return@launch
                val selectedText = locator.text.highlight?.trim().orEmpty()
                if (selectedText.isEmpty()) return@launch
                when (actionId) {
                    MENU_ID_HIGHLIGHT -> createHighlightFromSelection(locator, selectedText, AnnotationStyle.HIGHLIGHT, focusNote = false)
                    MENU_ID_UNDERLINE -> createHighlightFromSelection(locator, selectedText, AnnotationStyle.UNDERLINE, focusNote = false)
                    MENU_ID_NOTE -> createHighlightFromSelection(locator, selectedText, AnnotationStyle.HIGHLIGHT, focusNote = true)
                    MENU_ID_COPY -> copyTextToClipboard(selectedText)
                    MENU_ID_SHARE -> shareQuote(selectedText, null)
                }
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            textSelectionActive = false
        }
    }

    private fun createHighlightFromSelection(
        locator: Locator,
        selectedText: String,
        style: AnnotationStyle,
        focusNote: Boolean = false,
    ) {
        val currentBook = book ?: return
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val chapterTitle = currentPositionLabel(currentBook, locator)
        val highlight = ReaderHighlight(
            id = id,
            bookId = currentBook.id,
            locatorJson = locator.toJSON().toString(),
            selectedText = selectedText,
            note = null,
            color = lastHighlightColor.id,
            style = style.id,
            chapterTitle = chapterTitle,
            createdAt = now,
            updatedAt = now,
        )
        lifecycleScope.launch(Dispatchers.IO) {
            dao.putHighlight(highlight)
        }
        openHighlightEditor(highlight, focusNote = focusNote)
    }

    private fun syncEpubDecorations() {
        val activeEpub = epubFragment ?: return
        val decorations = ReaderAnnotations.toReadiumDecorations(
            items = highlightItems,
            activeHighlightId = editingHighlight?.id,
        )
        lifecycleScope.launch {
            runCatching {
                activeEpub.applyDecorations(decorations, ReaderAnnotations.HIGHLIGHTS_DECORATION_GROUP)
            }
        }
    }

    private fun openNewPageNoteEditor() {
        val currentBook = book ?: return
        val locator = currentLocator ?: return
        if (teleprompterStatus == TeleprompterStatus.Playing) {
            pauseTeleprompter(haptic = false)
        }
        editingBookmark = null
        editingHighlight = HighlightEditorState(
            id = null,
            locatorJson = locator.toJSON().toString(),
            selectedText = "",
            chapterTitle = currentPositionLabel(currentBook, locator),
            initialNote = "",
            initialColor = lastHighlightColor,
            initialStyle = AnnotationStyle.NOTE,
            isNew = true,
            focusNoteOnOpen = true,
        )
        syncOverlayVisibility()
    }

    private fun openHighlightEditor(item: ReaderHighlight, focusNote: Boolean = false) {
        if (teleprompterStatus == TeleprompterStatus.Playing) {
            pauseTeleprompter(haptic = false)
        }
        editingBookmark = null
        editingHighlight = HighlightEditorState(
            id = item.id,
            locatorJson = item.locatorJson,
            selectedText = item.selectedText,
            chapterTitle = item.chapterTitle,
            initialNote = item.note.orEmpty(),
            initialColor = AnnotationColor.fromId(item.color),
            initialStyle = AnnotationStyle.fromId(item.style),
            isNew = false,
            focusNoteOnOpen = focusNote,
        )
        syncEpubDecorations()
        syncOverlayVisibility()
    }

    private fun previewHighlightStyle(color: AnnotationColor, style: AnnotationStyle) {
        lastHighlightColor = color
        lifecycleScope.launch { preferences.setLastHighlightColor(color.id) }
        val current = editingHighlight ?: return
        val existingId = current.id ?: return
        val existing = highlightItems.firstOrNull { it.id == existingId } ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            dao.updateHighlight(
                id = existingId,
                note = existing.note,
                color = color.id,
                style = style.id,
            )
        }
    }

    private fun saveHighlightEdit(note: String?, color: AnnotationColor, style: AnnotationStyle) {
        val currentBook = book ?: return
        val draft = editingHighlight ?: return
        lastHighlightColor = color
        lifecycleScope.launch { preferences.setLastHighlightColor(color.id) }
        val now = System.currentTimeMillis()
        lifecycleScope.launch(Dispatchers.IO) {
            if (draft.id != null) {
                dao.updateHighlight(
                    id = draft.id,
                    note = note,
                    color = color.id,
                    style = style.id,
                    updatedAt = now,
                )
            } else {
                dao.putHighlight(
                    ReaderHighlight(
                        id = UUID.randomUUID().toString(),
                        bookId = currentBook.id,
                        locatorJson = draft.locatorJson,
                        selectedText = draft.selectedText,
                        note = note,
                        color = color.id,
                        style = style.id,
                        chapterTitle = draft.chapterTitle,
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            }
        }
        editingHighlight = null
        syncEpubDecorations()
        showBookmarkFeedback(getString(R.string.annotation_saved_feedback), canAddNote = false)
    }

    private fun deleteEditingHighlight() {
        val id = editingHighlight?.id ?: return
        editingHighlight = null
        removeHighlight(id)
    }

    private fun removeHighlight(id: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            dao.removeHighlight(id)
        }
        syncEpubDecorations()
        showBookmarkFeedback(getString(R.string.annotation_deleted_feedback), canAddNote = false)
    }

    private fun closeHighlightEditor() {
        editingHighlight = null
        syncEpubDecorations()
        syncOverlayVisibility()
        syncTeleprompterDriver()
    }

    private fun openRecentBookmarkEditor() {
        val targetJson = lastSavedBookmarkLocatorJson ?: currentLocator?.toJSON()?.toString() ?: return
        val existing = bookmarkItems.firstOrNull { it.locatorJson == targetJson } ?: return
        openBookmarkEditor(existing)
    }

    private fun openBookmarkEditor(item: ReaderBookmark) {
        if (teleprompterStatus == TeleprompterStatus.Playing) {
            pauseTeleprompter(haptic = false)
        }
        editingHighlight = null
        editingBookmark = item
        syncOverlayVisibility()
    }

    private fun saveBookmarkEdit(title: String, note: String?, color: AnnotationColor?) {
        val target = editingBookmark ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            dao.updateBookmark(
                bookId = target.bookId,
                locatorJson = target.locatorJson,
                title = title,
                note = note,
                color = color?.id,
            )
        }
        editingBookmark = null
        showBookmarkFeedback(getString(R.string.reader_bookmark_saved), canAddNote = false)
    }

    private fun deleteEditingBookmark() {
        val target = editingBookmark ?: return
        editingBookmark = null
        lifecycleScope.launch(Dispatchers.IO) {
            dao.removeBookmark(target.bookId, target.locatorJson)
        }
        showBookmarkFeedback(getString(R.string.reader_bookmark_removed), canAddNote = false)
    }

    private fun closeBookmarkEditor() {
        editingBookmark = null
        syncOverlayVisibility()
        syncTeleprompterDriver()
    }

    private fun copyTextToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(book?.title.orEmpty(), text))
        showBookmarkFeedback(getString(R.string.annotation_copied_feedback), canAddNote = false)
    }

    private fun shareQuote(quote: String, note: String?) {
        val currentBook = book ?: return
        val formatted = ReaderAnnotations.formatQuoteShare(
            quote = quote,
            note = note,
            bookTitle = currentBook.title,
            bookAuthor = currentBook.author,
        )
        if (formatted.isBlank()) return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, currentBook.title)
            putExtra(Intent.EXTRA_TEXT, formatted)
        }
        startActivity(Intent.createChooser(shareIntent, getString(R.string.annotation_share_quote_chooser)))
    }

    private fun exportAllAnnotations() {
        val currentBook = book ?: return
        val content = ReaderAnnotations.formatBookAnnotationsExport(
            bookTitle = currentBook.title,
            bookAuthor = currentBook.author,
            bookmarks = bookmarkItems,
            highlights = highlightItems,
        )
        if (content.isBlank()) return
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, currentBook.title)
            putExtra(Intent.EXTRA_TEXT, content)
        }
        startActivity(Intent.createChooser(shareIntent, getString(R.string.annotation_export_chooser)))
    }

    private fun closePanel() {
        panel = ReaderPanel.None
        invalidateSearch()
        syncOverlayVisibility()
        syncTeleprompterDriver()
    }

    private fun dismissAllOverlays() {
        panel = ReaderPanel.None
        controlsVisible = false
        invalidateSearch()
        syncOverlayVisibility()
        syncTeleprompterDriver()
    }

    private fun invalidateSearch() {
        searchGeneration++
        searchJob?.cancel()
        searchJob = null
        searchInProgress = false
    }

    private fun syncKeepScreenOn() {
        val keepAwake = selectedKeepScreenOn || teleprompterStatus == TeleprompterStatus.Playing
        if (keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun syncOverlayVisibility(immediate: Boolean = false) {
        val view = overlayView ?: return
        val hidden = status == ReaderStatus.Ready &&
            !controlsVisible &&
            panel == ReaderPanel.None &&
            editingHighlight == null &&
            editingBookmark == null &&
            bookmarkFeedback == null &&
            locatorHistorySize == 0 &&
            teleprompterStatus == TeleprompterStatus.Off
        if (!hidden) {
            overlayHideJob?.cancel()
            overlayHideJob = null
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
            }
            return
        }
        if (view.visibility == View.GONE) return
        if (immediate || reduceMotion) {
            overlayHideJob?.cancel()
            overlayHideJob = null
            view.visibility = View.GONE
            return
        }
        if (overlayHideJob?.isActive == true) return
        // Allow Compose slide-out and scrim fade-out exit animations to finish smoothly before View.GONE.
        overlayHideJob = lifecycleScope.launch {
            delay(250L)
            val stillHidden = status == ReaderStatus.Ready &&
                !controlsVisible &&
                panel == ReaderPanel.None &&
                editingHighlight == null &&
                editingBookmark == null &&
                bookmarkFeedback == null &&
                locatorHistorySize == 0 &&
                teleprompterStatus == TeleprompterStatus.Off
            if (stillHidden) {
                overlayView?.visibility = View.GONE
            }
        }
    }

    private fun toggleTeleprompterFromShelf() {
        if (teleprompterStatus != TeleprompterStatus.Off) {
            exitTeleprompter()
            return
        }
        // Teleprompter is intentionally blocked in paged reading mode.
        if (isPagedMode) return
        val isPdf = book?.format.equals("pdf", ignoreCase = true)
        controlsVisible = false
        panel = ReaderPanel.None
        teleprompterSettingsOpen = false
        chapterAdvancePending = false
        chapterAdvanceWaitMs = 0L
        chapterAdvanceOriginHref = null
        chapterAdvanceOriginWebViewId = 0
        guideLeadInStartScrollY = if (isPdf) 0 else (findActiveEpubWebView(navigatorContainer)?.scrollY ?: 0)
        teleprompterGuideFraction = TeleprompterMath.initialGuideFraction(isTeleprompterAtPageTop(isPdf))
        pixelStepAccumulator.reset()
        chapterBottomStallMs = 0L
        runwayWaitMs = 0L
        pdfTileRefreshAccumMs = 0L
        pdfBottomStallMs = 0L
        teleprompterStatus = TeleprompterStatus.Playing
        if (!isPdf && supportsReflowPrefs) {
            findActiveEpubWebView(navigatorContainer)?.let { webView ->
                ensureEpubRunwayInjected(webView, epubRunwayKey(webView, currentLocator?.href))
            }
        }
        syncOverlayVisibility()
        syncKeepScreenOn()
        syncTeleprompterDriver()
        performSubtleHaptic()
    }

    private fun pauseTeleprompter(haptic: Boolean, hint: String? = null) {
        if (teleprompterStatus == TeleprompterStatus.Off) return
        teleprompterStatus = TeleprompterStatus.Paused
        teleprompterDriver.stop()
        if (hint != null) showTeleprompterHint(hint, durationMs = 3_600L)
        syncKeepScreenOn()
        syncOverlayVisibility()
        if (haptic) performSubtleHaptic()
    }

    private fun resumeTeleprompter(haptic: Boolean) {
        if (teleprompterStatus == TeleprompterStatus.Off) return
        pendingPausedTapJob?.cancel()
        pendingPausedTapJob = null
        teleprompterHintJob?.cancel()
        teleprompterHint = null
        pixelStepAccumulator.reset()
        chapterBottomStallMs = 0L
        pdfBottomStallMs = 0L
        val isPdf = book?.format.equals("pdf", ignoreCase = true)
        if (isPdf) {
            if ((pdfView?.positionOffset ?: 0f) < 0.99f &&
                teleprompterGuideFraction > TeleprompterMath.GUIDE_REST_FRACTION
            ) {
                teleprompterGuideFraction = TeleprompterMath.GUIDE_REST_FRACTION
            }
        } else {
            if (teleprompterGuideFraction > TeleprompterMath.GUIDE_REST_FRACTION) {
                teleprompterGuideFraction = TeleprompterMath.GUIDE_REST_FRACTION
            } else if (isTeleprompterAtPageTop(isPdf = false) &&
                teleprompterGuideFraction > TeleprompterMath.GUIDE_START_FRACTION &&
                teleprompterGuideFraction >= TeleprompterMath.GUIDE_REST_FRACTION - 0.001f
            ) {
                guideLeadInStartScrollY = findActiveEpubWebView(navigatorContainer)?.scrollY ?: 0
                teleprompterGuideFraction = TeleprompterMath.GUIDE_START_FRACTION
            }
            if (supportsReflowPrefs) {
                findActiveEpubWebView(navigatorContainer)?.let { webView ->
                    ensureEpubRunwayInjected(webView, epubRunwayKey(webView, currentLocator?.href))
                }
            }
        }
        teleprompterStatus = TeleprompterStatus.Playing
        syncKeepScreenOn()
        syncOverlayVisibility()
        syncTeleprompterDriver()
        if (haptic) performSubtleHaptic()
    }

    private fun exitTeleprompter() {
        teleprompterStatus = TeleprompterStatus.Off
        teleprompterSettingsOpen = false
        chapterAdvancePending = false
        chapterAdvanceWaitMs = 0L
        chapterAdvanceOriginHref = null
        chapterAdvanceOriginWebViewId = 0
        guideLeadInStartScrollY = 0
        teleprompterGuideFraction = TeleprompterMath.GUIDE_REST_FRACTION
        pendingPausedTapJob?.cancel()
        pendingPausedTapJob = null
        teleprompterHintJob?.cancel()
        teleprompterHint = null
        teleprompterDriver.stop()
        teleprompterGestures.resetAll()
        pixelStepAccumulator.reset()
        chapterBottomStallMs = 0L
        pdfBottomStallMs = 0L
        removeEpubRunwayFromAllWebViews()
        syncKeepScreenOn()
        syncOverlayVisibility()
    }

    private fun epubRunwayKey(webView: android.webkit.WebView, href: String?): String =
        "${System.identityHashCode(webView)}:${href.orEmpty()}"

    private fun ensureEpubRunwayInjected(webView: android.webkit.WebView, key: String) {
        if (confirmedRunwayKey == key || pendingRunwayKey == key) return
        pendingRunwayKey = key
        runCatching {
            webView.evaluateJavascript(TeleprompterMath.EPUB_INJECT_RUNWAY_JS) { raw ->
                if (pendingRunwayKey == key) pendingRunwayKey = null
                if (teleprompterStatus == TeleprompterStatus.Off) {
                    runCatching { webView.evaluateJavascript(TeleprompterMath.EPUB_REMOVE_RUNWAY_JS, null) }
                    return@evaluateJavascript
                }
                if (raw != null && (raw.contains("added") || raw.contains("present"))) {
                    confirmedRunwayKey = key
                    runwayWaitMs = 0L
                    if (raw.contains("added")) {
                        chapterBottomStallMs = 0L
                    }
                }
            }
        }.onFailure {
            if (pendingRunwayKey == key) pendingRunwayKey = null
        }
    }

    private fun removeEpubRunwayFromAllWebViews() {
        confirmedRunwayKey = null
        pendingRunwayKey = null
        runwayWaitMs = 0L
        collectAttachedWebViews(navigatorContainer).forEach { webView ->
            runCatching { webView.evaluateJavascript(TeleprompterMath.EPUB_REMOVE_RUNWAY_JS, null) }
        }
    }

    private fun syncTeleprompterDriver() {
        val shouldScroll = status == ReaderStatus.Ready &&
            teleprompterStatus == TeleprompterStatus.Playing &&
            !controlsVisible &&
            panel == ReaderPanel.None
        if (shouldScroll) {
            teleprompterDriver.start()
        } else {
            teleprompterDriver.stop()
        }
    }

    private fun showTeleprompterHint(message: String, durationMs: Long = 2_800L) {
        teleprompterHintJob?.cancel()
        teleprompterHint = message
        teleprompterHintJob = lifecycleScope.launch {
            delay(durationMs)
            teleprompterHint = null
        }
    }

    private fun performSubtleHaptic() {
        runCatching {
            navigatorContainer.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun shouldCaptureTeleprompterDoubleTap(event: MotionEvent): Boolean {
        if (status != ReaderStatus.Ready ||
            teleprompterStatus != TeleprompterStatus.Paused ||
            controlsVisible ||
            panel != ReaderPanel.None
        ) {
            return false
        }
        return teleprompterGestures.isWithinDoubleTapWindow(
            x = event.x,
            y = event.y,
            uptimeMs = event.eventTime,
            status = teleprompterStatus,
            config = teleprompterConfig,
        )
    }

    private fun handleTeleprompterTouchEvent(event: MotionEvent) {
        if (status != ReaderStatus.Ready ||
            teleprompterStatus == TeleprompterStatus.Off ||
            controlsVisible ||
            panel != ReaderPanel.None
        ) {
            return
        }
        val effect = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> teleprompterGestures.onDown(
                x = event.x,
                y = event.y,
                uptimeMs = event.eventTime,
                status = teleprompterStatus,
            )
            MotionEvent.ACTION_POINTER_DOWN -> {
                teleprompterGestures.onMultiTouch()
                TeleprompterGestureEffect.None
            }
            MotionEvent.ACTION_MOVE -> {
                teleprompterGestures.onMove(event.x, event.y)
                TeleprompterGestureEffect.None
            }
            MotionEvent.ACTION_UP -> teleprompterGestures.onUp(
                x = event.x,
                y = event.y,
                uptimeMs = event.eventTime,
                config = teleprompterConfig,
            )
            MotionEvent.ACTION_CANCEL -> teleprompterGestures.onCancel()
            else -> TeleprompterGestureEffect.None
        }
        when (effect) {
            TeleprompterGestureEffect.None -> Unit
            TeleprompterGestureEffect.SuspendScroll -> teleprompterDriver.setTouchSuspended(true)
            TeleprompterGestureEffect.ReleaseSuspend -> teleprompterDriver.setTouchSuspended(false)
            TeleprompterGestureEffect.PauseByTap -> {
                lastTeleprompterTapConsumedMs = SystemClock.uptimeMillis()
                pauseTeleprompter(haptic = true)
            }
            TeleprompterGestureEffect.PauseByRewindDrag -> {
                val isPdf = book?.format.equals("pdf", ignoreCase = true)
                guideLeadInStartScrollY = if (isPdf) 0 else (findActiveEpubWebView(navigatorContainer)?.scrollY ?: 0)
                teleprompterGuideFraction = TeleprompterMath.initialGuideFraction(isTeleprompterAtPageTop(isPdf))
                pauseTeleprompter(haptic = false)
            }
            TeleprompterGestureEffect.PausedSingleTap -> {
                lastTeleprompterTapConsumedMs = SystemClock.uptimeMillis()
                val tapYFraction = event.y / navigatorContainer.height.coerceAtLeast(1).toFloat()
                pendingPausedTapJob?.cancel()
                if (tapYFraction <= 0.14f) {
                    pendingPausedTapJob = lifecycleScope.launch {
                        delay(TeleprompterMath.DOUBLE_TAP_TIMEOUT_MS)
                        if (teleprompterStatus == TeleprompterStatus.Paused &&
                            !controlsVisible &&
                            panel == ReaderPanel.None
                        ) {
                            teleprompterSettingsOpen = false
                            controlsVisible = true
                            syncOverlayVisibility()
                            syncTeleprompterDriver()
                        }
                    }
                }
            }
            TeleprompterGestureEffect.ResumeByDoubleTap -> {
                lastTeleprompterTapConsumedMs = SystemClock.uptimeMillis()
                resumeTeleprompter(haptic = true)
            }
            TeleprompterGestureEffect.ResumeBySwipe -> resumeTeleprompter(haptic = true)
        }
    }

    private fun isTeleprompterAtPageTop(isPdf: Boolean): Boolean {
        if (isPdf) {
            return (pdfView?.positionOffset ?: 0f) <= 0.003f
        }
        val webView = findActiveEpubWebView(navigatorContainer) ?: return true
        return webView.scrollY <= 4
    }

    private fun performTeleprompterScrollStep(deltaPx: Float, dtMs: Long) {
        val currentBook = book ?: return
        if (currentBook.format.equals("pdf", ignoreCase = true)) {
            val view = pdfView ?: return
            if (!view.isSwipeVertical || view.pageCount <= 0) return
            if (teleprompterGuideFraction < TeleprompterMath.GUIDE_REST_FRACTION - 0.001f) {
                if (view.positionOffset > 0.005f) {
                    teleprompterGuideFraction = TeleprompterMath.GUIDE_REST_FRACTION
                } else {
                    teleprompterGuideFraction = TeleprompterMath.advanceGuideFraction(
                        currentFraction = teleprompterGuideFraction,
                        deltaPx = deltaPx,
                        viewportHeightPx = view.height.toFloat(),
                        minFraction = TeleprompterMath.GUIDE_START_FRACTION,
                        targetFraction = TeleprompterMath.GUIDE_REST_FRACTION,
                    )
                    return
                }
            }
            val beforeY = view.currentYOffset
            view.moveRelativeTo(0f, -deltaPx)
            pdfTileRefreshAccumMs += dtMs
            if (pdfTileRefreshAccumMs >= 180L) {
                pdfTileRefreshAccumMs = 0L
                view.loadPages()
                val trackedPage = view.getPageAtPositionOffset(view.positionOffset).coerceIn(0, (view.pageCount - 1).coerceAtLeast(0))
                if (trackedPage != pdfPage) {
                    pdfPage = trackedPage
                    val progression = trackedPage.toDouble() / (view.pageCount - 1).coerceAtLeast(1)
                    val locator = Locator(
                        href = File(currentBook.filePath).name,
                        type = "application/pdf",
                        title = currentBook.title,
                        locations = Locator.Locations(
                            fragments = listOf("page=${trackedPage + 1}"),
                            totalProgression = progression,
                        ),
                    )
                    currentLocator = locator
                    saveLocatorDebounced(currentBook, locator)
                }
            }
            val stuckAtEnd = view.positionOffset >= 0.999f || (abs(view.currentYOffset - beforeY) < 0.01f && deltaPx > 0.5f)
            if (stuckAtEnd) {
                val nextGuide = TeleprompterMath.advanceGuideFraction(
                    currentFraction = teleprompterGuideFraction,
                    deltaPx = deltaPx,
                    viewportHeightPx = view.height.toFloat(),
                )
                teleprompterGuideFraction = nextGuide
                if (nextGuide >= TeleprompterMath.GUIDE_END_FRACTION - 0.001f) {
                    pdfBottomStallMs += dtMs
                    if (pdfBottomStallMs >= 450L) {
                        pdfBottomStallMs = 0L
                        view.loadPages()
                        pauseTeleprompter(haptic = true, hint = getString(R.string.teleprompter_status_book_end))
                    }
                } else {
                    pdfBottomStallMs = 0L
                }
            } else {
                pdfBottomStallMs = 0L
                teleprompterGuideFraction = TeleprompterMath.GUIDE_REST_FRACTION
            }
            return
        }

        if (chapterAdvancePending) {
            chapterAdvanceWaitMs += dtMs
            val activeWebView = findActiveEpubWebView(navigatorContainer)
            val switchedWebView = activeWebView != null &&
                System.identityHashCode(activeWebView) != chapterAdvanceOriginWebViewId
            val switchedHref = currentLocator?.href != null &&
                currentLocator?.href != chapterAdvanceOriginHref
            val newChapterReady = (switchedWebView && (switchedHref || activeWebView.scrollY <= 12)) ||
                (switchedHref && activeWebView != null && activeWebView.scrollY <= 12) ||
                chapterAdvanceWaitMs >= 1_200L
            if (newChapterReady) {
                chapterAdvancePending = false
                chapterAdvanceWaitMs = 0L
                chapterAdvanceOriginHref = null
                chapterAdvanceOriginWebViewId = 0
                if (switchedWebView && activeWebView.scrollY > 0) {
                    activeWebView.scrollTo(0, 0)
                }
                guideLeadInStartScrollY = activeWebView?.scrollY ?: 0
                teleprompterGuideFraction = TeleprompterMath.GUIDE_START_FRACTION
                pixelStepAccumulator.reset()
                teleprompterDriver.resetRamp()
            }
            return
        }

        val webView = findActiveEpubWebView(navigatorContainer) ?: return
        val runwayKey = epubRunwayKey(webView, currentLocator?.href)
        if (supportsReflowPrefs && confirmedRunwayKey != runwayKey) {
            ensureEpubRunwayInjected(webView, runwayKey)
        }

        // Top-of-page lead-in: glide the reading guide smoothly from line 1 down to the resting band
        // at exact teleprompter speed before scrolling begins, mirroring the smooth end-of-page exit.
        if (teleprompterGuideFraction < TeleprompterMath.GUIDE_REST_FRACTION - 0.001f) {
            val manualScrollThresholdPx = (36f * resources.displayMetrics.density).roundToInt()
            if (webView.scrollY > guideLeadInStartScrollY + manualScrollThresholdPx) {
                teleprompterGuideFraction = TeleprompterMath.GUIDE_REST_FRACTION
            } else {
                teleprompterGuideFraction = TeleprompterMath.advanceGuideFraction(
                    currentFraction = teleprompterGuideFraction,
                    deltaPx = deltaPx,
                    viewportHeightPx = webView.height.toFloat(),
                    minFraction = TeleprompterMath.GUIDE_START_FRACTION,
                    targetFraction = TeleprompterMath.GUIDE_REST_FRACTION,
                )
                return
            }
        }

        val stepPx = pixelStepAccumulator.advance(deltaPx)
        if (stepPx <= 0) return
        if (webView.canScrollVertically(1)) {
            val beforeScrollY = webView.scrollY
            webView.scrollBy(0, stepPx)
            if (webView.scrollY > beforeScrollY) {
                chapterBottomStallMs = 0L
                teleprompterGuideFraction = TeleprompterMath.GUIDE_REST_FRACTION
                return
            }
        }

        // Reached the end of the WebView's scroll range. Wait for the 68vh bottom runway before
        // advancing so the final lines glide all the way up into the reading guide first.
        if (supportsReflowPrefs && confirmedRunwayKey != runwayKey) {
            runwayWaitMs += dtMs
            if (runwayWaitMs < 600L) return
        }

        if (!supportsReflowPrefs) {
            val nextGuide = TeleprompterMath.advanceGuideFraction(
                currentFraction = teleprompterGuideFraction,
                deltaPx = deltaPx,
                viewportHeightPx = webView.height.toFloat(),
            )
            teleprompterGuideFraction = nextGuide
            if (nextGuide < TeleprompterMath.GUIDE_END_FRACTION - 0.001f) return
        }

        handleEpubChapterEnd(dtMs, shortPage = webView.scrollY == 0)
    }

    private fun handleEpubChapterEnd(dtMs: Long, shortPage: Boolean) {
        chapterBottomStallMs += dtMs
        val dwellMs = if (shortPage) 1_600L else 900L
        if (chapterBottomStallMs < dwellMs) return
        val pub = publication
        val href = currentLocator?.href
        val idx = pub?.readingOrder?.indexOfFirst { it.href == href } ?: -1
        if (pub != null && idx in 0 until pub.readingOrder.lastIndex) {
            val outgoingWebView = findActiveEpubWebView(navigatorContainer)
            chapterBottomStallMs = 0L
            runwayWaitMs = 0L
            confirmedRunwayKey = null
            pendingRunwayKey = null
            chapterAdvanceOriginHref = href
            chapterAdvanceOriginWebViewId = outgoingWebView?.let(System::identityHashCode) ?: 0
            chapterAdvancePending = true
            chapterAdvanceWaitMs = 0L
            guideLeadInStartScrollY = 0
            teleprompterGuideFraction = TeleprompterMath.GUIDE_START_FRACTION
            pixelStepAccumulator.reset()
            navigator?.goForward(animated = false) {}
            teleprompterDriver.resetRamp()
        } else {
            chapterBottomStallMs = 0L
            pauseTeleprompter(haptic = true, hint = getString(R.string.teleprompter_status_book_end))
        }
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

    override fun onPause() {
        pendingPausedTapJob?.cancel()
        pendingPausedTapJob = null
        if (teleprompterStatus == TeleprompterStatus.Playing) {
            pauseTeleprompter(haptic = false)
        }
        super.onPause()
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
        if (::teleprompterDriver.isInitialized) teleprompterDriver.stop()
        if (::pageTurnOverlay.isInitialized) pageTurnOverlay.release()
        overlayHideJob?.cancel()
        pendingPausedTapJob?.cancel()
        teleprompterHintJob?.cancel()
        saveJob?.cancel()
        searchJob?.cancel()
        pinchPersistJob?.cancel()
        feedbackJob?.cancel()
        overlayView = null
        decorationListener?.let { epubFragment?.removeDecorationListener(it) }
        decorationListener = null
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
        private const val MENU_ID_HIGHLIGHT = 1001
        private const val MENU_ID_UNDERLINE = 1002
        private const val MENU_ID_NOTE = 1003
        private const val MENU_ID_COPY = 1004
        private const val MENU_ID_SHARE = 1005
    }
}

internal class PinchGestureContainer(context: android.content.Context) : FrameLayout(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val pageDragTriggerSlop = (touchSlop * 0.45f).coerceAtLeast(7f)
    private val density = context.resources.displayMetrics.density
    private var pinchEnabled: (() -> Boolean)? = null
    private var onScale: ((Float) -> Unit)? = null
    private var onScaleEnd: (() -> Unit)? = null
    private var teleprompterTouchListener: ((MotionEvent) -> Unit)? = null
    private var shouldCaptureTeleprompterDoubleTap: ((MotionEvent) -> Boolean)? = null
    private var pageTurnEnabled: (() -> Boolean)? = null
    private var onPageTurnBegin: ((PageTurnDirection, Float, Float, Float, Float) -> Boolean)? = null
    private var onPageTurnMove: ((Float, Float) -> Unit)? = null
    private var onPageTurnEnd: ((Boolean, Float) -> Unit)? = null
    private var onPageTurnQuickFlick: ((PageTurnDirection, Float) -> Unit)? = null
    private var doubleTapCaptured = false
    private var pinchCaptured = false
    private var previousSpan = 0f
    private var dragTracking = false
    private var dragCaptured = false
    private var verticalSwipeBlocked = false
    private var dragDirection = PageTurnDirection.FORWARD
    private var dragDownX = 0f
    private var dragDownY = 0f
    private var velocityTracker: VelocityTracker? = null

    fun enablePinch(enabled: () -> Boolean, onScale: (Float) -> Unit, onScaleEnd: () -> Unit = {}) {
        pinchEnabled = enabled
        this.onScale = onScale
        this.onScaleEnd = onScaleEnd
    }

    fun setTeleprompterTouchListener(
        listener: ((MotionEvent) -> Unit)?,
        shouldCaptureDoubleTap: ((MotionEvent) -> Boolean)? = null,
    ) {
        teleprompterTouchListener = listener
        shouldCaptureTeleprompterDoubleTap = shouldCaptureDoubleTap
    }

    fun setInteractivePageTurnCallbacks(
        isEnabled: () -> Boolean,
        onBegin: (PageTurnDirection, Float, Float, Float, Float) -> Boolean,
        onMove: (Float, Float) -> Unit,
        onEnd: (Boolean, Float) -> Unit,
        onQuickFlick: (PageTurnDirection, Float) -> Unit,
    ) {
        pageTurnEnabled = isEnabled
        onPageTurnBegin = onBegin
        onPageTurnMove = onMove
        onPageTurnEnd = onEnd
        onPageTurnQuickFlick = onQuickFlick
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            doubleTapCaptured = shouldCaptureTeleprompterDoubleTap?.invoke(event) == true
            dragCaptured = false
            verticalSwipeBlocked = false
            dragTracking = !doubleTapCaptured && pageTurnEnabled?.invoke() == true
            dragDownX = event.x
            dragDownY = event.y
            recycleVelocityTracker()
            if (dragTracking) {
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
            }
        }
        teleprompterTouchListener?.invoke(event)
        if (doubleTapCaptured) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                doubleTapCaptured = false
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount >= 2) {
            recycleVelocityTracker()
            if (dragCaptured) {
                dragCaptured = false
                dragTracking = false
                onPageTurnEnd?.invoke(false, 0f)
            } else {
                dragTracking = false
            }
        }
        if (dragTracking && !pinchCaptured) {
            velocityTracker?.addMovement(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (verticalSwipeBlocked) {
                        return true
                    }
                    if (!dragCaptured && event.pointerCount == 1) {
                        val dx = event.x - dragDownX
                        val dy = event.y - dragDownY
                        // Strictly partition every drag past trigger slop with ZERO dead angle:
                        // horizontal & corner diagonals (<= ~55°) turn pages; steeper vertical swipes are blocked.
                        if (kotlin.math.hypot(dx, dy) > pageDragTriggerSlop) {
                            if (abs(dx) >= abs(dy) * 0.70f) {
                                val dir = if (dx < 0f) PageTurnDirection.FORWARD else PageTurnDirection.BACKWARD
                                if (onPageTurnBegin?.invoke(dir, dragDownX, dragDownY, event.x, event.y) == true) {
                                    dragCaptured = true
                                    dragDirection = dir
                                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                                    try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                                    return true
                                } else {
                                    dragTracking = false
                                    recycleVelocityTracker()
                                    val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                                    try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                                    return true
                                }
                            } else {
                                verticalSwipeBlocked = true
                                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                                try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                                return true
                            }
                        }
                    } else if (dragCaptured) {
                        onPageTurnMove?.invoke(event.x, event.y)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragTracking = false
                    val vx = velocityTracker?.let { tracker ->
                        tracker.computeCurrentVelocity(1000)
                        tracker.xVelocity
                    } ?: 0f
                    recycleVelocityTracker()
                    if (verticalSwipeBlocked) {
                        verticalSwipeBlocked = false
                        return true
                    }
                    if (dragCaptured) {
                        dragCaptured = false
                        val viewW = width.coerceAtLeast(1).toFloat()
                        val minFlingVelocity = 340f * density
                        val dragProgress = PageTurnGeometry.dragProgressFromStart(
                            startX = dragDownX,
                            currentX = event.x,
                            width = viewW,
                            direction = dragDirection,
                        )
                        val commit = event.actionMasked == MotionEvent.ACTION_UP && when {
                            abs(vx) >= minFlingVelocity -> when (dragDirection) {
                                PageTurnDirection.FORWARD -> vx < 0f
                                PageTurnDirection.BACKWARD -> vx > 0f
                            }
                            else -> dragProgress >= 0.24f
                        }
                        onPageTurnEnd?.invoke(commit, vx)
                        return true
                    }
                    // Catch ultra-fast single-frame flicks that jumped past slop between the last MOVE and UP,
                    // preventing Readium's underlying ViewPager from ever performing an accidental flat slide.
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        val dx = event.x - dragDownX
                        val dy = event.y - dragDownY
                        if (kotlin.math.hypot(dx, dy) > pageDragTriggerSlop) {
                            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                            try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
                            if (abs(dx) >= abs(dy) * 0.70f) {
                                val dir = if (dx < 0f) PageTurnDirection.FORWARD else PageTurnDirection.BACKWARD
                                val yFrac = (dragDownY / height.coerceAtLeast(1).toFloat()).coerceIn(0.05f, 0.95f)
                                onPageTurnQuickFlick?.invoke(dir, yFrac)
                            }
                            return true
                        }
                    }
                }
            }
        }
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
