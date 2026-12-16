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

    fun anchorModeForY(startY: Float, height: Float): PageCurlAnchorMode {
        if (height <= 0f) return PageCurlAnchorMode.BOTTOM_CORNER
        val fraction = (startY / height).coerceIn(0f, 1f)
        return when {
            fraction < 0.33f -> PageCurlAnchorMode.TOP_CORNER
            fraction > 0.67f -> PageCurlAnchorMode.BOTTOM_CORNER
            else -> PageCurlAnchorMode.MIDDLE_EDGE
        }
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
        // Keep the lifted corner inside the physical paper-lift cone so mid-height drags stay smooth.
        val dxTotal = abs(fx - ax)
        val maxDy = minOf(safeH * 0.44f, dxTotal * 0.72f + 24f)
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
    private val maxMiddleCurlPx = 54f * density
    private val maxMiddleShadowPx = 34f * density
    private val maxMiddleBowPx = 38f * density
    private val maxMiddleLeanPx = 32f * density
    private val slideShadowPx = 28f * density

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
    private val gentleGhostBackPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 34 }
    private val paperFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gentleBackShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val castShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frontCreaseShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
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
    // Soft matte paper shading for middle-edge drags (gentle lifted lip instead of a rolled tube).
    private val lightGentleLiftShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x1E000000, 0x05000000, 0x18FFFFFF, 0x06000000, 0x12000000),
        floatArrayOf(0f, 0.24f, 0.56f, 0.84f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkGentleLiftShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x42000000, 0x12000000, 0x18FFFFFF, 0x10000000, 0x2C000000),
        floatArrayOf(0f, 0.24f, 0.56f, 0.84f, 1f),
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
        currentTouchX = when (activeDirection) {
            PageTurnDirection.FORWARD -> w - dragNorm * (w * 1.45f)
            PageTurnDirection.BACKWARD -> dragNorm * (w * 1.45f)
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
        gentleBackShadePaint.shader = if (lightTheme) lightGentleLiftShader else darkGentleLiftShader
        castShadowPaint.shader = if (lightTheme) lightCastShadowShader else darkCastShadowShader
        frontCreaseShadowPaint.shader = frontCreaseShader
        edgeHighlightPaint.color = if (lightTheme) 0x36000000 else 0x34FFFFFF
        ghostBackPaint.alpha = if (lightTheme) 56 else 48
        gentleGhostBackPaint.alpha = if (lightTheme) 34 else 28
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
     * Natural, gracefully curved paperback turn when dragging from the middle vertical band.
     * Curves forward around the thumb's vertical position with a subtle diagonal lean and a
     * tapered matte paper lip — never a straight vertical bar and never a heavy rolled tube.
     */
    private fun drawMiddleEdgeCurl(canvas: Canvas, bmp: Bitmap, w: Float, h: Float) {
        val p = progress.coerceIn(0f, 1f)
        val foldX = when (activeDirection) {
            PageTurnDirection.FORWARD -> w * (1f - p)
            PageTurnDirection.BACKWARD -> w * p
        }
        val arch = sin(p * Math.PI).toFloat().coerceIn(0f, 1f)
        val lipCenterW = minOf(w * 0.105f, maxMiddleCurlPx) * arch
        val lipEdgeW = lipCenterW * 0.56f
        val shadowW = minOf(w * 0.09f, maxMiddleShadowPx) * arch
        val bowPx = minOf(w * 0.10f, maxMiddleBowPx) * arch

        // Subtle natural diagonal lean based on whether the thumb is slightly above or below center.
        val thumbY = currentRawTouchY.coerceIn(h * 0.18f, h * 0.82f)
        val verticalBias = ((thumbY - h * 0.5f) / (h * 0.35f)).coerceIn(-1f, 1f)
        val bowDir = if (activeDirection == PageTurnDirection.FORWARD) -1f else 1f
        val leanPx = verticalBias * maxMiddleLeanPx * arch

        // Top and bottom endpoints of the curved fold line (leaning smoothly toward the active side).
        val topFoldX = foldX - bowDir * leanPx
        val bottomFoldX = foldX + bowDir * leanPx
        val controlX = foldX + bowDir * bowPx

        // Curved front-page clip path (text stays 100% straight and readable).
        pathFoldRegion.rewind()
        if (activeDirection == PageTurnDirection.FORWARD) {
            pathFoldRegion.moveTo(-w * 0.25f, 0f)
            pathFoldRegion.lineTo(topFoldX, 0f)
            pathFoldRegion.quadTo(controlX, thumbY, bottomFoldX, h)
            pathFoldRegion.lineTo(-w * 0.25f, h)
            pathFoldRegion.close()
        } else {
            pathFoldRegion.moveTo(w * 1.25f, 0f)
            pathFoldRegion.lineTo(topFoldX, 0f)
            pathFoldRegion.quadTo(controlX, thumbY, bottomFoldX, h)
            pathFoldRegion.lineTo(w * 1.25f, h)
            pathFoldRegion.close()
        }

        val edgeStillVisible = (activeDirection == PageTurnDirection.FORWARD && maxOf(topFoldX, bottomFoldX, controlX) > 0.5f) ||
            (activeDirection == PageTurnDirection.BACKWARD && minOf(topFoldX, bottomFoldX, controlX) < w - 0.5f)

        // 1. Outgoing flat page clipped cleanly to the curved fold arc.
        if (edgeStillVisible) {
            val frontSave = canvas.save()
            canvas.clipPath(pathFoldRegion)
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
            if (lipCenterW > 1f) {
                val creaseW = (lipCenterW * 0.42f).coerceIn(6f * density, 20f * density)
                val creaseCenter = (topFoldX + controlX * 2f + bottomFoldX) * 0.25f
                shaderMatrix.reset()
                shaderMatrix.setScale(creaseW, 1f)
                shaderMatrix.postTranslate(creaseCenter - creaseW * 0.5f, 0f)
                frontCreaseShadowPaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(0f, 0f, w, h, frontCreaseShadowPaint)
            }
            canvas.restoreToCount(frontSave)
        }

        // 2. Curved drop shadow cast directly onto the live next/previous page underneath.
        if (shadowW > 0.5f && edgeStillVisible) {
            val shadowSave = canvas.save()
            canvas.clipOutPath(pathFoldRegion)
            val shadowOriginX = (topFoldX + controlX * 2f + bottomFoldX) * 0.25f
            val leanAngleDeg = Math.toDegrees(atan2((bottomFoldX - topFoldX).toDouble(), h.toDouble())).toFloat()
            shaderMatrix.reset()
            shaderMatrix.setScale(shadowW, 1f)
            if (activeDirection == PageTurnDirection.FORWARD) {
                shaderMatrix.postRotate(-leanAngleDeg)
            } else {
                shaderMatrix.postRotate(180f - leanAngleDeg)
            }
            shaderMatrix.postTranslate(shadowOriginX, thumbY)
            castShadowPaint.shader?.setLocalMatrix(shaderMatrix)
            canvas.drawRect(0f, 0f, w, h, castShadowPaint)
            canvas.restoreToCount(shadowSave)
        }

        // 3. Tapered matte turned paper lip: widest right under the thumb, narrower at top/bottom.
        if (lipCenterW > 0.5f && edgeStillVisible) {
            val topInnerX = topFoldX + bowDir * lipEdgeW
            val bottomInnerX = bottomFoldX + bowDir * lipEdgeW
            val controlInnerX = controlX + bowDir * lipCenterW

            pathBackFace.rewind()
            pathBackFace.moveTo(topFoldX, 0f)
            pathBackFace.quadTo(controlX, thumbY, bottomFoldX, h)
            pathBackFace.lineTo(bottomInnerX, h)
            pathBackFace.quadTo(controlInnerX, thumbY, topInnerX, 0f)
            pathBackFace.close()

            val backSave = canvas.save()
            canvas.clipPath(pathBackFace)
            canvas.drawRect(0f, 0f, w, h, paperFillPaint)

            // Subtle mirrored reverse-side text aligned to the curved fold.
            val reflectAxisX = (topFoldX + controlX * 2f + bottomFoldX) * 0.25f
            bitmapToViewMatrix.reset()
            bitmapToViewMatrix.setScale(-w / bmp.width.toFloat(), h / bmp.height.toFloat())
            bitmapToViewMatrix.postTranslate(reflectAxisX * 2f, 0f)
            canvas.drawBitmap(bmp, bitmapToViewMatrix, gentleGhostBackPaint)

            // Soft matte paper shading following the tapered lip.
            val leanAngleDeg = Math.toDegrees(atan2((bottomFoldX - topFoldX).toDouble(), h.toDouble())).toFloat()
            shaderMatrix.reset()
            shaderMatrix.setScale(lipCenterW.coerceAtLeast(1f), 1f)
            if (activeDirection == PageTurnDirection.FORWARD) {
                shaderMatrix.postRotate(180f - leanAngleDeg)
            } else {
                shaderMatrix.postRotate(-leanAngleDeg)
            }
            shaderMatrix.postTranslate(reflectAxisX, thumbY)
            gentleBackShadePaint.shader?.setLocalMatrix(shaderMatrix)
            canvas.drawRect(0f, 0f, w, h, gentleBackShadePaint)
            canvas.restoreToCount(backSave)

            // Delicate curved edge outline along the lifted sheet border.
            pathEdgeOutline.rewind()
            pathEdgeOutline.moveTo(topInnerX, 0f)
            pathEdgeOutline.quadTo(controlInnerX, thumbY, bottomInnerX, h)
            canvas.drawPath(pathEdgeOutline, edgeHighlightPaint)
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
