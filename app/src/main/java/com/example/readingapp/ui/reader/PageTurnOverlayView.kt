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
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.PI
import kotlin.math.min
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

internal data class PageTurnCurlMetrics(
    val foldX: Float,
    val curlWidth: Float,
    val shadowWidth: Float,
)

internal object PageTurnGeometry {
    fun computeCurlMetrics(
        width: Float,
        progress: Float,
        direction: PageTurnDirection,
        maxCurlPx: Float,
        maxShadowPx: Float,
    ): PageTurnCurlMetrics {
        if (width <= 0f) return PageTurnCurlMetrics(0f, 0f, 0f)
        val p = progress.coerceIn(0f, 1f)
        val foldX = when (direction) {
            PageTurnDirection.FORWARD -> width * (1f - p)
            PageTurnDirection.BACKWARD -> width * p
        }
        val arch = sin(p * PI).toFloat().coerceIn(0f, 1f)
        val curlWidth = min(width * 0.17f, maxCurlPx) * arch
        val shadowWidth = min(width * 0.13f, maxShadowPx) * arch
        return PageTurnCurlMetrics(foldX = foldX, curlWidth = curlWidth, shadowWidth = shadowWidth)
    }
}

/**
 * Lightweight, hardware-friendly overlay that renders realistic paper-curl or slide page-turn
 * transitions on top of the active EPUB or PDF container.
 *
 * Design goals:
 * - View.GONE with zero CPU/GPU cost and zero touch interception when idle.
 * - Single reusable 0.75x RGB_565 snapshot bitmap (~50% lower RAM and faster GPU upload).
 * - Pre-allocated paints, rectangles, matrices, and unit-width gradient shaders for zero
 *   per-frame allocations inside [onDraw].
 */
internal class PageTurnOverlayView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val maxCurlPx = 104f * density
    private val maxShadowPx = 72f * density
    private val slideShadowPx = 28f * density

    private var snapshot: Bitmap? = null
    private var snapshotCanvas: Canvas? = null
    private val snapshotScale = 0.75f

    private var activeStyle = PageTurnAnimationStyle.CURL
    private var activeDirection = PageTurnDirection.FORWARD
    private var progress = 0f
    private var paperBackColor = Color.parseColor("#F5EFE2")
    private var isLightTheme = true

    private var animator: ValueAnimator? = null
    private val interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    // Pre-allocated drawing primitives (zero allocation in onDraw).
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val ghostBackPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 52 }
    private val paperFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val curlShadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val castShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val creaseLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f * density }

    private val srcRect = Rect()
    private val dstRect = RectF()
    private val mirrorMatrix = Matrix()
    private val shaderMatrix = Matrix()

    // Unit-width [0..1] shaders transformed per frame via Shader.setLocalMatrix.
    private val lightCurlShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x38000000, 0x08000000, 0x26FFFFFF, 0x10000000, 0x42000000),
        floatArrayOf(0f, 0.22f, 0.56f, 0.84f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkCurlShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x66000000, 0x18000000, 0x24FFFFFF, 0x22000000, 0x72000000),
        floatArrayOf(0f, 0.24f, 0.58f, 0.85f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val lightCastShadowShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x52000000, 0x22000000, 0x00000000),
        floatArrayOf(0f, 0.35f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val darkCastShadowShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0x75000000, 0x30000000, 0x00000000),
        floatArrayOf(0f, 0.35f, 1f),
        Shader.TileMode.CLAMP,
    )

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * Captures the currently displayed page from [sourceView], commits the real page turn via
     * [onCommitPageChange], and animates the turning sheet over the newly revealed page.
     */
    fun animateTurn(
        sourceView: View,
        style: PageTurnAnimationStyle,
        direction: PageTurnDirection,
        paperBgArgb: Int,
        lightTheme: Boolean,
        reduceMotion: Boolean,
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
        activeStyle = style
        activeDirection = direction
        isLightTheme = lightTheme
        paperBackColor = blendPaperBackColor(paperBgArgb, lightTheme)
        paperFillPaint.color = paperBackColor
        curlShadePaint.shader = if (lightTheme) lightCurlShader else darkCurlShader
        castShadowPaint.shader = if (lightTheme) lightCastShadowShader else darkCastShadowShader
        creaseLinePaint.color = if (lightTheme) 0x2E000000 else 0x38FFFFFF
        progress = 0f
        visibility = VISIBLE
        invalidate()

        val durationMs = if (style == PageTurnAnimationStyle.CURL) 290L else 210L
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = this@PageTurnOverlayView.interpolator
            addUpdateListener { anim ->
                progress = anim.animatedValue as Float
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

    fun cancel() {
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
            Color.rgb((r * 0.94f).roundToInt(), (g * 0.93f).roundToInt(), (b * 0.91f).roundToInt())
        } else {
            Color.rgb((r + 18).coerceAtMost(255), (g + 18).coerceAtMost(255), (b + 18).coerceAtMost(255))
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
            PageTurnAnimationStyle.CURL -> drawPageCurl(canvas, bmp, w, h)
            PageTurnAnimationStyle.SLIDE -> drawPageSlide(canvas, bmp, w, h)
            PageTurnAnimationStyle.NONE -> Unit
        }
    }

    private fun drawPageCurl(canvas: Canvas, bmp: Bitmap, w: Float, h: Float) {
        val metrics = PageTurnGeometry.computeCurlMetrics(
            width = w,
            progress = progress,
            direction = activeDirection,
            maxCurlPx = maxCurlPx,
            maxShadowPx = maxShadowPx,
        )
        val foldX = metrics.foldX
        val curlW = metrics.curlWidth
        val shadowW = metrics.shadowWidth

        if (activeDirection == PageTurnDirection.FORWARD) {
            // 1. Outgoing page clipped up to the moving fold line.
            if (foldX > 0.5f) {
                val save = canvas.save()
                canvas.clipRect(0f, 0f, foldX, h)
                canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
                canvas.restoreToCount(save)
            }

            // 2. Soft drop shadow cast onto the newly uncovered page underneath.
            if (shadowW > 0.5f && foldX < w) {
                shaderMatrix.reset()
                shaderMatrix.setScale(shadowW, 1f)
                shaderMatrix.postTranslate(foldX, 0f)
                castShadowPaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(foldX, 0f, (foldX + shadowW).coerceAtMost(w), h, castShadowPaint)
            }

            // 3. Curved paper back-face strip with faint mirrored text + cylindrical highlight.
            if (curlW > 0.5f && foldX > 0.5f) {
                val curlLeft = (foldX - curlW).coerceAtLeast(0f)
                val curlActualW = foldX - curlLeft
                val save = canvas.save()
                canvas.clipRect(curlLeft, 0f, foldX, h)
                canvas.drawRect(curlLeft, 0f, foldX, h, paperFillPaint)

                // Mirrored ghost of the turning page's reverse side.
                mirrorMatrix.reset()
                mirrorMatrix.setScale(-w / bmp.width.toFloat(), h / bmp.height.toFloat())
                mirrorMatrix.postTranslate(foldX * 2f, 0f)
                canvas.drawBitmap(bmp, mirrorMatrix, ghostBackPaint)

                // Cylindrical paper highlight and fold shadows.
                shaderMatrix.reset()
                shaderMatrix.setScale(curlActualW, 1f)
                shaderMatrix.postTranslate(curlLeft, 0f)
                curlShadePaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(curlLeft, 0f, foldX, h, curlShadePaint)
                canvas.drawLine(foldX, 0f, foldX, h, creaseLinePaint)
                canvas.restoreToCount(save)
            }
        } else {
            // Backward turn: outgoing page clears from left to right while returning sheet curls in.
            if (foldX < w - 0.5f) {
                val save = canvas.save()
                canvas.clipRect(foldX, 0f, w, h)
                canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
                canvas.restoreToCount(save)
            }

            // Shadow cast onto the outgoing page on the right side of the moving fold.
            if (shadowW > 0.5f && foldX < w) {
                shaderMatrix.reset()
                shaderMatrix.setScale(shadowW, 1f)
                shaderMatrix.postTranslate(foldX, 0f)
                castShadowPaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(foldX, 0f, (foldX + shadowW).coerceAtMost(w), h, castShadowPaint)
            }

            // Curled paper lip sweeping left-to-right.
            if (curlW > 0.5f && foldX > 0.5f) {
                val curlLeft = (foldX - curlW).coerceAtLeast(0f)
                val curlActualW = foldX - curlLeft
                val save = canvas.save()
                canvas.clipRect(curlLeft, 0f, foldX, h)
                canvas.drawRect(curlLeft, 0f, foldX, h, paperFillPaint)
                shaderMatrix.reset()
                shaderMatrix.setScale(curlActualW, 1f)
                shaderMatrix.postTranslate(curlLeft, 0f)
                curlShadePaint.shader?.setLocalMatrix(shaderMatrix)
                canvas.drawRect(curlLeft, 0f, foldX, h, curlShadePaint)
                canvas.drawLine(foldX, 0f, foldX, h, creaseLinePaint)
                canvas.restoreToCount(save)
            }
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
