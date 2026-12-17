package com.example.readingapp.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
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
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class BookInspectFace(val targetAngle: Float) {
    FRONT(0f),
    SPINE_3D(38f),
    BACK(180f),
}

/**
 * Exact shared-hinge 3D projection parameters for a hardcover book rotating continuously
 * from Front Cover (0°) through 3D Spine (38°..90°) to Back Cover (180°).
 *
 * Both the active cover and the spine pivot around the exact same vertical hinge line (z = 0),
 * guaranteeing zero seam gap at every angle and DPI.
 */
internal data class Book3DHingeState(
    val isBackHemisphere: Boolean,
    val hingeOffsetFromCenter: Float,
    val coverRotationY: Float,
    val spineRotationY: Float,
    val showCover: Boolean,
    val showSpine: Boolean,
    val coverShadeAlpha: Float,
    val spineShadeAlpha: Float,
)

internal fun computeBook3DHinge(
    angleDegrees: Float,
    coverWidth: Float,
    spineWidth: Float,
): Book3DHingeState {
    val theta = angleDegrees.coerceIn(0f, 180f)
    return if (theta <= 90f) {
        val rad = theta * PI / 180.0
        val cosT = cos(rad).toFloat()
        val sinT = sin(rad).toFloat()
        // Front cover spans [hinge, hinge + W*cosT]; spine spans [hinge - S*sinT, hinge].
        val hingeOffset = (spineWidth * sinT - coverWidth * cosT) * 0.5f
        Book3DHingeState(
            isBackHemisphere = false,
            hingeOffsetFromCenter = hingeOffset,
            coverRotationY = -theta,
            spineRotationY = 90f - theta,
            showCover = theta < 89.2f,
            showSpine = theta > 1.2f,
            coverShadeAlpha = ((1f - cosT) * 0.26f).coerceIn(0f, 0.34f),
            spineShadeAlpha = ((1f - sinT) * 0.32f).coerceIn(0f, 0.38f),
        )
    } else {
        val alpha = 180f - theta
        val rad = alpha * PI / 180.0
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        // Back cover spans [hinge - W*cosA, hinge]; spine spans [hinge, hinge + S*sinA].
        val hingeOffset = (coverWidth * cosA - spineWidth * sinA) * 0.5f
        Book3DHingeState(
            isBackHemisphere = true,
            hingeOffsetFromCenter = hingeOffset,
            coverRotationY = alpha,
            spineRotationY = alpha - 90f,
            showCover = alpha < 89.2f,
            showSpine = alpha > 1.2f,
            coverShadeAlpha = ((1f - cosA) * 0.26f).coerceIn(0f, 0.34f),
            spineShadeAlpha = ((1f - sinA) * 0.32f).coerceIn(0f, 0.38f),
        )
    }
}

internal fun snapInspectFace(angleDegrees: Float): BookInspectFace = when {
    angleDegrees >= 104f -> BookInspectFace.BACK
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

private val FrontCoverHingeBrush = Brush.horizontalGradient(
    0.0f to Color.White.copy(alpha = 0.26f),
    0.035f to Color.Black.copy(alpha = 0.24f),
    0.065f to Color.White.copy(alpha = 0.14f),
    0.12f to Color.Transparent,
    0.94f to Color.Transparent,
    1.0f to Color.Black.copy(alpha = 0.16f),
)

private val BackCoverHingeBrush = Brush.horizontalGradient(
    0.0f to Color.White.copy(alpha = 0.10f),
    0.06f to Color.Transparent,
    0.88f to Color.Transparent,
    0.94f to Color.Black.copy(alpha = 0.24f),
    0.975f to Color.White.copy(alpha = 0.12f),
    1.0f to Color.Black.copy(alpha = 0.34f),
)

private val SpineCurvatureBrush = Brush.horizontalGradient(
    0.0f to Color.Black.copy(alpha = 0.28f),
    0.16f to Color.White.copy(alpha = 0.18f),
    0.36f to Color.Transparent,
    0.78f to Color.Transparent,
    0.94f to Color.Black.copy(alpha = 0.24f),
    1.0f to Color.Black.copy(alpha = 0.36f),
)

/**
 * Interactive 3D hardcover book showcase allowing the user to inspect Front Cover, a welded
 * zero-gap 3D Spine angle, and an editorial Back Cover (contraportada) via tap, horizontal drag,
 * or quick face buttons.
 */
@Composable
fun InteractiveBook3D(
    book: Book,
    reduceMotion: Boolean,
    metadataState: MetadataUiState = MetadataUiState.IDLE,
    modifier: Modifier = Modifier,
) {
    val palette = rememberSpinePalette(book)
    val geometry = remember(book.id, book.title, book.author, book.format, book.pageCount) {
        SpineAppearance.geometryFor(book)
    }
    val detailSpineDp = remember(book.id, book.format, book.pageCount) {
        SpineAppearance.detailSpineWidthDp(book).dp
    }
    val subjects = remember(book.subjects) { SubjectNormalizer.decodeSubjects(book.subjects) }
    val titleLabel = displayTitle(book)
    val density = LocalDensity.current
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
                        dampingRatio = 0.80f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
        }
    }

    val coverWidthDp = 180.dp
    val spineWidthDp = detailSpineDp
    val bookHeightDp = 258.dp
    val coverWidthPx = with(density) { coverWidthDp.toPx() }
    val spineWidthPx = with(density) { spineWidthDp.toPx() }
    val cameraDistancePx = 14f * density.density

    val currentAngle = if (reduceMotion) selectedFace.targetAngle else angle.value

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(bookHeightDp + 28.dp)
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
                                // Pushing right reveals the left spine and turns toward the back cover.
                                val deltaDegrees = dragAmount * 0.55f
                                angle.snapTo((angle.value + deltaDegrees).coerceIn(0f, 180f))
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
                    .size(width = 204.dp, height = 22.dp),
            ) {
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.Black.copy(alpha = 0.28f), Color.Transparent),
                        center = center,
                        radius = size.width * 0.52f,
                    ),
                )
            }

            if (reduceMotion) {
                AnimatedContent(
                    targetState = selectedFace,
                    transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
                    label = "reducedMotionBookFace",
                ) { face ->
                    when (face) {
                        BookInspectFace.BACK -> HardcoverBackFace(
                            book = book,
                            title = titleLabel,
                            palette = palette,
                            subjects = subjects,
                            isEnrichingMetadata = metadataState == MetadataUiState.PENDING,
                            shadeAlpha = 0f,
                            modifier = Modifier.size(coverWidthDp, bookHeightDp),
                        )
                        BookInspectFace.SPINE_3D -> Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WeldedSpineFace(
                                title = titleLabel,
                                monogram = geometry.monogram,
                                palette = palette,
                                shadeAlpha = 0.08f,
                                modifier = Modifier.size(spineWidthDp, bookHeightDp),
                            )
                            HardcoverFrontFace(
                                book = book,
                                showPageEdge = false,
                                shadeAlpha = 0f,
                                modifier = Modifier.size(coverWidthDp - 16.dp, bookHeightDp),
                            )
                        }
                        BookInspectFace.FRONT -> HardcoverFrontFace(
                            book = book,
                            showPageEdge = true,
                            shadeAlpha = 0f,
                            modifier = Modifier.size(coverWidthDp, bookHeightDp),
                        )
                    }
                }
            } else {
                val hinge = computeBook3DHinge(currentAngle, coverWidthPx, spineWidthPx)
                Welded3DBookAssembly(
                    hinge = hinge,
                    coverWidthDp = coverWidthDp,
                    spineWidthDp = spineWidthDp,
                    bookHeightDp = bookHeightDp,
                    cameraDistancePx = cameraDistancePx,
                    spineContent = {
                        WeldedSpineFace(
                            title = titleLabel,
                            monogram = geometry.monogram,
                            palette = palette,
                            shadeAlpha = hinge.spineShadeAlpha,
                            modifier = Modifier.fillMaxSize(),
                        )
                    },
                    coverContent = {
                        if (!hinge.isBackHemisphere) {
                            HardcoverFrontFace(
                                book = book,
                                showPageEdge = currentAngle < 8f,
                                shadeAlpha = hinge.coverShadeAlpha,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            HardcoverBackFace(
                                book = book,
                                title = titleLabel,
                                palette = palette,
                                subjects = subjects,
                                isEnrichingMetadata = metadataState == MetadataUiState.PENDING,
                                shadeAlpha = hinge.coverShadeAlpha,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    },
                )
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

/**
 * Places the spine and active cover on the exact same vertical hinge pixel (`hingeX`) with
 * identical height and camera distance so perspective projection joins them seamlessly with zero gap.
 */
@Composable
private fun Welded3DBookAssembly(
    hinge: Book3DHingeState,
    coverWidthDp: androidx.compose.ui.unit.Dp,
    spineWidthDp: androidx.compose.ui.unit.Dp,
    bookHeightDp: androidx.compose.ui.unit.Dp,
    cameraDistancePx: Float,
    spineContent: @Composable () -> Unit,
    coverContent: @Composable () -> Unit,
) {
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .height(bookHeightDp),
        content = {
            Box(Modifier.size(spineWidthDp, bookHeightDp)) { spineContent() }
            Box(Modifier.size(coverWidthDp, bookHeightDp)) { coverContent() }
        },
    ) { measurables, constraints ->
        val spinePxW = spineWidthDp.roundToPx()
        val coverPxW = coverWidthDp.roundToPx()
        val heightPx = bookHeightDp.roundToPx()
        val spinePlaceable = measurables[0].measure(Constraints.fixed(spinePxW, heightPx))
        val coverPlaceable = measurables[1].measure(Constraints.fixed(coverPxW, heightPx))

        val totalWidth = constraints.maxWidth
        val hingeX = (totalWidth * 0.5f + hinge.hingeOffsetFromCenter).roundToInt()

        layout(totalWidth, heightPx) {
            // 1px overlap tucked behind the hinge prevents any subpixel anti-aliasing seam.
            val seamOverlapPx = 1
            if (!hinge.isBackHemisphere) {
                if (hinge.showSpine) {
                    spinePlaceable.placeWithLayer(
                        x = hingeX - spinePxW + seamOverlapPx,
                        y = 0,
                        zIndex = 0f,
                    ) {
                        cameraDistance = cameraDistancePx
                        transformOrigin = TransformOrigin(1f, 0.5f)
                        rotationY = hinge.spineRotationY
                    }
                }
                if (hinge.showCover) {
                    coverPlaceable.placeWithLayer(
                        x = hingeX,
                        y = 0,
                        zIndex = 1f,
                    ) {
                        cameraDistance = cameraDistancePx
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        rotationY = hinge.coverRotationY
                    }
                }
            } else {
                if (hinge.showSpine) {
                    spinePlaceable.placeWithLayer(
                        x = hingeX - seamOverlapPx,
                        y = 0,
                        zIndex = 0f,
                    ) {
                        cameraDistance = cameraDistancePx
                        transformOrigin = TransformOrigin(0f, 0.5f)
                        rotationY = hinge.spineRotationY
                    }
                }
                if (hinge.showCover) {
                    coverPlaceable.placeWithLayer(
                        x = hingeX - coverPxW,
                        y = 0,
                        zIndex = 1f,
                    ) {
                        cameraDistance = cameraDistancePx
                        transformOrigin = TransformOrigin(1f, 0.5f)
                        rotationY = hinge.coverRotationY
                    }
                }
            }
        }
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
    shadeAlpha: Float,
    modifier: Modifier = Modifier,
) {
    // Sharp 0dp corners on the left spine hinge so it welds flush to the spine; rounded outer fore-edge.
    val coverShape = RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 10.dp, bottomEnd = 10.dp)
    Box(modifier = modifier) {
        if (showPageEdge) {
            Canvas(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight(0.96f)
                    .width(5.dp),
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
                .clip(coverShape)
                .drawWithContent {
                    drawContent()
                    drawRect(brush = FrontCoverHingeBrush)
                    if (shadeAlpha > 0.005f) {
                        drawRect(color = Color.Black.copy(alpha = shadeAlpha))
                    }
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
private fun WeldedSpineFace(
    title: String,
    monogram: String,
    palette: SpinePalette,
    shadeAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val baseColor = Color(palette.baseArgb)
    val accentColor = Color(palette.accentArgb)
    val textColor = Color(palette.textArgb)

    Box(
        modifier = modifier
            .background(baseColor)
            .drawWithContent {
                drawContent()
                drawRect(brush = SpineCurvatureBrush)
                if (shadeAlpha > 0.005f) {
                    drawRect(color = Color.Black.copy(alpha = shadeAlpha))
                }
            }
            .padding(vertical = 16.dp, horizontal = 4.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(0.72f)
                        .height(2.dp)
                        .background(accentColor.copy(alpha = 0.80f), RoundedCornerShape(1.dp)),
                )
                Box(
                    Modifier
                        .fillMaxWidth(0.50f)
                        .height(1.dp)
                        .background(accentColor.copy(alpha = 0.50f), RoundedCornerShape(1.dp)),
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Layout(
                    content = {
                        Text(
                            text = title,
                            color = textColor,
                            fontSize = 11.sp,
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

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = monogram,
                    color = accentColor,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Serif,
                    maxLines = 1,
                )
                Box(
                    Modifier
                        .fillMaxWidth(0.70f)
                        .height(2.dp)
                        .background(accentColor.copy(alpha = 0.65f), RoundedCornerShape(1.dp)),
                )
            }
        }
    }
}

@Composable
private fun HardcoverBackFace(
    book: Book,
    title: String,
    palette: SpinePalette,
    subjects: List<String>,
    isEnrichingMetadata: Boolean,
    shadeAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val baseColor = Color(palette.baseArgb)
    val accentColor = Color(palette.accentArgb)
    val textColor = Color(palette.textArgb)
    val secondaryTextColor = Color(palette.secondaryTextArgb)
    // Sharp 0dp corners on the right spine hinge; rounded 10dp on the outer fore-edge.
    val backShape = RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp, topEnd = 0.dp, bottomEnd = 0.dp)
    val liked = BookRating.normalize(book.userRating) == BookRating.LIKED

    val darkerShade = remember(palette.baseArgb) {
        val r = (((palette.baseArgb ushr 16) and 0xFF) * 0.72f).toInt().coerceIn(0, 255)
        val g = (((palette.baseArgb ushr 8) and 0xFF) * 0.72f).toInt().coerceIn(0, 255)
        val b = ((palette.baseArgb and 0xFF) * 0.72f).toInt().coerceIn(0, 255)
        Color((0xFF shl 24) or (r shl 16) or (g shl 8) or b)
    }

    Box(
        modifier = modifier
            .clip(backShape)
            .background(Brush.linearGradient(colors = listOf(baseColor, darkerShade)))
            .drawWithContent {
                drawContent()
                drawRect(brush = BackCoverHingeBrush)
                if (shadeAlpha > 0.005f) {
                    drawRect(color = Color.Black.copy(alpha = shadeAlpha))
                }
            }
            .padding(start = 14.dp, end = 16.dp, top = 13.dp, bottom = 12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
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

                if (book.description.isNullOrBlank() && isEnrichingMetadata) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(vertical = 8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.6.dp,
                            color = accentColor,
                        )
                        Text(
                            text = stringResource(R.string.metadata_pending),
                            color = secondaryTextColor,
                            fontSize = 9.sp,
                        )
                    }
                } else {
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
                }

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
                        val yearPart = book.year?.takeIf(String::isNotBlank)?.let {
                            stringResource(R.string.detail_back_cover_edition_year, it)
                        } ?: stringResource(R.string.detail_back_cover_local_edition)
                        val pagesPart = book.pageCount?.takeIf { it > 0 }?.let { count ->
                            if (count == 1) stringResource(R.string.detail_pages_short_one)
                            else stringResource(R.string.detail_pages_short_many, count)
                        }
                        val subline = if (pagesPart != null) "$yearPart · $pagesPart" else yearPart
                        Text(
                            text = publisherLabel,
                            color = textColor,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = subline,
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
