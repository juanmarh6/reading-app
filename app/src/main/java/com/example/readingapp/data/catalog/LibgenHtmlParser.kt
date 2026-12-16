package com.example.readingapp.data.catalog

import org.json.JSONObject
import java.net.URL
import java.util.Locale

/**
 * Pure, dependency-free HTML and JSON parser for Library Genesis (LibGen+ /
 * `index.php`, `ads.php`, and `json.php` responses).
 *
 * Uses a quote-aware tag scanner so attributes containing markup such as
 * Bootstrap tooltips (`title="Add/Edit ... <br> ..."`) never break cell or
 * anchor extraction. Fails closed when the expected `#tablelibgen` catalog
 * structure is absent or a challenge/error page is detected.
 */
object LibgenHtmlParser {

    private val MD5_REGEX = Regex("(?i)md5=([0-9a-f]{32})")
    private val EDITION_ID_REGEX = Regex("(?i)edition\\.php\\?[^#\"']*\\bid=([0-9]+)")
    private val FILE_ID_REGEX = Regex("(?i)file\\.php\\?[^#\"']*\\bid=([0-9]+)")
    private val GET_PHP_KEY_REGEX = Regex("(?i)(?:^|/)get\\.php\\?[^#\"'\\s]*\\bkey=([A-Za-z0-9_-]+)")
    private val PAGINATOR_REGEX = Regex(
        """Paginator\(\s*["']paginator_example_top["']\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*,\s*["']([^"']+)["']""",
    )
    private val FILES_ZERO_REGEX = Regex("(?i)Files\\s*<span[^>]*>\\s*0\\s*</span>")
    private val SIZE_REGEX = Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s*(bytes?|b|kb|kib|mb|mib|gb|gib)\\b")
    private val ISBN_TOKEN_REGEX = Regex("[0-9Xx][0-9Xx\\-\\s]{8,16}[0-9Xx]")
    private val ENTITY_REGEX = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
    private val DIGITS = Regex("^[0-9]+$")

    private val CHALLENGE_MARKERS = listOf(
        "cf-browser-verification",
        "challenge-platform",
        "checking your browser",
        "just a moment...",
        "g-recaptcha",
        "h-captcha",
        "cf-turnstile",
    )

    private val LANGUAGE_NAME_TO_CODE: Map<String, String> = mapOf(
        "english" to "en",
        "spanish" to "es",
        "español" to "es",
        "castilian" to "es",
        "french" to "fr",
        "français" to "fr",
        "german" to "de",
        "deutsch" to "de",
        "italian" to "it",
        "italiano" to "it",
        "portuguese" to "pt",
        "português" to "pt",
        "russian" to "ru",
        "dutch" to "nl",
        "turkish" to "tr",
        "japanese" to "ja",
        "chinese" to "zh",
        "korean" to "ko",
        "polish" to "pl",
        "arabic" to "ar",
        "catalan" to "ca",
        "galician" to "gl",
        "basque" to "eu",
        "latin" to "la",
        "greek" to "el",
        "swedish" to "sv",
        "norwegian" to "no",
        "danish" to "da",
        "finnish" to "fi",
        "czech" to "cs",
        "ukrainian" to "uk",
        "romanian" to "ro",
        "hungarian" to "hu",
        "hebrew" to "he",
        "hindi" to "hi",
    )

    class LibgenParseException(message: String) : IllegalArgumentException(message)

    data class LibgenSearchItem(
        val workId: String,
        val editionId: String?,
        val fileId: String?,
        val title: String,
        val series: String?,
        val authors: List<String>,
        val publisher: String?,
        val year: String?,
        val languageRaw: String?,
        val languageCodes: List<String>,
        val pages: String?,
        val sizeLabel: String?,
        val sizeBytes: Long?,
        val extension: String?,
        val md5: String?,
        val isbns: List<String>,
        val coverPath: String? = null,
    )

    data class LibgenSearchPage(
        val items: List<LibgenSearchItem>,
        val currentPage: Int,
        val totalPages: Int,
        val nextPagePath: String?,
    )

    data class LibgenEditionDetail(
        val title: String?,
        val author: String?,
        val publisher: String?,
        val year: String?,
        val series: String?,
        val edition: String?,
        val pages: String?,
        val commentary: String?,
    )

    /**
     * Parses a LibGen `index.php` search results HTML page.
     *
     * Fails closed with [LibgenParseException] on anti-bot/challenge pages or
     * responses missing `#tablelibgen` without an explicit zero-result catalog
     * context.
     */
    fun parseSearchPage(html: String): LibgenSearchPage {
        val lower = html.lowercase(Locale.ROOT)
        if (CHALLENGE_MARKERS.any { lower.contains(it) }) {
            throw LibgenParseException("challenge or anti-bot page returned")
        }

        val tableBody = extractElementInnerHtmlById(html, "table", "tablelibgen")
            ?: if (FILES_ZERO_REGEX.containsMatchIn(html) && lower.contains("library genesis")) {
                return LibgenSearchPage(emptyList(), currentPage = 1, totalPages = 0, nextPagePath = null)
            } else {
                throw LibgenParseException("missing #tablelibgen search table")
            }

        val rows = extractTagBlocks(tableBody, "tr")
        val items = ArrayList<LibgenSearchItem>(rows.size)
        for (rowHtml in rows) {
            val cells = extractTableCells(rowHtml)
            if (cells.size < 9 || cells.first().isHeader) continue
            parseRow(cells.map { it.innerHtml })?.let { items.add(it) }
        }

        val paginator = PAGINATOR_REGEX.find(html)
        val totalPages = paginator?.groupValues?.get(1)?.toIntOrNull() ?: if (items.isEmpty()) 0 else 1
        val currentPage = paginator?.groupValues?.get(3)?.toIntOrNull() ?: 1
        val basePath = paginator?.groupValues?.get(4)?.let(::decodeHtmlEntities)?.trim()
        val nextPagePath = if (basePath != null && currentPage < totalPages && basePath.startsWith("/index.php?")) {
            "$basePath${currentPage + 1}"
        } else {
            null
        }

        return LibgenSearchPage(
            items = items,
            currentPage = currentPage,
            totalPages = totalPages,
            nextPagePath = nextPagePath,
        )
    }

    /**
     * Extracts the `get.php?md5=...&key=...` download link from a LibGen
     * `/ads.php?md5=...` landing page, resolved against [baseOrigin] (e.g.
     * `https://libgen.vg`). Returns null when no valid link is present.
     */
    fun parseDownloadLink(adsHtml: String, baseOrigin: String, expectedMd5: String? = null): String? {
        val lower = adsHtml.lowercase(Locale.ROOT)
        if (CHALLENGE_MARKERS.any { lower.contains(it) }) return null

        val anchors = extractAnchors(adsHtml)
        val normalizedExpected = expectedMd5?.lowercase(Locale.ROOT)
        for (anchor in anchors) {
            val rawHref = anchor.href?.trim()?.let(::decodeHtmlEntities) ?: continue
            if (!GET_PHP_KEY_REGEX.containsMatchIn(rawHref)) continue
            if (normalizedExpected != null) {
                val foundMd5 = MD5_REGEX.find(rawHref)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
                if (foundMd5 != null && foundMd5 != normalizedExpected) continue
            }
            val resolved = resolveSafeUrl(baseOrigin, rawHref) ?: continue
            return resolved
        }
        return null
    }

    /**
     * Parses a LibGen `/json.php?object=e&ids=<id>` identity-keyed object map.
     * Returns null when the response is `[]`, `{}`, or lacks [expectedEditionId].
     */
    fun parseEditionDetails(jsonText: String, expectedEditionId: String): LibgenEditionDetail? {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty() || trimmed == "[]" || trimmed == "{}") return null
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val entry = root.optJSONObject(expectedEditionId) ?: return null
        return LibgenEditionDetail(
            title = jsonString(entry, "title"),
            author = jsonString(entry, "author"),
            publisher = jsonString(entry, "publisher"),
            year = jsonString(entry, "year"),
            series = jsonString(entry, "series_name"),
            edition = jsonString(entry, "edition"),
            pages = jsonString(entry, "pages")?.takeIf { it != "0" },
            commentary = jsonString(entry, "commentary"),
        )
    }

    /** Parses a human-readable size label such as `979 kB` or `5.2 MB` into approximate bytes. */
    fun parseSizeBytes(label: String?): Long? {
        if (label.isNullOrBlank()) return null
        val match = SIZE_REGEX.find(label.trim()) ?: return null
        val value = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        if (!value.isFinite() || value < 0.0) return null
        val multiplier = when (match.groupValues[2].lowercase(Locale.ROOT)) {
            "b", "byte", "bytes" -> 1.0
            "kb", "kib" -> 1024.0
            "mb", "mib" -> 1024.0 * 1024.0
            "gb", "gib" -> 1024.0 * 1024.0 * 1024.0
            else -> return null
        }
        val bytes = value * multiplier
        return if (bytes > Long.MAX_VALUE.toDouble()) null else bytes.toLong()
    }

    /** Maps a LibGen language cell (e.g. `English`, `Spanish`, `es`) to ISO 639-1 codes when known. */
    fun normalizeLanguages(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val parts = raw.split(',', ';', '/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val result = LinkedHashSet<String>()
        for (part in parts) {
            val mapped = LANGUAGE_NAME_TO_CODE[part.lowercase(Locale.ROOT)]
                ?: CatalogSearchNormalization.normalizeLanguage(part)
            if (mapped != null) result.add(mapped)
        }
        return result.toList()
    }

    private fun parseRow(cells: List<String>): LibgenSearchItem? {
        // When `&covers=on` is enabled, LibGen prepends a cover-image column as cells[0]
        // (10 cells total instead of 9). Support both layouts seamlessly.
        val hasCoverColumn = cells.size >= 10 &&
            (cells[0].contains("<img", ignoreCase = true) ||
                (!EDITION_ID_REGEX.containsMatchIn(cells[0]) && EDITION_ID_REGEX.containsMatchIn(cells[1])))
        val offset = if (hasCoverColumn) 1 else 0
        if (cells.size < offset + 9) return null

        val coverPath = if (hasCoverColumn) {
            extractFirstImgSrc(cells[0])
                ?.let(::decodeHtmlEntities)
                ?.trim()
                ?.takeIf { src ->
                    src.isNotEmpty() &&
                        !src.contains("no_cover", ignoreCase = true) &&
                        !src.startsWith("data:", ignoreCase = true)
                }
        } else null

        val titleCell = cells[offset]
        val anchors = extractAnchors(titleCell)
        val editionAnchors = anchors.filter { anchor ->
            val href = anchor.href ?: return@filter false
            EDITION_ID_REGEX.containsMatchIn(href)
        }

        val primaryEditionAnchor = editionAnchors.firstOrNull { stripTags(it.innerHtml).isNotBlank() }
            ?: editionAnchors.firstOrNull()
        val editionId = primaryEditionAnchor?.href
            ?.let { EDITION_ID_REGEX.find(it)?.groupValues?.get(1) }
            ?.takeIf { DIGITS.matches(it) && it.toLongOrNull()?.let { v -> v > 0L } == true }

        val series = extractTagBlocks(titleCell, "b")
            .firstOrNull()
            ?.let(::stripTags)
            ?.takeIf { it.isNotBlank() }

        val title = primaryEditionAnchor?.innerHtml
            ?.let(::stripTags)
            ?.takeIf { it.isNotBlank() }
            ?: series
            ?: stripTags(titleCell)
        if (title.isBlank()) return null

        val isbns = extractIsbns(titleCell, editionAnchors.drop(1))

        val authors = parseAuthors(stripTags(cells[offset + 1]), title)
        val publisher = stripTags(cells[offset + 2]).ifBlank { null }
        val year = stripTags(cells[offset + 3]).ifBlank { null }
        val languageRaw = stripTags(cells[offset + 4]).ifBlank { null }
        val languageCodes = normalizeLanguages(languageRaw)
        val pages = stripTags(cells[offset + 5]).takeIf { it.isNotBlank() && it != "0" }

        val sizeCell = cells[offset + 6]
        val fileId = extractAnchors(sizeCell)
            .firstNotNullOfOrNull { anchor ->
                anchor.href?.let { FILE_ID_REGEX.find(it)?.groupValues?.get(1) }
            }
            ?.takeIf { DIGITS.matches(it) && it.toLongOrNull()?.let { v -> v > 0L } == true }
        val sizeLabel = stripTags(sizeCell).ifBlank { null }
        val sizeBytes = parseSizeBytes(sizeLabel)

        val extension = stripTags(cells[offset + 7]).lowercase(Locale.ROOT).ifBlank { null }

        val mirrorCell = cells[offset + 8]
        val md5 = extractMd5(mirrorCell)

        val workId = fileId ?: md5 ?: editionId ?: return null

        return LibgenSearchItem(
            workId = workId,
            editionId = editionId,
            fileId = fileId,
            title = title,
            series = series?.takeIf { !it.equals(title, ignoreCase = true) },
            authors = authors,
            publisher = publisher,
            year = year,
            languageRaw = languageRaw,
            languageCodes = languageCodes,
            pages = pages,
            sizeLabel = sizeLabel,
            sizeBytes = sizeBytes,
            extension = extension,
            md5 = md5,
            isbns = isbns,
            coverPath = coverPath,
        )
    }

    private fun extractFirstImgSrc(html: String): String? {
        var pos = 0
        val n = html.length
        while (pos < n) {
            val lt = html.indexOf('<', pos)
            if (lt < 0) return null
            val tagEnd = findTagEnd(html, lt)
            if (tagEnd < 0) return null
            val rawTag = html.substring(lt + 1, tagEnd).trimStart()
            if (!rawTag.startsWith("/") && parseTagName(rawTag).equals("img", ignoreCase = true)) {
                return extractAttribute(rawTag, "src")
            }
            pos = tagEnd + 1
        }
        return null
    }

    private fun parseAuthors(raw: String, title: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val parts = raw.split(';')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(title, ignoreCase = true) }
            .distinct()
        return if (parts.isNotEmpty()) parts else listOf(raw.trim())
    }

    private fun extractIsbns(titleCell: String, extraEditionAnchors: List<HtmlAnchor>): List<String> {
        val candidates = ArrayList<String>()
        for (anchor in extraEditionAnchors) {
            candidates.add(stripTags(anchor.innerHtml))
        }
        for (fontText in extractTagBlocks(titleCell, "font")) {
            candidates.add(stripTags(fontText))
        }
        val result = LinkedHashSet<String>()
        for (candidate in candidates) {
            for (match in ISBN_TOKEN_REGEX.findAll(candidate)) {
                CatalogSearchNormalization.normalizeIsbn(match.value)?.let(result::add)
            }
        }
        return result.toList()
    }

    private fun extractMd5(mirrorCell: String): String? {
        val anchors = extractAnchors(mirrorCell)
        // Prefer the primary LibGen ads.php mirror link first.
        for (anchor in anchors) {
            val href = anchor.href ?: continue
            if (href.contains("ads.php", ignoreCase = true)) {
                MD5_REGEX.find(href)?.groupValues?.get(1)?.lowercase(Locale.ROOT)?.let { return it }
            }
        }
        for (anchor in anchors) {
            val href = anchor.href ?: continue
            MD5_REGEX.find(href)?.groupValues?.get(1)?.lowercase(Locale.ROOT)?.let { return it }
        }
        return null
    }

    private fun resolveSafeUrl(baseOrigin: String, rawHref: String): String? {
        val trimmed = rawHref.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("javascript:") || lower.startsWith("data:") || lower.startsWith("vbscript:")) {
            return null
        }
        return runCatching {
            val base = URL(baseOrigin.trimEnd('/') + "/")
            val baseScheme = base.protocol.lowercase(Locale.ROOT)
            if (baseScheme != "https" && baseScheme != "http") return null
            val resolved = URL(base, trimmed)
            val resolvedScheme = resolved.protocol.lowercase(Locale.ROOT)
            // Never allow protocol downgrade (e.g. https -> http) or non-HTTP(S) schemes.
            if (resolvedScheme != baseScheme && !(baseScheme == "http" && resolvedScheme == "https")) return null
            resolved.toString()
        }.getOrNull()
    }

    private fun jsonString(obj: JSONObject, key: String): String? {
        val raw = obj.opt(key) ?: return null
        if (raw === JSONObject.NULL) return null
        val text = raw.toString().trim()
        return text.ifBlank { null }
    }

    // --- Quote-aware lightweight HTML scanner ---

    private data class HtmlAnchor(val href: String?, val innerHtml: String)
    private data class TableCell(val isHeader: Boolean, val innerHtml: String)

    /**
     * Finds the inner HTML of the first `<tagName ... id="targetId" ...>...</tagName>`
     * element, tracking nested tags of the same name and ignoring `>` inside quoted
     * attribute values.
     */
    private fun extractElementInnerHtmlById(html: String, tagName: String, targetId: String): String? {
        var pos = 0
        val n = html.length
        while (pos < n) {
            val lt = html.indexOf('<', pos)
            if (lt < 0) return null
            val tagEnd = findTagEnd(html, lt)
            if (tagEnd < 0) return null
            val rawTag = html.substring(lt + 1, tagEnd)
            val parsedName = parseTagName(rawTag)
            if (parsedName.equals(tagName, ignoreCase = true) && !rawTag.trimStart().startsWith("/")) {
                val idValue = extractAttribute(rawTag, "id")
                if (idValue.equals(targetId, ignoreCase = true)) {
                    val contentStart = tagEnd + 1
                    val closingStart = findMatchingClose(html, contentStart, tagName)
                    return if (closingStart >= 0) html.substring(contentStart, closingStart) else null
                }
            }
            pos = tagEnd + 1
        }
        return null
    }

    private fun extractTagBlocks(html: String, tagName: String): List<String> {
        val blocks = ArrayList<String>()
        var pos = 0
        val n = html.length
        while (pos < n) {
            val lt = html.indexOf('<', pos)
            if (lt < 0) break
            val tagEnd = findTagEnd(html, lt)
            if (tagEnd < 0) break
            val rawTag = html.substring(lt + 1, tagEnd)
            val trimmed = rawTag.trimStart()
            if (!trimmed.startsWith("/") && parseTagName(trimmed).equals(tagName, ignoreCase = true)) {
                val contentStart = tagEnd + 1
                val closeStart = findMatchingClose(html, contentStart, tagName)
                if (closeStart >= 0) {
                    blocks.add(html.substring(contentStart, closeStart))
                    val closeEnd = findTagEnd(html, closeStart)
                    pos = if (closeEnd >= 0) closeEnd + 1 else closeStart + 1
                    continue
                }
            }
            pos = tagEnd + 1
        }
        return blocks
    }

    private fun extractTableCells(rowHtml: String): List<TableCell> {
        val cells = ArrayList<TableCell>()
        var pos = 0
        val n = rowHtml.length
        while (pos < n) {
            val lt = rowHtml.indexOf('<', pos)
            if (lt < 0) break
            val tagEnd = findTagEnd(rowHtml, lt)
            if (tagEnd < 0) break
            val rawTag = rowHtml.substring(lt + 1, tagEnd).trimStart()
            if (!rawTag.startsWith("/")) {
                val name = parseTagName(rawTag).lowercase(Locale.ROOT)
                if (name == "td" || name == "th") {
                    val contentStart = tagEnd + 1
                    val closeStart = findMatchingClose(rowHtml, contentStart, name)
                    if (closeStart >= 0) {
                        cells.add(TableCell(isHeader = name == "th", innerHtml = rowHtml.substring(contentStart, closeStart)))
                        val closeEnd = findTagEnd(rowHtml, closeStart)
                        pos = if (closeEnd >= 0) closeEnd + 1 else closeStart + 1
                        continue
                    }
                }
            }
            pos = tagEnd + 1
        }
        return cells
    }

    private fun extractAnchors(html: String): List<HtmlAnchor> {
        val anchors = ArrayList<HtmlAnchor>()
        var pos = 0
        val n = html.length
        while (pos < n) {
            val lt = html.indexOf('<', pos)
            if (lt < 0) break
            val tagEnd = findTagEnd(html, lt)
            if (tagEnd < 0) break
            val rawTag = html.substring(lt + 1, tagEnd)
            val trimmed = rawTag.trimStart()
            if (!trimmed.startsWith("/") && parseTagName(trimmed).equals("a", ignoreCase = true)) {
                val href = extractAttribute(trimmed, "href")
                val contentStart = tagEnd + 1
                val closeStart = findMatchingClose(html, contentStart, "a")
                if (closeStart >= 0) {
                    anchors.add(HtmlAnchor(href, html.substring(contentStart, closeStart)))
                    val closeEnd = findTagEnd(html, closeStart)
                    pos = if (closeEnd >= 0) closeEnd + 1 else closeStart + 1
                    continue
                }
            }
            pos = tagEnd + 1
        }
        return anchors
    }

    private fun findMatchingClose(html: String, startPos: Int, tagName: String): Int {
        var depth = 1
        var pos = startPos
        val n = html.length
        while (pos < n) {
            val lt = html.indexOf('<', pos)
            if (lt < 0) return -1
            val tagEnd = findTagEnd(html, lt)
            if (tagEnd < 0) return -1
            val raw = html.substring(lt + 1, tagEnd).trim()
            if (raw.startsWith("/")) {
                val name = parseTagName(raw.substring(1))
                if (name.equals(tagName, ignoreCase = true)) {
                    depth--
                    if (depth == 0) return lt
                }
            } else if (!raw.startsWith("!") && !raw.endsWith("/")) {
                val name = parseTagName(raw)
                if (name.equals(tagName, ignoreCase = true)) {
                    depth++
                }
            }
            pos = tagEnd + 1
        }
        return -1
    }

    /**
     * Finds the closing `>` of an HTML tag starting at [openLt], respecting
     * single and double quoted attribute values (including stray extra quotes
     * like `class="foo""` seen in LibGen markup).
     */
    private fun findTagEnd(html: String, openLt: Int): Int {
        if (openLt + 3 < html.length && html.startsWith("<!--", openLt)) {
            val commentEnd = html.indexOf("-->", openLt + 4)
            return if (commentEnd >= 0) commentEnd + 2 else -1
        }
        var i = openLt + 1
        var quote: Char = 0.toChar()
        var lastNonWs: Char = 0.toChar()
        val n = html.length
        while (i < n) {
            val c = html[i]
            if (quote != 0.toChar()) {
                if (c == quote) {
                    quote = 0.toChar()
                    lastNonWs = c
                }
            } else {
                when (c) {
                    '>' -> return i
                    '"', '\'' -> {
                        // Only enter attribute-value quoting right after `=`;
                        // stray doubled quotes like `class="foo""` stay outside quote mode.
                        if (lastNonWs == '=') quote = c
                        lastNonWs = c
                    }
                    else -> if (!c.isWhitespace()) lastNonWs = c
                }
            }
            i++
        }
        return -1
    }

    private fun parseTagName(rawTag: String): String {
        val trimmed = rawTag.trimStart()
        var end = 0
        while (end < trimmed.length) {
            val c = trimmed[end]
            if (c.isLetterOrDigit() || c == '-' || c == '_') end++ else break
        }
        return trimmed.substring(0, end)
    }

    private fun extractAttribute(rawTag: String, attrName: String): String? {
        var i = parseTagName(rawTag).length
        val n = rawTag.length
        while (i < n) {
            while (i < n && rawTag[i].isWhitespace()) i++
            if (i >= n || rawTag[i] == '/') break
            val nameStart = i
            while (i < n && !rawTag[i].isWhitespace() && rawTag[i] != '=' && rawTag[i] != '/') i++
            val name = rawTag.substring(nameStart, i)
            while (i < n && rawTag[i].isWhitespace()) i++
            var value: String? = null
            if (i < n && rawTag[i] == '=') {
                i++
                while (i < n && rawTag[i].isWhitespace()) i++
                if (i < n && (rawTag[i] == '"' || rawTag[i] == '\'')) {
                    val q = rawTag[i++]
                    val valStart = i
                    while (i < n && rawTag[i] != q) i++
                    value = rawTag.substring(valStart, i)
                    if (i < n && rawTag[i] == q) i++
                } else {
                    val valStart = i
                    while (i < n && !rawTag[i].isWhitespace() && rawTag[i] != '/') i++
                    value = rawTag.substring(valStart, i)
                }
            }
            if (name.equals(attrName, ignoreCase = true)) {
                return value
            }
        }
        return null
    }

    /** Strips HTML tags cleanly (respecting quoted attributes), decodes entities, and collapses whitespace. */
    internal fun stripTags(html: String): String {
        val out = StringBuilder(html.length)
        var pos = 0
        val n = html.length
        while (pos < n) {
            val lt = html.indexOf('<', pos)
            if (lt < 0) {
                out.append(html, pos, n)
                break
            }
            if (lt > pos) out.append(html, pos, lt)
            val tagEnd = findTagEnd(html, lt)
            if (tagEnd < 0) break
            out.append(' ')
            pos = tagEnd + 1
        }
        return decodeHtmlEntities(out.toString())
            .replace('\u00A0', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    internal fun decodeHtmlEntities(input: String): String =
        ENTITY_REGEX.replace(input) { match ->
            val token = match.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) ->
                    token.substring(2).toIntOrNull(16)?.let { codePoint ->
                        if (Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else match.value
                    } ?: match.value
                token.startsWith("#") ->
                    token.substring(1).toIntOrNull()?.let { codePoint ->
                        if (Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else match.value
                    } ?: match.value
                else -> when (token.lowercase(Locale.ROOT)) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "nbsp" -> " "
                    else -> match.value
                }
            }
        }
}
