package com.example.readingapp.data.catalog

import java.text.Normalizer
import java.util.Locale

/**
 * Curated genre/category presets mapped to LibGen's native collection filters
 * (`topics[]=f` Fiction, `topics[]=c` Comics, `topics[]=l` General/Non-fiction)
 * and language-aware high-recall search terms verified against live LibGen results.
 *
 * Note: LibGen's numeric `booktopicid:` taxonomy is heavily skewed toward
 * legacy Russian FB2 dumps; scoping by `topics[]=f|c|l` with clean localized
 * genre terms yields far higher recall of EPUB/PDF editions in the chosen language.
 */
data class LibgenGenrePreset(
    val id: String,
    val defaultQueryTerm: String,
    val topics: List<String>,
    val accentColorHex: Long,
    val queryByLanguage: Map<String, String> = emptyMap(),
    val aliases: Set<String> = emptySet(),
) {
    val openLibrarySubject: String
        get() = when (id) {
            "erotic_romance" -> "erotic romance"
            "comedy" -> "humor"
            "scifi" -> "science fiction"
            "historical" -> "historical fiction"
            "selfhelp" -> "self-help"
            else -> id
        }

    fun queryTermFor(languageCode: String?): String =
        languageCode?.lowercase(Locale.ROOT)?.let(queryByLanguage::get) ?: defaultQueryTerm
}

object LibgenGenres {
    val presets: List<LibgenGenrePreset> = listOf(
        LibgenGenrePreset(
            id = "romance",
            defaultQueryTerm = "novela romantica",
            topics = listOf("f"),
            accentColorHex = 0xFF8E3B56,
            queryByLanguage = mapOf(
                "es" to "novela romantica",
                "en" to "romance",
                "fr" to "roman sentimental",
                "de" to "liebesroman",
                "it" to "romanzo rosa",
                "pt" to "romance",
            ),
            aliases = setOf("romance", "romantica", "romantico", "novela romantica", "amor"),
        ),
        LibgenGenrePreset(
            id = "erotic_romance",
            defaultQueryTerm = "novela erotica",
            topics = listOf("f"),
            accentColorHex = 0xFF7B243E,
            queryByLanguage = mapOf(
                "es" to "novela erotica",
                "en" to "erotic romance",
                "fr" to "romance erotique",
                "de" to "erotik roman",
                "it" to "romanzo erotico",
                "pt" to "romance erotico",
            ),
            aliases = setOf("romance erotico", "novela erotica", "erotica", "erotico", "erotic romance"),
        ),
        LibgenGenrePreset(
            id = "comedy",
            defaultQueryTerm = "comedia",
            topics = listOf("f"),
            accentColorHex = 0xFF8C6226,
            queryByLanguage = mapOf(
                "es" to "comedia",
                "en" to "comedy",
                "fr" to "comedie",
                "de" to "komodie",
                "it" to "commedia",
                "pt" to "comedia",
            ),
            aliases = setOf("comedia", "comedy", "humor", "humorous"),
        ),
        LibgenGenrePreset(
            id = "fantasy",
            defaultQueryTerm = "fantasia",
            topics = listOf("f"),
            accentColorHex = 0xFF4B3D78,
            queryByLanguage = mapOf(
                "es" to "fantasia",
                "en" to "fantasy",
                "fr" to "fantasy",
                "de" to "fantasy",
                "it" to "fantasy",
                "pt" to "fantasia",
            ),
            aliases = setOf("fantasia", "fantasy"),
        ),
        LibgenGenrePreset(
            id = "scifi",
            defaultQueryTerm = "ciencia ficcion",
            topics = listOf("f"),
            accentColorHex = 0xFF25546E,
            queryByLanguage = mapOf(
                "es" to "ciencia ficcion",
                "en" to "science fiction",
                "fr" to "science fiction",
                "de" to "science fiction",
                "it" to "fantascienza",
                "pt" to "ficcao cientifica",
            ),
            aliases = setOf("ciencia ficcion", "sci-fi", "scifi", "science fiction"),
        ),
        LibgenGenrePreset(
            id = "thriller",
            defaultQueryTerm = "thriller",
            topics = listOf("f"),
            accentColorHex = 0xFF5A3333,
            queryByLanguage = mapOf(
                "es" to "thriller",
                "en" to "thriller",
                "fr" to "thriller",
                "de" to "thriller",
                "it" to "thriller",
                "pt" to "thriller",
            ),
            aliases = setOf("thriller", "suspense", "suspenso"),
        ),
        LibgenGenrePreset(
            id = "mystery",
            defaultQueryTerm = "novela negra",
            topics = listOf("f"),
            accentColorHex = 0xFF2F3E4E,
            queryByLanguage = mapOf(
                "es" to "novela negra",
                "en" to "mystery",
                "fr" to "roman policier",
                "de" to "krimi",
                "it" to "giallo",
                "pt" to "misterio",
            ),
            aliases = setOf("misterio", "mystery", "policiaca", "novela negra", "detective"),
        ),
        LibgenGenrePreset(
            id = "horror",
            defaultQueryTerm = "terror",
            topics = listOf("f"),
            accentColorHex = 0xFF47252B,
            queryByLanguage = mapOf(
                "es" to "terror",
                "en" to "horror",
                "fr" to "horreur",
                "de" to "horror",
                "it" to "horror",
                "pt" to "terror",
            ),
            aliases = setOf("terror", "horror", "miedo"),
        ),
        LibgenGenrePreset(
            id = "adventure",
            defaultQueryTerm = "aventura",
            topics = listOf("f"),
            accentColorHex = 0xFF2E5E4E,
            queryByLanguage = mapOf(
                "es" to "aventura",
                "en" to "adventure",
                "fr" to "aventure",
                "de" to "abenteuer",
                "it" to "avventura",
                "pt" to "aventura",
            ),
            aliases = setOf("aventura", "aventuras", "adventure"),
        ),
        LibgenGenrePreset(
            id = "historical",
            defaultQueryTerm = "novela historica",
            topics = listOf("f"),
            accentColorHex = 0xFF6B4F35,
            queryByLanguage = mapOf(
                "es" to "novela historica",
                "en" to "historical fiction",
                "fr" to "roman historique",
                "de" to "historischer roman",
                "it" to "romanzo storico",
                "pt" to "romance historico",
            ),
            aliases = setOf("historica", "novela historica", "historical", "historical fiction"),
        ),
        LibgenGenrePreset(
            id = "poetry",
            defaultQueryTerm = "poesia",
            topics = listOf("f"),
            accentColorHex = 0xFF684764,
            queryByLanguage = mapOf(
                "es" to "poesia",
                "en" to "poetry",
                "fr" to "poesie",
                "de" to "gedichte",
                "it" to "poesia",
                "pt" to "poesia",
            ),
            aliases = setOf("poesia", "poetry", "poemas"),
        ),
        LibgenGenrePreset(
            id = "comics",
            defaultQueryTerm = "comic",
            topics = listOf("c"),
            accentColorHex = 0xFF7D4E24,
            queryByLanguage = mapOf(
                "es" to "comic",
                "en" to "comic",
                "fr" to "bande dessinee",
            ),
            aliases = setOf("comic", "comics", "manga", "novela grafica"),
        ),
        LibgenGenrePreset(
            id = "history",
            defaultQueryTerm = "historia",
            topics = listOf("l"),
            accentColorHex = 0xFF5D5338,
            queryByLanguage = mapOf(
                "es" to "historia",
                "en" to "history",
                "fr" to "histoire",
                "de" to "geschichte",
                "it" to "storia",
                "pt" to "historia",
            ),
            aliases = setOf("historia", "history"),
        ),
        LibgenGenrePreset(
            id = "psychology",
            defaultQueryTerm = "psicologia",
            topics = listOf("l"),
            accentColorHex = 0xFF2D5964,
            queryByLanguage = mapOf(
                "es" to "psicologia",
                "en" to "psychology",
                "fr" to "psychologie",
                "de" to "psychologie",
                "it" to "psicologia",
                "pt" to "psicologia",
            ),
            aliases = setOf("psicologia", "psychology"),
        ),
        LibgenGenrePreset(
            id = "philosophy",
            defaultQueryTerm = "filosofia",
            topics = listOf("l"),
            accentColorHex = 0xFF475063,
            queryByLanguage = mapOf(
                "es" to "filosofia",
                "en" to "philosophy",
                "fr" to "philosophie",
                "de" to "philosophie",
                "it" to "filosofia",
                "pt" to "filosofia",
            ),
            aliases = setOf("filosofia", "philosophy"),
        ),
        LibgenGenrePreset(
            id = "selfhelp",
            defaultQueryTerm = "autoayuda",
            topics = listOf("l"),
            accentColorHex = 0xFF3A6247,
            queryByLanguage = mapOf(
                "es" to "autoayuda",
                "en" to "self help",
                "fr" to "developpement personnel",
                "de" to "selbsthilfe",
                "it" to "crescita personale",
                "pt" to "autoajuda",
            ),
            aliases = setOf("autoayuda", "self-help", "self help", "desarrollo personal"),
        ),
        LibgenGenrePreset(
            id = "programming",
            defaultQueryTerm = "programacion",
            topics = listOf("l"),
            accentColorHex = 0xFF2B4C66,
            queryByLanguage = mapOf(
                "es" to "programacion",
                "en" to "programming",
                "fr" to "programmation",
                "de" to "programmierung",
                "it" to "programmazione",
                "pt" to "programacao",
            ),
            aliases = setOf("programacion", "programming", "informatica", "software"),
        ),
    )

    /** Curated language options shown in the Discover language selector (`null` = all languages). */
    val supportedLanguages: List<String?> = listOf("es", "en", null, "fr", "de", "it", "pt")

    fun match(input: String): LibgenGenrePreset? {
        val key = stripAccents(input).lowercase(Locale.ROOT).trim()
        if (key.isEmpty()) return null
        return presets.firstOrNull { preset ->
            preset.id == key ||
                stripAccents(preset.defaultQueryTerm).lowercase(Locale.ROOT) == key ||
                key in preset.aliases ||
                preset.queryByLanguage.values.any { stripAccents(it).lowercase(Locale.ROOT) == key }
        }
    }

    private fun stripAccents(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD).replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
}
