package com.example.readingapp.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.example.readingapp.Book
import com.example.readingapp.Cover
import com.example.readingapp.R
import com.example.readingapp.ReadingStatus
import com.example.readingapp.data.recommendations.BookRating
import com.example.readingapp.data.recommendations.SubjectNormalizer
import com.example.readingapp.displayTitle
import com.example.readingapp.readingStatus
import com.example.readingapp.ui.components.CoverBucket
import com.example.readingapp.ui.components.SpineAppearance
import com.example.readingapp.ui.components.SpinePalette
import com.example.readingapp.ui.components.rememberSpinePalette
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

enum class BookInspectFace(val targetAngle: Float) {
    FRONT(0f),
    SPINE_3D(38f),
    BACK(180f),
    PAGES_3D(322f),
}

internal enum class BookFaceKind { FRONT, SPINE, BACK, PAGES }

/**
 * Exact 360° 4-sided welded prism projection state for a hardcover book.
 *
 * At every angle in [0°, 360°), at most TWO vertical faces of the book prism are visible and meet
 * along one shared vertical hinge line (`z = 0`):
 *  - Q1 [0°, 90°]:   SPINE (left)  + FRONT (right)
 *  - Q2 (90°, 180°]: BACK (left)   + SPINE (right)
 *  - Q3 (180°, 270°]: PAGES (left) + BACK (right)
 *  - Q4 (270°, 360°): FRONT (left) + PAGES (right)
 *
 * Rendering only the 2 visible faces keeps GPU/CPU work identical to a 2-face flip while giving
 * a complete, continuous 360° physical book (Portada, Lomo, Reverso y Canto de páginas).
 */
internal data class Book3DHingeState(
    val leftFace: BookFaceKind,
    val rightFace: BookFaceKind,
    val leftWidthIsCover: Boolean,
    val hingeOffsetFromCenter: Float,
    val leftRotationY: Float,
    val rightRotationY: Float,
    val showLeft: Boolean,
    val showRight: Boolean,
    val leftShadeAlpha: Float,
    val rightShadeAlpha: Float,
)

internal fun normalizeAngle360(degrees: Float): Float {
    val mod = degrees % 360f
    return if (mod < 0f) mod + 360f else mod
}

internal fun shortestAngleTarget(currentDegrees: Float, targetNormalized: Float): Float {
    val currentNorm = normalizeAngle360(currentDegrees)
    var delta = targetNormalized - currentNorm
    if (delta > 180f) delta -= 360f
    if (delta < -180f) delta += 360f
    return currentDegrees + delta
}

internal fun computeBook3DHinge(
    angleDegrees: Float,
    coverWidth: Float,
    spineWidth: Float,
): Book3DHingeState {
    val theta = normalizeAngle360(angleDegrees)
    return when {
        // Q1 [0°, 90°]: Spine on LEFT of hinge, Front Cover on RIGHT of hinge
        theta <= 90f -> {
            val rad = theta * PI / 180.0
            val cosT = cos(rad).toFloat()
            val sinT = sin(rad).toFloat()
            Book3DHingeState(
                leftFace = BookFaceKind.SPINE,
                rightFace = BookFaceKind.FRONT,
                leftWidthIsCover = false,
                hingeOffsetFromCenter = (spineWidth * sinT - coverWidth * cosT) * 0.5f,
                leftRotationY = 90f - theta,
                rightRotationY = -theta,
                showLeft = theta > 0.6f,
                showRight = theta < 89.4f,
                leftShadeAlpha = ((1f - sinT) * 0.30f).coerceIn(0f, 0.36f),
                rightShadeAlpha = ((1f - cosT) * 0.24f).coerceIn(0f, 0.30f),
            )
        }
        // Q2 (90°, 180°]: Back Cover on LEFT of hinge, Spine on RIGHT of hinge
        theta <= 180f -> {
            val alpha = 180f - theta
            val rad = alpha * PI / 180.0
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            Book3DHingeState(
                leftFace = BookFaceKind.BACK,
                rightFace = BookFaceKind.SPINE,
                leftWidthIsCover = true,
                hingeOffsetFromCenter = (coverWidth * cosA - spineWidth * sinA) * 0.5f,
                leftRotationY = alpha,
                rightRotationY = alpha - 90f,
                showLeft = alpha < 89.4f,
                showRight = alpha > 0.6f,
                leftShadeAlpha = ((1f - cosA) * 0.24f).coerceIn(0f, 0.30f),
                rightShadeAlpha = ((1f - sinA) * 0.30f).coerceIn(0f, 0.36f),
            )
        }
        // Q3 (180°, 270°]: Pages block on LEFT of hinge, Back Cover on RIGHT of hinge
        theta <= 270f -> {
            val beta = theta - 180f
            val rad = beta * PI / 180.0
            val cosB = cos(rad).toFloat()
            val sinB = sin(rad).toFloat()
            Book3DHingeState(
                leftFace = BookFaceKind.PAGES,
                rightFace = BookFaceKind.BACK,
                leftWidthIsCover = false,
                hingeOffsetFromCenter = (spineWidth * sinB - coverWidth * cosB) * 0.5f,
                leftRotationY = 90f - beta,
                rightRotationY = -beta,
                showLeft = beta > 0.6f,
                showRight = beta < 89.4f,
                leftShadeAlpha = ((1f - sinB) * 0.26f).coerceIn(0f, 0.32f),
                rightShadeAlpha = ((1f - cosB) * 0.24f).coerceIn(0f, 0.30f),
            )
        }
        // Q4 (270°, 360°): Front Cover on LEFT of hinge, Pages block on RIGHT of hinge
        else -> {
            val gamma = 360f - theta
            val rad = gamma * PI / 180.0
            val cosG = cos(rad).toFloat()
            val sinG = sin(rad).toFloat()
            Book3DHingeState(
                leftFace = BookFaceKind.FRONT,
                rightFace = BookFaceKind.PAGES,
                leftWidthIsCover = true,
                hingeOffsetFromCenter = (coverWidth * cosG - spineWidth * sinG) * 0.5f,
                leftRotationY = gamma,
                rightRotationY = gamma - 90f,
                showLeft = gamma < 89.4f,
                showRight = gamma > 0.6f,
                leftShadeAlpha = ((1f - cosG) * 0.24f).coerceIn(0f, 0.30f),
                rightShadeAlpha = ((1f - sinG) * 0.26f).coerceIn(0f, 0.32f),
            )
        }
    }
}

internal fun snapInspectFace(angleDegrees: Float, velocityPxPerSec: Float = 0f): BookInspectFace {
    val norm = normalizeAngle360(angleDegrees)
    if (velocityPxPerSec > 900f) {
        return when {
            norm < 30f || norm >= 335f -> BookInspectFace.SPINE_3D
            norm < 165f -> BookInspectFace.BACK
            norm < 290f -> BookInspectFace.PAGES_3D
            else -> BookInspectFace.FRONT
        }
    }
    if (velocityPxPerSec < -900f) {
        return when {
            norm > 330f || norm <= 25f -> BookInspectFace.PAGES_3D
            norm > 195f -> BookInspectFace.BACK
            norm > 70f -> BookInspectFace.SPINE_3D
            else -> BookInspectFace.FRONT
        }
    }
    return when {
        norm in 18f..104f -> BookInspectFace.SPINE_3D
        norm in 104f..256f -> BookInspectFace.BACK
        norm in 256f..342f -> BookInspectFace.PAGES_3D
        else -> BookInspectFace.FRONT
    }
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
    0.0f to Color.White.copy(alpha = 0.28f),
    0.032f to Color.Black.copy(alpha = 0.24f),
    0.062f to Color.White.copy(alpha = 0.14f),
    0.12f to Color.Transparent,
    0.94f to Color.Transparent,
    1.0f to Color.Black.copy(alpha = 0.16f),
)

private val BackCoverHingeBrush = Brush.horizontalGradient(
    0.0f to Color.White.copy(alpha = 0.10f),
    0.06f to Color.Transparent,
    0.88f to Color.Transparent,
    0.94f to Color.Black.copy(alpha = 0.24f),
    0.975f to Color.White.copy(alpha = 0.14f),
    1.0f to Color.Black.copy(alpha = 0.34f),
)

private val SpineCurvatureBrush = Brush.horizontalGradient(
    0.0f to Color.Black.copy(alpha = 0.26f),
    0.18f to Color.White.copy(alpha = 0.18f),
    0.40f to Color.Transparent,
    0.78f to Color.Transparent,
    0.94f to Color.Black.copy(alpha = 0.22f),
    1.0f to Color.Black.copy(alpha = 0.34f),
)

private val PagesBlockShadingBrush = Brush.horizontalGradient(
    0.0f to Color.Black.copy(alpha = 0.22f),
    0.12f to Color.Transparent,
    0.88f to Color.Transparent,
    1.0f to Color.Black.copy(alpha = 0.22f),
)

private val PageCreamBase = Color(0xFFF1E8D6)
private val PageSheetLineDark = Color(0xFFD1C3A7)
private val PageSheetLineLight = Color(0xFFFAF5EA)
private val RibbonGold = Color(0xFFE6B96A)

/**
 * Interactive full-360° 4-sided 3D hardcover book showcase allowing the user to inspect
 * Front Cover, Spine, Back Cover (contraportada), and the recessed Pages fore-edge.
 */
@Composable
fun InteractiveBook3D(
    book: Book,
    reduceMotion: Boolean,
    metadataState: MetadataUiState = MetadataUiState.IDLE,
    onRequestFullscreen: ((BookInspectFace) -> Unit)? = null,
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
    val scope = rememberCoroutineScope()

    var selectedFace by remember(book.id) { mutableStateOf(BookInspectFace.FRONT) }
    var isDragging by remember(book.id) { mutableStateOf(false) }
    val angle = remember(book.id) { Animatable(BookInspectFace.FRONT.targetAngle) }

    fun animateToFace(face: BookInspectFace) {
        selectedFace = face
        scope.launch {
            if (reduceMotion) {
                angle.snapTo(face.targetAngle)
            } else {
                val target = shortestAngleTarget(angle.value, face.targetAngle)
                angle.animateTo(
                    targetValue = target,
                    animationSpec = spring(
                        dampingRatio = 0.88f,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
                angle.snapTo(normalizeAngle360(angle.value))
            }
        }
    }

    val isRotating = isDragging || angle.isRunning
    val liftScale by animateFloatAsState(
        targetValue = if (!reduceMotion && isRotating) 1.055f else 1f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
        label = "bookLiftScale",
    )
    val tiltX by animateFloatAsState(
        targetValue = if (!reduceMotion && isRotating) 4.5f else 0f,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
        label = "bookLiftTiltX",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .zIndex(if (isRotating) 30f else 10f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Book3DRotatableStage(
                book = book,
                titleLabel = titleLabel,
                palette = palette,
                monogram = geometry.monogram,
                subjects = subjects,
                metadataState = metadataState,
                reduceMotion = reduceMotion,
                selectedFace = selectedFace,
                angle = angle,
                coverWidthDp = 178.dp,
                spineWidthDp = detailSpineDp,
                bookHeightDp = 254.dp,
                liftScale = liftScale,
                tiltX = tiltX,
                onDragStateChanged = { isDragging = it },
                onSnapFace = { animateToFace(it) },
                onTapFlip = {
                    val next = if (selectedFace == BookInspectFace.BACK) {
                        BookInspectFace.FRONT
                    } else {
                        BookInspectFace.BACK
                    }
                    animateToFace(next)
                },
            )

            if (onRequestFullscreen != null) {
                Surface(
                    onClick = { onRequestFullscreen(selectedFace) },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.88f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 4.dp, end = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.detail_book_expand_3d),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        FaceSelectorRow(
            selectedFace = selectedFace,
            onSelect = { animateToFace(it) },
        )

        Spacer(Modifier.height(5.dp))
        Text(
            text = stringResource(R.string.detail_book_flip_hint),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
        )
    }
}

/**
 * Full-screen floating 360° 3D book inspection overlay where the hardcover floats freely above the
 * dimmed screen with zero scroll clipping and generous room to read the back cover up close.
 */
@Composable
fun FullscreenBook3DOverlay(
    visible: Boolean,
    book: Book,
    initialFace: BookInspectFace,
    reduceMotion: Boolean,
    metadataState: MetadataUiState,
    onDismiss: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(200)) + scaleIn(tween(220), initialScale = 0.94f),
        exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.94f),
        modifier = Modifier.fillMaxSize().zIndex(60f),
    ) {
        val palette = rememberSpinePalette(book)
        val geometry = remember(book.id, book.title, book.author, book.format, book.pageCount) {
            SpineAppearance.geometryFor(book)
        }
        val detailSpineDp = remember(book.id, book.format, book.pageCount) {
            (SpineAppearance.detailSpineWidthDp(book) * 1.22f).dp
        }
        val subjects = remember(book.subjects) { SubjectNormalizer.decodeSubjects(book.subjects) }
        val titleLabel = displayTitle(book)
        val scope = rememberCoroutineScope()

        var selectedFace by remember(book.id, initialFace) { mutableStateOf(initialFace) }
        var isDragging by remember(book.id, initialFace) { mutableStateOf(false) }
        val angle = remember(book.id, initialFace) { Animatable(initialFace.targetAngle) }

        fun animateToFace(face: BookInspectFace) {
            selectedFace = face
            scope.launch {
                if (reduceMotion) {
                    angle.snapTo(face.targetAngle)
                } else {
                    val target = shortestAngleTarget(angle.value, face.targetAngle)
                    angle.animateTo(
                        targetValue = target,
                        animationSpec = spring(
                            dampingRatio = 0.88f,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                    angle.snapTo(normalizeAngle360(angle.value))
                }
            }
        }

        val isRotating = isDragging || angle.isRunning
        val liftScale by animateFloatAsState(
            targetValue = if (!reduceMotion && isRotating) 1.04f else 1f,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
            label = "fullscreenBookScale",
        )
        val tiltX by animateFloatAsState(
            targetValue = if (!reduceMotion && isRotating) 5f else 0f,
            animationSpec = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow),
            label = "fullscreenBookTiltX",
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.82f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                )
                .systemBarsPadding(),
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f)),
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.back),
                    tint = Color.White,
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Book3DRotatableStage(
                    book = book,
                    titleLabel = titleLabel,
                    palette = palette,
                    monogram = geometry.monogram,
                    subjects = subjects,
                    metadataState = metadataState,
                    reduceMotion = reduceMotion,
                    selectedFace = selectedFace,
                    angle = angle,
                    coverWidthDp = 224.dp,
                    spineWidthDp = detailSpineDp,
                    bookHeightDp = 324.dp,
                    liftScale = liftScale,
                    tiltX = tiltX,
                    onDragStateChanged = { isDragging = it },
                    onSnapFace = { animateToFace(it) },
                    onTapFlip = {
                        val next = if (selectedFace == BookInspectFace.BACK) {
                            BookInspectFace.FRONT
                        } else {
                            BookInspectFace.BACK
                        }
                        animateToFace(next)
                    },
                )

                Spacer(Modifier.height(22.dp))
                FaceSelectorRow(
                    selectedFace = selectedFace,
                    onSelect = { animateToFace(it) },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.detail_book_flip_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.72f),
                )
            }
        }
    }
}

@Composable
private fun FaceSelectorRow(
    selectedFace: BookInspectFace,
    onSelect: (BookInspectFace) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FacePillButton(
            label = stringResource(R.string.detail_face_front),
            selected = selectedFace == BookInspectFace.FRONT,
            onClick = { onSelect(BookInspectFace.FRONT) },
        )
        FacePillButton(
            label = stringResource(R.string.detail_face_spine),
            selected = selectedFace == BookInspectFace.SPINE_3D,
            onClick = { onSelect(BookInspectFace.SPINE_3D) },
        )
        FacePillButton(
            label = stringResource(R.string.detail_face_back),
            selected = selectedFace == BookInspectFace.BACK,
            onClick = { onSelect(BookInspectFace.BACK) },
        )
        FacePillButton(
            label = stringResource(R.string.detail_face_pages),
            selected = selectedFace == BookInspectFace.PAGES_3D,
            onClick = { onSelect(BookInspectFace.PAGES_3D) },
        )
    }
}

@Composable
private fun Book3DRotatableStage(
    book: Book,
    titleLabel: String,
    palette: SpinePalette,
    monogram: String,
    subjects: List<String>,
    metadataState: MetadataUiState,
    reduceMotion: Boolean,
    selectedFace: BookInspectFace,
    angle: Animatable<Float, *>,
    coverWidthDp: Dp,
    spineWidthDp: Dp,
    bookHeightDp: Dp,
    liftScale: Float,
    tiltX: Float,
    onDragStateChanged: (Boolean) -> Unit,
    onSnapFace: (BookInspectFace) -> Unit,
    onTapFlip: () -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val coverWidthPx = with(density) { coverWidthDp.toPx() }
    val spineWidthPx = with(density) { spineWidthDp.toPx() }
    val cameraDistancePx = 18f * density.density
    val currentAngle = if (reduceMotion) selectedFace.targetAngle else angle.value
    val isReading = readingStatus(book) == ReadingStatus.READING

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(bookHeightDp + 38.dp)
            .pointerInput(book.id, reduceMotion) {
                detectTapGestures { onTapFlip() }
            }
            .pointerInput(book.id, reduceMotion) {
                if (reduceMotion) return@pointerInput
                val velocityTracker = VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = {
                        velocityTracker.resetTracking()
                        onDragStateChanged(true)
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        scope.launch {
                            // Unbounded continuous 360° rotation in either direction.
                            val deltaDegrees = dragAmount * 0.52f
                            angle.snapTo(angle.value + deltaDegrees)
                        }
                    },
                    onDragEnd = {
                        val vx = velocityTracker.calculateVelocity().x
                        onDragStateChanged(false)
                        onSnapFace(snapInspectFace(angle.value, vx))
                    },
                    onDragCancel = {
                        onDragStateChanged(false)
                        onSnapFace(snapInspectFace(angle.value, 0f))
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val shadowAlpha = (0.30f - (liftScale - 1f) * 1.4f).coerceIn(0.16f, 0.30f)
        Canvas(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 2.dp)
                .size(width = coverWidthDp * (1.14f + (liftScale - 1f) * 0.8f), height = 24.dp),
        ) {
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(Color.Black.copy(alpha = shadowAlpha), Color.Transparent),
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
                    BookInspectFace.SPINE_3D -> Row(verticalAlignment = Alignment.CenterVertically) {
                        WeldedSpineFace(
                            title = titleLabel,
                            monogram = monogram,
                            palette = palette,
                            shadeAlpha = 0.08f,
                            modifier = Modifier.size(spineWidthDp, bookHeightDp),
                        )
                        HardcoverFrontFace(
                            book = book,
                            shadeAlpha = 0f,
                            modifier = Modifier.size(coverWidthDp - 16.dp, bookHeightDp),
                        )
                    }
                    BookInspectFace.PAGES_3D -> Row(verticalAlignment = Alignment.CenterVertically) {
                        HardcoverFrontFace(
                            book = book,
                            shadeAlpha = 0f,
                            modifier = Modifier.size(coverWidthDp - 16.dp, bookHeightDp),
                        )
                        WeldedPagesFace(
                            palette = palette,
                            showBookmarkRibbon = isReading,
                            shadeAlpha = 0.06f,
                            modifier = Modifier.size(spineWidthDp, bookHeightDp),
                        )
                    }
                    BookInspectFace.FRONT -> HardcoverFrontFace(
                        book = book,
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
                liftScale = liftScale,
                tiltX = tiltX,
                leftContent = {
                    BookFaceContent(
                        kind = hinge.leftFace,
                        book = book,
                        titleLabel = titleLabel,
                        monogram = monogram,
                        palette = palette,
                        subjects = subjects,
                        isEnrichingMetadata = metadataState == MetadataUiState.PENDING,
                        isReading = isReading,
                        shadeAlpha = hinge.leftShadeAlpha,
                    )
                },
                rightContent = {
                    BookFaceContent(
                        kind = hinge.rightFace,
                        book = book,
                        titleLabel = titleLabel,
                        monogram = monogram,
                        palette = palette,
                        subjects = subjects,
                        isEnrichingMetadata = metadataState == MetadataUiState.PENDING,
                        isReading = isReading,
                        shadeAlpha = hinge.rightShadeAlpha,
                    )
                },
            )
        }
    }
}

@Composable
private fun BookFaceContent(
    kind: BookFaceKind,
    book: Book,
    titleLabel: String,
    monogram: String,
    palette: SpinePalette,
    subjects: List<String>,
    isEnrichingMetadata: Boolean,
    isReading: Boolean,
    shadeAlpha: Float,
) {
    when (kind) {
        BookFaceKind.FRONT -> HardcoverFrontFace(
            book = book,
            shadeAlpha = shadeAlpha,
            modifier = Modifier.fillMaxSize(),
        )
        BookFaceKind.SPINE -> WeldedSpineFace(
            title = titleLabel,
            monogram = monogram,
            palette = palette,
            shadeAlpha = shadeAlpha,
            modifier = Modifier.fillMaxSize(),
        )
        BookFaceKind.BACK -> HardcoverBackFace(
            book = book,
            title = titleLabel,
            palette = palette,
            subjects = subjects,
            isEnrichingMetadata = isEnrichingMetadata,
            shadeAlpha = shadeAlpha,
            modifier = Modifier.fillMaxSize(),
        )
        BookFaceKind.PAGES -> WeldedPagesFace(
            palette = palette,
            showBookmarkRibbon = isReading,
            shadeAlpha = shadeAlpha,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * Places the two currently visible adjacent faces on the exact same vertical hinge line using
 * subpixel GPU `translationX` and `clip = false`, yielding a zero-gap, 360° solid hardcover prism.
 */
@Composable
private fun Welded3DBookAssembly(
    hinge: Book3DHingeState,
    coverWidthDp: Dp,
    spineWidthDp: Dp,
    bookHeightDp: Dp,
    cameraDistancePx: Float,
    liftScale: Float,
    tiltX: Float,
    leftContent: @Composable () -> Unit,
    rightContent: @Composable () -> Unit,
) {
    val leftWidthDp = if (hinge.leftWidthIsCover) coverWidthDp else spineWidthDp
    val rightWidthDp = if (hinge.leftWidthIsCover) spineWidthDp else coverWidthDp

    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .height(bookHeightDp)
            .graphicsLayer {
                clip = false
                scaleX = liftScale
                scaleY = liftScale
                rotationX = tiltX
                cameraDistance = cameraDistancePx
            },
        content = {
            Box(Modifier.size(leftWidthDp, bookHeightDp)) { leftContent() }
            Box(Modifier.size(rightWidthDp, bookHeightDp)) { rightContent() }
        },
    ) { measurables, constraints ->
        val leftPxW = leftWidthDp.roundToPx()
        val rightPxW = rightWidthDp.roundToPx()
        val heightPx = bookHeightDp.roundToPx()
        val leftPlaceable = measurables[0].measure(Constraints.fixed(leftPxW, heightPx))
        val rightPlaceable = measurables[1].measure(Constraints.fixed(rightPxW, heightPx))

        val totalWidth = constraints.maxWidth
        val centerX = totalWidth / 2
        val seamOverlapPx = 1.5f
        val leftZ = if (hinge.leftWidthIsCover) 1f else 0f
        val rightZ = if (hinge.leftWidthIsCover) 0f else 1f
        val leftOverlap = if (hinge.leftWidthIsCover) 0f else seamOverlapPx
        val rightOverlap = if (hinge.leftWidthIsCover) -seamOverlapPx else 0f

        layout(totalWidth, heightPx) {
            if (hinge.showLeft) {
                leftPlaceable.placeWithLayer(
                    x = centerX - leftPxW,
                    y = 0,
                    zIndex = leftZ,
                ) {
                    clip = false
                    cameraDistance = cameraDistancePx
                    translationX = hinge.hingeOffsetFromCenter + leftOverlap
                    transformOrigin = TransformOrigin(1f, 0.5f)
                    rotationY = hinge.leftRotationY
                }
            }
            if (hinge.showRight) {
                rightPlaceable.placeWithLayer(
                    x = centerX,
                    y = 0,
                    zIndex = rightZ,
                ) {
                    clip = false
                    cameraDistance = cameraDistancePx
                    translationX = hinge.hingeOffsetFromCenter + rightOverlap
                    transformOrigin = TransformOrigin(0f, 0.5f)
                    rotationY = hinge.rightRotationY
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
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun HardcoverFrontFace(
    book: Book,
    shadeAlpha: Float,
    modifier: Modifier = Modifier,
) {
    // Crisp square vertical edges so both the left spine and right page-block weld cleanly.
    val coverShape = RoundedCornerShape(2.dp)
    Box(
        modifier = modifier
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

/**
 * Lightweight Canvas-rendered physical page block (fore-edge) framed by hardcover top/bottom board
 * lips, crisp layered paper sheets, subtle inner board shadow, and an optional bookmark ribbon tail.
 */
@Composable
private fun WeldedPagesFace(
    palette: SpinePalette,
    showBookmarkRibbon: Boolean,
    shadeAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val boardColor = Color(palette.baseArgb)
    Canvas(modifier = modifier) {
        val boardThickness = 3.dp.toPx()
        val insetTopBottom = 3.5.dp.toPx()

        // Hardcover outer board rim framing the recessed pages at top, bottom, and side edges
        drawRect(color = boardColor)

        // Recessed cream page block between the front & back hardcover boards
        val pageLeft = boardThickness
        val pageRight = (size.width - boardThickness).coerceAtLeast(pageLeft + 2f)
        val pageTop = insetTopBottom
        val pageHeight = (size.height - insetTopBottom * 2f).coerceAtLeast(4f)
        val pageWidth = pageRight - pageLeft

        drawRect(
            color = PageCreamBase,
            topLeft = Offset(pageLeft, pageTop),
            size = Size(pageWidth, pageHeight),
        )

        // Individual layered paper sheet lines across the thickness of the book
        val stepPx = 2.4.dp.toPx().coerceAtLeast(2f)
        var x = pageLeft + stepPx
        var toggle = false
        while (x < pageRight - 1f) {
            drawLine(
                color = if (toggle) PageSheetLineLight else PageSheetLineDark,
                start = Offset(x, pageTop),
                end = Offset(x, pageTop + pageHeight),
                strokeWidth = 0.85.dp.toPx(),
            )
            toggle = !toggle
            x += stepPx
        }

        // Subtle inner edge shadows cast by the front & back hardcover boards onto the paper block
        drawRect(
            brush = PagesBlockShadingBrush,
            topLeft = Offset(pageLeft, pageTop),
            size = Size(pageWidth, pageHeight),
        )

        // Small golden ribbon bookmark tucked into the lower pages for books currently being read
        if (showBookmarkRibbon) {
            val ribbonW = (pageWidth * 0.36f).coerceIn(4.dp.toPx(), 10.dp.toPx())
            val ribbonLeft = pageLeft + (pageWidth - ribbonW) * 0.5f
            val ribbonTop = pageTop + pageHeight * 0.78f
            val ribbonBottom = size.height + 6.dp.toPx()
            val path = Path().apply {
                moveTo(ribbonLeft, ribbonTop)
                lineTo(ribbonLeft + ribbonW, ribbonTop)
                lineTo(ribbonLeft + ribbonW, ribbonBottom)
                lineTo(ribbonLeft + ribbonW * 0.5f, ribbonBottom - 5.dp.toPx())
                lineTo(ribbonLeft, ribbonBottom)
                close()
            }
            drawPath(path = path, color = RibbonGold)
        }

        if (shadeAlpha > 0.005f) {
            drawRect(color = Color.Black.copy(alpha = shadeAlpha))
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
    val backShape = RoundedCornerShape(2.dp)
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
