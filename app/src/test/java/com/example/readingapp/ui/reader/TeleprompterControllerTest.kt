package com.example.readingapp.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TeleprompterControllerTest {

    @Test
    fun speedMathClampsStepsAndFormatsMultiplier() {
        assertEquals(TeleprompterMath.MIN_SPEED_DP_PER_SEC, TeleprompterMath.clampSpeed(2f), 0.001f)
        assertEquals(TeleprompterMath.MAX_SPEED_DP_PER_SEC, TeleprompterMath.clampSpeed(999f), 0.001f)
        assertEquals("1.0×", TeleprompterMath.formatSpeedMultiplier(36f))
        assertEquals("0.5×", TeleprompterMath.formatSpeedMultiplier(18f))
        assertEquals(40f, TeleprompterMath.stepSpeed(36f, +1), 0.001f)
        assertEquals(32f, TeleprompterMath.stepSpeed(36f, -1), 0.001f)
    }

    @Test
    fun easedVelocityRampsSmoothlyAndRespectsReduceMotion() {
        val target = 100f
        assertEquals(0f, TeleprompterMath.easedVelocity(target, elapsedMs = 0L, rampMs = 350L), 0.001f)
        val mid = TeleprompterMath.easedVelocity(target, elapsedMs = 175L, rampMs = 350L)
        assertTrue("Mid ramp velocity should be strictly between 0 and target (was $mid)", mid in 50f..95f)
        assertEquals(target, TeleprompterMath.easedVelocity(target, elapsedMs = 350L, rampMs = 350L), 0.001f)
        assertEquals(target, TeleprompterMath.easedVelocity(target, elapsedMs = 0L, rampMs = 350L, reduceMotion = true), 0.001f)
    }

    @Test
    fun pixelStepAccumulatorPreservesSubPixelFractionsAcrossFrames() {
        val accumulator = PixelStepAccumulator()
        var totalPixels = 0
        repeat(10) {
            totalPixels += accumulator.advance(0.35f)
        }
        // 10 * 0.35 = 3.5 -> should emit 3 whole pixels and retain 0.5 remainder.
        assertEquals(3, totalPixels)
        assertEquals(1, accumulator.advance(0.55f))
        accumulator.reset()
        assertEquals(0, accumulator.advance(0.4f))
    }

    @Test
    fun touchWhileOffProducesNoEffect() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig()
        assertEquals(
            TeleprompterGestureEffect.None,
            classifier.onDown(200f, 400f, 1000L, TeleprompterStatus.Off),
        )
        assertEquals(
            TeleprompterGestureEffect.None,
            classifier.onUp(200f, 300f, 1100L, config),
        )
    }

    @Test
    fun quickTapWhilePlayingSuspendsImmediatelyThenPauses() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig(tapToPause = true)

        assertEquals(
            TeleprompterGestureEffect.SuspendScroll,
            classifier.onDown(300f, 500f, 1000L, TeleprompterStatus.Playing),
        )
        classifier.onMove(303f, 504f)
        assertEquals(
            TeleprompterGestureEffect.PauseByTap,
            classifier.onUp(304f, 505f, 1120L, config),
        )
    }

    @Test
    fun quickTapWhilePlayingDoesNotPauseWhenTapToPauseDisabled() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig(tapToPause = false)

        classifier.onDown(300f, 500f, 1000L, TeleprompterStatus.Playing)
        assertEquals(
            TeleprompterGestureEffect.ReleaseSuspend,
            classifier.onUp(301f, 501f, 1100L, config),
        )
    }

    @Test
    fun pressAndHoldWhilePlayingResumesOnRelease() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig(tapToPause = true)

        assertEquals(
            TeleprompterGestureEffect.SuspendScroll,
            classifier.onDown(300f, 500f, 1000L, TeleprompterStatus.Playing),
        )
        assertEquals(
            TeleprompterGestureEffect.ReleaseSuspend,
            classifier.onUp(301f, 502f, 1700L, config),
        )
    }

    @Test
    fun lightUpwardSwipeWhilePausedResumesTeleprompter() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig(swipeToResume = true)

        assertEquals(
            TeleprompterGestureEffect.None,
            classifier.onDown(300f, 600f, 2000L, TeleprompterStatus.Paused),
        )
        classifier.onMove(305f, 560f)
        assertEquals(
            TeleprompterGestureEffect.ResumeBySwipe,
            classifier.onUp(308f, 540f, 2140L, config),
        )
    }

    @Test
    fun lightUpwardSwipeWhilePausedDoesNothingWhenSwipeResumeDisabled() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig(swipeToResume = false)

        classifier.onDown(300f, 600f, 2000L, TeleprompterStatus.Paused)
        classifier.onMove(300f, 530f)
        assertEquals(
            TeleprompterGestureEffect.None,
            classifier.onUp(300f, 520f, 2120L, config),
        )
    }

    @Test
    fun downwardRewindDragWhilePlayingPausesSoUserCanReRead() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig()

        classifier.onDown(300f, 400f, 3000L, TeleprompterStatus.Playing)
        classifier.onMove(302f, 470f)
        assertEquals(
            TeleprompterGestureEffect.PauseByRewindDrag,
            classifier.onUp(304f, 480f, 3180L, config),
        )
    }

    @Test
    fun downwardOrHorizontalSwipeWhilePausedDoesNotResume() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig(swipeToResume = true)

        // Downward drag while paused stays paused
        classifier.onDown(300f, 400f, 4000L, TeleprompterStatus.Paused)
        classifier.onMove(300f, 480f)
        assertEquals(
            TeleprompterGestureEffect.None,
            classifier.onUp(300f, 490f, 4150L, config),
        )

        // Mostly horizontal swipe while paused stays paused
        classifier.onDown(200f, 500f, 5000L, TeleprompterStatus.Paused)
        classifier.onMove(350f, 440f)
        assertEquals(
            TeleprompterGestureEffect.None,
            classifier.onUp(360f, 435f, 5150L, config),
        )
    }

    @Test
    fun multiTouchPinchNeverFalselyPausesPlayingTeleprompter() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        val config = TeleprompterConfig(tapToPause = true)

        classifier.onDown(300f, 500f, 6000L, TeleprompterStatus.Playing)
        classifier.onMultiTouch()
        assertEquals(
            TeleprompterGestureEffect.ReleaseSuspend,
            classifier.onUp(300f, 500f, 6100L, config),
        )
    }

    @Test
    fun cancelWhilePlayingReleasesSuspend() {
        val classifier = TeleprompterGestureClassifier(touchSlopPx = 16f, resumeSwipeThresholdPx = 50f)
        classifier.onDown(300f, 500f, 7000L, TeleprompterStatus.Playing)
        assertEquals(TeleprompterGestureEffect.ReleaseSuspend, classifier.onCancel())
    }

    @Test
    fun doubleTapWhilePausedResumesAndSecondDownIsWithinCaptureWindow() {
        val classifier = TeleprompterGestureClassifier(
            touchSlopPx = 16f,
            resumeSwipeThresholdPx = 50f,
            doubleTapSlopPx = 120f,
            doubleTapTimeoutMs = 320L,
        )
        val config = TeleprompterConfig(doubleTapToResume = true)

        // Tap 1 while paused -> PausedSingleTap
        classifier.onDown(300f, 500f, 1000L, TeleprompterStatus.Paused)
        assertEquals(
            TeleprompterGestureEffect.PausedSingleTap,
            classifier.onUp(302f, 501f, 1060L, config),
        )

        // Tap 2 within window -> captured + ResumeByDoubleTap
        assertTrue(classifier.isWithinDoubleTapWindow(310f, 515f, 1200L, TeleprompterStatus.Paused, config))
        classifier.onDown(310f, 515f, 1200L, TeleprompterStatus.Paused)
        assertEquals(
            TeleprompterGestureEffect.ResumeByDoubleTap,
            classifier.onUp(312f, 516f, 1250L, config),
        )
    }

    @Test
    fun tapThatPausesDoesNotCountAsFirstTapOfDoubleTap() {
        val classifier = TeleprompterGestureClassifier(
            touchSlopPx = 16f,
            resumeSwipeThresholdPx = 50f,
            doubleTapSlopPx = 120f,
            doubleTapTimeoutMs = 320L,
        )
        val config = TeleprompterConfig(tapToPause = true, doubleTapToResume = true)

        // Tap 0 pauses playback
        classifier.onDown(300f, 500f, 1000L, TeleprompterStatus.Playing)
        assertEquals(
            TeleprompterGestureEffect.PauseByTap,
            classifier.onUp(301f, 500f, 1050L, config),
        )

        // Immediate next tap is Tap 1 (PausedSingleTap), NOT ResumeByDoubleTap
        classifier.onDown(300f, 500f, 1180L, TeleprompterStatus.Paused)
        assertEquals(
            TeleprompterGestureEffect.PausedSingleTap,
            classifier.onUp(301f, 500f, 1220L, config),
        )
    }

    @Test
    fun doubleTapExpiresAfterTimeoutOrWhenDisabled() {
        val classifier = TeleprompterGestureClassifier(
            touchSlopPx = 16f,
            resumeSwipeThresholdPx = 50f,
            doubleTapSlopPx = 120f,
            doubleTapTimeoutMs = 320L,
        )
        val enabledConfig = TeleprompterConfig(doubleTapToResume = true)

        // First tap
        classifier.onDown(300f, 500f, 1000L, TeleprompterStatus.Paused)
        assertEquals(TeleprompterGestureEffect.PausedSingleTap, classifier.onUp(300f, 500f, 1050L, enabledConfig))

        // Second tap too late (> 320ms later) -> starts a fresh single tap instead of resuming
        classifier.onDown(300f, 500f, 1500L, TeleprompterStatus.Paused)
        assertEquals(TeleprompterGestureEffect.PausedSingleTap, classifier.onUp(300f, 500f, 1540L, enabledConfig))

        // When disabled -> returns None
        val disabledConfig = TeleprompterConfig(doubleTapToResume = false)
        classifier.onDown(300f, 500f, 1600L, TeleprompterStatus.Paused)
        assertEquals(TeleprompterGestureEffect.None, classifier.onUp(300f, 500f, 1640L, disabledConfig))
    }

    @Test
    fun guideSweepAdvancesProportionallyAndClampsAtEndOfPage() {
        val viewportHeight = 1000f
        var fraction = TeleprompterMath.GUIDE_REST_FRACTION
        // Moving 200px down a 1000px viewport should move the guide by +0.20 (0.30 -> 0.50)
        fraction = TeleprompterMath.advanceGuideFraction(fraction, deltaPx = 200f, viewportHeightPx = viewportHeight)
        assertEquals(0.50f, fraction, 0.001f)

        // Moving another 500px should clamp cleanly at GUIDE_END_FRACTION (0.90)
        fraction = TeleprompterMath.advanceGuideFraction(fraction, deltaPx = 500f, viewportHeightPx = viewportHeight)
        assertEquals(TeleprompterMath.GUIDE_END_FRACTION, fraction, 0.001f)

        // Runway height aligns the last line of a chapter with the resting reading guide band (~30-36%)
        val finalLineViewportPercent = 100 - TeleprompterMath.EPUB_RUNWAY_VH
        assertTrue(
            "Expected last line ($finalLineViewportPercent%) to land inside reading guide band (30..36%)",
            finalLineViewportPercent in 30..36,
        )
    }

    @Test
    fun topOfPageGuideLeadInStartsAtFirstLineAndClampsAtRestingBand() {
        assertEquals(TeleprompterMath.GUIDE_START_FRACTION, TeleprompterMath.initialGuideFraction(atPageTop = true), 0.0001f)
        assertEquals(TeleprompterMath.GUIDE_REST_FRACTION, TeleprompterMath.initialGuideFraction(atPageTop = false), 0.0001f)
        assertTrue(
            "Start guide should sit near the first line below top margin",
            TeleprompterMath.GUIDE_START_FRACTION in 0.03f..0.08f,
        )

        val viewportHeight = 1000f
        var fraction = TeleprompterMath.GUIDE_START_FRACTION
        // Moving 100px down should glide the guide smoothly by +0.10
        fraction = TeleprompterMath.advanceGuideFraction(
            currentFraction = fraction,
            deltaPx = 100f,
            viewportHeightPx = viewportHeight,
            minFraction = TeleprompterMath.GUIDE_START_FRACTION,
            targetFraction = TeleprompterMath.GUIDE_REST_FRACTION,
        )
        assertEquals(TeleprompterMath.GUIDE_START_FRACTION + 0.10f, fraction, 0.001f)

        // Further lead-in clamps cleanly at GUIDE_REST_FRACTION (0.30) ready for scroll handoff
        fraction = TeleprompterMath.advanceGuideFraction(
            currentFraction = fraction,
            deltaPx = 400f,
            viewportHeightPx = viewportHeight,
            minFraction = TeleprompterMath.GUIDE_START_FRACTION,
            targetFraction = TeleprompterMath.GUIDE_REST_FRACTION,
        )
        assertEquals(TeleprompterMath.GUIDE_REST_FRACTION, fraction, 0.001f)
    }
}
