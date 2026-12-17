package com.example.readingapp.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.Book
import com.example.readingapp.R
import com.example.readingapp.ReadingStatus
import com.example.readingapp.displayAuthor
import com.example.readingapp.displayTitle
import com.example.readingapp.readingStatus
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

// Hoisted proportional Brushes: zero per-frame object allocations during shelf scrolling.
private val SpineHorizontalShadingBrush = Brush.horizontalGradient(
    0.0f to Color.White.copy(alpha = 0.24f),
    0.12f to Color.White.copy(alpha = 0.08f),
    0.26f to Color.Transparent,
    0.76f to Color.Transparent,
    0.92f to Color.Black.copy(alpha = 0.24f),
    1.0f to Color.Black.copy(alpha = 0.42f),
)

private val SpineVerticalShadingBrush = Brush.verticalGradient(
    0.0f to Color.White.copy(alpha = 0.16f),
    0.05f to Color.Transparent,
    0.93f to Color.Transparent,
    1.0f to Color.Black.copy(alpha = 0.30f),
)

private val SpineShape = RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 2.dp, bottomEnd = 2.dp)
private val RibbonGold = Color(0xFFE6B96A)

/**
 * Resolves a book's [SpinePalette] synchronously from the two-tier cache when available, or
 * samples a tiny (~32x48) micro-bitmap on the bounded extraction dispatcher and persists it.
 */
@Composable
fun rememberSpinePalette(book: Book): SpinePalette {
    val coverPath = book.coverPath?.takeIf(String::isNotBlank)
    val seed = remember(book.id, book.title, book.author) { SpineAppearance.fallbackSeed(book) }
    val initial = remember(coverPath, seed) {
        coverPath?.let(SpinePaletteCache::get) ?: SpineAppearance.fallbackPalette(seed)
    }
    val palette by produceState(initialValue = initial, key1 = coverPath, key2 = seed) {
        if (coverPath == null) {
            value = SpineAppearance.fallbackPalette(seed)
            return@produceState
        }
        SpinePaletteCache.get(coverPath)?.let { cached ->
            value = cached
            return@produceState
        }
        val extracted = withContext(SpinePaletteCache.extractionDispatcher) {
            SpinePaletteCache.get(coverPath)?.let { return@withContext it }
            val micro = CoverBitmapCache.decodeMicroForPaletteSync(coverPath) ?: return@withContext null
            val result = SpineAppearance.extractFromBitmap(micro, seed)
            // Recycle ephemeral micro-bitmap only if it was freshly decoded (not shared with CoverBitmapCache).
            val isShared = CoverBucket.entries.any {
                CoverBitmapCache.getCached(CoverBitmapCache.localKey(coverPath, it)) === micro
            }
            if (!isShared && !micro.isRecycled) {
                micro.recycle()
            }
            SpinePaletteCache.put(coverPath, result)
            result
        }
        if (extracted != null) {
            value = extracted
        }
    }
    return palette
}

@Composable
private fun rememberSpineFileSize(filePath: String): Long? {
    val initial = remember(filePath) { SpinePaletteCache.getCachedFileSize(filePath) }
    val fileSize by produceState(initialValue = initial, key1 = filePath) {
        if (value != null || filePath.isBlank()) return@produceState
        value = withContext(SpinePaletteCache.extractionDispatcher) {
            SpinePaletteCache.resolveFileSize(filePath)
        }
    }
    return fileSize
}

/**
 * Reusable calm shimmer alpha for loading skeletons and cover placeholders.
 */
@Composable
fun rememberShimmerAlpha(reduceMotion: Boolean): Float {
    if (reduceMotion) return 0.55f
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "shimmerAlpha",
    )
    return alpha
}

/**
 * Calm bookshelf skeleton shown while the local database emits its initial library snapshot,
 * preventing empty-state flashes and giving immediate tactile structure.
 */
@Composable
fun BookshelfLoadingSkeleton(
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val shimmerAlpha = rememberShimmerAlpha(reduceMotion)
    val basePlaceholder = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = shimmerAlpha)
    val spineSpecs = remember {
        listOf(
            48.dp to 176.dp,
            52.dp to 184.dp,
            44.dp to 164.dp,
            50.dp to 172.dp,
            46.dp to 168.dp,
            52.dp to 180.dp,
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Compact Continue Reading card placeholder
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .height(86.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(basePlaceholder),
        )

        // Two shimmering bookshelf rows
        repeat(2) { rowIdx ->
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .padding(start = 20.dp, bottom = 10.dp)
                        .size(width = if (rowIdx == 0) 128.dp else 152.dp, height = 16.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(basePlaceholder),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(194.dp)
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    val rowSpecs = if (rowIdx == 0) spineSpecs else spineSpecs.reversed()
                    rowSpecs.forEach { (w, h) ->
                        Box(
                            modifier = Modifier
                                .size(width = w, height = h)
                                .clip(SpineShape)
                                .background(basePlaceholder),
                        )
                    }
                }
                ShelfPlank(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                )
            }
        }
    }
}

/**
 * Option A — Architectural modern bookshelf row with book spines standing flush on a clean ledge.
 */
@Composable
fun BookshelfSection(
    title: String,
    books: List<Book>,
    onSelect: (Book) -> Unit,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    onSeeAll: (() -> Unit)? = null,
) {
    if (books.isEmpty()) return

    val countLabel = if (books.size == 1) {
        stringResource(R.string.shelf_volume_count_one)
    } else {
        stringResource(R.string.shelf_volume_count_many, books.size)
    }
    val canTiltLast = !reduceMotion && books.size in 3..6

    Column(modifier = modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = countLabel,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            if (onSeeAll != null && books.size > 4) {
                TextButton(
                    onClick = onSeeAll,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 36.dp),
                ) {
                    Text(
                        text = stringResource(R.string.home_see_all),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(202.dp),
                contentPadding = PaddingValues(start = 20.dp, end = if (canTiltLast) 28.dp else 20.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                itemsIndexed(books, key = { _, book -> book.id }) { index, book ->
                    val tiltDegrees = if (canTiltLast && index == books.lastIndex) -5.2f else 0f
                    BookSpineItem(
                        book = book,
                        onClick = { onSelect(book) },
                        reduceMotion = reduceMotion,
                        tiltDegrees = tiltDegrees,
                        modifier = if (tiltDegrees != 0f) Modifier.padding(start = 8.dp) else Modifier,
                    )
                }
            }
            ShelfPlank(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
            )
        }
    }
}

/**
 * Architectural horizontal shelf plank with subtle specular top edge and cast shadow beneath.
 */
@Composable
fun ShelfPlank(modifier: Modifier = Modifier) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.35f
    val topEdge = if (isDark) Color(0xFF47505E) else Color(0xFFF3E9D8)
    val midTone = if (isDark) Color(0xFF282F3A) else Color(0xFFD5C3A8)
    val bottomEdge = if (isDark) Color(0xFF141820) else Color(0xFFB39B79)
    val shadowColor = if (isDark) Color(0xAA000000) else Color(0x3D493318)

    Canvas(
        modifier = modifier.height(22.dp),
    ) {
        val plankHeight = 11.dp.toPx()
        val corner = CornerRadius(4.dp.toPx(), 4.dp.toPx())

        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(shadowColor, Color.Transparent),
                startY = plankHeight - 1.dp.toPx(),
                endY = size.height,
            ),
            topLeft = Offset(4.dp.toPx(), plankHeight - 1.dp.toPx()),
            size = Size(size.width - 8.dp.toPx(), size.height - plankHeight + 1.dp.toPx()),
        )

        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(topEdge, midTone, bottomEdge),
                startY = 0f,
                endY = plankHeight,
            ),
            topLeft = Offset.Zero,
            size = Size(size.width, plankHeight),
            cornerRadius = corner,
        )

        drawLine(
            color = Color.White.copy(alpha = if (isDark) 0.16f else 0.55f),
            start = Offset(4.dp.toPx(), 1.dp.toPx()),
            end = Offset(size.width - 4.dp.toPx(), 1.dp.toPx()),
            strokeWidth = 1.dp.toPx(),
        )
    }
}

/**
 * Single tactile book spine standing vertically on the shelf.
 * Optimized for 60fps scrolling with zero per-frame Brush allocations and persistent palette cache.
 */
@Composable
fun BookSpineItem(
    book: Book,
    onClick: () -> Unit,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    tiltDegrees: Float = 0f,
) {
    val palette = rememberSpinePalette(book)
    val fileSize = rememberSpineFileSize(book.filePath)
    val geometry = remember(book.id, book.title, book.author, book.format, book.pageCount, fileSize) {
        SpineAppearance.geometryFor(book, fileSize)
    }
    val status = readingStatus(book)
    val titleLabel = displayTitle(book)
    val authorLabel = displayAuthor(book)
    val progressPercent = (book.progress.coerceIn(0f, 1f) * 100f).roundToInt()

    val accessibilityLabel = when (status) {
        ReadingStatus.READING -> stringResource(R.string.shelf_spine_a11y_reading, titleLabel, authorLabel, progressPercent)
        ReadingStatus.FINISHED -> stringResource(R.string.shelf_spine_a11y_finished, titleLabel, authorLabel)
        else -> stringResource(R.string.book_accessibility_label, titleLabel, authorLabel)
    }

    val baseColor = Color(palette.baseArgb)
    val accentColor = Color(palette.accentArgb)
    val textColor = Color(palette.textArgb)
    val secondaryTextColor = Color(palette.secondaryTextArgb)

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val liftDp by animateDpAsState(
        targetValue = if (isPressed && !reduceMotion) (-8).dp else 0.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy),
        label = "spineLift",
    )

    Box(
        modifier = modifier
            .width(geometry.widthDp.dp)
            .height(geometry.heightDp.dp)
            .graphicsLayer {
                translationY = liftDp.toPx()
                if (tiltDegrees != 0f) {
                    rotationZ = tiltDegrees
                    transformOrigin = TransformOrigin(0.5f, 1f)
                }
            }
            .clip(SpineShape)
            .background(baseColor)
            .drawWithContent {
                if (geometry.style == SpineStyle.DUOTONE_CAP) {
                    drawRect(
                        color = accentColor.copy(alpha = 0.24f),
                        topLeft = Offset.Zero,
                        size = Size(size.width, 28.dp.toPx()),
                    )
                    drawLine(
                        color = accentColor.copy(alpha = 0.65f),
                        start = Offset(4.dp.toPx(), 28.dp.toPx()),
                        end = Offset(size.width - 4.dp.toPx(), 28.dp.toPx()),
                        strokeWidth = 1.dp.toPx(),
                    )
                }

                drawContent()

                // Hoisted zero-allocation cylindrical curvature & grounding shading
                drawRect(brush = SpineHorizontalShadingBrush)
                drawRect(brush = SpineVerticalShadingBrush)

                // Hardcover spine hinge grooves along left & right edges
                val grooveInset = 4.5.dp.toPx()
                drawLine(
                    color = Color.Black.copy(alpha = 0.22f),
                    start = Offset(grooveInset, 0f),
                    end = Offset(grooveInset, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
                drawLine(
                    color = Color.White.copy(alpha = 0.12f),
                    start = Offset(size.width - grooveInset, 0f),
                    end = Offset(size.width - grooveInset, size.height),
                    strokeWidth = 1.dp.toPx(),
                )

                if (geometry.style == SpineStyle.FRAMED_LABEL) {
                    val frameInset = 7.dp.toPx()
                    drawRoundRect(
                        color = accentColor.copy(alpha = 0.45f),
                        topLeft = Offset(frameInset, 18.dp.toPx()),
                        size = Size(size.width - frameInset * 2f, size.height - 54.dp.toPx()),
                        cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                        style = Stroke(width = 0.9.dp.toPx()),
                    )
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick,
            )
            .semantics { contentDescription = accessibilityLabel },
    ) {
        if (status == ReadingStatus.READING) {
            BookmarkRibbon(
                color = RibbonGold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 6.dp)
                    .size(width = 8.dp, height = 18.dp),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            when (geometry.style) {
                SpineStyle.CLASSIC_BANDED -> Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(0.76f)
                            .height(2.dp)
                            .background(accentColor.copy(alpha = 0.72f), RoundedCornerShape(1.dp)),
                    )
                    Box(
                        Modifier
                            .fillMaxWidth(0.56f)
                            .height(1.dp)
                            .background(accentColor.copy(alpha = 0.45f), RoundedCornerShape(1.dp)),
                    )
                }
                SpineStyle.MODERN_CLEAN -> Box(
                    Modifier
                        .size(width = 12.dp, height = 3.dp)
                        .background(accentColor.copy(alpha = 0.85f), RoundedCornerShape(2.dp)),
                )
                SpineStyle.DUOTONE_CAP -> Text(
                    text = geometry.monogram,
                    color = accentColor,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Serif,
                    maxLines = 1,
                )
                SpineStyle.FRAMED_LABEL -> Spacer(Modifier.height(4.dp))
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                VerticalSpineText(
                    text = titleLabel,
                    color = textColor,
                    fontFamily = if (geometry.style == SpineStyle.MODERN_CLEAN) FontFamily.SansSerif else FontFamily.Serif,
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (geometry.authorShort.isNotEmpty()) {
                    Text(
                        text = geometry.authorShort,
                        color = secondaryTextColor,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                when (status) {
                    ReadingStatus.FINISHED -> Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(RibbonGold),
                    )
                    else -> Box(
                        Modifier
                            .fillMaxWidth(0.70f)
                            .height(2.dp)
                            .background(accentColor.copy(alpha = 0.62f), RoundedCornerShape(1.dp)),
                    )
                }
            }
        }

        if (status == ReadingStatus.READING && book.progress > 0f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color.Black.copy(alpha = 0.35f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(book.progress.coerceIn(0.08f, 1f))
                        .background(RibbonGold),
                )
            }
        }
    }
}

@Composable
private fun VerticalSpineText(
    text: String,
    color: Color,
    fontFamily: FontFamily,
    modifier: Modifier = Modifier,
) {
    Layout(
        modifier = modifier,
        content = {
            Text(
                text = text,
                color = color,
                fontSize = 11.5.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = fontFamily,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        },
    ) { measurables, constraints ->
        val rotatedConstraints = Constraints(
            minWidth = 0,
            maxWidth = constraints.maxHeight,
            minHeight = 0,
            maxHeight = constraints.maxWidth,
        )
        val placeable = measurables.first().measure(rotatedConstraints)
        val layoutWidth = placeable.height.coerceIn(constraints.minWidth, constraints.maxWidth)
        val layoutHeight = placeable.width.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(layoutWidth, layoutHeight) {
            placeable.placeWithLayer(
                x = (layoutWidth - placeable.width) / 2,
                y = (layoutHeight - placeable.height) / 2,
            ) {
                rotationZ = 90f
            }
        }
    }
}

@Composable
private fun BookmarkRibbon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width, size.height)
            lineTo(size.width * 0.5f, size.height * 0.72f)
            lineTo(0f, size.height)
            close()
        }
        drawPath(path = path, color = color)
        drawLine(
            color = Color.Black.copy(alpha = 0.25f),
            start = Offset(0f, 0f),
            end = Offset(0f, size.height),
            strokeWidth = 0.8.dp.toPx(),
        )
    }
}
