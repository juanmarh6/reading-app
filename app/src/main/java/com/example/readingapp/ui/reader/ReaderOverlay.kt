package com.example.readingapp.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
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
import com.example.readingapp.ReaderPalette
import org.json.JSONObject
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import kotlin.math.roundToInt

internal enum class ReaderStatus { Loading, Ready, Error }

internal enum class ReaderPanel { None, Navigation, Appearance }

internal enum class ReaderNavTab { Contents, Bookmarks, Search }

/** Reader appearance values mirrored from DataStore so the sheet never drives the navigator directly. */
internal data class ReaderAppearanceState(
    val fontSize: Float = 18f,
    val palette: ReaderPalette = ReaderPalette.LIGHT,
    val fontFamily: String = "system",
    val lineHeight: Float = 1.55f,
    val pageMarginDp: Float = 18f,
    val justified: Boolean = false,
    val continuousScroll: Boolean = true,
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
    toc: List<Link>,
    currentHref: String?,
    bookmarks: List<ReaderBookmark>,
    canBookmark: Boolean,
    searchAvailable: Boolean,
    searchQuery: String,
    searchResults: List<Locator>,
    searchInProgress: Boolean,
    appearance: ReaderAppearanceState,
    onToggleControls: () -> Unit,
    onClosePanel: () -> Unit,
    onBack: () -> Unit,
    onOpenNavigation: (ReaderNavTab) -> Unit,
    onOpenAppearance: () -> Unit,
    onNavTab: (ReaderNavTab) -> Unit,
    onBookmark: () -> Unit,
    onOpenBookmark: (String) -> Unit,
    onRemoveBookmark: (String) -> Unit,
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
) {
    val enter: EnterTransition = if (reduceMotion) EnterTransition.None else fadeIn()
    val exit: ExitTransition = if (reduceMotion) ExitTransition.None else fadeOut()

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
            ReaderStatus.Error -> Text(
                stringResource(R.string.reader_load_error),
                Modifier.align(Alignment.Center).padding(24.dp),
                color = chrome.onSurface,
            )
            ReaderStatus.Ready -> Unit
        }

        if (status == ReaderStatus.Ready) {
            AnimatedVisibility(visible = controlsVisible, enter = enter, exit = exit, modifier = Modifier.align(Alignment.TopCenter)) {
                ReaderTopBar(
                    title = title,
                    chrome = chrome,
                    onBack = onBack,
                    onToggleControls = onToggleControls,
                )
            }
            AnimatedVisibility(
                visible = controlsVisible,
                enter = if (reduceMotion) EnterTransition.None else slideInVertically { it } + fadeIn(),
                exit = if (reduceMotion) ExitTransition.None else slideOutVertically { it } + fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                ReaderControlShelf(
                    chrome = chrome,
                    chapterLabel = chapterLabel,
                    progressPercent = progressPercent,
                    canBookmark = canBookmark,
                    onOpenNavigation = onOpenNavigation,
                    onOpenAppearance = onOpenAppearance,
                    onBookmark = onBookmark,
                )
            }
        }

        if (panel == ReaderPanel.Navigation) {
            SheetScrim(chrome, onClosePanel)
            NavigationSheet(
                chrome = chrome,
                navTab = navTab,
                toc = toc,
                currentHref = currentHref,
                bookmarks = bookmarks,
                searchAvailable = searchAvailable,
                searchQuery = searchQuery,
                searchResults = searchResults,
                searchInProgress = searchInProgress,
                onNavTab = onNavTab,
                onSelectLink = onSelectLink,
                onOpenBookmark = onOpenBookmark,
                onRemoveBookmark = onRemoveBookmark,
                onOpenSearchResult = onOpenSearchResult,
                onSearchQuery = onSearchQuery,
                onSearchSubmit = onSearchSubmit,
                onClose = onClosePanel,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxHeight(0.62f),
            )
        }
        if (panel == ReaderPanel.Appearance) {
            SheetScrim(chrome, onClosePanel)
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
                onClose = onClosePanel,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxHeight(0.78f),
            )
        }
    }
}

@Composable
private fun ReaderTopBar(title: String, chrome: ReaderChrome, onBack: () -> Unit, onToggleControls: () -> Unit) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(color = chrome.surface, contentColor = chrome.onSurface) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().heightIn(min = 56.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.reader_back, title), tint = chrome.onSurface)
            }
            Text(
                text = title.ifBlank { stringResource(R.string.untitled_book) },
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
            )
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.more_options), tint = chrome.onSurface)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.close_reader_controls)) },
                        onClick = { menuOpen = false; onToggleControls() },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderControlShelf(
    chrome: ReaderChrome,
    chapterLabel: String,
    progressPercent: Int,
    canBookmark: Boolean,
    onOpenNavigation: (ReaderNavTab) -> Unit,
    onOpenAppearance: () -> Unit,
    onBookmark: () -> Unit,
) {
    Surface(color = chrome.surface, contentColor = chrome.onSurface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = chapterLabel,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                )
                Text(
                    text = stringResource(R.string.reader_progress_percent, progressPercent),
                    color = chrome.onSurfaceVariant,
                    style = TextStyle(fontSize = 13.sp),
                )
            }
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progressPercent / 100f },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                color = chrome.accent,
                trackColor = chrome.surfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
                    label = stringResource(R.string.reader_action_bookmark),
                    icon = { Icon(Icons.Filled.Star, contentDescription = null, tint = if (canBookmark) chrome.onSurface else chrome.onSurfaceVariant.copy(alpha = 0.5f)) },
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
            color = if (enabled) chrome.onSurface else chrome.onSurfaceVariant.copy(alpha = 0.5f),
            style = TextStyle(fontSize = 12.sp),
        )
    }
}

@Composable
private fun SheetScrim(chrome: ReaderChrome, onClose: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(chrome.scrim)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.reader_close_sheet), onClick = onClose),
    )
}

@Composable
private fun SheetContainer(
    chrome: ReaderChrome,
    modifier: Modifier,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    var dragOffset by remember { mutableFloatStateOf(0f) }
    Surface(
        color = chrome.surface,
        contentColor = chrome.onSurface,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        modifier = modifier
            .widthIn(max = 640.dp)
            .fillMaxWidth()
            .offset { IntOffset(0, dragOffset.roundToInt()) },
    ) {
        Column(Modifier.fillMaxHeight()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (dragOffset > 140f) {
                                    dragOffset = 0f
                                    onDismiss()
                                } else {
                                    dragOffset = 0f
                                }
                            },
                            onVerticalDrag = { change, amount ->
                                change.consume()
                                dragOffset = (dragOffset + amount).coerceAtLeast(0f)
                            },
                        )
                    }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(width = 40.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(chrome.onSurfaceVariant.copy(alpha = 0.5f)),
                )
            }
            content()
        }
    }
}

@Composable
private fun NavigationSheet(
    chrome: ReaderChrome,
    navTab: ReaderNavTab,
    toc: List<Link>,
    currentHref: String?,
    bookmarks: List<ReaderBookmark>,
    searchAvailable: Boolean,
    searchQuery: String,
    searchResults: List<Locator>,
    searchInProgress: Boolean,
    onNavTab: (ReaderNavTab) -> Unit,
    onSelectLink: (Link) -> Unit,
    onOpenBookmark: (String) -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onOpenSearchResult: (Locator) -> Unit,
    onSearchQuery: (String) -> Unit,
    onSearchSubmit: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetContainer(chrome = chrome, modifier = modifier, onDismiss = onClose) {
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
        ReaderTabs(chrome = chrome, selected = navTab, onSelect = onNavTab)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (navTab) {
                ReaderNavTab.Contents -> ContentsPane(chrome, toc, currentHref, onSelectLink)
                ReaderNavTab.Bookmarks -> BookmarksPane(chrome, bookmarks, onOpenBookmark, onRemoveBookmark)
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
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        ReaderTab(Modifier.weight(1f), chrome, stringResource(R.string.reader_action_contents), selected == ReaderNavTab.Contents) { onSelect(ReaderNavTab.Contents) }
        ReaderTab(Modifier.weight(1f), chrome, stringResource(R.string.reader_tab_bookmarks), selected == ReaderNavTab.Bookmarks) { onSelect(ReaderNavTab.Bookmarks) }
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
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            color = if (selected) chrome.accent else chrome.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontSize = 15.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal),
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .height(3.dp)
                .width(28.dp)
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
    onOpenBookmark: (String) -> Unit,
    onRemoveBookmark: (String) -> Unit,
) {
    if (bookmarks.isEmpty()) {
        EmptyState(chrome, stringResource(R.string.reader_bookmarks_empty))
        return
    }
    val fallback = stringResource(R.string.reader_untitled_chapter)
    LazyColumn(Modifier.fillMaxSize()) {
        items(bookmarks.size) { index ->
            val item = bookmarks[index]
            val percent = remember(item.locatorJson) { bookmarkProgressPercent(item.locatorJson) }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { onOpenBookmark(item.locatorJson) }
                        .padding(vertical = 8.dp),
                ) {
                    Text(
                        text = readableBookmarkTitle(item.title, fallback),
                        color = chrome.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontSize = 15.sp),
                    )
                    if (percent != null) {
                        Text(
                            text = stringResource(R.string.reader_bookmark_position, percent),
                            color = chrome.onSurfaceVariant,
                            style = TextStyle(fontSize = 12.sp),
                        )
                    }
                }
                IconButton(onClick = { onRemoveBookmark(item.locatorJson) }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.remove_bookmark), tint = chrome.onSurfaceVariant)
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
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SheetContainer(chrome = chrome, modifier = modifier, onDismiss = onClose) {
        Column(Modifier.fillMaxWidth().weight(1f).navigationBarsPadding()) {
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
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            ) {
                if (isPdf) {
                    Text(
                        stringResource(R.string.reader_pdf_appearance_note),
                        color = chrome.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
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

                        SectionLabel(chrome, stringResource(R.string.reader_line_height_label))
                        var lineSlider by remember(appearance.lineHeight) { mutableFloatStateOf(appearance.lineHeight) }
                        Slider(
                            value = lineSlider,
                            onValueChange = { lineSlider = it },
                            onValueChangeFinished = { onLineHeightCommit(lineSlider) },
                            valueRange = 1.1f..2.2f,
                            colors = readerSliderColors(chrome),
                        )

                        SectionLabel(chrome, stringResource(R.string.reader_margins_label))
                        var marginSlider by remember(appearance.pageMarginDp) { mutableFloatStateOf(appearance.pageMarginDp) }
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
                    }
                }
            }
        }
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ReaderPalette.entries.forEach { option ->
            ThemePreview(chrome, option, option == selected) { onPalette(option) }
        }
    }
}

@Composable
private fun ThemePreview(chrome: ReaderChrome, option: ReaderPalette, selected: Boolean, onClick: () -> Unit) {
    val paper = readerPaper(option, highContrast = false)
    val label = stringResource(
        when (option) {
            ReaderPalette.LIGHT -> R.string.reader_theme_light_label
            ReaderPalette.SEPIA -> R.string.reader_theme_sepia_label
            ReaderPalette.DARK -> R.string.reader_theme_dark_label
            ReaderPalette.AMOLED -> R.string.reader_theme_amoled_label
        },
    )
    val description = if (selected) "$label, ${stringResource(R.string.reader_selected)}" else label
    Box(
        Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(paper.background)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) chrome.accent else chrome.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text("Aa", color = paper.foreground, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold))
        if (selected) {
            Icon(
                Icons.Filled.Check,
                contentDescription = null,
                tint = chrome.accent,
                modifier = Modifier.align(Alignment.TopEnd).padding(2.dp).size(16.dp),
            )
        }
    }
}

@Composable
private fun TextSizeRow(chrome: ReaderChrome, fontSize: Float, onDelta: (Float) -> Unit) {
    val decreaseLabel = stringResource(R.string.reader_font_decrease)
    val increaseLabel = stringResource(R.string.reader_font_increase)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onDelta(-1f) }, modifier = Modifier.size(48.dp).semantics { contentDescription = decreaseLabel }) {
            Text("A−", color = chrome.onSurface, style = TextStyle(fontSize = 18.sp))
        }
        Text(
            text = stringResource(R.string.font_size, fontSize.roundToInt()),
            modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color = chrome.onSurface,
            style = TextStyle(fontSize = 14.sp),
        )
        IconButton(onClick = { onDelta(1f) }, modifier = Modifier.size(48.dp).semantics { contentDescription = increaseLabel }) {
            Text("A+", color = chrome.onSurface, style = TextStyle(fontSize = 18.sp))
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
