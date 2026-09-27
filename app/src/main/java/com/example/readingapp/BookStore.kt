package com.example.readingapp

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "books")
data class Book(@PrimaryKey val id: String, val title: String, val author: String, val filePath: String, val format: String, val coverPath: String? = null, val progress: Float = 0f, val currentPage: Int = 0)

@Dao interface BookDao {
    @Query("SELECT * FROM books ORDER BY title") fun observeAll(): Flow<List<Book>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(book: Book)
    @Query("UPDATE books SET progress = :progress WHERE id = :id") suspend fun updateProgress(id: String, progress: Float)
    @Query("UPDATE books SET currentPage = :page WHERE id = :id") suspend fun updatePage(id: String, page: Int)
}

@Database(entities = [Book::class], version = 2, exportSchema = false)
abstract class ReadingDatabase : RoomDatabase() {
    abstract fun books(): BookDao
    companion object {
        @Volatile private var instance: ReadingDatabase? = null
        private val migration1To2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE books ADD COLUMN currentPage INTEGER NOT NULL DEFAULT 0")
            }
        }
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context, ReadingDatabase::class.java, "reading.db")
                .addMigrations(migration1To2).build().also { instance = it }
        }
    }
}

private val Context.preferences by preferencesDataStore("reader")
class ReaderPreferences(private val context: Context) {
    private val size = floatPreferencesKey("font_size")
    val fontSize = context.preferences.data.map { it[size] ?: 18f }
    suspend fun setFontSize(value: Float) { context.preferences.updateData { it.toMutablePreferences().apply { this[size] = value } } }
}

/** Integration seam for a future opt-in metadata provider; no network service is assumed by the MVP. */
interface MetadataProvider {
    suspend fun search(title: String, author: String?): List<BookMetadata>
}
data class BookMetadata(val title: String, val author: String, val coverUrl: String? = null)
