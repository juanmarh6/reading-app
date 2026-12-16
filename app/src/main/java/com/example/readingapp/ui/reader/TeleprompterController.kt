package com.example.readingapp.ui.reader

import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

internal enum class TeleprompterStatus { Off, Playing, Paused }

internal data class TeleprompterConfig(
    val speedDpPerSec: Float = TeleprompterMath.DEFAULT_SPEED_DP_PER_SEC,
    val tapToPause: Boolean = true,
    val doubleTapToResume: Boolean = true,
    val swipeToResume: Boolean = true,
    val guideEnabled: Boolean = true,
)

internal enum class TeleprompterPreset(val speedDpPerSec: Float) {
    VERY_SLOW(18f),
    SLOW(28f),
    NORMAL(36f),
    FAST(60f),
}

internal object TeleprompterMath {
    const val MIN_SPEED_DP_PER_SEC = 12f
    const val MAX_SPEED_DP_PER_SEC = 140f
    const val DEFAULT_SPEED_DP_PER_SEC = 36f
    const val SPEED_STEP_DP_PER_SEC = 4f
    const val DEFAULT_RAMP_MS = 350L
    const val RESUME_SWIPE_THRESHOLD_DP = 22f
    const val TAP_MAX_DURATION_MS = 450L
    const val DOUBLE_TAP_TIMEOUT_MS = 380L
    const val GUIDE_START_FRACTION = 0.045f
    const val GUIDE_REST_FRACTION = 0.30f
    const val GUIDE_END_FRACTION = 0.90f
    const val EPUB_RUNWAY_VH = 68

    const val EPUB_INJECT_RUNWAY_JS = """(function(){
        var id='lectura-teleprompter-runway';
        var el=document.getElementById(id);
        if(!el&&document.body){
            el=document.body.namespaceURI
                ?document.createElementNS(document.body.namespaceURI,'div')
                :document.createElement('div');
            el.id=id;
            el.setAttribute('aria-hidden','true');
            el.style.cssText='display:block;width:1px;height:${EPUB_RUNWAY_VH}vh;margin:0;padding:0;border:0;pointer-events:none;visibility:hidden;';
            document.body.appendChild(el);
            return 'added';
        }
        return el?'present':'no-body';
    })();"""

    const val EPUB_REMOVE_RUNWAY_JS = """(function(){
        var el=document.getElementById('lectura-teleprompter-runway');
        if(el&&el.parentNode){el.parentNode.removeChild(el);}
    })();"""

    /**
     * Advances the reading focus guide smoothly downward at the exact teleprompter pace —
     * used both for top-of-page lead-in ([GUIDE_START_FRACTION] -> [GUIDE_REST_FRACTION])
     * so every new page begins on line 1, and for end-of-page sweep ([GUIDE_REST_FRACTION] ->
     * [GUIDE_END_FRACTION]) across remaining unscrollable content.
     */
    fun advanceGuideFraction(
        currentFraction: Float,
        deltaPx: Float,
        viewportHeightPx: Float,
        minFraction: Float = GUIDE_START_FRACTION,
        targetFraction: Float = GUIDE_END_FRACTION,
    ): Float {
        val low = minFraction.coerceAtMost(targetFraction)
        val high = targetFraction.coerceAtLeast(low)
        if (deltaPx <= 0f || viewportHeightPx <= 0f) return currentFraction.coerceIn(low, high)
        val next = currentFraction + (deltaPx / viewportHeightPx)
        return next.coerceIn(low, high)
    }

    /**
     * Picks the natural starting guide position: line 1 ([GUIDE_START_FRACTION]) when positioned
     * at the top of a chapter/page, or resting mid-upper focus ([GUIDE_REST_FRACTION]) once scrolled.
     */
    fun initialGuideFraction(atPageTop: Boolean): Float =
        if (atPageTop) GUIDE_START_FRACTION else GUIDE_REST_FRACTION

    fun clampSpeed(dpPerSec: Float): Float =
        dpPerSec.coerceIn(MIN_SPEED_DP_PER_SEC, MAX_SPEED_DP_PER_SEC)

    fun stepSpeed(currentDpPerSec: Float, deltaSteps: Int): Float =
        clampSpeed(currentDpPerSec + deltaSteps * SPEED_STEP_DP_PER_SEC)

    fun speedMultiplier(dpPerSec: Float): Float =
        clampSpeed(dpPerSec) / DEFAULT_SPEED_DP_PER_SEC

    fun formatSpeedMultiplier(dpPerSec: Float): String =
        String.format(Locale.US, "%.1f×", speedMultiplier(dpPerSec))

    /**
     * Applies a gentle ease-out ramp when auto-scrolling starts or resumes so text glides
     * smoothly into motion without startling the reader's eyes.
     */
    fun easedVelocity(
        targetPxPerSec: Float,
        elapsedMs: Long,
        rampMs: Long = DEFAULT_RAMP_MS,
        reduceMotion: Boolean = false,
    ): Float {
        if (targetPxPerSec <= 0f) return 0f
        if (reduceMotion || rampMs <= 0L || elapsedMs >= rampMs) return targetPxPerSec
        val t = (elapsedMs.coerceAtLeast(0L).toFloat() / rampMs.toFloat()).coerceIn(0f, 1f)
        val factor = 1f - (1f - t) * (1f - t)
        return targetPxPerSec * factor
    }
}

/**
 * Accumulates sub-pixel scroll deltas across Choreographer frames so slow reading speeds
 * on high-refresh-rate displays never round down to zero pixels per frame.
 */
internal class PixelStepAccumulator {
    private var remainder = 0f

    fun advance(deltaPx: Float): Int {
        if (deltaPx <= 0f) return 0
        remainder += deltaPx
        val whole = remainder.toInt()
        if (whole > 0) {
            remainder -= whole.toFloat()
        }
        return whole
    }

    fun reset() {
        remainder = 0f
    }
}

internal enum class TeleprompterGestureEffect {
    None,
    SuspendScroll,
    ReleaseSuspend,
    PauseByTap,
    PauseByRewindDrag,
    PausedSingleTap,
    ResumeByDoubleTap,
    ResumeBySwipe,
}

/**
 * Classifies single-finger touch interactions while teleprompter mode is active:
 * - Touching the screen while Playing suspends scrolling immediately (zero tug-of-war).
 * - Quick tap while Playing pauses cleanly (when tapToPause is enabled).
 * - Press-and-hold while Playing temporarily holds scroll and resumes on release.
 * - Dragging downward while Playing pauses so the reader can re-read earlier lines.
 * - Double tap while Paused resumes smoothly (when doubleTapToResume is enabled).
 * - A light upward swipe while Paused activates Playing smoothly (when swipeToResume is enabled).
 * - Multi-touch (pinch-to-zoom) never triggers false pause/resume transitions.
 */
internal class TeleprompterGestureClassifier(
    private val touchSlopPx: Float,
    private val resumeSwipeThresholdPx: Float,
    private val doubleTapSlopPx: Float = touchSlopPx * 5f,
    private val tapMaxDurationMs: Long = TeleprompterMath.TAP_MAX_DURATION_MS,
    private val doubleTapTimeoutMs: Long = TeleprompterMath.DOUBLE_TAP_TIMEOUT_MS,
) {
    private var active = false
    private var multiTouch = false
    private var movedBeyondSlop = false
    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var statusAtDown = TeleprompterStatus.Off
    private var lastPausedTapX = 0f
    private var lastPausedTapY = 0f
    private var lastPausedTapTimeMs = 0L

    fun isWithinDoubleTapWindow(
        x: Float,
        y: Float,
        uptimeMs: Long,
        status: TeleprompterStatus,
        config: TeleprompterConfig,
    ): Boolean {
        if (status != TeleprompterStatus.Paused || !config.doubleTapToResume) return false
        if (lastPausedTapTimeMs <= 0L) return false
        val elapsed = uptimeMs - lastPausedTapTimeMs
        if (elapsed !in 0L..doubleTapTimeoutMs) return false
        return hypot(x - lastPausedTapX, y - lastPausedTapY) <= doubleTapSlopPx
    }

    fun onDown(
        x: Float,
        y: Float,
        uptimeMs: Long,
        status: TeleprompterStatus,
    ): TeleprompterGestureEffect {
        if (status == TeleprompterStatus.Off) {
            resetAll()
            return TeleprompterGestureEffect.None
        }
        active = true
        multiTouch = false
        movedBeyondSlop = false
        downX = x
        downY = y
        downTimeMs = uptimeMs
        statusAtDown = status
        return if (status == TeleprompterStatus.Playing) {
            clearPendingTap()
            TeleprompterGestureEffect.SuspendScroll
        } else {
            TeleprompterGestureEffect.None
        }
    }

    fun onMultiTouch() {
        if (active) {
            multiTouch = true
            clearPendingTap()
        }
    }

    fun onMove(x: Float, y: Float) {
        if (!active || multiTouch) return
        if (!movedBeyondSlop && hypot(x - downX, y - downY) > touchSlopPx) {
            movedBeyondSlop = true
        }
    }

    fun onUp(
        x: Float,
        y: Float,
        uptimeMs: Long,
        config: TeleprompterConfig,
    ): TeleprompterGestureEffect {
        if (!active) return TeleprompterGestureEffect.None
        val wasMultiTouch = multiTouch
        val wasBeyondSlop = movedBeyondSlop
        val startStatus = statusAtDown
        val dx = x - downX
        val dy = y - downY
        val durationMs = (uptimeMs - downTimeMs).coerceAtLeast(0L)
        reset()

        if (wasMultiTouch) {
            clearPendingTap()
            return if (startStatus == TeleprompterStatus.Playing) {
                TeleprompterGestureEffect.ReleaseSuspend
            } else {
                TeleprompterGestureEffect.None
            }
        }

        val absDx = abs(dx)
        val absDy = abs(dy)
        val isMostlyVertical = absDy >= absDx * 1.15f

        if (!wasBeyondSlop && durationMs <= tapMaxDurationMs) {
            return when {
                startStatus == TeleprompterStatus.Playing && config.tapToPause -> {
                    clearPendingTap()
                    TeleprompterGestureEffect.PauseByTap
                }
                startStatus == TeleprompterStatus.Playing -> {
                    clearPendingTap()
                    TeleprompterGestureEffect.ReleaseSuspend
                }
                startStatus == TeleprompterStatus.Paused && config.doubleTapToResume -> {
                    val elapsedSincePrev = uptimeMs - lastPausedTapTimeMs
                    val isDoubleTap = lastPausedTapTimeMs > 0L &&
                        elapsedSincePrev in 0L..doubleTapTimeoutMs &&
                        hypot(x - lastPausedTapX, y - lastPausedTapY) <= doubleTapSlopPx
                    if (isDoubleTap) {
                        clearPendingTap()
                        TeleprompterGestureEffect.ResumeByDoubleTap
                    } else {
                        lastPausedTapX = x
                        lastPausedTapY = y
                        lastPausedTapTimeMs = uptimeMs
                        TeleprompterGestureEffect.PausedSingleTap
                    }
                }
                else -> TeleprompterGestureEffect.None
            }
        }

        clearPendingTap()

        if (isMostlyVertical && dy <= -resumeSwipeThresholdPx) {
            return when {
                startStatus == TeleprompterStatus.Paused && config.swipeToResume -> TeleprompterGestureEffect.ResumeBySwipe
                startStatus == TeleprompterStatus.Playing -> TeleprompterGestureEffect.ReleaseSuspend
                else -> TeleprompterGestureEffect.None
            }
        }

        if (isMostlyVertical && dy >= resumeSwipeThresholdPx) {
            return if (startStatus == TeleprompterStatus.Playing) {
                TeleprompterGestureEffect.PauseByRewindDrag
            } else {
                TeleprompterGestureEffect.None
            }
        }

        return if (startStatus == TeleprompterStatus.Playing) {
            TeleprompterGestureEffect.ReleaseSuspend
        } else {
            TeleprompterGestureEffect.None
        }
    }

    fun onCancel(): TeleprompterGestureEffect {
        val wasPlaying = active && statusAtDown == TeleprompterStatus.Playing
        reset()
        clearPendingTap()
        return if (wasPlaying) TeleprompterGestureEffect.ReleaseSuspend else TeleprompterGestureEffect.None
    }

    fun clearPendingTap() {
        lastPausedTapTimeMs = 0L
        lastPausedTapX = 0f
        lastPausedTapY = 0f
    }

    fun reset() {
        active = false
        multiTouch = false
        movedBeyondSlop = false
        statusAtDown = TeleprompterStatus.Off
    }

    fun resetAll() {
        reset()
        clearPendingTap()
    }
}

/**
 * Choreographer-backed frame loop that delivers smooth, display-refresh-synchronized
 * scroll deltas for both EPUB WebViews and PDFView.
 */
internal class TeleprompterScrollDriver(
    private val density: Float,
    private val speedDpPerSec: () -> Float,
    private val reduceMotion: () -> Boolean,
    private val onScrollDelta: (deltaPx: Float, dtMs: Long) -> Unit,
) {
    private val choreographer: Choreographer = Choreographer.getInstance()
    private var running = false
    private var touchSuspended = false
    private var lastFrameNanos = 0L
    private var rampStartMs = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (lastFrameNanos != 0L && !touchSuspended) {
                val dtSec = ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                val targetPxPerSec = TeleprompterMath.clampSpeed(speedDpPerSec()) * density
                val elapsedRampMs = SystemClock.uptimeMillis() - rampStartMs
                val velocity = TeleprompterMath.easedVelocity(
                    targetPxPerSec = targetPxPerSec,
                    elapsedMs = elapsedRampMs,
                    reduceMotion = reduceMotion(),
                )
                val deltaPx = velocity * dtSec
                if (deltaPx > 0f) {
                    onScrollDelta(deltaPx, (dtSec * 1000f).toLong().coerceAtLeast(1L))
                }
            }
            lastFrameNanos = frameTimeNanos
            choreographer.postFrameCallback(this)
        }
    }

    fun start() {
        if (running) return
        running = true
        lastFrameNanos = 0L
        rampStartMs = SystemClock.uptimeMillis()
        choreographer.postFrameCallback(frameCallback)
    }

    fun stop() {
        if (!running) return
        running = false
        touchSuspended = false
        lastFrameNanos = 0L
        choreographer.removeFrameCallback(frameCallback)
    }

    fun setTouchSuspended(suspended: Boolean) {
        if (touchSuspended == suspended) return
        touchSuspended = suspended
        if (!suspended && running) {
            lastFrameNanos = 0L
            rampStartMs = SystemClock.uptimeMillis()
        }
    }

    fun resetRamp() {
        rampStartMs = SystemClock.uptimeMillis()
    }
}

/**
 * Finds the currently visible EPUB WebView centered inside Readium's navigator container.
 * Readium's R2ViewPager preloads neighboring spine items off-screen, so picking the visible
 * WebView closest to the container's horizontal center guarantees we scroll the active chapter.
 */
internal fun collectAttachedWebViews(root: View?): List<WebView> {
    if (root == null) return emptyList()
    val result = mutableListOf<WebView>()
    fun collect(view: View) {
        if (view is WebView) {
            result += view
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collect(view.getChildAt(i))
            }
        }
    }
    collect(root)
    return result
}

internal fun findActiveEpubWebView(root: View?): WebView? {
    if (root == null) return null
    val candidates = collectAttachedWebViews(root).filter { it.isShown && it.width > 0 && it.height > 0 }
    if (candidates.isEmpty()) return null
    if (candidates.size == 1) return candidates.first()

    val rootLoc = IntArray(2)
    root.getLocationOnScreen(rootLoc)
    val rootCenterX = rootLoc[0] + root.width / 2f
    val viewLoc = IntArray(2)
    return candidates.minByOrNull { webView ->
        webView.getLocationOnScreen(viewLoc)
        val viewCenterX = viewLoc[0] + webView.width / 2f
        abs(viewCenterX - rootCenterX)
    }
}
