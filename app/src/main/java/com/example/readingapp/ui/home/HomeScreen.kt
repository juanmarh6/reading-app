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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readingapp.*
import com.example.readingapp.R
import com.example.readingapp.data.recommendations.ExternalRecommendation
import com.example.readingapp.data.recommendations.ExternalRecommendationsStatus
import com.example.readingapp.data.recommendations.LocalRecommendation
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
    localRecommendations: List<LocalRecommendation> = emptyList(),
    externalRecommendations: List<ExternalRecommendation> = emptyList(),
    externalRecommendationsStatus: ExternalRecommendationsStatus = ExternalRecommendationsStatus.NO_SIGNALS,
    loadExternalCover: suspend (Int) -> Bitmap? = { null },
    onSelectExternalRecommendation: (ExternalRecommendation) -> Unit = {},
    onDismissExternalRecommendation: (ExternalRecommendation) -> Unit = {},
    onRefreshExternalRecommendations: () -> Unit = {},
) {
    val sections = remember(books) {
        val continuing = books
            .filter { readingStatus(it) == ReadingStatus.READING }
            .maxByOrNull { it.lastOpenedAt ?: it.importedAt }
        val otherReading = books
            .filter { readingStatus(it) == ReadingStatus.READING && it.id != continuing?.id }
            .sortedByDescending { it.lastOpenedAt ?: it.importedAt }
        val saved = books
            .filter { it.saved && readingStatus(it) != ReadingStatus.READING }
            .sortedByDescending { it.importedAt }
        val recent = books
            .filter { it.id != continuing?.id || books.size > 1 }
            .sortedByDescending { it.importedAt }
            .take(10)
        val finished = books
            .filter { readingStatus(it) == ReadingStatus.FINISHED }
            .sortedByDescending { it.lastOpenedAt ?: it.importedAt }
        val unreadDiscovery = books
            .filter { readingStatus(it) == ReadingStatus.NEW }
            .sortedBy { it.title.lowercase() }
            .take(10)
        HomeSections(continuing, otherReading, saved, recent, finished, unreadDiscovery)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(modifier),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            Text(
                stringResource(R.string.app_name),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(R.string.app_tagline),
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = .72f),
                style = MaterialTheme.typography.bodyMedium,
            )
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
                        ContinueReadingHeroCard(
                            book = hero,
                            onContinue = { onContinueReading(hero) },
                            onSelectDetail = { onSelect(hero) },
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                        )
                    }
                }
                if (sections.otherReading.isNotEmpty()) {
                    item(key = "row-reading") {
                        BookRow(
                            title = stringResource(R.string.currently_reading),
                            caption = "",
                            books = sections.otherReading,
                            onSelect = onSelect,
                            onSeeAll = onOpenLibrary,
                        )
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
                if (sections.saved.isNotEmpty()) {
                    item(key = "row-saved") {
                        BookRow(
                            title = stringResource(R.string.section_saved),
                            caption = "",
                            books = sections.saved,
                            onSelect = onSelect,
                            onSeeAll = onOpenLibrary,
                        )
                    }
                }
                if (sections.recent.isNotEmpty()) {
                    item(key = "row-recent") {
                        BookRow(
                            title = stringResource(R.string.recently_added),
                            caption = "",
                            books = sections.recent,
                            onSelect = onSelect,
                            onSeeAll = onOpenLibrary,
                        )
                    }
                }
                if (sections.finished.isNotEmpty()) {
                    item(key = "row-finished") {
                        BookRow(
                            title = stringResource(R.string.finished_books),
                            caption = "",
                            books = sections.finished,
                            onSelect = onSelect,
                            onSeeAll = onOpenLibrary,
                        )
                    }
                }
                if (localRecommendations.isEmpty() && sections.unreadDiscovery.isNotEmpty() && books.size > 4) {
                    item(key = "row-discover-local") {
                        BookRow(
                            title = stringResource(R.string.discover_local),
                            caption = "",
                            books = sections.unreadDiscovery,
                            onSelect = onSelect,
                            onSeeAll = onOpenLibrary,
                        )
                    }
                }
            }
        }
    }
}

private data class HomeSections(
    val continuing: Book?,
    val otherReading: List<Book>,
    val saved: List<Book>,
    val recent: List<Book>,
    val finished: List<Book>,
    val unreadDiscovery: List<Book>,
)

@Composable
private fun ContinueReadingHeroCard(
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
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onSelectDetail),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(
                book = book,
                modifier = Modifier.size(width = 90.dp, height = 132.dp),
                bucket = CoverBucket.CARD,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.section_continue),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = displayTitle(book),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = displayAuthor(book),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .weight(1f)
                            .height(6.dp)
                            .clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surface,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.home_continue_progress, percent),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onContinue,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.continue_reading))
                }
            }
        }
    }
}
