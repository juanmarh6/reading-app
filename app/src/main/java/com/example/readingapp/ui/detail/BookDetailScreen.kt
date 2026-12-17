package com.example.readingapp.ui.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readingapp.*
import com.example.readingapp.R
import com.example.readingapp.data.recommendations.SubjectNormalizer
import com.example.readingapp.ui.components.BookRatingSelector
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookDetailScreen(
    book: Book,
    metadataState: MetadataUiState,
    onBack: () -> Unit,
    onOpen: () -> Unit,
    onSaved: (Boolean) -> Unit,
    onFinished: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onRetryMetadata: () -> Unit,
    onRatingChange: (Int) -> Unit = {},
    reduceMotion: Boolean = false,
    isOpening: Boolean = false,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    var fullscreenInspectFace by remember(book.id) { mutableStateOf<BookInspectFace?>(null) }
    val titleLabel = displayTitle(book)
    val authorLabel = displayAuthor(book)
    val progress = book.progress.coerceIn(0f, 1f)
    val percent = (progress * 100f).roundToInt()
    val status = readingStatus(book)

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.detail_delete_title)) },
            text = { Text(stringResource(R.string.detail_delete_message, titleLabel)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(stringResource(R.string.detail_delete_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.detail_delete_cancel))
                }
            },
        )
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                IconButton(onClick = { confirmDelete = true }, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.detail_delete_book),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                InteractiveBook3D(
                    book = book,
                    reduceMotion = reduceMotion,
                    metadataState = metadataState,
                    onRequestFullscreen = { face -> fullscreenInspectFace = face },
                    modifier = Modifier.zIndex(20f),
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val formatHint = if (book.format.equals("pdf", ignoreCase = true)) {
                        stringResource(R.string.detail_format_pdf_hint)
                    } else {
                        stringResource(R.string.detail_format_epub_hint)
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Text(
                            text = formatHint,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = statusLabel(book),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    book.pageCount?.takeIf { it > 0 }?.let { pages ->
                        val pagesText = if (pages == 1) {
                            stringResource(R.string.detail_pages_short_one)
                        } else {
                            stringResource(R.string.detail_pages_short_many, pages)
                        }
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = pagesText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    titleLabel,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    authorLabel,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )

                Spacer(Modifier.height(16.dp))
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.read_progress),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val totalPages = book.pageCount?.takeIf { it > 0 }
                        val progressLabel = when {
                            status == ReadingStatus.FINISHED -> stringResource(R.string.detail_progress_finished)
                            percent <= 0 -> stringResource(R.string.detail_progress_not_started)
                            totalPages != null -> {
                                val currentApproxPage = (progress * totalPages).roundToInt().coerceIn(1, totalPages)
                                stringResource(R.string.detail_progress_with_pages, percent, currentApproxPage, totalPages)
                            }
                            else -> stringResource(R.string.home_continue_progress, percent)
                        }
                        Text(
                            progressLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }

                // Primary action directly above the fold.
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onOpen,
                    enabled = !isOpening,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    if (isOpening) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            stringResource(R.string.opening_book),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    } else {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(if (book.progress > 0f) R.string.continue_reading else R.string.start_reading),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { onSaved(!book.saved) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                    ) {
                        Icon(
                            Icons.Filled.Star,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = if (book.saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(if (book.saved) R.string.saved else R.string.save_book),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = { onFinished(status != ReadingStatus.FINISHED) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                    ) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = if (status == ReadingStatus.FINISHED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(if (status == ReadingStatus.FINISHED) R.string.mark_unfinished else R.string.mark_finished),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                BookRatingSelector(
                    rating = book.userRating,
                    showFinishedPrompt = status == ReadingStatus.FINISHED,
                    onRatingChange = onRatingChange,
                )

                val decodedSubjects = remember(book.subjects) { SubjectNormalizer.decodeSubjects(book.subjects) }
                val hasEditorialDetails = !book.description.isNullOrBlank() ||
                    !book.publisher.isNullOrBlank() ||
                    !book.year.isNullOrBlank() ||
                    !book.isbn.isNullOrBlank() ||
                    (book.pageCount != null && book.pageCount > 0) ||
                    decodedSubjects.isNotEmpty()
                if (hasEditorialDetails) {
                    Spacer(Modifier.height(18.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                stringResource(R.string.detail_book_info),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            book.description?.takeIf(String::isNotBlank)?.let { desc ->
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    desc,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .9f),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (decodedSubjects.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    decodedSubjects.take(6).forEach { subject ->
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        ) {
                                            Text(
                                                text = subject,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                            val facts = buildList {
                                book.pageCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.detail_pages_value, it)) }
                                book.publisher?.takeIf(String::isNotBlank)?.let { add(stringResource(R.string.publisher_value, it)) }
                                book.year?.takeIf(String::isNotBlank)?.let { add(stringResource(R.string.year_value, it)) }
                                book.isbn?.takeIf(String::isNotBlank)?.let { add(stringResource(R.string.isbn_value, it)) }
                            }
                            if (facts.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                facts.forEach { fact ->
                                    Text(
                                        fact,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                MetadataStatus(metadataState, book, onRetryMetadata)
            }
        }
        FullscreenBook3DOverlay(
            visible = fullscreenInspectFace != null,
            book = book,
            initialFace = fullscreenInspectFace ?: BookInspectFace.FRONT,
            reduceMotion = reduceMotion,
            metadataState = metadataState,
            onDismiss = { fullscreenInspectFace = null },
        )
        }
    }
}

enum class MetadataUiState { IDLE, PENDING, AVAILABLE, UNAVAILABLE }

@Composable
private fun MetadataStatus(state: MetadataUiState, book: Book, onRetry: () -> Unit) {
    val hasMissingFields = book.coverPath.isNullOrBlank() ||
        book.description.isNullOrBlank() ||
        book.publisher.isNullOrBlank() ||
        book.year.isNullOrBlank() ||
        book.subjects.isNullOrBlank()

    when (state) {
        MetadataUiState.PENDING -> Row(
            Modifier.fillMaxWidth().padding(top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.metadata_pending),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        MetadataUiState.AVAILABLE, MetadataUiState.IDLE -> if (hasMissingFields) {
            TextButton(
                onClick = onRetry,
                modifier = Modifier.padding(top = 10.dp).heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.detail_complete_info))
            }
        }
        MetadataUiState.UNAVAILABLE -> Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.metadata_unavailable),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
private fun statusLabel(book: Book): String = stringResource(
    when (readingStatus(book)) {
        ReadingStatus.FINISHED -> R.string.book_status_finished
        ReadingStatus.READING -> R.string.book_status_reading
        ReadingStatus.SAVED -> R.string.book_status_saved
        ReadingStatus.NEW -> R.string.book_status_new
    },
)
