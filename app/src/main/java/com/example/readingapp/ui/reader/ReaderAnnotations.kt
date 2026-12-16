package com.example.readingapp.ui.reader

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import com.example.readingapp.R
import com.example.readingapp.ReaderBookmark
import com.example.readingapp.ReaderHighlight
import org.json.JSONObject
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.ExperimentalDecorator
import org.readium.r2.shared.publication.Locator
import kotlin.math.roundToInt

/** Curated reading annotation palette tuned for legibility across Light, Sepia, Dark, and AMOLED themes. */
enum class AnnotationColor(
    val id: String,
    val decorationTint: Int,
    val swatchArgb: Long,
    @StringRes val labelRes: Int,
) {
    YELLOW(
        id = "yellow",
        decorationTint = 0xFFF4B92E.toInt(),
        swatchArgb = 0xFFF4B92E,
        labelRes = R.string.annotation_color_yellow,
    ),
    GREEN(
        id = "green",
        decorationTint = 0xFF34C47C.toInt(),
        swatchArgb = 0xFF34C47C,
        labelRes = R.string.annotation_color_green,
    ),
    BLUE(
        id = "blue",
        decorationTint = 0xFF429BF5.toInt(),
        swatchArgb = 0xFF429BF5,
        labelRes = R.string.annotation_color_blue,
    ),
    PINK(
        id = "pink",
        decorationTint = 0xFFF0678A.toInt(),
        swatchArgb = 0xFFF0678A,
        labelRes = R.string.annotation_color_pink,
    ),
    PURPLE(
        id = "purple",
        decorationTint = 0xFFA478F2.toInt(),
        swatchArgb = 0xFFA478F2,
        labelRes = R.string.annotation_color_purple,
    );

    val swatchColor: Color get() = Color(swatchArgb)

    companion object {
        fun fromId(id: String?): AnnotationColor =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: YELLOW

        fun fromIdOrNull(id: String?): AnnotationColor? =
            if (id.isNullOrBlank()) null else entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

/** Visual presentation for a saved reader highlight or standalone position note. */
enum class AnnotationStyle(val id: String) {
    HIGHLIGHT("highlight"),
    UNDERLINE("underline"),
    NOTE("note");

    companion object {
        fun fromId(id: String?): AnnotationStyle =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: HIGHLIGHT
    }
}

/** Category filter for the in-reader annotations pane. */
enum class AnnotationFilter {
    ALL,
    HIGHLIGHTS,
    UNDERLINES,
    WITH_NOTE,
}

/** Pure helpers for annotations, Readium decorations, filtering, and export. */
object ReaderAnnotations {
    const val HIGHLIGHTS_DECORATION_GROUP = "user_highlights"

    /** Filters highlights by category and optional color tag. */
    fun filterHighlights(
        items: List<ReaderHighlight>,
        filter: AnnotationFilter,
        colorFilter: AnnotationColor? = null,
    ): List<ReaderHighlight> = items.filter { item ->
        val style = AnnotationStyle.fromId(item.style)
        val matchesCategory = when (filter) {
            AnnotationFilter.ALL -> true
            AnnotationFilter.HIGHLIGHTS -> style == AnnotationStyle.HIGHLIGHT
            AnnotationFilter.UNDERLINES -> style == AnnotationStyle.UNDERLINE
            AnnotationFilter.WITH_NOTE -> !item.note.isNullOrBlank() || style == AnnotationStyle.NOTE
        }
        val matchesColor = colorFilter == null || AnnotationColor.fromId(item.color) == colorFilter
        matchesCategory && matchesColor
    }

    /** Returns annotations anchored to a specific 0-based PDF page (stored as `page=<1-based>` in locator fragments). */
    fun highlightsForPdfPage(items: List<ReaderHighlight>, pageIndex: Int): List<ReaderHighlight> {
        val targetFragment = "page=${pageIndex + 1}"
        return items.filter { item ->
            extractPdfPageFragment(item.locatorJson) == targetFragment
        }
    }

    internal fun extractPdfPageFragment(locatorJson: String): String? =
        runCatching {
            val locations = JSONObject(locatorJson).optJSONObject("locations") ?: return@runCatching null
            val fragments = locations.optJSONArray("fragments") ?: return@runCatching null
            for (i in 0 until fragments.length()) {
                val value = fragments.optString(i)
                if (value.startsWith("page=")) return@runCatching value
            }
            null
        }.getOrNull()

    /** Converts persisted highlights with text anchors into Readium EPUB decorations. */
    @OptIn(ExperimentalDecorator::class)
    fun toReadiumDecorations(
        items: List<ReaderHighlight>,
        activeHighlightId: String? = null,
    ): List<Decoration> = items.mapNotNull { item ->
        val style = AnnotationStyle.fromId(item.style)
        if (style == AnnotationStyle.NOTE) return@mapNotNull null
        val locator = runCatching { Locator.fromJSON(JSONObject(item.locatorJson)) }.getOrNull()
            ?: return@mapNotNull null
        val color = AnnotationColor.fromId(item.color)
        val isActive = activeHighlightId != null && activeHighlightId == item.id
        val decorationStyle: Decoration.Style = when (style) {
            AnnotationStyle.UNDERLINE -> Decoration.Style.Underline(tint = color.decorationTint, isActive = isActive)
            AnnotationStyle.HIGHLIGHT, AnnotationStyle.NOTE -> Decoration.Style.Highlight(tint = color.decorationTint, isActive = isActive)
        }
        Decoration(
            id = item.id,
            locator = locator,
            style = decorationStyle,
        )
    }

    /** Formats a single quote (with optional personal note) for sharing via Android's share sheet. */
    fun formatQuoteShare(
        quote: String,
        note: String?,
        bookTitle: String,
        bookAuthor: String,
    ): String = buildString {
        val cleanQuote = quote.trim()
        val cleanNote = note?.trim().orEmpty()
        if (cleanQuote.isNotEmpty()) {
            append("«").append(cleanQuote).append("»")
        }
        if (cleanNote.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n")
            append(cleanNote)
        }
        val attribution = buildList {
            if (bookTitle.isNotBlank()) add(bookTitle.trim())
            if (bookAuthor.isNotBlank() && !bookAuthor.equals("Unknown author", ignoreCase = true)) {
                add(bookAuthor.trim())
            }
        }.joinToString(" — ")
        if (attribution.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n— ")
            append(attribution)
        }
    }

    /** Builds a clean Markdown export of all bookmarks, highlights, underlines, and notes for a book. */
    fun formatBookAnnotationsExport(
        bookTitle: String,
        bookAuthor: String,
        bookmarks: List<ReaderBookmark>,
        highlights: List<ReaderHighlight>,
    ): String = buildString {
        val safeTitle = bookTitle.trim().ifBlank { "Libro" }
        append("# ").append(safeTitle)
        if (bookAuthor.isNotBlank() && !bookAuthor.equals("Unknown author", ignoreCase = true)) {
            append("\n*").append(bookAuthor.trim()).append("*")
        }

        if (highlights.isNotEmpty()) {
            append("\n\n## Subrayados y notas\n")
            highlights.sortedBy { progressionSortKey(it.locatorJson, it.createdAt) }.forEach { item ->
                val style = AnnotationStyle.fromId(item.style)
                val styleTag = when (style) {
                    AnnotationStyle.HIGHLIGHT -> "Resaltado"
                    AnnotationStyle.UNDERLINE -> "Subrayado"
                    AnnotationStyle.NOTE -> "Nota"
                }
                val percent = locatorPercent(item.locatorJson)
                val headerParts = buildList {
                    if (item.chapterTitle.isNotBlank()) add(item.chapterTitle.trim())
                    if (percent != null) add("$percent%")
                    add(styleTag)
                }
                append("\n### ").append(headerParts.joinToString(" · ")).append("\n")
                if (item.selectedText.isNotBlank()) {
                    append("> ").append(item.selectedText.trim().replace("\n", "\n> ")).append("\n")
                }
                val cleanNote = item.note?.trim().orEmpty()
                if (cleanNote.isNotEmpty()) {
                    append("\n").append(cleanNote).append("\n")
                }
            }
        }

        if (bookmarks.isNotEmpty()) {
            append("\n\n## Marcadores\n")
            bookmarks.sortedBy { progressionSortKey(it.locatorJson, it.createdAt) }.forEach { item ->
                val percent = locatorPercent(item.locatorJson)
                val label = item.title.trim().ifBlank { "Marcador" }
                append("\n- **").append(label).append("**")
                if (percent != null) append(" (").append(percent).append("%)")
                val cleanNote = item.note?.trim().orEmpty()
                if (cleanNote.isNotEmpty()) {
                    append("\n  ").append(cleanNote.replace("\n", "\n  "))
                }
                append("\n")
            }
        }
    }.trim()

    private fun locatorPercent(locatorJson: String): Int? =
        runCatching {
            val locations = JSONObject(locatorJson).optJSONObject("locations") ?: return@runCatching null
            val total = if (locations.has("totalProgression")) locations.getDouble("totalProgression") else null
            val value = total ?: locations.optDouble("progression").takeIf { locations.has("progression") } ?: return@runCatching null
            (value * 100.0).roundToInt().coerceIn(0, 100)
        }.getOrNull()

    private fun progressionSortKey(locatorJson: String, createdAt: Long): Double =
        runCatching {
            val locations = JSONObject(locatorJson).optJSONObject("locations")
            val total = if (locations != null && locations.has("totalProgression")) locations.getDouble("totalProgression") else null
            total ?: (createdAt.toDouble() / 1e15)
        }.getOrDefault(createdAt.toDouble() / 1e15)
}
