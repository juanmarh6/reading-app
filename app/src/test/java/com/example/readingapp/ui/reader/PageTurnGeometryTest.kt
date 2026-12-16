package com.example.readingapp.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PageTurnGeometryTest {

    @Test
    fun bezierFoldPerpendicularBisectorHoldsForBottomRightCorner() {
        val fold = PageTurnGeometry.computeBezierFold(
            width = 1000f,
            height = 2000f,
            rawAx = 600f,
            rawAy = 1700f,
            fx = 1000f,
            fy = 2000f,
        )
        // Vector a -> f = (400, 300); vector g -> e and g -> h must be perpendicular to a -> f.
        val afX = fold.fx - fold.ax
        val afY = fold.fy - fold.ay
        val dotE = afX * (fold.ex - fold.gx) + afY * (fold.ey - fold.gy)
        val dotH = afX * (fold.hx - fold.gx) + afY * (fold.hy - fold.gy)
        assertEquals(0f, dotE, 0.5f)
        assertEquals(0f, dotH, 0.5f)
        assertEquals(687.5f, fold.ex, 0.5f)
        assertEquals(2000f, fold.ey, 0.01f)
        assertEquals(1000f, fold.hx, 0.01f)
        assertTrue(fold.hy < fold.fy)
        assertTrue(fold.cx < fold.ex)
        assertTrue(fold.dx.isFinite() && fold.dy.isFinite() && fold.ix.isFinite() && fold.iy.isFinite())
    }

    @Test
    fun bezierFoldIsSymmetricForBackwardLeftCorner() {
        val fold = PageTurnGeometry.computeBezierFold(
            width = 1000f,
            height = 2000f,
            rawAx = 400f,
            rawAy = 1700f,
            fx = 0f,
            fy = 2000f,
        )
        assertEquals(312.5f, fold.ex, 0.5f)
        assertTrue(fold.cx > fold.ex)
        assertTrue(fold.hy < fold.fy)
        assertTrue(fold.bx.isFinite() && fold.kx.isFinite())
    }

    @Test
    fun bezierFoldHandlesDegenerateEdgeTouchesWithoutNaN() {
        val degenerateCases = listOf(
            Triple(1000f, 2000f, 1000f to 2000f),
            Triple(500f, 2000f, 1000f to 2000f),
            Triple(1000f, 1000f, 1000f to 2000f),
            Triple(-900f, 1999f, 1000f to 2000f),
            Triple(0f, 0f, 0f to 0f),
        )
        for ((ax, ay, corner) in degenerateCases) {
            val fold = PageTurnGeometry.computeBezierFold(1000f, 2000f, ax, ay, corner.first, corner.second)
            val allFinite = listOf(
                fold.ax, fold.ay, fold.ex, fold.ey, fold.hx, fold.hy,
                fold.cx, fold.cy, fold.jx, fold.jy, fold.bx, fold.by,
                fold.kx, fold.ky, fold.dx, fold.dy, fold.ix, fold.iy,
                fold.foldAngleDeg, fold.foldSpanPx,
            ).all { it.isFinite() }
            assertTrue("Non-finite Bezier fold for ($ax, $ay) -> $corner: $fold", allFinite)
        }
    }

    @Test
    fun tapArcSweepsCleanlyAcrossFullPageInBothDirections() {
        val (fwdStartX, fwdStartY) = PageTurnGeometry.tapArcTouchPoint(1000f, 2000f, 0f, PageTurnDirection.FORWARD, fromTopCorner = false)
        val (fwdMidX, fwdMidY) = PageTurnGeometry.tapArcTouchPoint(1000f, 2000f, 0.5f, PageTurnDirection.FORWARD, fromTopCorner = false)
        val (fwdEndX, _) = PageTurnGeometry.tapArcTouchPoint(1000f, 2000f, 1f, PageTurnDirection.FORWARD, fromTopCorner = false)
        assertTrue(fwdStartX > 900f)
        assertTrue(fwdMidY < fwdStartY) // Lifts upward in a natural thumb arc mid-turn
        assertTrue(fwdEndX < -900f)     // Clears completely off the left spine

        val (bwdStartX, _) = PageTurnGeometry.tapArcTouchPoint(1000f, 2000f, 0f, PageTurnDirection.BACKWARD, fromTopCorner = true)
        val (bwdEndX, _) = PageTurnGeometry.tapArcTouchPoint(1000f, 2000f, 1f, PageTurnDirection.BACKWARD, fromTopCorner = true)
        assertTrue(bwdStartX < 100f)
        assertTrue(bwdEndX > 1900f)
        assertTrue(abs(fwdMidX) < 100f)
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
