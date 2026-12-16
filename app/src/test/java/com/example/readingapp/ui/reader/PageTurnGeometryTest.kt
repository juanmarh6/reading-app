package com.example.readingapp.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTurnGeometryTest {

    @Test
    fun forwardCurlSweepsRightToLeftWithSymmetricArch() {
        val start = PageTurnGeometry.computeCurlMetrics(1000f, 0f, PageTurnDirection.FORWARD, 200f, 120f)
        assertEquals(1000f, start.foldX, 0.001f)
        assertEquals(0f, start.curlWidth, 0.001f)
        assertEquals(0f, start.shadowWidth, 0.001f)

        val mid = PageTurnGeometry.computeCurlMetrics(1000f, 0.5f, PageTurnDirection.FORWARD, 200f, 120f)
        assertEquals(500f, mid.foldX, 0.001f)
        assertEquals(170f, mid.curlWidth, 0.5f)
        assertEquals(120f, mid.shadowWidth, 0.5f)

        val end = PageTurnGeometry.computeCurlMetrics(1000f, 1f, PageTurnDirection.FORWARD, 200f, 120f)
        assertEquals(0f, end.foldX, 0.001f)
        assertEquals(0f, end.curlWidth, 0.01f)
        assertEquals(0f, end.shadowWidth, 0.01f)
    }

    @Test
    fun backwardCurlSweepsLeftToRightAndClampsOutOfRangeProgress() {
        val mid = PageTurnGeometry.computeCurlMetrics(800f, 0.5f, PageTurnDirection.BACKWARD, 300f, 200f)
        assertEquals(400f, mid.foldX, 0.001f)
        assertTrue(mid.curlWidth > 0f)
        assertTrue(mid.shadowWidth > 0f)

        val clampedLow = PageTurnGeometry.computeCurlMetrics(800f, -0.5f, PageTurnDirection.BACKWARD, 300f, 200f)
        assertEquals(0f, clampedLow.foldX, 0.001f)
        val clampedHigh = PageTurnGeometry.computeCurlMetrics(800f, 1.5f, PageTurnDirection.BACKWARD, 300f, 200f)
        assertEquals(800f, clampedHigh.foldX, 0.001f)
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
