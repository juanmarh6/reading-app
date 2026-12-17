package com.example.readingapp.ui.home

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import com.example.readingapp.ui.components.BookshelfSection
import com.example.readingapp.ui.components.CoverBucket
import com.example.readingapp.ui.components.ExternalRecommendationsSection
import com.example.readingapp.ui.components.LocalRecommendationsRow
import kotlin.math.roundToInt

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
    homeLayout: String = "spines",
    onToggleHomeLayout: () -> Unit = {},
    localRecommendations: List<LocalRecommendation> = emptyList(),
    externalRecommendations: List<ExternalRecommendation> = emptyList(),
    externalRecommendationsStatus: ExternalRecommendationsStatus = ExternalRecommendationsStatus.NO_SIGNALS,
    loadExternalCover: suspend (Int) -> Bitmap? = { null },
    onSelectExternalRecommendation: (ExternalRecommendation) -> Unit = {},
    onDismissExternalRecommendation: (ExternalRecommendation) -> Unit = {},
    onRefreshExternalRecommendations: () -> Unit = {},
) {
    val isBookshelfMode = homeLayout != "covers"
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
                Text(
                    stringResource(R.string.app_tagline),
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (books.isNotEmpty()) {
                HomeViewModeToggle(
                    isBookshelfMode = isBookshelfMode,
                    onToggle = onToggleHomeLayout,
                )
            }
        }

        if (books.isEmpty()) {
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
        } else {
            LazyColumn(
                Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 96.dp),
            ) {
                sections.continuing?.let { hero ->
                    item(key = "hero-continue") {
                        ContinueReadingCompactCard(
                            book = hero,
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
                text = stringResource(R.string.home_view_spines),
                selected = isBookshelfMode,
            )
            ViewModeChipLabel(
                text = stringResource(R.string.home_view_covers),
                selected = !isBookshelfMode,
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
    onContinue: () -> Unit,
    onSelectDetail: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = book.progress.coerceIn(0f, 1f)
    val percent = (progress * 100f).roundToInt()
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
                    text = stringResource(R.string.section_continue),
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
                        text = stringResource(R.string.home_continue_progress, percent),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            FilledIconButton(
                onClick = onContinue,
                modifier = Modifier.size(44.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = stringResource(R.string.continue_reading),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}
