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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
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
import com.example.readingapp.ui.components.CoverBitmapCache
import com.example.readingapp.ui.components.CoverBucket
import kotlinx.coroutines.launch

private const val DEFAULT_DISCOVER_LANGUAGE = "es"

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
    onOpenBook: (Book) -> Unit = {},
) {
    val source = remember(repository) {
        repository.sources().firstOrNull { it.id == CatalogSourceId.LIBGEN }
            ?: repository.sources().firstOrNull()
    }

    var showLibgenDisclaimer by remember { mutableStateOf(false) }
    var showFiltersSheet by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val holder = remember(repository, source?.id) {
        CatalogSearchStateHolder(
            repository = repository,
            scope = scope,
            sourceId = source?.id ?: CatalogSourceId.LIBGEN,
            initialLanguage = DEFAULT_DISCOVER_LANGUAGE,
        )
    }
    val state by holder.state.collectAsState()
    var selectedWork by remember { mutableStateOf<CatalogWork?>(null) }

    BackHandler(enabled = selectedWork != null) { selectedWork = null }

    val libgenBlocked = source?.id == CatalogSourceId.LIBGEN && !libgenDisclaimerAccepted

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
        CatalogWorkDetailScreen(
            work = current,
            repository = repository,
            libgenDisclaimerAccepted = libgenDisclaimerAccepted,
            onImport = onImport,
            onOpenBook = onOpenBook,
            onBack = { selectedWork = null },
            modifier = modifier,
        )
        return
    }

    if (showFiltersSheet && !libgenBlocked) {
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
    val isBrowsingShowcase = state.submittedQuery.isBlank() && !state.loading && state.works.isEmpty() && state.errorKind == null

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
                if (!libgenBlocked) {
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
                                if (query.isNotBlank()) holder.submit(query)
                            }),
                        )
                        FilledIconButton(
                            onClick = { holder.submit(query) },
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
                    state.loading -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    state.works.isEmpty() && state.errorKind != null -> Column(
                        Modifier.fillMaxWidth().weight(1f).padding(top = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(catalogErrorMessage(state.errorKind!!), color = MaterialTheme.colorScheme.onBackground)
                        TextButton(onClick = { holder.retry() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.retry))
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
                    }
                    isBrowsingShowcase -> GenreShowcaseGrid(
                        selectedLanguage = state.selectedLanguage,
                        modifier = Modifier.weight(1f),
                        onSelectGenre = { label ->
                            query = label
                            holder.submitInField(CatalogSearchField.GENRE, label)
                        },
                    )
                    else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 6.dp)) {
                        items(state.works, key = { it.identityKey }) { work ->
                            CatalogWorkRow(work, repository) { selectedWork = work }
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

/** 2-column editorial genre showcase displayed when the user opens Discover before searching. */
@Composable
private fun GenreShowcaseGrid(
    selectedLanguage: String?,
    modifier: Modifier = Modifier,
    onSelectGenre: (String) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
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
private fun catalogErrorMessage(kind: CatalogErrorKind): String = when (kind) {
    CatalogErrorKind.NO_CONNECTION -> stringResource(R.string.catalog_error_no_connection)
    CatalogErrorKind.TIMEOUT -> stringResource(R.string.catalog_error_timeout)
    CatalogErrorKind.HTTP -> stringResource(R.string.catalog_error_http)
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
    onSelect: () -> Unit,
) {
    val displayTitle = work.title.ifBlank { stringResource(R.string.untitled_book) }
    val author = work.authors.joinToString(", ") { it.name }.ifBlank { stringResource(R.string.unknown_author) }
    val isSupported = work.formatLabel.equals("EPUB", ignoreCase = true) ||
        work.formatLabel.equals("PDF", ignoreCase = true)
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
                modifier = Modifier.size(width = 52.dp, height = 76.dp),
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
                Spacer(Modifier.height(4.dp))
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
                    val details = listOfNotNull(work.sizeLabel, work.language, work.year)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (details.isNotEmpty()) {
                        Text(
                            details,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = .65f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** Resolves a selected work into editions, then renders each edition's detail. */
@Composable
private fun CatalogWorkDetailScreen(
    work: CatalogWork,
    repository: CatalogRepository,
    libgenDisclaimerAccepted: Boolean,
    onImport: suspend (AcquiredFile, CatalogEdition) -> Book?,
    onOpenBook: (Book) -> Unit,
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
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(22.dp),
        ) {
            Text(
                stringResource(R.string.back),
                Modifier.clickable(onClick = onBack).padding(vertical = 12.dp).heightIn(min = 48.dp),
                color = MaterialTheme.colorScheme.primary,
            )
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                CatalogCover(
                    sourceId = work.sourceId,
                    coverId = activeCoverId,
                    title = displayTitle,
                    author = authorsText,
                    repository = repository,
                    modifier = Modifier.size(width = 160.dp, height = 232.dp),
                    compact = false,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                displayTitle,
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (authorsText.isNotBlank()) {
                Text(
                    authorsText,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            when {
                state.loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                state.errorKind != null -> Column(
                    Modifier.fillMaxWidth().padding(top = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(catalogErrorMessage(state.errorKind!!), color = MaterialTheme.colorScheme.onBackground)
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
                    CatalogEditionDetail(
                        edition = edition,
                        repository = repository,
                        libgenDisclaimerAccepted = libgenDisclaimerAccepted,
                        onImport = onImport,
                        onOpenBook = onOpenBook,
                    )
                }
            }
        }
    }
}

@Composable
private fun CatalogEditionDetail(
    edition: CatalogEdition,
    repository: CatalogRepository,
    libgenDisclaimerAccepted: Boolean,
    onImport: suspend (AcquiredFile, CatalogEdition) -> Book?,
    onOpenBook: (Book) -> Unit,
) {
    val importable = edition.acquirableFiles(userOwnershipAttested = libgenDisclaimerAccepted)
    var importing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var importedBook by remember(edition.id) { mutableStateOf<Book?>(null) }
    val scope = rememberCoroutineScope()
    val file = importable.firstOrNull()
    val location = edition.acquirableLocations(userOwnershipAttested = libgenDisclaimerAccepted).firstOrNull()
    val importErrorText = stringResource(R.string.catalog_import_error)
    val canImport = !importing && location != null && libgenDisclaimerAccepted

    fun startImport() {
        val target = location ?: return
        if (!canImport) return
        scope.launch {
            importing = true
            error = null
            progress = 0f
            when (val result = repository.acquire(edition.sourceId, target) { received, total ->
                if (total != null && total > 0) progress = (received.toFloat() / total).coerceIn(0f, 1f)
            }) {
                is CatalogResult.Success -> {
                    val saved = onImport(result.value, edition)
                    if (saved != null) importedBook = saved else error = importErrorText
                }
                is CatalogResult.Failure -> error = importErrorText
            }
            importing = false
        }
    }

    Column(Modifier.fillMaxWidth()) {
        edition.publisher?.takeIf(String::isNotBlank)?.let {
            Text(
                stringResource(R.string.publisher_value, it),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        edition.year?.takeIf(String::isNotBlank)?.let {
            Text(
                stringResource(R.string.year_value, it),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (edition.languages.isNotEmpty()) {
            Text(
                stringResource(R.string.catalog_languages, edition.languages.joinToString(", ")),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        val firstIsbn = edition.identifiers.firstOrNull {
            it.scheme == IdentifierScheme.ISBN_13 || it.scheme == IdentifierScheme.ISBN_10 || it.scheme == IdentifierScheme.ISBN
        }?.value
        firstIsbn?.let {
            Text(
                stringResource(R.string.isbn_value, it),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        edition.description?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .9f),
                modifier = Modifier.padding(top = 14.dp),
            )
        }

        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.catalog_formats),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        when {
            importedBook != null -> {
                val saved = importedBook!!
                Card(
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text(
                            stringResource(R.string.catalog_import_success),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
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
                Text(
                    emptyText,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            else -> {
                val formatDisplay = location.displayLabel?.takeIf(String::isNotBlank)
                    ?: when (file?.mediaType) {
                        CatalogFormats.PDF -> stringResource(R.string.catalog_pdf_format)
                        else -> stringResource(R.string.catalog_epub_format)
                    }
                Text(formatDisplay, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                Text(
                    stringResource(R.string.libgen_download_reminder),
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = .8f),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 10.dp),
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { startImport() },
                    enabled = canImport,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Text(if (importing) stringResource(R.string.catalog_importing) else stringResource(R.string.catalog_import))
                }
                if (importing) {
                    val p = progress
                    if (p != null && p > 0f) {
                        LinearProgressIndicator({ p }, Modifier.fillMaxWidth().padding(top = 12.dp))
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                    }
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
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
