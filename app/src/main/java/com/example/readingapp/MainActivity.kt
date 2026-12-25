package com.example.readingapp

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.readingapp.data.EpubBookParser
import com.example.readingapp.data.LocalBookImporter
import com.example.readingapp.data.cleanupFinalCopy
import com.example.readingapp.data.cleanupImportedBook
import com.example.readingapp.data.catalog.AcquiredFile
import com.example.readingapp.data.catalog.CatalogCapabilities
import com.example.readingapp.data.catalog.CatalogEdition
import com.example.readingapp.data.catalog.CatalogFormats
import com.example.readingapp.data.catalog.CatalogLocation
import com.example.readingapp.data.catalog.CatalogPage
import com.example.readingapp.data.catalog.CatalogPageResult
import com.example.readingapp.data.catalog.CatalogProviderRegistry
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchField
import com.example.readingapp.data.catalog.CatalogDohDns
import com.example.readingapp.data.catalog.CatalogSearchQuery
import com.example.readingapp.data.catalog.CatalogSource
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWorkDetail
import com.example.readingapp.data.catalog.DefaultCatalogRepository
import com.example.readingapp.data.catalog.GutenbergCatalog
import com.example.readingapp.data.catalog.IdentifierScheme
import com.example.readingapp.data.catalog.InternetArchiveCatalog
import com.example.readingapp.data.catalog.LibgenCatalog
import com.example.readingapp.data.catalog.LibgenDisclaimer
import com.example.readingapp.data.catalog.StandardEbooksCatalog
import com.example.readingapp.data.catalog.ZLibraryAuthClient
import com.example.readingapp.data.catalog.ZLibraryCatalog
import com.example.readingapp.data.catalog.ZLibraryParser
import com.example.readingapp.data.catalog.ZLibrarySession
import com.example.readingapp.data.recommendations.BookRating
import com.example.readingapp.data.recommendations.ExternalRecommendation
import com.example.readingapp.data.recommendations.RecommendationStateHolder
import com.example.readingapp.data.recommendations.SubjectNormalizer
import com.example.readingapp.ui.catalog.CatalogDownloadManager
import com.example.readingapp.ui.catalog.CatalogSearchStateHolder
import com.example.readingapp.ui.catalog.DiscoverScreen
import com.example.readingapp.ui.catalog.orderProvidersForMultiSearch
import com.example.readingapp.ui.catalog.GlobalDownloadStatusBar
import com.example.readingapp.ui.catalog.RecommendedBookDownloadScreen
import com.example.readingapp.ui.catalog.recommendationCatalogQuery
import com.example.readingapp.R
import com.example.readingapp.CatalogScreen
import com.example.readingapp.ui.components.CoverBitmapCache
import com.example.readingapp.ui.components.SpinePaletteCache
import com.example.readingapp.ui.detail.BookDetailScreen
import com.example.readingapp.ui.detail.MetadataUiState
import com.example.readingapp.ui.home.HomeScreen
import com.example.readingapp.ui.home.HomeShelfMode
import com.example.readingapp.ui.settings.SettingsScreen
import com.example.readingapp.ui.theme.AppTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { ReadingApp() }
    }
}

@Composable
private fun ReadingApp() {
    val context = LocalContext.current
    val preferences = remember { ReaderPreferences(context) }
    val theme by preferences.appTheme.collectAsState(initial = "system")
    val highContrast by preferences.highContrast.collectAsState(initial = false)
    AppTheme(theme, highContrast) { AppRoot(preferences) }
}

sealed interface CatalogImportEvent {
    data class Imported(val book: Book) : CatalogImportEvent
    data object Failed : CatalogImportEvent
}

/**
 * Defers [DefaultCatalogRepository] + [LibgenCatalog] HTTP/disk-cache creation until Discover
 * or Downloads are actually invoked, keeping cold app startup on Home instant.
 */
private class LazyCatalogRepository(
    initializer: () -> CatalogRepository,
) : CatalogRepository {
    private val delegate by lazy(initializer)
    override fun sources(): List<CatalogSource> = delegate.sources()
    override fun capabilities(sourceId: CatalogSourceId): CatalogCapabilities? = delegate.capabilities(sourceId)
    override suspend fun search(sourceId: CatalogSourceId, query: CatalogSearchQuery, page: CatalogPage?, requestId: String): CatalogResult<CatalogPageResult> =
        delegate.search(sourceId, query, page, requestId)
    override suspend fun resolveWork(sourceId: CatalogSourceId, workId: String, requestId: String): CatalogResult<CatalogWorkDetail> =
        delegate.resolveWork(sourceId, workId, requestId)
    override suspend fun acquire(sourceId: CatalogSourceId, location: CatalogLocation, onProgress: (Long, Long?) -> Unit): CatalogResult<AcquiredFile> =
        delegate.acquire(sourceId, location, onProgress)
    override suspend fun fetchCover(sourceId: CatalogSourceId, coverId: String): ByteArray? =
        delegate.fetchCover(sourceId, coverId)
}

/**
 * Activity-surviving ViewModel that owns the catalog repository, Discover search state,
 * and background download manager so navigating away from a book, switching tabs,
 * opening the reader, or rotating never cancels an active download.
 */
class AppCatalogViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val dao = ReadingDatabase.get(appContext).books()
    private val preferences = ReaderPreferences(appContext)
    private val metadataService = OpenLibraryMetadata(appContext)
    private val libgenAccepted = AtomicBoolean(false)
    private val zlibrarySession = AtomicReference(ZLibrarySession.EMPTY)
    private val enabledProviders = AtomicReference(CatalogProviderRegistry.defaults())
    private val zlibraryAuthClient by lazy { ZLibraryAuthClient() }

    val catalogRepository: CatalogRepository = LazyCatalogRepository {
        DefaultCatalogRepository(
            listOf(
                InternetArchiveCatalog(
                    http = InternetArchiveCatalog.httpClient(),
                    downloadDir = appContext.cacheDir,
                ),
                GutenbergCatalog(
                    http = GutenbergCatalog.httpClient(),
                    downloadDir = appContext.cacheDir,
                ),
                StandardEbooksCatalog(
                    http = StandardEbooksCatalog.httpClient(),
                    downloadDir = appContext.cacheDir,
                ),
                LibgenCatalog(
                    http = LibgenCatalog.httpClient(),
                    downloadDir = appContext.cacheDir,
                    disclaimerAccepted = { libgenAccepted.get() },
                ),
                ZLibraryCatalog(
                    http = ZLibraryCatalog.apiHttpClient(),
                    downloadDir = appContext.cacheDir,
                    sessionProvider = { zlibrarySession.get() },
                    onDownloadCompleted = { refreshZLibraryQuota() },
                ),
            ),
        )
    }

    val discoverSearchHolder: CatalogSearchStateHolder by lazy {
        val session = zlibrarySession.get()
        val quotaExhausted = session.downloadsRemaining == 0
        val desired = enabledProviders.get()
        val ready = catalogRepository.sources()
            .map { it.id }
            .filter { id ->
                id in desired && when (id) {
                    CatalogSourceId.LIBGEN -> libgenAccepted.get()
                    CatalogSourceId.ZLIBRARY -> session.isAuthenticated
                    else -> true
                }
            }
        val orderedReady = orderProvidersForMultiSearch(ready, quotaExhausted)
        val initialSource = orderedReady.firstOrNull() ?: when {
            session.isAuthenticated && !quotaExhausted -> CatalogSourceId.ZLIBRARY
            libgenAccepted.get() -> CatalogSourceId.LIBGEN
            else -> CatalogSourceId.INTERNET_ARCHIVE
        }
        CatalogSearchStateHolder(
            repository = catalogRepository,
            scope = viewModelScope,
            sourceId = initialSource,
            initialLanguage = "es",
            initialSearchAll = orderedReady.size > 1,
            initialMultiSearchSources = orderedReady,
        )
    }

    private fun refreshZLibraryQuota() {
        val current = zlibrarySession.get()
        if (!current.isAuthenticated) return
        viewModelScope.launch {
            val res = runCatching { zlibraryAuthClient.fetchProfile(current) }.getOrNull()
            if (res is ZLibraryParser.ZLibraryAuthResult.Success) {
                val today = res.session.downloadsToday
                val limit = res.session.downloadsLimit
                if (today != null && limit != null) {
                    preferences.updateZLibraryQuota(today, limit)
                }
            }
        }
    }

    val recommendationHolder = RecommendationStateHolder(
        dao = dao,
        metadataService = metadataService,
        scope = viewModelScope,
    )

    private val _events = MutableSharedFlow<CatalogImportEvent>(extraBufferCapacity = 8)
    val events = _events.asSharedFlow()

    val downloadManager = CatalogDownloadManager(
        repository = catalogRepository,
        scope = viewModelScope,
        onImport = { acquired, edition ->
            try {
                val imported = importDownloadedBook(
                    context = appContext,
                    dao = dao,
                    acquired = acquired,
                    edition = edition,
                    catalogRepository = catalogRepository,
                    metadataService = metadataService,
                )
                acquired.file.delete()
                _events.tryEmit(CatalogImportEvent.Imported(imported))
                imported
            } catch (c: kotlinx.coroutines.CancellationException) {
                acquired.file.delete()
                throw c
            } catch (_: Exception) {
                acquired.file.delete()
                _events.tryEmit(CatalogImportEvent.Failed)
                null
            }
        },
    )

    fun setLibgenAccepted(accepted: Boolean) {
        libgenAccepted.set(accepted)
    }

    fun setZLibrarySession(session: ZLibrarySession) {
        zlibrarySession.set(session)
    }

    fun setEnabledProviders(providers: Set<CatalogSourceId>) {
        enabledProviders.set(providers)
    }
}

private enum class Destination { HOME, LIBRARY, DISCOVER, SETTINGS }

@Composable
private fun AppRoot(
    preferences: ReaderPreferences,
    catalogVm: AppCatalogViewModel = viewModel(),
) {
    val context = LocalContext.current
    val dao = remember { ReadingDatabase.get(context).books() }
    LaunchedEffect(context) {
        SpinePaletteCache.warmUp(context)
    }
    val booksState by dao.observeAll().collectAsState(initial = null)
    val isLibraryLoading = booksState == null
    val books = booksState.orEmpty()
    val attemptedPageBackfillIds = remember { mutableSetOf<String>() }
    LaunchedEffect(books) {
        val missingPages = books.filter { it.pageCount == null && it.id !in attemptedPageBackfillIds }
        if (missingPages.isEmpty()) return@LaunchedEffect
        missingPages.forEach { attemptedPageBackfillIds.add(it.id) }
        withContext(SpinePaletteCache.extractionDispatcher) {
            delay(700L)
            for (book in missingPages) {
                val file = File(book.filePath)
                if (!file.isFile) continue
                val computed = if (book.format.equals("pdf", ignoreCase = true)) {
                    com.example.readingapp.data.PdfCoverExtractor.extractPageCount(file)
                } else {
                    EpubBookParser.estimatePageCount(file)
                }
                if (computed != null && computed > 0) {
                    dao.updatePageCount(book.id, computed)
                }
            }
        }
    }
    val hideFinished by preferences.hideFinished.collectAsState(initial = false)
    val reduceMotion by preferences.reduceMotion.collectAsState(initial = false)
    val homeLayout by preferences.homeLayout.collectAsState(initial = "covers")
    val homeShelfModePref by preferences.homeShelfMode.collectAsState(initial = HomeShelfMode.MAIN.prefValue)
    val homeShelfMode = remember(homeShelfModePref) { HomeShelfMode.fromPref(homeShelfModePref) }
    val providerSelection by preferences.catalogProviders.collectAsState(initial = CatalogProviderRegistry.decode(null))
    val libgenDisclaimer by preferences.libgenDisclaimer.collectAsState(initial = LibgenDisclaimer.NOT_ACCEPTED)
    val zlibrarySession by preferences.zlibrarySession.collectAsState(initial = ZLibrarySession.EMPTY)
    val catalogDohEnabled by preferences.catalogDohEnabled.collectAsState(initial = true)
    val zlibraryReady = zlibrarySession.isAuthenticated
    val zlibraryQuotaExhausted = zlibrarySession.downloadsRemaining == 0
    SideEffect {
        catalogVm.setLibgenAccepted(libgenDisclaimer.isAccepted)
        catalogVm.setZLibrarySession(zlibrarySession)
        catalogVm.setEnabledProviders(providerSelection.desired)
        CatalogDohDns.setGlobalEnabled(catalogDohEnabled)
    }
    var settingsInitialSection by rememberSaveable { mutableStateOf<String?>(null) }
    val service = remember(context) { OpenLibraryMetadata(context) }
    val catalogRepository = catalogVm.catalogRepository
    val recommendationHolder = catalogVm.recommendationHolder
    val recommendationState by recommendationHolder.uiState.collectAsState()
    val downloadManager = catalogVm.downloadManager
    val downloadTasks by downloadManager.tasks.collectAsState()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val metadataStates = remember { mutableStateMapOf<String, MetadataUiState>() }
    val metadataJobs = remember { mutableMapOf<String, kotlinx.coroutines.Job>() }
    var selected by remember { mutableStateOf<Book?>(null) }
    var selectedExternalRec by remember { mutableStateOf<ExternalRecommendation?>(null) }
    var destination by rememberSaveable { mutableStateOf(Destination.HOME) }
    var isImportingLocal by remember { mutableStateOf(false) }
    var isDetectingGenres by remember { mutableStateOf(false) }
    var openingBookId by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                openingBookId = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            isImportingLocal = true
            val imported = try {
                importLocalBook(context, dao, uri)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                snackbar.showSnackbar(context.getString(R.string.add_book_error))
                return@launch
            } finally {
                isImportingLocal = false
            }
            snackbar.showSnackbar(context.getString(R.string.import_started))
            enrichMetadata(imported, service, dao, metadataStates, metadataJobs, scope)
        }
    }
    fun openReader(book: Book) {
        openingBookId = book.id
        scope.launch {
            dao.markOpened(book.id, System.currentTimeMillis())
        }
        scope.launch {
            delay(1_400L)
            if (openingBookId == book.id) openingBookId = null
        }
        context.startActivity(
            android.content.Intent(context, com.example.readingapp.ui.reader.BookReaderActivity::class.java)
                .putExtra(com.example.readingapp.ui.reader.BookReaderActivity.EXTRA_BOOK_ID, book.id),
        )
    }

    LaunchedEffect(catalogVm) {
        catalogVm.events.collect { event ->
            when (event) {
                is CatalogImportEvent.Imported -> {
                    val imported = event.book
                    val missingExtra = imported.coverPath.isNullOrBlank() ||
                        imported.description.isNullOrBlank() ||
                        imported.publisher.isNullOrBlank() ||
                        imported.year.isNullOrBlank() ||
                        imported.isbn.isNullOrBlank() ||
                        imported.subjects.isNullOrBlank()
                    if (missingExtra) {
                        enrichMetadata(imported, service, dao, metadataStates, metadataJobs, scope)
                    }
                    scope.launch {
                        val res = snackbar.showSnackbar(
                            message = context.getString(R.string.catalog_import_success),
                            actionLabel = context.getString(R.string.catalog_read_now),
                            duration = SnackbarDuration.Long,
                        )
                        if (res == SnackbarResult.ActionPerformed) {
                            openReader(imported)
                        }
                    }
                }
                CatalogImportEvent.Failed -> {
                    scope.launch {
                        snackbar.showSnackbar(context.getString(R.string.add_book_error))
                    }
                }
            }
        }
    }

    fun deleteBook(book: Book) {
        metadataJobs.remove(book.id)?.cancel()
        metadataStates.remove(book.id)
        if (selected?.id == book.id) selected = null
        scope.launch {
            withContext(Dispatchers.IO) {
                dao.deleteById(book.id)
                cleanupImportedBook(book)
            }
            CoverBitmapCache.evictLocal(book.coverPath)
            SpinePaletteCache.evict(book.coverPath, book.filePath)
            snackbar.showSnackbar(context.getString(R.string.detail_deleted_snackbar))
        }
    }

    val current = selected?.let { saved -> books.firstOrNull { it.id == saved.id } ?: saved }
    var lastShownDetailBook by remember { mutableStateOf<Book?>(null) }
    if (current != null) lastShownDetailBook = current
    val activeExternalRec = selectedExternalRec
    var lastShownExternalRec by remember { mutableStateOf<ExternalRecommendation?>(null) }
    if (activeExternalRec != null) lastShownExternalRec = activeExternalRec

    BackHandler(selected != null || selectedExternalRec != null || destination != Destination.HOME) {
        when {
            selected != null -> selected = null
            selectedExternalRec != null -> selectedExternalRec = null
            else -> destination = Destination.HOME
        }
    }
    val openPicker = { picker.launch(arrayOf("application/epub+zip", "application/pdf")) }
    Box(Modifier.fillMaxSize()) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }, bottomBar = {
            Column {
                GlobalDownloadStatusBar(
                    tasks = downloadTasks,
                    onReadNow = { openReader(it) },
                    onRetry = { downloadManager.retry(it) },
                    onCancel = { downloadManager.cancel(it) },
                    onDismissBanner = { downloadManager.dismissBanner(it) },
                    onClearFinished = { downloadManager.clearFinished() },
                )
                NavigationBar {
                    listOf(Destination.HOME to Icons.Filled.Home, Destination.LIBRARY to null,
                        Destination.DISCOVER to Icons.Filled.Search, Destination.SETTINGS to Icons.Filled.Settings).forEach { (route, icon) ->
                        val label = stringResource(when (route) {
                            Destination.HOME -> R.string.nav_home; Destination.LIBRARY -> R.string.nav_library
                            Destination.DISCOVER -> R.string.nav_discover; Destination.SETTINGS -> R.string.nav_settings
                        })
                        NavigationBarItem(destination == route, { destination = route }, icon = { if (route == Destination.LIBRARY) Icon(painterResource(R.drawable.ic_library), label) else Icon(icon!!, label) },
                            label = { Text(label) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
            }
        }, floatingActionButton = {
            if ((destination == Destination.HOME || destination == Destination.LIBRARY) && !isLibraryLoading && books.isNotEmpty()) {
                FloatingActionButton(onClick = openPicker) {
                    Icon(Icons.Filled.Add, stringResource(R.string.add_books))
                }
            }
        }) { padding ->
            AnimatedContent(destination, transitionSpec = {
                if (reduceMotion) EnterTransition.None togetherWith ExitTransition.None else fadeIn(tween(180)) togetherWith fadeOut(tween(140))
            }, label = stringResource(R.string.navigation_transition)) { route ->
                when (route) {
                    Destination.HOME -> {
                        val visibleBooks = remember(books, hideFinished) {
                            books.filterNot { hideFinished && readingStatus(it) == ReadingStatus.FINISHED }
                        }
                        HomeScreen(
                            books = visibleBooks,
                            onSelect = { selected = it },
                            onContinueReading = { openReader(it) },
                            onImport = openPicker,
                            onOpenDiscover = { destination = Destination.DISCOVER },
                            onOpenLibrary = { destination = Destination.LIBRARY },
                            reduceMotion = reduceMotion,
                            isLoading = isLibraryLoading,
                            isImporting = isImportingLocal,
                            isDetectingGenres = isDetectingGenres,
                            openingBookId = openingBookId,
                            homeLayout = homeLayout,
                            onToggleHomeLayout = {
                                val next = if (homeLayout == "covers") "spines" else "covers"
                                scope.launch { preferences.setHomeLayout(next) }
                            },
                            homeShelfMode = homeShelfMode,
                            onSelectHomeShelfMode = { mode ->
                                scope.launch { preferences.setHomeShelfMode(mode.prefValue) }
                            },
                            onDetectMissingGenres = { missing ->
                                if (!isDetectingGenres && missing.isNotEmpty()) {
                                    isDetectingGenres = true
                                    scope.launch {
                                        try {
                                            for (target in missing.take(8)) {
                                                enrichMetadata(target, service, dao, metadataStates, metadataJobs, scope)
                                                metadataJobs[target.id]?.join()
                                            }
                                        } finally {
                                            isDetectingGenres = false
                                        }
                                    }
                                }
                            },
                            localRecommendations = recommendationState.localRecommendations,
                            externalRecommendations = recommendationState.externalRecommendations,
                            externalRecommendationsStatus = recommendationState.externalStatus,
                            loadExternalCover = recommendationHolder::loadExternalCover,
                            onSelectExternalRecommendation = { rec ->
                                selectedExternalRec = rec
                            },
                            onDismissExternalRecommendation = recommendationHolder::dismissExternal,
                            onRefreshExternalRecommendations = recommendationHolder::refreshExternal,
                            modifier = Modifier.padding(padding),
                        )
                    }
                    Destination.LIBRARY -> CatalogScreen(
                        books = books,
                        onSelect = { selected = it },
                        discover = false,
                        modifier = Modifier.padding(padding),
                        preferences = preferences,
                        onImport = openPicker,
                        onOpenDiscover = { destination = Destination.DISCOVER },
                    )
                    Destination.DISCOVER -> DiscoverScreen(
                        repository = catalogRepository,
                        enabledProviders = providerSelection.desired,
                        libgenDisclaimerAccepted = libgenDisclaimer.isAccepted,
                        onAcceptLibgenDisclaimer = {
                            scope.launch {
                                preferences.acceptLibgenDisclaimer()
                                preferences.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
                            }
                        },
                        zlibraryAuthenticated = zlibraryReady,
                        zlibraryQuotaExhausted = zlibraryQuotaExhausted,
                        onOpenProviderSettings = {
                            settingsInitialSection = "providers"
                            destination = Destination.SETTINGS
                        },
                        onOpenBook = { book ->
                            destination = Destination.LIBRARY
                            selected = book
                        },
                        onReadNow = { book -> openReader(book) },
                        libraryBooks = books,
                        sharedSearchHolder = catalogVm.discoverSearchHolder,
                        downloadManager = downloadManager,
                        externalRecommendations = recommendationState.externalRecommendations,
                        externalRecommendationsStatus = recommendationState.externalStatus,
                        loadExternalCover = recommendationHolder::loadExternalCover,
                        onSelectExternalRecommendation = { rec ->
                            selectedExternalRec = rec
                        },
                        onDismissExternalRecommendation = recommendationHolder::dismissExternal,
                        onRefreshExternalRecommendations = recommendationHolder::refreshExternal,
                        onImport = { _, _ -> null },
                        modifier = Modifier.padding(padding),
                    )
                    Destination.SETTINGS -> SettingsScreen(
                        onBack = { destination = Destination.HOME },
                        modifier = Modifier.padding(padding),
                        preferences = preferences,
                        initialSection = settingsInitialSection,
                        onConsumeInitialSection = { settingsInitialSection = null },
                    )
                }
            }
        }

        // Smooth overlay for Book Detail so Home scroll position stays preserved and Back is instant.
        AnimatedVisibility(
            visible = current != null,
            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(200)) + scaleIn(tween(220), initialScale = 0.96f),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.96f),
        ) {
            val detailBook = current ?: lastShownDetailBook
            if (detailBook != null) {
                val hasSavedMetadata = !detailBook.coverPath.isNullOrBlank() ||
                    !detailBook.description.isNullOrBlank() ||
                    !detailBook.publisher.isNullOrBlank() ||
                    !detailBook.isbn.isNullOrBlank()
                val detailMetadataState = metadataStates[detailBook.id]
                    ?: if (hasSavedMetadata) MetadataUiState.AVAILABLE else MetadataUiState.IDLE
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    BookDetailScreen(
                        book = detailBook,
                        metadataState = detailMetadataState,
                        onBack = { selected = null },
                        onOpen = { openReader(detailBook) },
                        onSaved = { scope.launch { dao.setSaved(detailBook.id, it) } },
                        onFinished = { scope.launch { dao.updateProgress(detailBook.id, if (it) 1f else 0f) } },
                        onDelete = { deleteBook(detailBook) },
                        onRetryMetadata = { enrichMetadata(detailBook, service, dao, metadataStates, metadataJobs, scope) },
                        onRatingChange = { rating ->
                            val normalized = BookRating.normalize(rating)
                            val ratedAt = if (normalized == BookRating.NONE) null else System.currentTimeMillis()
                            scope.launch { dao.updateRating(detailBook.id, normalized, ratedAt) }
                        },
                        reduceMotion = reduceMotion,
                        isOpening = openingBookId == detailBook.id,
                    )
                    GlobalDownloadStatusBar(
                        tasks = downloadTasks,
                        onReadNow = { openReader(it) },
                        onRetry = { downloadManager.retry(it) },
                        onCancel = { downloadManager.cancel(it) },
                        onDismissBanner = { downloadManager.dismissBanner(it) },
                        onClearFinished = { downloadManager.clearFinished() },
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = activeExternalRec != null && current == null,
            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(200)) + scaleIn(tween(220), initialScale = 0.96f),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.96f),
        ) {
            val recItem = activeExternalRec ?: lastShownExternalRec
            if (recItem != null) {
                val existingMatch = remember(recItem, books) {
                    val targetTitle = SubjectNormalizer.normalizeTitleForMatch(recItem.title)
                    books.firstOrNull { book ->
                        (recItem.workKey != null && book.openLibraryWorkKey == recItem.workKey) ||
                            SubjectNormalizer.normalizeTitleForMatch(book.title) == targetTitle
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    RecommendedBookDownloadScreen(
                        recommendation = recItem,
                        repository = catalogRepository,
                        libgenDisclaimerAccepted = libgenDisclaimer.isAccepted,
                        zlibraryAuthenticated = zlibraryReady,
                        existingLibraryBook = existingMatch,
                        downloadManager = downloadManager,
                        downloadTasks = downloadTasks,
                        loadCover = recommendationHolder::loadExternalCover,
                        preferredLanguage = catalogVm.discoverSearchHolder.state.value.selectedLanguage ?: "es",
                        onAcceptLibgenDisclaimer = {
                            scope.launch {
                                preferences.acceptLibgenDisclaimer()
                                preferences.setCatalogProviderEnabled(CatalogSourceId.LIBGEN, true)
                            }
                        },
                        onOpenProviderSettings = {
                            selectedExternalRec = null
                            settingsInitialSection = "providers"
                            destination = Destination.SETTINGS
                        },
                        onOpenBook = { book ->
                            selectedExternalRec = null
                            destination = Destination.LIBRARY
                            selected = book
                        },
                        onReadNow = { book -> openReader(book) },
                        onSearchInCatalog = {
                            selectedExternalRec = null
                            destination = Destination.DISCOVER
                            val currentSource = catalogVm.discoverSearchHolder.state.value.selectedSourceId
                            val currentBlocked = (currentSource == CatalogSourceId.LIBGEN && !libgenDisclaimer.isAccepted) ||
                                (currentSource == CatalogSourceId.ZLIBRARY && !zlibraryReady)
                            if (currentBlocked) {
                                val fallback = when {
                                    zlibraryReady -> CatalogSourceId.ZLIBRARY
                                    libgenDisclaimer.isAccepted -> CatalogSourceId.LIBGEN
                                    else -> CatalogSourceId.INTERNET_ARCHIVE
                                }
                                catalogVm.discoverSearchHolder.selectSource(fallback, autoSearch = false)
                            }
                            catalogVm.discoverSearchHolder.submitInField(
                                CatalogSearchField.ALL,
                                recommendationCatalogQuery(recItem),
                            )
                        },
                        onBack = { selectedExternalRec = null },
                    )
                    GlobalDownloadStatusBar(
                        tasks = downloadTasks,
                        onReadNow = { openReader(it) },
                        onRetry = { downloadManager.retry(it) },
                        onCancel = { downloadManager.cancel(it) },
                        onDismissBanner = { downloadManager.dismissBanner(it) },
                        onClearFinished = { downloadManager.clearFinished() },
                        modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
                    )
                }
            }
        }
    }
}

private fun enrichMetadata(book: Book, service: OpenLibraryMetadata, dao: BookDao,
                           states: MutableMap<String, MetadataUiState>, jobs: MutableMap<String, kotlinx.coroutines.Job>,
                           scope: kotlinx.coroutines.CoroutineScope) {
    jobs.remove(book.id)?.cancel()
    states[book.id] = MetadataUiState.PENDING
    jobs[book.id] = scope.launch {
        try {
            val metadata = service.enrich(book)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (metadata == null) { states[book.id] = MetadataUiState.UNAVAILABLE; return@launch }
            val cover = if (book.coverPath.isNullOrBlank()) service.cacheCover(metadata.coverUrl, book.id) else null
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val merged = mergeMetadata(
                BookMetadata(
                    title = book.title,
                    author = book.author,
                    isbn = book.isbn,
                    coverUrl = book.coverPath,
                    publisher = book.publisher,
                    description = book.description,
                    year = book.year,
                    subjects = SubjectNormalizer.decodeSubjects(book.subjects),
                    language = book.language,
                    workKey = book.openLibraryWorkKey,
                    authorKey = book.openLibraryAuthorKey,
                    pageCount = book.pageCount,
                ),
                metadata,
            )
            // Prefer authoritative remote page count for EPUBs when available; keep exact local page count for PDFs.
            val resolvedPageCount = if (book.format.equals("pdf", ignoreCase = true)) {
                book.pageCount ?: metadata.pageCount
            } else {
                metadata.pageCount?.takeIf { it > 0 } ?: merged.pageCount
            }
            dao.enrich(
                id = book.id,
                title = merged.title ?: book.title,
                author = merged.author ?: book.author,
                isbn = merged.isbn,
                publisher = metadata.publisher,
                description = metadata.description,
                year = metadata.year,
                coverPath = cover,
                subjects = SubjectNormalizer.encodeSubjects(merged.subjects),
                language = merged.language,
                openLibraryWorkKey = merged.workKey,
                openLibraryAuthorKey = merged.authorKey,
                pageCount = resolvedPageCount,
            )
            if (resolvedPageCount != null && resolvedPageCount > 0 && resolvedPageCount != book.pageCount) {
                dao.updatePageCount(book.id, resolvedPageCount)
            }
            states[book.id] = MetadataUiState.AVAILABLE
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { states[book.id] = MetadataUiState.UNAVAILABLE }
    }
}

private suspend fun importLocalBook(context: Context, dao: BookDao, uri: Uri): Book {
    val (displayName, mimeType) = withContext(Dispatchers.IO) {
        val name = context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
        }.orEmpty()
        name to context.contentResolver.getType(uri)
    }
    return LocalBookImporter.import(
        targetDir = context.filesDir,
        displayName = displayName,
        mimeType = mimeType,
        openStream = {
            requireNotNull(context.contentResolver.openInputStream(uri)) {
                "Unable to open book input stream"
            }
        },
        persist = dao::put,
    )
}

/**
 * Imports a provider-acquired EPUB or PDF transactionally: validates the source,
 * copies it to permanent storage, parses EPUB metadata/cover when applicable,
 * then commits via the DAO. The permanent file and any extracted cover are
 * retained only when [BookDao.put] succeeds; any cancellation, validation,
 * copy, or DAO failure removes them. The temporary acquired file is owned by
 * the caller.
 */
private suspend fun importDownloadedBook(
    context: Context,
    dao: BookDao,
    acquired: AcquiredFile,
    edition: CatalogEdition,
    catalogRepository: com.example.readingapp.data.catalog.CatalogRepository,
    metadataService: OpenLibraryMetadata,
): Book {
    var prepared = withContext(Dispatchers.IO) { prepareDownloadedBook(context, acquired, edition) }
    try {
        if (prepared.coverPath.isNullOrBlank() && !edition.coverId.isNullOrBlank()) {
            val coverBytes = withTimeoutOrNull(1_500L) {
                catalogRepository.fetchCover(edition.sourceId, edition.coverId)
            }
            val cachedCover = metadataService.saveCoverBytes(coverBytes, prepared.id)
            if (cachedCover != null) {
                prepared = prepared.copy(coverPath = cachedCover)
            }
        }
        if (prepared.coverPath.isNullOrBlank() && prepared.format.equals("pdf", ignoreCase = true)) {
            val renderedCover = withContext(Dispatchers.IO) {
                com.example.readingapp.data.PdfCoverExtractor.extractFirstPageCover(File(prepared.filePath))
            }
            if (renderedCover != null) {
                prepared = prepared.copy(coverPath = renderedCover)
            }
        }
        dao.put(prepared)
        return prepared
    } catch (c: kotlinx.coroutines.CancellationException) {
        withContext(NonCancellable + Dispatchers.IO) { cleanupImportedBook(prepared) }
        throw c
    } catch (e: Exception) {
        withContext(NonCancellable + Dispatchers.IO) { cleanupImportedBook(prepared) }
        throw e
    }
}

/** Copies, validates, and parses the downloaded EPUB/PDF into a permanent [Book]. Throws on any failure. */
private fun prepareDownloadedBook(context: Context, acquired: AcquiredFile, edition: CatalogEdition): Book {
    val isPdf = acquired.mediaType == CatalogFormats.PDF
    val format = if (isPdf) "pdf" else "epub"
    val file = File(context.filesDir, "${UUID.randomUUID()}.$format")
    val editionIsbn = edition.identifiers.firstOrNull {
        it.scheme == IdentifierScheme.ISBN_13 || it.scheme == IdentifierScheme.ISBN_10 || it.scheme == IdentifierScheme.ISBN
    }?.value
    val editionLanguage = edition.languages.firstNotNullOfOrNull(SubjectNormalizer::normalizeLanguage)
    try {
        if (isPdf) {
            LocalBookImporter.requireValidPdf(acquired.file)
            acquired.file.copyTo(file, overwrite = true)
            val title = edition.title.takeIf(String::isNotBlank) ?: file.nameWithoutExtension
            val author = edition.authors.joinToString(", ") { it.name }.ifBlank { "" }
            return Book(
                id = file.nameWithoutExtension,
                title = title,
                author = author,
                filePath = file.absolutePath,
                format = "pdf",
                coverPath = null,
                isbn = editionIsbn,
                publisher = edition.publisher,
                description = edition.description,
                year = edition.year,
                language = editionLanguage,
                pageCount = com.example.readingapp.data.PdfCoverExtractor.extractPageCount(file),
            )
        }
        EpubBookParser.requireValidEpub(acquired.file)
        acquired.file.copyTo(file, overwrite = true)
        // Throws if the copied body is not a readable EPUB, which rejects the import.
        val metadata = EpubBookParser.metadata(file)
        val title = edition.title.takeIf(String::isNotBlank)
            ?: metadata.title.takeIf(String::isNotBlank) ?: file.nameWithoutExtension
        val author = edition.authors.joinToString(", ") { it.name }.ifBlank { null }
            ?: metadata.author.takeIf(String::isNotBlank).orEmpty()
        return Book(
            id = file.nameWithoutExtension,
            title = title,
            author = author,
            filePath = file.absolutePath,
            format = "epub",
            coverPath = metadata.coverPath,
            isbn = metadata.isbn ?: editionIsbn,
            publisher = edition.publisher,
            description = edition.description,
            year = edition.year,
            subjects = SubjectNormalizer.encodeSubjects(metadata.subjects),
            language = metadata.language ?: editionLanguage,
            pageCount = metadata.pageCount,
        )
    } catch (e: Exception) {
        cleanupFinalCopy(file)
        throw e
    }
}
