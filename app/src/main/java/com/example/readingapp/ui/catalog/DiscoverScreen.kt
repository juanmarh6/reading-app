package com.example.readingapp.ui.catalog

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.Book
import com.example.readingapp.R
import com.example.readingapp.data.catalog.*
import com.example.readingapp.data.recommendations.ExternalRecommendation
import com.example.readingapp.data.recommendations.ExternalRecommendationsStatus
import com.example.readingapp.ui.components.CoverBitmapCache
import com.example.readingapp.ui.components.CoverBucket
import com.example.readingapp.ui.components.ExternalRecommendationsSection
import kotlinx.coroutines.launch

private const val DEFAULT_DISCOVER_LANGUAGE = "es"
private const val MULTI_SECTION_PREVIEW_LIMIT = 4

/**
 * External catalog discovery, preview, and acquisition flow backed by LibGen.
 *
 * Mobile-first layout:
 *  - Clean header with quick language indicator pill
 *  - Full-width rounded search bar (pill-style)
 *  - Single compact active-filter pill bar opening an ergonomic Material 3 filter sheet
 *  - Visual 2-column genre showcase grid before a search is submitted
 *  - Rich result rows with book cover, format pill, size, language, and year
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiscoverScreen(
    repository: CatalogRepository,
    onImport: suspend (AcquiredFile, CatalogEdition) -> Book?,
    modifier: Modifier = Modifier,
    enabledProviders: Set<CatalogSourceId> = CatalogProviderRegistry.defaults(),
    libgenDisclaimerAccepted: Boolean = false,
    onAcceptLibgenDisclaimer: () -> Unit = {},
    zlibraryAuthenticated: Boolean = false,
    zlibraryQuotaExhausted: Boolean = false,
    onOpenProviderSettings: () -> Unit = {},
    onOpenBook: (Book) -> Unit = {},
    onReadNow: (Book) -> Unit = onOpenBook,
    libraryBooks: List<Book> = emptyList(),
    sharedSearchHolder: CatalogSearchStateHolder? = null,
    downloadManager: CatalogDownloadManager? = null,
    externalRecommendations: List<ExternalRecommendation> = emptyList(),
    externalRecommendationsStatus: ExternalRecommendationsStatus = ExternalRecommendationsStatus.NO_SIGNALS,
    loadExternalCover: suspend (Int) -> Bitmap? = { null },
    onSelectExternalRecommendation: ((ExternalRecommendation) -> Unit)? = null,
    onDismissExternalRecommendation: (ExternalRecommendation) -> Unit = {},
    onRefreshExternalRecommendations: () -> Unit = {},
) {
    val allSources = remember(repository) { repository.sources() }
    val sourceById = remember(allSources) { allSources.associateBy { it.id } }
    val sourceNamesById = remember(allSources) { allSources.associate { it.id to it.displayName } }
    val visibleSources = remember(allSources, enabledProviders, zlibraryQuotaExhausted) {
        val enabled = allSources.filter {
            it.id in enabledProviders ||
                it.id == CatalogSourceId.LIBGEN ||
                it.id == CatalogSourceId.ZLIBRARY
        }
        val base = if (enabled.isNotEmpty()) enabled else allSources
        orderProvidersForMultiSearch(base.map { it.id }, zlibraryQuotaExhausted)
            .mapNotNull { sourceById[it] }
    }
    fun isSourceReady(id: CatalogSourceId): Boolean = when (id) {
        CatalogSourceId.LIBGEN -> libgenDisclaimerAccepted
        CatalogSourceId.ZLIBRARY -> zlibraryAuthenticated
        else -> true
    }
    val readyMultiSearchIds = remember(visibleSources, enabledProviders, libgenDisclaimerAccepted, zlibraryAuthenticated) {
        val preferred = visibleSources.filter { it.id in enabledProviders && isSourceReady(it.id) }
        val fallback = visibleSources.filter { isSourceReady(it.id) }
        (if (preferred.isNotEmpty()) preferred else fallback).map { it.id }
    }
    val defaultSource = remember(visibleSources, libgenDisclaimerAccepted, zlibraryAuthenticated) {
        visibleSources.firstOrNull { isSourceReady(it.id) } ?: visibleSources.firstOrNull()
    }

    var showLibgenDisclaimer by remember { mutableStateOf(false) }
    var showFiltersSheet by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val holder = remember(sharedSearchHolder, repository, defaultSource?.id) {
        sharedSearchHolder ?: CatalogSearchStateHolder(
            repository = repository,
            scope = scope,
            sourceId = defaultSource?.id ?: CatalogSourceId.INTERNET_ARCHIVE,
            initialLanguage = DEFAULT_DISCOVER_LANGUAGE,
            initialSearchAll = readyMultiSearchIds.size > 1,
            initialMultiSearchSources = readyMultiSearchIds,
        )
    }
    LaunchedEffect(readyMultiSearchIds) {
        holder.updateMultiSearchSources(readyMultiSearchIds)
    }
    val activeDownloadManager = remember(downloadManager, repository) {
        downloadManager ?: CatalogDownloadManager(repository, scope, onImport)
    }
    val downloadTasks by activeDownloadManager.tasks.collectAsState()
    val state by holder.state.collectAsState()
    val activeSourceId = state.selectedSourceId
    val fallbackSources = remember(visibleSources, activeSourceId, libgenDisclaimerAccepted, zlibraryAuthenticated) {
        visibleSources.filter { src ->
            src.id != activeSourceId && isSourceReady(src.id)
        }
    }
    var query by rememberSaveable { mutableStateOf(state.submittedQuery) }
    LaunchedEffect(activeSourceId, state.searchAllProviders, state.submittedQuery) {
        if (state.submittedQuery.isNotBlank() && query != state.submittedQuery) {
            query = state.submittedQuery
        }
    }
    var selectedWork by remember { mutableStateOf<CatalogWork?>(null) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    val libraryIndex = remember(libraryBooks) {
        libraryBooks.associateBy { normalizeLibraryMatchKey(it.title) }
    }

    fun dismissKeyboard() {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    BackHandler(enabled = selectedWork != null) { selectedWork = null }

    val libgenBlocked = !state.searchAllProviders && activeSourceId == CatalogSourceId.LIBGEN && !libgenDisclaimerAccepted
    val zlibraryBlocked = !state.searchAllProviders && activeSourceId == CatalogSourceId.ZLIBRARY && !zlibraryAuthenticated
    val sourceBlocked = libgenBlocked || zlibraryBlocked

    if (showLibgenDisclaimer) {
        LibgenDisclaimerDialog(
            onConfirm = {
                showLibgenDisclaimer = false
                onAcceptLibgenDisclaimer()
            },
            onDismiss = { showLibgenDisclaimer = false },
        )
    }

    val current = selectedWork
    if (current != null) {
        val existingMatch = remember(current.title, libraryIndex) {
            libraryIndex[normalizeLibraryMatchKey(current.title)]
        }
        CatalogWorkDetailScreen(
            work = current,
            repository = repository,
            libgenDisclaimerAccepted = libgenDisclaimerAccepted,
            zlibraryAuthenticated = zlibraryAuthenticated,
            existingLibraryBook = existingMatch,
            downloadManager = activeDownloadManager,
            downloadTasks = downloadTasks,
            onOpenBook = onOpenBook,
            onReadNow = onReadNow,
            onBack = { selectedWork = null },
            modifier = modifier,
        )
        return
    }

    if (showFiltersSheet && !sourceBlocked) {
        DiscoverFiltersSheet(
            selectedLanguage = state.selectedLanguage,
            selectedField = state.selectedField,
            supportedFields = state.supportedFields,
            activeGenreId = if (state.selectedField == CatalogSearchField.GENRE) {
                LibgenGenres.match(state.submittedQuery)?.id
            } else null,
            onSelectLanguage = { lang -> holder.selectLanguage(lang) },
            onSelectField = { field ->
                if (state.selectedField != field) {
                    holder.selectField(field)
                    query = ""
                }
            },
            onSelectGenre = { label ->
                dismissKeyboard()
                query = label
                showFiltersSheet = false
                holder.submitInField(CatalogSearchField.GENRE, label)
            },
            onDismiss = { showFiltersSheet = false },
        )
    }

    val activeGenrePreset = remember(state.selectedField, state.submittedQuery) {
        if (state.selectedField == CatalogSearchField.GENRE) LibgenGenres.match(state.submittedQuery) else null
    }
    val isBrowsingShowcase = state.submittedQuery.isBlank() &&
        !state.loading &&
        state.works.isEmpty() &&
        state.providerSections.isEmpty() &&
        state.errorKind == null

    Surface(
        modifier = Modifier.fillMaxSize().then(modifier),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.nav_discover),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                if (!sourceBlocked) {
                    Surface(
                        onClick = { showFiltersSheet = true },
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = languageLabel(state.selectedLanguage),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            if (visibleSources.size > 1) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (readyMultiSearchIds.size > 1) {
                        item(key = "all_providers") {
                            val selected = state.searchAllProviders
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    dismissKeyboard()
                                    selectedWork = null
                                    holder.selectAllSources(readyMultiSearchIds, autoSearch = true)
                                },
                                label = {
                                    Text(
                                        text = stringResource(R.string.catalog_source_all),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingIcon = if (selected) {
                                    { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                                } else null,
                            )
                        }
                    }
                    items(visibleSources, key = { it.id.value }) { src ->
                        val selected = !state.searchAllProviders && src.id == activeSourceId
                        val chipLabel = if (src.id == CatalogSourceId.ZLIBRARY && zlibraryQuotaExhausted) {
                            "${src.displayName} · ${stringResource(R.string.catalog_zlibrary_no_quota_badge)}"
                        } else {
                            src.displayName
                        }
                        FilterChip(
                            selected = selected,
                            onClick = {
                                dismissKeyboard()
                                selectedWork = null
                                holder.selectSource(src.id, autoSearch = isSourceReady(src.id))
                            },
                            label = {
                                Text(
                                    text = chipLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = if (selected) {
                                { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                        )
                    }
                }
            }

            if (libgenBlocked) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.libgen_disclaimer_required_prompt),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { showLibgenDisclaimer = true },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.libgen_disclaimer_review_action))
                        }
                    }
                }
            } else if (zlibraryBlocked) {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.zlibrary_login_required_prompt),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = onOpenProviderSettings,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.zlibrary_configure_account_action))
                        }
                    }
                }
            } else {
                // Full-width pill search bar with integrated clear & search action.
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextField(
                            value = query,
                            onValueChange = { query = it; holder.onQueryChanged(it) },
                            modifier = Modifier.weight(1f),
                            placeholder = {
                                Text(
                                    stringResource(searchHint(state.selectedField)),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                )
                            },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                disabledContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                focusedTextColor = MaterialTheme.colorScheme.onSurface,
                                unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                                cursorColor = MaterialTheme.colorScheme.primary,
                            ),
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            },
                            trailingIcon = if (query.isNotEmpty()) {
                                {
                                    IconButton(onClick = { query = ""; holder.clear() }) {
                                        Icon(
                                            Icons.Filled.Close,
                                            contentDescription = stringResource(R.string.catalog_clear_search),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            } else null,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (query.isNotBlank()) {
                                    dismissKeyboard()
                                    holder.submit(query)
                                }
                            }),
                        )
                        FilledIconButton(
                            onClick = {
                                dismissKeyboard()
                                holder.submit(query)
                            },
                            enabled = query.isNotBlank(),
                            shape = CircleShape,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                Icons.Filled.Search,
                                contentDescription = stringResource(R.string.catalog_search_action),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                // Compact, unified filter bar: Language, Search Field, Active Genre, Reset.
                Spacer(Modifier.height(10.dp))
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item(key = "filter-language") {
                        DiscoverFilterPill(
                            label = stringResource(R.string.catalog_filter_language_chip, languageLabel(state.selectedLanguage)),
                            active = state.selectedLanguage != null,
                            showDropdown = true,
                            onClick = { showFiltersSheet = true },
                        )
                    }
                    item(key = "filter-field") {
                        DiscoverFilterPill(
                            label = stringResource(R.string.catalog_filter_field_chip, fieldLabel(state.selectedField)),
                            active = state.selectedField != CatalogSearchField.ALL,
                            showDropdown = true,
                            onClick = { showFiltersSheet = true },
                        )
                    }
                    if (activeGenrePreset != null) {
                        item(key = "filter-active-genre") {
                            DiscoverFilterPill(
                                label = genreLabel(activeGenrePreset.id),
                                active = true,
                                showClose = true,
                                onClick = {
                                    query = ""
                                    holder.selectField(CatalogSearchField.ALL)
                                },
                            )
                        }
                    } else if (!isBrowsingShowcase) {
                        item(key = "filter-genres") {
                            DiscoverFilterPill(
                                label = stringResource(R.string.catalog_filter_genres_chip),
                                active = false,
                                showDropdown = true,
                                onClick = { showFiltersSheet = true },
                            )
                        }
                    }
                    if (state.selectedField != CatalogSearchField.ALL || state.selectedLanguage != DEFAULT_DISCOVER_LANGUAGE) {
                        item(key = "filter-reset") {
                            TextButton(
                                onClick = {
                                    query = ""
                                    holder.selectField(CatalogSearchField.ALL)
                                    holder.selectLanguage(DEFAULT_DISCOVER_LANGUAGE)
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) {
                                Text(
                                    stringResource(R.string.catalog_filter_reset),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }

                state.validationError?.let { error ->
                    Text(
                        validationErrorMessage(error),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                state.unsupportedField?.let { field ->
                    Text(
                        stringResource(R.string.catalog_unsupported_field, fieldLabel(field)),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }

                Spacer(Modifier.height(6.dp))

                when {
                    state.searchAllProviders && state.providerSections.isNotEmpty() -> MultiProviderSearchResults(
                        sections = state.providerSections,
                        sourceNames = sourceNamesById,
                        repository = repository,
                        libraryIndex = libraryIndex,
                        downloadTasks = downloadTasks,
                        selectedLanguage = state.selectedLanguage,
                        zlibraryQuotaExhausted = zlibraryQuotaExhausted,
                        onSelectWork = { selectedWork = it },
                        onSeeAllInProvider = { sourceId ->
                            dismissKeyboard()
                            holder.selectSource(sourceId)
                        },
                        onRetryProvider = { sourceId -> holder.retryProvider(sourceId) },
                        onTryAllLanguages = { holder.selectLanguage(null) },
                        modifier = Modifier.weight(1f),
                    )
                    state.loading -> Column(
                        Modifier.fillMaxWidth().weight(1f),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(14.dp))
                        Text(
                            stringResource(R.string.catalog_searching),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.works.isEmpty() && state.errorKind != null -> Column(
                        Modifier.fillMaxWidth().weight(1f).padding(top = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(catalogErrorMessage(state.errorKind!!), color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
                        TextButton(onClick = { holder.retry() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.retry))
                        }
                        if (fallbackSources.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                fallbackSources.take(2).forEach { alt ->
                                    OutlinedButton(
                                        onClick = { holder.selectSource(alt.id) },
                                        modifier = Modifier.heightIn(min = 44.dp),
                                    ) {
                                        Text(stringResource(R.string.catalog_try_other_provider, alt.displayName))
                                    }
                                }
                            }
                        }
                    }
                    state.submittedQuery.isNotBlank() && state.works.isEmpty() -> Column(
                        Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val emptyMsg = if (state.selectedLanguage != null) {
                            stringResource(R.string.catalog_no_results_in_language, languageLabel(state.selectedLanguage))
                        } else {
                            stringResource(R.string.catalog_no_results)
                        }
                        Text(
                            emptyMsg,
                            color = MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center,
                        )
                        if (state.selectedLanguage != null) {
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = { holder.selectLanguage(null) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.catalog_try_all_languages))
                            }
                        }
                        if (fallbackSources.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                fallbackSources.take(2).forEach { alt ->
                                    FilledTonalButton(
                                        onClick = { holder.selectSource(alt.id) },
                                        modifier = Modifier.heightIn(min = 44.dp),
                                    ) {
                                        Text(stringResource(R.string.catalog_try_other_provider, alt.displayName))
                                    }
                                }
                            }
                        }
                    }
                    isBrowsingShowcase -> GenreShowcaseGrid(
                        selectedLanguage = state.selectedLanguage,
                        externalRecommendations = externalRecommendations,
                        externalRecommendationsStatus = externalRecommendationsStatus,
                        loadExternalCover = loadExternalCover,
                        onSelectRecommendation = { rec ->
                            dismissKeyboard()
                            if (onSelectExternalRecommendation != null) {
                                onSelectExternalRecommendation(rec)
                            } else {
                                val searchQuery = recommendationCatalogQuery(rec)
                                query = searchQuery
                                holder.submitInField(CatalogSearchField.ALL, searchQuery)
                            }
                        },
                        onDismissRecommendation = onDismissExternalRecommendation,
                        onRefreshRecommendations = onRefreshExternalRecommendations,
                        modifier = Modifier.weight(1f),
                        onSelectGenre = { label ->
                            dismissKeyboard()
                            query = label
                            holder.submitInField(CatalogSearchField.GENRE, label)
                        },
                    )
                    else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp)) {
                        items(state.works, key = { it.identityKey }) { work ->
                            val inLibrary = libraryIndex.containsKey(normalizeLibraryMatchKey(work.title))
                            val workDownload = downloadTasks.values.firstOrNull {
                                it.sourceId == work.sourceId && it.workId == work.id
                            }
                            CatalogWorkRow(
                                work = work,
                                repository = repository,
                                inLibrary = inLibrary,
                                downloadTask = workDownload,
                            ) { selectedWork = work }
                        }
                        if (state.loadingMore) {
                            item(key = "loading-more") {
                                Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            }
                        } else if (state.errorKind == null && state.nextPage != null) {
                            item(key = "load-more") {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    TextButton(
                                        onClick = { holder.loadMore() },
                                        enabled = !state.loadingMore,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.catalog_load_more))
                                    }
                                }
                            }
                        }
                        if (state.errorKind != null) {
                            item(key = "inline-error") {
                                Column(
                                    Modifier.fillMaxWidth().padding(top = 16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(catalogErrorMessage(state.errorKind!!), color = MaterialTheme.colorScheme.onBackground)
                                    TextButton(onClick = { holder.retry() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.retry))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverFilterPill(
    label: String,
    active: Boolean,
    showDropdown: Boolean = false,
    showClose: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        contentColor = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(
            width = 1.dp,
            color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (showClose) {
                Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(15.dp))
            } else if (showDropdown) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/** Builds a concise catalog search query from an external recommendation. */
internal fun recommendationCatalogQuery(rec: ExternalRecommendation): String {
    val cleanTitle = rec.title.substringBefore(':').substringBefore('(').trim().ifBlank { rec.title.trim() }
    val cleanAuthor = rec.author.trim()
    return if (cleanAuthor.isBlank()) cleanTitle else "$cleanTitle $cleanAuthor"
}

/**
 * Renders progressive per-provider result sections for multi-provider ("Todos") search.
 * Fast providers paint immediately while slower ones display an inline spinner; failed
 * providers stay isolated with a per-section retry action and zero-result providers
 * collapse into a quiet footer line so vertical space stays focused on real matches.
 */
@Composable
private fun MultiProviderSearchResults(
    sections: List<ProviderSearchSection>,
    sourceNames: Map<CatalogSourceId, String>,
    repository: CatalogRepository,
    libraryIndex: Map<String, Book>,
    downloadTasks: Map<String, CatalogDownloadTask>,
    selectedLanguage: String?,
    zlibraryQuotaExhausted: Boolean,
    onSelectWork: (CatalogWork) -> Unit,
    onSeeAllInProvider: (CatalogSourceId) -> Unit,
    onRetryProvider: (CatalogSourceId) -> Unit,
    onTryAllLanguages: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeSections = remember(sections) {
        sections.filter { it.loading || it.works.isNotEmpty() || it.errorKind != null }
    }
    val emptyFinishedSections = remember(sections) {
        sections.filter { !it.loading && it.works.isEmpty() && it.errorKind == null && !it.unsupportedField }
    }

    if (activeSections.isEmpty()) {
        Column(
            modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val emptyMsg = if (selectedLanguage != null) {
                stringResource(R.string.catalog_no_results_in_language, languageLabel(selectedLanguage))
            } else {
                stringResource(R.string.catalog_no_results)
            }
            Text(
                text = emptyMsg,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            if (selectedLanguage != null) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = onTryAllLanguages,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.catalog_try_all_languages))
                }
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
    ) {
        activeSections.forEachIndexed { sectionIndex, section ->
            val providerName = sourceNames[section.sourceId] ?: section.sourceId.value
            val isZlibNoQuota = section.sourceId == CatalogSourceId.ZLIBRARY && zlibraryQuotaExhausted
            val hasMore = section.works.size > MULTI_SECTION_PREVIEW_LIMIT || section.nextPage != null

            item(key = "section-header:${section.sourceId.value}") {
                if (sectionIndex > 0) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = providerName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (section.works.isNotEmpty()) {
                            val countText = if (section.nextPage != null) "${section.works.size}+" else "${section.works.size}"
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = countText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                        if (isZlibNoQuota) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Text(
                                    text = stringResource(R.string.catalog_zlibrary_no_quota_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    if (!section.loading && hasMore) {
                        TextButton(
                            onClick = { onSeeAllInProvider(section.sourceId) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 36.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.catalog_section_see_all),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }

            if (section.loading && section.works.isEmpty()) {
                item(key = "section-loading:${section.sourceId.value}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = stringResource(R.string.catalog_section_searching, providerName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (section.errorKind != null && section.works.isEmpty()) {
                item(key = "section-error:${section.sourceId.value}") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = catalogErrorMessage(section.errorKind),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onRetryProvider(section.sourceId) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(stringResource(R.string.retry))
                            }
                        }
                    }
                }
            } else {
                val previewWorks = section.works.take(MULTI_SECTION_PREVIEW_LIMIT)
                items(previewWorks, key = { it.identityKey }) { work ->
                    val inLibrary = libraryIndex.containsKey(normalizeLibraryMatchKey(work.title))
                    val workDownload = downloadTasks.values.firstOrNull {
                        it.sourceId == work.sourceId && it.workId == work.id
                    }
                    CatalogWorkRow(
                        work = work,
                        repository = repository,
                        inLibrary = inLibrary,
                        downloadTask = workDownload,
                    ) { onSelectWork(work) }
                }
            }
        }

        if (emptyFinishedSections.isNotEmpty()) {
            item(key = "section-empty-footer") {
                val names = emptyFinishedSections.joinToString(", ") { sec ->
                    sourceNames[sec.sourceId] ?: sec.sourceId.value
                }
                Text(
                    text = stringResource(R.string.catalog_section_empty_providers, names),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                )
            }
        }
    }
}

/** 2-column editorial genre showcase displayed when the user opens Discover before searching. */
@Composable
private fun GenreShowcaseGrid(
    selectedLanguage: String?,
    externalRecommendations: List<ExternalRecommendation>,
    externalRecommendationsStatus: ExternalRecommendationsStatus,
    loadExternalCover: suspend (Int) -> Bitmap?,
    onSelectRecommendation: (ExternalRecommendation) -> Unit,
    onDismissRecommendation: (ExternalRecommendation) -> Unit,
    onRefreshRecommendations: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectGenre: (String) -> Unit,
) {
    val showExternalRecs = externalRecommendationsStatus != ExternalRecommendationsStatus.NO_SIGNALS &&
        (externalRecommendations.isNotEmpty() ||
            externalRecommendationsStatus == ExternalRecommendationsStatus.LOADING ||
            externalRecommendationsStatus == ExternalRecommendationsStatus.ERROR)

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showExternalRecs) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "personalized-recommendations") {
                ExternalRecommendationsSection(
                    title = stringResource(R.string.rec_external_discover_title),
                    recommendations = externalRecommendations,
                    status = externalRecommendationsStatus,
                    loadCover = loadExternalCover,
                    onSelect = onSelectRecommendation,
                    onDismiss = onDismissRecommendation,
                    onRefresh = onRefreshRecommendations,
                    horizontalPadding = 0.dp,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }, key = "genre-header") {
            Column(Modifier.padding(bottom = 4.dp)) {
                Text(
                    stringResource(R.string.catalog_browse_by_genre),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                val subtitle = if (selectedLanguage != null) {
                    stringResource(R.string.catalog_browse_subtitle_language, languageLabel(selectedLanguage))
                } else {
                    stringResource(R.string.catalog_browse_subtitle_all_languages)
                }
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.68f),
                )
            }
        }
        gridItems(LibgenGenres.presets, key = { it.id }) { preset ->
            val label = genreLabel(preset.id)
            val groupLabel = genreGroupLabel(preset.topics)
            val accent = Color(preset.accentColorHex)
            Surface(
                onClick = { onSelectGenre(label) },
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth().height(72.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(6.dp)
                            .fillMaxHeight()
                            .background(accent),
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = groupLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/** Ergonomic bottom sheet unifying Language, Search Criterion, and Genre selection. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DiscoverFiltersSheet(
    selectedLanguage: String?,
    selectedField: CatalogSearchField,
    supportedFields: Set<CatalogSearchField>,
    activeGenreId: String?,
    onSelectLanguage: (String?) -> Unit,
    onSelectField: (CatalogSearchField) -> Unit,
    onSelectGenre: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val visibleFields = remember(supportedFields) {
        catalogSearchFieldOptions(supportedFields).filter { it.enabled }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text(
                stringResource(R.string.catalog_filters_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )

            Spacer(Modifier.height(18.dp))
            Text(
                stringResource(R.string.catalog_filter_language_section),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LibgenGenres.supportedLanguages.forEach { code ->
                    val selected = selectedLanguage == code
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectLanguage(code) },
                        label = { Text(languageLabel(code)) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            Text(
                stringResource(R.string.catalog_filter_field_section),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                visibleFields.forEach { option ->
                    val selected = selectedField == option.field
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectField(option.field) },
                        label = { Text(fieldLabel(option.field)) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            Text(
                stringResource(R.string.catalog_filter_genre_section),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LibgenGenres.presets.forEach { preset ->
                    val label = genreLabel(preset.id)
                    val selected = activeGenreId == preset.id
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectGenre(label) },
                        label = { Text(label) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                    )
                }
            }
        }
    }
}

/** Localized, simple message per error kind; cancellation is never rendered as an error. */
@Composable
internal fun catalogErrorMessage(kind: CatalogErrorKind): String = when (kind) {
    CatalogErrorKind.NO_CONNECTION -> stringResource(R.string.catalog_error_no_connection)
    CatalogErrorKind.TIMEOUT -> stringResource(R.string.catalog_error_timeout)
    CatalogErrorKind.HTTP -> stringResource(R.string.catalog_error_http)
    CatalogErrorKind.SERVER_BUSY -> stringResource(R.string.catalog_error_server_busy)
    CatalogErrorKind.RATE_LIMIT -> stringResource(R.string.catalog_error_rate_limit)
    CatalogErrorKind.PARSE -> stringResource(R.string.catalog_error_parse)
    CatalogErrorKind.PROVIDER -> stringResource(R.string.catalog_error_provider)
    CatalogErrorKind.CANCELLED -> stringResource(R.string.catalog_error_cancelled)
    CatalogErrorKind.UNKNOWN -> stringResource(R.string.catalog_error_unknown)
}

@Composable
private fun CatalogCover(
    sourceId: CatalogSourceId,
    coverId: String?,
    title: String,
    author: String,
    repository: CatalogRepository,
    modifier: Modifier = Modifier,
    compact: Boolean = true,
) {
    val bucket = if (compact) CoverBucket.THUMBNAIL else CoverBucket.DETAIL
    val initialBitmap = remember(sourceId, coverId, bucket) {
        if (coverId.isNullOrBlank()) null
        else CoverBitmapCache.getCached(CoverBitmapCache.catalogKey(sourceId.value, coverId, bucket))
            ?: if (!compact) CoverBitmapCache.getCached(CoverBitmapCache.catalogKey(sourceId.value, coverId, CoverBucket.THUMBNAIL)) else null
    }
    val bitmap by produceState<Bitmap?>(initialBitmap, sourceId, coverId, bucket) {
        if (coverId.isNullOrBlank()) {
            value = null
            return@produceState
        }
        val exactKey = CoverBitmapCache.catalogKey(sourceId.value, coverId, bucket)
        CoverBitmapCache.getCached(exactKey)?.let {
            value = it
            return@produceState
        }
        val bytes = repository.fetchCover(sourceId, coverId) ?: return@produceState
        val decoded = CoverBitmapCache.decodeCatalog(sourceId.value, coverId, bytes, bucket)
        if (decoded != null) {
            value = decoded
        }
    }

    val shape = RoundedCornerShape(if (compact) 8.dp else 12.dp)
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = stringResource(R.string.book_cover_description, title),
            modifier = modifier.clip(shape),
            contentScale = ContentScale.Crop,
        )
    } else {
        val backgrounds = listOf(Color(0xFF334550), Color(0xFF59434A), Color(0xFF425344), Color(0xFF544A36))
        val background = backgrounds[kotlin.math.abs((title + author).hashCode()) % backgrounds.size]
        Box(
            modifier = modifier.background(background, shape).padding(if (compact) 4.dp else 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (compact) {
                Text(
                    text = title.trim().take(2).uppercase().ifBlank { "?" },
                    color = Color(0xFFFFD994),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = title.trim().take(2).uppercase().ifBlank { "?" },
                        color = Color(0xFFFFD994),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = title,
                        color = Color.White,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                    )
                    if (author.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = author,
                            color = Color.White.copy(alpha = .8f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogWorkRow(
    work: CatalogWork,
    repository: CatalogRepository,
    inLibrary: Boolean,
    downloadTask: CatalogDownloadTask?,
    onSelect: () -> Unit,
) {
    val displayTitle = work.title.ifBlank { stringResource(R.string.untitled_book) }
    val author = work.authors.joinToString(", ") { it.name }.ifBlank { stringResource(R.string.unknown_author) }
    val isSupported = work.formatLabel.equals("EPUB", ignoreCase = true) ||
        work.formatLabel.equals("PDF", ignoreCase = true)
    val localizedLang = localizeRawLanguage(work.language)
    Column(Modifier.fillMaxWidth().clickable(onClick = onSelect)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CatalogCover(
                sourceId = work.sourceId,
                coverId = work.coverId,
                title = displayTitle,
                author = author,
                repository = repository,
                modifier = Modifier.size(width = 54.dp, height = 80.dp),
                compact = true,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    author,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    work.formatLabel?.takeIf(String::isNotBlank)?.let { fmt ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isSupported) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = fmt,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isSupported) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (!isSupported && !work.formatLabel.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.catalog_format_incompatible_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        )
                    }
                    if (downloadTask?.status == CatalogDownloadStatus.DOWNLOADING) {
                        val p = downloadTask.progress
                        val dlLabel = if (p != null && p > 0f) {
                            stringResource(R.string.catalog_importing_percent, (p * 100f).toInt().coerceIn(1, 99))
                        } else {
                            stringResource(R.string.catalog_importing)
                        }
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = dlLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    } else if (inLibrary) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = stringResource(R.string.catalog_in_library_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    val details = listOfNotNull(work.sizeLabel, localizedLang, work.year)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (details.isNotEmpty()) {
                        Text(
                            details,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = .68f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))
    }
}

/** Resolves a selected work into editions, then renders each edition's detail. */
@Composable
private fun CatalogWorkDetailScreen(
    work: CatalogWork,
    repository: CatalogRepository,
    libgenDisclaimerAccepted: Boolean,
    zlibraryAuthenticated: Boolean = false,
    existingLibraryBook: Book?,
    downloadManager: CatalogDownloadManager,
    downloadTasks: Map<String, CatalogDownloadTask>,
    onOpenBook: (Book) -> Unit,
    onReadNow: (Book) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(repository, work.sourceId) {
        CatalogResolveStateHolder(repository, scope, work.sourceId)
    }
    val state by holder.state.collectAsState()
    LaunchedEffect(work.id) { holder.resolve(work.id) }

    val displayTitle = work.title.ifBlank { stringResource(R.string.untitled_book) }
    val authorsText = work.authors.joinToString(", ") { it.name }.ifBlank { "" }
    val activeCoverId = state.editions.firstOrNull()?.coverId ?: work.coverId

    Surface(
        modifier = Modifier.fillMaxSize().then(modifier),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 28.dp),
            ) {
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        shadowElevation = 5.dp,
                        modifier = Modifier.size(width = 156.dp, height = 228.dp),
                    ) {
                        CatalogCover(
                            sourceId = work.sourceId,
                            coverId = activeCoverId,
                            title = displayTitle,
                            author = authorsText,
                            repository = repository,
                            modifier = Modifier.fillMaxSize(),
                            compact = false,
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    displayTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (authorsText.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        authorsText,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (existingLibraryBook != null) {
                    Spacer(Modifier.height(16.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text(
                                stringResource(R.string.catalog_already_in_library_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { onReadNow(existingLibraryBook) },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.catalog_read_now))
                                }
                                OutlinedButton(
                                    onClick = { onOpenBook(existingLibraryBook) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.catalog_view_details))
                                }
                            }
                        }
                    }
                }

                when {
                    state.loading -> Column(
                        Modifier.fillMaxWidth().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.catalog_loading_details),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.errorKind != null -> Column(
                        Modifier.fillMaxWidth().padding(top = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(catalogErrorMessage(state.errorKind!!), color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
                        TextButton(onClick = { holder.retry() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                    state.editions.isEmpty() -> Text(
                        stringResource(R.string.catalog_no_formats),
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f),
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    else -> state.editions.forEach { edition ->
                        val editionTask = downloadTasks[
                            CatalogDownloadManager.editionKey(edition.sourceId, edition.workId, edition.id)
                        ]
                        CatalogEditionDetail(
                            edition = edition,
                            libgenDisclaimerAccepted = libgenDisclaimerAccepted,
                            zlibraryAuthenticated = zlibraryAuthenticated,
                            downloadTask = editionTask,
                            onStartDownload = { target -> downloadManager.start(edition, target) },
                            onCancelDownload = { downloadManager.cancel(edition) },
                            onOpenBook = onOpenBook,
                            onReadNow = onReadNow,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CatalogEditionDetail(
    edition: CatalogEdition,
    libgenDisclaimerAccepted: Boolean,
    downloadTask: CatalogDownloadTask?,
    onStartDownload: (CatalogLocation) -> Unit,
    onCancelDownload: () -> Unit,
    onOpenBook: (Book) -> Unit,
    onReadNow: (Book) -> Unit,
    zlibraryAuthenticated: Boolean = false,
) {
    val rightsAllowed = when (edition.sourceId) {
        CatalogSourceId.LIBGEN -> libgenDisclaimerAccepted
        CatalogSourceId.ZLIBRARY -> zlibraryAuthenticated
        else -> edition.copyright == CopyrightStatus.PUBLIC_DOMAIN || libgenDisclaimerAccepted
    }
    val importable = edition.acquirableFiles(userOwnershipAttested = rightsAllowed)
    val importing = downloadTask?.status == CatalogDownloadStatus.DOWNLOADING
    val progress = downloadTask?.progress
    val importedBook = downloadTask?.takeIf { it.status == CatalogDownloadStatus.COMPLETED }?.importedBook
    val error = if (downloadTask?.status == CatalogDownloadStatus.FAILED) {
        downloadPhaseLabel(downloadTask)
    } else null
    val file = importable.firstOrNull()
    val location = edition.acquirableLocations(userOwnershipAttested = rightsAllowed).firstOrNull()
    val canImport = !importing && location != null && rightsAllowed

    fun startImport() {
        val target = location ?: return
        if (!canImport) return
        onStartDownload(target)
    }

    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(16.dp))
        when {
            importedBook != null -> {
                val saved = importedBook!!
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.catalog_import_success),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { onReadNow(saved) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.catalog_read_now))
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { onOpenBook(saved) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.catalog_open_in_library))
                        }
                    }
                }
            }
            location == null -> {
                val emptyText = if (edition.files.isNotEmpty()) {
                    stringResource(R.string.catalog_format_unsupported_detail)
                } else {
                    stringResource(R.string.catalog_no_formats)
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        emptyText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
            else -> {
                val formatDisplay = location.displayLabel?.takeIf(String::isNotBlank)
                    ?: when (file?.mediaType) {
                        CatalogFormats.PDF -> stringResource(R.string.catalog_pdf_format)
                        else -> stringResource(R.string.catalog_epub_format)
                    }
                val formatHint = if (file?.mediaType == CatalogFormats.PDF) {
                    stringResource(R.string.detail_format_pdf_hint)
                } else {
                    stringResource(R.string.detail_format_epub_hint)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            formatDisplay,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Text(
                        formatHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                val p = progress
                val activeTask = downloadTask?.takeIf { it.status == CatalogDownloadStatus.DOWNLOADING }
                val buttonText = if (activeTask != null) {
                    downloadPhaseLabel(activeTask)
                } else {
                    stringResource(R.string.catalog_import)
                }
                Button(
                    onClick = { startImport() },
                    enabled = canImport,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    Text(buttonText, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (activeTask != null) {
                    if (p != null && p > 0f && activeTask.phase == CatalogDownloadPhase.DOWNLOADING) {
                        LinearProgressIndicator({ p }, Modifier.fillMaxWidth().padding(top = 10.dp).clip(CircleShape))
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp).clip(CircleShape))
                    }
                    TextButton(
                        onClick = onCancelDownload,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 4.dp),
                    ) {
                        Text(stringResource(R.string.catalog_cancel_download))
                    }
                }
                val reminderRes = when (edition.sourceId) {
                    CatalogSourceId.ZLIBRARY -> R.string.zlibrary_download_note
                    CatalogSourceId.LIBGEN -> R.string.libgen_download_reminder
                    else -> null
                }
                if (reminderRes != null) {
                    Text(
                        stringResource(reminderRes),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
        }
        error?.let { headline ->
            val detail = downloadTask?.errorDetail?.takeIf(String::isNotBlank)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (detail != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                        )
                    }
                }
            }
        }

        val firstIsbn = edition.identifiers.firstOrNull {
            it.scheme == IdentifierScheme.ISBN_13 || it.scheme == IdentifierScheme.ISBN_10 || it.scheme == IdentifierScheme.ISBN
        }?.value
        val hasMetadataCard = !edition.publisher.isNullOrBlank() ||
            !edition.year.isNullOrBlank() ||
            edition.languages.isNotEmpty() ||
            firstIsbn != null ||
            !edition.description.isNullOrBlank()

        if (hasMetadataCard) {
            Spacer(Modifier.height(18.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        stringResource(R.string.detail_book_info),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    edition.description?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = .9f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    edition.publisher?.takeIf(String::isNotBlank)?.let {
                        Text(
                            stringResource(R.string.publisher_value, it),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    edition.year?.takeIf(String::isNotBlank)?.let {
                        Text(
                            stringResource(R.string.year_value, it),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    if (edition.languages.isNotEmpty()) {
                        val localizedLangs = edition.languages.mapNotNull { localizeRawLanguage(it) }.distinct()
                        if (localizedLangs.isNotEmpty()) {
                            Text(
                                stringResource(R.string.catalog_languages, localizedLangs.joinToString(", ")),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                    }
                    firstIsbn?.let {
                        Text(
                            stringResource(R.string.isbn_value, it),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/** Localized criterion label; every domain field has one so nothing renders as a raw enum name. */
@Composable
private fun fieldLabel(field: CatalogSearchField): String = when (field) {
    CatalogSearchField.ALL -> stringResource(R.string.catalog_field_all)
    CatalogSearchField.GENRE -> stringResource(R.string.catalog_field_genre)
    CatalogSearchField.TITLE -> stringResource(R.string.catalog_field_title)
    CatalogSearchField.AUTHOR -> stringResource(R.string.catalog_field_author)
    CatalogSearchField.ISBN -> stringResource(R.string.catalog_field_isbn)
    CatalogSearchField.LANGUAGE -> stringResource(R.string.catalog_field_language)
    CatalogSearchField.YEAR -> stringResource(R.string.catalog_field_year)
}

/** Field-specific placeholder so the accepted input shape is obvious before submitting. */
private fun searchHint(field: CatalogSearchField): Int = when (field) {
    CatalogSearchField.ALL -> R.string.catalog_search_hint_all
    CatalogSearchField.GENRE -> R.string.catalog_search_hint_genre
    CatalogSearchField.TITLE -> R.string.catalog_search_hint_title
    CatalogSearchField.AUTHOR -> R.string.catalog_search_hint_author
    CatalogSearchField.ISBN -> R.string.catalog_search_hint_isbn
    CatalogSearchField.LANGUAGE -> R.string.catalog_search_hint_language
    CatalogSearchField.YEAR -> R.string.catalog_search_hint_year
}

@Composable
private fun languageLabel(code: String?): String = stringResource(
    when (code) {
        null -> R.string.catalog_language_all
        "es" -> R.string.catalog_language_es
        "en" -> R.string.catalog_language_en
        "fr" -> R.string.catalog_language_fr
        "de" -> R.string.catalog_language_de
        "it" -> R.string.catalog_language_it
        "pt" -> R.string.catalog_language_pt
        else -> R.string.catalog_language_all
    },
)

@Composable
private fun genreGroupLabel(topics: List<String>): String = stringResource(
    when {
        "c" in topics -> R.string.genre_group_comics
        "l" in topics -> R.string.genre_group_nonfiction
        else -> R.string.genre_group_fiction
    },
)

@Composable
private fun genreLabel(id: String): String = stringResource(
    when (id) {
        "romance" -> R.string.genre_romance
        "erotic_romance" -> R.string.genre_erotic_romance
        "comedy" -> R.string.genre_comedy
        "fantasy" -> R.string.genre_fantasy
        "scifi" -> R.string.genre_scifi
        "thriller" -> R.string.genre_thriller
        "mystery" -> R.string.genre_mystery
        "horror" -> R.string.genre_horror
        "adventure" -> R.string.genre_adventure
        "historical" -> R.string.genre_historical
        "poetry" -> R.string.genre_poetry
        "comics" -> R.string.genre_comics
        "history" -> R.string.genre_history
        "psychology" -> R.string.genre_psychology
        "philosophy" -> R.string.genre_philosophy
        "selfhelp" -> R.string.genre_selfhelp
        else -> R.string.genre_programming
    },
)

/** Localized typed validation message; the selected criterion itself is never changed. */
@Composable
private fun validationErrorMessage(error: CatalogSearchFieldError): String = when (error) {
    is CatalogSearchFieldError.InvalidIsbn -> stringResource(R.string.catalog_field_error_isbn)
    is CatalogSearchFieldError.InvalidLanguage -> stringResource(R.string.catalog_field_error_language)
    is CatalogSearchFieldError.InvalidYear -> stringResource(R.string.catalog_field_error_year)
}

@Composable
private fun localizeRawLanguage(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val normalized = LibgenHtmlParser.normalizeLanguages(trimmed).firstOrNull()
    return when (normalized) {
        "es" -> stringResource(R.string.catalog_language_es)
        "en" -> stringResource(R.string.catalog_language_en)
        "fr" -> stringResource(R.string.catalog_language_fr)
        "de" -> stringResource(R.string.catalog_language_de)
        "it" -> stringResource(R.string.catalog_language_it)
        "pt" -> stringResource(R.string.catalog_language_pt)
        else -> trimmed
    }
}

private fun normalizeLibraryMatchKey(title: String): String =
    java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        .lowercase(java.util.Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()
