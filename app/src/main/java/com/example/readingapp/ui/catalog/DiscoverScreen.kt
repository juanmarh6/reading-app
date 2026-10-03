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
 * External catalog discovery flow: source selector (one source initially), query,
 * results, detail/formats, and EPUB import. All provider specifics live in the
 * [CatalogRepository]; this screen renders only normalized models and outcomes.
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
    var submitted by remember { mutableStateOf("") }
    var editions by remember { mutableStateOf<List<CatalogEdition>>(emptyList()) }
    var nextPage by remember { mutableStateOf<CatalogPage?>(null) }
    var searching by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<CatalogEdition?>(null) }
    val scope = rememberCoroutineScope()
    val searchErrorText = stringResource(R.string.catalog_search_error)

    fun runSearch(page: CatalogPage?) {
        if (source == null || submitted.isBlank()) return
        scope.launch {
            if (page == null) searching = true else loadingMore = true
            searchError = null
            when (val result = repository.search(source.id, submitted, page)) {
                is CatalogResult.Success -> {
                    editions = if (page == null) result.value.editions else editions + result.value.editions
                    nextPage = result.value.nextPage
                }
                is CatalogResult.Failure -> searchError = searchErrorText
            }
            searching = false
            loadingMore = false
        }
    }

    val current = selected
    if (current != null) {
        CatalogDetailScreen(current, repository, onImport,
            onBack = { selected = null }, modifier = modifier)
        return
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(modifier).padding(horizontal = 18.dp)) {
        Text(stringResource(R.string.nav_discover), style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(vertical = 16.dp))

        if (sources.size > 1) SourceSelector(sources, selectedSourceId) { selectedSourceId = it }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.catalog_search_hint)) }, singleLine = true)
            Spacer(Modifier.width(8.dp))
            Button(onClick = { submitted = query.trim(); runSearch(null) }, enabled = !searching && query.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.catalog_search_action)) }
        }

        when {
            searching -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            searchError != null -> Column(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(searchError!!, color = MaterialTheme.colorScheme.onBackground)
                TextButton(onClick = { runSearch(null) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) }
            }
            editions.isEmpty() && submitted.isNotBlank() -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { Text(stringResource(R.string.catalog_no_results), color = MaterialTheme.colorScheme.onBackground) }
            else -> LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(editions, key = { it.id }) { edition ->
                    CatalogResultRow(edition) { selected = edition }
                }
                if (nextPage != null) item {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = { runSearch(nextPage) }, enabled = !loadingMore, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(if (loadingMore) stringResource(R.string.catalog_loading_more) else stringResource(R.string.catalog_load_more))
                        }
                    }
                }
            }
        }
    }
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
private fun CatalogResultRow(edition: CatalogEdition, onSelect: () -> Unit) {
    val hasEligible = edition.importableFiles().isNotEmpty()
    Column(Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 10.dp)) {
        Text(edition.title.ifBlank { stringResource(R.string.untitled_book) },
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        val author = edition.authors.firstOrNull()?.name
        Text(author ?: stringResource(R.string.unknown_author), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (edition.languages.isNotEmpty()) {
            Text(stringResource(R.string.catalog_languages, edition.languages.joinToString(", ")),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .6f), style = MaterialTheme.typography.labelSmall)
        }
        Text(if (hasEligible) stringResource(R.string.catalog_epub_available) else stringResource(R.string.catalog_no_formats),
            color = if (hasEligible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = .5f),
            style = MaterialTheme.typography.labelSmall)
        HorizontalDivider(Modifier.padding(top = 10.dp))
    }
}

@Composable
private fun CatalogDetailScreen(
    edition: CatalogEdition,
    repository: CatalogRepository,
    onImport: (AcquiredFile, CatalogEdition) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val importable = edition.importableFiles()
    var importing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var rightsConfirmed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val file = importable.firstOrNull()
    val importErrorText = stringResource(R.string.catalog_import_error)
    val rightsLimited = edition.rightsAreJurisdictionLimited
    val rightsDisclosure = if (rightsLimited) {
        stringResource(R.string.catalog_rights_disclosure, jurisdictionLabel(edition.rightsJurisdiction))
    } else null
    val canImport = !importing && (!rightsLimited || rightsConfirmed)

    fun startImport() {
        if (file == null || importing || (rightsLimited && !rightsConfirmed)) return
        scope.launch {
            importing = true
            error = null
            progress = 0f
            when (val result = repository.acquire(edition.sourceId, file) { received, total ->
                if (total != null && total > 0) progress = (received.toFloat() / total).coerceIn(0f, 1f)
            }) {
                is CatalogResult.Success -> onImport(result.value, edition)
                is CatalogResult.Failure -> error = importErrorText
            }
            importing = false
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(modifier).verticalScroll(rememberScrollState()).padding(22.dp)) {
        Text(stringResource(R.string.back), Modifier.clickable(onClick = onBack).padding(vertical = 12.dp).heightIn(min = 48.dp), color = MaterialTheme.colorScheme.primary)
        Text(edition.title.ifBlank { stringResource(R.string.untitled_book) }, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground)
        edition.authors.firstOrNull()?.name?.let {
            Text(it, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f), style = MaterialTheme.typography.titleMedium)
        }
        if (edition.languages.isNotEmpty()) {
            Text(stringResource(R.string.catalog_languages, edition.languages.joinToString(", ")), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f), modifier = Modifier.padding(top = 4.dp))
        }
        edition.downloadCount?.let { Text(stringResource(R.string.catalog_downloads, it), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f), modifier = Modifier.padding(top = 2.dp)) }
        edition.description?.let { Text(it, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .9f), modifier = Modifier.padding(top = 14.dp)) }

        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.catalog_formats), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        when {
            file == null -> Text(stringResource(R.string.catalog_no_formats), color = MaterialTheme.colorScheme.onBackground.copy(alpha = .7f), modifier = Modifier.padding(top = 8.dp))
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
