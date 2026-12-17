package com.example.readingapp

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.ui.components.CoverBitmapCache
import com.example.readingapp.ui.components.CoverBucket
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class LibraryFilter { ALL, READING, SAVED, FINISHED }

@Composable
fun CatalogScreen(
    books: List<Book>,
    onSelect: (Book) -> Unit,
    discover: Boolean = false,
    modifier: Modifier = Modifier,
    preferences: ReaderPreferences? = null,
    onImport: () -> Unit = {},
    onOpenDiscover: () -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    var activeFilter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    val context = LocalContext.current
    val prefs = remember(preferences, context) { preferences ?: ReaderPreferences(context) }
    val layout by prefs.libraryLayout.collectAsState(initial = "grid")
    val hideFinished by prefs.hideFinished.collectAsState(initial = false)
    val sortRecent by prefs.sortRecent.collectAsState(initial = true)
    val scope = rememberCoroutineScope()

    val visibleBase = remember(books, hideFinished, discover) {
        books
            .filterNot { hideFinished && readingStatus(it) == ReadingStatus.FINISHED }
            .let { if (discover) it.filter { book -> readingStatus(book) == ReadingStatus.NEW } else it }
    }

    val filtered = remember(visibleBase, query, activeFilter, sortRecent) {
        val trimmed = query.trim()
        visibleBase
            .filter { book ->
                if (trimmed.isEmpty()) true
                else book.title.contains(trimmed, ignoreCase = true) || book.author.contains(trimmed, ignoreCase = true)
            }
            .filter { book ->
                when (activeFilter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.READING -> readingStatus(book) == ReadingStatus.READING
                    LibraryFilter.SAVED -> book.saved
                    LibraryFilter.FINISHED -> readingStatus(book) == ReadingStatus.FINISHED
                }
            }
            .let { list ->
                if (sortRecent) list.sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.importedAt) }
                else list.sortedBy { it.title.lowercase() }
            }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(modifier)
            .padding(horizontal = 18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                if (discover) stringResource(R.string.nav_discover) else stringResource(R.string.nav_library),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (visibleBase.isNotEmpty()) {
                val countText = if (filtered.size == 1) {
                    stringResource(R.string.home_books_count_one)
                } else {
                    stringResource(R.string.book_count, filtered.size)
                }
                Text(
                    text = countText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (books.isEmpty()) {
            LibraryEmptyState(
                onImport = onImport,
                onOpenDiscover = onOpenDiscover,
                modifier = Modifier.weight(1f),
            )
            return
        }

        // Clean pill search bar matching Discover.
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            TextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        stringResource(R.string.library_search_hint),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    )
                },
                singleLine = true,
                leadingIcon = {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.catalog_clear_search),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else null,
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
            )
        }

        Spacer(Modifier.height(10.dp))

        // Filter chips + sort & layout controls.
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val filters = buildList {
                add(LibraryFilter.ALL to R.string.all_books)
                add(LibraryFilter.READING to R.string.currently_reading)
                add(LibraryFilter.SAVED to R.string.saved_books)
                if (!hideFinished) add(LibraryFilter.FINISHED to R.string.finished_books)
            }
            listItems(filters, key = { it.first.name }) { (filter, labelRes) ->
                val selected = activeFilter == filter
                FilterChip(
                    selected = selected,
                    onClick = { activeFilter = filter },
                    label = { Text(stringResource(labelRes)) },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                onClick = { scope.launch { prefs.setSortRecent(!sortRecent) } },
                modifier = Modifier.heightIn(min = 44.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text(
                    if (sortRecent) stringResource(R.string.sort_recent) else stringResource(R.string.sort_title),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            Surface(
                onClick = { scope.launch { prefs.setLibraryLayout(if (layout == "grid") "list" else "grid") } },
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.List,
                        contentDescription = stringResource(R.string.toggle_layout),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(if (layout == "grid") R.string.layout_list else R.string.layout_grid),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.library_empty_filtered),
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                if (query.isNotBlank() || activeFilter != LibraryFilter.ALL) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { query = ""; activeFilter = LibraryFilter.ALL },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.library_clear_filters))
                    }
                }
            }
        } else if (layout == "list") {
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 88.dp),
            ) {
                listItems(filtered, key = { it.id }) { book ->
                    val statusText = localizedStatus(book)
                    val progressPct = (book.progress.coerceIn(0f, 1f) * 100f).roundToInt()
                    val supporting = if (readingStatus(book) == ReadingStatus.READING && progressPct > 0) {
                        "${displayAuthor(book)} · $progressPct%"
                    } else {
                        stringResource(R.string.book_row_description, displayAuthor(book), statusText)
                    }
                    ListItem(
                        headlineContent = {
                            Text(displayTitle(book), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            Text(supporting, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        leadingContent = {
                            CoverWithProgress(
                                book = book,
                                modifier = Modifier.size(width = 48.dp, height = 70.dp),
                                bucket = CoverBucket.THUMBNAIL,
                            )
                        },
                        trailingContent = {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Text(
                                    text = book.format.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        },
                        modifier = Modifier.heightIn(min = 64.dp).clickable { onSelect(book) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 112.dp),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(top = 6.dp, bottom = 92.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(filtered, key = { it.id }) { book ->
                    val authorLabel = displayAuthor(book)
                    val titleLabel = displayTitle(book)
                    val accessibilityLabel = stringResource(R.string.book_accessibility_label, titleLabel, authorLabel)
                    Column(
                        Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelect(book) }
                            .semantics { contentDescription = accessibilityLabel },
                    ) {
                        CoverWithProgress(
                            book = book,
                            modifier = Modifier.fillMaxWidth().aspectRatio(0.68f),
                            bucket = CoverBucket.CARD,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            titleLabel,
                            color = MaterialTheme.colorScheme.onBackground,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            authorLabel,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryEmptyState(
    onImport: () -> Unit,
    onOpenDiscover: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(72.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painterResource(R.drawable.ic_library),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(36.dp),
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(
                stringResource(R.string.empty_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.home_empty_friendly),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.78f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(22.dp))
            Button(onClick = onImport, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.home_add_from_device))
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = onOpenDiscover, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.home_explore_catalog))
            }
        }
    }
}

@Composable
private fun localizedStatus(book: Book): String = stringResource(
    when (readingStatus(book)) {
        ReadingStatus.FINISHED -> R.string.book_status_finished
        ReadingStatus.READING -> R.string.book_status_reading
        ReadingStatus.SAVED -> R.string.book_status_saved
        ReadingStatus.NEW -> R.string.book_status_new
    },
)

@Composable fun displayAuthor(book: Book): String =
    if (book.author.isBlank() || book.author == "Unknown author") stringResource(R.string.unknown_author) else book.author

@Composable fun displayTitle(book: Book): String =
    if (book.title.isBlank() || book.title == "Untitled book") stringResource(R.string.untitled_book) else book.title

@Composable
fun BookRow(
    title: String,
    caption: String,
    books: List<Book>,
    onSelect: (Book) -> Unit,
    onSeeAll: (() -> Unit)? = null,
) {
    if (books.isEmpty()) return
    Column(Modifier.padding(top = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (caption.isNotBlank()) {
                    Text(
                        caption,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (onSeeAll != null && books.size > 3) {
                TextButton(onClick = onSeeAll) {
                    Text(stringResource(R.string.home_see_all))
                }
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            listItems(books, key = { it.id }) { book ->
                val titleLabel = displayTitle(book)
                val authorLabel = displayAuthor(book)
                val accessibilityLabel = stringResource(R.string.book_accessibility_label, titleLabel, authorLabel)
                Column(
                    Modifier
                        .width(114.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onSelect(book) }
                        .semantics { contentDescription = accessibilityLabel },
                ) {
                    CoverWithProgress(
                        book = book,
                        modifier = Modifier.width(114.dp).height(166.dp),
                        bucket = CoverBucket.CARD,
                    )
                    Spacer(Modifier.height(7.dp))
                    Text(
                        titleLabel,
                        color = MaterialTheme.colorScheme.onBackground,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        authorLabel,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun CoverWithProgress(
    book: Book,
    modifier: Modifier = Modifier,
    bucket: CoverBucket = CoverBucket.CARD,
) {
    val status = readingStatus(book)
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.clip(shape)) {
        Cover(book = book, modifier = Modifier.fillMaxSize(), bucket = bucket)
        if (status == ReadingStatus.READING) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(5.dp)
                    .background(Color.Black.copy(alpha = 0.45f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(book.progress.coerceIn(0.04f, 1f))
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        } else if (status == ReadingStatus.FINISHED) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = stringResource(R.string.book_status_finished),
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

private sealed interface CoverState {
    data object Loading : CoverState
    data class Loaded(val bitmap: Bitmap) : CoverState
    data object Fallback : CoverState
}

@Composable
fun Cover(
    book: Book,
    modifier: Modifier = Modifier,
    bucket: CoverBucket = CoverBucket.CARD,
) {
    val path = book.coverPath?.takeIf(String::isNotBlank)
    val initialState = remember(path, bucket) {
        if (path == null) {
            CoverState.Fallback
        } else {
            val cached = CoverBitmapCache.getCached(CoverBitmapCache.localKey(path, bucket))
            if (cached != null) CoverState.Loaded(cached) else CoverState.Loading
        }
    }
    val state by produceState<CoverState>(initialState, path, bucket) {
        if (path == null) {
            value = CoverState.Fallback
            return@produceState
        }
        val cached = CoverBitmapCache.getCached(CoverBitmapCache.localKey(path, bucket))
        if (cached != null) {
            value = CoverState.Loaded(cached)
            return@produceState
        }
        val loaded = CoverBitmapCache.loadLocal(path, bucket)
        value = if (loaded != null) CoverState.Loaded(loaded) else CoverState.Fallback
    }
    val shape = RoundedCornerShape(8.dp)
    val title = displayTitle(book)
    val author = displayAuthor(book)
    when (val current = state) {
        is CoverState.Loaded -> {
            Image(
                bitmap = current.bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.book_cover_description, title),
                modifier = modifier.clip(shape),
                contentScale = ContentScale.Crop,
            )
        }
        CoverState.Loading -> {
            val shimmerAlpha = com.example.readingapp.ui.components.rememberShimmerAlpha(reduceMotion = false)
            Box(
                modifier
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = shimmerAlpha), shape),
            )
        }
        CoverState.Fallback -> {
            val backgrounds = listOf(Color(0xFF334550), Color(0xFF59434A), Color(0xFF425344), Color(0xFF544A36))
            val background = backgrounds[kotlin.math.abs((book.title + book.author).hashCode()) % backgrounds.size]
            val coverDescription = stringResource(R.string.book_accessibility_label, title, author)
            Box(
                modifier.background(background, shape).padding(10.dp).semantics { contentDescription = coverDescription },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(title.take(2).uppercase(), color = Color(0xFFFFD994), fontSize = 20.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        title,
                        color = Color.White,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        author,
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
