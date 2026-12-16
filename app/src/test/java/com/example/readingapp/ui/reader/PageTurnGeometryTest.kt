package com.example.readingapp.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PageTurnGeometryTest {

    @Test
    fun foldAngleIsContinuousFromTopCornerThroughMiddleToBottomCorner() {
        var prevAngle = PageTurnGeometry.computeFoldAngleDeg(0f, 0f, 0.25f)
        assertTrue("Top corner should tilt strongly negative (was $prevAngle)", prevAngle < -18f)
        // Step smoothly in 2% increments from top to bottom: zero abrupt jumps anywhere!
        for (i in 1..50) {
            val yFrac = i / 50f
            val angle = PageTurnGeometry.computeFoldAngleDeg(yFrac, 0f, 0.25f)
            assertTrue("Non-finite angle at y=$yFrac", angle.isFinite())
            val delta = abs(angle - prevAngle)
            assertTrue("Abrupt angle jump of $delta° near y=$yFrac", delta < 3.0f)
            prevAngle = angle
        }
        assertTrue("Bottom corner should tilt strongly positive (was $prevAngle)", prevAngle > 18f)

        // Middle drag has subtle organic cant (not rigid 0° ruler, not extreme corner diagonal)
        val middleAngle = PageTurnGeometry.computeFoldAngleDeg(0.50f, 0f, 0.25f)
        assertTrue("Middle angle should be gently canted (was $middleAngle)", middleAngle in 2.5f..6.5f)
    }

    @Test
    fun boundSpineStraightensFoldAngleAsTurnApproachesLeftSpine() {
        val earlyAngle = abs(PageTurnGeometry.computeFoldAngleDeg(0.90f, 0f, 0.20f))
        val midAngle = abs(PageTurnGeometry.computeFoldAngleDeg(0.90f, 0f, 0.65f))
        val lateAngle = abs(PageTurnGeometry.computeFoldAngleDeg(0.90f, 0f, 0.96f))
        assertTrue("Expected early > mid > late: $earlyAngle, $midAngle, $lateAngle", earlyAngle > midAngle && midAngle > lateAngle)
        assertTrue("Near spine, fold should be nearly vertical (was $lateAngle°)", lateAngle < 6f)
    }

    @Test
    fun unifiedFoldProducesValidPolygonsAndExactFlapReflectionAcrossAllStates() {
        val frontPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)
        val liftedPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)
        val backPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)

        val progressSamples = floatArrayOf(0f, 0.05f, 0.20f, 0.50f, 0.80f, 0.98f, 1f)
        val ySamples = floatArrayOf(0.05f, 0.25f, 0.50f, 0.72f, 0.95f)
        for (t in progressSamples) {
            for (y in ySamples) {
                val fold = PageTurnGeometry.computeUnifiedFold(
                    width = 1080f,
                    height = 2400f,
                    curlT = t,
                    touchYFraction = y,
                    dragDeltaYFraction = 0f,
                    outFrontPts = frontPts,
                    outLiftedPts = liftedPts,
                    outBackFlapPts = backPts,
                )
                assertTrue("Normal must be unit-length", abs(fold.nx * fold.nx + fold.ny * fold.ny - 1f) < 1e-4f)
                assertTrue("All fold scalars must be finite", fold.lineOffset.isFinite() && fold.ridgeMidX.isFinite() && fold.ridgeMidY.isFinite())
                assertTrue("Front vertex count in [0..5]", fold.frontVertexCount in 0..5)
                assertTrue("Lifted vertex count in [0..5]", fold.liftedVertexCount in 0..5)
                if (t in 0.1f..0.9f) {
                    assertTrue("Mid-turn must have both front and lifted polygons at t=$t, y=$y", fold.frontVertexCount >= 3 && fold.liftedVertexCount >= 3)
                    assertTrue("Mid-turn back flap must have positive depth at t=$t, y=$y", fold.maxFlapDepthPx > 20f)
                }
                for (i in 0 until fold.backFlapVertexCount * 2) {
                    assertTrue("Reflected back-flap coordinate must be finite", backPts[i].isFinite())
                }
            }
        }
    }

    @Test
    fun foreshortenedReflectionMatchesPolygonVerticesExactly() {
        val frontPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)
        val liftedPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)
        val backPts = FloatArray(PageTurnGeometry.MAX_POLY_FLOATS)
        val fold = PageTurnGeometry.computeUnifiedFold(
            width = 1000f,
            height = 2000f,
            curlT = 0.35f,
            touchYFraction = 0.85f,
            dragDeltaYFraction = -0.05f,
            outFrontPts = frontPts,
            outLiftedPts = liftedPts,
            outBackFlapPts = backPts,
        )
        // Verify algebraic reflection formula V' = V - (1 + k) * (V·N - c) * N maps every lifted vertex onto backPts.
        val s = 1f + fold.foreshortenK
        for (i in 0 until fold.liftedVertexCount) {
            val vx = liftedPts[i * 2]
            val vy = liftedPts[i * 2 + 1]
            val d = vx * fold.nx + vy * fold.ny - fold.lineOffset
            val expectedX = vx - s * d * fold.nx
            val expectedY = vy - s * d * fold.ny
            assertEquals(expectedX, backPts[i * 2], 0.05f)
            assertEquals(expectedY, backPts[i * 2 + 1], 0.05f)
        }
    }

    @Test
    fun dragProgressTracksSmoothlyFromAnyHorizontalStartWithZeroJump() {
        assertEquals(0f, PageTurnGeometry.dragProgressFromStart(540f, 540f, 1080f, PageTurnDirection.FORWARD), 0.001f)
        assertEquals(0f, PageTurnGeometry.dragProgressFromStart(980f, 980f, 1080f, PageTurnDirection.FORWARD), 0.001f)
        val slightFwd = PageTurnGeometry.dragProgressFromStart(980f, 920f, 1080f, PageTurnDirection.FORWARD)
        assertTrue("Slight forward drag should start cleanly (was $slightFwd)", slightFwd in 0.04f..0.10f)
        assertEquals(1f, PageTurnGeometry.dragProgressFromStart(980f, 0f, 1080f, PageTurnDirection.FORWARD), 0.001f)

        assertEquals(0f, PageTurnGeometry.dragProgressFromStart(100f, 100f, 1080f, PageTurnDirection.BACKWARD), 0.001f)
        val slightBwd = PageTurnGeometry.dragProgressFromStart(100f, 160f, 1080f, PageTurnDirection.BACKWARD)
        assertTrue("Slight backward drag should start cleanly (was $slightBwd)", slightBwd in 0.04f..0.10f)
        assertEquals(1f, PageTurnGeometry.dragProgressFromStart(100f, 1080f, 1080f, PageTurnDirection.BACKWARD), 0.001f)
    }

    @Test
    fun animationStyleParsesPrefsWithCurlDefault() {
        assertEquals(PageTurnAnimationStyle.CURL, PageTurnAnimationStyle.fromPref(null))
        assertEquals(PageTurnAnimationStyle.CURL, PageTurnAnimationStyle.fromPref("unknown"))
        assertEquals(PageTurnAnimationStyle.CURL, PageTurnAnimationStyle.fromPref("curl"))
        assertEquals(PageTurnAnimationStyle.SLIDE, PageTurnAnimationStyle.fromPref("slide"))
        assertEquals(PageTurnAnimationStyle.NONE, PageTurnAnimationStyle.fromPref("none"))
    }
}
