package com.example.readingapp.ui.home

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readingapp.*
import com.example.readingapp.R
import com.example.readingapp.data.recommendations.ExternalRecommendation
import com.example.readingapp.data.recommendations.ExternalRecommendationsStatus
import com.example.readingapp.data.recommendations.LocalRecommendation
import com.example.readingapp.ui.components.BookshelfLoadingSkeleton
import com.example.readingapp.ui.components.BookshelfSection
import com.example.readingapp.ui.components.CoverBucket
import com.example.readingapp.ui.components.ExternalRecommendationsSection
import com.example.readingapp.ui.components.LocalRecommendationsRow
import kotlin.math.roundToInt

private enum class HomeContentState { LOADING, EMPTY, CONTENT }

@Composable
fun HomeScreen(
    books: List<Book>,
    onSelect: (Book) -> Unit,
    onContinueReading: (Book) -> Unit,
    onImport: () -> Unit,
    onOpenDiscover: () -> Unit,
    onOpenLibrary: () -> Unit,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    isImporting: Boolean = false,
    isDetectingGenres: Boolean = false,
    openingBookId: String? = null,
    homeLayout: String = "covers",
    onToggleHomeLayout: () -> Unit = {},
    homeShelfMode: HomeShelfMode = HomeShelfMode.MAIN,
    onSelectHomeShelfMode: (HomeShelfMode) -> Unit = {},
    onDetectMissingGenres: (List<Book>) -> Unit = {},
    localRecommendations: List<LocalRecommendation> = emptyList(),
    externalRecommendations: List<ExternalRecommendation> = emptyList(),
    externalRecommendationsStatus: ExternalRecommendationsStatus = ExternalRecommendationsStatus.NO_SIGNALS,
    loadExternalCover: suspend (Int) -> Bitmap? = { null },
    onSelectExternalRecommendation: (ExternalRecommendation) -> Unit = {},
    onDismissExternalRecommendation: (ExternalRecommendation) -> Unit = {},
    onRefreshExternalRecommendations: () -> Unit = {},
) {
    val isBookshelfMode = homeLayout != "covers"
    val contentState = when {
        isLoading -> HomeContentState.LOADING
        books.isEmpty() -> HomeContentState.EMPTY
        else -> HomeContentState.CONTENT
    }

    var selectedGenreId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedTypeName by rememberSaveable { mutableStateOf<String?>(null) }

    val sections = remember(books) {
        val allReading = books
            .filter { readingStatus(it) == ReadingStatus.READING }
            .sortedByDescending { it.lastOpenedAt ?: it.importedAt }
        val continuing = allReading.firstOrNull()
        val otherReading = allReading.drop(1)
        val saved = books
            .filter { it.saved && readingStatus(it) != ReadingStatus.READING }
            .sortedByDescending { it.importedAt }
        val recent = books
            .sortedByDescending { maxOf(it.lastOpenedAt ?: 0L, it.importedAt) }
            .take(12)
        val finished = books
            .filter { readingStatus(it) == ReadingStatus.FINISHED }
            .sortedByDescending { it.lastOpenedAt ?: it.importedAt }
        val unreadDiscovery = books
            .filter { readingStatus(it) == ReadingStatus.NEW }
            .sortedBy { it.title.lowercase() }
            .take(12)
        val compactPrimaryShelf = if (books.size <= 6) {
            books.sortedWith(
                compareBy<Book> {
                    when (readingStatus(it)) {
                        ReadingStatus.READING -> 0
                        ReadingStatus.SAVED -> 1
                        ReadingStatus.NEW -> 2
                        ReadingStatus.FINISHED -> 3
                    }
                }.thenByDescending { maxOf(it.lastOpenedAt ?: 0L, it.importedAt) },
            )
        } else {
            emptyList()
        }
        HomeSections(
            continuing = continuing,
            allReading = allReading,
            otherReading = otherReading,
            saved = saved,
            recent = recent,
            finished = finished,
            unreadDiscovery = unreadDiscovery,
            compactPrimaryShelf = compactPrimaryShelf,
        )
    }

    val genreGroups = remember(books) { ShelfGrouper.groupByGenre(books) }
    val typeGroups = remember(books) { ShelfGrouper.groupByType(books) }

    // Clear filter chip if its group disappeared after deleting/editing books.
    LaunchedEffect(genreGroups) {
        if (selectedGenreId != null && genreGroups.none { it.id == selectedGenreId }) {
            selectedGenreId = null
        }
    }
    LaunchedEffect(typeGroups) {
        if (selectedTypeName != null && typeGroups.none { it.kind.name == selectedTypeName }) {
            selectedTypeName = null
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(modifier),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.app_name),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.headlineMedium,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold,
                )
                val subtitle = if (!isLoading && books.isNotEmpty()) {
                    val countPart = if (books.size == 1) {
                        stringResource(R.string.shelf_volume_count_one)
                    } else {
                        stringResource(R.string.shelf_volume_count_many, books.size)
                    }
                    if (sections.allReading.isNotEmpty()) {
                        stringResource(R.string.home_summary_volumes_reading, countPart, sections.allReading.size)
                    } else {
                        countPart
                    }
                } else {
                    stringResource(R.string.app_tagline)
                }
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!isLoading && books.isNotEmpty()) {
                HomeViewModeToggle(
                    isBookshelfMode = isBookshelfMode,
                    onToggle = onToggleHomeLayout,
                )
            }
        }

        AnimatedVisibility(
            visible = isImporting,
            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(180)) + expandVertically(),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(160)) + shrinkVertically(),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(R.string.home_importing_book),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }

        AnimatedContent(
            targetState = contentState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            transitionSpec = {
                if (reduceMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(tween(240)) togetherWith fadeOut(tween(180))
                }
            },
            label = "homeStateTransition",
        ) { state ->
            when (state) {
                HomeContentState.LOADING -> BookshelfLoadingSkeleton(reduceMotion = reduceMotion)
                HomeContentState.EMPTY -> HomeEmptyState(
                    onImport = onImport,
                    onOpenDiscover = onOpenDiscover,
                )
                HomeContentState.CONTENT -> Column(Modifier.fillMaxSize()) {
                    // Quick 1-tap bookshelf organization bar: Principal · Por género · Por tipo
                    HomeShelfModeBar(
                        selected = homeShelfMode,
                        onSelect = onSelectHomeShelfMode,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )

                    AnimatedContent(
                        targetState = Pair(homeShelfMode, isBookshelfMode),
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        transitionSpec = {
                            if (reduceMotion) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                fadeIn(tween(200)) togetherWith fadeOut(tween(140))
                            }
                        },
                        label = "homeShelfModeAndLayoutTransition",
                    ) { (shelfMode, bookshelfMode) ->
                        when (shelfMode) {
                            HomeShelfMode.MAIN -> MainHomeBookshelves(
                                books = books,
                                sections = sections,
                                isBookshelfMode = bookshelfMode,
                                reduceMotion = reduceMotion,
                                openingBookId = openingBookId,
                                onSelect = onSelect,
                                onContinueReading = onContinueReading,
                                onOpenLibrary = onOpenLibrary,
                                localRecommendations = localRecommendations,
                                externalRecommendations = externalRecommendations,
                                externalRecommendationsStatus = externalRecommendationsStatus,
                                loadExternalCover = loadExternalCover,
                                onSelectExternalRecommendation = onSelectExternalRecommendation,
                                onDismissExternalRecommendation = onDismissExternalRecommendation,
                                onRefreshExternalRecommendations = onRefreshExternalRecommendations,
                            )
                            HomeShelfMode.GENRE -> GenreHomeBookshelves(
                                groups = genreGroups,
                                selectedGenreId = selectedGenreId,
                                onSelectGenreId = { selectedGenreId = it },
                                isBookshelfMode = bookshelfMode,
                                reduceMotion = reduceMotion,
                                isDetectingGenres = isDetectingGenres,
                                onDetectMissingGenres = onDetectMissingGenres,
                                onSelect = onSelect,
                                onOpenLibrary = onOpenLibrary,
                            )
                            HomeShelfMode.TYPE -> TypeHomeBookshelves(
                                groups = typeGroups,
                                selectedTypeName = selectedTypeName,
                                onSelectTypeName = { selectedTypeName = it },
                                isBookshelfMode = bookshelfMode,
                                reduceMotion = reduceMotion,
                                onSelect = onSelect,
                                onOpenLibrary = onOpenLibrary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeShelfModeBar(
    selected: HomeShelfMode,
    onSelect: (HomeShelfMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            val items = listOf(
                HomeShelfMode.MAIN to R.string.home_mode_main,
                HomeShelfMode.GENRE to R.string.home_mode_genre,
                HomeShelfMode.TYPE to R.string.home_mode_type,
            )
            items.forEach { (mode, labelRes) ->
                val active = selected == mode
                Surface(
                    onClick = { onSelect(mode) },
                    shape = RoundedCornerShape(11.dp),
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0f),
                    modifier = Modifier.weight(1f).heightIn(min = 36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp, vertical = 7.dp)) {
                        Text(
                            text = stringResource(labelRes),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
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
private fun MainHomeBookshelves(
    books: List<Book>,
    sections: HomeSections,
    isBookshelfMode: Boolean,
    reduceMotion: Boolean,
    openingBookId: String?,
    onSelect: (Book) -> Unit,
    onContinueReading: (Book) -> Unit,
    onOpenLibrary: () -> Unit,
    localRecommendations: List<LocalRecommendation>,
    externalRecommendations: List<ExternalRecommendation>,
    externalRecommendationsStatus: ExternalRecommendationsStatus,
    loadExternalCover: suspend (Int) -> Bitmap?,
    onSelectExternalRecommendation: (ExternalRecommendation) -> Unit,
    onDismissExternalRecommendation: (ExternalRecommendation) -> Unit,
    onRefreshExternalRecommendations: () -> Unit,
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
    ) {
        sections.continuing?.let { hero ->
            item(key = "hero-continue") {
                ContinueReadingCompactCard(
                    book = hero,
                    isOpening = openingBookId == hero.id,
                    onContinue = { onContinueReading(hero) },
                    onSelectDetail = { onSelect(hero) },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
        }

        if (isBookshelfMode && sections.compactPrimaryShelf.isNotEmpty()) {
            item(key = "shelf-primary-compact") {
                BookshelfSection(
                    title = stringResource(R.string.shelf_your_bookshelf),
                    books = sections.compactPrimaryShelf,
                    onSelect = onSelect,
                    reduceMotion = reduceMotion,
                    onSeeAll = onOpenLibrary,
                )
            }
        } else {
            val readingRowBooks = if (isBookshelfMode) sections.allReading else sections.otherReading
            if (readingRowBooks.isNotEmpty()) {
                item(key = "row-reading") {
                    HomeCollectionSection(
                        title = stringResource(R.string.currently_reading),
                        books = readingRowBooks,
                        isBookshelfMode = isBookshelfMode,
                        reduceMotion = reduceMotion,
                        onSelect = onSelect,
                        onSeeAll = onOpenLibrary,
                    )
                }
            }
            if (sections.saved.isNotEmpty()) {
                item(key = "row-saved") {
                    HomeCollectionSection(
                        title = stringResource(R.string.section_saved),
                        books = sections.saved,
                        isBookshelfMode = isBookshelfMode,
                        reduceMotion = reduceMotion,
                        onSelect = onSelect,
                        onSeeAll = onOpenLibrary,
                    )
                }
            }
            if (sections.recent.isNotEmpty()) {
                item(key = "row-recent") {
                    HomeCollectionSection(
                        title = stringResource(R.string.recently_added),
                        books = sections.recent,
                        isBookshelfMode = isBookshelfMode,
                        reduceMotion = reduceMotion,
                        onSelect = onSelect,
                        onSeeAll = onOpenLibrary,
                    )
                }
            }
            if (sections.finished.isNotEmpty()) {
                item(key = "row-finished") {
                    HomeCollectionSection(
                        title = stringResource(R.string.finished_books),
                        books = sections.finished,
                        isBookshelfMode = isBookshelfMode,
                        reduceMotion = reduceMotion,
                        onSelect = onSelect,
                        onSeeAll = onOpenLibrary,
                    )
                }
            }
            if (localRecommendations.isEmpty() && sections.unreadDiscovery.isNotEmpty() && books.size > 4) {
                item(key = "row-discover-local") {
                    HomeCollectionSection(
                        title = stringResource(R.string.discover_local),
                        books = sections.unreadDiscovery,
                        isBookshelfMode = isBookshelfMode,
                        reduceMotion = reduceMotion,
                        onSelect = onSelect,
                        onSeeAll = onOpenLibrary,
                    )
                }
            }
        }

        if (localRecommendations.isNotEmpty()) {
            item(key = "row-local-recommendations") {
                LocalRecommendationsRow(
                    recommendations = localRecommendations,
                    onSelect = onSelect,
                    onSeeAll = onOpenLibrary,
                )
            }
        }
        if (externalRecommendationsStatus != ExternalRecommendationsStatus.NO_SIGNALS &&
            (externalRecommendations.isNotEmpty() || externalRecommendationsStatus == ExternalRecommendationsStatus.LOADING || externalRecommendationsStatus == ExternalRecommendationsStatus.ERROR)
        ) {
            item(key = "row-external-recommendations") {
                ExternalRecommendationsSection(
                    title = stringResource(R.string.rec_external_title),
                    recommendations = externalRecommendations,
                    status = externalRecommendationsStatus,
                    loadCover = loadExternalCover,
                    onSelect = onSelectExternalRecommendation,
                    onDismiss = onDismissExternalRecommendation,
                    onRefresh = onRefreshExternalRecommendations,
                )
            }
        }
    }
}

@Composable
private fun GenreHomeBookshelves(
    groups: List<GenreShelfGroup>,
    selectedGenreId: String?,
    onSelectGenreId: (String?) -> Unit,
    isBookshelfMode: Boolean,
    reduceMotion: Boolean,
    isDetectingGenres: Boolean,
    onDetectMissingGenres: (List<Book>) -> Unit,
    onSelect: (Book) -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val visibleGroups = remember(groups, selectedGenreId) {
        if (selectedGenreId == null) groups else groups.filter { it.id == selectedGenreId }
    }
    val uncategorizedBooks = remember(groups) {
        groups.firstOrNull { it.bucket == GenreBucketKey.UNCATEGORIZED }?.books.orEmpty()
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
    ) {
        if (groups.size > 1) {
            item(key = "genre-chips") {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "genre-all") {
                        FilterChip(
                            selected = selectedGenreId == null,
                            onClick = { onSelectGenreId(null) },
                            label = { Text(stringResource(R.string.home_filter_all)) },
                        )
                    }
                    items(groups, key = { it.id }) { group ->
                        val label = genreGroupLabel(group)
                        FilterChip(
                            selected = selectedGenreId == group.id,
                            onClick = { onSelectGenreId(if (selectedGenreId == group.id) null else group.id) },
                            label = { Text("$label (${group.books.size})") },
                        )
                    }
                }
            }
        }

        if (uncategorizedBooks.isNotEmpty()) {
            item(key = "detect-genres-banner") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (isDetectingGenres) {
                                stringResource(R.string.home_detecting_genres)
                            } else {
                                "${stringResource(R.string.shelf_genre_uncategorized)} (${uncategorizedBooks.size})"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        if (isDetectingGenres) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            TextButton(
                                onClick = { onDetectMissingGenres(uncategorizedBooks) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.heightIn(min = 36.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.home_detect_genres_action),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }
        }

        items(visibleGroups, key = { "genre-shelf-${it.id}" }) { group ->
            HomeCollectionSection(
                title = genreGroupLabel(group),
                books = group.books,
                isBookshelfMode = isBookshelfMode,
                reduceMotion = reduceMotion,
                onSelect = onSelect,
                onSeeAll = onOpenLibrary,
            )
        }
    }
}

@Composable
private fun TypeHomeBookshelves(
    groups: List<TypeShelfGroup>,
    selectedTypeName: String?,
    onSelectTypeName: (String?) -> Unit,
    isBookshelfMode: Boolean,
    reduceMotion: Boolean,
    onSelect: (Book) -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val visibleGroups = remember(groups, selectedTypeName) {
        if (selectedTypeName == null) groups else groups.filter { it.kind.name == selectedTypeName }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp),
    ) {
        if (groups.size > 1) {
            item(key = "type-chips") {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "type-all") {
                        FilterChip(
                            selected = selectedTypeName == null,
                            onClick = { onSelectTypeName(null) },
                            label = { Text(stringResource(R.string.home_filter_all)) },
                        )
                    }
                    items(groups, key = { it.kind.name }) { group ->
                        val chipLabel = typeChipLabel(group.kind)
                        FilterChip(
                            selected = selectedTypeName == group.kind.name,
                            onClick = {
                                onSelectTypeName(if (selectedTypeName == group.kind.name) null else group.kind.name)
                            },
                            label = { Text("$chipLabel (${group.books.size})") },
                        )
                    }
                }
            }
        }

        items(visibleGroups, key = { "type-shelf-${it.kind.name}" }) { group ->
            HomeCollectionSection(
                title = typeShelfTitle(group.kind),
                books = group.books,
                isBookshelfMode = isBookshelfMode,
                reduceMotion = reduceMotion,
                onSelect = onSelect,
                onSeeAll = onOpenLibrary,
            )
        }
    }
}

@Composable
private fun genreGroupLabel(group: GenreShelfGroup): String = when (group.bucket) {
    GenreBucketKey.FANTASY -> stringResource(R.string.shelf_genre_fantasy)
    GenreBucketKey.SCIFI -> stringResource(R.string.shelf_genre_scifi)
    GenreBucketKey.MYSTERY_THRILLER -> stringResource(R.string.shelf_genre_mystery_thriller)
    GenreBucketKey.HORROR -> stringResource(R.string.shelf_genre_horror)
    GenreBucketKey.ROMANCE -> stringResource(R.string.shelf_genre_romance)
    GenreBucketKey.HISTORY_BIO -> stringResource(R.string.shelf_genre_history_bio)
    GenreBucketKey.PHILOSOPHY_ESSAY -> stringResource(R.string.shelf_genre_philosophy_essay)
    GenreBucketKey.SCIENCE_TECH -> stringResource(R.string.shelf_genre_science_tech)
    GenreBucketKey.ADVENTURE -> stringResource(R.string.shelf_genre_adventure)
    GenreBucketKey.POETRY_DRAMA -> stringResource(R.string.shelf_genre_poetry_drama)
    GenreBucketKey.SHORT_STORIES -> stringResource(R.string.shelf_genre_short_stories)
    GenreBucketKey.COMICS -> stringResource(R.string.shelf_genre_comics)
    GenreBucketKey.CUSTOM -> group.customLabel ?: stringResource(R.string.shelf_genre_uncategorized)
    GenreBucketKey.UNCATEGORIZED -> stringResource(R.string.shelf_genre_uncategorized)
}

@Composable
private fun typeShelfTitle(kind: TypeShelfKind): String = when (kind) {
    TypeShelfKind.EPUB -> stringResource(R.string.type_shelf_epub)
    TypeShelfKind.PDF -> stringResource(R.string.type_shelf_pdf)
    TypeShelfKind.SHORT_READS -> stringResource(R.string.type_shelf_short)
    TypeShelfKind.MEDIUM_READS -> stringResource(R.string.type_shelf_medium)
    TypeShelfKind.LONG_READS -> stringResource(R.string.type_shelf_long)
    TypeShelfKind.SAVED -> stringResource(R.string.section_saved)
    TypeShelfKind.FINISHED -> stringResource(R.string.finished_books)
}

@Composable
private fun typeChipLabel(kind: TypeShelfKind): String = when (kind) {
    TypeShelfKind.EPUB -> stringResource(R.string.type_chip_epub)
    TypeShelfKind.PDF -> stringResource(R.string.type_chip_pdf)
    TypeShelfKind.SHORT_READS -> stringResource(R.string.type_chip_short)
    TypeShelfKind.MEDIUM_READS -> stringResource(R.string.type_chip_medium)
    TypeShelfKind.LONG_READS -> stringResource(R.string.type_chip_long)
    TypeShelfKind.SAVED -> stringResource(R.string.saved_books)
    TypeShelfKind.FINISHED -> stringResource(R.string.finished_books)
}

@Composable
private fun HomeEmptyState(
    onImport: () -> Unit,
    onOpenDiscover: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .padding(28.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(76.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painterResource(R.drawable.ic_library),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(38.dp),
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.empty_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.home_empty_friendly),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .78f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = onImport,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.home_add_from_device))
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onOpenDiscover,
                modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
            ) {
                Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.home_explore_catalog))
            }
        }
    }
}

@Composable
private fun HomeCollectionSection(
    title: String,
    books: List<Book>,
    isBookshelfMode: Boolean,
    reduceMotion: Boolean,
    onSelect: (Book) -> Unit,
    onSeeAll: () -> Unit,
) {
    if (isBookshelfMode) {
        BookshelfSection(
            title = title,
            books = books,
            onSelect = onSelect,
            reduceMotion = reduceMotion,
            onSeeAll = onSeeAll,
        )
    } else {
        BookRow(
            title = title,
            caption = "",
            books = books,
            onSelect = onSelect,
            onSeeAll = onSeeAll,
        )
    }
}

@Composable
private fun HomeViewModeToggle(
    isBookshelfMode: Boolean,
    onToggle: () -> Unit,
) {
    val toggleA11y = stringResource(R.string.home_toggle_view_a11y)
    Surface(
        onClick = onToggle,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.semantics { contentDescription = toggleA11y },
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ViewModeChipLabel(
                text = stringResource(R.string.home_view_covers),
                selected = !isBookshelfMode,
            )
            ViewModeChipLabel(
                text = stringResource(R.string.home_view_spines),
                selected = isBookshelfMode,
            )
        }
    }
}

@Composable
private fun ViewModeChipLabel(text: String, selected: Boolean) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

private data class HomeSections(
    val continuing: Book?,
    val allReading: List<Book>,
    val otherReading: List<Book>,
    val saved: List<Book>,
    val recent: List<Book>,
    val finished: List<Book>,
    val unreadDiscovery: List<Book>,
    val compactPrimaryShelf: List<Book>,
)

@Composable
private fun ContinueReadingCompactCard(
    book: Book,
    isOpening: Boolean,
    onContinue: () -> Unit,
    onSelectDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = book.progress.coerceIn(0f, 1f)
    val percent = (progress * 100f).roundToInt()
    val totalPages = book.pageCount?.takeIf { it > 0 }
    val progressCaption = if (totalPages != null && percent > 0) {
        val currentApprox = (progress * totalPages).roundToInt().coerceIn(1, totalPages)
        stringResource(R.string.detail_progress_with_pages, percent, currentApprox, totalPages)
    } else {
        stringResource(R.string.home_continue_progress, percent)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onSelectDetail),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(
                book = book,
                modifier = Modifier.size(width = 50.dp, height = 74.dp),
                bucket = CoverBucket.THUMBNAIL,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (isOpening) stringResource(R.string.opening_book) else stringResource(R.string.section_continue),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = displayTitle(book),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = displayAuthor(book),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(7.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surface,
                    )
                    Text(
                        text = progressCaption,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            FilledIconButton(
                onClick = onContinue,
                enabled = !isOpening,
                modifier = Modifier.size(44.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                    disabledContentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                if (isOpening) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Icon(
                        Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.continue_reading),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}
