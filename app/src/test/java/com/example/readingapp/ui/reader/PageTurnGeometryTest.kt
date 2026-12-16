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

    @Test
    fun middleZoneSelectsMiddleEdgeModeAndTracksSmoothlyFromCenter() {
        assertEquals(PageCurlAnchorMode.TOP_CORNER, PageTurnGeometry.anchorModeForY(200f, 2000f))
        assertEquals(PageCurlAnchorMode.MIDDLE_EDGE, PageTurnGeometry.anchorModeForY(900f, 2000f))
        assertEquals(PageCurlAnchorMode.MIDDLE_EDGE, PageTurnGeometry.anchorModeForY(1200f, 2000f))
        assertEquals(PageCurlAnchorMode.BOTTOM_CORNER, PageTurnGeometry.anchorModeForY(1500f, 2000f))
        assertEquals(PageCurlAnchorMode.BOTTOM_CORNER, PageTurnGeometry.anchorModeForY(1700f, 2000f))

        // Dragging from center (500px on 1000px width) starts cleanly at 0 progress with zero jump
        assertEquals(0f, PageTurnGeometry.dragProgressFromStart(500f, 500f, 1000f, PageTurnDirection.FORWARD), 0.001f)
        val slightDrag = PageTurnGeometry.dragProgressFromStart(500f, 450f, 1000f, PageTurnDirection.FORWARD)
        assertTrue("Expected smooth slight progress (was $slightDrag)", slightDrag in 0.05f..0.15f)
        assertEquals(1f, PageTurnGeometry.dragProgressFromStart(500f, 0f, 1000f, PageTurnDirection.FORWARD), 0.001f)

        // Corner fold dragged up toward middle stays well-behaved (ex never shoots to -2000)
        val fold = PageTurnGeometry.computeBezierFold(1000f, 2000f, 850f, 1000f, 1000f, 2000f)
        assertTrue("Expected ex to stay inside reasonable page bounds (was ${fold.ex})", fold.ex > 500f)

        // 3D hinged book-page mesh produces finite, monotonically sweeping vertices with perspective lift
        val verts = FloatArray((PageTurnGeometry.HINGE_MESH_COLS + 1) * (PageTurnGeometry.HINGE_MESH_ROWS + 1) * 2)
        val edgeMid = PageTurnGeometry.fillHingedPageMesh(1000f, 2000f, 0.5f, PageTurnDirection.FORWARD, 0.5f, verts)
        assertEquals(500f, edgeMid, 0.01f)
        assertTrue(verts.all { it.isFinite() })
        // Spine stays anchored at x = 0 while outer right edge lifts slightly in 3D perspective
        assertEquals(0f, verts[0], 0.01f)
        val outerTopY = verts[PageTurnGeometry.HINGE_MESH_COLS * 2 + 1]
        assertTrue("Expected outer top corner to lift slightly upward in 3D perspective (was $outerTopY)", outerTopY < 0f)
    }
}
