package com.example.readingapp.data.recommendations

import com.example.readingapp.Book
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs
import kotlin.math.ln

/**
 * Behavior 2 (online discovery): queries [ExternalRecommendationSource] from the
 * user's [ReaderTasteProfile], filters out books already in the local library or
 * dismissed by the user, scores remaining candidates, and returns a diverse,
 * explainable list of external book recommendations.
 */
class ExternalRecommendationEngine(
    private val source: ExternalRecommendationSource,
) {
    private data class CandidateBatch(
        val works: List<OpenLibraryCandidateWork>,
        val seedAuthor: WeightedAffinity? = null,
        val seedSubject: WeightedAffinity? = null,
    )

    suspend fun recommend(
        libraryBooks: List<Book>,
        profile: ReaderTasteProfile,
        dismissedKeys: Set<String> = emptySet(),
        limit: Int = 12,
    ): List<ExternalRecommendation> {
        if (!profile.hasSignals || limit <= 0) return emptyList()

        val topAuthors = profile.topPositiveAuthors(limit = 2)
        val topSubjects = profile.topPositiveSubjects(limit = 2)
        if (topAuthors.isEmpty() && topSubjects.isEmpty()) return emptyList()

        val batches = coroutineScope {
            val authorJobs = topAuthors.map { authorSeed ->
                async {
                    val works = source.searchByAuthor(
                        authorName = authorSeed.displayName,
                        language = profile.preferredLanguage,
                        limit = 12,
                    )
                    CandidateBatch(works = works, seedAuthor = authorSeed)
                }
            }
            val subjectJobs = topSubjects.map { subjectSeed ->
                async {
                    val works = source.searchBySubject(
                        subject = subjectSeed.displayName,
                        language = profile.preferredLanguage,
                        limit = 14,
                    )
                    CandidateBatch(works = works, seedSubject = subjectSeed)
                }
            }
            (authorJobs + subjectJobs).awaitAll()
        }

        val libraryFilter = LibraryDuplicateIndex.from(libraryBooks)
        val normalizedDismissed = dismissedKeys.mapTo(HashSet()) { it.lowercase() }

        // Deduplicate candidates across queries while keeping the richest metadata + seed context.
        data class MergedCandidate(
            val work: OpenLibraryCandidateWork,
            val seedAuthor: WeightedAffinity?,
            val seedSubject: WeightedAffinity?,
        )
        val mergedByKey = LinkedHashMap<String, MergedCandidate>()
        for (batch in batches) {
            for (work in batch.works) {
                if (libraryFilter.contains(work)) continue
                val candidateKey = stableCandidateKey(work)
                val titleAuthorKey = SubjectNormalizer.titleAuthorKey(work.title, work.author)
                if (candidateKey.lowercase() in normalizedDismissed ||
                    titleAuthorKey.lowercase() in normalizedDismissed
                ) {
                    continue
                }
                val authorKey = SubjectNormalizer.primaryAuthorKey(work.author)
                val authorWeight = profile.authorAffinities[authorKey]?.weight ?: 0.0
                if (authorWeight < -0.5) continue

                val dedupKey = titleAuthorKey.ifEmpty { candidateKey }
                val existing = mergedByKey[dedupKey]
                if (existing == null) {
                    mergedByKey[dedupKey] = MergedCandidate(work, batch.seedAuthor, batch.seedSubject)
                } else {
                    val prevWork = existing.work
                    val betterWork = if (work.editionCount > prevWork.editionCount || (prevWork.coverId == null && work.coverId != null)) {
                        work.copy(
                            coverId = work.coverId ?: prevWork.coverId,
                            subjects = SubjectNormalizer.cleanSubjects(work.subjects + prevWork.subjects, maxCount = 8),
                            languages = work.languages + prevWork.languages,
                        )
                    } else {
                        prevWork.copy(
                            coverId = prevWork.coverId ?: work.coverId,
                            subjects = SubjectNormalizer.cleanSubjects(prevWork.subjects + work.subjects, maxCount = 8),
                            languages = prevWork.languages + work.languages,
                        )
                    }
                    mergedByKey[dedupKey] = MergedCandidate(
                        work = betterWork,
                        seedAuthor = existing.seedAuthor ?: batch.seedAuthor,
                        seedSubject = existing.seedSubject ?: batch.seedSubject,
                    )
                }
            }
        }

        val scored = mergedByKey.values.mapNotNull { merged ->
            scoreCandidate(merged.work, profile, merged.seedAuthor, merged.seedSubject)
        }.sortedWith(
            compareByDescending<ExternalRecommendation> { it.score }
                .thenByDescending { it.editionCount },
        )

        return applyAuthorDiversity(scored, limit)
    }

    private fun scoreCandidate(
        work: OpenLibraryCandidateWork,
        profile: ReaderTasteProfile,
        seedAuthor: WeightedAffinity?,
        seedSubject: WeightedAffinity?,
    ): ExternalRecommendation? {
        val authorKey = SubjectNormalizer.primaryAuthorKey(work.author)
        val authorAffinity = profile.authorAffinities[authorKey]
        val authorScore = (authorAffinity?.weight ?: 0.0) * 1.2

        var bestSubjectMatch: WeightedAffinity? = null
        var subjectScore = 0.0
        for (subject in work.subjects) {
            val key = SubjectNormalizer.normalizeKey(subject)
            val affinity = profile.subjectAffinities[key] ?: continue
            subjectScore += affinity.weight * 0.85
            if (affinity.weight > 0.0 && (bestSubjectMatch == null || affinity.weight > bestSubjectMatch.weight)) {
                bestSubjectMatch = affinity
            }
        }
        // If OpenLibrary returned this work from a subject query without echoing the subject tag, credit the seed subject mildly.
        if (bestSubjectMatch == null && seedSubject != null && seedSubject.weight > 0.0) {
            bestSubjectMatch = seedSubject
            subjectScore += seedSubject.weight * 0.65
        }
        subjectScore = subjectScore.coerceIn(-3.5, 4.5)

        // Log-scaled edition popularity keeps genuine acclaimed books above obscure pamphlets.
        val popularityBonus = (ln((work.editionCount + 1).toDouble()) * 0.35).coerceAtMost(2.0)

        var bonus = popularityBonus
        if (profile.preferredLanguage != null && profile.preferredLanguage in work.languages) {
            bonus += 0.35
        }
        if (work.coverId != null) {
            bonus += 0.15
        }
        val yearInt = SubjectNormalizer.parseYear(work.year)
        if (yearInt != null && profile.preferredDecade != null) {
            val diff = abs(((yearInt / 10) * 10) - profile.preferredDecade)
            if (diff <= 10) bonus += 0.15
        }

        val totalScore = authorScore + subjectScore + bonus
        if (totalScore <= 0.4) return null

        val effectiveAuthor = authorAffinity?.takeIf { it.weight > 0.0 }
            ?: seedAuthor?.takeIf { SubjectNormalizer.primaryAuthorKey(it.displayName) == authorKey }

        val reason = when {
            effectiveAuthor != null && authorScore >= subjectScore -> {
                RecommendationReason.LikedAuthor(
                    author = effectiveAuthor.displayName,
                    seedTitle = effectiveAuthor.bestSeedTitle,
                )
            }
            bestSubjectMatch != null && !bestSubjectMatch.bestSeedTitle.isNullOrBlank() -> {
                RecommendationReason.SharedSubject(
                    subject = bestSubjectMatch.displayName,
                    seedTitle = bestSubjectMatch.bestSeedTitle,
                )
            }
            bestSubjectMatch != null -> {
                RecommendationReason.PopularInSubject(subject = bestSubjectMatch.displayName)
            }
            seedSubject != null -> {
                RecommendationReason.PopularInSubject(subject = seedSubject.displayName)
            }
            else -> return null
        }

        return ExternalRecommendation(
            candidateKey = stableCandidateKey(work),
            title = work.title,
            author = SubjectNormalizer.displayAuthorName(work.author),
            workKey = work.workKey,
            coverId = work.coverId,
            year = work.year,
            editionCount = work.editionCount,
            subjects = work.subjects,
            score = totalScore,
            reason = reason,
        )
    }

    private fun applyAuthorDiversity(
        ranked: List<ExternalRecommendation>,
        limit: Int,
    ): List<ExternalRecommendation> {
        if (ranked.size <= 1) return ranked.take(limit)
        val selected = ArrayList<ExternalRecommendation>(minOf(ranked.size, limit))
        val deferred = ArrayList<ExternalRecommendation>()
        val counts = HashMap<String, Int>()
        for (item in ranked) {
            val authorKey = SubjectNormalizer.primaryAuthorKey(item.author)
            val current = if (authorKey.isEmpty()) 0 else (counts[authorKey] ?: 0)
            if (authorKey.isNotEmpty() && current >= MAX_PER_AUTHOR) {
                deferred.add(item)
            } else {
                selected.add(item)
                if (authorKey.isNotEmpty()) counts[authorKey] = current + 1
                if (selected.size >= limit) return selected
            }
        }
        for (item in deferred) {
            if (selected.size >= limit) break
            selected.add(item)
        }
        return selected
    }

    companion object {
        private const val MAX_PER_AUTHOR = 2

        fun stableCandidateKey(work: OpenLibraryCandidateWork): String =
            work.workKey?.takeIf(String::isNotBlank)
                ?: SubjectNormalizer.titleAuthorKey(work.title, work.author)
    }
}

/** Fast lookup index of books already owned in the user's downloaded library. */
internal class LibraryDuplicateIndex private constructor(
    private val workKeys: Set<String>,
    private val titleAuthorKeys: Set<String>,
    private val titleToAuthors: Map<String, Set<String>>,
) {
    fun contains(work: OpenLibraryCandidateWork): Boolean {
        if (work.workKey != null && work.workKey in workKeys) return true
        val taKey = SubjectNormalizer.titleAuthorKey(work.title, work.author)
        if (taKey.isNotEmpty() && taKey in titleAuthorKeys) return true

        val normTitle = SubjectNormalizer.normalizeTitleForMatch(work.title)
        val ownedAuthors = titleToAuthors[normTitle] ?: return false
        val candidateAuthorTokens = SubjectNormalizer.primaryAuthorKey(work.author)
            .split(' ')
            .filter { it.length >= 3 }
            .toSet()
        if (candidateAuthorTokens.isEmpty()) return true
        return ownedAuthors.any { ownedAuthor ->
            if (ownedAuthor.isEmpty()) true
            else ownedAuthor.split(' ').any { token -> token.length >= 3 && token in candidateAuthorTokens }
        }
    }

    companion object {
        fun from(books: List<Book>): LibraryDuplicateIndex {
            val workKeys = HashSet<String>()
            val titleAuthorKeys = HashSet<String>()
            val titleToAuthors = HashMap<String, MutableSet<String>>()
            for (book in books) {
                book.openLibraryWorkKey?.takeIf(String::isNotBlank)?.let(workKeys::add)
                val ta = SubjectNormalizer.titleAuthorKey(book.title, book.author)
                if (ta.isNotEmpty()) titleAuthorKeys.add(ta)
                val normTitle = SubjectNormalizer.normalizeTitleForMatch(book.title)
                if (normTitle.isNotEmpty()) {
                    titleToAuthors.getOrPut(normTitle) { HashSet() }
                        .add(SubjectNormalizer.primaryAuthorKey(book.author))
                }
            }
            return LibraryDuplicateIndex(workKeys, titleAuthorKeys, titleToAuthors)
        }
    }
}
