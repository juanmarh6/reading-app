package com.example.readingapp.ui.reader

import com.example.readingapp.ReaderBookmark
import com.example.readingapp.ReaderHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.ExperimentalDecorator

class ReaderAnnotationsTest {
    private fun epubLocator(href: String, progression: Double, highlightText: String = "quote"): String =
        """{"href":"$href","type":"application/xhtml+xml","locations":{"totalProgression":$progression},"text":{"highlight":"$highlightText"}}"""

    private fun pdfLocator(pageOneBased: Int, progression: Double): String =
        """{"href":"sample.pdf","type":"application/pdf","locations":{"fragments":["page=$pageOneBased"],"totalProgression":$progression}}"""

    @Test
    fun colorAndStyleParsersFallBackSafely() {
        assertEquals(AnnotationColor.GREEN, AnnotationColor.fromId("GREEN"))
        assertEquals(AnnotationColor.YELLOW, AnnotationColor.fromId("unknown"))
        assertNull(AnnotationColor.fromIdOrNull(null))
        assertNull(AnnotationColor.fromIdOrNull(""))
        assertEquals(AnnotationColor.PURPLE, AnnotationColor.fromIdOrNull("purple"))

        assertEquals(AnnotationStyle.UNDERLINE, AnnotationStyle.fromId("underline"))
        assertEquals(AnnotationStyle.NOTE, AnnotationStyle.fromId("note"))
        assertEquals(AnnotationStyle.HIGHLIGHT, AnnotationStyle.fromId("other"))
    }

    @Test
    fun filterHighlightsSupportsCategoryAndColorFilters() {
        val h1 = ReaderHighlight("1", "b", epubLocator("c1.xhtml", 0.1), "Alpha", note = null, color = "yellow", style = "highlight")
        val h2 = ReaderHighlight("2", "b", epubLocator("c2.xhtml", 0.2), "Beta", note = "Thought", color = "green", style = "underline")
        val h3 = ReaderHighlight("3", "b", pdfLocator(4, 0.4), "", note = "PDF note", color = "blue", style = "note")
        val all = listOf(h1, h2, h3)

        assertEquals(listOf(h1, h2, h3), ReaderAnnotations.filterHighlights(all, AnnotationFilter.ALL))
        assertEquals(listOf(h1), ReaderAnnotations.filterHighlights(all, AnnotationFilter.HIGHLIGHTS))
        assertEquals(listOf(h2), ReaderAnnotations.filterHighlights(all, AnnotationFilter.UNDERLINES))
        assertEquals(listOf(h2, h3), ReaderAnnotations.filterHighlights(all, AnnotationFilter.WITH_NOTE))
        assertEquals(listOf(h2), ReaderAnnotations.filterHighlights(all, AnnotationFilter.WITH_NOTE, AnnotationColor.GREEN))
        assertTrue(ReaderAnnotations.filterHighlights(all, AnnotationFilter.HIGHLIGHTS, AnnotationColor.BLUE).isEmpty())
    }

    @Test
    fun highlightsForPdfPageMatchesExactPageFragmentOnly() {
        val page1 = ReaderHighlight("p1", "b", pdfLocator(1, 0.05), "", note = "First", color = "yellow", style = "note")
        val page10 = ReaderHighlight("p10", "b", pdfLocator(10, 0.5), "", note = "Tenth", color = "blue", style = "note")
        val epub = ReaderHighlight("e1", "b", epubLocator("c1.xhtml", 0.1), "Quote", note = null, color = "pink", style = "highlight")

        val matchedFirst = ReaderAnnotations.highlightsForPdfPage(listOf(page1, page10, epub), pageIndex = 0)
        assertEquals(listOf(page1), matchedFirst)

        val matchedTenth = ReaderAnnotations.highlightsForPdfPage(listOf(page1, page10, epub), pageIndex = 9)
        assertEquals(listOf(page10), matchedTenth)
    }

    @OptIn(ExperimentalDecorator::class)
    @Test
    fun toReadiumDecorationsMapsHighlightUnderlineSkipsPageNotesAndInvalidJson() {
        val items = listOf(
            ReaderHighlight("h1", "b", epubLocator("c1.xhtml", 0.1), "Quote 1", color = "yellow", style = "highlight"),
            ReaderHighlight("u1", "b", epubLocator("c1.xhtml", 0.2), "Quote 2", color = "blue", style = "underline"),
            ReaderHighlight("n1", "b", epubLocator("c1.xhtml", 0.3), "", note = "Standalone", color = "green", style = "note"),
            ReaderHighlight("bad", "b", "not-json", "Broken", color = "pink", style = "highlight"),
        )

        val decorations = ReaderAnnotations.toReadiumDecorations(items, activeHighlightId = "u1")
        assertEquals(2, decorations.size)

        val first = decorations[0]
        assertEquals("h1", first.id)
        assertTrue(first.style is Decoration.Style.Highlight)
        val firstStyle = first.style as Decoration.Style.Highlight
        assertEquals(AnnotationColor.YELLOW.decorationTint, firstStyle.tint)
        assertFalse(firstStyle.isActive)

        val second = decorations[1]
        assertEquals("u1", second.id)
        assertTrue(second.style is Decoration.Style.Underline)
        val secondStyle = second.style as Decoration.Style.Underline
        assertEquals(AnnotationColor.BLUE.decorationTint, secondStyle.tint)
        assertTrue(secondStyle.isActive)
    }

    @Test
    fun formatQuoteShareFormatsQuoteNoteAndAttributionCleanly() {
        val full = ReaderAnnotations.formatQuoteShare(
            quote = "En un lugar de la Mancha",
            note = "Inicio clásico",
            bookTitle = "Don Quijote",
            bookAuthor = "Cervantes",
        )
        assertEquals("«En un lugar de la Mancha»\n\nInicio clásico\n\n— Don Quijote — Cervantes", full)

        val unknownAuthor = ReaderAnnotations.formatQuoteShare(
            quote = "Solo cita",
            note = null,
            bookTitle = "Ensayo",
            bookAuthor = "Unknown author",
        )
        assertEquals("«Solo cita»\n\n— Ensayo", unknownAuthor)
    }

    @Test
    fun formatBookAnnotationsExportSortsByProgressionAndIncludesNotesAndBookmarks() {
        val lateHighlight = ReaderHighlight(
            id = "h2",
            bookId = "b",
            locatorJson = epubLocator("c2.xhtml", 0.8),
            selectedText = "Final thought",
            note = "Conclusion",
            color = "purple",
            style = "underline",
            chapterTitle = "Capítulo 2",
        )
        val earlyHighlight = ReaderHighlight(
            id = "h1",
            bookId = "b",
            locatorJson = epubLocator("c1.xhtml", 0.15),
            selectedText = "Opening line",
            note = null,
            color = "yellow",
            style = "highlight",
            chapterTitle = "Capítulo 1",
        )
        val bookmark = ReaderBookmark(
            bookId = "b",
            locatorJson = pdfLocator(3, 0.3),
            title = "Página 3 de 10",
            note = "Revisar tabla",
            color = "green",
        )

        val exported = ReaderAnnotations.formatBookAnnotationsExport(
            bookTitle = "Mi Libro",
            bookAuthor = "Autora",
            bookmarks = listOf(bookmark),
            highlights = listOf(lateHighlight, earlyHighlight),
        )

        assertTrue(exported.startsWith("# Mi Libro\n*Autora*"))
        assertTrue(exported.indexOf("Opening line") < exported.indexOf("Final thought"))
        assertTrue(exported.contains("### Capítulo 1 · 15% · Resaltado"))
        assertTrue(exported.contains("> Opening line"))
        assertTrue(exported.contains("### Capítulo 2 · 80% · Subrayado"))
        assertTrue(exported.contains("Conclusion"))
        assertTrue(exported.contains("## Marcadores"))
        assertTrue(exported.contains("- **Página 3 de 10** (30%)"))
        assertTrue(exported.contains("Revisar tabla"))
    }
}
