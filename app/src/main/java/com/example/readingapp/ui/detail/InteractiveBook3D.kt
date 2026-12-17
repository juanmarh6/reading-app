package com.example.readingapp.ui.detail

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.readingapp.Book
import com.example.readingapp.Cover
import com.example.readingapp.R
import com.example.readingapp.data.recommendations.BookRating
import com.example.readingapp.data.recommendations.SubjectNormalizer
import com.example.readingapp.displayTitle
import com.example.readingapp.ui.components.CoverBucket
import com.example.readingapp.ui.components.SpineAppearance
import com.example.readingapp.ui.components.SpinePalette
import com.example.readingapp.ui.components.rememberSpinePalette
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

enum class BookInspectFace(val targetAngle: Float) {
    FRONT(0f),
    SPINE_3D(36f),
    BACK(180f),
}

internal fun snapInspectFace(angleDegrees: Float): BookInspectFace = when {
    angleDegrees >= 102f -> BookInspectFace.BACK
    angleDegrees >= 18f -> BookInspectFace.SPINE_3D
    else -> BookInspectFace.FRONT
}

internal fun generateBarcodePattern(seed: String, barCount: Int = 28): List<Int> {
    val clean = seed.filter(Char::isLetterOrDigit).ifEmpty { "9780000000000" }
    var state = clean.hashCode().toLong() and 0xFFFFFFFFL
    if (state == 0L) state = 0x9E3779B9L
    return List(barCount) { idx ->
        if (idx == 0 || idx == 1 || idx == barCount - 2 || idx == barCount - 1) {
            1
        } else {
            state = (state * 1664525L + 1013904223L) and 0xFFFFFFFFL
            1 + ((state ushr 16) % 3).toInt()
        }
    }
}

/**
 * Interactive 3D hardcover book showcase allowing the user to inspect Front Cover, 3D Spine angle,
 * and an editorial Back Cover (contraportada) via tap, horizontal drag, or quick face buttons.
 */
@Composable
fun InteractiveBook3D(
    book: Book,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = rememberSpinePalette(book)
    val geometry = remember(book.id, book.title, book.author, book.format) {
        SpineAppearance.geometryFor(book)
    }
    val subjects = remember(book.subjects) { SubjectNormalizer.decodeSubjects(book.subjects) }
    val titleLabel = displayTitle(book)
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()

    var selectedFace by remember(book.id) { mutableStateOf(BookInspectFace.FRONT) }
    val angle = remember(book.id) { Animatable(BookInspectFace.FRONT.targetAngle) }

    fun animateToFace(face: BookInspectFace) {
        selectedFace = face
        scope.launch {
            if (reduceMotion) {
                angle.snapTo(face.targetAngle)
            } else {
                angle.animateTo(
                    targetValue = face.targetAngle,
                    animationSpec = spring(
                        dampingRatio = 0.78f,
                        stiffness = Spring.StiffnessLow,
                    ),
                )
            }
        }
    }

    val currentAngle = if (reduceMotion) selectedFace.targetAngle else angle.value
    val showingBack = currentAngle > 90f
    // Emergent 3D spine width when the book is angled on the front hemisphere.
    val spineVisibilityFraction = if (!showingBack && currentAngle > 6f) {
        sin((currentAngle.coerceIn(0f, 82f) * PI / 180.0)).toFloat()
    } else {
        0f
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(276.dp)
                .pointerInput(book.id, reduceMotion) {
                    detectTapGestures {
                        val next = if (selectedFace == BookInspectFace.BACK) {
                            BookInspectFace.FRONT
                        } else {
                            BookInspectFace.BACK
                        }
                        animateToFace(next)
                    }
                }
                .pointerInput(book.id, reduceMotion) {
                    if (reduceMotion) return@pointerInput
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                // Drag left turns front -> back; drag right reveals spine / returns to front.
                                val deltaDegrees = -dragAmount * 0.55f
                                angle.snapTo((angle.value + deltaDegrees).coerceIn(-12f, 192f))
                            }
                        },
                        onDragEnd = {
                            animateToFace(snapInspectFace(angle.value))
                        },
                        onDragCancel = {
                            animateToFace(snapInspectFace(angle.value))
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            // Soft elliptical ground shadow beneath the book
            Canvas(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 2.dp)
                    .size(width = 196.dp, height = 22.dp),
            ) {
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.28f), Color.Transparent),
                        center = center,
                        radius = size.width * 0.52f,
                    ),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                // Foreshortened physical spine strip visible during 3D angled inspection
                val spineWidthDp = (34f * spineVisibilityFraction).dp
                if (spineWidthDp >= 3.dp) {
                    AngledSpineStrip(
                        title = titleLabel,
                        monogram = geometry.monogram,
                        palette = palette,
                        modifier = Modifier
                            .width(spineWidthDp)
                            .height(254.dp)
                            .graphicsLayer {
                                cameraDistance = 12f * density
                                rotationY = (currentAngle - 90f).coerceIn(-86f, -6f) * 0.35f
                            },
                    )
                }

                // Main rotatable hardcover book body (Front Cover <-> Back Cover)
                Box(
                    modifier = Modifier
                        .size(width = 182.dp, height = 260.dp)
                        .graphicsLayer {
                            cameraDistance = 13f * density
                            rotationY = if (reduceMotion) 0f else currentAngle
                        },
                ) {
                    if (!showingBack) {
                        HardcoverFrontFace(
                            book = book,
                            showPageEdge = currentAngle < 12f,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        HardcoverBackFace(
                            book = book,
                            title = titleLabel,
                            palette = palette,
                            subjects = subjects,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    // Counter-mirror so back cover typography reads left-to-right.
                                    rotationY = if (reduceMotion) 0f else 180f
                                },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Quick 3-face selector pills
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FacePillButton(
                label = stringResource(R.string.detail_face_front),
                selected = selectedFace == BookInspectFace.FRONT,
                onClick = { animateToFace(BookInspectFace.FRONT) },
            )
            FacePillButton(
                label = stringResource(R.string.detail_face_spine),
                selected = selectedFace == BookInspectFace.SPINE_3D,
                onClick = { animateToFace(BookInspectFace.SPINE_3D) },
            )
            FacePillButton(
                label = stringResource(R.string.detail_face_back),
                selected = selectedFace == BookInspectFace.BACK,
                onClick = { animateToFace(BookInspectFace.BACK) },
            )
        }

        Spacer(Modifier.height(5.dp))
        Text(
            text = stringResource(R.string.detail_book_flip_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
        )
    }
}

@Composable
private fun FacePillButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
        border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.heightIn(min = 36.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HardcoverFrontFace(
    book: Book,
    showPageEdge: Boolean,
    modifier: Modifier = Modifier,
) {
    val coverShape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 10.dp, bottomEnd = 10.dp)
    Box(modifier = modifier) {
        // Subtle cream page-block edge peeking along the right edge
        if (showPageEdge) {
            Canvas(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight(0.96f)
                    .width(6.dp),
            ) {
                drawRect(color = Color(0xFFEDE4D2))
                for (i in 1..3) {
                    val x = size.width * (i / 4f)
                    drawLine(
                        color = Color(0xFFCBBFA8),
                        start = Offset(x, 0f),
                        end = Offset(x, size.height),
                        strokeWidth = 0.8.dp.toPx(),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(end = if (showPageEdge) 4.dp else 0.dp)
                .shadow(elevation = 10.dp, shape = coverShape, clip = false)
                .clip(coverShape)
                .drawWithContent {
                    drawContent()
                    // Hardcover spine hinge groove & glossy left specular light
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0.0f to Color.White.copy(alpha = 0.24f),
                            0.05f to Color.Black.copy(alpha = 0.22f),
                            0.08f to Color.White.copy(alpha = 0.14f),
                            0.14f to Color.Transparent,
                            0.94f to Color.Transparent,
                            1.0f to Color.Black.copy(alpha = 0.16f),
                        ),
                    )
                },
        ) {
            Cover(
                book = book,
                modifier = Modifier.fillMaxSize(),
                bucket = CoverBucket.DETAIL,
            )
        }
    }
}

@Composable
private fun AngledSpineStrip(
    title: String,
    monogram: String,
    palette: SpinePalette,
    modifier: Modifier = Modifier,
) {
    val baseColor = Color(palette.baseArgb)
    val accentColor = Color(palette.accentArgb)
    val textColor = Color(palette.textArgb)
    val spineShape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp)

    Box(
        modifier = modifier
            .shadow(elevation = 6.dp, shape = spineShape, clip = false)
            .clip(spineShape)
            .background(baseColor)
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.0f to Color.White.copy(alpha = 0.20f),
                        0.28f to Color.Transparent,
                        0.82f to Color.Black.copy(alpha = 0.24f),
                        1.0f to Color.Black.copy(alpha = 0.45f),
                    ),
                )
            }
            .padding(vertical = 14.dp, horizontal = 3.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                Modifier
                    .fillMaxWidth(0.7f)
                    .height(2.dp)
                    .background(accentColor.copy(alpha = 0.75f), RoundedCornerShape(1.dp)),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Layout(
                    content = {
                        Text(
                            text = title,
                            color = textColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Serif,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                ) { measurables, constraints ->
                    val rotated = Constraints(0, constraints.maxHeight, 0, constraints.maxWidth)
                    val p = measurables.first().measure(rotated)
                    val w = p.height.coerceIn(constraints.minWidth, constraints.maxWidth)
                    val h = p.width.coerceIn(constraints.minHeight, constraints.maxHeight)
                    layout(w, h) {
                        p.placeWithLayer((w - p.width) / 2, (h - p.height) / 2) { rotationZ = 90f }
                    }
                }
            }
            Text(
                text = monogram,
                color = accentColor,
                fontSize = 7.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HardcoverBackFace(
    book: Book,
    title: String,
    palette: SpinePalette,
    subjects: List<String>,
    modifier: Modifier = Modifier,
) {
    val baseColor = Color(palette.baseArgb)
    val accentColor = Color(palette.accentArgb)
    val textColor = Color(palette.textArgb)
    val secondaryTextColor = Color(palette.secondaryTextArgb)
    val backShape = RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp, topEnd = 4.dp, bottomEnd = 4.dp)
    val liked = BookRating.normalize(book.userRating) == BookRating.LIKED

    val darkerShade = remember(palette.baseArgb) {
        val r = (((palette.baseArgb ushr 16) and 0xFF) * 0.72f).toInt().coerceIn(0, 255)
        val g = (((palette.baseArgb ushr 8) and 0xFF) * 0.72f).toInt().coerceIn(0, 255)
        val b = ((palette.baseArgb and 0xFF) * 0.72f).toInt().coerceIn(0, 255)
        Color((0xFF shl 24) or (r shl 16) or (g shl 8) or b)
    }

    Box(
        modifier = modifier
            .shadow(elevation = 10.dp, shape = backShape, clip = false)
            .clip(backShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(baseColor, darkerShade),
                ),
            )
            .drawWithContent {
                drawContent()
                // Opposite spine crease along right edge of back cover
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.0f to Color.White.copy(alpha = 0.10f),
                        0.06f to Color.Transparent,
                        0.90f to Color.Transparent,
                        0.95f to Color.Black.copy(alpha = 0.24f),
                        1.0f to Color.Black.copy(alpha = 0.36f),
                    ),
                )
            }
            .padding(start = 14.dp, end = 16.dp, top = 13.dp, bottom = 12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top editorial header & optional Liked stamp
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.detail_back_cover_kicker).uppercase(),
                        color = accentColor,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        maxLines = 1,
                    )
                    if (liked) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = accentColor.copy(alpha = 0.22f),
                            border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.55f)),
                        ) {
                            Text(
                                text = "★ ${stringResource(R.string.detail_back_cover_liked)}",
                                color = accentColor,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    } else {
                        Text(
                            text = book.format.uppercase(),
                            color = secondaryTextColor,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    text = title,
                    color = textColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Serif,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 13.sp,
                )
                Spacer(Modifier.height(6.dp))

                val synopsis = book.description?.trim()?.takeIf(String::isNotEmpty)
                    ?: stringResource(R.string.detail_back_cover_no_synopsis)
                Text(
                    text = synopsis,
                    color = textColor.copy(alpha = if (book.description.isNullOrBlank()) 0.74f else 0.93f),
                    fontSize = 9.5.sp,
                    lineHeight = 13.sp,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                )

                if (subjects.isNotEmpty()) {
                    Spacer(Modifier.height(7.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        subjects.take(2).forEach { tag ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = textColor.copy(alpha = 0.12f),
                                border = BorderStroke(0.6.dp, textColor.copy(alpha = 0.22f)),
                            ) {
                                Text(
                                    text = tag,
                                    color = textColor.copy(alpha = 0.92f),
                                    fontSize = 8.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Bottom colophon + ISBN barcode sticker
            Column {
                HorizontalDivider(
                    thickness = 0.75.dp,
                    color = textColor.copy(alpha = 0.22f),
                )
                Spacer(Modifier.height(7.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        val publisherLabel = book.publisher?.takeIf(String::isNotBlank)
                            ?: stringResource(R.string.app_name)
                        val yearLabel = book.year?.takeIf(String::isNotBlank)?.let {
                            stringResource(R.string.detail_back_cover_edition_year, it)
                        } ?: stringResource(R.string.detail_back_cover_local_edition)
                        Text(
                            text = publisherLabel,
                            color = textColor,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = yearLabel,
                            color = secondaryTextColor,
                            fontSize = 8.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IsbnBarcodeSticker(
                        isbn = book.isbn,
                        fallbackCode = book.id,
                    )
                }
            }
        }
    }
}

@Composable
private fun IsbnBarcodeSticker(
    isbn: String?,
    fallbackCode: String,
) {
    val cleanIsbn = isbn?.filter(Char::isLetterOrDigit)?.takeIf(String::isNotEmpty)
    val pattern = remember(cleanIsbn, fallbackCode) {
        generateBarcodePattern(cleanIsbn ?: fallbackCode)
    }
    val codeLabel = remember(cleanIsbn, fallbackCode) {
        when {
            cleanIsbn != null -> cleanIsbn.takeLast(13)
            else -> "978" + abs(fallbackCode.hashCode()).toString().padStart(10, '0').take(10)
        }
    }

    Surface(
        shape = RoundedCornerShape(3.dp),
        color = Color(0xFFFAF8F4),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 3.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Canvas(modifier = Modifier.size(width = 56.dp, height = 18.dp)) {
                val totalUnits = pattern.sum() + pattern.size
                val unitWidth = size.width / totalUnits.coerceAtLeast(1)
                var x = 0f
                pattern.forEachIndexed { idx, barUnits ->
                    val w = barUnits * unitWidth
                    drawRect(
                        color = Color(0xFF161616),
                        topLeft = Offset(x, 0f),
                        size = Size(w, size.height),
                    )
                    val gapUnits = if (idx % 3 == 0) 1.2f else 0.9f
                    x += w + gapUnits * unitWidth
                    if (x >= size.width) return@forEachIndexed
                }
            }
            Spacer(Modifier.height(1.dp))
            Text(
                text = codeLabel,
                color = Color(0xFF161616),
                fontSize = 6.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
            )
        }
    }
}
