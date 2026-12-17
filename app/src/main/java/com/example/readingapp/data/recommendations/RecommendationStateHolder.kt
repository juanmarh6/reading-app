package com.example.readingapp.data.recommendations

import android.graphics.Bitmap
import com.example.readingapp.Book
import com.example.readingapp.BookAnnotationCount
import com.example.readingapp.BookDao
import com.example.readingapp.BookMetadata
import com.example.readingapp.DismissedRecommendation
import com.example.readingapp.OpenLibraryMetadata
import com.example.readingapp.mergeMetadata
import com.example.readingapp.ui.components.CoverBitmapCache
import com.example.readingapp.ui.components.CoverBucket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ExternalRecommendationsStatus {
    NO_SIGNALS,
    LOADING,
    LOADED,
    EMPTY,
    ERROR,
}

data class RecommendationsUiState(
    val localRecommendations: List<LocalRecommendation> = emptyList(),
    val externalRecommendations: List<ExternalRecommendation> = emptyList(),
    val externalStatus: ExternalRecommendationsStatus = ExternalRecommendationsStatus.NO_SIGNALS,
    val hasTasteSignals: Boolean = false,
)

/**
 * Activity-surviving state holder coordinating both recommendation behaviors:
 *  - Behavior 1 (offline): recomputes [localRecommendations] instantaneously on every library/rating/annotation change.
 *  - Behavior 2 (online): fetches & caches OpenLibrary [externalRecommendations] when the taste profile changes,
 *    applies immediate local dismissal filtering, and gently backfills missing subjects on signal books.
 */
class RecommendationStateHolder(
    private val dao: BookDao,
    private val metadataService: OpenLibraryMetadata,
    private val scope: CoroutineScope,
    private val externalSource: ExternalRecommendationSource = OpenLibraryRecommendationClient(),
) {
    private val externalEngine = ExternalRecommendationEngine(externalSource)

    private val _uiState = MutableStateFlow(RecommendationsUiState())
    val uiState: StateFlow<RecommendationsUiState> = _uiState.asStateFlow()

    private var latestBooks: List<Book> = emptyList()
    private var latestProfile: ReaderTasteProfile = ReaderTasteProfile.EMPTY
    private var latestDismissedKeys: Set<String> = emptySet()
    private var lastFetchedFingerprint: String? = null
    private var rawExternalItems: List<ExternalRecommendation> = emptyList()
    private var fetchJob: Job? = null
    private var backfillJob: Job? = null
    private val attemptedBackfillIds = HashSet<String>()

    init {
        observeLibrarySignals()
    }

    private fun observeLibrarySignals() {
        scope.launch {
            combine(
                dao.observeAll(),
                dao.observeBookmarkCounts(),
                dao.observeHighlightCounts(),
                dao.observeDismissedRecommendations(),
            ) { books, bookmarkCounts, highlightCounts, dismissed ->
                Snapshot(books, bookmarkCounts, highlightCounts, dismissed)
            }.map { snap ->
                val engagement = buildEngagementMap(snap.bookmarkCounts, snap.highlightCounts)
                val externalProfile = ReaderTasteProfileBuilder.build(
                    books = snap.books,
                    engagementByBookId = engagement,
                    includeUnreadSavedAsSeeds = true,
                )
                val localRecs = LocalBookRecommender.recommend(
                    books = snap.books,
                    engagementByBookId = engagement,
                    limit = 10,
                )
                val dismissedKeys = snap.dismissed.mapTo(HashSet()) { it.candidateKey }
                ComputedSignals(snap.books, engagement, externalProfile, localRecs, dismissedKeys)
            }.flowOn(Dispatchers.Default).collect { computed ->
                latestBooks = computed.books
                latestProfile = computed.externalProfile
                latestDismissedKeys = computed.dismissedKeys

                val filteredExternal = filterExternalItems(rawExternalItems, computed.books, computed.dismissedKeys)
                val currentStatus = _uiState.value.externalStatus
                val nextStatus = when {
                    !computed.externalProfile.hasSignals -> ExternalRecommendationsStatus.NO_SIGNALS
                    currentStatus == ExternalRecommendationsStatus.LOADED && filteredExternal.isEmpty() ->
                        ExternalRecommendationsStatus.EMPTY
                    else -> currentStatus
                }

                _uiState.update {
                    it.copy(
                        localRecommendations = computed.localRecs,
                        externalRecommendations = if (computed.externalProfile.hasSignals) filteredExternal else emptyList(),
                        externalStatus = nextStatus,
                        hasTasteSignals = computed.externalProfile.hasSignals,
                    )
                }

                scheduleSubjectBackfillIfNeeded(computed.books, computed.engagement)

                if (!computed.externalProfile.hasSignals) {
                    fetchJob?.cancel()
                    lastFetchedFingerprint = null
                    rawExternalItems = emptyList()
                } else if (computed.externalProfile.fingerprint != lastFetchedFingerprint) {
                    scheduleExternalFetch(force = false)
                }
            }
        }
    }

    fun refreshExternal() {
        if (!latestProfile.hasSignals) return
        scheduleExternalFetch(force = true)
    }

    fun dismissExternal(item: ExternalRecommendation) {
        scope.launch {
            dao.dismissRecommendation(
                DismissedRecommendation(
                    candidateKey = item.candidateKey,
                    title = item.title,
                    author = item.author,
                ),
            )
        }
        // Optimistic UI removal so the card disappears immediately.
        rawExternalItems = rawExternalItems.filterNot { it.candidateKey == item.candidateKey }
        _uiState.update { state ->
            val remaining = state.externalRecommendations.filterNot { it.candidateKey == item.candidateKey }
            state.copy(
                externalRecommendations = remaining,
                externalStatus = if (remaining.isEmpty() && state.externalStatus == ExternalRecommendationsStatus.LOADED) {
                    ExternalRecommendationsStatus.EMPTY
                } else {
                    state.externalStatus
                },
            )
        }
    }

    suspend fun loadExternalCover(coverId: Int): Bitmap? {
        if (coverId <= 0) return null
        val key = CoverBitmapCache.catalogKey("ol-rec", coverId.toString(), CoverBucket.CARD)
        CoverBitmapCache.getCached(key)?.let { return it }
        val bytes = externalSource.fetchCoverBytes(coverId) ?: return null
        return CoverBitmapCache.decodeCatalog("ol-rec", coverId.toString(), bytes, CoverBucket.CARD)
    }

    private fun scheduleExternalFetch(force: Boolean) {
        val targetFingerprint = latestProfile.fingerprint
        if (!force && targetFingerprint == lastFetchedFingerprint) return

        fetchJob?.cancel()
        fetchJob = scope.launch {
            if (!force) delay(350L) // coalesce rapid changes (e.g. rating + backfill)
            val books = latestBooks
            val profile = latestProfile
            val dismissed = latestDismissedKeys
            if (!profile.hasSignals) return@launch

            _uiState.update {
                it.copy(
                    externalStatus = if (it.externalRecommendations.isEmpty()) {
                        ExternalRecommendationsStatus.LOADING
                    } else {
                        it.externalStatus
                    },
                )
            }

            try {
                val results = externalEngine.recommend(
                    libraryBooks = books,
                    profile = profile,
                    dismissedKeys = dismissed,
                    limit = 12,
                )
                lastFetchedFingerprint = profile.fingerprint
                rawExternalItems = results
                val filtered = filterExternalItems(results, latestBooks, latestDismissedKeys)
                _uiState.update {
                    it.copy(
                        externalRecommendations = filtered,
                        externalStatus = if (filtered.isEmpty()) {
                            ExternalRecommendationsStatus.EMPTY
                        } else {
                            ExternalRecommendationsStatus.LOADED
                        },
                    )
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                _uiState.update {
                    it.copy(
                        externalStatus = if (it.externalRecommendations.isNotEmpty()) {
                            ExternalRecommendationsStatus.LOADED
                        } else {
                            ExternalRecommendationsStatus.ERROR
                        },
                    )
                }
            }
        }
    }

    /**
     * Gently enriches up to 4 signal-bearing books that were imported before v0.7
     * and still lack subjects, unlocking genre-based recommendations automatically.
     */
    private fun scheduleSubjectBackfillIfNeeded(
        books: List<Book>,
        engagement: Map<String, BookEngagement>,
    ) {
        if (backfillJob?.isActive == true) return
        val candidates = books.filter { book ->
            book.id !in attemptedBackfillIds &&
                book.subjects.isNullOrBlank() &&
                book.title.isNotBlank() &&
                book.title != "Untitled book" &&
                ReaderTasteProfileBuilder.bookSignal(book, engagement[book.id] ?: BookEngagement()) > 0.0
        }.take(4)
        if (candidates.isEmpty()) return

        backfillJob = scope.launch {
            // Let initial home screen layout and bookshelf rendering finish smoothly first.
            delay(1_800L)
            for (book in candidates) {
                attemptedBackfillIds.add(book.id)
                try {
                    val remote = metadataService.enrich(book) ?: continue
                    val merged = mergeMetadata(
                        BookMetadata(
                            title = book.title,
                            author = book.author,
                            isbn = book.isbn,
                            coverUrl = book.coverPath,
                            publisher = book.publisher,
                            description = book.description,
                            year = book.year,
                            subjects = SubjectNormalizer.decodeSubjects(book.subjects),
                            language = book.language,
                            workKey = book.openLibraryWorkKey,
                            authorKey = book.openLibraryAuthorKey,
                        ),
                        remote,
                    )
                    val encodedSubjects = SubjectNormalizer.encodeSubjects(merged.subjects)
                    if (encodedSubjects != null || merged.language != null || merged.workKey != null || merged.authorKey != null) {
                        dao.enrich(
                            id = book.id,
                            title = merged.title ?: book.title,
                            author = merged.author ?: book.author,
                            isbn = merged.isbn,
                            publisher = merged.publisher,
                            description = merged.description,
                            year = merged.year,
                            coverPath = null,
                            subjects = encodedSubjects,
                            language = merged.language,
                            openLibraryWorkKey = merged.workKey,
                            openLibraryAuthorKey = merged.authorKey,
                        )
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    // Best-effort background enrichment; never disrupt UI.
                }
            }
        }
    }

    private fun filterExternalItems(
        items: List<ExternalRecommendation>,
        books: List<Book>,
        dismissedKeys: Set<String>,
    ): List<ExternalRecommendation> {
        if (items.isEmpty()) return emptyList()
        val libraryIndex = LibraryDuplicateIndex.from(books)
        val dismissedLower = dismissedKeys.mapTo(HashSet()) { it.lowercase() }
        return items.filter { item ->
            val taKey = SubjectNormalizer.titleAuthorKey(item.title, item.author)
            item.candidateKey.lowercase() !in dismissedLower &&
                taKey.lowercase() !in dismissedLower &&
                !libraryIndex.contains(
                    OpenLibraryCandidateWork(
                        workKey = item.workKey,
                        title = item.title,
                        author = item.author,
                        coverId = item.coverId,
                        year = item.year,
                        editionCount = item.editionCount,
                        subjects = item.subjects,
                        languages = emptySet(),
                    ),
                )
        }
    }

    private fun buildEngagementMap(
        bookmarks: List<BookAnnotationCount>,
        highlights: List<BookAnnotationCount>,
    ): Map<String, BookEngagement> {
        if (bookmarks.isEmpty() && highlights.isEmpty()) return emptyMap()
        val bmMap = bookmarks.associate { it.bookId to it.count }
        val hlMap = highlights.associate { it.bookId to it.count }
        val allIds = bmMap.keys + hlMap.keys
        return allIds.associateWith { id ->
            BookEngagement(
                bookmarkCount = bmMap[id] ?: 0,
                highlightCount = hlMap[id] ?: 0,
            )
        }
    }

    private data class Snapshot(
        val books: List<Book>,
        val bookmarkCounts: List<BookAnnotationCount>,
        val highlightCounts: List<BookAnnotationCount>,
        val dismissed: List<DismissedRecommendation>,
    )

    private data class ComputedSignals(
        val books: List<Book>,
        val engagement: Map<String, BookEngagement>,
        val externalProfile: ReaderTasteProfile,
        val localRecs: List<LocalRecommendation>,
        val dismissedKeys: Set<String>,
    )
}
