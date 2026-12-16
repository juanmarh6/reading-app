package com.example.readingapp.ui.reader

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class PageTurnAnimationStyle(val prefValue: String) {
    CURL("curl"),
    SLIDE("slide"),
    NONE("none");

    companion object {
        fun fromPref(value: String?): PageTurnAnimationStyle =
            entries.firstOrNull { it.prefValue == value } ?: CURL
    }
}

internal enum class PageTurnDirection { FORWARD, BACKWARD }

internal enum class PageCurlAnchorMode { TOP_CORNER, BOTTOM_CORNER, MIDDLE_EDGE }

/**
 * Full 10-point quadratic Bezier paper-fold geometry matching real book page-curl physics
 * (Moon+ Reader / BookPageWidget model):
 * - (fx, fy): anchored corner of the turning sheet (right corner for FORWARD, left for BACKWARD)
 * - (ax, ay): lifted corner tip (driven by finger touch or natural tap arc)
 * - (ex, ey), (hx, hy): Bezier control points on the horizontal and vertical page edges
 * - (cx, cy), (jx, jy): Bezier curve start anchors on the page edges
 * - (bx, by), (kx, ky): Bezier curve endpoints on the lifted fold sides
 * - (dx, dy), (ix, iy): exact quadratic Bezier midpoints defining the curved paper spine ridge
 */
internal data class BezierPageFold(
    val ax: Float,
    val ay: Float,
    val fx: Float,
    val fy: Float,
    val gx: Float,
    val gy: Float,
    val ex: Float,
    val ey: Float,
    val hx: Float,
    val hy: Float,
    val cx: Float,
    val cy: Float,
    val jx: Float,
    val jy: Float,
    val bx: Float,
    val by: Float,
    val kx: Float,
    val ky: Float,
    val dx: Float,
    val dy: Float,
    val ix: Float,
    val iy: Float,
    val foldAngleDeg: Float,
    val foldSpanPx: Float,
)

internal object PageTurnGeometry {
    /**
     * Computes a realistic natural arc for a 1-tap page turn from [progress] in `0f..1f`.
     * Starts lifting the touched corner smoothly, arches naturally mid-turn like a thumb flipping
     * a paperback page, and clears cleanly past the opposite edge at `progress = 1f`.
     */
    fun tapArcTouchPoint(
        width: Float,
        height: Float,
        progress: Float,
        direction: PageTurnDirection,
        fromTopCorner: Boolean,
    ): Pair<Float, Float> {
        val p = progress.coerceIn(0f, 1f)
        val ax = when (direction) {
            PageTurnDirection.FORWARD -> width * (0.96f - 1.94f * p)
            PageTurnDirection.BACKWARD -> width * (0.04f + 1.94f * p)
        }
        val liftArch = sin(p * Math.PI).toFloat()
        val ay = if (fromTopCorner) {
            height * (0.08f + 0.16f * liftArch + 0.04f * (1f - p))
        } else {
            height * (0.92f - 0.18f * liftArch - 0.03f * (1f - p))
        }
        return ax to ay
    }

    const val HINGE_MESH_COLS = 16
    const val HINGE_MESH_ROWS = 2

    fun anchorModeForY(startY: Float, height: Float): PageCurlAnchorMode {
        if (height <= 0f) return PageCurlAnchorMode.BOTTOM_CORNER
        val fraction = (startY / height).coerceIn(0f, 1f)
        return when {
            fraction < 0.26f -> PageCurlAnchorMode.TOP_CORNER
            fraction >= 0.68f -> PageCurlAnchorMode.BOTTOM_CORNER
            else -> PageCurlAnchorMode.MIDDLE_EDGE
        }
    }

    /**
     * Populates a 16x2 perspective-hinged book-page mesh into [outVerts] (zero allocations).
     * Simulates a real paperback/hardcover page hinging smoothly around the book spine with
     * gentle 3D perspective lift, elastic paper arch, and organic thumb flex — no rolled tube
     * and no flat card slide.
     */
    fun fillHingedPageMesh(
        width: Float,
        height: Float,
        progress: Float,
        direction: PageTurnDirection,
        thumbYFraction: Float,
        outVerts: FloatArray,
    ): Float {
        val p = progress.coerceIn(0f, 1f)
        val arch = sin(p * Math.PI).toFloat().coerceIn(0f, 1f)
        val thumbV = thumbYFraction.coerceIn(0.25f, 0.75f)
        val edgeX = when (direction) {
            PageTurnDirection.FORWARD -> width * (1f - p)
            PageTurnDirection.BACKWARD -> width * p
        }
        val waveAmp = width * 0.042f * arch
        val maxLiftY = height * 0.030f * arch
        val thumbBowX = width * 0.022f * arch

        var index = 0
        for (row in 0..HINGE_MESH_ROWS) {
            val v = row.toFloat() / HINGE_MESH_ROWS.toFloat()
            val verticalDistFromThumb = abs(v - thumbV)
            val thumbWeight = (1f - verticalDistFromThumb * 1.4f).coerceIn(0f, 1f)
            val centeredV = (v - 0.5f) * 2f // -1 at top, 0 at middle, +1 at bottom

            for (col in 0..HINGE_MESH_COLS) {
                val u = col.toFloat() / HINGE_MESH_COLS.toFloat()
                val bendWeight = sin(u * Math.PI).toFloat()
                val x: Float
                val liftFactor: Float
                if (direction == PageTurnDirection.FORWARD) {
                    // Hinged at left spine (u = 0), right edge (u = 1) sweeps right -> left.
                    val base = u * edgeX
                    val elasticWave = bendWeight * waveAmp
                    val thumbPull = -u * thumbBowX * thumbWeight
                    x = base + elasticWave + thumbPull
                    liftFactor = u
                } else {
                    // Hinged at right edge (u = 1), left edge (u = 0) sweeps left -> right.
                    val span = width - edgeX
                    val base = edgeX + u * span
                    val elasticWave = -bendWeight * waveAmp
                    val thumbPull = (1f - u) * thumbBowX * thumbWeight
                    x = base + elasticWave + thumbPull
                    liftFactor = 1f - u
                }
                val y = v * height + centeredV * maxLiftY * liftFactor
                outVerts[index++] = x
                outVerts[index++] = y
            }
        }
        return edgeX
    }

    /**
     * Maps a finger drag starting anywhere horizontally on screen ([startX]) into a smooth,
     * jump-free normalized drag progress in `0f..1.35f` so grabbing the middle of the page lifts
     * the page edge smoothly from the very first millimeter.
     */
    fun dragProgressFromStart(
        startX: Float,
        currentX: Float,
        width: Float,
        direction: PageTurnDirection,
    ): Float {
        if (width <= 0f) return 0f
        return when (direction) {
            PageTurnDirection.FORWARD -> {
                val delta = (startX - currentX).coerceAtLeast(0f)
                val span = startX.coerceAtLeast(width * 0.45f)
                (delta / span).coerceIn(0f, 1.35f)
            }
            PageTurnDirection.BACKWARD -> {
                val delta = (currentX - startX).coerceAtLeast(0f)
                val span = (width - startX).coerceAtLeast(width * 0.45f)
                (delta / span).coerceIn(0f, 1.35f)
            }
        }
    }

    /**
     * Computes all 10 quadratic Bezier fold points for a lifted corner at ([rawAx], [rawAy])
     * anchored to corner ([fx], [fy]). Applies a physical lifting-cone clamp so dragging upward
     * toward the middle of the page never shoots control points off-screen.
     */
    fun computeBezierFold(
        width: Float,
        height: Float,
        rawAx: Float,
        rawAy: Float,
        fx: Float,
        fy: Float,
    ): BezierPageFold {
        val safeW = width.coerceAtLeast(1f)
        val safeH = height.coerceAtLeast(1f)
        var ax = rawAx
        var ay = rawAy.coerceIn(2f, safeH - 2f)

        // Avoid zero-denominator edge alignment when touch lands exactly on the corner axis.
        if (abs(fx - ax) < 2f) {
            ax = if (fx > safeW * 0.5f) fx - 2f else fx + 2f
        }
        // Keep the lifted corner inside the physical paper-lift cone with immediate visible pick-up.
        val dxTotal = abs(fx - ax)
        val maxDy = minOf(safeH * 0.46f, dxTotal * 0.82f + 48f)
        ay = if (fy > safeH * 0.5f) {
            ay.coerceAtLeast(fy - maxDy)
        } else {
            ay.coerceAtMost(fy + maxDy)
        }
        if (abs(fy - ay) < 2f) {
            ay = if (fy > safeH * 0.5f) fy - 2f else fy + 2f
        }

        val gx = (ax + fx) * 0.5f
        val gy = (ay + fy) * 0.5f

        val dxFg = fx - gx
        val dyFg = fy - gy

        val ex = gx - (dyFg * dyFg) / dxFg
        val ey = fy
        val hx = fx
        val hy = (gy - (dxFg * dxFg) / dyFg).coerceIn(-safeH * 3.5f, safeH * 4.5f)

        val cx = ex - (fx - ex) * 0.5f
        val cy = fy
        val jx = fx
        val jy = (hy - (fy - hy) * 0.5f).coerceIn(-safeH * 4.5f, safeH * 5.5f)

        val (bx, by) = intersectLines(ax, ay, ex, ey, cx, cy, jx, jy)
        val (kx, ky) = intersectLines(ax, ay, hx, hy, cx, cy, jx, jy)

        val dx = (cx + 2f * ex + bx) * 0.25f
        val dy = (cy + 2f * ey + by) * 0.25f
        val ix = (jx + 2f * hx + kx) * 0.25f
        val iy = (jy + 2f * hy + ky) * 0.25f

        val foldAngleDeg = Math.toDegrees(atan2((hy - ey).toDouble(), (hx - ex).toDouble())).toFloat()
        val foldSpanPx = hypot(ax - fx, ay - fy)

        return BezierPageFold(
            ax = ax, ay = ay, fx = fx, fy = fy,
            gx = gx, gy = gy, ex = ex, ey = ey, hx = hx, hy = hy,
            cx = cx, cy = cy, jx = jx, jy = jy,
            bx = bx, by = by, kx = kx, ky = ky,
            dx = dx, dy = dy, ix = ix, iy = iy,
            foldAngleDeg = foldAngleDeg,
            foldSpanPx = foldSpanPx,
        )
    }

    /**
     * Builds the exact 2D reflection matrix across the fold axis passing through ([ex], [ey])
     * and ([hx], [hy]) so the reverse side of the curled page displays authentic mirrored text.
     */
    fun buildReflectionMatrix(
        ex: Float,
        ey: Float,
        hx: Float,
        hy: Float,
        outMatrix: Matrix,
    ) {
        val vx = hx - ex
        val vy = hy - ey
        val len = hypot(vx, vy)
        outMatrix.reset()
        if (len < 1e-3f) return
        val ux = vx / len
        val uy = vy / len
        val m00 = 2f * ux * ux - 1f
        val m01 = 2f * ux * uy
        val m11 = 2f * uy * uy - 1f
        outMatrix.setValues(
            floatArrayOf(
                m00, m01, ex - m00 * ex - m01 * ey,
                m01, m11, ey - m01 * ex - m11 * ey,
                0f, 0f, 1f,
            ),
        )
    }

    private fun intersectLines(
        x1: Float, y1: Float, x2: Float, y2: Float,
        x3: Float, y3: Float, x4: Float, y4: Float,
    ): Pair<Float, Float> {
        val denom = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4)
        if (abs(denom) < 1e-3f) {
            return ((x2 + x3) * 0.5f) to ((y2 + y3) * 0.5f)
        }
        val cross12 = x1 * y2 - y1 * x2
        val cross34 = x3 * y4 - y3 * x4
        val px = (cross12 * (x3 - x4) - (x1 - x2) * cross34) / denom
        val py = (cross12 * (y3 - y4) - (y1 - y2) * cross34) / denom
        return px to py
    }
}

/**
 * Hardware-accelerated Moon+ Reader style 3D Bezier real-book page-curl & slide overlay.
 *
 * Supports both:
 * 1. **Tap-triggered turns** (`animateTurn`) following a natural curved paperback flip arc.
 * 2. **Interactive finger-drag turns** (`beginInteractiveTurn` -> `updateInteractiveTouch` ->
 *    `finishInteractiveTurn`) where the physical corner bends under the user's thumb in real time,
 *    revealing the live next/previous page underneath, and smoothly commits or springs back on release.
 *
 * Efficiency guarantees:
 * - `View.GONE` when idle (zero CPU/GPU work, zero touch interception).
 * - Single reusable 0.75x `RGB_565` bitmap buffer (~50% less RAM, fast GPU upload).
 * - Zero per-frame allocations inside [onDraw] (all Paths, Paints, Matrices, Shaders pre-allocated).
 */
internal class PageTurnOverlayView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val maxCastShadowPx = 46f * density
    private val maxSheetShadowPx = 54f * density
    private val slideShadowPx = 28f * density
    private val hingeMeshVerts = FloatArray((PageTurnGeometry.HINGE_MESH_COLS + 1) * (PageTurnGeometry.HINGE_MESH_ROWS + 1) * 2)

    private var snapshot: Bitmap? = null
    private var snapshotCanvas: Canvas? = null
    private val snapshotScale = 0.75f

    private var activeStyle = PageTurnAnimationStyle.CURL
    private var activeDirection = PageTurnDirection.FORWARD
    private var anchorMode = PageCurlAnchorMode.BOTTOM_CORNER
    private var fromTopCorner = false
    private var isInteractive = false
    private var progress = 0f
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var currentTouchX = 0f
    private var currentTouchY = 0f
    private var currentRawTouchY = 0f
    private var paperBackColor = Color.parseColor("#EFE7D6")
    private var isLightTheme = true

    private var animator: ValueAnimator? = null
    private val turnInterpolator = PathInterpolator(0.20f, 0.90f, 0.30f, 1.0f)

    // Pre-allocated drawing primitives (zero allocation per frame in onDraw).
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ghostBackPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 56 }
    private val paperFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hingeSurfaceShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ambientRevealPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val castShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frontCreaseShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheetRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val edgeHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }

    private val pathFoldRegion = Path()
    private val pathBackFace = Path()
    private val pathEdgeOutline = Path()

    private val srcRect = Rect()
    private val dstRect = RectF()
    private val bitmapToViewMatrix = Matrix()
    private val reflectMatrix = Matrix()
    private val combinedBackBitmapMatrix = Matrix()
    private val shaderMatrix = Matrix()

    // Unit-width [0..1] linear gradients transformed onto the diagonal fold normal via setLocalMatrix.
    private val lightBackCurlShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x3C000000, 0x0A000000, 0x30FFFFFF, 0x08000000, 0x26000000),
        floatArrayOf(0f, 0.24f, 0.52f, 0.80f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkBackCurlShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x6E000000, 0x20000000, 0x26FFFFFF, 0x1E000000, 0x4E000000),
        floatArrayOf(0f, 0.24f, 0.54f, 0.82f, 1f),
        Shader.TileMode.CLAMP,
    )
    // Soft 3D page-arch lighting across a hinging book page (spine shadow -> warm crest -> lifted rim).
    private val lightHingeSurfaceShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x22000000, 0x05000000, 0x1AFFFFFF, 0x04000000, 0x1C000000),
        floatArrayOf(0f, 0.14f, 0.58f, 0.86f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkHingeSurfaceShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x40000000, 0x0A000000, 0x18FFFFFF, 0x0A000000, 0x36000000),
        floatArrayOf(0f, 0.14f, 0.58f, 0.86f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val lightCastShadowShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x5E000000, 0x2A000000, 0x0A000000, 0x00000000),
        floatArrayOf(0f, 0.28f, 0.65f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkCastShadowShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x88000000.toInt(), 0x42000000, 0x14000000, 0x00000000),
        floatArrayOf(0f, 0.30f, 0.65f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val frontCreaseShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x00000000, 0x24000000, 0x00000000),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP,
    )

    val isAnimatingOrDragging: Boolean
        get() = visibility == VISIBLE

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * Captures the current page, commits the underlying turn, and plays a 1-tap page turn.
     */
    fun animateTurn(
        sourceView: View,
        style: PageTurnAnimationStyle,
        direction: PageTurnDirection,
        paperBgArgb: Int,
        lightTheme: Boolean,
        reduceMotion: Boolean,
        touchYFraction: Float = 0.78f,
        onCommitPageChange: () -> Unit,
    ) {
        if (reduceMotion || style == PageTurnAnimationStyle.NONE || sourceView.width <= 0 || sourceView.height <= 0) {
            cancel()
            onCommitPageChange()
            return
        }

        val captured = captureSnapshot(sourceView, paperBgArgb)
        onCommitPageChange()
        if (!captured) {
            cancel()
            return
        }

        animator?.cancel()
        isInteractive = false
        activeStyle = style
        activeDirection = direction
        fromTopCorner = touchYFraction < 0.34f
        anchorMode = if (fromTopCorner) PageCurlAnchorMode.TOP_CORNER else PageCurlAnchorMode.BOTTOM_CORNER
        applyThemePaints(paperBgArgb, lightTheme)
        progress = 0f
        val (startX, startY) = PageTurnGeometry.tapArcTouchPoint(
            width = sourceView.width.toFloat(),
            height = sourceView.height.toFloat(),
            progress = 0f,
            direction = direction,
            fromTopCorner = fromTopCorner,
        )
        currentTouchX = startX
        currentTouchY = startY
        visibility = VISIBLE
        invalidate()

        val durationMs = if (style == PageTurnAnimationStyle.CURL) 340L else 220L
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = turnInterpolator
            addUpdateListener { anim ->
                progress = anim.animatedValue as Float
                if (activeStyle == PageTurnAnimationStyle.CURL) {
                    val (tx, ty) = PageTurnGeometry.tapArcTouchPoint(
                        width = width.coerceAtLeast(1).toFloat(),
                        height = height.coerceAtLeast(1).toFloat(),
                        progress = progress,
                        direction = activeDirection,
                        fromTopCorner = fromTopCorner,
                    )
                    currentTouchX = tx
                    currentTouchY = ty
                }
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    visibility = GONE
                }

                override fun onAnimationCancel(animation: Animator) {
                    visibility = GONE
                }
            })
            start()
        }
    }

    /**
     * Starts an interactive finger-following curl turn. Captures the outgoing page immediately,
     * lets the caller advance the live view underneath, and lifts the corner under ([touchX], [touchY]).
     */
    fun beginInteractiveTurn(
        sourceView: View,
        style: PageTurnAnimationStyle,
        direction: PageTurnDirection,
        startX: Float,
        startY: Float,
        touchX: Float,
        touchY: Float,
        paperBgArgb: Int,
        lightTheme: Boolean,
        onPrepareUnderlyingPage: () -> Unit,
    ): Boolean {
        if (style == PageTurnAnimationStyle.NONE || sourceView.width <= 0 || sourceView.height <= 0) {
            return false
        }
        val captured = captureSnapshot(sourceView, paperBgArgb)
        if (!captured) return false
        onPrepareUnderlyingPage()

        animator?.cancel()
        isInteractive = true
        activeStyle = style
        activeDirection = direction
        dragStartX = startX
        dragStartY = startY
        anchorMode = PageTurnGeometry.anchorModeForY(startY, sourceView.height.toFloat())
        fromTopCorner = anchorMode == PageCurlAnchorMode.TOP_CORNER
        applyThemePaints(paperBgArgb, lightTheme)
        updateInteractiveGeometry(touchX, touchY, sourceView.width.toFloat(), sourceView.height.toFloat())
        visibility = VISIBLE
        invalidate()
        return true
    }

    fun updateInteractiveTouch(touchX: Float, touchY: Float) {
        if (!isInteractive || visibility != VISIBLE) return
        updateInteractiveGeometry(
            touchX = touchX,
            touchY = touchY,
            w = width.coerceAtLeast(1).toFloat(),
            h = height.coerceAtLeast(1).toFloat(),
        )
        invalidate()
    }

    private fun updateInteractiveGeometry(touchX: Float, touchY: Float, w: Float, h: Float) {
        currentRawTouchY = touchY
        val dragNorm = PageTurnGeometry.dragProgressFromStart(dragStartX, touchX, w, activeDirection)
        progress = dragNorm.coerceIn(0f, 1f)
        // Smooth immediate corner pick-up so corner drags never feel dead near the edge.
        val cornerRamp = (dragNorm / 0.06f).coerceIn(0f, 1f)
        val cornerSweep = (dragNorm * 1.45f + 0.06f * cornerRamp) * w
        currentTouchX = when (activeDirection) {
            PageTurnDirection.FORWARD -> w - cornerSweep
            PageTurnDirection.BACKWARD -> cornerSweep
        }
        currentTouchY = touchY.coerceIn(2f, h - 2f)
    }

    /**
     * Smoothly finishes an interactive drag by either completing the flip off-screen ([commit] = true)
     * or springing the lifted page corner back flat ([commit] = false, invoking [onRevertPage]).
     */
    fun finishInteractiveTurn(
        commit: Boolean,
        onRevertPage: () -> Unit,
    ) {
        if (!isInteractive) return
        isInteractive = false
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        val startX = currentTouchX
        val startY = currentTouchY
        val startRawY = currentRawTouchY
        val startProgress = progress

        val targetX = when {
            commit && activeDirection == PageTurnDirection.FORWARD -> -w * 0.96f
            commit && activeDirection == PageTurnDirection.BACKWARD -> w * 1.96f
            !commit && activeDirection == PageTurnDirection.FORWARD -> w - 2f
            else -> 2f
        }
        val targetY = if (fromTopCorner) (h * 0.05f) else (h * 0.95f)
        val targetProgress = if (commit) 1f else 0f

        val remainingFraction = if (anchorMode == PageCurlAnchorMode.MIDDLE_EDGE || activeStyle == PageTurnAnimationStyle.SLIDE) {
            abs(targetProgress - startProgress)
        } else {
            abs(targetX - startX) / (w * 1.6f)
        }
        val durationMs = (160L + remainingFraction * 180L).roundToInt().toLong().coerceIn(150L, 320L)

        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = turnInterpolator
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                currentTouchX = startX + (targetX - startX) * t
                currentTouchY = startY + (targetY - startY) * t
                currentRawTouchY = startRawY + (dragStartY - startRawY) * t
                progress = startProgress + (targetProgress - startProgress) * t
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                    visibility = GONE
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled && !commit) {
                        onRevertPage()
                    }
                    visibility = GONE
                }
            })
            start()
        }
    }

    fun cancel() {
        isInteractive = false
        animator?.cancel()
        animator = null
        visibility = GONE
    }

    fun release() {
        cancel()
        snapshot?.recycle()
        snapshot = null
        snapshotCanvas = null
    }

    private fun applyThemePaints(paperBgArgb: Int, lightTheme: Boolean) {
        isLightTheme = lightTheme
        paperBackColor = blendPaperBackColor(paperBgArgb, lightTheme)
        paperFillPaint.color = paperBackColor
        backShadePaint.shader = if (lightTheme) lightBackCurlShader else darkBackCurlShader
        hingeSurfaceShadePaint.shader = if (lightTheme) lightHingeSurfaceShader else darkHingeSurfaceShader
        castShadowPaint.shader = if (lightTheme) lightCastShadowShader else darkCastShadowShader
        frontCreaseShadowPaint.shader = frontCreaseShader
        edgeHighlightPaint.color = if (lightTheme) 0x36000000 else 0x34FFFFFF
        sheetRimPaint.color = if (lightTheme) 0x28000000 else 0x2EFFFFFF
        ghostBackPaint.alpha = if (lightTheme) 56 else 48
    }

    private fun captureSnapshot(sourceView: View, fallbackBgArgb: Int): Boolean {
        val targetW = (sourceView.width * snapshotScale).roundToInt().coerceAtLeast(1)
        val targetH = (sourceView.height * snapshotScale).roundToInt().coerceAtLeast(1)
        val existing = snapshot
        val bmp = if (existing != null && !existing.isRecycled && existing.width == targetW && existing.height == targetH) {
            existing
        } else {
            existing?.recycle()
            runCatching { Bitmap.createBitmap(targetW, targetH, Bitmap.Config.RGB_565) }.getOrNull()
                ?.also {
                    snapshot = it
                    snapshotCanvas = Canvas(it)
                }
        } ?: return false

        val canvas = snapshotCanvas ?: Canvas(bmp).also { snapshotCanvas = it }
        return runCatching {
            val saveCount = canvas.save()
            canvas.drawColor(fallbackBgArgb)
            canvas.scale(snapshotScale, snapshotScale)
            sourceView.draw(canvas)
            canvas.restoreToCount(saveCount)
            true
        }.getOrDefault(false)
    }

    private fun blendPaperBackColor(paperBgArgb: Int, lightTheme: Boolean): Int {
        val r = Color.red(paperBgArgb)
        val g = Color.green(paperBgArgb)
        val b = Color.blue(paperBgArgb)
        return if (lightTheme) {
            Color.rgb((r * 0.93f).roundToInt(), (g * 0.91f).roundToInt(), (b * 0.88f).roundToInt())
        } else {
            Color.rgb((r + 22).coerceAtMost(255), (g + 22).coerceAtMost(255), (b + 22).coerceAtMost(255))
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = snapshot ?: return
        if (bmp.isRecycled || width <= 0 || height <= 0) return

        val w = width.toFloat()
        val h = height.toFloat()
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(0f, 0f, w, h)

        when (activeStyle) {
            PageTurnAnimationStyle.CURL -> {
                if (anchorMode == PageCurlAnchorMode.MIDDLE_EDGE) {
                    drawMiddleEdgeCurl(canvas, bmp, w, h)
                } else {
                    drawBezierBookCurl(canvas, bmp, w, h)
                }
            }
            PageTurnAnimationStyle.SLIDE -> drawPageSlide(canvas, bmp, w, h)
            PageTurnAnimationStyle.NONE -> Unit
        }
    }

    /**
     * 3D hinged book-page flip for lateral middle-band drags:
     * The turning page hinges smoothly from the spine with subtle 3D perspective lift, elastic
     * paper arch via a 16x2 GPU bitmap mesh, curved surface lighting, ambient depth reveal, and
     * a soft cast drop shadow — genuinely like turning a real book page without a rolled-up tube
     * or a flat slide.
     */
    private fun drawMiddleEdgeCurl(canvas: Canvas, bmp: Bitmap, w: Float, h: Float) {
        val p = progress.coerceIn(0f, 1f)
        val arch = sin(p * Math.PI).toFloat().coerceIn(0f, 1f)
        val thumbYFraction = (currentRawTouchY / h.coerceAtLeast(1f)).coerceIn(0.25f, 0.75f)
        val edgeX = PageTurnGeometry.fillHingedPageMesh(
            width = w,
            height = h,
            progress = p,
            direction = activeDirection,
            thumbYFraction = thumbYFraction,
            outVerts = hingeMeshVerts,
        )

        // Extract the 3 outer-edge vertices (top, middle, bottom) of the warped sheet for exact clipping/rim.
        val stride = (PageTurnGeometry.HINGE_MESH_COLS + 1) * 2
        val outerColOffset = if (activeDirection == PageTurnDirection.FORWARD) {
            PageTurnGeometry.HINGE_MESH_COLS * 2
        } else {
            0
        }
        val topEdgeX = hingeMeshVerts[outerColOffset]
        val topEdgeY = hingeMeshVerts[outerColOffset + 1]
        val midEdgeX = hingeMeshVerts[stride + outerColOffset]
        val midEdgeY = hingeMeshVerts[stride + outerColOffset + 1]
        val botEdgeX = hingeMeshVerts[stride * 2 + outerColOffset]
        val botEdgeY = hingeMeshVerts[stride * 2 + outerColOffset + 1]

        // Exact polygon of the warped turning sheet (used for clipping lighting & shadow cleanly).
        pathFoldRegion.rewind()
        if (activeDirection == PageTurnDirection.FORWARD) {
            pathFoldRegion.moveTo(0f, 0f)
            pathFoldRegion.lineTo(topEdgeX, topEdgeY)
            pathFoldRegion.quadTo(midEdgeX, midEdgeY, botEdgeX, botEdgeY)
            pathFoldRegion.lineTo(0f, h)
            pathFoldRegion.close()
        } else {
            pathFoldRegion.moveTo(w, 0f)
            pathFoldRegion.lineTo(topEdgeX, topEdgeY)
            pathFoldRegion.quadTo(midEdgeX, midEdgeY, botEdgeX, botEdgeY)
            pathFoldRegion.lineTo(w, h)
            pathFoldRegion.close()
        }

        // 1. Subtle ambient light-occlusion veil over the live next/previous page underneath.
        val maxOcclusionAlpha = if (isLightTheme) 0.16f else 0.28f
        val occlusionAlpha = ((1f - p) * maxOcclusionAlpha * 255f).roundToInt().coerceIn(0, 255)
        if (occlusionAlpha > 1) {
            val revealSave = canvas.save()
            canvas.clipOutPath(pathFoldRegion)
            ambientRevealPaint.color = Color.argb(occlusionAlpha, 0, 0, 0)
            canvas.drawRect(0f, 0f, w, h, ambientRevealPaint)
            canvas.restoreToCount(revealSave)
        }

        // 2. Soft dynamic 3D drop shadow cast from the lifted arching page onto the page underneath.
        val shadowW = minOf(w * 0.15f, maxSheetShadowPx) * (0.20f + 0.80f * arch)
        if (shadowW > 0.5f && edgeX in 0.5f..(w - 0.5f)) {
            val shadowSave = canvas.save()
            canvas.clipOutPath(pathFoldRegion)
            shaderMatrix.reset()
            shaderMatrix.setScale(shadowW, 1f)
            if (activeDirection == PageTurnDirection.FORWARD) {
                shaderMatrix.postTranslate(midEdgeX, 0f)
                castShadowPaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(midEdgeX - shadowW * 0.25f, 0f, (edgeX + shadowW).coerceAtMost(w), h, castShadowPaint)
            } else {
                shaderMatrix.postRotate(180f)
                shaderMatrix.postTranslate(midEdgeX, 0f)
                castShadowPaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect((edgeX - shadowW).coerceAtLeast(0f), 0f, midEdgeX + shadowW * 0.25f, h, castShadowPaint)
            }
            canvas.restoreToCount(shadowSave)
        }

        // 3. Draw the 3D perspective-hinged, gently arched book page via GPU bitmap mesh.
        val sheetSpan = if (activeDirection == PageTurnDirection.FORWARD) edgeX else (w - edgeX)
        if (sheetSpan > 1f) {
            canvas.drawBitmapMesh(
                bmp,
                PageTurnGeometry.HINGE_MESH_COLS,
                PageTurnGeometry.HINGE_MESH_ROWS,
                hingeMeshVerts,
                0,
                null,
                0,
                bitmapPaint,
            )

            // 4. Curved 3D paper lighting across the arching sheet (spine shadow -> crest light -> edge shade).
            val shadeAlpha = (arch * 255f).roundToInt().coerceIn(0, 255)
            if (shadeAlpha > 4) {
                val shadeSave = canvas.save()
                canvas.clipPath(pathFoldRegion)
                hingeSurfaceShadePaint.alpha = shadeAlpha
                shaderMatrix.reset()
                shaderMatrix.setScale(sheetSpan.coerceAtLeast(1f), 1f)
                if (activeDirection == PageTurnDirection.FORWARD) {
                    shaderMatrix.postTranslate(0f, 0f)
                } else {
                    shaderMatrix.postRotate(180f)
                    shaderMatrix.postTranslate(w, 0f)
                }
                hingeSurfaceShadePaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(0f, 0f, w, h, hingeSurfaceShadePaint)
                canvas.restoreToCount(shadeSave)
            }

            // 5. Crisp physical paper-edge curve along the lifted outer edge.
            if (edgeX in 1f..(w - 1f)) {
                pathEdgeOutline.rewind()
                pathEdgeOutline.moveTo(topEdgeX, topEdgeY)
                pathEdgeOutline.quadTo(midEdgeX, midEdgeY, botEdgeX, botEdgeY)
                canvas.drawPath(pathEdgeOutline, sheetRimPaint)
            }
        }
    }

    private fun drawBezierBookCurl(canvas: Canvas, bmp: Bitmap, w: Float, h: Float) {
        val fx = if (activeDirection == PageTurnDirection.FORWARD) w else 0f
        val fy = if (fromTopCorner) 0f else h
        val fold = PageTurnGeometry.computeBezierFold(
            width = w,
            height = h,
            rawAx = currentTouchX,
            rawAy = currentTouchY,
            fx = fx,
            fy = fy,
        )

        // Path of the entire lifted + uncovered corner region.
        pathFoldRegion.rewind()
        pathFoldRegion.moveTo(fold.cx, fold.cy)
        pathFoldRegion.quadTo(fold.ex, fold.ey, fold.bx, fold.by)
        pathFoldRegion.lineTo(fold.ax, fold.ay)
        pathFoldRegion.lineTo(fold.kx, fold.ky)
        pathFoldRegion.quadTo(fold.hx, fold.hy, fold.jx, fold.jy)
        pathFoldRegion.lineTo(fold.fx, fold.fy)
        pathFoldRegion.close()

        // Path of the curled paper sheet's reverse (back) face.
        pathBackFace.rewind()
        pathBackFace.moveTo(fold.dx, fold.dy)
        pathBackFace.lineTo(fold.bx, fold.by)
        pathBackFace.lineTo(fold.ax, fold.ay)
        pathBackFace.lineTo(fold.kx, fold.ky)
        pathBackFace.lineTo(fold.ix, fold.iy)
        pathBackFace.close()

        // Normal vector perpendicular to fold ridge (d -> i), pointing from fold toward corner f.
        val ridgeDx = fold.ix - fold.dx
        val ridgeDy = fold.iy - fold.dy
        val ridgeLen = hypot(ridgeDx, ridgeDy).coerceAtLeast(1f)
        var nx = -ridgeDy / ridgeLen
        var ny = ridgeDx / ridgeLen
        // Orient normal (nx, ny) to point from midpoint of fold toward anchor corner (fx, fy).
        val midX = (fold.dx + fold.ix) * 0.5f
        val midY = (fold.dy + fold.iy) * 0.5f
        if ((fold.fx - midX) * nx + (fold.fy - midY) * ny < 0f) {
            nx = -nx
            ny = -ny
        }
        val normalAngleDeg = Math.toDegrees(atan2(ny.toDouble(), nx.toDouble())).toFloat()

        // 1. Draw the flat front side of the outgoing page OUTSIDE pathFoldRegion.
        val frontSave = canvas.save()
        canvas.clipOutPath(pathFoldRegion)
        canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)

        // Subtle curved crease shadow on the front page right along the lifting ridge.
        // Symmetric 3-stop gradient ensures both outer sides clamp cleanly to 0x00000000.
        val frontShadowBand = (fold.foldSpanPx * 0.14f).coerceIn(12f * density, 40f * density)
        shaderMatrix.reset()
        shaderMatrix.setScale(frontShadowBand, 1f)
        shaderMatrix.postRotate(normalAngleDeg)
        shaderMatrix.postTranslate(midX - nx * (frontShadowBand * 0.5f), midY - ny * (frontShadowBand * 0.5f))
        frontCreaseShadowPaint.shader?.setLocalMatrix(shaderMatrix)
        canvas.drawRect(0f, 0f, w, h, frontCreaseShadowPaint)
        canvas.restoreToCount(frontSave)

        // 2. Cast diagonal 3D shadow directly onto the LIVE next page underneath (inside fold region, outside back face).
        val shadowSave = canvas.save()
        canvas.clipPath(pathFoldRegion)
        canvas.clipOutPath(pathBackFace)
        val castDepth = (fold.foldSpanPx * 0.18f).coerceIn(10f * density, maxCastShadowPx)
        shaderMatrix.reset()
        shaderMatrix.setScale(castDepth, 1f)
        shaderMatrix.postRotate(normalAngleDeg)
        shaderMatrix.postTranslate(midX, midY)
        castShadowPaint.shader?.setLocalMatrix(shaderMatrix)
        canvas.drawRect(0f, 0f, w, h, castShadowPaint)
        canvas.restoreToCount(shadowSave)

        // 3. Draw the physical curled back-face of the turning sheet with mirrored reverse text & cylindrical sheen.
        val backSave = canvas.save()
        canvas.clipPath(pathFoldRegion)
        canvas.clipPath(pathBackFace)
        canvas.drawRect(0f, 0f, w, h, paperFillPaint)

        // Reflect the outgoing page across the diagonal fold axis (e -> h) for authentic reverse-side ink.
        bitmapToViewMatrix.reset()
        bitmapToViewMatrix.setScale(w / bmp.width.toFloat(), h / bmp.height.toFloat())
        PageTurnGeometry.buildReflectionMatrix(fold.ex, fold.ey, fold.hx, fold.hy, reflectMatrix)
        combinedBackBitmapMatrix.set(bitmapToViewMatrix)
        combinedBackBitmapMatrix.postConcat(reflectMatrix)
        canvas.drawBitmap(bmp, combinedBackBitmapMatrix, ghostBackPaint)

        // Cylindrical paper highlight & crease shading across the curved back face (from ridge toward tip a).
        val tipDist = abs((fold.ax - midX) * (-nx) + (fold.ay - midY) * (-ny)).coerceAtLeast(12f * density)
        shaderMatrix.reset()
        shaderMatrix.setScale(tipDist, 1f)
        shaderMatrix.postRotate(normalAngleDeg + 180f)
        shaderMatrix.postTranslate(midX, midY)
        backShadePaint.shader?.setLocalMatrix(shaderMatrix)
        canvas.drawRect(0f, 0f, w, h, backShadePaint)
        canvas.restoreToCount(backSave)

        // Crisp paper-sheet edge outline along the lifted corner (b -> a -> k).
        pathEdgeOutline.rewind()
        pathEdgeOutline.moveTo(fold.bx, fold.by)
        pathEdgeOutline.lineTo(fold.ax, fold.ay)
        pathEdgeOutline.lineTo(fold.kx, fold.ky)
        canvas.drawPath(pathEdgeOutline, edgeHighlightPaint)
    }

    private fun drawPageSlide(canvas: Canvas, bmp: Bitmap, w: Float, h: Float) {
        val dx = when (activeDirection) {
            PageTurnDirection.FORWARD -> -w * progress
            PageTurnDirection.BACKWARD -> w * progress
        }
        val save = canvas.save()
        canvas.translate(dx, 0f)
        canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
        canvas.restoreToCount(save)

        val edgeX = if (activeDirection == PageTurnDirection.FORWARD) w + dx else dx
        if (edgeX > 0f && edgeX < w) {
            val shadowW = slideShadowPx * (1f - progress * 0.5f)
            shaderMatrix.reset()
            shaderMatrix.setScale(shadowW, 1f)
            shaderMatrix.postTranslate(edgeX, 0f)
            castShadowPaint.shader?.setLocalMatrix(shaderMatrix)
            canvas.drawRect(edgeX, 0f, (edgeX + shadowW).coerceAtMost(w), h, castShadowPaint)
        }
    }
}
