package com.example.readingapp.data.recommendations

import com.example.readingapp.Book
import com.example.readingapp.OpenLibraryHttpTransport
import com.example.readingapp.OpenLibraryUrlPolicy
import com.example.readingapp.data.catalog.AcquiredFile
import com.example.readingapp.data.catalog.CatalogAuthor
import com.example.readingapp.data.catalog.CatalogCapabilities
import com.example.readingapp.data.catalog.CatalogEdition
import com.example.readingapp.data.catalog.CatalogError
import com.example.readingapp.data.catalog.CatalogFile
import com.example.readingapp.data.catalog.CatalogFormats
import com.example.readingapp.data.catalog.CatalogLocation
import com.example.readingapp.data.catalog.CatalogPage
import com.example.readingapp.data.catalog.CatalogPageResult
import com.example.readingapp.data.catalog.CatalogRepository
import com.example.readingapp.data.catalog.CatalogResult
import com.example.readingapp.data.catalog.CatalogSearchCapabilities
import com.example.readingapp.data.catalog.CatalogSearchField
import com.example.readingapp.data.catalog.CatalogSearchQuery
import com.example.readingapp.data.catalog.CatalogSource
import com.example.readingapp.data.catalog.CatalogSourceId
import com.example.readingapp.data.catalog.CatalogWork
import com.example.readingapp.data.catalog.CatalogWorkDetail
import com.example.readingapp.data.catalog.CopyrightStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class BookRecommendationEngineTest {

    // ---- SubjectNormalizer ----

    @Test
    fun subjectNormalizerCleansNoisyTagsAndDeduplicates() {
        val raw = listOf(
            "Protected DAISY",
            "Accessible book",
            "In library",
            "Science fiction -- Fiction",
            "science fiction",
            "Fiction, Space opera",
            "nyt:hardcover-fiction=2020-01-01",
            "Fiction",
            "Cyberpunk",
            "12345",
        )
        val cleaned = SubjectNormalizer.cleanSubjects(raw)
        assertEquals(listOf("Science fiction", "Space opera", "Cyberpunk"), cleaned)
    }

    @Test
    fun subjectNormalizerNormalizesAuthorsAndLanguages() {
        assertEquals(
            SubjectNormalizer.primaryAuthorKey("Frank Herbert"),
            SubjectNormalizer.primaryAuthorKey("Herbert, Frank"),
        )
        assertEquals("Frank Herbert", SubjectNormalizer.displayAuthorName("Herbert, Frank"))
        assertEquals("es", SubjectNormalizer.normalizeLanguage("spa"))
        assertEquals("es", SubjectNormalizer.normalizeLanguage("/languages/spa"))
        assertEquals("es", SubjectNormalizer.normalizeLanguage("es-ES"))
        assertEquals("en", SubjectNormalizer.normalizeLanguage("English"))
        assertEquals("spa", SubjectNormalizer.toOpenLibraryLanguage("es"))
        assertEquals(1965, SubjectNormalizer.parseYear("June 1965"))
    }

    // ---- ReaderTasteProfileBuilder ----

    @Test
    fun tasteProfileWeightsExplicitRatingsProgressEngagementAndStaleAbandonment() {
        val now = 1_700_000_000_000L
        val thirtyDaysAgo = now - 30L * 24 * 60 * 60 * 1000L

        val likedFinished = sampleBook(
            id = "b1",
            title = "Dune",
            author = "Frank Herbert",
            progress = 1f,
            userRating = BookRating.LIKED,
            subjects = "Science fiction|Space opera",
            language = "es",
            year = "1965",
        )
        val disliked = sampleBook(
            id = "b2",
            title = "Boring Romance",
            author = "Some Author",
            progress = 0.25f,
            userRating = BookRating.DISLIKED,
            subjects = "Romance",
        )
        val abandoned = sampleBook(
            id = "b3",
            title = "Dropped Book",
            author = "Abandoned Author",
            progress = 0.08f,
            lastOpenedAt = thirtyDaysAgo,
            subjects = "Western",
        )

        val engagedSignal = ReaderTasteProfileBuilder.bookSignal(
            likedFinished,
            BookEngagement(bookmarkCount = 3, highlightCount = 2),
            now,
        )
        val plainLikedSignal = ReaderTasteProfileBuilder.bookSignal(likedFinished, BookEngagement(), now)
        assertTrue(engagedSignal > plainLikedSignal)
        assertTrue(ReaderTasteProfileBuilder.bookSignal(disliked, nowMs = now) < -2.0)
        assertTrue(ReaderTasteProfileBuilder.bookSignal(abandoned, nowMs = now) < 0.0)

        val profile = ReaderTasteProfileBuilder.build(
            books = listOf(likedFinished, disliked, abandoned),
            engagementByBookId = mapOf("b1" to BookEngagement(bookmarkCount = 2)),
            nowMs = now,
        )
        assertTrue(profile.hasSignals)
        assertEquals("es", profile.preferredLanguage)
        assertEquals(1960, profile.preferredDecade)
        assertTrue(profile.authorAffinities["frank herbert"]!!.weight > 3.5)
        assertTrue(profile.authorAffinities["some author"]!!.weight < -2.0)
        assertEquals("Dune", profile.subjectAffinities["science fiction"]!!.bestSeedTitle)
    }

    // ---- Behavior 1: LocalBookRecommender ----

    @Test
    fun localRecommenderRanksMatchingUnreadBooksAndExcludesReadOrDisliked() {
        val books = listOf(
            // Seed: liked & finished sci-fi book
            sampleBook(
                id = "seed-dune",
                title = "Dune",
                author = "Frank Herbert",
                progress = 1f,
                userRating = BookRating.LIKED,
                subjects = "Science fiction|Space opera",
                language = "es",
                year = "1965",
            ),
            // Seed: disliked horror book
            sampleBook(
                id = "seed-horror",
                title = "Dark House",
                author = "Horror Writer",
                progress = 0.3f,
                userRating = BookRating.DISLIKED,
                subjects = "Horror",
            ),
            // Candidate 1: same author, unread
            sampleBook(
                id = "cand-messiah",
                title = "Dune Messiah",
                author = "Herbert, Frank",
                progress = 0f,
                subjects = "Science fiction|Space opera",
                language = "es",
                year = "1969",
            ),
            // Candidate 2: shared subjects, unread
            sampleBook(
                id = "cand-foundation",
                title = "Foundation",
                author = "Isaac Asimov",
                progress = 0f,
                subjects = "Science fiction|Space opera",
                language = "es",
                year = "1951",
            ),
            // Candidate 3: matches disliked author/genre -> must NOT be recommended
            sampleBook(
                id = "cand-horror2",
                title = "Darker House",
                author = "Horror Writer",
                progress = 0f,
                subjects = "Horror",
            ),
            // Currently reading -> excluded from unread recommendations
            sampleBook(
                id = "reading-now",
                title = "Children of Dune",
                author = "Frank Herbert",
                progress = 0.4f,
                subjects = "Science fiction",
            ),
        )

        val recs = LocalBookRecommender.recommend(books)
        assertEquals(listOf("cand-messiah", "cand-foundation"), recs.map { it.book.id })
        assertTrue(recs[0].reason is RecommendationReason.LikedAuthor)
        assertEquals("Dune", (recs[0].reason as RecommendationReason.LikedAuthor).seedTitle)
        assertTrue(recs[1].reason is RecommendationReason.SharedSubject)
    }

    @Test
    fun localRecommenderDoesNotSelfRecommendUnreadSavedBooksWithoutReadingSignals() {
        val books = listOf(
            sampleBook(
                id = "saved-only",
                title = "El nombre del viento",
                author = "Patrick Rothfuss",
                progress = 0f,
                saved = true,
                subjects = "Fantasy",
            ),
        )
        val recs = LocalBookRecommender.recommend(books)
        assertTrue("Unread saved book must not recommend itself", recs.isEmpty())
    }

    @Test
    fun localRecommenderEnforcesAuthorDiversityBeforeRepeatingSameAuthor() {
        val books = listOf(
            sampleBook(
                id = "seed",
                title = "Dune",
                author = "Frank Herbert",
                progress = 1f,
                userRating = BookRating.LIKED,
                subjects = "Science fiction",
            ),
            sampleBook("h1", "Dune Messiah", "Frank Herbert", progress = 0f, subjects = "Science fiction"),
            sampleBook("h2", "Children of Dune", "Frank Herbert", progress = 0f, subjects = "Science fiction"),
            sampleBook("h3", "God Emperor of Dune", "Frank Herbert", progress = 0f, subjects = "Science fiction"),
            sampleBook("a1", "Foundation", "Isaac Asimov", progress = 0f, subjects = "Science fiction"),
        )

        val recs = LocalBookRecommender.recommend(books, limit = 3)
        assertEquals(3, recs.size)
        val herbertCount = recs.count { SubjectNormalizer.primaryAuthorKey(it.book.author) == "frank herbert" }
        assertEquals(2, herbertCount)
        assertTrue(recs.any { it.book.id == "a1" })
    }

    // ---- Behavior 2: ExternalRecommendationEngine ----

    @Test
    fun externalEngineFiltersOwnedDismissedAndDislikedAndRanksByTasteAndDiversity() = runBlocking {
        val library = listOf(
            sampleBook(
                id = "owned-dune",
                title = "Dune",
                author = "Frank Herbert",
                progress = 1f,
                userRating = BookRating.LIKED,
                subjects = "Science fiction|Space opera",
                language = "es",
                openLibraryWorkKey = "/works/OL893415W",
            ),
            sampleBook(
                id = "owned-hyperion",
                title = "Hyperion",
                author = "Dan Simmons",
                progress = 0f,
                subjects = "Science fiction",
            ),
            sampleBook(
                id = "disliked-author",
                title = "Bad Book",
                author = "Bad Writer",
                progress = 0.2f,
                userRating = BookRating.DISLIKED,
                subjects = "Science fiction",
            ),
        )
        val profile = ReaderTasteProfileBuilder.build(library)

        val fakeSource = object : ExternalRecommendationSource {
            override suspend fun searchByAuthor(authorName: String, language: String?, limit: Int) = listOf(
                // Already owned by exact workKey -> filtered out
                OpenLibraryCandidateWork("/works/OL893415W", "Dune", "Frank Herbert", 101, "1965", 200, listOf("Science fiction"), setOf("es")),
                // Good new books by liked author
                OpenLibraryCandidateWork("/works/OL893416W", "Dune Messiah", "Frank Herbert", 102, "1969", 95, listOf("Science fiction"), setOf("es")),
                OpenLibraryCandidateWork("/works/OL893417W", "Children of Dune", "Frank Herbert", 103, "1976", 85, listOf("Science fiction"), setOf("es")),
                OpenLibraryCandidateWork("/works/OL893418W", "God Emperor of Dune", "Frank Herbert", 104, "1981", 70, listOf("Science fiction"), setOf("es")),
            )

            override suspend fun searchBySubject(subject: String, language: String?, limit: Int) = listOf(
                // Owned by title+author (with subtitle variation!) -> filtered out
                OpenLibraryCandidateWork("/works/OL999W", "Hyperion: Anniversary Edition", "Dan Simmons", 201, "1989", 120, listOf("Science fiction"), setOf("es")),
                // Dismissed by user -> filtered out
                OpenLibraryCandidateWork("/works/OL-DISMISSED", "Ender's Game", "Orson Scott Card", 202, "1985", 150, listOf("Science fiction"), setOf("es")),
                // Disliked author -> filtered out
                OpenLibraryCandidateWork("/works/OL-BAD", "Another Bad Book", "Bad Writer", 203, "2010", 80, listOf("Science fiction"), setOf("es")),
                // Great new external discovery
                OpenLibraryCandidateWork("/works/OL-LEGUIN", "The Left Hand of Darkness", "Ursula K. Le Guin", 204, "1969", 140, listOf("Science fiction", "Space opera"), setOf("es")),
            )

            override suspend fun fetchCoverBytes(coverId: Int): ByteArray? = null
        }

        val engine = ExternalRecommendationEngine(fakeSource)
        val recs = engine.recommend(
            libraryBooks = library,
            profile = profile,
            dismissedKeys = setOf("/works/OL-DISMISSED"),
            limit = 3,
        )

        assertEquals(3, recs.size)
        val keys = recs.map { it.candidateKey }.toSet()
        assertFalse("/works/OL893415W" in keys)
        assertFalse("/works/OL999W" in keys)
        assertFalse("/works/OL-DISMISSED" in keys)
        assertFalse("/works/OL-BAD" in keys)
        assertTrue("/works/OL-LEGUIN" in keys)
        assertTrue(recs.count { it.author == "Frank Herbert" } <= 2)
    }

    // ---- OpenLibraryRecommendationClient loopback test ----

    @Test
    fun openLibraryClientParsesWorksAndFallsBackWhenLanguageScopedQueryIsSparse() = runBlocking {
        val requests = CopyOnWriteArrayList<String>()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            repeat(2) {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val requestLine = reader.readLine().orEmpty()
                    val path = requestLine.substringAfter(' ').substringBefore(' ')
                    requests.add(path)
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = if ("language=spa" in path) {
                        """{"docs":[]}"""
                    } else {
                        """{
                            "docs": [
                                {
                                    "key": "/works/OL46125W",
                                    "title": "Foundation",
                                    "author_name": ["Isaac Asimov"],
                                    "cover_i": 8231996,
                                    "first_publish_year": 1951,
                                    "edition_count": 180,
                                    "subject": ["Science fiction", "Protected DAISY", "Space opera"],
                                    "language": ["eng", "spa"]
                                }
                            ]
                        }"""
                    }.toByteArray(Charsets.UTF_8)
                    val response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                    socket.getOutputStream().write(body)
                    socket.getOutputStream().flush()
                }
            }
        }
        worker.start()
        try {
            val transport = OpenLibraryHttpTransport(
                urlPolicy = OpenLibraryUrlPolicy(
                    allowedSchemes = setOf("http"),
                    allowedHosts = setOf("127.0.0.1"),
                    allowedDomains = emptySet(),
                    allowedPorts = null,
                ),
                connectTimeoutMs = 3_000,
                readTimeoutMs = 3_000,
            )
            val client = OpenLibraryRecommendationClient(
                transport = transport,
                baseUrl = "http://127.0.0.1:${server.localPort}",
                coversBaseUrl = "http://127.0.0.1:${server.localPort}",
            )
            val works = client.searchBySubject("Science fiction", language = "es", limit = 10)
            assertEquals(2, requests.size)
            assertTrue(requests[0].contains("language=spa"))
            assertFalse(requests[1].contains("language=spa"))
            assertEquals(1, works.size)
            val foundation = works.first()
            assertEquals("/works/OL46125W", foundation.workKey)
            assertEquals("Foundation", foundation.title)
            assertEquals("Isaac Asimov", foundation.author)
            assertEquals(8231996, foundation.coverId)
            assertEquals("1951", foundation.year)
            assertEquals(180, foundation.editionCount)
            assertEquals(listOf("Science fiction", "Space opera"), foundation.subjects)
            assertTrue("es" in foundation.languages && "en" in foundation.languages)
        } finally {
            server.close()
            worker.join(3_000)
        }
    }

    // ---- RecommendationCatalogResolver ----

    @Test
    fun catalogResolverPrefersMatchingEpubAndFallsBackAcrossLanguages() = runBlocking {
        val searchCalls = mutableListOf<CatalogSearchQuery>()
        val resolvedWorkIds = mutableListOf<String>()

        val epubWork = CatalogWork(
            sourceId = CatalogSourceId.LIBGEN,
            id = "md5-epub",
            title = "Dune Messiah",
            authors = listOf(CatalogAuthor("Frank Herbert")),
            formatLabel = "EPUB",
            year = "1969",
            language = "en",
        )
        val mobiWork = CatalogWork(
            sourceId = CatalogSourceId.LIBGEN,
            id = "md5-mobi",
            title = "Dune Messiah",
            authors = listOf(CatalogAuthor("Frank Herbert")),
            formatLabel = "MOBI",
            year = "1969",
            language = "en",
        )
        val unrelatedWork = CatalogWork(
            sourceId = CatalogSourceId.LIBGEN,
            id = "md5-other",
            title = "Cooking with Herbs",
            authors = listOf(CatalogAuthor("Chef Bob")),
            formatLabel = "EPUB",
            year = "2020",
            language = "en",
        )

        val repo = object : CatalogRepository {
            override fun sources() = listOf(CatalogSource(CatalogSourceId.LIBGEN, "LibGen"))
            override fun capabilities(sourceId: CatalogSourceId) = CatalogCapabilities(
                search = true,
                resolve = true,
                acquire = true,
                supportedFormats = CatalogFormats.SUPPORTED_APP_FORMATS,
                searchFields = CatalogSearchCapabilities(setOf(CatalogSearchField.ALL, CatalogSearchField.TITLE)),
            )

            override suspend fun search(
                sourceId: CatalogSourceId,
                query: CatalogSearchQuery,
                page: CatalogPage?,
                requestId: String,
            ): CatalogResult<CatalogPageResult> {
                searchCalls.add(query)
                // Language-scoped Spanish search returns empty -> must fall back to all languages.
                return if (query.languageFilter == "es") {
                    CatalogResult.Success(CatalogPageResult(emptyList(), null))
                } else {
                    CatalogResult.Success(CatalogPageResult(listOf(unrelatedWork, mobiWork, epubWork), null))
                }
            }

            override suspend fun resolveWork(
                sourceId: CatalogSourceId,
                workId: String,
                requestId: String,
            ): CatalogResult<CatalogWorkDetail> {
                resolvedWorkIds.add(workId)
                val edition = CatalogEdition(
                    sourceId = sourceId,
                    id = workId,
                    workId = workId,
                    title = "Dune Messiah",
                    authors = listOf(CatalogAuthor("Frank Herbert")),
                    languages = listOf("en"),
                    identifiers = emptyList(),
                    publisher = "Ace",
                    year = "1969",
                    description = null,
                    coverId = null,
                    files = listOf(
                        CatalogFile(
                            mediaType = CatalogFormats.EPUB,
                            sizeBytes = 512_000,
                            locations = listOf(CatalogLocation(id = "loc-1", displayLabel = "EPUB")),
                        ),
                    ),
                    copyright = CopyrightStatus.UNKNOWN,
                    downloadCount = null,
                )
                return CatalogResult.Success(CatalogWorkDetail(epubWork, listOf(edition)))
            }

            override suspend fun acquire(
                sourceId: CatalogSourceId,
                location: CatalogLocation,
                onProgress: (Long, Long?) -> Unit,
            ): CatalogResult<AcquiredFile> = CatalogResult.Failure(CatalogError.Unsupported("acquire", sourceId))
        }

        val rec = ExternalRecommendation(
            candidateKey = "/works/OL893416W",
            title = "Dune Messiah",
            author = "Frank Herbert",
            workKey = "/works/OL893416W",
            coverId = 102,
            year = "1969",
            editionCount = 95,
            subjects = listOf("Science fiction"),
            score = 5.0,
            reason = RecommendationReason.LikedAuthor("Frank Herbert", "Dune"),
        )

        val result = RecommendationCatalogResolver.resolve(rec, repo, preferredLanguage = "es")
        assertTrue(result is RecommendationResolveResult.Resolved)
        assertEquals(2, searchCalls.size)
        assertEquals("es", searchCalls[0].languageFilter)
        assertNull(searchCalls[1].languageFilter)
        assertEquals(listOf("md5-epub"), resolvedWorkIds)
        assertEquals(1, (result as RecommendationResolveResult.Resolved).editions.size)
    }

    private fun sampleBook(
        id: String,
        title: String,
        author: String,
        progress: Float = 0f,
        saved: Boolean = false,
        userRating: Int = BookRating.NONE,
        lastOpenedAt: Long? = null,
        subjects: String? = null,
        language: String? = null,
        year: String? = null,
        openLibraryWorkKey: String? = null,
    ) = Book(
        id = id,
        title = title,
        author = author,
        filePath = "/private/$id.epub",
        format = "epub",
        progress = progress,
        saved = saved,
        userRating = userRating,
        lastOpenedAt = lastOpenedAt,
        subjects = subjects,
        language = language,
        year = year,
        openLibraryWorkKey = openLibraryWorkKey,
    )
}
