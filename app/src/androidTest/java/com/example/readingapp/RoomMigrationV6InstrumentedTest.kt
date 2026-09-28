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
            .addMigrations(ReadingDatabase.migration5To6)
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
}
