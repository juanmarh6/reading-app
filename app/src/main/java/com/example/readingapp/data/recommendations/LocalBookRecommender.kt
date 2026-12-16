package com.example.readingapp.data.recommendations

import com.example.readingapp.Book
import com.example.readingapp.ReadingStatus
import com.example.readingapp.readingStatus
import kotlin.math.abs

/**
 * Behavior 1 (100% offline): ranks unread books already downloaded in the user's
 * library according to how well they match [ReaderTasteProfile], with an
 * author-diversity pass and an explainable [RecommendationReason] per item.
 */
object LocalBookRecommender {

    private const val MAX_PER_AUTHOR = 2
    private const val MIN_SCORE_THRESHOLD = 0.25

    /**
     * Convenience overload that builds an unread-free local taste profile directly
     * from [books] and [engagementByBookId], preventing unread/saved candidates from
     * acting as their own recommendation seeds.
     */
    fun recommend(
        books: List<Book>,
        engagementByBookId: Map<String, BookEngagement> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 10,
    ): List<LocalRecommendation> {
        val localProfile = ReaderTasteProfileBuilder.build(
            books = books,
            engagementByBookId = engagementByBookId,
            nowMs = nowMs,
            includeUnreadSavedAsSeeds = false,
        )
        return recommend(books = books, profile = localProfile, limit = limit)
    }

    fun recommend(
        books: List<Book>,
        profile: ReaderTasteProfile,
        limit: Int = 10,
    ): List<LocalRecommendation> {
        if (books.isEmpty() || limit <= 0 || !profile.hasSignals) return emptyList()

        // Unread, unrated books in the library (saved or new).
        val candidates = books.filter { book ->
            val status = readingStatus(book)
            (status == ReadingStatus.NEW || status == ReadingStatus.SAVED) &&
                book.progress <= 0f &&
                BookRating.normalize(book.userRating) == BookRating.NONE
        }
        if (candidates.isEmpty()) return emptyList()

        val scored = candidates.mapNotNull { candidate ->
            scoreCandidate(candidate, profile)
        }.sortedWith(
            compareByDescending<LocalRecommendation> { it.score }
                .thenByDescending { it.book.saved }
                .thenByDescending { it.book.importedAt },
        )

        return applyAuthorDiversity(scored, limit)
    }

    private fun scoreCandidate(
        book: Book,
        profile: ReaderTasteProfile,
    ): LocalRecommendation? {
        var score = 0.0

        var bestAuthorMatch: WeightedAffinity? = null
        val authorKey = SubjectNormalizer.primaryAuthorKey(book.author)
        if (authorKey.isNotEmpty()) {
            val affinity = profile.authorAffinities[authorKey]
            if (affinity != null) {
                score += affinity.weight * 1.15
                if (affinity.weight > 0.0) {
                    bestAuthorMatch = affinity
                }
            }
        }

        var bestSubjectMatch: WeightedAffinity? = null
        var subjectScoreSum = 0.0
        val subjects = SubjectNormalizer.decodeSubjects(book.subjects)
        for (subject in subjects) {
            val key = SubjectNormalizer.normalizeKey(subject)
            val affinity = profile.subjectAffinities[key] ?: continue
            subjectScoreSum += affinity.weight * 0.85
            if (affinity.weight > 0.0 && (bestSubjectMatch == null || affinity.weight > bestSubjectMatch.weight)) {
                bestSubjectMatch = affinity
            }
        }
        // Cap runaway scores from books with huge subject lists.
        score += subjectScoreSum.coerceIn(-4.0, 5.0)

        // Description keyword overlap fallback (helps when subjects haven't been enriched yet)
        var keywordScore = 0.0
        val keywords = ReaderTasteProfileBuilder.extractKeywords(book.description)
        for (kw in keywords) {
            keywordScore += profile.keywordWeights[kw] ?: 0.0
        }
        score += keywordScore.coerceIn(-0.6, 1.2)

        // Mild language & publication era affinity
        val bookLang = SubjectNormalizer.normalizeLanguage(book.language)
        if (bookLang != null && bookLang == profile.preferredLanguage) {
            score += 0.25
        }
        val bookYear = SubjectNormalizer.parseYear(book.year)
        if (bookYear != null && profile.preferredDecade != null) {
            val decadeDiff = abs(((bookYear / 10) * 10) - profile.preferredDecade)
            if (decadeDiff <= 10) score += 0.2
            else if (decadeDiff <= 20) score += 0.1
        }

        // Small boost if the user explicitly saved this unread book to their list.
        if (book.saved && score > 0.0) {
            score += 0.35
        }

        // Require a genuine affinity signal (author, subject, or meaningful keyword overlap)
        val hasRealMatch = bestAuthorMatch != null || bestSubjectMatch != null || keywordScore >= 0.3
        if (!hasRealMatch || score < MIN_SCORE_THRESHOLD) return null

        val reason = chooseReason(
            bestAuthor = bestAuthorMatch,
            bestSubject = bestSubjectMatch,
            book = book,
        )
        return LocalRecommendation(book = book, score = score, reason = reason)
    }

    private fun chooseReason(
        bestAuthor: WeightedAffinity?,
        bestSubject: WeightedAffinity?,
        book: Book,
    ): RecommendationReason {
        val authorStrength = (bestAuthor?.weight ?: 0.0) * 1.15
        val subjectStrength = (bestSubject?.weight ?: 0.0) * 0.85
        return when {
            bestAuthor != null && authorStrength >= subjectStrength -> {
                RecommendationReason.LikedAuthor(
                    author = bestAuthor.displayName,
                    seedTitle = bestAuthor.bestSeedTitle,
                )
            }
            bestSubject != null -> {
                RecommendationReason.SharedSubject(
                    subject = bestSubject.displayName,
                    seedTitle = bestSubject.bestSeedTitle,
                )
            }
            book.saved -> RecommendationReason.SavedOnList
            else -> RecommendationReason.SimilarToBook(
                seedTitle = bestAuthor?.bestSeedTitle ?: bestSubject?.bestSeedTitle ?: book.title,
            )
        }
    }

    private fun applyAuthorDiversity(
        ranked: List<LocalRecommendation>,
        limit: Int,
    ): List<LocalRecommendation> {
        if (ranked.size <= 1) return ranked.take(limit)
        val selected = ArrayList<LocalRecommendation>(minOf(ranked.size, limit))
        val deferred = ArrayList<LocalRecommendation>()
        val authorCounts = HashMap<String, Int>()

        for (item in ranked) {
            val authorKey = SubjectNormalizer.primaryAuthorKey(item.book.author)
            val count = if (authorKey.isEmpty()) 0 else (authorCounts[authorKey] ?: 0)
            if (authorKey.isNotEmpty() && count >= MAX_PER_AUTHOR) {
                deferred.add(item)
            } else {
                selected.add(item)
                if (authorKey.isNotEmpty()) authorCounts[authorKey] = count + 1
                if (selected.size >= limit) return selected
            }
        }
        // Fill remaining slots if the user's library only has books from the same author.
        for (item in deferred) {
            if (selected.size >= limit) break
            selected.add(item)
        }
        return selected
    }
}
