package com.example.readingapp

import org.junit.Assert.assertEquals
import org.junit.Test

class BookLogicTest {
    @Test fun progressAndSavedFlagDetermineStatus() {
        assertEquals(ReadingStatus.NEW, readingStatus(book()))
        assertEquals(ReadingStatus.SAVED, readingStatus(book(saved = true)))
        assertEquals(ReadingStatus.READING, readingStatus(book(progress = .4f, saved = true)))
        assertEquals(ReadingStatus.FINISHED, readingStatus(book(progress = 1f)))
        assertEquals(ReadingStatus.FINISHED, readingStatus(book(format = "pdf", progress = .99f)))
    }

    @Test fun localMetadataWinsAndRemoteFillsMissingFields() {
        val merged = mergeMetadata(BookMetadata(title = "Local", author = ""), BookMetadata(title = "Remote", author = "Author", publisher = "Press"))
        assertEquals("Local", merged.title)
        assertEquals("Author", merged.author)
        assertEquals("Press", merged.publisher)
    }

    @Test fun readerPalettesHaveReadableContrastAndUnknownValueUsesSafeDefault() {
        ReaderPalette.entries.forEach { org.junit.Assert.assertTrue(contrastRatio(it.colors) >= 4.5) }
        assertEquals(ReaderPalette.LIGHT.colors, ReaderPalette.fromName("unknown"))
    }

    @Test fun candidateSelectionRejectsAmbiguousResultsAndKeepsConfidentMatch() {
        val confident = CatalogMatch("The Left Hand of Darkness", "Ursula K. Le Guin", "9780441478125", 31, "OL1")
        assertEquals(confident, selectConfidentCandidate(confident.title, confident.author!!, listOf(confident)))
        assertEquals(null, selectConfidentCandidate("Dune", "Frank Herbert", listOf(
            CatalogMatch("Dune", "Frank Herbert", null, 1, "OL2"),
            CatalogMatch("Dune", "Frank Herbert", null, 2, "OL3")
        )))
        assertEquals(null, selectConfidentCandidate("Different Book", "Different Author", listOf(confident)))
    }

    @Test fun exactIsbnCandidateTakesPriorityOnlyWhenItsIsbnMatches() {
        val requested = CatalogMatch("Edition title", "Author", "978-0-441-47812-5", 1, "OL1")
        val unrelated = CatalogMatch("Unrelated", "Other", "9780000000000", 2, "OL2")
        assertEquals(requested, chooseCatalogCandidate("Other title", "Other author", "9780441478125", listOf(unrelated), requested))
        assertEquals(null, chooseCatalogCandidate("Other title", "Other author", "9780441478125", listOf(unrelated), unrelated))
    }

    @Test fun exactIsbnAcceptsEquivalentTenAndThirteenDigitForms() {
        assertEquals(true, isbnForms("0-306-40615-2").contains("9780306406157"))
        assertEquals(true, isbnForms("9780306406157").contains("0306406152"))
        val unrelated = CatalogMatch("Unrelated", "Other", "9780000000000", 2, "OL2")
        val edition = CatalogMatch("Edition title", "Author", "0-306-40615-2", 1, "OL1")
        assertEquals(edition, chooseCatalogCandidate("Other", "Other", "9780306406157", listOf(unrelated), edition))
    }

    @Test fun epubProgressMapsChapterAndWithinChapterOffsetIncludingSingleChapter() {
        assertEquals(EpubPosition(0, 0f, 0f), epubPosition(0, 0f, 3))
        assertEquals(EpubPosition(1, .5f, .5f), epubPosition(1, .5f, 3))
        assertEquals(EpubPosition(2, 1f, 1f), epubPosition(99, 2f, 3))
        assertEquals(EpubPosition(0, .5f, .5f), epubPosition(0, .5f, 1))
        assertEquals(EpubPosition(0, 1f, 1f), epubPosition(0, 1f, 1))
        assertEquals(null, epubPosition(0, .5f, 0))
    }

    @Test fun readiumTotalProgressionWinsOverUnequalSpineResourceApproximation() {
        assertEquals(.73f, readiumProgress("epub", .73, 0, .95, 5), .0001f)
        assertEquals(.39f, readiumProgress("epub", null, 1, .95, 5), .0001f)
        assertEquals(0f, readiumProgress("pdf", null, 0, null, 0), .0001f)
        assertEquals(0f, readiumProgress("pdf", 0.0, 0, null, 1), .0001f)
    }

    @Test fun staleSearchRequestsCannotMutateNewQueryResults() {
        assertEquals(true, isCurrentSearchRequest(2, 2, "new", "new"))
        assertEquals(false, isCurrentSearchRequest(1, 2, "old", "new"))
        assertEquals(false, isCurrentSearchRequest(2, 2, "old", "new"))
    }

    private fun book(progress: Float = 0f, saved: Boolean = false, format: String = "epub") =
        Book("id", "Title", "Author", "/book", format, progress = progress, saved = saved)
}
