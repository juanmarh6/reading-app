package com.example.readingapp.ui.reader

import android.os.Bundle
import android.view.View
import android.content.pm.ActivityInfo
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.asset.FileAsset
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
    private var contents by mutableStateOf(false)
    private var searchVisible by mutableStateOf(false)
    private var appearanceVisible by mutableStateOf(false)
    private var selectedFontSize by mutableFloatStateOf(18f)
    private var selectedPalette by mutableStateOf(ReaderPalette.LIGHT)
    private var searchQuery by mutableStateOf("")
    private var searchResults by mutableStateOf<List<Locator>>(emptyList())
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

    override fun onCreate(savedInstanceState: Bundle?) {
        // Navigator fragments are recreated only after the Room-backed publication is reopened.
        super.onCreate(null)
        dao = ReadingDatabase.get(applicationContext).books()
        previousOrientation = requestedOrientation
        previousKeepScreenOn = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        if (bookId.isNullOrBlank()) { finish(); return }

        host = FrameLayout(this)
        navigatorContainer = FrameLayout(this).apply { id = View.generateViewId() }
        host.addView(navigatorContainer, FrameLayout.LayoutParams(-1, -1))
        val overlay = ComposeView(this).apply {
            isClickable = false
            isFocusable = false
            setContent {
                SideEffect {
                    syncOverlayVisibility()
                }
                MaterialTheme {
                    BackHandler(contents || searchVisible || appearanceVisible || controlsVisible) {
                        when {
                            contents || searchVisible || appearanceVisible -> { contents = false; searchVisible = false; appearanceVisible = false; invalidateSearch() }
                            else -> controlsVisible = false
                        }
                    }
                    ReaderOverlay(
                        status = status,
                        title = book?.title.orEmpty(),
                        controlsVisible = controlsVisible,
                        tocVisible = contents,
                        searchVisible = searchVisible,
                        appearanceVisible = appearanceVisible,
                         fontSize = selectedFontSize,
                         isPdf = book?.format == "pdf",
                         palette = selectedPalette,
                        searchQuery = searchQuery,
                        searchResults = searchResults,
                        toc = publication?.tableOfContents.orEmpty(),
                        searchAvailable = publication?.isSearchable == true,
                        bookmarks = bookmarkItems,
                        canBookmark = currentLocator != null,
                         pageLabel = if (book?.format == "pdf" && pdfPageCount > 0) getString(R.string.page_count, pdfPage + 1, pdfPageCount) else getString(R.string.reader_chapter_progress, currentLocator?.title ?: "", ((currentLocator?.locations?.totalProgression ?: currentLocator?.locations?.progression ?: 0.0) * 100).toInt()),
                        reduceMotion = reduceMotion,
                        onToggleControls = { controlsVisible = !controlsVisible },
                         onClosePanel = { contents = false; searchVisible = false; appearanceVisible = false; invalidateSearch() },
                        onBack = { finish() },
                         onContents = { contents = !contents; searchVisible = false; appearanceVisible = false; invalidateSearch() },
                         onSearch = { searchVisible = true; contents = false; appearanceVisible = false },
                         onAppearance = { appearanceVisible = true; contents = false; searchVisible = false; invalidateSearch() },
                        onFontSize = { delta -> lifecycleScope.launch { ReaderPreferences(applicationContext).setFontSize((selectedFontSize + delta).coerceIn(12f, 36f)) } },
                        onPalette = { palette -> lifecycleScope.launch { ReaderPreferences(applicationContext).setReaderTheme(palette) } },
                         onSearchQuery = { query ->
                             searchQuery = query
                             invalidateSearch()
                             searchResults = emptyList()
                         },
                        onSearchSubmit = { search(searchQuery) },
                        onSelectLink = { link ->
                            val pub = publication ?: return@ReaderOverlay
                            val loc = pub.locatorFromLink(link) ?: return@ReaderOverlay
                            goToLocator(loc)
                            contents = false
                            searchVisible = false
                            invalidateSearch()
                        },
                        onBookmark = { saveCurrentBookmark() },
                        onRemoveBookmark = { json -> lifecycleScope.launch(Dispatchers.IO) { dao.removeBookmark(bookId, json) } },
                        onOpenBookmark = { json ->
                            runCatching { Locator.fromJSON(JSONObject(json)) }.getOrNull()?.let(::goToLocator)
                            contents = false
                        },
                        onOpenSearchResult = { locator ->
                            goToLocator(locator)
                            searchVisible = false
                            invalidateSearch()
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

    private suspend fun loadBook(bookId: String) {
        status = ReaderStatus.Loading
        val loaded = withContext(Dispatchers.IO) { ReadingDatabase.get(applicationContext).books().getById(bookId) }
        if (loaded == null) { status = ReaderStatus.Error; return }
        book = loaded
        lifecycleScope.launch { dao.observeBookmarks(bookId).collectLatest { bookmarkItems = it } }
        val preferences = ReaderPreferences(applicationContext)
        lifecycleScope.launch { preferences.fontSize.collectLatest { selectedFontSize = it } }
        lifecycleScope.launch { preferences.readerTheme.collectLatest { colors -> selectedPalette = ReaderPalette.entries.firstOrNull { it.colors == colors } ?: ReaderPalette.LIGHT } }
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
            val initial = loaded.readiumLocatorJson?.let { runCatching { Locator.fromJSON(JSONObject(it)) }.getOrNull() }
                ?: legacyLocator(loaded, opened)
            val factory = when {
                opened.conformsTo(Publication.Profile.EPUB) -> {
                    val preferences = ReaderPreferences(applicationContext)
                    val prefs = withContext(Dispatchers.IO) { epubPreferences(preferences) }
                    EpubNavigatorFragment.createFactory(
                        publication = opened,
                        initialLocator = initial,
                        listener = object : EpubNavigatorFragment.Listener {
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
            currentLocator = fragment.currentLocator.value
            if (fragment is EpubNavigatorFragment) {
                val prefs = ReaderPreferences(applicationContext)
                lifecycleScope.launch {
                    combine(prefs.fontSize, prefs.readerTheme, prefs.fontFamily, prefs.lineHeightMultiplier,
                        prefs.pageMarginDp, prefs.justifiedText, prefs.continuousScroll) { values -> values }
                        .collectLatest { fragment.submitPreferences(epubPreferences(prefs)) }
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

    private suspend fun epubPreferences(prefs: ReaderPreferences): EpubPreferences {
        val fontSize = prefs.fontSize.first()
        val theme = prefs.readerTheme.first()
        val family = prefs.fontFamily.first()
        return EpubPreferences(
            fontFamily = when (family) { "serif" -> org.readium.r2.navigator.preferences.FontFamily.SERIF; "sans" -> org.readium.r2.navigator.preferences.FontFamily.SANS_SERIF; else -> org.readium.r2.navigator.preferences.FontFamily("system-ui") },
            fontSize = (fontSize / 18.0).coerceIn(.5, 2.5),
            lineHeight = prefs.lineHeightMultiplier.first().toDouble(),
            pageMargins = (prefs.pageMarginDp.first() / 18.0).toDouble(),
            textAlign = if (prefs.justifiedText.first()) org.readium.r2.navigator.preferences.TextAlign.JUSTIFY else org.readium.r2.navigator.preferences.TextAlign.START,
            theme = when (ReaderPaletteName.from(theme)) { "SEPIA" -> org.readium.r2.navigator.preferences.Theme.SEPIA; "DARK", "AMOLED" -> org.readium.r2.navigator.preferences.Theme.DARK; else -> org.readium.r2.navigator.preferences.Theme.LIGHT },
            backgroundColor = org.readium.r2.navigator.preferences.Color(theme.background.toInt()),
            textColor = org.readium.r2.navigator.preferences.Color(theme.foreground.toInt()),
            publisherStyles = false,
            scroll = prefs.continuousScroll.first(),
            columnCount = org.readium.r2.navigator.preferences.ColumnCount.ONE
        )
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
        lifecycleScope.launch(Dispatchers.IO) {
            dao.putBookmark(ReaderBookmark(currentBook.id, locator.toJSON().toString(), locator.title ?: locator.href))
        }
    }

    private fun invalidateSearch() {
        searchGeneration++
        searchJob?.cancel()
        searchJob = null
    }

    private fun syncOverlayVisibility() {
        val hidden = status == ReaderStatus.Ready && !controlsVisible && !contents && !searchVisible && !appearanceVisible
        overlayView?.visibility = if (hidden) View.GONE else View.VISIBLE
    }

    private fun goToLocator(locator: Locator) {
        val visualNavigator = navigator
        if (visualNavigator != null) {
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

    @OptIn(Search::class)
    private fun search(query: String) {
        searchJob?.cancel()
        val token = ++searchGeneration
        searchJob = lifecycleScope.launch {
            val activePublication = publication ?: return@launch
            if (!isCurrentSearchRequest(token, searchGeneration, query, searchQuery)) return@launch
            searchResults = emptyList()
            if (query.isBlank()) return@launch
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
        super.onDestroy()
    }

    companion object { const val EXTRA_BOOK_ID = "book_id" }
}

private enum class ReaderStatus { Loading, Ready, Error }
private object ReaderPaletteName { fun from(theme: com.example.readingapp.ReaderTheme) = if (theme.background == 0xFF000000) "AMOLED" else if (theme.background == 0xFF252525) "DARK" else if (theme.background == 0xFFF0E2C4) "SEPIA" else "LIGHT" }

@Composable
private fun ReaderOverlay(
    status: ReaderStatus, title: String, controlsVisible: Boolean, tocVisible: Boolean,
    searchVisible: Boolean, appearanceVisible: Boolean, fontSize: Float, isPdf: Boolean, palette: ReaderPalette,
    searchQuery: String, searchResults: List<Locator>, searchAvailable: Boolean, pageLabel: String,
    toc: List<org.readium.r2.shared.publication.Link>, bookmarks: List<ReaderBookmark>, canBookmark: Boolean,
    reduceMotion: Boolean, onToggleControls: () -> Unit, onClosePanel: () -> Unit, onBack: () -> Unit, onContents: () -> Unit,
    onSearch: () -> Unit, onSearchQuery: (String) -> Unit, onSearchSubmit: () -> Unit,
    onAppearance: () -> Unit, onFontSize: (Float) -> Unit, onPalette: (ReaderPalette) -> Unit,
    onSelectLink: (org.readium.r2.shared.publication.Link) -> Unit, onBookmark: () -> Unit,
    onOpenBookmark: (String) -> Unit, onRemoveBookmark: (String) -> Unit,
    onOpenSearchResult: (Locator) -> Unit
) {
    Box(Modifier.fillMaxSize()) {
        when (status) {
            ReaderStatus.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            ReaderStatus.Error -> Text(stringResource(R.string.reader_load_error), Modifier.align(Alignment.Center).padding(24.dp))
            ReaderStatus.Ready -> Box(Modifier.fillMaxSize())
        }
        if (status == ReaderStatus.Ready) {
            AnimatedVisibility(visible = controlsVisible, enter = if (reduceMotion) EnterTransition.None else fadeIn(), exit = if (reduceMotion) ExitTransition.None else fadeOut()) {
                Column(Modifier.fillMaxWidth().align(Alignment.TopCenter).background(MaterialTheme.colorScheme.surface.copy(alpha = .92f)).padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onBack) { Text(stringResource(R.string.back)) }
                        Text(title, Modifier.weight(1f), maxLines = 1)
                        TextButton(onClick = onToggleControls) { Text(stringResource(R.string.close_reader_controls)) }
                    }
                }
                Row(Modifier.fillMaxWidth().align(Alignment.BottomCenter).background(MaterialTheme.colorScheme.surface.copy(alpha = .92f)).padding(12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    Text(pageLabel, Modifier.align(Alignment.CenterVertically))
                    TextButton(onClick = onContents) { Text(stringResource(R.string.reader_contents)) }
                    TextButton(onClick = onSearch) { Text(stringResource(R.string.reader_search)) }
                    TextButton(onClick = onBookmark, enabled = canBookmark) { Text(stringResource(R.string.reader_bookmark)) }
                    TextButton(onClick = onAppearance) { Text(stringResource(R.string.appearance)) }
                }
            }
        }
        if (tocVisible) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .32f)).clickable(onClick = onClosePanel))
            ReaderContents(toc, bookmarks, onSelectLink, onOpenBookmark, onRemoveBookmark, onClosePanel, Modifier.align(Alignment.BottomCenter))
        }
        if (searchVisible) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .32f)).clickable(onClick = onClosePanel))
            ReaderSearch(searchQuery, searchResults, searchAvailable, onSearchQuery, onSearchSubmit, onOpenSearchResult, onClosePanel, Modifier.align(Alignment.BottomCenter))
        }
        if (appearanceVisible) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .32f)).clickable(onClick = onClosePanel))
            ReaderAppearance(fontSize, isPdf, palette, onFontSize, onPalette, onClosePanel, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun ReaderContents(toc: List<org.readium.r2.shared.publication.Link>, bookmarks: List<ReaderBookmark>, onSelect: (org.readium.r2.shared.publication.Link) -> Unit, onBookmark: (String) -> Unit, onRemoveBookmark: (String) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val flatToc = remember(toc) { flattenToc(toc) }
    Surface(modifier.fillMaxWidth().fillMaxHeight(.55f), tonalElevation = 8.dp) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reader_contents), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onClose) { Text(stringResource(R.string.close_reader_controls)) }
            }
            androidx.compose.foundation.lazy.LazyColumn {
                items(flatToc.size) { index ->
                    val (link, depth) = flatToc[index]
                    TextButton(onClick = { onSelect(link) }, modifier = Modifier.padding(start = (depth * 16).dp).heightIn(min = 48.dp)) { Text(link.title ?: link.href) }
                }
                items(bookmarks.size) { index ->
                    val item = bookmarks[index]
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onBookmark(item.locatorJson) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(item.title) }
                        TextButton(onClick = { onRemoveBookmark(item.locatorJson) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.remove_bookmark)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderSearch(query: String, results: List<Locator>, available: Boolean, onQuery: (String) -> Unit, onSearch: () -> Unit, onSelect: (Locator) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth().fillMaxHeight(.55f), tonalElevation = 8.dp) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.reader_search), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onClose) { Text(stringResource(R.string.close_reader_controls)) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(query, onQuery, Modifier.weight(1f).heightIn(min = 48.dp), decorationBox = { inner ->
                    if (query.isEmpty()) Text(stringResource(R.string.reader_search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    inner()
                })
                TextButton(onClick = onSearch, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.reader_search_action)) }
            }
            if (!available) Text(stringResource(R.string.reader_search_unavailable))
            else if (results.isEmpty() && query.isNotBlank()) Text(stringResource(R.string.reader_search_empty))
            androidx.compose.foundation.lazy.LazyColumn {
                items(results.size) { index ->
                    val locator = results[index]
                    TextButton(onClick = { onSelect(locator) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(locator.title ?: locator.text.highlight ?: locator.href)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderAppearance(fontSize: Float, isPdf: Boolean, palette: ReaderPalette, onFontSize: (Float) -> Unit, onPalette: (ReaderPalette) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.fillMaxWidth().fillMaxHeight(.45f), tonalElevation = 8.dp) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.appearance), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onClose) { Text(stringResource(R.string.close_reader_controls)) }
            }
            if (isPdf) {
                Text(stringResource(R.string.reader_pdf_appearance_note))
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.font_size, fontSize.toInt()))
                    TextButton(onClick = { onFontSize(-1f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.reader_font_decrease)) }
                    TextButton(onClick = { onFontSize(1f) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.reader_font_increase)) }
                }
                Row(horizontalArrangement = Arrangement.SpaceEvenly) {
                    ReaderPalette.entries.forEach { option ->
                        TextButton(onClick = { onPalette(option) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(when (option) {
                                ReaderPalette.LIGHT -> R.string.theme_light
                                ReaderPalette.SEPIA -> R.string.theme_sepia
                                ReaderPalette.DARK -> R.string.theme_dark
                                ReaderPalette.AMOLED -> R.string.theme_amoled
                            }) + if (palette == option) " ✓" else "")
                        }
                    }
                }
            }
        }
    }
}

private fun flattenToc(links: List<org.readium.r2.shared.publication.Link>): List<Pair<org.readium.r2.shared.publication.Link, Int>> =
    links.flatMap { link -> listOf(link to 0) + flattenToc(link.children).map { it.first to (it.second + 1) } }
