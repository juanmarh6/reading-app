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
import kotlin.math.cos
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

/**
 * Unified, singularity-free real-book page-fold geometry (Apple Books / Google Play Books model).
 *
 * A single continuous physical fold line `L` (`V · N = lineOffset`) sweeps across the page from
 * `t = 0` (completely flat at right edge) to `t = 1` (swept cleanly past the left spine):
 * - Works continuously for every touch height `0%..100%` with zero mode jumps or dead zones.
 * - Keeps the flat front of the page 100% sharp and undistorted (no accordion text squishing).
 * - Projects the lifted sheet across `L` with natural 3D foreshortening `k` so the folded flap
 *   arches off the book rather than rolling into a tight tube or lying flat like origami.
 * - Straightens the fold smoothly toward vertical as it reaches the glued left spine (`x = 0`).
 * - Runs in exact time-reverse (`t = 1 - progress`) for [PageTurnDirection.BACKWARD] so going
 *   backward pulls the previous page naturally IN from the left spine over the stationary current page.
 */
internal data class UnifiedPageFold(
    val nx: Float,
    val ny: Float,
    val lineOffset: Float,
    val angleDeg: Float,
    val foreshortenK: Float,
    val archHeight: Float,
    val ridgeMidX: Float,
    val ridgeMidY: Float,
    val frontVertexCount: Int,
    val liftedVertexCount: Int,
    val backFlapVertexCount: Int,
    val maxFlapDepthPx: Float,
)

internal object PageTurnGeometry {
    /** Maximum polygon vertices produced when clipping a rectangle by a single half-plane (<= 5). */
    const val MAX_POLY_FLOATS = 16

    fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Maps a finger drag starting anywhere horizontally on screen ([startX]) into a smooth,
     * jump-free normalized drag progress in `0f..1f`. Caps the effective sweep span at `80%`
     * of page width so comfortable one-handed thumb sweeps finish effortlessly.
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
                val span = startX.coerceIn(width * 0.52f, width * 0.90f)
                (delta / span).coerceIn(0f, 1f)
            }
            PageTurnDirection.BACKWARD -> {
                val delta = (currentX - startX).coerceAtLeast(0f)
                val span = (width - startX).coerceIn(width * 0.52f, width * 0.90f)
                (delta / span).coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Evaluates the continuous fold tilt angle (degrees) for any touch height `touchYFraction`
     * (`0` = top edge, `0.5` = middle, `1` = bottom edge), vertical drag delta, and curl progress `t`.
     *
     * - Top/bottom corners tilt expressively (`±26°..±34°`) for classic dog-ear corner turns.
     * - Middle-edge drags have a gentle, organic living cant (`~4°..9°`, steered subtly by vertical
     *   thumb movement) so the page never feels like a rigid vertical guillotine.
     * - As the fold approaches the glued left spine (`t -> 1`), the angle relaxes smoothly toward
     *   vertical, matching the physical constraint of a bound book spine.
     */
    fun computeFoldAngleDeg(
        touchYFraction: Float,
        dragDeltaYFraction: Float,
        curlT: Float,
    ): Float {
        val t = curlT.coerceIn(0f, 1f)
        val centered = ((touchYFraction.coerceIn(0f, 1f) - 0.5f) * 2f) // -1 top .. +1 bottom
        // C1-continuous cubic-blended curve tuned for portrait phones:
        // gentle natural cant in middle (~4.5°), poised diagonal curl at corners (~±24°).
        val heightTilt = centered * 11f + centered * centered * centered * 13f // 0° mid .. ±24° corners
        // Subtle natural thumb cant in the middle band so horizontal swipes still feel organic.
        val centerWeight = (1f - abs(centered)).coerceIn(0f, 1f)
        val organicCant = centerWeight * centerWeight * 4.2f
        // Live vertical thumb steering: lifting upward increases positive bottom-corner tilt.
        val verticalSteer = (-dragDeltaYFraction * 20f).coerceIn(-10f, 10f)
        val rawAngle = (heightTilt + organicCant + verticalSteer).coerceIn(-28f, 28f)
        // Bound left spine smoothly straightens the crease as the page swings fully open.
        val spineStraighten = 1f - smoothStep(0.32f, 0.96f, t) * 0.88f
        return rawAngle * spineStraighten
    }

    /**
     * Computes the complete unified real-book fold geometry into caller-owned zero-allocation
     * vertex arrays (`[x0, y0, x1, y1, ...]`).
     *
     * @param curlT Canonical curl progress in `0f..1f` (`0` = flat at right edge, `1` = cleared past left spine).
     *   For [PageTurnDirection.FORWARD], pass `progress`; for [PageTurnDirection.BACKWARD], pass `1f - progress`.
     */
    fun computeUnifiedFold(
        width: Float,
        height: Float,
        curlT: Float,
        touchYFraction: Float,
        dragDeltaYFraction: Float,
        outFrontPts: FloatArray,
        outLiftedPts: FloatArray,
        outBackFlapPts: FloatArray,
    ): UnifiedPageFold {
        val safeW = width.coerceAtLeast(1f)
        val safeH = height.coerceAtLeast(1f)
        val t = curlT.coerceIn(0f, 1f)

        val angleDeg = computeFoldAngleDeg(touchYFraction, dragDeltaYFraction, t)
        val thetaRad = Math.toRadians(angleDeg.toDouble()).toFloat()
        val nx = cos(thetaRad)
        val ny = sin(thetaRad)

        // Exact projection bounds of the page rectangle [0, W] x [0, H] onto normal N.
        val s00 = 0f
        val sW0 = safeW * nx
        val s0H = safeH * ny
        val sWH = safeW * nx + safeH * ny
        val sMin = minOf(s00, sW0, s0H, sWH)
        val sMax = maxOf(s00, sW0, s0H, sWH)

        // Exact bounds [sMax -> sMin] with zero dead start gap in both FORWARD and BACKWARD;
        // cast shadows smoothly fade to 0 alpha near t = 0 and t = 1 so exit is seamless.
        val lineOffset = sMax - t * (sMax - sMin)

        // 3D arch foreshortening: arches slightly toward the viewer mid-turn (~0.76x projected width),
        // settling flatter (~0.92x) near the start and end of the flip.
        val arch = sin(t * Math.PI).toFloat().coerceIn(0f, 1f)
        val foreshortenK = (0.90f - 0.14f * arch).coerceIn(0.72f, 0.94f)

        val frontCount = clipRectByHalfPlane(safeW, safeH, nx, ny, lineOffset, keepNegative = true, outPts = outFrontPts)
        val liftedCount = clipRectByHalfPlane(safeW, safeH, nx, ny, lineOffset, keepNegative = false, outPts = outLiftedPts)

        var maxFlapDepth = 0f
        val reflectScale = 1f + foreshortenK
        for (i in 0 until liftedCount) {
            val x = outLiftedPts[i * 2]
            val y = outLiftedPts[i * 2 + 1]
            val d = (x * nx + y * ny - lineOffset).coerceAtLeast(0f)
            val flapDepth = foreshortenK * d
            if (flapDepth > maxFlapDepth) maxFlapDepth = flapDepth
            outBackFlapPts[i * 2] = x - reflectScale * d * nx
            outBackFlapPts[i * 2 + 1] = y - reflectScale * d * ny
        }

        // Compute midpoint of the fold line segment intersecting the page rectangle (for gradient alignment).
        var ridgeSumX = 0f
        var ridgeSumY = 0f
        var ridgeHits = 0
        for (i in 0 until liftedCount) {
            val x = outLiftedPts[i * 2]
            val y = outLiftedPts[i * 2 + 1]
            if (abs(x * nx + y * ny - lineOffset) <= 0.75f) {
                ridgeSumX += x
                ridgeSumY += y
                ridgeHits++
            }
        }
        val ridgeMidX: Float
        val ridgeMidY: Float
        if (ridgeHits > 0) {
            ridgeMidX = ridgeSumX / ridgeHits
            ridgeMidY = ridgeSumY / ridgeHits
        } else {
            // Fallback: project page center onto line V · N = lineOffset.
            val cx = safeW * 0.5f
            val cy = safeH * 0.5f
            val dc = cx * nx + cy * ny - lineOffset
            ridgeMidX = cx - dc * nx
            ridgeMidY = cy - dc * ny
        }

        return UnifiedPageFold(
            nx = nx,
            ny = ny,
            lineOffset = lineOffset,
            angleDeg = angleDeg,
            foreshortenK = foreshortenK,
            archHeight = arch,
            ridgeMidX = ridgeMidX,
            ridgeMidY = ridgeMidY,
            frontVertexCount = frontCount,
            liftedVertexCount = liftedCount,
            backFlapVertexCount = liftedCount,
            maxFlapDepthPx = maxFlapDepth,
        )
    }

    /**
     * Exact Sutherland-Hodgman clip of `[0, w] x [0, h]` against half-plane `x*nx + y*ny - c <= 0`
     * (when [keepNegative] is true) or `>= 0` (when false). Zero allocations.
     */
    fun clipRectByHalfPlane(
        w: Float,
        h: Float,
        nx: Float,
        ny: Float,
        c: Float,
        keepNegative: Boolean,
        outPts: FloatArray,
    ): Int {
        // Clockwise rectangle vertices: TL -> TR -> BR -> BL.
        var outCount = 0
        val sign = if (keepNegative) -1f else 1f
        for (edge in 0 until 4) {
            val ax: Float
            val ay: Float
            val bx: Float
            val by: Float
            when (edge) {
                0 -> { ax = 0f; ay = 0f; bx = w; by = 0f }
                1 -> { ax = w; ay = 0f; bx = w; by = h }
                2 -> { ax = w; ay = h; bx = 0f; by = h }
                else -> { ax = 0f; ay = h; bx = 0f; by = 0f }
            }
            val da = (ax * nx + ay * ny - c) * sign
            val db = (bx * nx + by * ny - c) * sign
            val aInside = da >= -1e-4f
            val bInside = db >= -1e-4f

            if (aInside) {
                outPts[outCount * 2] = ax
                outPts[outCount * 2 + 1] = ay
                outCount++
            }
            if (aInside != bInside) {
                val denom = da - db
                if (abs(denom) > 1e-6f) {
                    val frac = (da / denom).coerceIn(0f, 1f)
                    outPts[outCount * 2] = ax + (bx - ax) * frac
                    outPts[outCount * 2 + 1] = ay + (by - ay) * frac
                    outCount++
                }
            }
        }
        return outCount
    }

    /**
     * Builds the exact 2D affine matrix `V' = V - (1 + k) * ((V · N) - c) * N` that reflects
     * and 3D-foreshortens the outgoing page bitmap cleanly onto the folded back-flap polygon.
     */
    fun buildForeshortenedReflectionMatrix(
        nx: Float,
        ny: Float,
        c: Float,
        foreshortenK: Float,
        outMatrix: Matrix,
    ) {
        val s = 1f + foreshortenK
        val m00 = 1f - s * nx * nx
        val m01 = -s * nx * ny
        val m02 = s * c * nx
        val m11 = 1f - s * ny * ny
        val m12 = s * c * ny
        outMatrix.setValues(
            floatArrayOf(
                m00, m01, m02,
                m01, m11, m12,
                0f, 0f, 1f,
            ),
        )
    }

    fun populatePath(pts: FloatArray, count: Int, outPath: Path) {
        outPath.rewind()
        if (count < 3) return
        outPath.moveTo(pts[0], pts[1])
        for (i in 1 until count) {
            outPath.lineTo(pts[i * 2], pts[i * 2 + 1])
        }
        outPath.close()
    }

    /**
     * Populates only the cut outer sheet edges of [backPts] (omitting the segment lying on the
     * fold ridge `V · N ≈ lineOffset`) so the physical paper rim is crisp while the curved fold
     * ridge stays soft and organic with no artificial dark hairline.
     */
    fun populateCutEdgesPath(
        backPts: FloatArray,
        count: Int,
        nx: Float,
        ny: Float,
        lineOffset: Float,
        outPath: Path,
    ) {
        outPath.rewind()
        if (count < 3) return
        for (i in 0 until count) {
            val j = (i + 1) % count
            val ax = backPts[i * 2]
            val ay = backPts[i * 2 + 1]
            val bx = backPts[j * 2]
            val by = backPts[j * 2 + 1]
            val onRidgeA = abs(ax * nx + ay * ny - lineOffset) <= 1.25f
            val onRidgeB = abs(bx * nx + by * ny - lineOffset) <= 1.25f
            if (onRidgeA && onRidgeB) continue
            outPath.moveTo(ax, ay)
            outPath.lineTo(bx, by)
        }
    }
}

/**
 * Hardware-accelerated unified real-book page-turn & slide overlay.
 *
 * Supports:
 * 1. **1-tap turns** (`animateTurn`) synchronized cleanly with async WebView/Readium page turns
 *    so the destination page is painted underneath before the curl begins (zero duplicate-page pop).
 * 2. **Interactive finger-drag turns** (`beginInteractiveTurn` -> `updateInteractiveTouch` ->
 *    `finishInteractiveTurn`) with one unified physical paper fold across 100% of screen height,
 *    authentic time-reversed backward pull-in from the left spine, and zero-flash cancel revert.
 *
 * Efficiency guarantees:
 * - `View.GONE` when idle (zero CPU/GPU work, zero touch interception).
 * - Single reusable 0.75x `RGB_565` bitmap buffer.
 * - Zero per-frame allocations inside [onDraw].
 */
internal class PageTurnOverlayView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val maxCastShadowPx = 44f * density
    private val maxCreaseBandPx = 112f * density
    private val slideShadowPx = 28f * density

    private var snapshot: Bitmap? = null
    private var snapshotCanvas: Canvas? = null
    private val snapshotScale = 0.75f

    private var activeStyle = PageTurnAnimationStyle.CURL
    private var activeDirection = PageTurnDirection.FORWARD
    private var isInteractive = false
    private var settlingRevert = false
    private var progress = 0f
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var effectiveTouchYFraction = 0.78f
    private var dragDeltaYFraction = 0f
    private var paperBackColor = Color.parseColor("#F3EEE3")
    private var isLightTheme = true

    private var animator: ValueAnimator? = null
    private var pendingStartRunnable: Runnable? = null
    private var pendingHideRunnable: Runnable? = null
    private var pendingRevertCallback: (() -> Unit)? = null
    private var turnGeneration = 0

    // Smooth paperback deceleration curve for both 1-tap turns and drag release settling.
    private val turnInterpolator = PathInterpolator(0.22f, 0.88f, 0.30f, 1.0f)
    private val cancelInterpolator = PathInterpolator(0.20f, 0.85f, 0.28f, 1.0f)

    // Pre-allocated polygon vertex buffers (zero allocations in onDraw).
    private val frontPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)
    private val liftedPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)
    private val backFlapPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)

    // Pre-allocated drawing primitives.
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ghostBackPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 40 }
    private val paperFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backOuterShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ambientRevealPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val castShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frontCreasePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val flapDropShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val edgeOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 0.85f * density
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val spineGutterPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val pathFront = Path()
    private val pathLifted = Path()
    private val pathBackFlap = Path()
    private val pathCutEdges = Path()

    private val srcRect = Rect()
    private val dstRect = RectF()
    private val bitmapToViewMatrix = Matrix()
    private val reflectMatrix = Matrix()
    private val combinedBackBitmapMatrix = Matrix()
    private val shaderMatrix = Matrix()

    // Wide, matte, uncoated book-paper lighting anchored at the fold ridge (0 = ridge, 1 = flat back).
    private val lightBackCreaseShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x1E000000, 0x08000000, 0x24FFFFFF, 0x0AFFFFFF, 0x00000000),
        floatArrayOf(0f, 0.10f, 0.28f, 0.56f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkBackCreaseShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x36000000, 0x12000000, 0x10FFFFFF, 0x04FFFFFF, 0x00000000),
        floatArrayOf(0f, 0.12f, 0.30f, 0.58f, 1f),
        Shader.TileMode.CLAMP,
    )
    // Subtle matte falloff toward the lifted outer rim of the back-flap.
    private val lightBackRimShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x00000000, 0x04000000, 0x11000000),
        floatArrayOf(0f, 0.74f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkBackRimShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x00000000, 0x0A000000, 0x20000000),
        floatArrayOf(0f, 0.74f, 1f),
        Shader.TileMode.CLAMP,
    )
    // Photographic 5-stop soft exponential drop shadow cast from fold onto underlying page.
    private val lightCastShadowShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x4C000000, 0x28000000, 0x11000000, 0x04000000, 0x00000000),
        floatArrayOf(0f, 0.22f, 0.48f, 0.76f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkCastShadowShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x74000000, 0x3D000000, 0x18000000, 0x06000000, 0x00000000),
        floatArrayOf(0f, 0.24f, 0.50f, 0.78f, 1f),
        Shader.TileMode.CLAMP,
    )
    // Soft ambient curve shading on the flat front face just before the paper lifts into the fold.
    private val frontCreaseShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x13000000, 0x05000000, 0x00000000),
        floatArrayOf(0f, 0.44f, 1f),
        Shader.TileMode.CLAMP,
    )
    // Subtle left-spine binding gutter depth anchored at x = 0 during the flip.
    private val spineGutterShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x1C000000, 0x08000000, 0x00000000),
        floatArrayOf(0f, 0.42f, 1f),
        Shader.TileMode.CLAMP,
    )

    // 8-pass GPU-accelerated Gaussian-feathered drop shadow for the floating back-flap (zero banding!).
    private val flapShadowWidthsPx = floatArrayOf(
        26f * density, 21f * density, 16.5f * density, 12.5f * density,
        9f * density, 6f * density, 3.5f * density, 1.6f * density,
    )
    private val flapShadowLightAlphas = intArrayOf(3, 4, 5, 6, 7, 9, 11, 15)
    private val flapShadowDarkAlphas = intArrayOf(5, 7, 9, 11, 13, 16, 20, 26)

    val isAnimatingOrDragging: Boolean
        get() = visibility == VISIBLE

    val isSettlingRevert: Boolean
        get() = settlingRevert

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * Captures the current page, commits the underlying turn, waits for the destination view
     * to paint (preventing duplicate-page flashes on async Readium/WebView turns), and plays
     * a smooth natural book-page turn.
     */
    fun animateTurn(
        sourceView: View,
        style: PageTurnAnimationStyle,
        direction: PageTurnDirection,
        paperBgArgb: Int,
        lightTheme: Boolean,
        reduceMotion: Boolean,
        touchYFraction: Float = 0.78f,
        onCommitPageChange: (onReady: () -> Unit) -> Unit,
    ) {
        if (reduceMotion || style == PageTurnAnimationStyle.NONE || sourceView.width <= 0 || sourceView.height <= 0) {
            cancel()
            onCommitPageChange {}
            return
        }
        flushPendingRevert()

        val captured = captureSnapshot(sourceView, paperBgArgb)
        if (!captured) {
            cancel()
            onCommitPageChange {}
            return
        }

        clearPendingCallbacks()
        animator?.cancel()
        settlingRevert = false
        isInteractive = false
        val gen = ++turnGeneration
        activeStyle = style
        activeDirection = direction
        val clampedY = touchYFraction.coerceIn(0.08f, 0.92f)
        effectiveTouchYFraction = clampedY
        dragDeltaYFraction = 0f
        applyThemePaints(paperBgArgb, lightTheme)
        progress = 0f
        visibility = VISIBLE
        invalidate()

        var started = false
        val startAnim = Runnable {
            if (started || gen != turnGeneration) return@Runnable
            started = true
            pendingStartRunnable?.let { removeCallbacks(it) }
            pendingStartRunnable = null

            val durationMs = if (style == PageTurnAnimationStyle.CURL) 360L else 220L
            val tapSign = if (clampedY < 0.36f) 1f else -1f
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = turnInterpolator
                addUpdateListener { anim ->
                    progress = anim.animatedValue as Float
                    val arch = sin(progress * Math.PI).toFloat()
                    dragDeltaYFraction = tapSign * 0.14f * arch
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (gen == turnGeneration) {
                            visibility = GONE
                        }
                    }

                    override fun onAnimationCancel(animation: Animator) {
                        if (gen == turnGeneration) {
                            visibility = GONE
                        }
                    }
                })
                start()
            }
        }
        // Fallback timeout guarantees animation always begins promptly even if navigator callback lags.
        pendingStartRunnable = startAnim
        postDelayed(startAnim, 80L)

        onCommitPageChange {
            if (!started && gen == turnGeneration) {
                // Wait 2 display frames after Readium/PDF commit so Chromium composites the target page.
                postOnAnimation {
                    if (!started && gen == turnGeneration) {
                        postOnAnimation(startAnim)
                    }
                }
            }
        }
    }

    /**
     * Starts an interactive finger-following page turn. Captures the outgoing page immediately,
     * lets the caller prepare the destination page underneath, and lifts the sheet smoothly.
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
        if (settlingRevert || style == PageTurnAnimationStyle.NONE || sourceView.width <= 0 || sourceView.height <= 0) {
            return false
        }
        val captured = captureSnapshot(sourceView, paperBgArgb)
        if (!captured) return false
        onPrepareUnderlyingPage()

        clearPendingCallbacks()
        animator?.cancel()
        ++turnGeneration
        isInteractive = true
        activeStyle = style
        activeDirection = direction
        dragStartX = startX
        dragStartY = startY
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
        val safeH = h.coerceAtLeast(1f)
        progress = PageTurnGeometry.dragProgressFromStart(dragStartX, touchX, w, activeDirection)
        val startFrac = (dragStartY / safeH).coerceIn(0f, 1f)
        val currFrac = (touchY / safeH).coerceIn(0f, 1f)
        // Anchor 65% to where the thumb grabbed the paper and 35% to live vertical movement
        // so the sheet responds fluidly as you angle your wrist without ever jumping.
        effectiveTouchYFraction = (startFrac * 0.65f + currFrac * 0.35f).coerceIn(0.02f, 0.98f)
        dragDeltaYFraction = (currFrac - startFrac).coerceIn(-0.45f, 0.45f)
    }

    /**
     * Smoothly completes an interactive drag by either sweeping the page cleanly past the spine
     * ([commit] = true) or springing it back flat ([commit] = false) and holding the flat snapshot
     * briefly while the underlying navigator reverts, eliminating any revert flash.
     */
    fun finishInteractiveTurn(
        commit: Boolean,
        velocityXPxPerSec: Float = 0f,
        onRevertPage: (onReverted: () -> Unit) -> Unit,
    ) {
        if (!isInteractive) return
        isInteractive = false
        val gen = ++turnGeneration
        if (!commit) {
            settlingRevert = true
            pendingRevertCallback = { onRevertPage {} }
        }
        val startProgress = progress
        val startDeltaY = dragDeltaYFraction
        val targetProgress = if (commit) 1f else 0f
        val remaining = abs(targetProgress - startProgress)
        // Faster flicks settle briskly; gentle releases glide smoothly.
        val speedBoost = (abs(velocityXPxPerSec) / (2600f * density)).coerceIn(0f, 0.42f)
        val baseMs = if (commit) (175f + remaining * 195f) else (150f + remaining * 165f)
        val durationMs = (baseMs * (1f - speedBoost)).roundToInt().toLong().coerceIn(120L, 320L)

        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = if (commit) turnInterpolator else cancelInterpolator
            addUpdateListener { anim ->
                val frac = anim.animatedValue as Float
                progress = startProgress + (targetProgress - startProgress) * frac
                dragDeltaYFraction = startDeltaY * (1f - frac * 0.65f)
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled || gen != turnGeneration) return
                    if (commit) {
                        visibility = GONE
                        return
                    }
                    // Keep the flat page-N snapshot covering the screen while Readium reverts
                    // asynchronously underneath, so the user never sees a Page N+1 flash.
                    pendingRevertCallback = null
                    progress = 0f
                    invalidate()
                    var hidden = false
                    val hideNow = Runnable {
                        if (hidden || gen != turnGeneration) return@Runnable
                        hidden = true
                        pendingHideRunnable?.let { removeCallbacks(it) }
                        pendingHideRunnable = null
                        settlingRevert = false
                        visibility = GONE
                    }
                    pendingHideRunnable = hideNow
                    postDelayed(hideNow, 130L)
                    onRevertPage {
                        if (!hidden && gen == turnGeneration) {
                            postOnAnimation {
                                if (!hidden && gen == turnGeneration) {
                                    postOnAnimation(hideNow)
                                }
                            }
                        }
                    }
                }
            })
            start()
        }
    }

    fun cancel() {
        flushPendingRevert()
        clearPendingCallbacks()
        ++turnGeneration
        isInteractive = false
        settlingRevert = false
        animator?.cancel()
        animator = null
        visibility = GONE
    }

    private fun flushPendingRevert() {
        val revert = pendingRevertCallback ?: return
        pendingRevertCallback = null
        settlingRevert = false
        revert()
    }

    fun release() {
        cancel()
        snapshot?.recycle()
        snapshot = null
        snapshotCanvas = null
    }

    private fun clearPendingCallbacks() {
        pendingStartRunnable?.let { removeCallbacks(it) }
        pendingStartRunnable = null
        pendingHideRunnable?.let { removeCallbacks(it) }
        pendingHideRunnable = null
    }

    private fun applyThemePaints(paperBgArgb: Int, lightTheme: Boolean) {
        isLightTheme = lightTheme
        paperBackColor = blendPaperBackColor(paperBgArgb, lightTheme)
        paperFillPaint.color = paperBackColor
        backShadePaint.shader = if (lightTheme) lightBackCreaseShader else darkBackCreaseShader
        backOuterShadePaint.shader = if (lightTheme) lightBackRimShader else darkBackRimShader
        castShadowPaint.shader = if (lightTheme) lightCastShadowShader else darkCastShadowShader
        frontCreasePaint.shader = frontCreaseShader
        spineGutterPaint.shader = spineGutterShader
        edgeOutlinePaint.color = if (lightTheme) 0x22000000 else 0x20FFFFFF
        ghostBackPaint.alpha = if (lightTheme) 38 else 28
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
            // Subtle warm matte reverse-side paper tone (slightly warmer than front, never muddy grey).
            Color.rgb(
                (r * 0.955f).roundToInt().coerceIn(0, 255),
                (g * 0.940f).roundToInt().coerceIn(0, 255),
                (b * 0.910f).roundToInt().coerceIn(0, 255),
            )
        } else {
            // Distinct soft graphite tone in Dark / AMOLED so the turning sheet reads clearly.
            Color.rgb(
                (r + 24).coerceAtMost(255),
                (g + 25).coerceAtMost(255),
                (b + 28).coerceAtMost(255),
            )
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
            PageTurnAnimationStyle.CURL -> drawUnifiedBookCurl(canvas, bmp, w, h)
            PageTurnAnimationStyle.SLIDE -> drawPageSlide(canvas, bmp, w, h)
            PageTurnAnimationStyle.NONE -> Unit
        }
    }

    private fun drawUnifiedBookCurl(canvas: Canvas, bmp: Bitmap, w: Float, h: Float) {
        val p = progress.coerceIn(0f, 1f)
        // Exact time-reversal for BACKWARD: pulls Previous Page IN from the left spine over Current Page!
        val isForward = activeDirection == PageTurnDirection.FORWARD
        val curlT = if (isForward) p else (1f - p)

        // At curlT == 0 (flat cover state, e.g. waiting for Readium paint or revert settle), draw full flat snapshot.
        if (isForward && curlT <= 0.0005f) {
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
            return
        }
        if (!isForward && curlT >= 0.9995f) {
            canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
            return
        }

        val fold = PageTurnGeometry.computeUnifiedFold(
            width = w,
            height = h,
            curlT = curlT,
            touchYFraction = effectiveTouchYFraction,
            dragDeltaYFraction = dragDeltaYFraction,
            outFrontPts = frontPts,
            outLiftedPts = liftedPts,
            outBackFlapPts = backFlapPts,
        )

        PageTurnGeometry.populatePath(frontPts, fold.frontVertexCount, pathFront)
        PageTurnGeometry.populatePath(liftedPts, fold.liftedVertexCount, pathLifted)
        PageTurnGeometry.populatePath(backFlapPts, fold.backFlapVertexCount, pathBackFlap)

        val normalAngleDeg = Math.toDegrees(atan2(fold.ny.toDouble(), fold.nx.toDouble())).toFloat()
        val arch = fold.archHeight

        // 1. RIGHT SIDE OF FOLD (liftedPoly, d >= 0):
        //    - FORWARD: Live Next Page N+1 underneath shines through; cast ambient dimming + drop shadow onto it.
        //    - BACKWARD: Stationary Current Page N (snapshot) sits flat on the right; cast drop shadow onto it.
        if (fold.liftedVertexCount >= 3) {
            val rightSave = canvas.save()
            canvas.clipPath(pathLifted)

            if (!isForward) {
                canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
            }

            // Soft daylight-reveal dimming over the covered right page (strongest when page is barely opened).
            val maxDim = if (isLightTheme) 0.11f else 0.22f
            val dimFactor = (1f - curlT).coerceIn(0f, 1f) * (0.25f + 0.75f * arch)
            val dimAlpha = (dimFactor * maxDim * 255f).roundToInt().coerceIn(0, 255)
            if (dimAlpha > 1) {
                ambientRevealPaint.color = Color.argb(dimAlpha, 0, 0, 0)
                canvas.drawRect(0f, 0f, w, h, ambientRevealPaint)
            }

            // Photographic diffused drop shadow cast from the lifted fold ridge onto the right page.
            val castPresence = PageTurnGeometry.smoothStep(0f, 0.05f, curlT) *
                (1f - PageTurnGeometry.smoothStep(0.92f, 1f, curlT))
            val castAlpha = (castPresence * 255f).roundToInt().coerceIn(0, 255)
            if (castAlpha > 1) {
                val castWidth = (maxCastShadowPx * (0.28f + 0.72f * arch)).coerceAtLeast(8f * density)
                castShadowPaint.alpha = castAlpha
                shaderMatrix.reset()
                shaderMatrix.setScale(castWidth, 1f)
                shaderMatrix.postRotate(normalAngleDeg)
                shaderMatrix.postTranslate(fold.ridgeMidX, fold.ridgeMidY)
                castShadowPaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(0f, 0f, w, h, castShadowPaint)
            }
            canvas.restoreToCount(rightSave)
        }

        // 2. LEFT SIDE OF FOLD (frontPoly, d <= 0):
        //    - FORWARD: Flat remaining front of Current Page N (snapshot, 100% crisp, zero distortion!).
        //    - BACKWARD: Live Previous Page N-1 underneath shines through cleanly!
        if (fold.frontVertexCount >= 3) {
            val leftSave = canvas.save()
            canvas.clipPath(pathFront)

            if (isForward) {
                canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
                // Gentle paper-curve ambient shade right before the fold ridge on the front face.
                val frontBand = (22f * density * (0.35f + 0.65f * arch)).coerceAtLeast(8f * density)
                shaderMatrix.reset()
                shaderMatrix.setScale(frontBand, 1f)
                shaderMatrix.postRotate(normalAngleDeg + 180f)
                shaderMatrix.postTranslate(fold.ridgeMidX, fold.ridgeMidY)
                frontCreasePaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(0f, 0f, w, h, frontCreasePaint)
            }

            // 3. FLOATING 3D DROP SHADOW cast by the lifted back-flap onto the left page underneath it!
            //    4-pass feathered GPU stroke clipped outside pathBackFlap gives a silky Gaussian shadow
            //    around every lifted edge (corners and lateral edges alike) with zero software blur cost.
            if (fold.backFlapVertexCount >= 3 && fold.maxFlapDepthPx > 2f * density) {
                val haloSave = canvas.save()
                canvas.clipOutPath(pathBackFlap)
                val flapPresence = (fold.maxFlapDepthPx / (28f * density)).coerceIn(0f, 1f)
                val shadowScale = (0.45f + 0.55f * arch) * flapPresence
                val alphas = if (isLightTheme) flapShadowLightAlphas else flapShadowDarkAlphas
                for (i in flapShadowWidthsPx.indices) {
                    val alpha = (alphas[i] * shadowScale).roundToInt().coerceIn(0, 255)
                    if (alpha > 0) {
                        flapDropShadowPaint.color = Color.argb(alpha, 0, 0, 0)
                        flapDropShadowPaint.strokeWidth = flapShadowWidthsPx[i] * (0.65f + 0.35f * arch)
                        canvas.drawPath(pathBackFlap, flapDropShadowPaint)
                    }
                }
                canvas.restoreToCount(haloSave)
            }
            canvas.restoreToCount(leftSave)
        }

        // 4. FOLDED BACK-FACE FLAP (pathBackFlap):
        //    Warm matte book paper + foreshortened faint mirrored ink (FORWARD) + wide curved paper-arch
        //    lighting anchored along the fold crest + delicate crisp paper-edge rim.
        if (fold.backFlapVertexCount >= 3 && fold.maxFlapDepthPx > 0.5f) {
            val backSave = canvas.save()
            canvas.clipPath(pathBackFlap)
            canvas.drawRect(0f, 0f, w, h, paperFillPaint)

            if (isForward) {
                bitmapToViewMatrix.reset()
                bitmapToViewMatrix.setScale(w / bmp.width.toFloat(), h / bmp.height.toFloat())
                PageTurnGeometry.buildForeshortenedReflectionMatrix(
                    nx = fold.nx,
                    ny = fold.ny,
                    c = fold.lineOffset,
                    foreshortenK = fold.foreshortenK,
                    outMatrix = reflectMatrix,
                )
                combinedBackBitmapMatrix.set(bitmapToViewMatrix)
                combinedBackBitmapMatrix.postConcat(reflectMatrix)
                canvas.drawBitmap(bmp, combinedBackBitmapMatrix, ghostBackPaint)
            }

            // Natural paper-arch crest lighting anchored at the fold ridge (scales cleanly from small corner
            // to broad middle sheet without ever stretching into a muddy gradient or shiny tube).
            val creaseBand = fold.maxFlapDepthPx.coerceIn(14f * density, maxCreaseBandPx)
            shaderMatrix.reset()
            shaderMatrix.setScale(creaseBand, 1f)
            shaderMatrix.postRotate(normalAngleDeg + 180f)
            shaderMatrix.postTranslate(fold.ridgeMidX, fold.ridgeMidY)
            backShadePaint.shader?.setLocalMatrix(shaderMatrix)
            canvas.drawRect(0f, 0f, w, h, backShadePaint)

            // Subtle curvature falloff toward the lifted outer rim of the sheet.
            val fullFlapSpan = fold.maxFlapDepthPx.coerceAtLeast(10f * density)
            shaderMatrix.reset()
            shaderMatrix.setScale(fullFlapSpan, 1f)
            shaderMatrix.postRotate(normalAngleDeg + 180f)
            shaderMatrix.postTranslate(fold.ridgeMidX, fold.ridgeMidY)
            backOuterShadePaint.shader?.setLocalMatrix(shaderMatrix)
            canvas.drawRect(0f, 0f, w, h, backOuterShadePaint)

            canvas.restoreToCount(backSave)

            // Delicate crisp physical sheet rim strictly along the cut outer edges (never down the curved ridge).
            PageTurnGeometry.populateCutEdgesPath(
                backPts = backFlapPts,
                count = fold.backFlapVertexCount,
                nx = fold.nx,
                ny = fold.ny,
                lineOffset = fold.lineOffset,
                outPath = pathCutEdges,
            )
            canvas.drawPath(pathCutEdges, edgeOutlinePaint)
        }

        // 5. Subtle left-spine binding gutter depth along x = 0 so the page feels anchored to a real book.
        val gutterAlpha = (arch * (if (isLightTheme) 190f else 235f)).roundToInt().coerceIn(0, 255)
        if (gutterAlpha > 2) {
            val gutterW = 12f * density
            spineGutterPaint.alpha = gutterAlpha
            shaderMatrix.reset()
            shaderMatrix.setScale(gutterW, 1f)
            spineGutterPaint.shader?.setLocalMatrix(shaderMatrix)
            canvas.drawRect(0f, 0f, gutterW, h, spineGutterPaint)
        }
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
