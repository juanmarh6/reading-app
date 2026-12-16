package com.example.readingapp.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.R
import com.example.readingapp.ReaderBookmark
import com.example.readingapp.ReaderHighlight
import com.example.readingapp.ReaderPalette
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import kotlin.math.roundToInt

internal enum class ReaderStatus { Loading, Ready, Error }

internal enum class ReaderPanel { None, Navigation, Appearance }

internal enum class ReaderNavTab { Contents, Bookmarks, Annotations, Search }

/** Reader appearance values mirrored from DataStore so the sheet never drives the navigator directly. */
internal data class ReaderAppearanceState(
    val fontSize: Float = 18f,
    val palette: ReaderPalette = ReaderPalette.LIGHT,
    val fontFamily: String = "system",
    val lineHeight: Float = 1.55f,
    val pageMarginDp: Float = 18f,
    val justified: Boolean = false,
    val continuousScroll: Boolean = true,
    val keepScreenOn: Boolean = false,
    val pdfNightMode: Boolean = false,
    val pdfHorizontal: Boolean = false,
    val pageTurnAnimation: String = "curl",
    val volumeKeyPageTurn: Boolean = false,
)

/** Page ink/paper colors. Independent from the app accent so the book keeps its own identity. */
data class ReaderPaper(val background: Color, val foreground: Color)

/** Chrome palette derived from the chosen reading theme, with explicit WCAG-safe contrast. */
internal data class ReaderChrome(
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val accent: Color,
    val accentOn: Color,
    val scrim: Color,
    val isLight: Boolean,
)

internal fun readerPaper(palette: ReaderPalette, highContrast: Boolean): ReaderPaper = when (palette) {
    ReaderPalette.LIGHT -> if (highContrast) ReaderPaper(Color(0xFFFFFFFF), Color(0xFF000000))
    else ReaderPaper(Color(palette.colors.background), Color(palette.colors.foreground))
    ReaderPalette.SEPIA -> if (highContrast) ReaderPaper(Color(0xFFF6E8CE), Color(0xFF1E1305))
    else ReaderPaper(Color(palette.colors.background), Color(palette.colors.foreground))
    ReaderPalette.DARK -> if (highContrast) ReaderPaper(Color(0xFF1A1A1A), Color(0xFFFFFFFF))
    else ReaderPaper(Color(palette.colors.background), Color(palette.colors.foreground))
    ReaderPalette.AMOLED -> ReaderPaper(Color(0xFF000000), Color(0xFFFFFFFF))
}

internal fun readerChrome(palette: ReaderPalette, highContrast: Boolean): ReaderChrome = when (palette) {
    ReaderPalette.LIGHT -> ReaderChrome(
        surface = Color(0xFFF3F0E7),
        onSurface = Color(0xFF1D1A15),
        surfaceVariant = Color(0xFFE2DBC9),
        onSurfaceVariant = Color(0xFF453F33),
        accent = Color(0xFF6B4A17),
        accentOn = Color(0xFFFFFFFF),
        scrim = Color(0x8C000000),
        isLight = true,
    )
    ReaderPalette.SEPIA -> ReaderChrome(
        surface = Color(0xFFE8D8B8),
        onSurface = Color(0xFF2C2012),
        surfaceVariant = Color(0xFFD8C29B),
        onSurfaceVariant = Color(0xFF4A3A22),
        accent = Color(0xFF6B4312),
        accentOn = Color(0xFFFFFFFF),
        scrim = Color(0x8C000000),
        isLight = true,
    )
    ReaderPalette.DARK -> ReaderChrome(
        surface = Color(0xFF2A2A2A),
        onSurface = Color(0xFFF0ECE4),
        surfaceVariant = Color(0xFF3B3B3B),
        onSurfaceVariant = Color(0xFFCBC5BA),
        accent = Color(0xFFD9B67E),
        accentOn = Color(0xFF1A1408),
        scrim = Color(0xB3000000),
        isLight = false,
    )
    ReaderPalette.AMOLED -> ReaderChrome(
        surface = Color(0xFF0D0D0D),
        onSurface = Color(0xFFF5F5F5),
        surfaceVariant = Color(0xFF202020),
        onSurfaceVariant = Color(0xFFC9C9C9),
        accent = Color(0xFFE4C48E),
        accentOn = Color(0xFF1A1408),
        scrim = Color(0xB3000000),
        isLight = false,
    )
}.let { chrome ->
    if (!highContrast) chrome
    else chrome.copy(
        onSurface = if (chrome.isLight) Color(0xFF000000) else Color(0xFFFFFFFF),
        onSurfaceVariant = if (chrome.isLight) Color(0xFF222222) else Color(0xFFE6E6E6),
    )
}

private fun hrefMatches(link: String?, current: String?): Boolean {
    if (link.isNullOrBlank() || current.isNullOrBlank()) return false
    fun normalize(value: String) = value.substringBefore('#').substringBefore('?').trimStart('.', '/')
    return normalize(link) == normalize(current)
}

private fun flattenToc(links: List<Link>): List<Pair<Link, Int>> =
    links.flatMap { link -> listOf(link to 0) + flattenToc(link.children).map { it.first to (it.second + 1) } }

/** 0..100 progression stored in a bookmark locator, or null when unavailable. */
internal fun bookmarkProgressPercent(locatorJson: String): Int? =
    runCatching {
        val locations = JSONObject(locatorJson).optJSONObject("locations") ?: return@runCatching null
        val total = if (locations.has("totalProgression")) locations.getDouble("totalProgression") else null
        val value = total ?: locations.optDouble("progression").takeIf { locations.has("progression") } ?: return@runCatching null
        (value * 100).roundToInt().coerceIn(0, 100)
    }.getOrNull()

private fun readableBookmarkTitle(title: String, fallback: String): String {
    val trimmed = title.trim()
    return if (trimmed.isBlank() || '/' in trimmed || trimmed.endsWith(".xhtml", true) || trimmed.endsWith(".html", true)) fallback else trimmed
}

/** Minimal Material color scheme so Material3 menus/fields follow the reader chrome instead of the app accent. */
internal fun readerColorScheme(chrome: ReaderChrome) = if (chrome.isLight) {
    lightColorScheme(
        primary = chrome.accent,
        onPrimary = chrome.accentOn,
        background = chrome.surface,
        onBackground = chrome.onSurface,
        surface = chrome.surface,
        onSurface = chrome.onSurface,
        surfaceVariant = chrome.surfaceVariant,
        onSurfaceVariant = chrome.onSurfaceVariant,
    )
} else {
    darkColorScheme(
        primary = chrome.accent,
        onPrimary = chrome.accentOn,
        background = chrome.surface,
        onBackground = chrome.onSurface,
        surface = chrome.surface,
        onSurface = chrome.onSurface,
        surfaceVariant = chrome.surfaceVariant,
        onSurfaceVariant = chrome.onSurfaceVariant,
    )
}

@Composable
internal fun ReaderOverlay(
    status: ReaderStatus,
    title: String,
    chrome: ReaderChrome,
    reduceMotion: Boolean,
    isPdf: Boolean,
    supportsReflowPrefs: Boolean,
    controlsVisible: Boolean,
    panel: ReaderPanel,
    navTab: ReaderNavTab,
    chapterLabel: String,
    progressPercent: Int,
    pdfPage: Int,
    pdfPageCount: Int,
    canScrubProgress: Boolean,
    canReturnPrevious: Boolean,
    isCurrentBookmarked: Boolean,
    bookmarkFeedback: String?,
    bookmarkFeedbackCanAddNote: Boolean,
    toc: List<Link>,
    currentHref: String?,
    bookmarks: List<ReaderBookmark>,
    highlights: List<ReaderHighlight>,
    currentPageNotesCount: Int,
    canBookmark: Boolean,
    editingHighlight: HighlightEditorState?,
    editingBookmark: ReaderBookmark?,
    searchAvailable: Boolean,
    searchQuery: String,
    searchResults: List<Locator>,
    searchInProgress: Boolean,
    appearance: ReaderAppearanceState,
    teleprompterStatus: TeleprompterStatus,
    teleprompterConfig: TeleprompterConfig,
    teleprompterSettingsOpen: Boolean,
    teleprompterGuideFractionProvider: () -> Float,
    teleprompterHint: String?,
    onToggleControls: () -> Unit,
    onClosePanel: () -> Unit,
    onDismissAllOverlays: () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onReturnPrevious: () -> Unit,
    onScrubProgress: (Float) -> Unit,
    onStepBackward: () -> Unit,
    onStepForward: () -> Unit,
    onOpenNavigation: (ReaderNavTab) -> Unit,
    onOpenAppearance: () -> Unit,
    onToggleTeleprompter: () -> Unit,
    onTeleprompterTogglePlayPause: () -> Unit,
    onTeleprompterSpeedLive: (Float) -> Unit,
    onTeleprompterSpeedCommit: (Float) -> Unit,
    onTeleprompterSpeedStep: (Int) -> Unit,
    onTeleprompterTapToPause: (Boolean) -> Unit,
    onTeleprompterDoubleTapToResume: (Boolean) -> Unit,
    onTeleprompterSwipeToResume: (Boolean) -> Unit,
    onTeleprompterGuide: (Boolean) -> Unit,
    onTeleprompterToggleSettings: (Boolean) -> Unit,
    onTeleprompterOpenReaderMenu: () -> Unit,
    onTeleprompterExit: () -> Unit,
    onNavTab: (ReaderNavTab) -> Unit,
    onBookmark: () -> Unit,
    onAddNoteToRecentBookmark: () -> Unit,
    onOpenBookmark: (String) -> Unit,
    onEditBookmark: (ReaderBookmark) -> Unit,
    onSaveBookmarkEdit: (title: String, note: String?, color: AnnotationColor?) -> Unit,
    onDeleteEditingBookmark: () -> Unit,
    onCloseBookmarkEditor: () -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onAddPageNote: () -> Unit,
    onOpenHighlight: (String) -> Unit,
    onEditHighlight: (ReaderHighlight) -> Unit,
    onPreviewHighlightStyle: (AnnotationColor, AnnotationStyle) -> Unit,
    onSaveHighlightEdit: (note: String?, color: AnnotationColor, style: AnnotationStyle) -> Unit,
    onCopyQuote: (String) -> Unit,
    onShareHighlight: (ReaderHighlight) -> Unit,
    onShareDraft: (quote: String, note: String?) -> Unit,
    onRemoveHighlight: (String) -> Unit,
    onDeleteEditingHighlight: () -> Unit,
    onCloseHighlightEditor: () -> Unit,
    onExportAnnotations: () -> Unit,
    onSelectLink: (Link) -> Unit,
    onOpenSearchResult: (Locator) -> Unit,
    onSearchQuery: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onPalette: (ReaderPalette) -> Unit,
    onFontSizeDelta: (Float) -> Unit,
    onFontSizeCommit: (Float) -> Unit,
    onFontFamily: (String) -> Unit,
    onLineHeightCommit: (Float) -> Unit,
    onPageMarginCommit: (Float) -> Unit,
    onJustified: (Boolean) -> Unit,
    onContinuousScroll: (Boolean) -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    onResetAppearance: () -> Unit,
    onPdfNightMode: (Boolean) -> Unit,
    onPdfHorizontal: (Boolean) -> Unit,
    onPdfFitWidth: () -> Unit,
    onPageTurnAnimation: (String) -> Unit,
    onVolumeKeyPageTurn: (Boolean) -> Unit,
) {
    val topBarEnter: EnterTransition = if (reduceMotion) EnterTransition.None else {
        slideInVertically(tween(260, easing = EaseOutCubic)) { -it } + fadeIn(tween(200))
    }
    val topBarExit: ExitTransition = if (reduceMotion) ExitTransition.None else {
        slideOutVertically(tween(210, easing = FastOutSlowInEasing)) { -it } + fadeOut(tween(180))
    }
    val bottomBarEnter: EnterTransition = if (reduceMotion) EnterTransition.None else {
        slideInVertically(tween(280, easing = EaseOutCubic)) { it } + fadeIn(tween(200))
    }
    val bottomBarExit: ExitTransition = if (reduceMotion) ExitTransition.None else {
        slideOutVertically(tween(220, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(180))
    }
    val sheetEnter: EnterTransition = if (reduceMotion) EnterTransition.None else {
        slideInVertically(tween(300, easing = EaseOutCubic)) { it } + fadeIn(tween(180))
    }
    val sheetExit: ExitTransition = if (reduceMotion) ExitTransition.None else {
        slideOutVertically(tween(230, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(160))
    }
    val scrimEnter: EnterTransition = if (reduceMotion) EnterTransition.None else fadeIn(tween(240, easing = EaseOutCubic))
    val scrimExit: ExitTransition = if (reduceMotion) ExitTransition.None else fadeOut(tween(200, easing = FastOutSlowInEasing))
    var sheetDragFraction by remember(panel) { mutableFloatStateOf(0f) }

    Box(Modifier.fillMaxSize()) {
        when (status) {
            ReaderStatus.Loading -> Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(color = chrome.accent)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.reader_loading), color = chrome.onSurface)
            }
            ReaderStatus.Error -> Column(
                Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.reader_load_error),
                    color = chrome.onSurface,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    style = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
                )
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.reader_error_back), color = chrome.onSurface)
                    }
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = chrome.accent,
                            contentColor = chrome.accentOn,
                        ),
                    ) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
            ReaderStatus.Ready -> Unit
        }

        val editorOpen = editingHighlight != null || editingBookmark != null
        val anySheetOpen = panel != ReaderPanel.None || editorOpen

        if (status == ReaderStatus.Ready) {
            val isPagedMode = if (isPdf) appearance.pdfHorizontal else (!appearance.continuousScroll || !supportsReflowPrefs)
            TeleprompterOverlayLayer(
                status = teleprompterStatus,
                config = teleprompterConfig,
                chrome = chrome,
                reduceMotion = reduceMotion,
                controlsVisible = controlsVisible,
                panelOpen = anySheetOpen,
                settingsOpen = teleprompterSettingsOpen,
                guideYFractionProvider = teleprompterGuideFractionProvider,
                statusHint = teleprompterHint,
                onTogglePlayPause = onTeleprompterTogglePlayPause,
                onSpeedLiveChange = onTeleprompterSpeedLive,
                onSpeedCommit = onTeleprompterSpeedCommit,
                onSpeedStep = onTeleprompterSpeedStep,
                onTapToPauseChange = onTeleprompterTapToPause,
                onDoubleTapToResumeChange = onTeleprompterDoubleTapToResume,
                onSwipeToResumeChange = onTeleprompterSwipeToResume,
                onGuideEnabledChange = onTeleprompterGuide,
                onToggleSettings = onTeleprompterToggleSettings,
                onOpenReaderMenu = onTeleprompterOpenReaderMenu,
                onExit = onTeleprompterExit,
            )
            AnimatedVisibility(visible = controlsVisible && !anySheetOpen, enter = topBarEnter, exit = topBarExit, modifier = Modifier.align(Alignment.TopCenter)) {
                ReaderTopBar(
                    title = title,
                    chrome = chrome,
                    canBookmark = canBookmark,
                    isBookmarked = isCurrentBookmarked,
                    currentPageNotesCount = currentPageNotesCount,
                    canToggleReadingMode = isPdf || supportsReflowPrefs,
                    isPagedMode = isPagedMode,
                    onToggleReadingMode = {
                        if (isPdf) onPdfHorizontal(!appearance.pdfHorizontal)
                        else onContinuousScroll(!appearance.continuousScroll)
                    },
                    onBack = onBack,
                    onAddNote = onAddPageNote,
                    onOpenAnnotations = { onOpenNavigation(ReaderNavTab.Annotations) },
                    onBookmark = onBookmark,
                    onToggleControls = onToggleControls,
                )
            }
            AnimatedVisibility(
                visible = bookmarkFeedback != null && !controlsVisible && !anySheetOpen,
                enter = bottomBarEnter,
                exit = bottomBarExit,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp),
            ) {
                if (bookmarkFeedback != null) {
                    FeedbackPill(
                        chrome = chrome,
                        message = bookmarkFeedback,
                        canAddNote = bookmarkFeedbackCanAddNote,
                        onAddNote = onAddNoteToRecentBookmark,
                        onView = { onOpenNavigation(if (bookmarkFeedbackCanAddNote) ReaderNavTab.Bookmarks else ReaderNavTab.Annotations) },
                    )
                }
            }
            AnimatedVisibility(
                visible = controlsVisible && !anySheetOpen,
                enter = bottomBarEnter,
                exit = bottomBarExit,
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (bookmarkFeedback != null) {
                        FeedbackPill(
                            chrome = chrome,
                            message = bookmarkFeedback,
                            canAddNote = bookmarkFeedbackCanAddNote,
                            onAddNote = onAddNoteToRecentBookmark,
                            onView = { onOpenNavigation(if (bookmarkFeedbackCanAddNote) ReaderNavTab.Bookmarks else ReaderNavTab.Annotations) },
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                    if (canReturnPrevious) {
                        Surface(
                            onClick = onReturnPrevious,
                            color = chrome.surface,
                            contentColor = chrome.accent,
                            shape = RoundedCornerShape(24.dp),
                            tonalElevation = 3.dp,
                            shadowElevation = 3.dp,
                            modifier = Modifier.padding(bottom = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(
                                    stringResource(R.string.reader_return_previous),
                                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                                )
                            }
                        }
                    }
                    ReaderControlShelf(
                        chrome = chrome,
                        isPdf = isPdf,
                        chapterLabel = chapterLabel,
                        progressPercent = progressPercent,
                        pdfPage = pdfPage,
                        pdfPageCount = pdfPageCount,
                        canScrubProgress = canScrubProgress,
                        canBookmark = canBookmark,
                        isBookmarked = isCurrentBookmarked,
                        teleprompterActive = teleprompterStatus != TeleprompterStatus.Off,
                        teleprompterEnabled = !isPagedMode,
                        onScrubProgress = onScrubProgress,
                        onStepBackward = onStepBackward,
                        onStepForward = onStepForward,
                        onOpenNavigation = onOpenNavigation,
                        onOpenAppearance = onOpenAppearance,
                        onToggleTeleprompter = onToggleTeleprompter,
                        onBookmark = onBookmark,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = anySheetOpen,
            enter = scrimEnter,
            exit = scrimExit,
        ) {
            SheetScrim(
                chrome = chrome,
                alphaMultiplier = if (editorOpen) 1f else (1f - sheetDragFraction).coerceIn(0f, 1f),
                onClose = {
                    when {
                        editingHighlight != null -> onCloseHighlightEditor()
                        editingBookmark != null -> onCloseBookmarkEditor()
                        else -> onDismissAllOverlays()
                    }
                },
            )
        }
        AnimatedVisibility(
            visible = panel == ReaderPanel.Navigation && !editorOpen,
            enter = sheetEnter,
            exit = sheetExit,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxHeight(0.72f),
        ) {
            NavigationSheet(
                chrome = chrome,
                isPdf = isPdf,
                navTab = navTab,
                toc = toc,
                currentHref = currentHref,
                bookmarks = bookmarks,
                highlights = highlights,
                canAddPageNote = canBookmark,
                searchAvailable = searchAvailable,
                searchQuery = searchQuery,
                searchResults = searchResults,
                searchInProgress = searchInProgress,
                onNavTab = onNavTab,
                onSelectLink = onSelectLink,
                onOpenBookmark = onOpenBookmark,
                onEditBookmark = onEditBookmark,
                onRemoveBookmark = onRemoveBookmark,
                onAddPageNote = onAddPageNote,
                onOpenHighlight = onOpenHighlight,
                onEditHighlight = onEditHighlight,
                onShareHighlight = onShareHighlight,
                onRemoveHighlight = onRemoveHighlight,
                onExportAnnotations = onExportAnnotations,
                onOpenSearchResult = onOpenSearchResult,
                onSearchQuery = onSearchQuery,
                onSearchSubmit = onSearchSubmit,
                onDragFraction = { sheetDragFraction = it },
                onClose = onClosePanel,
                modifier = Modifier.fillMaxSize(),
            )
        }
        AnimatedVisibility(
            visible = panel == ReaderPanel.Appearance && !editorOpen,
            enter = sheetEnter,
            exit = sheetExit,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxHeight(0.78f),
        ) {
            AppearanceSheet(
                chrome = chrome,
                appearance = appearance,
                isPdf = isPdf,
                supportsReflowPrefs = supportsReflowPrefs,
                onPalette = onPalette,
                onFontSizeDelta = onFontSizeDelta,
                onFontSizeCommit = onFontSizeCommit,
                onFontFamily = onFontFamily,
                onLineHeightCommit = onLineHeightCommit,
                onPageMarginCommit = onPageMarginCommit,
                onJustified = onJustified,
                onContinuousScroll = onContinuousScroll,
                onKeepScreenOn = onKeepScreenOn,
                onResetAppearance = onResetAppearance,
                onPdfNightMode = onPdfNightMode,
                onPdfHorizontal = onPdfHorizontal,
                onPdfFitWidth = onPdfFitWidth,
                onPageTurnAnimation = onPageTurnAnimation,
                onVolumeKeyPageTurn = onVolumeKeyPageTurn,
                onDragFraction = { sheetDragFraction = it },
                onClose = onClosePanel,
                modifier = Modifier.fillMaxSize(),
            )
        }
        AnimatedVisibility(
            visible = editingHighlight != null,
            enter = sheetEnter,
            exit = sheetExit,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (editingHighlight != null) {
                HighlightEditorSheet(
                    chrome = chrome,
                    state = editingHighlight,
                    onLivePreview = onPreviewHighlightStyle,
                    onSave = onSaveHighlightEdit,
                    onCopyQuote = onCopyQuote,
                    onShare = onShareDraft,
                    onDelete = if (editingHighlight.id != null) onDeleteEditingHighlight else null,
                    onClose = onCloseHighlightEditor,
                )
            }
        }
        AnimatedVisibility(
            visible = editingBookmark != null && editingHighlight == null,
            enter = sheetEnter,
            exit = sheetExit,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            if (editingBookmark != null) {
                BookmarkEditorSheet(
                    chrome = chrome,
                    bookmark = editingBookmark,
                    onSave = onSaveBookmarkEdit,
                    onDelete = onDeleteEditingBookmark,
                    onClose = onCloseBookmarkEditor,
                )
            }
        }
    }
}

@Composable
private fun FeedbackPill(
    chrome: ReaderChrome,
    message: String,
    canAddNote: Boolean,
    onAddNote: () -> Unit,
    onView: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = chrome.surface,
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(message, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium))
            if (canAddNote) {
                TextButton(onClick = onAddNote) {
                    Text(stringResource(R.string.bookmark_editor_add_note_action), color = chrome.accent)
                }
            }
            TextButton(onClick = onView) {
                Text(stringResource(R.string.reader_bookmark_view), color = chrome.accent)
            }
        }
    }
}

@Composable
private fun ReaderTopBar(
    title: String,
    chrome: ReaderChrome,
    canBookmark: Boolean,
    isBookmarked: Boolean,
    currentPageNotesCount: Int,
    canToggleReadingMode: Boolean,
    isPagedMode: Boolean,
    onToggleReadingMode: () -> Unit,
    onBack: () -> Unit,
    onAddNote: () -> Unit,
    onOpenAnnotations: () -> Unit,
    onBookmark: () -> Unit,
    onToggleControls: () -> Unit,
) {
    Surface(color = chrome.surface, contentColor = chrome.onSurface, shadowElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.reader_back, title), tint = chrome.onSurface)
            }
            Text(
                text = title.ifBlank { stringResource(R.string.untitled_book) },
                modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
            )
            if (currentPageNotesCount > 0) {
                Surface(
                    onClick = onOpenAnnotations,
                    color = chrome.accent.copy(alpha = if (chrome.isLight) 0.16f else 0.24f),
                    contentColor = chrome.accent,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.padding(end = 4.dp),
                ) {
                    Text(
                        text = if (currentPageNotesCount == 1) {
                            stringResource(R.string.reader_page_notes_count_one)
                        } else {
                            stringResource(R.string.reader_page_notes_count_many, currentPageNotesCount)
                        },
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }
            if (canToggleReadingMode) {
                Surface(
                    onClick = onToggleReadingMode,
                    color = chrome.surfaceVariant,
                    contentColor = chrome.onSurface,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.padding(end = 2.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (isPagedMode) R.string.reader_mode_badge_paged else R.string.reader_mode_badge_scroll,
                        ),
                        style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            if (canBookmark) {
                IconButton(onClick = onAddNote, modifier = Modifier.size(42.dp)) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = stringResource(R.string.annotation_add_page_note),
                        tint = chrome.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(onClick = onBookmark, modifier = Modifier.size(42.dp)) {
                    Icon(
                        Icons.Filled.Star,
                        contentDescription = stringResource(R.string.reader_bookmark),
                        tint = if (isBookmarked) chrome.accent else chrome.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onToggleControls, modifier = Modifier.size(42.dp)) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close_reader_controls), tint = chrome.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ReaderControlShelf(
    chrome: ReaderChrome,
    isPdf: Boolean,
    chapterLabel: String,
    progressPercent: Int,
    pdfPage: Int,
    pdfPageCount: Int,
    canScrubProgress: Boolean,
    canBookmark: Boolean,
    isBookmarked: Boolean,
    teleprompterActive: Boolean,
    teleprompterEnabled: Boolean,
    onScrubProgress: (Float) -> Unit,
    onStepBackward: () -> Unit,
    onStepForward: () -> Unit,
    onOpenNavigation: (ReaderNavTab) -> Unit,
    onOpenAppearance: () -> Unit,
    onToggleTeleprompter: () -> Unit,
    onBookmark: () -> Unit,
) {
    val baseProgress = if (isPdf && pdfPageCount > 1) {
        (pdfPage.toFloat() / (pdfPageCount - 1).toFloat()).coerceIn(0f, 1f)
    } else {
        (progressPercent / 100f).coerceIn(0f, 1f)
    }
    var scrubbing by remember { mutableStateOf(false) }
    var scrubValue by remember(baseProgress) { mutableFloatStateOf(baseProgress) }
    val shownProgress = if (scrubbing) scrubValue else baseProgress
    val shownPercent = (shownProgress * 100f).roundToInt().coerceIn(0, 100)
    val shownLabel = if (scrubbing && isPdf && pdfPageCount > 0) {
        val targetPage = (scrubValue * (pdfPageCount - 1)).roundToInt().coerceIn(0, pdfPageCount - 1) + 1
        stringResource(R.string.page_count, targetPage, pdfPageCount)
    } else {
        chapterLabel
    }

    Surface(color = chrome.surface, contentColor = chrome.onSurface, shadowElevation = 4.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
                Text(
                    text = shownLabel,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                )
                Text(
                    text = stringResource(R.string.reader_progress_percent, shownPercent),
                    color = chrome.onSurfaceVariant,
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onStepBackward,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = stringResource(R.string.reader_prev_step),
                        tint = chrome.onSurface,
                    )
                }
                Slider(
                    value = shownProgress,
                    onValueChange = {
                        scrubbing = true
                        scrubValue = it
                    },
                    onValueChangeFinished = {
                        scrubbing = false
                        onScrubProgress(scrubValue)
                    },
                    enabled = canScrubProgress,
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f),
                    colors = readerSliderColors(chrome),
                )
                IconButton(
                    onClick = onStepForward,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = stringResource(R.string.reader_next_step),
                        tint = chrome.onSurface,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                ShelfAction(
                    modifier = Modifier.weight(1f),
                    chrome = chrome,
                    label = stringResource(R.string.reader_action_index),
                    icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null, tint = chrome.onSurface) },
                    onClick = { onOpenNavigation(ReaderNavTab.Contents) },
                )
                ShelfAction(
                    modifier = Modifier.weight(1f),
                    chrome = chrome,
                    label = stringResource(R.string.reader_action_search),
                    icon = { Icon(Icons.Filled.Search, contentDescription = null, tint = chrome.onSurface) },
                    onClick = { onOpenNavigation(ReaderNavTab.Search) },
                )
                ShelfAction(
                    modifier = Modifier.weight(1f),
                    chrome = chrome,
                    label = stringResource(R.string.reader_action_teleprompter),
                    icon = {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = when {
                                !teleprompterEnabled -> chrome.onSurfaceVariant.copy(alpha = 0.45f)
                                teleprompterActive -> chrome.accent
                                else -> chrome.onSurface
                            },
                        )
                    },
                    enabled = teleprompterEnabled,
                    highlighted = teleprompterActive && teleprompterEnabled,
                    onClick = onToggleTeleprompter,
                )
                ShelfAction(
                    modifier = Modifier.weight(1f),
                    chrome = chrome,
                    label = stringResource(R.string.reader_action_bookmark),
                    icon = {
                        Icon(
                            Icons.Filled.Star,
                            contentDescription = null,
                            tint = when {
                                !canBookmark -> chrome.onSurfaceVariant.copy(alpha = 0.5f)
                                isBookmarked -> chrome.accent
                                else -> chrome.onSurface
                            },
                        )
                    },
                    enabled = canBookmark,
                    onClick = onBookmark,
                )
                ShelfAction(
                    modifier = Modifier.weight(1f),
                    chrome = chrome,
                    label = stringResource(R.string.appearance),
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null, tint = chrome.onSurface) },
                    onClick = onOpenAppearance,
                )
            }
        }
    }
}

@Composable
private fun ShelfAction(
    modifier: Modifier,
    chrome: ReaderChrome,
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    enabled: Boolean = true,
    highlighted: Boolean = false,
) {
    Column(
        modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        icon()
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = when {
                !enabled -> chrome.onSurfaceVariant.copy(alpha = 0.5f)
                highlighted -> chrome.accent
                else -> chrome.onSurface
            },
            style = TextStyle(fontSize = 11.sp, fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal),
        )
    }
}

@Composable
private fun SheetScrim(
    chrome: ReaderChrome,
    alphaMultiplier: Float,
    onClose: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val closeLabel = stringResource(R.string.reader_close_sheet)
    Box(
        Modifier
            .fillMaxSize()
            .background(chrome.scrim.copy(alpha = chrome.scrim.alpha * alphaMultiplier))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = closeLabel,
                onClick = onClose,
            ),
    )
}

@Composable
private fun SheetContainer(
    chrome: ReaderChrome,
    modifier: Modifier,
    onDragFraction: (Float) -> Unit,
    onDismiss: () -> Unit,
    headerContent: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 104.dp.toPx() }
    val maxDragVisualPx = with(density) { 260.dp.toPx() }
    val dragOffset = remember { Animatable(0f) }

    Surface(
        color = chrome.surface,
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        tonalElevation = 6.dp,
        shadowElevation = 10.dp,
        modifier = modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .offset { IntOffset(0, dragOffset.value.roundToInt()) },
    ) {
        Column(Modifier.fillMaxHeight()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dragOffset.value > dismissThresholdPx) {
                                    onDragFraction(0f)
                                    onDismiss()
                                } else {
                                    scope.launch {
                                        dragOffset.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMedium,
                                            ),
                                        )
                                        onDragFraction(0f)
                                    }
                                }
                            },
                            onDragCancel = {
                                scope.launch {
                                    dragOffset.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMedium,
                                        ),
                                    )
                                    onDragFraction(0f)
                                }
                            },
                            onVerticalDrag = { change, amount ->
                                change.consume()
                                val next = (dragOffset.value + amount).coerceAtLeast(0f)
                                scope.launch { dragOffset.snapTo(next) }
                                onDragFraction((next / maxDragVisualPx).coerceIn(0f, 1f))
                            },
                        )
                    },
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(width = 40.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(chrome.onSurfaceVariant.copy(alpha = 0.45f)),
                    )
                }
                headerContent()
            }
            content()
        }
    }
}

@Composable
private fun NavigationSheet(
    chrome: ReaderChrome,
    isPdf: Boolean,
    navTab: ReaderNavTab,
    toc: List<Link>,
    currentHref: String?,
    bookmarks: List<ReaderBookmark>,
    highlights: List<ReaderHighlight>,
    canAddPageNote: Boolean,
    searchAvailable: Boolean,
    searchQuery: String,
    searchResults: List<Locator>,
    searchInProgress: Boolean,
    onNavTab: (ReaderNavTab) -> Unit,
    onSelectLink: (Link) -> Unit,
    onOpenBookmark: (String) -> Unit,
    onEditBookmark: (ReaderBookmark) -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onAddPageNote: () -> Unit,
    onOpenHighlight: (String) -> Unit,
    onEditHighlight: (ReaderHighlight) -> Unit,
    onShareHighlight: (ReaderHighlight) -> Unit,
    onRemoveHighlight: (String) -> Unit,
    onExportAnnotations: () -> Unit,
    onOpenSearchResult: (Locator) -> Unit,
    onSearchQuery: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onDragFraction: (Float) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetContainer(
        chrome = chrome,
        modifier = modifier,
        onDragFraction = onDragFraction,
        onDismiss = onClose,
        headerContent = {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.reader_navigation_title),
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.reader_close_sheet), tint = chrome.onSurfaceVariant)
                }
            }
        },
    ) {
        ReaderTabs(chrome = chrome, selected = navTab, onSelect = onNavTab)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (navTab) {
                ReaderNavTab.Contents -> ContentsPane(chrome, toc, currentHref, onSelectLink)
                ReaderNavTab.Bookmarks -> BookmarksPane(
                    chrome = chrome,
                    bookmarks = bookmarks,
                    canExportAll = bookmarks.isNotEmpty() || highlights.isNotEmpty(),
                    onExportAll = onExportAnnotations,
                    onOpenBookmark = onOpenBookmark,
                    onEditBookmark = onEditBookmark,
                    onRemoveBookmark = onRemoveBookmark,
                )
                ReaderNavTab.Annotations -> AnnotationsPane(
                    chrome = chrome,
                    isPdf = isPdf,
                    highlights = highlights,
                    canAddPageNote = canAddPageNote,
                    canExportAll = bookmarks.isNotEmpty() || highlights.isNotEmpty(),
                    onAddPageNote = onAddPageNote,
                    onExportAll = onExportAnnotations,
                    onOpenHighlight = onOpenHighlight,
                    onEditHighlight = onEditHighlight,
                    onShareHighlight = onShareHighlight,
                    onRemoveHighlight = onRemoveHighlight,
                )
                ReaderNavTab.Search -> SearchPane(
                    chrome = chrome,
                    searchAvailable = searchAvailable,
                    query = searchQuery,
                    results = searchResults,
                    inProgress = searchInProgress,
                    onQuery = onSearchQuery,
                    onSubmit = onSearchSubmit,
                    onOpenResult = onOpenSearchResult,
                )
            }
        }
    }
}

@Composable
private fun ReaderTabs(chrome: ReaderChrome, selected: ReaderNavTab, onSelect: (ReaderNavTab) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        ReaderTab(Modifier.weight(1f), chrome, stringResource(R.string.reader_action_index), selected == ReaderNavTab.Contents) { onSelect(ReaderNavTab.Contents) }
        ReaderTab(Modifier.weight(1f), chrome, stringResource(R.string.reader_tab_bookmarks), selected == ReaderNavTab.Bookmarks) { onSelect(ReaderNavTab.Bookmarks) }
        ReaderTab(Modifier.weight(1f), chrome, stringResource(R.string.reader_tab_annotations), selected == ReaderNavTab.Annotations) { onSelect(ReaderNavTab.Annotations) }
        ReaderTab(Modifier.weight(1f), chrome, stringResource(R.string.reader_action_search), selected == ReaderNavTab.Search) { onSelect(ReaderNavTab.Search) }
    }
}

@Composable
private fun ReaderTab(modifier: Modifier, chrome: ReaderChrome, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            color = if (selected) chrome.accent else chrome.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .height(3.dp)
                .width(24.dp)
                .clip(CircleShape)
                .background(if (selected) chrome.accent else Color.Transparent),
        )
    }
}

@Composable
private fun ContentsPane(
    chrome: ReaderChrome,
    toc: List<Link>,
    currentHref: String?,
    onSelectLink: (Link) -> Unit,
) {
    val flatToc = remember(toc) { flattenToc(toc) }
    if (flatToc.isEmpty()) {
        EmptyState(chrome, stringResource(R.string.reader_toc_empty))
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(flatToc.size) { index ->
            val (link, depth) = flatToc[index]
            val selected = hrefMatches(link.href, currentHref)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onSelectLink(link) }
                    .background(if (selected) chrome.surfaceVariant else Color.Transparent)
                    .padding(start = (16 + depth * 18).dp, end = 16.dp)
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = link.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.reader_untitled_chapter),
                    color = if (selected) chrome.accent else chrome.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontSize = 15.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
                )
            }
        }
    }
}

@Composable
private fun BookmarksPane(
    chrome: ReaderChrome,
    bookmarks: List<ReaderBookmark>,
    canExportAll: Boolean,
    onExportAll: () -> Unit,
    onOpenBookmark: (String) -> Unit,
    onEditBookmark: (ReaderBookmark) -> Unit,
    onRemoveBookmark: (String) -> Unit,
) {
    if (bookmarks.isEmpty()) {
        EmptyState(chrome, stringResource(R.string.reader_bookmarks_empty))
        return
    }
    val fallback = stringResource(R.string.reader_untitled_chapter)
    Column(Modifier.fillMaxSize()) {
        if (canExportAll) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Surface(
                    onClick = onExportAll,
                    color = chrome.surfaceVariant,
                    contentColor = chrome.onSurface,
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                        Text(
                            text = stringResource(R.string.annotation_export_all),
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
            items(bookmarks.size) { index ->
                val item = bookmarks[index]
                val percent = remember(item.locatorJson) { bookmarkProgressPercent(item.locatorJson) }
                val tagColor = AnnotationColor.fromIdOrNull(item.color)
                val cleanNote = item.note?.trim().orEmpty()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (tagColor != null) {
                        Box(
                            Modifier
                                .width(4.dp)
                                .height(36.dp)
                                .clip(CircleShape)
                                .background(tagColor.swatchColor),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onOpenBookmark(item.locatorJson) }
                            .padding(vertical = 6.dp),
                    ) {
                        Text(
                            text = readableBookmarkTitle(item.title, fallback),
                            color = chrome.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                        )
                        if (percent != null) {
                            Text(
                                text = stringResource(R.string.reader_bookmark_position, percent),
                                color = chrome.onSurfaceVariant,
                                style = TextStyle(fontSize = 12.sp),
                            )
                        }
                        if (cleanNote.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            Surface(
                                color = chrome.surfaceVariant.copy(alpha = 0.65f),
                                contentColor = chrome.onSurface,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = cleanNote,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                    IconButton(onClick = { onEditBookmark(item) }, modifier = Modifier.size(44.dp)) {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = stringResource(R.string.bookmark_edit_action),
                            tint = chrome.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                    IconButton(onClick = { onRemoveBookmark(item.locatorJson) }, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.remove_bookmark), tint = chrome.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchPane(
    chrome: ReaderChrome,
    searchAvailable: Boolean,
    query: String,
    results: List<Locator>,
    inProgress: Boolean,
    onQuery: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenResult: (Locator) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.reader_search_hint), color = chrome.onSurfaceVariant) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus(); onSubmit() }),
            trailingIcon = {
                IconButton(onClick = { focusManager.clearFocus(); onSubmit() }) {
                    Icon(Icons.Filled.Search, contentDescription = stringResource(R.string.reader_search_action), tint = chrome.accent)
                }
            },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = chrome.accent,
                unfocusedBorderColor = chrome.surfaceVariant,
                cursorColor = chrome.accent,
                focusedTextColor = chrome.onSurface,
                unfocusedTextColor = chrome.onSurface,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
        )
        Spacer(Modifier.height(8.dp))
        when {
            !searchAvailable -> Text(
                stringResource(R.string.reader_search_unavailable),
                color = chrome.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            inProgress -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = chrome.accent)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.reader_search_loading), color = chrome.onSurfaceVariant)
            }
            query.isNotBlank() && results.isEmpty() -> Text(
                stringResource(R.string.reader_search_empty),
                color = chrome.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            results.isNotEmpty() -> {
                Text(
                    text = if (results.size == 1) stringResource(R.string.reader_search_results_one) else stringResource(R.string.reader_search_results, results.size),
                    color = chrome.onSurfaceVariant,
                    style = TextStyle(fontSize = 12.sp),
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(results.size) { index ->
                        val locator = results[index]
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) { onOpenResult(locator) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                        ) {
                            Text(
                                text = locator.text.highlight?.takeIf { it.isNotBlank() }
                                    ?: locator.title?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.reader_search_results_one),
                                color = chrome.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                            )
                            val context = locator.text.before?.plus(locator.text.highlight ?: "").orEmpty() + locator.text.after.orEmpty()
                            if (context.isNotBlank()) {
                                Text(
                                    text = context.trim(),
                                    color = chrome.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(fontSize = 13.sp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyState(chrome: ReaderChrome, message: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(message, color = chrome.onSurfaceVariant)
    }
}

@Composable
private fun AppearanceSheet(
    chrome: ReaderChrome,
    appearance: ReaderAppearanceState,
    isPdf: Boolean,
    supportsReflowPrefs: Boolean,
    onPalette: (ReaderPalette) -> Unit,
    onFontSizeDelta: (Float) -> Unit,
    onFontSizeCommit: (Float) -> Unit,
    onFontFamily: (String) -> Unit,
    onLineHeightCommit: (Float) -> Unit,
    onPageMarginCommit: (Float) -> Unit,
    onJustified: (Boolean) -> Unit,
    onContinuousScroll: (Boolean) -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    onResetAppearance: () -> Unit,
    onPdfNightMode: (Boolean) -> Unit,
    onPdfHorizontal: (Boolean) -> Unit,
    onPdfFitWidth: () -> Unit,
    onPageTurnAnimation: (String) -> Unit,
    onVolumeKeyPageTurn: (Boolean) -> Unit,
    onDragFraction: (Float) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetContainer(
        chrome = chrome,
        modifier = modifier,
        onDragFraction = onDragFraction,
        onDismiss = onClose,
        headerContent = {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.appearance),
                    modifier = Modifier.weight(1f),
                    style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
                )
                IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.reader_close_sheet), tint = chrome.onSurfaceVariant)
                }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().weight(1f).navigationBarsPadding()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            ) {
                if (isPdf) {
                    ReaderSwitchRow(
                        chrome = chrome,
                        title = stringResource(R.string.reader_pdf_night_mode),
                        subtitle = stringResource(R.string.reader_pdf_night_mode_desc),
                        checked = appearance.pdfNightMode,
                        onCheckedChange = onPdfNightMode,
                    )
                    SectionLabel(chrome, stringResource(R.string.reader_pdf_direction_label))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToggleChip(
                            Modifier.weight(1f),
                            chrome,
                            stringResource(R.string.reader_pdf_direction_vertical),
                            !appearance.pdfHorizontal,
                        ) { onPdfHorizontal(false) }
                        ToggleChip(
                            Modifier.weight(1f),
                            chrome,
                            stringResource(R.string.reader_pdf_direction_horizontal),
                            appearance.pdfHorizontal,
                        ) { onPdfHorizontal(true) }
                    }
                    if (appearance.pdfHorizontal) {
                        PagedModeControlsSection(
                            chrome = chrome,
                            pageTurnAnimation = appearance.pageTurnAnimation,
                            volumeKeyPageTurn = appearance.volumeKeyPageTurn,
                            onPageTurnAnimation = onPageTurnAnimation,
                            onVolumeKeyPageTurn = onVolumeKeyPageTurn,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(
                        onClick = { onPdfFitWidth(); onClose() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.reader_pdf_fit_width), color = chrome.onSurface)
                    }
                    Spacer(Modifier.height(12.dp))
                    ReaderSwitchRow(
                        chrome = chrome,
                        title = stringResource(R.string.keep_screen_on),
                        subtitle = stringResource(R.string.reader_keep_screen_on_desc),
                        checked = appearance.keepScreenOn,
                        onCheckedChange = onKeepScreenOn,
                    )
                    Text(
                        stringResource(R.string.reader_pdf_appearance_note),
                        color = chrome.onSurfaceVariant,
                        style = TextStyle(fontSize = 13.sp),
                        modifier = Modifier.padding(top = 12.dp),
                    )
                } else {
                    SectionLabel(chrome, stringResource(R.string.reader_theme_label))
                    ThemeRow(chrome, appearance.palette, onPalette)

                    if (!supportsReflowPrefs) {
                        Text(
                            stringResource(R.string.reader_fixed_layout_note),
                            color = chrome.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        SectionLabel(chrome, stringResource(R.string.reader_font_size_label))
                        TextSizeRow(chrome, appearance.fontSize, onFontSizeDelta)
                        var sizeSlider by remember(appearance.fontSize) { mutableFloatStateOf(appearance.fontSize) }
                        Slider(
                            value = sizeSlider,
                            onValueChange = { sizeSlider = it },
                            onValueChangeFinished = { onFontSizeCommit(sizeSlider) },
                            valueRange = 12f..36f,
                            colors = readerSliderColors(chrome),
                        )

                        SectionLabel(chrome, stringResource(R.string.reader_font_family_label))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ToggleChip(Modifier.weight(1f), chrome, stringResource(R.string.font_family_system), appearance.fontFamily == "system") { onFontFamily("system") }
                            ToggleChip(Modifier.weight(1f), chrome, stringResource(R.string.font_family_serif), appearance.fontFamily == "serif") { onFontFamily("serif") }
                            ToggleChip(Modifier.weight(1f), chrome, stringResource(R.string.font_family_sans), appearance.fontFamily == "sans") { onFontFamily("sans") }
                        }

                        var lineSlider by remember(appearance.lineHeight) { mutableFloatStateOf(appearance.lineHeight) }
                        val lineLabel = when {
                            lineSlider < 1.38f -> stringResource(R.string.reader_spacing_compact)
                            lineSlider > 1.78f -> stringResource(R.string.reader_spacing_wide)
                            else -> stringResource(R.string.reader_spacing_normal)
                        }
                        SectionLabel(chrome, "${stringResource(R.string.reader_line_height_label)} · $lineLabel")
                        Slider(
                            value = lineSlider,
                            onValueChange = { lineSlider = it },
                            onValueChangeFinished = { onLineHeightCommit(lineSlider) },
                            valueRange = 1.1f..2.2f,
                            colors = readerSliderColors(chrome),
                        )

                        var marginSlider by remember(appearance.pageMarginDp) { mutableFloatStateOf(appearance.pageMarginDp) }
                        val marginLabel = when {
                            marginSlider < 12f -> stringResource(R.string.reader_margin_narrow)
                            marginSlider > 28f -> stringResource(R.string.reader_margin_wide)
                            else -> stringResource(R.string.reader_margin_normal)
                        }
                        SectionLabel(chrome, "${stringResource(R.string.reader_margins_label)} · $marginLabel")
                        Slider(
                            value = marginSlider,
                            onValueChange = { marginSlider = it },
                            onValueChangeFinished = { onPageMarginCommit(marginSlider) },
                            valueRange = 0f..48f,
                            colors = readerSliderColors(chrome),
                        )

                        SectionLabel(chrome, stringResource(R.string.reader_alignment_label))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ToggleChip(Modifier.weight(1f), chrome, stringResource(R.string.align_left), !appearance.justified) { onJustified(false) }
                            ToggleChip(Modifier.weight(1f), chrome, stringResource(R.string.align_justified), appearance.justified) { onJustified(true) }
                        }

                        SectionLabel(chrome, stringResource(R.string.reader_reading_mode_label))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ToggleChip(Modifier.weight(1f), chrome, stringResource(R.string.reader_mode_paged), !appearance.continuousScroll) { onContinuousScroll(false) }
                            ToggleChip(Modifier.weight(1f), chrome, stringResource(R.string.reader_mode_scroll), appearance.continuousScroll) { onContinuousScroll(true) }
                        }

                        if (!appearance.continuousScroll) {
                            PagedModeControlsSection(
                                chrome = chrome,
                                pageTurnAnimation = appearance.pageTurnAnimation,
                                volumeKeyPageTurn = appearance.volumeKeyPageTurn,
                                onPageTurnAnimation = onPageTurnAnimation,
                                onVolumeKeyPageTurn = onVolumeKeyPageTurn,
                            )
                        }

                        Spacer(Modifier.height(12.dp))
                        ReaderSwitchRow(
                            chrome = chrome,
                            title = stringResource(R.string.keep_screen_on),
                            subtitle = stringResource(R.string.reader_keep_screen_on_desc),
                            checked = appearance.keepScreenOn,
                            onCheckedChange = onKeepScreenOn,
                        )

                        Spacer(Modifier.height(8.dp))
                        TextButton(
                            onClick = onResetAppearance,
                            modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, tint = chrome.accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.reader_reset_appearance), color = chrome.accent)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PagedModeControlsSection(
    chrome: ReaderChrome,
    pageTurnAnimation: String,
    volumeKeyPageTurn: Boolean,
    onPageTurnAnimation: (String) -> Unit,
    onVolumeKeyPageTurn: (Boolean) -> Unit,
) {
    SectionLabel(chrome, stringResource(R.string.reader_page_turn_animation_label))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ToggleChip(
            Modifier.weight(1f),
            chrome,
            stringResource(R.string.reader_page_turn_curl),
            pageTurnAnimation == PageTurnAnimationStyle.CURL.prefValue,
        ) { onPageTurnAnimation(PageTurnAnimationStyle.CURL.prefValue) }
        ToggleChip(
            Modifier.weight(1f),
            chrome,
            stringResource(R.string.reader_page_turn_slide),
            pageTurnAnimation == PageTurnAnimationStyle.SLIDE.prefValue,
        ) { onPageTurnAnimation(PageTurnAnimationStyle.SLIDE.prefValue) }
        ToggleChip(
            Modifier.weight(1f),
            chrome,
            stringResource(R.string.reader_page_turn_none),
            pageTurnAnimation == PageTurnAnimationStyle.NONE.prefValue,
        ) { onPageTurnAnimation(PageTurnAnimationStyle.NONE.prefValue) }
    }
    Spacer(Modifier.height(8.dp))
    ReaderSwitchRow(
        chrome = chrome,
        title = stringResource(R.string.reader_volume_keys_turn),
        subtitle = stringResource(R.string.reader_volume_keys_turn_desc),
        checked = volumeKeyPageTurn,
        onCheckedChange = onVolumeKeyPageTurn,
    )
    Text(
        text = "${stringResource(R.string.reader_paged_hint_taps)} ${stringResource(R.string.reader_paged_teleprompter_blocked)}",
        color = chrome.onSurfaceVariant,
        style = TextStyle(fontSize = 12.sp),
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun ReaderSwitchRow(
    chrome: ReaderChrome,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Switch) { onCheckedChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = chrome.onSurface, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium))
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = chrome.onSurfaceVariant, style = TextStyle(fontSize = 12.sp))
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = chrome.accentOn,
                checkedTrackColor = chrome.accent,
                uncheckedThumbColor = chrome.onSurfaceVariant,
                uncheckedTrackColor = chrome.surfaceVariant,
            ),
        )
    }
}

@Composable
private fun SectionLabel(chrome: ReaderChrome, label: String) {
    Text(
        text = label,
        color = chrome.onSurfaceVariant,
        modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
    )
}

@Composable
private fun ThemeRow(chrome: ReaderChrome, selected: ReaderPalette, onPalette: (ReaderPalette) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ReaderPalette.entries.forEach { option ->
            ThemePreview(
                chrome = chrome,
                option = option,
                selected = option == selected,
                modifier = Modifier.weight(1f),
                onClick = { onPalette(option) },
            )
        }
    }
}

@Composable
private fun ThemePreview(
    chrome: ReaderChrome,
    option: ReaderPalette,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val paper = readerPaper(option, highContrast = false)
    val label = stringResource(
        when (option) {
            ReaderPalette.LIGHT -> R.string.reader_theme_light_label
            ReaderPalette.SEPIA -> R.string.reader_theme_sepia_label
            ReaderPalette.DARK -> R.string.reader_theme_dark_label
            ReaderPalette.AMOLED -> R.string.reader_theme_amoled_label
        },
    )
    val shortName = stringResource(
        when (option) {
            ReaderPalette.LIGHT -> R.string.reader_theme_short_light
            ReaderPalette.SEPIA -> R.string.reader_theme_short_sepia
            ReaderPalette.DARK -> R.string.reader_theme_short_dark
            ReaderPalette.AMOLED -> R.string.reader_theme_short_amoled
        },
    )
    val description = if (selected) "$label, ${stringResource(R.string.reader_selected)}" else label
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(54.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(paper.background)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) chrome.accent else chrome.surfaceVariant,
                    shape = RoundedCornerShape(14.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text("Aa", color = paper.foreground, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold))
            if (selected) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = chrome.accent,
                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(15.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = shortName,
            color = if (selected) chrome.accent else chrome.onSurfaceVariant,
            style = TextStyle(fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
            maxLines = 1,
        )
    }
}

@Composable
private fun TextSizeRow(chrome: ReaderChrome, fontSize: Float, onDelta: (Float) -> Unit) {
    val decreaseLabel = stringResource(R.string.reader_font_decrease)
    val increaseLabel = stringResource(R.string.reader_font_increase)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onDelta(-1f) }, modifier = Modifier.size(48.dp).semantics { contentDescription = decreaseLabel }) {
            Text("A−", color = chrome.onSurface, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium))
        }
        Text(
            text = stringResource(R.string.reader_font_size_value, fontSize.roundToInt()),
            modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color = chrome.onSurface,
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
        )
        IconButton(onClick = { onDelta(1f) }, modifier = Modifier.size(48.dp).semantics { contentDescription = increaseLabel }) {
            Text("A+", color = chrome.onSurface, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium))
        }
    }
}

@Composable
private fun ToggleChip(modifier: Modifier, chrome: ReaderChrome, label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        color = if (selected) chrome.accent else chrome.surfaceVariant,
        contentColor = if (selected) chrome.accentOn else chrome.onSurfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.heightIn(min = 48.dp).clickable(role = Role.RadioButton, onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 14.dp), contentAlignment = Alignment.Center) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = TextStyle(fontSize = 14.sp))
        }
    }
}

@Composable
private fun readerSliderColors(chrome: ReaderChrome) = SliderDefaults.colors(
    thumbColor = chrome.accent,
    activeTrackColor = chrome.accent,
    inactiveTrackColor = chrome.surfaceVariant,
)
