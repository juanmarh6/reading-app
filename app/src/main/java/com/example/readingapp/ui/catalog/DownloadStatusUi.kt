package com.example.readingapp.ui.catalog

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.Book
import com.example.readingapp.R
import com.example.readingapp.data.catalog.CatalogErrorKind
import kotlinx.coroutines.delay

/** Human-readable, jargon-free status line for any download phase. */
@Composable
fun downloadPhaseLabel(task: CatalogDownloadTask): String = when (task.phase) {
    CatalogDownloadPhase.CONNECTING -> stringResource(R.string.download_phase_connecting)
    CatalogDownloadPhase.DOWNLOADING -> {
        val total = task.totalBytes
        val p = task.progress
        if (total != null && total > 0L && p != null) {
            val pct = (p * 100f).toInt().coerceIn(1, 99)
            stringResource(
                R.string.download_phase_progress_known,
                pct,
                CatalogDownloadManager.formatBytes(task.bytesReceived),
                CatalogDownloadManager.formatBytes(total),
            )
        } else if (task.bytesReceived > 0L) {
            stringResource(
                R.string.download_phase_progress_unknown,
                CatalogDownloadManager.formatBytes(task.bytesReceived),
            )
        } else {
            stringResource(R.string.catalog_importing)
        }
    }
    CatalogDownloadPhase.IMPORTING -> stringResource(R.string.download_phase_importing)
    CatalogDownloadPhase.COMPLETED -> stringResource(R.string.download_phase_completed)
    CatalogDownloadPhase.FAILED -> when (task.errorKind) {
        CatalogErrorKind.SERVER_BUSY, CatalogErrorKind.RATE_LIMIT -> stringResource(R.string.download_phase_failed_server_busy)
        CatalogErrorKind.NO_CONNECTION -> stringResource(R.string.download_phase_failed_no_connection)
        CatalogErrorKind.TIMEOUT -> stringResource(R.string.download_phase_failed_timeout)
        CatalogErrorKind.PARSE -> stringResource(R.string.download_phase_failed_invalid_file)
        CatalogErrorKind.HTTP -> stringResource(R.string.download_phase_failed_http)
        CatalogErrorKind.PROVIDER -> stringResource(R.string.download_phase_failed_provider)
        else -> stringResource(R.string.download_phase_failed)
    }
}

/**
 * Floating, informative download status pill + expandable queue sheet.
 *
 * Shown across all tabs and book detail screens whenever a download is running,
 * just finished, or failed — and completely hidden when nothing needs attention.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlobalDownloadStatusBar(
    tasks: Map<String, CatalogDownloadTask>,
    onReadNow: (Book) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onDismissBanner: (String) -> Unit,
    onClearFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var sheetOpen by remember { mutableStateOf(false) }

    val allTasks = remember(tasks) {
        tasks.values.sortedWith(
            compareBy<CatalogDownloadTask> {
                when (it.status) {
                    CatalogDownloadStatus.DOWNLOADING -> 0
                    CatalogDownloadStatus.FAILED -> 1
                    CatalogDownloadStatus.COMPLETED -> 2
                }
            }.thenByDescending { it.updatedAtMs },
        )
    }
    val active = remember(allTasks) { allTasks.filter { it.status == CatalogDownloadStatus.DOWNLOADING } }
    val headlineTask = remember(allTasks, active) {
        active.firstOrNull()
            ?: allTasks.firstOrNull { !it.bannerDismissed }
    }

    // Auto-dismiss a completed pill gently after 8 seconds so it never lingers forever.
    LaunchedEffect(headlineTask?.key, headlineTask?.status, headlineTask?.updatedAtMs) {
        val current = headlineTask ?: return@LaunchedEffect
        if (current.status == CatalogDownloadStatus.COMPLETED && active.isEmpty()) {
            delay(8_000L)
            onDismissBanner(current.key)
        }
    }

    if (sheetOpen && allTasks.isNotEmpty()) {
        DownloadsSheet(
            tasks = allTasks,
            onReadNow = { book ->
                sheetOpen = false
                onReadNow(book)
            },
            onRetry = onRetry,
            onCancel = onCancel,
            onClearFinished = {
                onClearFinished()
                if (active.isEmpty()) sheetOpen = false
            },
            onDismiss = { sheetOpen = false },
        )
    }

    AnimatedVisibility(
        visible = headlineTask != null,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = modifier,
    ) {
        val task = headlineTask ?: return@AnimatedVisibility
        val multipleActive = active.size > 1
        val titleText = if (multipleActive) {
            stringResource(R.string.download_multi_active, active.size)
        } else {
            task.title.ifBlank { stringResource(R.string.untitled_book) }
        }
        val subtitleText = if (multipleActive) {
            "${task.title.ifBlank { stringResource(R.string.untitled_book) }} · ${stringResource(R.string.download_tap_details)}"
        } else {
            downloadPhaseLabel(task)
        }

        val containerColor = when (task.status) {
            CatalogDownloadStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
            CatalogDownloadStatus.COMPLETED -> MaterialTheme.colorScheme.primaryContainer
            CatalogDownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.surfaceContainerHigh
        }
        val contentColor = when (task.status) {
            CatalogDownloadStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
            CatalogDownloadStatus.COMPLETED -> MaterialTheme.colorScheme.onPrimaryContainer
            CatalogDownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.onSurface
        }

        Surface(
            onClick = { sheetOpen = true },
            shape = RoundedCornerShape(16.dp),
            color = containerColor,
            contentColor = contentColor,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
            shadowElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DownloadLeadingBadge(task = task, multipleActive = multipleActive)

                    Column(Modifier.weight(1f)) {
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(1.dp))
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor.copy(alpha = 0.82f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (task.status == CatalogDownloadStatus.FAILED && !task.errorDetail.isNullOrBlank()) {
                            Text(
                                text = task.errorDetail,
                                style = MaterialTheme.typography.labelSmall,
                                color = contentColor.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    when (task.status) {
                        CatalogDownloadStatus.COMPLETED -> {
                            task.importedBook?.let { saved ->
                                FilledTonalButton(
                                    onClick = {
                                        onDismissBanner(task.key)
                                        onReadNow(saved)
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.height(36.dp),
                                ) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.download_read_short), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                            IconButton(
                                onClick = { onDismissBanner(task.key) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.download_dismiss),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        CatalogDownloadStatus.FAILED -> {
                            TextButton(
                                onClick = { onRetry(task.key) },
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                modifier = Modifier.height(36.dp),
                            ) {
                                Text(stringResource(R.string.retry), color = contentColor, fontWeight = FontWeight.SemiBold)
                            }
                            IconButton(
                                onClick = { onDismissBanner(task.key) },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.download_dismiss),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        CatalogDownloadStatus.DOWNLOADING -> {
                            if (!multipleActive) {
                                IconButton(
                                    onClick = { onCancel(task.key) },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = stringResource(R.string.catalog_cancel_download),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (task.status == CatalogDownloadStatus.DOWNLOADING) {
                    val p = if (multipleActive) null else task.progress
                    if (p != null && p > 0f && task.phase == CatalogDownloadPhase.DOWNLOADING) {
                        LinearProgressIndicator(
                            progress = { p },
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadLeadingBadge(task: CatalogDownloadTask, multipleActive: Boolean) {
    when (task.status) {
        CatalogDownloadStatus.COMPLETED -> Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        CatalogDownloadStatus.FAILED -> Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onError,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        CatalogDownloadStatus.DOWNLOADING -> Box(
            modifier = Modifier.size(36.dp),
            contentAlignment = Alignment.Center,
        ) {
            val p = if (multipleActive) null else task.progress
            if (p != null && p > 0f && task.phase == CatalogDownloadPhase.DOWNLOADING) {
                CircularProgressIndicator(
                    progress = { p },
                    modifier = Modifier.fillMaxSize(),
                    strokeWidth = 3.dp,
                )
                Text(
                    text = "${(p * 100f).toInt().coerceIn(1, 99)}",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 3.dp,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadsSheet(
    tasks: List<CatalogDownloadTask>,
    onReadNow: (Book) -> Unit,
    onRetry: (String) -> Unit,
    onCancel: (String) -> Unit,
    onClearFinished: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hasFinished = tasks.any { it.status != CatalogDownloadStatus.DOWNLOADING }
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.download_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                if (hasFinished) {
                    TextButton(onClick = onClearFinished) {
                        Text(stringResource(R.string.download_clear_finished))
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            tasks.forEachIndexed { index, task ->
                DownloadSheetRow(
                    task = task,
                    onReadNow = onReadNow,
                    onRetry = { onRetry(task.key) },
                    onCancel = { onCancel(task.key) },
                )
                if (index < tasks.lastIndex) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadSheetRow(
    task: CatalogDownloadTask,
    onReadNow: (Book) -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DownloadLeadingBadge(task = task, multipleActive = false)
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = task.title.ifBlank { stringResource(R.string.untitled_book) },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            text = task.formatLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = downloadPhaseLabel(task),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (task.status == CatalogDownloadStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (task.status == CatalogDownloadStatus.FAILED && !task.errorDetail.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = task.errorDetail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            when (task.status) {
                CatalogDownloadStatus.DOWNLOADING -> IconButton(onClick = onCancel, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.catalog_cancel_download))
                }
                CatalogDownloadStatus.COMPLETED -> task.importedBook?.let { saved ->
                    FilledTonalButton(
                        onClick = { onReadNow(saved) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(38.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.download_read_short))
                    }
                }
                CatalogDownloadStatus.FAILED -> IconButton(onClick = onRetry, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.retry))
                }
            }
        }
        if (task.status == CatalogDownloadStatus.DOWNLOADING) {
            Spacer(Modifier.height(8.dp))
            val p = task.progress
            if (p != null && p > 0f && task.phase == CatalogDownloadPhase.DOWNLOADING) {
                LinearProgressIndicator(
                    progress = { p },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                )
            }
        }
    }
}
