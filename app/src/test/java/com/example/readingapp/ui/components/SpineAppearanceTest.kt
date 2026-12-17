package com.example.readingapp.ui.components

import com.example.readingapp.Book
import com.example.readingapp.BookMetadata
import com.example.readingapp.data.EpubBookParser
import com.example.readingapp.mergeMetadata
import com.example.readingapp.ui.detail.BookInspectFace
import com.example.readingapp.ui.detail.computeBook3DHinge
import com.example.readingapp.ui.detail.generateBarcodePattern
import com.example.readingapp.ui.detail.snapInspectFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpineAppearanceTest {

    private fun sampleBook(
        id: String = "book-1",
        title: String = "El nombre del viento",
        author: String = "Patrick Rothfuss",
        format: String = "epub",
    ) = Book(
        id = id,
        title = title,
        author = author,
        filePath = "/tmp/$id.$format",
        format = format,
    )

    @Test
    fun `extractFromPixels weights left edge and guarantees WCAG text contrast`() {
        val deepEmerald = 0xFF1A4B3C.toInt()
        val warmGold = 0xFFE8BE68.toInt()
        val leftEdge = IntArray(40) { deepEmerald }
        val body = IntArray(120) { idx -> if (idx % 3 == 0) warmGold else deepEmerald }

        val palette = SpineAppearance.extractFromPixels(leftEdge, body, fallbackSeed = 42)

        assertTrue("Expected dark base for deep emerald cover", palette.isDarkBase)
        assertTrue(
            "Expected >= 4.5 contrast ratio on dark spine",
            SpineAppearance.contrastRatio(palette.baseArgb, palette.textArgb) >= 4.5,
        )
        assertTrue(
            "Expected accent contrast >= 2.1",
            SpineAppearance.contrastRatio(palette.baseArgb, palette.accentArgb) >= 2.1,
        )
    }

    @Test
    fun `extractFromPixels handles bright paper covers with dark readable ink`() {
        val warmCream = 0xFFF3E9D4.toInt()
        val rustRed = 0xFF9B2C2C.toInt()
        val leftEdge = IntArray(40) { warmCream }
        val body = IntArray(120) { idx -> if (idx % 4 == 0) rustRed else warmCream }

        val palette = SpineAppearance.extractFromPixels(leftEdge, body, fallbackSeed = 7)

        assertFalse("Expected light base for warm cream cover", palette.isDarkBase)
        assertTrue(
            "Expected >= 4.5 contrast ratio on light spine",
            SpineAppearance.contrastRatio(palette.baseArgb, palette.textArgb) >= 4.5,
        )
    }

    @Test
    fun `midtone base color is nudged to guarantee readable contrast`() {
        val midOrange = 0xFF9C7B52.toInt()
        val palette = SpineAppearance.buildAccessiblePalette(midOrange, 0xFFE5C17B.toInt())

        assertTrue(
            "Expected adjusted midtone to clear 4.5 contrast ratio",
            SpineAppearance.contrastRatio(palette.baseArgb, palette.textArgb) >= 4.5,
        )
    }

    @Test
    fun `all fallback palettes satisfy readable contrast`() {
        for (seed in 0 until 20) {
            val palette = SpineAppearance.fallbackPalette(seed)
            assertTrue(
                "Fallback seed $seed failed contrast check",
                SpineAppearance.contrastRatio(palette.baseArgb, palette.textArgb) >= 4.5,
            )
        }
    }

    @Test
    fun `geometryFor stays within tactile editorial bounds and scales with file size`() {
        val book = sampleBook(id = "dune", title = "Dune", author = "Frank Herbert")
        val thin = SpineAppearance.geometryFor(book, fileSizeBytes = 120_000L)
        val thick = SpineAppearance.geometryFor(book, fileSizeBytes = 5_000_000L)

        assertTrue(thin.widthDp in 38..64)
        assertTrue(thick.widthDp in 38..64)
        assertTrue(thin.heightDp in 160..188)
        assertTrue("Expected larger book file to produce wider spine", thick.widthDp > thin.widthDp)
        assertEquals(thin.heightDp, thick.heightDp)
        assertEquals(thin.style, thick.style)
    }

    @Test
    fun `pageCount drives shelf and 3D spine width monotonically within stylish bounds`() {
        val novella = sampleBook(id = "short").copy(pageCount = 60)
        val standard = sampleBook(id = "mid").copy(pageCount = 350)
        val epic = sampleBook(id = "long").copy(pageCount = 900)
        val giant = sampleBook(id = "giant").copy(pageCount = 3000)

        val wNovella = SpineAppearance.geometryFor(novella).widthDp
        val wStandard = SpineAppearance.geometryFor(standard).widthDp
        val wEpic = SpineAppearance.geometryFor(epic).widthDp
        val wGiant = SpineAppearance.geometryFor(giant).widthDp

        assertEquals(38, wNovella)
        assertTrue("Expected standard book wider than novella ($wStandard vs $wNovella)", wStandard > wNovella)
        assertTrue("Expected epic wider than standard ($wEpic vs $wStandard)", wEpic > wStandard)
        assertEquals(64, wGiant)

        val dNovella = SpineAppearance.detailSpineWidthDp(novella)
        val dEpic = SpineAppearance.detailSpineWidthDp(epic)
        val dGiant = SpineAppearance.detailSpineWidthDp(giant)
        assertEquals(24, dNovella)
        assertTrue(dEpic in 25..44)
        assertEquals(44, dGiant)
    }

    @Test
    fun `estimatePagesFromXhtmlBytes produces realistic paperback estimates`() {
        assertEquals(null, EpubBookParser.estimatePagesFromXhtmlBytes(0L, 0))
        val novella = EpubBookParser.estimatePagesFromXhtmlBytes(285_000L, 12)!!
        val novel = EpubBookParser.estimatePagesFromXhtmlBytes(730_000L, 24)!!
        val epic = EpubBookParser.estimatePagesFromXhtmlBytes(2_000_000L, 60)!!

        assertTrue("Expected novella ~130 pages, got $novella", novella in 100..170)
        assertTrue("Expected novel ~340 pages, got $novel", novel in 280..420)
        assertTrue("Expected epic ~930 pages, got $epic", epic in 800..1100)

        val merged = mergeMetadata(BookMetadata(pageCount = null), BookMetadata(pageCount = 412))
        assertEquals(412, merged.pageCount)
    }

    @Test
    fun `formatAuthorInitials produces compact non-ellipsized labels`() {
        assertEquals("P.R.", SpineAppearance.formatAuthorInitials("Patrick Rothfuss"))
        assertEquals("G.M.", SpineAppearance.formatAuthorInitials("Gabriel García Márquez"))
        assertEquals("HOM", SpineAppearance.formatAuthorInitials("Homero"))
        assertEquals("A.W.", SpineAppearance.formatAuthorInitials("Andy Weir, Someone Else"))
        assertEquals("", SpineAppearance.formatAuthorInitials("Unknown author"))
        assertEquals("", SpineAppearance.formatAuthorInitials("   "))
    }

    @Test
    fun `formatMonogram skips articles and handles short titles`() {
        assertEquals("NV", SpineAppearance.formatMonogram("El nombre del viento"))
        assertEquals("DU", SpineAppearance.formatMonogram("Dune"))
        assertEquals("19", SpineAppearance.formatMonogram("1984"))
        assertEquals("LB", SpineAppearance.formatMonogram("Untitled book"))
    }

    @Test
    fun `snapInspectFace maps drag angles to expected faces`() {
        assertEquals(BookInspectFace.FRONT, snapInspectFace(0f))
        assertEquals(BookInspectFace.FRONT, snapInspectFace(15f))
        assertEquals(BookInspectFace.SPINE_3D, snapInspectFace(36f))
        assertEquals(BookInspectFace.SPINE_3D, snapInspectFace(90f))
        assertEquals(BookInspectFace.BACK, snapInspectFace(120f))
        assertEquals(BookInspectFace.BACK, snapInspectFace(180f))
    }

    @Test
    fun `generateBarcodePattern is deterministic and varies across ISBNs`() {
        val a1 = generateBarcodePattern("978-84-01-33720-8")
        val a2 = generateBarcodePattern("9788401337208")
        val b = generateBarcodePattern("978-84-97-59682-4")

        assertEquals(28, a1.size)
        assertEquals(a1, a2)
        assertNotEquals(a1, b)
        assertTrue(a1.all { it in 1..3 })
    }

    @Test
    fun `computeBook3DHinge keeps spine perpendicular to cover and continuous across 90 degrees`() {
        val coverW = 180f
        val spineW = 34f

        val front = computeBook3DHinge(0f, coverW, spineW)
        assertFalse(front.isBackHemisphere)
        assertEquals(0f, front.coverRotationY, 0.01f)
        assertEquals(-coverW / 2f, front.hingeOffsetFromCenter, 0.01f)
        assertTrue(front.showCover)
        assertFalse(front.showSpine)

        val angled = computeBook3DHinge(38f, coverW, spineW)
        assertFalse(angled.isBackHemisphere)
        assertEquals(90f, abs(angled.spineRotationY - angled.coverRotationY), 0.01f)
        assertTrue(angled.showCover)
        assertTrue(angled.showSpine)

        // Continuity across the 90-degree hemisphere transition: spine remains centered at 0°!
        val before90 = computeBook3DHinge(90f, coverW, spineW)
        val after90 = computeBook3DHinge(90.001f, coverW, spineW)
        assertEquals(0f, before90.spineRotationY, 0.05f)
        assertEquals(0f, after90.spineRotationY, 0.05f)
        // Before 90° spine sits left of hinge (+S/2); after 90° spine sits right of hinge (-S/2) -> identical screen span!
        assertEquals(spineW / 2f, before90.hingeOffsetFromCenter, 0.05f)
        assertEquals(-spineW / 2f, after90.hingeOffsetFromCenter, 0.05f)

        val back = computeBook3DHinge(180f, coverW, spineW)
        assertTrue(back.isBackHemisphere)
        assertEquals(0f, back.coverRotationY, 0.01f)
        assertEquals(coverW / 2f, back.hingeOffsetFromCenter, 0.01f)
        assertTrue(back.showCover)
        assertFalse(back.showSpine)
    }

    @Test
    fun `SpinePaletteCache encodes and decodes palettes cleanly`() {
        val original = SpineAppearance.fallbackPalette(3)
        val encoded = SpinePaletteCache.encodePalette(original)
        val decoded = SpinePaletteCache.decodePalette(encoded)

        assertNotNull(decoded)
        assertEquals(original.baseArgb, decoded!!.baseArgb)
        assertEquals(original.accentArgb, decoded.accentArgb)
        assertEquals(original.textArgb, decoded.textArgb)
        assertNull(SpinePaletteCache.decodePalette("invalid"))
    }
}
