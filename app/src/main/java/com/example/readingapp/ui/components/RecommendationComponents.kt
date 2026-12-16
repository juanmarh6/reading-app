package com.example.readingapp.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.Book
import com.example.readingapp.Cover
import com.example.readingapp.R
import com.example.readingapp.data.recommendations.BookRating
import com.example.readingapp.data.recommendations.ExternalRecommendation
import com.example.readingapp.data.recommendations.ExternalRecommendationsStatus
import com.example.readingapp.data.recommendations.LocalRecommendation
import com.example.readingapp.data.recommendations.RecommendationReason
import com.example.readingapp.displayAuthor
import com.example.readingapp.displayTitle
import kotlin.math.abs

@Composable
fun recommendationReasonLabel(reason: RecommendationReason): String = when (reason) {
    is RecommendationReason.LikedAuthor -> {
        if (!reason.seedTitle.isNullOrBlank()) {
            stringResource(R.string.rec_reason_because_liked, reason.seedTitle)
        } else {
            stringResource(R.string.rec_reason_liked_author, reason.author)
        }
    }
    is RecommendationReason.SharedSubject -> {
        if (!reason.seedTitle.isNullOrBlank()) {
            stringResource(R.string.rec_reason_because_liked, reason.seedTitle)
        } else {
            stringResource(R.string.rec_reason_shared_subject, reason.subject)
        }
    }
    is RecommendationReason.PopularInSubject -> stringResource(R.string.rec_reason_popular_subject, reason.subject)
    is RecommendationReason.SimilarToBook -> stringResource(R.string.rec_reason_similar_book, reason.seedTitle)
    RecommendationReason.SavedOnList -> stringResource(R.string.rec_reason_saved_list)
}

/**
 * Tactile two-choice feedback selector (Liked / Disliked) shown in BookDetailScreen.
 * Tapping the active option clears the rating back to neutral.
 */
@Composable
fun BookRatingSelector(
    rating: Int,
    showFinishedPrompt: Boolean,
    onRatingChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val normalized = BookRating.normalize(rating)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (showFinishedPrompt && normalized == BookRating.NONE) {
                    stringResource(R.string.detail_rating_prompt_finished)
                } else {
                    stringResource(R.string.detail_rating_title)
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val liked = normalized == BookRating.LIKED
                val disliked = normalized == BookRating.DISLIKED

                RatingTogglePill(
                    label = stringResource(R.string.detail_rating_like),
                    selected = liked,
                    isDislike = false,
                    onClick = { onRatingChange(if (liked) BookRating.NONE else BookRating.LIKED) },
                    modifier = Modifier.weight(1f),
                )
                RatingTogglePill(
                    label = stringResource(R.string.detail_rating_dislike),
                    selected = disliked,
                    isDislike = true,
                    onClick = { onRatingChange(if (disliked) BookRating.NONE else BookRating.DISLIKED) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RatingTogglePill(
    label: String,
    selected: Boolean,
    isDislike: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val containerColor = when {
        selected && !isDislike -> MaterialTheme.colorScheme.primaryContainer
        selected && isDislike -> MaterialTheme.colorScheme.errorContainer
        else -> MaterialTheme.colorScheme.surface
    }
    val contentColor = when {
        selected && !isDislike -> MaterialTheme.colorScheme.onPrimaryContainer
        selected && isDislike -> MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = when {
        selected && !isDislike -> MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
        selected && isDislike -> MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
        else -> MaterialTheme.colorScheme.outlineVariant
    }
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 46.dp),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.ThumbUp,
                contentDescription = null,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { if (isDislike) rotationZ = 180f },
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Behavior 1 UI: horizontal shelf of unread books already downloaded in the user's
 * library, ranked by taste fit, with an explainable reason label on each card.
 */
@Composable
fun LocalRecommendationsRow(
    recommendations: List<LocalRecommendation>,
    onSelect: (Book) -> Unit,
    onSeeAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (recommendations.isEmpty()) return
    Column(modifier.padding(top = 12.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.rec_local_title),
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.rec_local_subtitle),
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.68f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onSeeAll != null && recommendations.size > 3) {
                TextButton(onClick = onSeeAll) {
                    Text(stringResource(R.string.home_see_all))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(recommendations, key = { it.book.id }) { rec ->
                val titleLabel = displayTitle(rec.book)
                val authorLabel = displayAuthor(rec.book)
                val reasonLabel = recommendationReasonLabel(rec.reason)
                val accessibilityLabel = stringResource(R.string.book_accessibility_label, titleLabel, authorLabel)
                Surface(
                    modifier = Modifier
                        .width(280.dp)
                        .heightIn(min = 148.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable { onSelect(rec.book) }
                        .semantics { contentDescription = "$accessibilityLabel, $reasonLabel" },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Cover(
                            book = rec.book,
                            modifier = Modifier.size(width = 84.dp, height = 124.dp),
                            bucket = CoverBucket.CARD,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = titleLabel,
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = authorLabel,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            RecommendationReasonTag(text = reasonLabel, maxLines = 3)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Behavior 2 UI: horizontal shelf of external OpenLibrary discoveries tailored
 * to the reader's taste profile, with one-tap search in Discover and quick dismiss.
 */
@Composable
fun ExternalRecommendationsSection(
    title: String,
    recommendations: List<ExternalRecommendation>,
    status: ExternalRecommendationsStatus,
    loadCover: suspend (Int) -> Bitmap?,
    onSelect: (ExternalRecommendation) -> Unit,
    onDismiss: (ExternalRecommendation) -> Unit,
    onRefresh: () -> Unit,
    horizontalPadding: androidx.compose.ui.unit.Dp = 20.dp,
    modifier: Modifier = Modifier,
) {
    if (status == ExternalRecommendationsStatus.NO_SIGNALS) return
    if (status == ExternalRecommendationsStatus.EMPTY && recommendations.isEmpty()) return

    Column(modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = horizontalPadding, end = (horizontalPadding - 8.dp).coerceAtLeast(0.dp), top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(R.string.rec_external_subtitle),
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.68f),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (status != ExternalRecommendationsStatus.LOADING) {
                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.rec_external_refresh),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        when {
            status == ExternalRecommendationsStatus.LOADING && recommendations.isEmpty() -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        text = stringResource(R.string.rec_external_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            status == ExternalRecommendationsStatus.ERROR && recommendations.isEmpty() -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = horizontalPadding, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.rec_external_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRefresh) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
            recommendations.isNotEmpty() -> {
                Spacer(Modifier.height(6.dp))
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = horizontalPadding),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(recommendations, key = { it.candidateKey }) { item ->
                        ExternalRecommendationCard(
                            item = item,
                            loadCover = loadCover,
                            onSelect = { onSelect(item) },
                            onDismiss = { onDismiss(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExternalRecommendationCard(
    item: ExternalRecommendation,
    loadCover: suspend (Int) -> Bitmap?,
    onSelect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val reasonLabel = recommendationReasonLabel(item.reason)
    val coverId = item.coverId
    val cachedBitmap = remember(coverId) {
        coverId?.let {
            CoverBitmapCache.getCached(
                CoverBitmapCache.catalogKey("ol-rec", it.toString(), CoverBucket.CARD),
            )
        }
    }
    val bitmap by produceState<Bitmap?>(cachedBitmap, coverId) {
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

    Surface(
        modifier = Modifier
            .width(292.dp)
            .heightIn(min = 148.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onSelect),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 84.dp, height = 124.dp)
                    .clip(RoundedCornerShape(10.dp)),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap!!.asImageBitmap(),
                        contentDescription = stringResource(R.string.book_cover_description, item.title),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    ExternalPlaceholderCover(
                        title = item.title,
                        author = item.author,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = item.title,
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Surface(
                        onClick = onDismiss,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(26.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.rec_external_dismiss),
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
                val authorYear = if (!item.year.isNullOrBlank()) "${item.author} · ${item.year}" else item.author
                Text(
                    text = authorYear,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                RecommendationReasonTag(text = reasonLabel, maxLines = 3)
            }
        }
    }
}

@Composable
internal fun RecommendationReasonTag(
    text: String,
    maxLines: Int = 3,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.82f),
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(lineHeight = 15.sp),
            maxLines = maxLines,
            softWrap = true,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
internal fun ExternalPlaceholderCover(
    title: String,
    author: String,
    modifier: Modifier = Modifier,
) {
    val palettes = listOf(Color(0xFF2E4350), Color(0xFF563E4B), Color(0xFF394F42), Color(0xFF544834))
    val background = palettes[abs((title + author).hashCode()) % palettes.size]
    Box(
        modifier = modifier.background(background).padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title.take(2).uppercase(),
                color = Color(0xFFFFD994),
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = title,
                color = Color.White,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = author,
                color = Color.White.copy(alpha = 0.8f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}
