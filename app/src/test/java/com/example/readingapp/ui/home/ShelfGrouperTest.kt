package com.example.readingapp.ui.home

import com.example.readingapp.Book
import com.example.readingapp.ui.detail.BookInspectFace
import com.example.readingapp.ui.detail.snapInspectFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfGrouperTest {

    private fun book(
        id: String,
        title: String = "Libro $id",
        format: String = "epub",
        subjects: String? = null,
        pageCount: Int? = null,
        saved: Boolean = false,
        progress: Float = 0f,
    ) = Book(
        id = id,
        title = title,
        author = "Autor $id",
        filePath = "/tmp/$id.$format",
        format = format,
        subjects = subjects,
        pageCount = pageCount,
        saved = saved,
        progress = progress,
    )

    @Test
    fun `groupByGenre classifies bilingual subjects into canonical shelves and places uncategorized last`() {
        val books = listOf(
            book("1", subjects = "Epic fantasy|Magic"),
            book("2", subjects = "Fantasía|Dragones"),
            book("3", subjects = "Science fiction|Space opera"),
            book("4", subjects = "Stoicism|Philosophy"),
            book("5", subjects = "Arquitectura"),
            book("6", subjects = null),
        )

        val groups = ShelfGrouper.groupByGenre(books)

        assertEquals(GenreBucketKey.FANTASY, groups.first().bucket)
        assertEquals(2, groups.first().books.size)
        assertTrue(groups.any { it.bucket == GenreBucketKey.SCIFI && it.books.size == 1 })
        assertTrue(groups.any { it.bucket == GenreBucketKey.PHILOSOPHY_ESSAY && it.books.size == 1 })
        assertTrue(groups.any { it.bucket == GenreBucketKey.CUSTOM && it.customLabel == "Arquitectura" })
        assertEquals(GenreBucketKey.UNCATEGORIZED, groups.last().bucket)
    }

    @Test
    fun `groupByType separates length tiers, formats, saved, and finished cleanly`() {
        val books = listOf(
            book("short", format = "epub", pageCount = 140),
            book("medium", format = "epub", pageCount = 320, saved = true),
            book("long", format = "pdf", pageCount = 650, progress = 1f),
        )

        val groups = ShelfGrouper.groupByType(books)
        val kinds = groups.map { it.kind }

        assertTrue(TypeShelfKind.SHORT_READS in kinds)
        assertTrue(TypeShelfKind.MEDIUM_READS in kinds)
        assertTrue(TypeShelfKind.LONG_READS in kinds)
        assertTrue(TypeShelfKind.EPUB in kinds)
        assertTrue(TypeShelfKind.PDF in kinds)
        assertTrue(TypeShelfKind.SAVED in kinds)
        assertTrue(TypeShelfKind.FINISHED in kinds)
    }

    @Test
    fun `snapInspectFace respects fast horizontal flick velocity across 360 degrees`() {
        assertEquals(BookInspectFace.SPINE_3D, snapInspectFace(12f, velocityPxPerSec = 1_200f))
        assertEquals(BookInspectFace.BACK, snapInspectFace(60f, velocityPxPerSec = 1_200f))
        assertEquals(BookInspectFace.PAGES_3D, snapInspectFace(200f, velocityPxPerSec = 1_200f))
        assertEquals(BookInspectFace.PAGES_3D, snapInspectFace(5f, velocityPxPerSec = -1_200f))
        assertEquals(BookInspectFace.SPINE_3D, snapInspectFace(150f, velocityPxPerSec = -1_200f))
        assertEquals(BookInspectFace.FRONT, snapInspectFace(50f, velocityPxPerSec = -1_200f))
    }
}
