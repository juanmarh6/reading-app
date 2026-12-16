package com.example.readingapp

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomMigrationV6InstrumentedTest {
    @Test
    fun migratesV5BookRowsWithoutLosingLegacyPositionAndCreatesUsableBookmarks() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-v5-v6-${System.currentTimeMillis()}.db"
        context.deleteDatabase(databaseName)
        val path = context.getDatabasePath(databaseName)
        path.parentFile?.mkdirs()

        val fixture = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            fixture.execSQL(
                """CREATE TABLE books (
                    id TEXT NOT NULL PRIMARY KEY,
                    title TEXT NOT NULL,
                    author TEXT NOT NULL,
                    filePath TEXT NOT NULL,
                    format TEXT NOT NULL,
                    coverPath TEXT,
                    progress REAL NOT NULL,
                    currentPage INTEGER NOT NULL,
                    saved INTEGER NOT NULL,
                    importedAt INTEGER NOT NULL,
                    lastOpenedAt INTEGER,
                    isbn TEXT,
                    publisher TEXT,
                    description TEXT,
                    year TEXT,
                    readerOffset REAL
                )""".trimIndent()
            )
            fixture.execSQL(
                """INSERT INTO books (
                    id, title, author, filePath, format, coverPath, progress, currentPage,
                    saved, importedAt, lastOpenedAt, isbn, publisher, description, year, readerOffset
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""".trimIndent(),
                arrayOf<Any?>("legacy-id", "Legacy title", "Legacy author", "/private/legacy.epub", "epub", null,
                    .42, 3, 1, 100L, 200L, "9780000000001", "Legacy Press", "Description", "2001", .35)
            )
            fixture.version = 5
        } finally {
            fixture.close()
        }

        val database = Room.databaseBuilder(context, ReadingDatabase::class.java, databaseName)
            .addMigrations(ReadingDatabase.migration5To6, ReadingDatabase.migration6To7, ReadingDatabase.migration7To8)
            .build()
        try {
            val migrated = database.books().getById("legacy-id")!!
            assertEquals("Legacy title", migrated.title)
            assertEquals("Legacy author", migrated.author)
            assertEquals("/private/legacy.epub", migrated.filePath)
            assertEquals("epub", migrated.format)
            assertEquals(.42f, migrated.progress, .0001f)
            assertEquals(3, migrated.currentPage)
            assertEquals(.35f, migrated.readerOffset!!, .0001f)
            assertEquals("9780000000001", migrated.isbn)
            assertEquals("Legacy Press", migrated.publisher)
            assertEquals("Description", migrated.description)
            assertNull(migrated.readiumLocatorJson)
            assertTrue(database.books().observeBookmarks("legacy-id").first().isEmpty())

            val bookmark = ReaderBookmark("legacy-id", "{\"href\":\"chapter.xhtml\"}", "Legacy bookmark", 300L)
            database.books().putBookmark(bookmark)
            assertEquals(listOf(bookmark), database.books().observeBookmarks("legacy-id").first())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun migratesV6BookmarksPreservingRowsAndCreatesHighlightsTable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-v6-v7-${System.currentTimeMillis()}.db"
        context.deleteDatabase(databaseName)
        val path = context.getDatabasePath(databaseName)
        path.parentFile?.mkdirs()

        val fixture = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            fixture.execSQL(
                """CREATE TABLE books (
                    id TEXT NOT NULL PRIMARY KEY,
                    title TEXT NOT NULL,
                    author TEXT NOT NULL,
                    filePath TEXT NOT NULL,
                    format TEXT NOT NULL,
                    coverPath TEXT,
                    progress REAL NOT NULL,
                    currentPage INTEGER NOT NULL,
                    saved INTEGER NOT NULL,
                    importedAt INTEGER NOT NULL,
                    lastOpenedAt INTEGER,
                    isbn TEXT,
                    publisher TEXT,
                    description TEXT,
                    year TEXT,
                    readerOffset REAL,
                    readiumLocatorJson TEXT
                )""".trimIndent()
            )
            fixture.execSQL(
                """CREATE TABLE reader_bookmarks (
                    bookId TEXT NOT NULL,
                    locatorJson TEXT NOT NULL,
                    title TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    PRIMARY KEY(bookId, locatorJson),
                    FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )""".trimIndent()
            )
            fixture.execSQL("CREATE INDEX index_reader_bookmarks_bookId ON reader_bookmarks(bookId)")
            fixture.execSQL(
                """INSERT INTO books (
                    id, title, author, filePath, format, progress, currentPage, saved, importedAt
                ) VALUES ('book-v6', 'Book V6', 'Author', '/private/v6.epub', 'epub', 0.25, 1, 0, 100)"""
            )
            fixture.execSQL(
                """INSERT INTO reader_bookmarks (bookId, locatorJson, title, createdAt)
                VALUES ('book-v6', '{"href":"ch1.xhtml"}', 'Chapter 1', 250)"""
            )
            fixture.version = 6
        } finally {
            fixture.close()
        }

        val database = Room.databaseBuilder(context, ReadingDatabase::class.java, databaseName)
            .addMigrations(ReadingDatabase.migration6To7, ReadingDatabase.migration7To8)
            .build()
        try {
            val bookmarks = database.books().observeBookmarks("book-v6").first()
            assertEquals(1, bookmarks.size)
            assertEquals("Chapter 1", bookmarks.first().title)
            assertNull(bookmarks.first().note)
            assertNull(bookmarks.first().color)

            database.books().updateBookmark("book-v6", "{\"href\":\"ch1.xhtml\"}", "Intro", "Key passage", "blue")
            val updated = database.books().observeBookmarks("book-v6").first().first()
            assertEquals("Intro", updated.title)
            assertEquals("Key passage", updated.note)
            assertEquals("blue", updated.color)

            val highlight = ReaderHighlight(
                id = "hl-1",
                bookId = "book-v6",
                locatorJson = "{\"href\":\"ch1.xhtml\",\"type\":\"application/xhtml+xml\"}",
                selectedText = "Important quote",
                note = "Remember this",
                color = "green",
                style = "underline",
                chapterTitle = "Chapter 1",
                createdAt = 500L,
                updatedAt = 500L,
            )
            database.books().putHighlight(highlight)
            assertEquals(listOf(highlight), database.books().observeHighlights("book-v6").first())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }

    @Test
    fun migratesV7ToV8PreservingBooksAndCreatingDismissedRecommendations() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val databaseName = "migration-v7-v8-${System.currentTimeMillis()}.db"
        context.deleteDatabase(databaseName)
        val path = context.getDatabasePath(databaseName)
        path.parentFile?.mkdirs()

        val fixture = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            fixture.execSQL(
                """CREATE TABLE books (
                    id TEXT NOT NULL PRIMARY KEY,
                    title TEXT NOT NULL,
                    author TEXT NOT NULL,
                    filePath TEXT NOT NULL,
                    format TEXT NOT NULL,
                    coverPath TEXT,
                    progress REAL NOT NULL,
                    currentPage INTEGER NOT NULL,
                    saved INTEGER NOT NULL,
                    importedAt INTEGER NOT NULL,
                    lastOpenedAt INTEGER,
                    isbn TEXT,
                    publisher TEXT,
                    description TEXT,
                    year TEXT,
                    readerOffset REAL,
                    readiumLocatorJson TEXT
                )""".trimIndent()
            )
            fixture.execSQL(
                """CREATE TABLE reader_bookmarks (
                    bookId TEXT NOT NULL,
                    locatorJson TEXT NOT NULL,
                    title TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    note TEXT,
                    color TEXT,
                    PRIMARY KEY(bookId, locatorJson),
                    FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )""".trimIndent()
            )
            fixture.execSQL("CREATE INDEX index_reader_bookmarks_bookId ON reader_bookmarks(bookId)")
            fixture.execSQL(
                """CREATE TABLE reader_highlights (
                    id TEXT NOT NULL PRIMARY KEY,
                    bookId TEXT NOT NULL,
                    locatorJson TEXT NOT NULL,
                    selectedText TEXT NOT NULL,
                    note TEXT,
                    color TEXT NOT NULL,
                    style TEXT NOT NULL,
                    chapterTitle TEXT NOT NULL,
                    createdAt INTEGER NOT NULL,
                    updatedAt INTEGER NOT NULL,
                    FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE
                )""".trimIndent()
            )
            fixture.execSQL("CREATE INDEX index_reader_highlights_bookId ON reader_highlights(bookId)")
            fixture.execSQL(
                """INSERT INTO books (
                    id, title, author, filePath, format, progress, currentPage, saved, importedAt
                ) VALUES ('book-v7', 'Dune', 'Frank Herbert', '/private/dune.epub', 'epub', 1.0, 20, 1, 100)"""
            )
            fixture.version = 7
        } finally {
            fixture.close()
        }

        val database = Room.databaseBuilder(context, ReadingDatabase::class.java, databaseName)
            .addMigrations(ReadingDatabase.migration7To8)
            .build()
        try {
            val migrated = database.books().getById("book-v7")!!
            assertEquals("Dune", migrated.title)
            assertEquals(0, migrated.userRating)
            assertNull(migrated.ratedAt)
            assertNull(migrated.subjects)
            assertNull(migrated.language)

            database.books().updateRating("book-v7", 1, 999L)
            val rated = database.books().getById("book-v7")!!
            assertEquals(1, rated.userRating)
            assertEquals(999L, rated.ratedAt)

            val dismissed = DismissedRecommendation("/works/OL1W", "Ignored Book", "Some Author", 1234L)
            database.books().dismissRecommendation(dismissed)
            assertEquals(listOf(dismissed), database.books().observeDismissedRecommendations().first())
        } finally {
            database.close()
            context.deleteDatabase(databaseName)
        }
    }
}
