package com.example.readingapp

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.example.readingapp.data.catalog.CatalogProviderPreferences
import com.example.readingapp.data.catalog.CatalogProviderRegistry
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.LibgenDisclaimer
import com.example.readingapp.data.catalog.ZLibrarySession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Entity(tableName = "books")
data class Book(
    @PrimaryKey val id: String,
    val title: String,
    val author: String,
    val filePath: String,
    val format: String,
    val coverPath: String? = null,
    val progress: Float = 0f,
    val currentPage: Int = 0,
    val saved: Boolean = false,
    val importedAt: Long = System.currentTimeMillis(),
    val lastOpenedAt: Long? = null,
    val isbn: String? = null,
    val publisher: String? = null,
    val description: String? = null,
    val year: String? = null,
    val readerOffset: Float? = null,
    val readiumLocatorJson: String? = null,
    val userRating: Int = 0,
    val ratedAt: Long? = null,
    val subjects: String? = null,
    val language: String? = null,
    val openLibraryWorkKey: String? = null,
    val openLibraryAuthorKey: String? = null,
    val pageCount: Int? = null,
)

@Entity(tableName = "dismissed_recommendations")
data class DismissedRecommendation(
    @PrimaryKey val candidateKey: String,
    val title: String,
    val author: String,
    val dismissedAt: Long = System.currentTimeMillis(),
)

data class BookAnnotationCount(
    val bookId: String,
    val count: Int,
)

@Entity(tableName = "reader_bookmarks", primaryKeys = ["bookId", "locatorJson"], foreignKeys = [ForeignKey(entity = Book::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)], indices = [Index("bookId")])
data class ReaderBookmark(
    val bookId: String,
    val locatorJson: String,
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val note: String? = null,
    val color: String? = null,
)

@Entity(tableName = "reader_highlights", foreignKeys = [ForeignKey(entity = Book::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)], indices = [Index("bookId")])
data class ReaderHighlight(
    @PrimaryKey val id: String,
    val bookId: String,
    val locatorJson: String,
    val selectedText: String,
    val note: String? = null,
    val color: String = "yellow",
    val style: String = "highlight",
    val chapterTitle: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
)

@Dao interface BookDao {
    @Query("SELECT * FROM books ORDER BY title") fun observeAll(): Flow<List<Book>>
    @Query("SELECT * FROM books WHERE id = :id") suspend fun getById(id: String): Book?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(book: Book)
    @Query("DELETE FROM books WHERE id = :id") suspend fun deleteById(id: String)
    @Query("UPDATE books SET progress = :progress WHERE id = :id") suspend fun updateProgress(id: String, progress: Float)
    @Query("UPDATE books SET currentPage = :page WHERE id = :id") suspend fun updatePage(id: String, page: Int)
    @Query("UPDATE books SET currentPage = :chapter, readerOffset = :offset, progress = :progress WHERE id = :id AND :chapterCount > 0") suspend fun updateEpubPosition(id: String, chapter: Int, offset: Float, progress: Float, chapterCount: Int)
    @Query("UPDATE books SET readiumLocatorJson = :locatorJson, progress = :progress, currentPage = :page, readerOffset = :offset WHERE id = :id") suspend fun updateReadiumPosition(id: String, locatorJson: String, progress: Float, page: Int, offset: Float?)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putBookmark(bookmark: ReaderBookmark)
    @Query("SELECT * FROM reader_bookmarks WHERE bookId = :bookId ORDER BY createdAt DESC") fun observeBookmarks(bookId: String): Flow<List<ReaderBookmark>>
    @Query("UPDATE reader_bookmarks SET title = :title, note = :note, color = :color WHERE bookId = :bookId AND locatorJson = :locatorJson") suspend fun updateBookmark(bookId: String, locatorJson: String, title: String, note: String?, color: String?)
    @Query("DELETE FROM reader_bookmarks WHERE bookId = :bookId AND locatorJson = :locatorJson") suspend fun removeBookmark(bookId: String, locatorJson: String)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun putHighlight(highlight: ReaderHighlight)
    @Query("SELECT * FROM reader_highlights WHERE bookId = :bookId ORDER BY createdAt DESC") fun observeHighlights(bookId: String): Flow<List<ReaderHighlight>>
    @Query("UPDATE reader_highlights SET note = :note, color = :color, style = :style, updatedAt = :updatedAt WHERE id = :id") suspend fun updateHighlight(id: String, note: String?, color: String, style: String, updatedAt: Long = System.currentTimeMillis())
    @Query("DELETE FROM reader_highlights WHERE id = :id") suspend fun removeHighlight(id: String)
    @Query("UPDATE books SET saved = :saved WHERE id = :id") suspend fun setSaved(id: String, saved: Boolean)
    @Query("UPDATE books SET lastOpenedAt = :time WHERE id = :id") suspend fun markOpened(id: String, time: Long)
    @Query("UPDATE books SET userRating = :rating, ratedAt = :ratedAt WHERE id = :id") suspend fun updateRating(id: String, rating: Int, ratedAt: Long?)
    @Query("UPDATE books SET pageCount = :pageCount WHERE id = :id") suspend fun updatePageCount(id: String, pageCount: Int)
    @Query("SELECT bookId, COUNT(*) AS count FROM reader_bookmarks GROUP BY bookId") fun observeBookmarkCounts(): Flow<List<BookAnnotationCount>>
    @Query("SELECT bookId, COUNT(*) AS count FROM reader_highlights GROUP BY bookId") fun observeHighlightCounts(): Flow<List<BookAnnotationCount>>
    @Query("SELECT * FROM dismissed_recommendations ORDER BY dismissedAt DESC") fun observeDismissedRecommendations(): Flow<List<DismissedRecommendation>>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun dismissRecommendation(item: DismissedRecommendation)
    @Query("DELETE FROM dismissed_recommendations") suspend fun clearDismissedRecommendations()
    @Query("UPDATE books SET title = CASE WHEN title = '' OR title = 'Untitled book' THEN :title ELSE title END, author = CASE WHEN author = '' OR author = 'Unknown author' THEN :author ELSE author END, isbn = COALESCE(NULLIF(isbn, ''), :isbn), publisher = COALESCE(NULLIF(publisher, ''), :publisher), description = COALESCE(NULLIF(description, ''), :description), year = COALESCE(NULLIF(year, ''), :year), coverPath = COALESCE(NULLIF(coverPath, ''), :coverPath), subjects = COALESCE(NULLIF(subjects, ''), :subjects), language = COALESCE(NULLIF(language, ''), :language), openLibraryWorkKey = COALESCE(NULLIF(openLibraryWorkKey, ''), :openLibraryWorkKey), openLibraryAuthorKey = COALESCE(NULLIF(openLibraryAuthorKey, ''), :openLibraryAuthorKey), pageCount = COALESCE(NULLIF(pageCount, 0), :pageCount) WHERE id = :id")
    suspend fun enrich(
        id: String,
        title: String,
        author: String,
        isbn: String?,
        publisher: String?,
        description: String?,
        year: String?,
        coverPath: String?,
        subjects: String? = null,
        language: String? = null,
        openLibraryWorkKey: String? = null,
        openLibraryAuthorKey: String? = null,
        pageCount: Int? = null,
    )
}

@Database(entities = [Book::class, ReaderBookmark::class, ReaderHighlight::class, DismissedRecommendation::class], version = 9, exportSchema = false)
abstract class ReadingDatabase : RoomDatabase() {
    abstract fun books(): BookDao
    companion object {
        @Volatile private var instance: ReadingDatabase? = null
        private val migration1To2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE books ADD COLUMN currentPage INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val migration2To3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE books ADD COLUMN saved INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE books ADD COLUMN importedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE books ADD COLUMN lastOpenedAt INTEGER")
                database.execSQL("ALTER TABLE books ADD COLUMN isbn TEXT")
                database.execSQL("ALTER TABLE books ADD COLUMN publisher TEXT")
                database.execSQL("ALTER TABLE books ADD COLUMN description TEXT")
                database.execSQL("ALTER TABLE books ADD COLUMN year TEXT")
            }
        }
        private val migration3To4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Preserve imported book metadata. Older releases stored these placeholders as
                // ordinary title/author text, so translating/clearing them would lose user data.
            }
        }
        private val migration4To5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE books ADD COLUMN readerOffset REAL")
            }
        }
        internal val migration5To6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE books ADD COLUMN readiumLocatorJson TEXT")
                database.execSQL("CREATE TABLE IF NOT EXISTS reader_bookmarks (bookId TEXT NOT NULL, locatorJson TEXT NOT NULL, title TEXT NOT NULL, createdAt INTEGER NOT NULL, PRIMARY KEY(bookId, locatorJson), FOREIGN KEY(bookId) REFERENCES books(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                database.execSQL("CREATE INDEX IF NOT EXISTS index_reader_bookmarks_bookId ON reader_bookmarks(bookId)")
            }
        }
        internal val migration6To7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE reader_bookmarks ADD COLUMN note TEXT")
                database.execSQL("ALTER TABLE reader_bookmarks ADD COLUMN color TEXT")
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS reader_highlights (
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
                database.execSQL("CREATE INDEX IF NOT EXISTS index_reader_highlights_bookId ON reader_highlights(bookId)")
            }
        }
        internal val migration7To8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE books ADD COLUMN userRating INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE books ADD COLUMN ratedAt INTEGER")
                database.execSQL("ALTER TABLE books ADD COLUMN subjects TEXT")
                database.execSQL("ALTER TABLE books ADD COLUMN language TEXT")
                database.execSQL("ALTER TABLE books ADD COLUMN openLibraryWorkKey TEXT")
                database.execSQL("ALTER TABLE books ADD COLUMN openLibraryAuthorKey TEXT")
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS dismissed_recommendations (
                        candidateKey TEXT NOT NULL PRIMARY KEY,
                        title TEXT NOT NULL,
                        author TEXT NOT NULL,
                        dismissedAt INTEGER NOT NULL
                    )""".trimIndent()
                )
            }
        }
        internal val migration8To9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE books ADD COLUMN pageCount INTEGER")
            }
        }
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context, ReadingDatabase::class.java, "reading.db")
                .addMigrations(migration1To2, migration2To3, migration3To4, migration4To5, migration5To6, migration6To7, migration7To8, migration8To9).build().also { instance = it }
        }
    }
}

data class EpubPosition(val chapterIndex: Int, val itemFraction: Float, val progress: Float)

fun epubPosition(chapterIndex: Int, itemFraction: Float, chapterCount: Int): EpubPosition? {
    if (chapterCount <= 0) return null
    val index = chapterIndex.coerceIn(0, chapterCount - 1)
    val fraction = itemFraction.coerceIn(0f, 1f)
    val progress = if (chapterCount == 1) fraction else (index + fraction) / chapterCount
    return EpubPosition(index, fraction, progress.coerceIn(0f, 1f))
}

fun readiumProgress(format: String, totalProgression: Double?, resourceIndex: Int, progression: Double?, resourceCount: Int): Float {
    val total = totalProgression?.takeIf { it.isFinite() }
    val value = if (format == "epub" && total != null) total
    else if (total != null) total
    else if (resourceCount > 0) (resourceIndex.coerceIn(0, resourceCount - 1) + (progression?.takeIf { it.isFinite() } ?: 0.0).coerceIn(0.0, 1.0)) / resourceCount
    else 0.0
    return value.toFloat().coerceIn(0f, 1f)
}

fun isCurrentSearchRequest(requestToken: Long, latestToken: Long, requestQuery: String, latestQuery: String): Boolean =
    requestToken == latestToken && requestQuery == latestQuery

private val Context.preferences by preferencesDataStore("reader")
/**
 * Reader and app preferences backed by the single `reader` DataStore.
 *
 * The [Context] constructor keeps every production caller on that one store; the
 * internal [DataStore] constructor exists so persistence tests can drive the real
 * flow and setter against an isolated file-backed store instead of a fake.
 */
class ReaderPreferences internal constructor(private val dataStore: DataStore<Preferences>) {
    constructor(context: Context) : this(context.preferences)
    private val size = floatPreferencesKey("font_size")
    private val theme = stringPreferencesKey("reader_theme")
    private val family = stringPreferencesKey("font_family")
    private val lineHeight = floatPreferencesKey("line_height")
    private val pageMargin = floatPreferencesKey("page_margin")
    private val justified = booleanPreferencesKey("justified")
    private val keepScreenOn = booleanPreferencesKey("keep_screen_on")
    private val appThemeKey = stringPreferencesKey("app_theme")
    private val highContrastKey = booleanPreferencesKey("high_contrast")
    private val reduceMotionKey = booleanPreferencesKey("reduce_motion")
    private val layoutKey = stringPreferencesKey("library_layout")
    private val homeLayoutKey = stringPreferencesKey("home_layout")
    private val homeShelfModeKey = stringPreferencesKey("home_shelf_mode")
    private val hideFinishedKey = booleanPreferencesKey("hide_finished")
    private val sortRecentKey = booleanPreferencesKey("library_sort_recent")
    private val continuousKey = booleanPreferencesKey("continuous_scroll")
    private val orientationKey = stringPreferencesKey("reader_orientation")
    private val pdfNightModeKey = booleanPreferencesKey("pdf_night_mode")
    private val pdfHorizontalKey = booleanPreferencesKey("pdf_horizontal")
    private val teleprompterSpeedKey = floatPreferencesKey("teleprompter_speed")
    private val teleprompterTapPauseKey = booleanPreferencesKey("teleprompter_tap_pause")
    private val teleprompterDoubleTapResumeKey = booleanPreferencesKey("teleprompter_double_tap_resume")
    private val teleprompterSwipeResumeKey = booleanPreferencesKey("teleprompter_swipe_resume")
    private val teleprompterGuideKey = booleanPreferencesKey("teleprompter_guide")
    private val pageTurnAnimationKey = stringPreferencesKey("page_turn_animation")
    private val volumeKeyPageTurnKey = booleanPreferencesKey("volume_key_page_turn")
    private val lastHighlightColorKey = stringPreferencesKey("last_highlight_color")
    private val catalogProvidersKey = stringPreferencesKey("catalog_providers")
    private val libgenDisclaimerVersionKey = intPreferencesKey("libgen_disclaimer_version")
    private val libgenDisclaimerAcceptedAtKey = longPreferencesKey("libgen_disclaimer_accepted_at")
    private val zlibraryUserIdKey = stringPreferencesKey("zlibrary_user_id")
    private val zlibraryUserKeyKey = stringPreferencesKey("zlibrary_user_key")
    private val zlibraryEmailKey = stringPreferencesKey("zlibrary_email")
    private val zlibraryNameKey = stringPreferencesKey("zlibrary_name")
    private val zlibraryDomainKey = stringPreferencesKey("zlibrary_domain")
    private val zlibraryDownloadsTodayKey = intPreferencesKey("zlibrary_downloads_today")
    private val zlibraryDownloadsLimitKey = intPreferencesKey("zlibrary_downloads_limit")
    private val catalogDohEnabledKey = booleanPreferencesKey("catalog_doh_enabled")
    val appTheme = dataStore.data.map { it[appThemeKey] ?: "system" }.distinctUntilChanged()
    val highContrast = dataStore.data.map { it[highContrastKey] ?: false }.distinctUntilChanged()
    val reduceMotion = dataStore.data.map { it[reduceMotionKey] ?: false }.distinctUntilChanged()
    val libraryLayout = dataStore.data.map { it[layoutKey] ?: "grid" }.distinctUntilChanged()
    val homeLayout = dataStore.data.map { it[homeLayoutKey] ?: "covers" }.distinctUntilChanged()
    val homeShelfMode = dataStore.data.map { it[homeShelfModeKey] ?: "main" }.distinctUntilChanged()
    val hideFinished = dataStore.data.map { it[hideFinishedKey] ?: false }.distinctUntilChanged()
    val sortRecent = dataStore.data.map { it[sortRecentKey] ?: true }.distinctUntilChanged()
    val continuousScroll = dataStore.data.map { it[continuousKey] ?: true }.distinctUntilChanged()
    val readerOrientation = dataStore.data.map { it[orientationKey] ?: "auto" }.distinctUntilChanged()
    val pdfNightMode = dataStore.data.map { it[pdfNightModeKey] ?: false }.distinctUntilChanged()
    val pdfHorizontal = dataStore.data.map { it[pdfHorizontalKey] ?: false }.distinctUntilChanged()
    val catalogProviders = dataStore.data.map { CatalogProviderRegistry.decode(it[catalogProvidersKey]) }.distinctUntilChanged()
    val catalogDohEnabled = dataStore.data.map { it[catalogDohEnabledKey] ?: true }.distinctUntilChanged()
    val libgenDisclaimer: Flow<LibgenDisclaimer.Acceptance> = dataStore.data.map { prefs ->
        val version = prefs[libgenDisclaimerVersionKey] ?: 0
        val timestamp = prefs[libgenDisclaimerAcceptedAtKey]
        if (version > 0) LibgenDisclaimer.Acceptance(version, timestamp) else LibgenDisclaimer.NOT_ACCEPTED
    }.distinctUntilChanged()
    val zlibrarySession: Flow<ZLibrarySession> = dataStore.data.map { prefs ->
        val userId = prefs[zlibraryUserIdKey].orEmpty()
        val userKey = prefs[zlibraryUserKeyKey].orEmpty()
        if (userId.isBlank() || userKey.isBlank()) {
            ZLibrarySession.EMPTY
        } else {
            ZLibrarySession(
                userId = userId,
                userKey = userKey,
                email = prefs[zlibraryEmailKey].orEmpty(),
                name = prefs[zlibraryNameKey].orEmpty(),
                domain = prefs[zlibraryDomainKey],
                downloadsToday = prefs[zlibraryDownloadsTodayKey],
                downloadsLimit = prefs[zlibraryDownloadsLimitKey],
            )
        }
    }.distinctUntilChanged()
    val fontSize = dataStore.data.map { it[size] ?: 18f }.distinctUntilChanged()
    val readerTheme = dataStore.data.map { ReaderPalette.fromName(it[theme]) }.distinctUntilChanged()
    val fontFamily = dataStore.data.map { it[family] ?: "system" }.distinctUntilChanged()
    val lineHeightMultiplier = dataStore.data.map { it[lineHeight] ?: 1.55f }.distinctUntilChanged()
    val pageMarginDp = dataStore.data.map { it[pageMargin] ?: 18f }.distinctUntilChanged()
    val justifiedText = dataStore.data.map { it[justified] ?: false }.distinctUntilChanged()
    val keepScreenAwake = dataStore.data.map { it[keepScreenOn] ?: false }.distinctUntilChanged()

    /** Single consolidated reader snapshot so the reader observes DataStore once instead of 9+ separate flows. */
    val readerSettings: Flow<ReaderSettingsSnapshot> = dataStore.data.map { prefs ->
        val palette = ReaderPalette.entries.firstOrNull { it.name == prefs[theme] } ?: ReaderPalette.LIGHT
        ReaderSettingsSnapshot(
            fontSize = prefs[size] ?: 18f,
            palette = palette,
            fontFamily = prefs[family] ?: "system",
            lineHeightMultiplier = prefs[lineHeight] ?: 1.55f,
            pageMarginDp = prefs[pageMargin] ?: 18f,
            justifiedText = prefs[justified] ?: false,
            continuousScroll = prefs[continuousKey] ?: true,
            highContrast = prefs[highContrastKey] ?: false,
            reduceMotion = prefs[reduceMotionKey] ?: false,
            keepScreenAwake = prefs[keepScreenOn] ?: false,
            readerOrientation = prefs[orientationKey] ?: "auto",
            pdfNightMode = prefs[pdfNightModeKey] ?: false,
            pdfHorizontal = prefs[pdfHorizontalKey] ?: false,
            teleprompterSpeedDpPerSec = (prefs[teleprompterSpeedKey] ?: 36f).coerceIn(12f, 140f),
            teleprompterTapToPause = prefs[teleprompterTapPauseKey] ?: true,
            teleprompterDoubleTapToResume = prefs[teleprompterDoubleTapResumeKey] ?: true,
            teleprompterSwipeToResume = prefs[teleprompterSwipeResumeKey] ?: true,
            teleprompterGuideEnabled = prefs[teleprompterGuideKey] ?: true,
            pageTurnAnimation = prefs[pageTurnAnimationKey] ?: "curl",
            volumeKeyPageTurn = prefs[volumeKeyPageTurnKey] ?: false,
            lastHighlightColor = prefs[lastHighlightColorKey] ?: "yellow",
        )
    }.distinctUntilChanged()

    suspend fun setFontSize(value: Float) { dataStore.updateData { it.toMutablePreferences().apply { this[size] = value } } }
    suspend fun setReaderTheme(value: ReaderPalette) { dataStore.updateData { it.toMutablePreferences().apply { this[theme] = value.name } } }
    suspend fun setFontFamily(value: String) { dataStore.updateData { it.toMutablePreferences().apply { this[family] = value } } }
    suspend fun setLineHeight(value: Float) { dataStore.updateData { it.toMutablePreferences().apply { this[lineHeight] = value } } }
    suspend fun setPageMargin(value: Float) { dataStore.updateData { it.toMutablePreferences().apply { this[pageMargin] = value } } }
    suspend fun setJustified(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[justified] = value } } }
    suspend fun setKeepScreenOn(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[keepScreenOn] = value } } }
    suspend fun setAppTheme(value: String) { dataStore.updateData { it.toMutablePreferences().apply { this[appThemeKey] = value } } }
    suspend fun setHighContrast(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[highContrastKey] = value } } }
    suspend fun setReduceMotion(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[reduceMotionKey] = value } } }
    suspend fun setLibraryLayout(value: String) { dataStore.updateData { it.toMutablePreferences().apply { this[layoutKey] = value } } }
    suspend fun setHomeLayout(value: String) { dataStore.updateData { it.toMutablePreferences().apply { this[homeLayoutKey] = value } } }
    suspend fun setHomeShelfMode(value: String) { dataStore.updateData { it.toMutablePreferences().apply { this[homeShelfModeKey] = value } } }
    suspend fun setHideFinished(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[hideFinishedKey] = value } } }
    suspend fun setSortRecent(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[sortRecentKey] = value } } }
    suspend fun setContinuousScroll(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[continuousKey] = value } } }
    suspend fun setReaderOrientation(value: String) { dataStore.updateData { it.toMutablePreferences().apply { this[orientationKey] = value } } }
    suspend fun setPdfNightMode(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[pdfNightModeKey] = value } } }
    suspend fun setPdfHorizontal(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[pdfHorizontalKey] = value } } }
    suspend fun setTeleprompterSpeed(value: Float) { dataStore.updateData { it.toMutablePreferences().apply { this[teleprompterSpeedKey] = value.coerceIn(12f, 140f) } } }
    suspend fun setTeleprompterTapToPause(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[teleprompterTapPauseKey] = value } } }
    suspend fun setTeleprompterDoubleTapToResume(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[teleprompterDoubleTapResumeKey] = value } } }
    suspend fun setTeleprompterSwipeToResume(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[teleprompterSwipeResumeKey] = value } } }
    suspend fun setTeleprompterGuideEnabled(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[teleprompterGuideKey] = value } } }
    suspend fun setPageTurnAnimation(value: String) { dataStore.updateData { it.toMutablePreferences().apply { this[pageTurnAnimationKey] = value } } }
    suspend fun setVolumeKeyPageTurn(value: Boolean) { dataStore.updateData { it.toMutablePreferences().apply { this[volumeKeyPageTurnKey] = value } } }
    suspend fun setLastHighlightColor(value: String) { dataStore.updateData { it.toMutablePreferences().apply { this[lastHighlightColorKey] = value } } }
    suspend fun resetReadingTypography() {
        dataStore.updateData { stored ->
            stored.toMutablePreferences().apply {
                this[size] = 18f
                this[family] = "system"
                this[lineHeight] = 1.55f
                this[pageMargin] = 18f
                this[justified] = false
                this[continuousKey] = true
            }
        }
    }
    /**
     * Persists one user-desired provider toggle. The stored value is the registry-encoded
     * desired set, so a pending provider is remembered as intent only: nothing here
     * routes a search, and [CatalogProviderRegistry.decode] keeps operational
     * capability derived from the registry rather than from storage.
     */
    suspend fun setCatalogProviderEnabled(id: CatalogSourceId, enabled: Boolean) {
        dataStore.updateData { stored ->
            val desired = CatalogProviderPreferences.toggle(
                CatalogProviderRegistry.decode(stored[catalogProvidersKey]).desired,
                id,
                enabled,
            )
            stored.toMutablePreferences().apply { this[catalogProvidersKey] = CatalogProviderRegistry.encode(desired) }
        }
    }

    /** Records explicit user acceptance of the current LibGen responsibility disclaimer. */
    suspend fun acceptLibgenDisclaimer(timestampMs: Long = System.currentTimeMillis()) {
        dataStore.updateData { stored ->
            stored.toMutablePreferences().apply {
                this[libgenDisclaimerVersionKey] = LibgenDisclaimer.CURRENT_VERSION
                this[libgenDisclaimerAcceptedAtKey] = timestampMs
            }
        }
    }

    /** Revokes a prior LibGen disclaimer acceptance and clears its timestamp. */
    suspend fun revokeLibgenDisclaimer() {
        dataStore.updateData { stored ->
            stored.toMutablePreferences().apply {
                remove(libgenDisclaimerVersionKey)
                remove(libgenDisclaimerAcceptedAtKey)
            }
        }
    }

    /** Persists an authenticated Z-Library session (tokens + profile metadata; never stores passwords). */
    suspend fun saveZLibrarySession(session: ZLibrarySession) {
        dataStore.updateData { stored ->
            stored.toMutablePreferences().apply {
                this[zlibraryUserIdKey] = session.userId
                this[zlibraryUserKeyKey] = session.userKey
                this[zlibraryEmailKey] = session.email
                this[zlibraryNameKey] = session.name
                if (session.domain != null) this[zlibraryDomainKey] = session.domain else remove(zlibraryDomainKey)
                if (session.downloadsToday != null) this[zlibraryDownloadsTodayKey] = session.downloadsToday else remove(zlibraryDownloadsTodayKey)
                if (session.downloadsLimit != null) this[zlibraryDownloadsLimitKey] = session.downloadsLimit else remove(zlibraryDownloadsLimitKey)
            }
        }
    }

    /** Updates cached Z-Library daily download counters without touching auth tokens. */
    suspend fun updateZLibraryQuota(downloadsToday: Int, downloadsLimit: Int) {
        dataStore.updateData { stored ->
            stored.toMutablePreferences().apply {
                this[zlibraryDownloadsTodayKey] = downloadsToday
                this[zlibraryDownloadsLimitKey] = downloadsLimit
            }
        }
    }

    suspend fun setCatalogDohEnabled(enabled: Boolean) {
        dataStore.updateData { stored ->
            stored.toMutablePreferences().apply { this[catalogDohEnabledKey] = enabled }
        }
    }

    /** Clears stored Z-Library session tokens and profile metadata. */
    suspend fun clearZLibrarySession() {
        dataStore.updateData { stored ->
            stored.toMutablePreferences().apply {
                remove(zlibraryUserIdKey)
                remove(zlibraryUserKeyKey)
                remove(zlibraryEmailKey)
                remove(zlibraryNameKey)
                remove(zlibraryDomainKey)
                remove(zlibraryDownloadsTodayKey)
                remove(zlibraryDownloadsLimitKey)
            }
        }
    }
}

data class ReaderSettingsSnapshot(
    val fontSize: Float = 18f,
    val palette: ReaderPalette = ReaderPalette.LIGHT,
    val fontFamily: String = "system",
    val lineHeightMultiplier: Float = 1.55f,
    val pageMarginDp: Float = 18f,
    val justifiedText: Boolean = false,
    val continuousScroll: Boolean = true,
    val highContrast: Boolean = false,
    val reduceMotion: Boolean = false,
    val keepScreenAwake: Boolean = false,
    val readerOrientation: String = "auto",
    val pdfNightMode: Boolean = false,
    val pdfHorizontal: Boolean = false,
    val teleprompterSpeedDpPerSec: Float = 36f,
    val teleprompterTapToPause: Boolean = true,
    val teleprompterDoubleTapToResume: Boolean = true,
    val teleprompterSwipeToResume: Boolean = true,
    val teleprompterGuideEnabled: Boolean = true,
    val pageTurnAnimation: String = "curl",
    val volumeKeyPageTurn: Boolean = false,
    val lastHighlightColor: String = "yellow",
)

data class ReaderTheme(val background: Long, val foreground: Long)
enum class ReaderPalette(val colors: ReaderTheme) {
    LIGHT(ReaderTheme(0xFFFAF8F2, 0xFF201E1A)),
    SEPIA(ReaderTheme(0xFFF0E2C4, 0xFF342719)),
    DARK(ReaderTheme(0xFF252525, 0xFFE8E4DC)),
    AMOLED(ReaderTheme(0xFF000000, 0xFFF2F2F2));

    companion object {
        fun fromName(name: String?): ReaderTheme = entries.firstOrNull { it.name == name }?.colors ?: LIGHT.colors
    }
}

fun contrastRatio(theme: ReaderTheme): Double {
    fun luminance(color: Long): Double {
        fun channel(shift: Int): Double {
            val raw = ((color shr shift) and 0xFF).toDouble() / 255.0
            return if (raw <= 0.04045) raw / 12.92 else Math.pow((raw + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
    val a = luminance(theme.background); val b = luminance(theme.foreground)
    return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
}

data class CatalogMatch(val title: String, val author: String?, val isbn: String?, val coverId: Int?, val olid: String?)
fun chooseCatalogCandidate(title: String, author: String, isbn: String?, candidates: List<CatalogMatch>, exactIsbnCandidate: CatalogMatch? = null): CatalogMatch? {
    val requested = isbn?.let(::isbnForms).orEmpty()
    if (requested.isNotEmpty() && exactIsbnCandidate?.isbn?.let(::isbnForms)?.any(requested::contains) == true) return exactIsbnCandidate
    return selectConfidentCandidate(title, author, candidates)
}

fun isbnForms(value: String): Set<String> {
    val normalized = value.filter(Char::isLetterOrDigit).uppercase()
    val forms = mutableSetOf(normalized)
    if (normalized.length == 10) {
        val body = "978" + normalized.dropLast(1)
        val check = (10 - body.mapIndexed { index, c -> c.digitToInt() * if (index % 2 == 0) 1 else 3 }.sum() % 10) % 10
        forms += body + check
    } else if (normalized.length == 13 && normalized.startsWith("978")) {
        val body = normalized.drop(3).dropLast(1)
        val check = (11 - body.mapIndexed { index, c -> c.digitToInt() * (10 - index) }.sum() % 11) % 11
        forms += body + if (check == 10) "X" else check.toString()
    }
    return forms
}

fun selectConfidentCandidate(title: String, author: String, candidates: List<CatalogMatch>, threshold: Double = 0.68, margin: Double = 0.12): CatalogMatch? {
    fun tokens(value: String) = value.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().split(Regex("\\s+")).filter(String::isNotBlank).toSet()
    fun overlap(a: Set<String>, b: Set<String>) = if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size
    val ranked = candidates.map { candidate ->
        val titleScore = overlap(tokens(title), tokens(candidate.title))
        val authorScore = if (author.isBlank() || author == "Unknown author") 0.5 else overlap(tokens(author), tokens(candidate.author.orEmpty()))
        candidate to (titleScore * 0.72 + authorScore * 0.28)
    }.sortedByDescending { it.second }
    val best = ranked.firstOrNull() ?: return null
    val second = ranked.getOrNull(1)?.second ?: 0.0
    return best.first.takeIf { best.second >= threshold && best.second - second >= margin }
}

data class BookMetadata(
    val title: String? = null,
    val author: String? = null,
    val isbn: String? = null,
    val coverUrl: String? = null,
    val publisher: String? = null,
    val description: String? = null,
    val year: String? = null,
    val subjects: List<String> = emptyList(),
    val language: String? = null,
    val workKey: String? = null,
    val authorKey: String? = null,
    val pageCount: Int? = null,
)
data class EpubMetadata(
    val title: String,
    val author: String,
    val coverPath: String?,
    val isbn: String?,
    val subjects: List<String> = emptyList(),
    val language: String? = null,
    val pageCount: Int? = null,
)

fun mergeMetadata(local: BookMetadata, remote: BookMetadata): BookMetadata = BookMetadata(
    title = local.title?.takeIf { it.isNotBlank() && it != "Untitled book" } ?: remote.title,
    author = local.author?.takeIf { it.isNotBlank() && it != "Unknown author" } ?: remote.author,
    isbn = local.isbn ?: remote.isbn,
    coverUrl = local.coverUrl ?: remote.coverUrl,
    publisher = local.publisher ?: remote.publisher,
    description = local.description ?: remote.description,
    year = local.year ?: remote.year,
    subjects = local.subjects.ifEmpty { remote.subjects },
    language = local.language ?: remote.language,
    workKey = local.workKey ?: remote.workKey,
    authorKey = local.authorKey ?: remote.authorKey,
    pageCount = local.pageCount?.takeIf { it > 0 } ?: remote.pageCount?.takeIf { it > 0 },
)

enum class ReadingStatus { FINISHED, READING, SAVED, NEW }
fun readingStatus(book: Book): ReadingStatus = when {
    book.progress >= 1f || (book.format == "pdf" && book.progress >= 0.99f) -> ReadingStatus.FINISHED
    book.progress > 0f -> ReadingStatus.READING
    book.saved -> ReadingStatus.SAVED
    else -> ReadingStatus.NEW
}
