package com.example.readingapp.data.recommendations

import com.example.readingapp.data.catalog.CatalogDebug
import com.example.readingapp.data.catalog.CatalogEdition
import com.example.readingapp.data.catalog.CatalogErrorKind
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchField
import com.example.readingapp.data.catalog.CatalogSearchNormalization
import com.example.readingapp.data.catalog.CatalogSearchValidation
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWork
import com.example.readingapp.data.catalog.kind
import kotlinx.coroutines.CancellationException

sealed interface RecommendationResolveResult {
    data class Resolved(val editions: List<CatalogEdition>) : RecommendationResolveResult
    data object NotFound : RecommendationResolveResult
    data class Error(val kind: CatalogErrorKind) : RecommendationResolveResult
}

/**
 * Resolves an [ExternalRecommendation] directly into downloadable [CatalogEdition]s
 * from [CatalogRepository], so tapping a recommendation lands straight on the download
 * screen instead of an intermediate search list.
 */
object RecommendationCatalogResolver {

    suspend fun resolve(
        recommendation: ExternalRecommendation,
        repository: CatalogRepository,
        sourceIds: List<CatalogSourceId> = listOf(
            CatalogSourceId.ZLIBRARY,
            CatalogSourceId.LIBGEN,
            CatalogSourceId.INTERNET_ARCHIVE,
            CatalogSourceId.GUTENBERG,
            CatalogSourceId.STANDARD_EBOOKS,
        ),
        preferredLanguage: String? = "es",
    ): RecommendationResolveResult {
        val available = repository.sources().map { it.id }.toSet()
        val orderedSources = sourceIds.filter { it in available }.distinct()
        if (orderedSources.isEmpty()) return RecommendationResolveResult.NotFound

        var lastError: CatalogErrorKind? = null
        for (sourceId in orderedSources) {
            when (val single = resolveSingleSource(recommendation, repository, sourceId, preferredLanguage)) {
                is RecommendationResolveResult.Resolved -> return single
                is RecommendationResolveResult.Error -> lastError = single.kind
                RecommendationResolveResult.NotFound -> Unit
            }
        }
        return if (lastError != null) RecommendationResolveResult.Error(lastError)
        else RecommendationResolveResult.NotFound
    }

    /** Backwards-compatible single-source overload. */
    suspend fun resolve(
        recommendation: ExternalRecommendation,
        repository: CatalogRepository,
        sourceId: CatalogSourceId,
        preferredLanguage: String? = "es",
    ): RecommendationResolveResult = resolveSingleSource(recommendation, repository, sourceId, preferredLanguage)

    private suspend fun resolveSingleSource(
        recommendation: ExternalRecommendation,
        repository: CatalogRepository,
        sourceId: CatalogSourceId,
        preferredLanguage: String?,
    ): RecommendationResolveResult {
        val cleanTitle = recommendation.title
            .substringBefore(':')
            .substringBefore('(')
            .trim()
            .ifBlank { recommendation.title.trim() }
        val cleanAuthor = recommendation.author.trim()
        val combinedQuery = if (cleanAuthor.isBlank()) cleanTitle else "$cleanTitle $cleanAuthor"

        var lastError: CatalogErrorKind? = null

        val attempts = buildList {
            if (!preferredLanguage.isNullOrBlank()) {
                add(Triple(CatalogSearchField.ALL, combinedQuery, preferredLanguage))
            }
            add(Triple(CatalogSearchField.ALL, combinedQuery, null))
            if (cleanTitle != combinedQuery && cleanTitle.isNotBlank()) {
                add(Triple(CatalogSearchField.TITLE, cleanTitle, preferredLanguage))
                if (!preferredLanguage.isNullOrBlank()) {
                    add(Triple(CatalogSearchField.TITLE, cleanTitle, null))
                }
            }
        }

        val collectedWorks = LinkedHashMap<String, CatalogWork>()
        for ((field, rawQuery, lang) in attempts) {
            val validation = CatalogSearchNormalization.normalize(field, rawQuery, lang)
            val query = (validation as? CatalogSearchValidation.Valid)?.query ?: continue
            val requestId = CatalogDebug.newRequestId()
            when (val searchResult = repository.search(sourceId, query, null, requestId)) {
                is CatalogResult.Success -> {
                    for (work in searchResult.value.works) {
                        collectedWorks.putIfAbsent(work.identityKey, work)
                    }
                    // Stop early as soon as we have a high-confidence supported-format match.
                    val rankedNow = rankMatchingWorks(recommendation, collectedWorks.values.toList())
                    if (rankedNow.any { isSupportedFormat(it.formatLabel) }) {
                        break
                    }
                }
                is CatalogResult.Failure -> {
                    lastError = searchResult.error.kind()
                }
            }
        }

        val topWorks = rankMatchingWorks(recommendation, collectedWorks.values.toList())
        if (topWorks.isEmpty()) {
            return if (lastError != null) RecommendationResolveResult.Error(lastError)
            else RecommendationResolveResult.NotFound
        }

        // Resolve up to 2 best distinct-format candidates (e.g. best EPUB + best PDF fallback).
        val targets = selectResolutionTargets(topWorks, maxTargets = 2)
        val editions = ArrayList<CatalogEdition>()
        var resolveError: CatalogErrorKind? = null

        for (work in targets) {
            try {
                val requestId = CatalogDebug.newRequestId()
                when (val resolved = repository.resolveWork(sourceId, work.id, requestId)) {
                    is CatalogResult.Success -> {
                        editions.addAll(resolved.value.editions)
                        // If we already resolved an EPUB edition with downloadable files, no need for extra round-trips.
                        if (editions.any { ed -> ed.acquirableLocations(userOwnershipAttested = true).isNotEmpty() }) {
                            break
                        }
                    }
                    is CatalogResult.Failure -> {
                        resolveError = resolved.error.kind()
                    }
                }
            } catch (c: CancellationException) {
                throw c
            }
        }

        return when {
            editions.isNotEmpty() -> RecommendationResolveResult.Resolved(editions)
            resolveError != null -> RecommendationResolveResult.Error(resolveError)
            else -> RecommendationResolveResult.NotFound
        }
    }

    internal fun rankMatchingWorks(
        recommendation: ExternalRecommendation,
        works: List<CatalogWork>,
    ): List<CatalogWork> {
        if (works.isEmpty()) return emptyList()
        val targetTitleTokens = tokenize(SubjectNormalizer.normalizeTitleForMatch(recommendation.title))
        val targetAuthorTokens = tokenize(SubjectNormalizer.primaryAuthorKey(recommendation.author))

        return works.mapNotNull { work ->
            val workTitleTokens = tokenize(SubjectNormalizer.normalizeTitleForMatch(work.title))
            if (workTitleTokens.isEmpty() || targetTitleTokens.isEmpty()) return@mapNotNull null

            val titleScore = tokenSimilarity(targetTitleTokens, workTitleTokens)
            if (titleScore < 0.45) return@mapNotNull null

            val workAuthorText = work.authors.joinToString(" ") { it.name }
            val workAuthorTokens = tokenize(SubjectNormalizer.primaryAuthorKey(workAuthorText))
            val authorScore = when {
                targetAuthorTokens.isEmpty() || workAuthorTokens.isEmpty() -> 0.5
                else -> tokenSimilarity(targetAuthorTokens, workAuthorTokens)
            }
            if (targetAuthorTokens.isNotEmpty() && workAuthorTokens.isNotEmpty() && authorScore < 0.25 && titleScore < 0.85) {
                return@mapNotNull null
            }

            val formatBoost = when {
                work.formatLabel.equals("EPUB", ignoreCase = true) -> 0.45
                work.formatLabel.equals("PDF", ignoreCase = true) -> 0.25
                else -> -0.50
            }
            val combined = titleScore * 0.65 + authorScore * 0.35 + formatBoost
            if (combined < 0.35) null else work to combined
        }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    private fun selectResolutionTargets(ranked: List<CatalogWork>, maxTargets: Int): List<CatalogWork> {
        val result = ArrayList<CatalogWork>(maxTargets)
        val seenFormats = HashSet<String>()
        for (work in ranked) {
            val fmt = work.formatLabel?.uppercase().orEmpty()
            if (result.isEmpty() || fmt !in seenFormats) {
                result.add(work)
                if (fmt.isNotEmpty()) seenFormats.add(fmt)
                if (result.size >= maxTargets) return result
            }
        }
        for (work in ranked) {
            if (result.size >= maxTargets) break
            if (work !in result) result.add(work)
        }
        return result
    }

    private fun isSupportedFormat(label: String?): Boolean =
        label.equals("EPUB", ignoreCase = true) || label.equals("PDF", ignoreCase = true)

    private fun tokenize(normalized: String): Set<String> =
        normalized.split(' ').filter { it.length >= 2 }.toSet()

    private fun tokenSimilarity(target: Set<String>, candidate: Set<String>): Double {
        if (target.isEmpty() || candidate.isEmpty()) return 0.0
        val overlap = target.intersect(candidate).size.toDouble()
        if (overlap == 0.0) return 0.0
        val jaccard = overlap / target.union(candidate).size.toDouble()
        val containment = overlap / minOf(target.size, candidate.size).toDouble()
        return maxOf(jaccard, containment * 0.88)
    }
}
