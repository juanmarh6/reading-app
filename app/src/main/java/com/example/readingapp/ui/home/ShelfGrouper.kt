package com.example.readingapp.ui.home

import com.example.readingapp.Book
import com.example.readingapp.ReadingStatus
import com.example.readingapp.data.recommendations.SubjectNormalizer
import com.example.readingapp.readingStatus

/**
 * Top-level organization mode for the Home screen bookshelves.
 */
enum class HomeShelfMode(val prefValue: String) {
    MAIN("main"),
    GENRE("genre"),
    TYPE("type");

    companion object {
        fun fromPref(value: String?): HomeShelfMode =
            entries.firstOrNull { it.prefValue == value } ?: MAIN
    }
}

enum class GenreBucketKey {
    FANTASY,
    SCIFI,
    MYSTERY_THRILLER,
    HORROR,
    ROMANCE,
    HISTORY_BIO,
    PHILOSOPHY_ESSAY,
    SCIENCE_TECH,
    ADVENTURE,
    POETRY_DRAMA,
    SHORT_STORIES,
    COMICS,
    CUSTOM,
    UNCATEGORIZED,
}

data class GenreShelfGroup(
    val id: String,
    val bucket: GenreBucketKey,
    val customLabel: String? = null,
    val books: List<Book>,
)

enum class TypeShelfKind {
    EPUB,
    PDF,
    SHORT_READS,
    MEDIUM_READS,
    LONG_READS,
    SAVED,
    FINISHED,
}

data class TypeShelfGroup(
    val kind: TypeShelfKind,
    val books: List<Book>,
)

/**
 * Pure, deterministic bookshelf organizer that groups a user's library into clean Spanish-friendly
 * genre shelves and practical type/format/length shelves.
 */
object ShelfGrouper {

    private val genreRules: List<Pair<GenreBucketKey, List<String>>> = listOf(
        GenreBucketKey.FANTASY to listOf(
            "fantasy", "fantasia", "magic", "magia", "wizard", "dragon", "epic fantasy",
            "sword", "sorcery", "mythology", "mitologia", "fairy", "hadas", "tolkien",
        ),
        GenreBucketKey.SCIFI to listOf(
            "science fiction", "sci fi", "scifi", "ciencia ficcion", "dystopia", "distopia",
            "space opera", "cyberpunk", "time travel", "alien", "extraterrestre", "robot",
            "post apocalyptic", "utopia", "futurism",
        ),
        GenreBucketKey.MYSTERY_THRILLER to listOf(
            "mystery", "misterio", "thriller", "suspense", "detective", "crime", "crimen",
            "policiaca", "policial", "noir", "espionage", "espionaje", "murder", "asesinato",
            "whodunit", "forensic",
        ),
        GenreBucketKey.HORROR to listOf(
            "horror", "terror", "gothic", "gotica", "gotico", "vampire", "vampiro",
            "ghost", "fantasma", "supernatural", "sobrenatural", "occult", "lovecraft",
        ),
        GenreBucketKey.ROMANCE to listOf(
            "romance", "love stor", "romantica", "romantic", "amor",
        ),
        GenreBucketKey.HISTORY_BIO to listOf(
            "history", "historia", "historical", "historica", "biography", "biografia",
            "autobiography", "autobiografia", "memoir", "memorias", "world war", "guerra",
            "ancient", "medieval", "civilization", "civilizacion", "empire", "imperio",
        ),
        GenreBucketKey.PHILOSOPHY_ESSAY to listOf(
            "philosophy", "filosofia", "stoicism", "estoicismo", "ethics", "etica",
            "essay", "ensayo", "psychology", "psicologia", "self help", "autoayuda",
            "sociology", "sociologia", "politics", "politica", "religion", "spirituality",
            "espiritualidad", "mindfulness", "anthropology", "antropologia",
        ),
        GenreBucketKey.SCIENCE_TECH to listOf(
            "science", "ciencia", "physics", "fisica", "biology", "biologia",
            "mathematics", "matematicas", "computer", "informatica", "programming",
            "programacion", "technology", "tecnologia", "astronomy", "astronomia",
            "medicine", "medicina", "economics", "economia", "business", "negocios",
            "finance", "finanzas", "engineering", "ingenieria", "neuroscience",
        ),
        GenreBucketKey.ADVENTURE to listOf(
            "adventure", "aventura", "action", "accion", "pirate", "pirata",
            "voyage", "viaje", "travel", "survival", "supervivencia", "western",
        ),
        GenreBucketKey.POETRY_DRAMA to listOf(
            "poetry", "poesia", "poems", "poemas", "drama", "teatro", "plays", "tragedy",
        ),
        GenreBucketKey.SHORT_STORIES to listOf(
            "short stor", "cuentos", "relatos", "anthology", "antologia", "fables", "fabulas",
        ),
        GenreBucketKey.COMICS to listOf(
            "comic", "graphic novel", "novela grafica", "manga", "bande dessinee", "tebeo",
        ),
    )

    fun classifyGenre(book: Book): Pair<GenreBucketKey, String?> {
        val subjects = SubjectNormalizer.decodeSubjects(book.subjects)
        if (subjects.isEmpty()) return GenreBucketKey.UNCATEGORIZED to null

        for (raw in subjects) {
            val normalized = SubjectNormalizer.normalizeKey(raw)
            if (normalized.isEmpty()) continue
            val matched = genreRules.firstOrNull { (_, keywords) ->
                keywords.any { kw -> normalized.contains(kw) }
            }
            if (matched != null) {
                return matched.first to null
            }
        }
        return GenreBucketKey.CUSTOM to subjects.first()
    }

    fun groupByGenre(books: List<Book>): List<GenreShelfGroup> {
        if (books.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<Book>>()
        val meta = HashMap<String, Pair<GenreBucketKey, String?>>()

        for (book in books) {
            val (bucket, custom) = classifyGenre(book)
            val key = if (bucket == GenreBucketKey.CUSTOM) {
                "custom:${SubjectNormalizer.normalizeKey(custom.orEmpty())}"
            } else {
                bucket.name
            }
            meta.putIfAbsent(key, bucket to custom)
            grouped.getOrPut(key) { ArrayList() }.add(book)
        }

        return grouped.entries.map { (key, items) ->
            val (bucket, custom) = meta.getValue(key)
            GenreShelfGroup(
                id = key,
                bucket = bucket,
                customLabel = custom,
                books = sortShelfBooks(items),
            )
        }.sortedWith(
            compareBy<GenreShelfGroup> { it.bucket == GenreBucketKey.UNCATEGORIZED }
                .thenByDescending { it.books.size }
                .thenBy { it.customLabel?.lowercase() ?: it.bucket.name },
        )
    }

    fun groupByType(books: List<Book>): List<TypeShelfGroup> {
        if (books.isEmpty()) return emptyList()
        val groups = ArrayList<TypeShelfGroup>()

        val epubs = books.filter { !it.format.equals("pdf", ignoreCase = true) }
        val pdfs = books.filter { it.format.equals("pdf", ignoreCase = true) }
        val shortReads = books.filter { (it.pageCount ?: 0) in 1..220 }
        val mediumReads = books.filter { (it.pageCount ?: 0) in 221..480 }
        val longReads = books.filter { (it.pageCount ?: 0) >= 481 }
        val saved = books.filter { it.saved }
        val finished = books.filter { readingStatus(it) == ReadingStatus.FINISHED }

        // Length shelves first when page counts are available — super useful for picking your next read!
        if (shortReads.isNotEmpty()) {
            groups.add(TypeShelfGroup(TypeShelfKind.SHORT_READS, sortShelfBooks(shortReads)))
        }
        if (mediumReads.isNotEmpty()) {
            groups.add(TypeShelfGroup(TypeShelfKind.MEDIUM_READS, sortShelfBooks(mediumReads)))
        }
        if (longReads.isNotEmpty()) {
            groups.add(TypeShelfGroup(TypeShelfKind.LONG_READS, sortShelfBooks(longReads)))
        }

        // Format shelves: always show PDF if present, and EPUB whenever PDFs also exist or no length shelves exist.
        if (pdfs.isNotEmpty()) {
            if (epubs.isNotEmpty()) {
                groups.add(TypeShelfGroup(TypeShelfKind.EPUB, sortShelfBooks(epubs)))
            }
            groups.add(TypeShelfGroup(TypeShelfKind.PDF, sortShelfBooks(pdfs)))
        } else if (groups.isEmpty() && epubs.isNotEmpty()) {
            groups.add(TypeShelfGroup(TypeShelfKind.EPUB, sortShelfBooks(epubs)))
        }

        if (saved.isNotEmpty()) {
            groups.add(TypeShelfGroup(TypeShelfKind.SAVED, sortShelfBooks(saved)))
        }
        if (finished.isNotEmpty()) {
            groups.add(TypeShelfGroup(TypeShelfKind.FINISHED, sortShelfBooks(finished)))
        }

        return groups
    }

    private fun sortShelfBooks(books: List<Book>): List<Book> =
        books.sortedWith(
            compareBy<Book> {
                when (readingStatus(it)) {
                    ReadingStatus.READING -> 0
                    ReadingStatus.SAVED -> 1
                    ReadingStatus.NEW -> 2
                    ReadingStatus.FINISHED -> 3
                }
            }.thenByDescending { maxOf(it.lastOpenedAt ?: 0L, it.importedAt) },
        )
}
