package com.example.readingapp.data.recommendations

import com.example.readingapp.Book

/** Canonical values persisted in [Book.userRating]. */
object BookRating {
    const val LIKED = 1
    const val NONE = 0
    const val DISLIKED = -1

    fun normalize(value: Int): Int = when {
        value > 0 -> LIKED
        value < 0 -> DISLIKED
        else -> NONE
    }
}

/** Aggregated annotation engagement for one book (bookmarks + highlights). */
data class BookEngagement(
    val bookmarkCount: Int = 0,
    val highlightCount: Int = 0,
) {
    val totalCount: Int get() = (bookmarkCount.coerceAtLeast(0) + highlightCount.coerceAtLeast(0))
}

/**
 * Explainable reason why a book (local or external) is being recommended.
 * Rendered into localized UI strings so recommendations never feel opaque.
 */
sealed interface RecommendationReason {
    /** Same author as one or more liked/read books in the library. */
    data class LikedAuthor(val author: String, val seedTitle: String? = null) : RecommendationReason

    /** Shares one or more subjects/genres with books the user enjoyed. */
    data class SharedSubject(val subject: String, val seedTitle: String? = null) : RecommendationReason

    /** Matches a liked/read book by language, era, or description keywords. */
    data class SimilarToBook(val seedTitle: String) : RecommendationReason

    /** Book is saved on the user's reading list with compatible signals. */
    data object SavedOnList : RecommendationReason

    /** Popular work in one of the user's preferred subjects (external discovery). */
    data class PopularInSubject(val subject: String) : RecommendationReason
}

/** One weighted affinity entry (author or subject) along with the strongest seed book that drove it. */
data class WeightedAffinity(
    val key: String,
    val displayName: String,
    val weight: Double,
    val bestSeedTitle: String?,
    val openLibraryKey: String? = null,
)

/**
 * Immutable local taste profile derived purely from the user's downloaded books,
 * reading progress, explicit likes/dislikes, saved status, and annotations.
 */
data class ReaderTasteProfile(
    val authorAffinities: Map<String, WeightedAffinity>,
    val subjectAffinities: Map<String, WeightedAffinity>,
    val keywordWeights: Map<String, Double>,
    val preferredLanguage: String?,
    val preferredDecade: Int?,
    val signalBookCount: Int,
    val fingerprint: String,
) {
    val hasSignals: Boolean
        get() = signalBookCount > 0 && (authorAffinities.values.any { it.weight > 0.0 } || subjectAffinities.values.any { it.weight > 0.0 })

    fun topPositiveAuthors(limit: Int = 3): List<WeightedAffinity> =
        authorAffinities.values
            .filter { it.weight > 0.3 }
            .sortedByDescending { it.weight }
            .take(limit)

    fun topPositiveSubjects(limit: Int = 4): List<WeightedAffinity> =
        subjectAffinities.values
            .filter { it.weight > 0.25 }
            .sortedByDescending { it.weight }
            .take(limit)

    companion object {
        val EMPTY = ReaderTasteProfile(
            authorAffinities = emptyMap(),
            subjectAffinities = emptyMap(),
            keywordWeights = emptyMap(),
            preferredLanguage = null,
            preferredDecade = null,
            signalBookCount = 0,
            fingerprint = "empty",
        )
    }
}

/** Behavior 1 output: an unread book already in the user's local library, ranked by taste fit. */
data class LocalRecommendation(
    val book: Book,
    val score: Double,
    val reason: RecommendationReason,
)

/** Behavior 2 output: an external book discovered via OpenLibrary, ready to search/download. */
data class ExternalRecommendation(
    val candidateKey: String,
    val title: String,
    val author: String,
    val workKey: String?,
    val coverId: Int?,
    val year: String?,
    val editionCount: Int,
    val subjects: List<String>,
    val score: Double,
    val reason: RecommendationReason,
)
