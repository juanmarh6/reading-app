package com.example.readingapp.ui.catalog

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readingapp.Book
import com.example.readingapp.R
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.recommendations.ExternalRecommendation
import com.example.readingapp.data.recommendations.RecommendationCatalogResolver
import com.example.readingapp.data.recommendations.RecommendationResolveResult
import com.example.readingapp.ui.components.CoverBitmapCache
import com.example.readingapp.ui.components.CoverBucket
import com.example.readingapp.ui.components.ExternalPlaceholderCover
import com.example.readingapp.ui.components.RecommendationReasonTag
import com.example.readingapp.ui.components.recommendationReasonLabel

/**
 * Direct download detail page for an [ExternalRecommendation].
 * Automatically resolves downloadable EPUB/PDF editions from [CatalogRepository] so tapping
 * a recommendation takes the user straight to the download screen instead of a search list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecommendedBookDownloadScreen(
    recommendation: ExternalRecommendation,
    repository: CatalogRepository,
    libgenDisclaimerAccepted: Boolean,
    existingLibraryBook: Book?,
    downloadManager: CatalogDownloadManager,
    downloadTasks: Map<String, CatalogDownloadTask>,
    loadCover: suspend (Int) -> Bitmap?,
    preferredLanguage: String? = "es",
    zlibraryAuthenticated: Boolean = false,
    preferredSourceId: CatalogSourceId? = null,
    onAcceptLibgenDisclaimer: () -> Unit,
    onOpenProviderSettings: () -> Unit = {},
    onOpenBook: (Book) -> Unit,
    onReadNow: (Book) -> Unit,
    onSearchInCatalog: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDisclaimerDialog by remember { mutableStateOf(false) }
    var retryToken by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var resolveResult by remember(recommendation.candidateKey) {
        mutableStateOf<RecommendationResolveResult?>(null)
    }

    val activeSourceId = remember(preferredSourceId, libgenDisclaimerAccepted, zlibraryAuthenticated) {
        when {
            preferredSourceId == CatalogSourceId.ZLIBRARY && zlibraryAuthenticated -> CatalogSourceId.ZLIBRARY
            preferredSourceId == CatalogSourceId.LIBGEN && libgenDisclaimerAccepted -> CatalogSourceId.LIBGEN
            zlibraryAuthenticated -> CatalogSourceId.ZLIBRARY
            libgenDisclaimerAccepted -> CatalogSourceId.LIBGEN
            else -> null
        }
    }

    LaunchedEffect(recommendation.candidateKey, activeSourceId, retryToken) {
        if (activeSourceId == null) {
            loading = false
            resolveResult = null
            return@LaunchedEffect
        }
        loading = true
        resolveResult = null
        resolveResult = RecommendationCatalogResolver.resolve(
            recommendation = recommendation,
            repository = repository,
            sourceId = activeSourceId,
            preferredLanguage = preferredLanguage,
        )
        loading = false
    }

    if (showDisclaimerDialog) {
        LibgenDisclaimerDialog(
            onConfirm = {
                showDisclaimerDialog = false
                onAcceptLibgenDisclaimer()
            },
            onDismiss = { showDisclaimerDialog = false },
        )
    }

    val coverId = recommendation.coverId
    val initialCover = remember(coverId) {
        coverId?.let {
            CoverBitmapCache.getCached(
                CoverBitmapCache.catalogKey("ol-rec", it.toString(), CoverBucket.CARD),
            )
        }
    }
    val coverBitmap by produceState<Bitmap?>(initialCover, coverId) {
        if (coverId == null) {
            value = null
            return@produceState
        }
        val key = CoverBitmapCache.catalogKey("ol-rec", coverId.toString(), CoverBucket.CARD)
        CoverBitmapCache.getCached(key)?.let {
            value = it
            return@produceState
        }
        value = loadCover(coverId)
    }

    val reasonLabel = recommendationReasonLabel(recommendation.reason)

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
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
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
                Text(
                    text = recommendation.title,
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
                    .padding(bottom = 36.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    shadowElevation = 5.dp,
                    modifier = Modifier
                        .padding(vertical = 8.dp)
                        .size(width = 156.dp, height = 228.dp),
                ) {
                    if (coverBitmap != null) {
                        Image(
                            bitmap = coverBitmap!!.asImageBitmap(),
                            contentDescription = stringResource(R.string.book_cover_description, recommendation.title),
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        ExternalPlaceholderCover(
                            title = recommendation.title,
                            author = recommendation.author,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                RecommendationReasonTag(text = reasonLabel, maxLines = 3)

                Spacer(Modifier.height(12.dp))
                Text(
                    text = recommendation.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                val subtitle = if (!recommendation.year.isNullOrBlank()) {
                    "${recommendation.author} · ${recommendation.year}"
                } else {
                    recommendation.author
                }
                if (subtitle.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (recommendation.subjects.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        recommendation.subjects.take(5).forEach { subject ->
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
                    activeSourceId == null -> {
                        Spacer(Modifier.height(18.dp))
                        Card(
                            modifier = Modifier.fillMaxWidth(),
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
                                    onClick = { showDisclaimerDialog = true },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.libgen_disclaimer_review_action))
                                }
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = onOpenProviderSettings,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.zlibrary_configure_account_action))
                                }
                            }
                        }
                    }
                    loading -> Column(
                        Modifier.fillMaxWidth().padding(vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.rec_download_searching),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    resolveResult is RecommendationResolveResult.Resolved -> {
                        val editions = (resolveResult as RecommendationResolveResult.Resolved).editions
                        editions.forEach { edition ->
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
                        Spacer(Modifier.height(18.dp))
                        OutlinedButton(
                            onClick = onSearchInCatalog,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
                        ) {
                            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.rec_download_search_other_editions))
                        }
                    }
                    resolveResult is RecommendationResolveResult.Error -> {
                        val errorKind = (resolveResult as RecommendationResolveResult.Error).kind
                        Spacer(Modifier.height(18.dp))
                        Text(
                            text = catalogErrorMessage(errorKind),
                            color = MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TextButton(onClick = { retryToken++ }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.retry))
                            }
                            OutlinedButton(onClick = onSearchInCatalog, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.rec_download_search_manual))
                            }
                        }
                    }
                    resolveResult is RecommendationResolveResult.NotFound -> {
                        Spacer(Modifier.height(18.dp))
                        Text(
                            text = stringResource(R.string.rec_download_not_found),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = onSearchInCatalog,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.rec_download_search_manual))
                        }
                    }
                }
            }
        }
    }
}
