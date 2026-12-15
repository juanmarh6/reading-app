package com.example.readingapp.ui.catalog

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readingapp.R
import com.example.readingapp.data.catalog.*
import kotlinx.coroutines.launch

/**
 * External catalog flow, separated into discovery and resolution:
 *  - Discovery: the search UI renders only provider-neutral [CatalogWork]
 *    summaries (no files, no URLs).
 *  - Resolution: selecting a work resolves it through [CatalogRepository.resolveWork]
 *    into editions, each exposing opaque [CatalogLocation] references.
 *  - Acquisition: the import button hands one opaque location to
 *    [CatalogRepository.acquire]; the adapter owns URL construction.
 * All provider specifics live in the [CatalogRepository]; this screen never
 * inspects or manufactures a download URL.
 */
@Composable
fun DiscoverScreen(
    repository: CatalogRepository,
    onImport: (AcquiredFile, CatalogEdition) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sources = remember { repository.sources() }
    var selectedSourceId by remember { mutableStateOf(sources.firstOrNull()?.id) }
    val source = sources.firstOrNull { it.id == selectedSourceId } ?: sources.firstOrNull()

    var query by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val holder = remember(repository, source?.id) {
        CatalogSearchStateHolder(repository, scope, source?.id ?: CatalogSourceId("none"))
    }
    val state by holder.state.collectAsState()
    var selectedWork by remember { mutableStateOf<CatalogWork?>(null) }

    val current = selectedWork
    if (current != null) {
        CatalogWorkDetailScreen(current, repository, onImport,
            onBack = { selectedWork = null }, modifier = modifier)
        return
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(modifier).padding(horizontal = 18.dp)) {
        Text(stringResource(R.string.nav_discover), style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(vertical = 16.dp))

        if (sources.size > 1) SourceSelector(sources, selectedSourceId) { selectedSourceId = it }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SearchFieldSelector(
                selected = state.selectedField,
                supportedFields = state.supportedFields,
                onSelect = { holder.selectField(it); query = "" },
            )
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(query, { query = it; holder.onQueryChanged(it) }, Modifier.weight(1f),
                placeholder = { Text(stringResource(searchHint(state.selectedField))) }, singleLine = true)
            Spacer(Modifier.width(8.dp))
            Button(onClick = { holder.submit(query) }, enabled = query.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.catalog_search_action)) }
        }

        // Validation and unsupported-criterion feedback stay next to the input:
        // the request is never issued for either case, and neither silently
        // changes the selected field.
        state.validationError?.let { error ->
            Text(validationErrorMessage(error), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        }
        state.unsupportedField?.let { field ->
            Text(stringResource(R.string.catalog_unsupported_field, fieldLabel(field)),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
        }

        when {
            state.loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            state.works.isEmpty() && state.errorKind != null -> Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(catalogErrorMessage(state.errorKind!!), color = MaterialTheme.colorScheme.onBackground)
                TextButton(onClick = { holder.retry() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) }
            }
            state.submittedQuery.isNotBlank() && state.works.isEmpty() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { Text(stringResource(R.string.catalog_no_results), color = MaterialTheme.colorScheme.onBackground) }
            else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(state.works, key = { it.identityKey }) { work ->
                    CatalogWorkRow(work) { selectedWork = work }
                }
                if (state.loadingMore) {
                    item(key = "loading-more") {
                        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    }
                } else if (state.errorKind == null && state.nextPage != null) {
                    item(key = "load-more") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = { holder.loadMore() }, enabled = !state.loadingMore, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.catalog_load_more))
                            }
                        }
                    }
                }
                // Inline page error: loaded first-page works stay visible.
                if (state.errorKind != null) {
                    item(key = "inline-error") {
                        Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(catalogErrorMessage(state.errorKind!!), color = MaterialTheme.colorScheme.onBackground)
                            TextButton(onClick = { holder.retry() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) }
                        }
                    }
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
private fun SourceSelector(sources: List<CatalogSource>, selectedId: CatalogSourceId?, onSelect: (CatalogSourceId) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(sources.firstOrNull { it.id == selectedId }?.displayName ?: stringResource(R.string.catalog_source_label))
        }
        DropdownMenu(expanded, { expanded = false }) {
            sources.forEach { source ->
                DropdownMenuItem(text = { Text(source.displayName) }, onClick = { onSelect(source.id); expanded = false })
            }
        }
    }
}

@Composable
private fun CatalogWorkRow(work: CatalogWork, onSelect: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 10.dp)) {
        Text(work.title.ifBlank { stringResource(R.string.untitled_book) },
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        val author = work.authors.firstOrNull()?.name
        Text(author ?: stringResource(R.string.unknown_author), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        HorizontalDivider(Modifier.padding(top = 10.dp))
    }
}

/** Resolves a selected work into editions, then renders each edition's detail. */
@Composable
private fun CatalogWorkDetailScreen(
    work: CatalogWork,
    repository: CatalogRepository,
    onImport: (AcquiredFile, CatalogEdition) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val holder = remember(repository, work.sourceId) {
        CatalogResolveStateHolder(repository, scope, work.sourceId)
    }
    val state by holder.state.collectAsState()
    LaunchedEffect(work.id) { holder.resolve(work.id) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(modifier).verticalScroll(rememberScrollState()).padding(22.dp)) {
        Text(stringResource(R.string.back), Modifier.clickable(onClick = onBack).padding(vertical = 12.dp).heightIn(min = 48.dp), color = MaterialTheme.colorScheme.primary)
        Text(work.title.ifBlank { stringResource(R.string.untitled_book) }, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
        work.authors.firstOrNull()?.name?.let {
            Text(it, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f), style = MaterialTheme.typography.titleMedium)
        }

        when {
            state.loading -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            state.errorKind != null -> Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(catalogErrorMessage(state.errorKind!!), color = MaterialTheme.colorScheme.onBackground)
                TextButton(onClick = { holder.retry() }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) }
            }
            state.editions.isEmpty() -> Text(stringResource(R.string.catalog_no_formats), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f), modifier = Modifier.padding(top = 16.dp))
            else -> state.editions.forEach { edition ->
                CatalogEditionDetail(edition, repository, onImport)
            }
        }
    }
}

@Composable
private fun CatalogEditionDetail(
    edition: CatalogEdition,
    repository: CatalogRepository,
    onImport: (AcquiredFile, CatalogEdition) -> Unit,
) {
    val importable = edition.importableFiles()
    var importing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var rightsConfirmed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val file = importable.firstOrNull()
    val location = edition.importableLocations().firstOrNull()
    val importErrorText = stringResource(R.string.catalog_import_error)
    val rightsLimited = edition.rightsAreJurisdictionLimited
    val rightsDisclosure = if (rightsLimited) {
        stringResource(R.string.catalog_rights_disclosure, jurisdictionLabel(edition.rightsJurisdiction))
    } else null
    val canImport = !importing && (!rightsLimited || rightsConfirmed)

    fun startImport() {
        if (location == null || importing || (rightsLimited && !rightsConfirmed)) return
        scope.launch {
            importing = true
            error = null
            progress = 0f
            when (val result = repository.acquire(edition.sourceId, location) { received, total ->
                if (total != null && total > 0) progress = (received.toFloat() / total).coerceIn(0f, 1f)
            }) {
                is CatalogResult.Success -> onImport(result.value, edition)
                is CatalogResult.Failure -> error = importErrorText
            }
            importing = false
        }
    }

    Column(Modifier.fillMaxWidth()) {
        if (edition.languages.isNotEmpty()) {
            Text(stringResource(R.string.catalog_languages, edition.languages.joinToString(", ")),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f), modifier = Modifier.padding(top = 4.dp))
        }
        edition.downloadCount?.let {
            Text(stringResource(R.string.catalog_downloads, it),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f), modifier = Modifier.padding(top = 2.dp))
        }

        edition.description?.let { Text(it, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .9f), modifier = Modifier.padding(top = 14.dp)) }

        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.catalog_formats), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        when {
            location == null -> Text(stringResource(R.string.catalog_no_formats), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f), modifier = Modifier.padding(top = 8.dp))
            else -> {
                Text(stringResource(R.string.catalog_epub_format), color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                if (rightsLimited) {
                    Text(rightsDisclosure!!, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .9f), modifier = Modifier.padding(top = 12.dp))
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp).clickable(enabled = !importing) { rightsConfirmed = !rightsConfirmed },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = rightsConfirmed, onCheckedChange = { rightsConfirmed = it }, enabled = !importing)
                        Text(stringResource(R.string.catalog_rights_confirm), color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(start = 4.dp))
                    }
                }
                Spacer(Modifier.height(12.dp))
                Button(onClick = { startImport() }, enabled = canImport, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (importing) stringResource(R.string.catalog_importing) else stringResource(R.string.catalog_import))
                }
                if (importing) {
                    LinearProgressIndicator({ progress ?: 0f }, Modifier.fillMaxWidth().padding(top = 12.dp))
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
    }
}

/** Localized label for a rights jurisdiction code; falls back to the raw code when unknown. */
@Composable
private fun jurisdictionLabel(jurisdiction: String?): String = when (jurisdiction) {
    "US" -> stringResource(R.string.catalog_jurisdiction_us)
    else -> jurisdiction.orEmpty()
}

/** Compact criteria selector; options come from provider capabilities and unsupported ones are disabled. */
@Composable
private fun SearchFieldSelector(
    selected: CatalogSearchField,
    supportedFields: Set<CatalogSearchField>,
    onSelect: (CatalogSearchField) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(fieldLabel(selected), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded, { expanded = false }) {
            catalogSearchFieldOptions(supportedFields).forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            if (option.enabled) fieldLabel(option.field)
                            else "${fieldLabel(option.field)} · ${stringResource(R.string.catalog_field_unsupported)}",
                        )
                    },
                    enabled = option.enabled,
                    onClick = { onSelect(option.field); expanded = false },
                )
            }
        }
    }
}

/** Localized criterion label; every domain field has one so nothing renders as a raw enum name. */
@Composable
private fun fieldLabel(field: CatalogSearchField): String = when (field) {
    CatalogSearchField.ALL -> stringResource(R.string.catalog_field_all)
    CatalogSearchField.TITLE -> stringResource(R.string.catalog_field_title)
    CatalogSearchField.AUTHOR -> stringResource(R.string.catalog_field_author)
    CatalogSearchField.ISBN -> stringResource(R.string.catalog_field_isbn)
    CatalogSearchField.LANGUAGE -> stringResource(R.string.catalog_field_language)
    CatalogSearchField.YEAR -> stringResource(R.string.catalog_field_year)
}

/** Field-specific placeholder so the accepted input shape is obvious before submitting. */
private fun searchHint(field: CatalogSearchField): Int = when (field) {
    CatalogSearchField.ALL -> R.string.catalog_search_hint_all
    CatalogSearchField.TITLE -> R.string.catalog_search_hint_title
    CatalogSearchField.AUTHOR -> R.string.catalog_search_hint_author
    CatalogSearchField.ISBN -> R.string.catalog_search_hint_isbn
    CatalogSearchField.LANGUAGE -> R.string.catalog_search_hint_language
    CatalogSearchField.YEAR -> R.string.catalog_search_hint_year
}

/** Localized typed validation message; the selected criterion itself is never changed. */
@Composable
private fun validationErrorMessage(error: CatalogSearchFieldError): String = when (error) {
    is CatalogSearchFieldError.InvalidIsbn -> stringResource(R.string.catalog_field_error_isbn)
    is CatalogSearchFieldError.InvalidLanguage -> stringResource(R.string.catalog_field_error_language)
    is CatalogSearchFieldError.InvalidYear -> stringResource(R.string.catalog_field_error_year)
}
