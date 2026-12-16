package com.example.readingapp.data.recommendations

import com.example.readingapp.Book
import com.example.readingapp.ReadingStatus
import com.example.readingapp.readingStatus
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Builds a deterministic, on-device [ReaderTasteProfile] from the user's library,
 * explicit ratings, reading progress, saved list, and annotation engagement.
 */
object ReaderTasteProfileBuilder {

    private const val STALE_ABANDON_WINDOW_MS = 14L * 24 * 60 * 60 * 1000L
    private const val MIN_KEYWORD_LENGTH = 5

    private val STOPWORDS = setOf(
        // Spanish common stopwords
        "sobre", "entre", "desde", "hasta", "cuando", "donde", "quien", "quienes", "porque",
        "aunque", "mientras", "tambien", "siempre", "nunca", "despues", "antes", "durante",
        "historia", "novela", "libro", "mundo", "tiempo", "vidas", "todos", "todas", "tiene",
        "puede", "hacer", "parte", "primera", "primer", "nueva", "nuevo", "grande", "grandes",
        "mismo", "misma", "otros", "otras", "ellos", "ellas", "estas", "estos", "aquel", "aquella",
        // English common stopwords
        "about", "after", "again", "against", "because", "before", "being", "between", "could",
        "every", "first", "found", "great", "however", "never", "other", "people", "should",
        "since", "still", "story", "novel", "world", "their", "there", "these", "thing", "think",
        "those", "through", "under", "until", "where", "which", "while", "would", "years", "young",
    )

    /**
     * Computes the signed taste signal contributed by a single [book].
     *
     * Positive signals come from explicit likes, finishing, deep reading progress,
     * saving to the reading list, and bookmarks/highlights.
     * Negative signals come from explicit dislikes and a mild penalty for long-stalled,
     * barely-started books that were neither saved nor rated.
     */
    fun bookSignal(
        book: Book,
        engagement: BookEngagement = BookEngagement(),
        nowMs: Long = System.currentTimeMillis(),
        includeUnreadSaved: Boolean = true,
    ): Double {
        val rating = BookRating.normalize(book.userRating)
        val status = readingStatus(book)
        val engagementBonus = min(0.5, engagement.bookmarkCount * 0.12 + engagement.highlightCount * 0.10)

        if (rating == BookRating.DISLIKED) {
            return -2.6
        }

        var signal = 0.0
        if (rating == BookRating.LIKED) {
            signal += 3.0
        }

        when {
            status == ReadingStatus.FINISHED -> {
                signal += if (rating == BookRating.LIKED) 0.6 else 1.5
            }
            book.progress >= 0.45f -> {
                signal += if (rating == BookRating.LIKED) 0.35 else 0.9
            }
            book.progress >= 0.20f -> {
                signal += if (rating == BookRating.LIKED) 0.15 else 0.35
            }
            book.progress > 0.01f && book.progress <= 0.18f && rating == BookRating.NONE && !book.saved -> {
                val lastOpened = book.lastOpenedAt
                if (lastOpened != null && nowMs - lastOpened >= STALE_ABANDON_WINDOW_MS) {
                    signal -= 0.4
                }
            }
        }

        if (book.saved && (includeUnreadSaved || book.progress > 0f || rating != BookRating.NONE)) {
            signal += if (rating == BookRating.LIKED) 0.2 else 0.6
        }

        if (signal >= 0.0 && engagementBonus > 0.0) {
            signal += engagementBonus
        }

        return signal
    }

    fun build(
        books: List<Book>,
        engagementByBookId: Map<String, BookEngagement> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        includeUnreadSavedAsSeeds: Boolean = true,
    ): ReaderTasteProfile {
        if (books.isEmpty()) return ReaderTasteProfile.EMPTY

        data class MutableAccumulator(
            var displayName: String,
            var weight: Double = 0.0,
            var bestSeedScore: Double = Double.NEGATIVE_INFINITY,
            var bestSeedTitle: String? = null,
            var openLibraryKey: String? = null,
        )

        val authors = LinkedHashMap<String, MutableAccumulator>()
        val subjects = LinkedHashMap<String, MutableAccumulator>()
        val keywords = LinkedHashMap<String, Double>()
        val languageWeights = LinkedHashMap<String, Double>()
        val decadeWeights = LinkedHashMap<Int, Double>()
        var signalBookCount = 0

        val fingerprintParts = ArrayList<String>()

        for (book in books) {
            val engagement = engagementByBookId[book.id] ?: BookEngagement()
            val signal = bookSignal(book, engagement, nowMs, includeUnreadSaved = includeUnreadSavedAsSeeds)
            if (abs(signal) < 0.05) continue

            signalBookCount++
            val seedTitle = book.title.takeIf { it.isNotBlank() && it != "Untitled book" }

            // Author affinity
            val authorKey = SubjectNormalizer.primaryAuthorKey(book.author)
            if (authorKey.isNotEmpty()) {
                val displayAuthor = SubjectNormalizer.displayAuthorName(book.author)
                val acc = authors.getOrPut(authorKey) {
                    MutableAccumulator(
                        displayName = displayAuthor,
                        openLibraryKey = book.openLibraryAuthorKey,
                    )
                }
                acc.weight += signal
                if (acc.openLibraryKey == null && !book.openLibraryAuthorKey.isNullOrBlank()) {
                    acc.openLibraryKey = book.openLibraryAuthorKey
                }
                if (signal > 0.0 && signal > acc.bestSeedScore && seedTitle != null) {
                    acc.bestSeedScore = signal
                    acc.bestSeedTitle = seedTitle
                }
            }

            // Subject affinities
            val bookSubjects = SubjectNormalizer.decodeSubjects(book.subjects)
            if (bookSubjects.isNotEmpty()) {
                // Slightly dampen books with many tags so one 12-tag book doesn't drown out focused books.
                val perSubjectFactor = 1.0 / kotlin.math.sqrt(bookSubjects.size.coerceAtLeast(1).toDouble())
                for (subject in bookSubjects) {
                    val subjectKey = SubjectNormalizer.normalizeKey(subject)
                    if (subjectKey.isEmpty()) continue
                    val acc = subjects.getOrPut(subjectKey) { MutableAccumulator(displayName = subject) }
                    acc.weight += signal * perSubjectFactor
                    if (signal > 0.0 && signal > acc.bestSeedScore && seedTitle != null) {
                        acc.bestSeedScore = signal
                        acc.bestSeedTitle = seedTitle
                    }
                }
            }

            // Description keywords fallback (useful when books haven't been enriched with subjects yet)
            val descriptionTokens = extractKeywords(book.description)
            if (descriptionTokens.isNotEmpty()) {
                val factor = (signal * 0.15) / kotlin.math.sqrt(descriptionTokens.size.toDouble())
                for (token in descriptionTokens) {
                    keywords[token] = (keywords[token] ?: 0.0) + factor
                }
            }

            // Language & era preference (positive signals only)
            if (signal > 0.0) {
                SubjectNormalizer.normalizeLanguage(book.language)?.let { lang ->
                    languageWeights[lang] = (languageWeights[lang] ?: 0.0) + signal
                }
                SubjectNormalizer.parseYear(book.year)?.let { year ->
                    val decade = (year / 10) * 10
                    decadeWeights[decade] = (decadeWeights[decade] ?: 0.0) + signal
                }
            }

            fingerprintParts.add(
                "${book.id}:${(signal * 10).roundToInt()}:${book.subjects.orEmpty().hashCode()}:${book.language.orEmpty()}",
            )
        }

        if (signalBookCount == 0) return ReaderTasteProfile.EMPTY

        val authorMap = authors.mapValues { (key, acc) ->
            WeightedAffinity(
                key = key,
                displayName = acc.displayName,
                weight = acc.weight,
                bestSeedTitle = acc.bestSeedTitle,
                openLibraryKey = acc.openLibraryKey,
            )
        }
        val subjectMap = subjects.mapValues { (key, acc) ->
            WeightedAffinity(
                key = key,
                displayName = acc.displayName,
                weight = acc.weight,
                bestSeedTitle = acc.bestSeedTitle,
            )
        }

        val preferredLanguage = languageWeights.entries
            .maxByOrNull { it.value }
            ?.takeIf { entry ->
                val total = languageWeights.values.sum()
                total > 0.0 && entry.value / total >= 0.55
            }?.key

        val preferredDecade = decadeWeights.entries
            .maxByOrNull { it.value }
            ?.key

        fingerprintParts.sort()
        val fingerprint = "$signalBookCount|${preferredLanguage.orEmpty()}|${fingerprintParts.joinToString(",")}"

        return ReaderTasteProfile(
            authorAffinities = authorMap,
            subjectAffinities = subjectMap,
            keywordWeights = keywords.filterValues { abs(it) >= 0.05 },
            preferredLanguage = preferredLanguage,
            preferredDecade = preferredDecade,
            signalBookCount = signalBookCount,
            fingerprint = fingerprint,
        )
    }

    internal fun extractKeywords(text: String?): Set<String> {
        if (text.isNullOrBlank()) return emptySet()
        return SubjectNormalizer.normalizeKey(text)
            .split(' ')
            .asSequence()
            .filter { it.length >= MIN_KEYWORD_LENGTH && it !in STOPWORDS && !it.all(Char::isDigit) }
            .take(30)
            .toSet()
    }
}
