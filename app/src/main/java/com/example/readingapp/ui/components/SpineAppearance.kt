package com.example.readingapp.ui.components

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.util.LruCache
import com.example.readingapp.Book
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Editorial spine finish variations so a bookshelf looks naturally curated rather than uniform.
 */
enum class SpineStyle {
    CLASSIC_BANDED,
    MODERN_CLEAN,
    DUOTONE_CAP,
    FRAMED_LABEL,
}

/**
 * Extracted or fallback color palette for a book's spine and editorial back cover.
 */
data class SpinePalette(
    val baseArgb: Int,
    val accentArgb: Int,
    val textArgb: Int,
    val secondaryTextArgb: Int,
    val isDarkBase: Boolean,
)

/**
 * Deterministic visual parameters for rendering a single book spine on a shelf.
 */
data class SpineGeometry(
    val widthDp: Int,
    val heightDp: Int,
    val style: SpineStyle,
    val authorShort: String,
    val monogram: String,
)

/**
 * Pure color extraction, contrast adjustment, and editorial geometry calculations for book spines.
 */
object SpineAppearance {

    private val fallbackPalettes: List<Pair<Int, Int>> = listOf(
        0xFF22463D.toInt() to 0xFFE5C17B.toInt(), // Deep forest & gold
        0xFF6B2632.toInt() to 0xFFF2CA80.toInt(), // Burgundy & warm gold
        0xFF1B2E4B.toInt() to 0xFF8ECAE6.toInt(), // Midnight navy & ice blue
        0xFF934624.toInt() to 0xFFF7D38A.toInt(), // Terracotta & sand gold
        0xFF3D2F52.toInt() to 0xFFD9B97B.toInt(), // Plum & brass
        0xFF2B313A.toInt() to 0xFFE07A5F.toInt(), // Slate & coral
        0xFF5B4631.toInt() to 0xFFE2C07D.toInt(), // Espresso leather & gold
        0xFF264E5E.toInt() to 0xFFF3C65F.toInt(), // Petrol blue & ochre
        0xFFD2C3A8.toInt() to 0xFF6E3B2B.toInt(), // Warm linen & rust
        0xFF3E5242.toInt() to 0xFFE8D5A8.toInt(), // Sage cloth & cream
    )

    private const val LIGHT_TEXT_ARGB: Int = 0xFFF6F0E4.toInt()
    private const val LIGHT_SUBTEXT_ARGB: Int = 0xCCF6F0E4.toInt()
    private const val DARK_TEXT_ARGB: Int = 0xFF1D1A15.toInt()
    private const val DARK_SUBTEXT_ARGB: Int = 0xBD1D1A15.toInt()

    private const val MIN_SPINE_WIDTH_DP = 38
    private const val MAX_SPINE_WIDTH_DP = 64
    private const val MIN_SPINE_HEIGHT_DP = 160
    private const val MAX_SPINE_HEIGHT_DP = 188
    private const val MIN_PAGES_REF = 60.0
    private const val MAX_PAGES_REF = 1100.0
    private const val MIN_3D_SPINE_DP = 24
    private const val MAX_3D_SPINE_DP = 44

    fun fallbackSeed(book: Book): Int =
        (book.id.hashCode() * 31) xor (book.title.lowercase().hashCode() * 17) xor book.author.lowercase().hashCode()

    fun fallbackPalette(seed: Int): SpinePalette {
        val (base, accent) = fallbackPalettes[positiveMod(seed, fallbackPalettes.size)]
        return buildAccessiblePalette(base, accent)
    }

    /**
     * Computes organic, deterministic spine width, height, editorial style, and compact labels.
     * Prefers [Book.pageCount] when known, falling back cleanly to file size / deterministic bounds.
     */
    fun geometryFor(book: Book, fileSizeBytes: Long? = null): SpineGeometry {
        val seed = fallbackSeed(book)
        val widthDp = computeWidthDp(seed, book.format, book.pageCount, fileSizeBytes)
        val heightDp = MIN_SPINE_HEIGHT_DP + positiveMod(seed ushr 5, MAX_SPINE_HEIGHT_DP - MIN_SPINE_HEIGHT_DP + 1)
        val style = SpineStyle.entries[positiveMod(seed ushr 11, SpineStyle.entries.size)]
        return SpineGeometry(
            widthDp = widthDp,
            heightDp = heightDp,
            style = style,
            authorShort = formatAuthorInitials(book.author),
            monogram = formatMonogram(book.title),
        )
    }

    /**
     * Maps page count onto a realistic, bounded 3D book thickness for the detail inspector.
     */
    fun detailSpineWidthDp(book: Book, fileSizeBytes: Long? = null): Int {
        val pages = book.pageCount?.takeIf { it > 0 }
        if (pages != null) {
            val t = normalizedPageFraction(pages)
            return (MIN_3D_SPINE_DP + t * (MAX_3D_SPINE_DP - MIN_3D_SPINE_DP))
                .roundToInt()
                .coerceIn(MIN_3D_SPINE_DP, MAX_3D_SPINE_DP)
        }
        val shelfW = computeWidthDp(fallbackSeed(book), book.format, null, fileSizeBytes)
        val ratio = (shelfW - MIN_SPINE_WIDTH_DP).toFloat() / (MAX_SPINE_WIDTH_DP - MIN_SPINE_WIDTH_DP).toFloat()
        return (MIN_3D_SPINE_DP + ratio * (MAX_3D_SPINE_DP - MIN_3D_SPINE_DP))
            .roundToInt()
            .coerceIn(MIN_3D_SPINE_DP, MAX_3D_SPINE_DP)
    }

    internal fun computeWidthDp(
        seed: Int,
        format: String,
        pageCount: Int? = null,
        fileSizeBytes: Long? = null,
    ): Int {
        if (pageCount != null && pageCount > 0) {
            val t = normalizedPageFraction(pageCount)
            val width = (MIN_SPINE_WIDTH_DP + t * (MAX_SPINE_WIDTH_DP - MIN_SPINE_WIDTH_DP)).roundToInt()
            return width.coerceIn(MIN_SPINE_WIDTH_DP, MAX_SPINE_WIDTH_DP)
        }
        val jitter = positiveMod(seed, 5) - 2 // -2..+2 dp natural variation
        val baseWidth = if (fileSizeBytes != null && fileSizeBytes > 0L) {
            val kb = fileSizeBytes / 1024L
            val normalized = when {
                format.equals("pdf", ignoreCase = true) -> when {
                    kb < 1_500L -> 44
                    kb < 6_000L -> 48
                    kb < 18_000L -> 52
                    else -> 56
                }
                else -> when {
                    kb < 350L -> 42
                    kb < 900L -> 47
                    kb < 2_500L -> 51
                    else -> 56
                }
            }
            normalized + jitter
        } else {
            42 + positiveMod(seed ushr 2, 13) // 42..54 dp balanced fallback
        }
        return baseWidth.coerceIn(MIN_SPINE_WIDTH_DP, MAX_SPINE_WIDTH_DP)
    }

    private fun normalizedPageFraction(pageCount: Int): Double {
        val clamped = pageCount.toDouble().coerceIn(MIN_PAGES_REF, MAX_PAGES_REF)
        val minSqrt = kotlin.math.sqrt(MIN_PAGES_REF)
        val maxSqrt = kotlin.math.sqrt(MAX_PAGES_REF)
        return ((kotlin.math.sqrt(clamped) - minSqrt) / (maxSqrt - minSqrt)).coerceIn(0.0, 1.0)
    }

    /**
     * Formats an author name into compact spine-foot initials (e.g. "Patrick Rothfuss" -> "P.R.")
     * so narrow spines never degrade into truncated ellipses.
     */
    fun formatAuthorInitials(author: String): String {
        val clean = author.trim()
        if (clean.isEmpty() || clean.equals("Unknown author", ignoreCase = true)) return ""
        val firstAuthor = clean.split(',', ';', '&', '/').firstOrNull()?.trim().orEmpty()
        val tokens = firstAuthor
            .split(Regex("\\s+"))
            .map { it.trim('.', '-', '\'', '"', '(', ')') }
            .filter { it.isNotEmpty() && it.any(Char::isLetter) }
        if (tokens.isEmpty()) return ""
        return when (tokens.size) {
            1 -> tokens[0].take(3).uppercase()
            2 -> "${tokens[0].first().uppercaseChar()}.${tokens[1].first().uppercaseChar()}."
            else -> "${tokens.first().first().uppercaseChar()}.${tokens.last().first().uppercaseChar()}."
        }
    }

    /**
     * Generates a 2-letter editorial monogram from the book title for cover/spine ornaments.
     */
    fun formatMonogram(title: String): String {
        val clean = title.trim()
        if (clean.isEmpty() || clean.equals("Untitled book", ignoreCase = true)) return "LB"
        val stopWords = setOf("el", "la", "los", "las", "un", "una", "de", "del", "the", "a", "an", "of", "and", "y")
        val words = clean
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotBlank() }
        val significant = words.filterNot { it.lowercase() in stopWords }.ifEmpty { words }
        return when {
            significant.isEmpty() -> "LB"
            significant.size == 1 -> significant[0].take(2).uppercase()
            else -> "${significant[0].first().uppercaseChar()}${significant[1].first().uppercaseChar()}"
        }
    }

    /**
     * Samples a cover [Bitmap] on a lightweight grid (left edge + full body) to derive a realistic
     * hardcover spine palette with guaranteed readable contrast.
     */
    fun extractFromBitmap(bitmap: Bitmap, fallbackSeed: Int): SpinePalette {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return fallbackPalette(fallbackSeed)
        }
        val cols = 20
        val rows = 28
        val leftCols = 4 // Left ~20% where the cover wraps into the physical spine
        val leftPixels = IntArray(leftCols * rows)
        val bodyPixels = IntArray(cols * rows)
        var leftIdx = 0
        var bodyIdx = 0
        val w = bitmap.width
        val h = bitmap.height
        for (r in 0 until rows) {
            val y = ((r + 0.5f) * h / rows).toInt().coerceIn(0, h - 1)
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * w / cols).toInt().coerceIn(0, w - 1)
                val px = bitmap.getPixel(x, y)
                bodyPixels[bodyIdx++] = px
                if (c < leftCols) {
                    leftPixels[leftIdx++] = px
                }
            }
        }
        return extractFromPixels(leftPixels, bodyPixels, fallbackSeed)
    }

    /**
     * Pure JVM pixel quantization so spine color extraction is deterministic and unit-testable.
     */
    internal fun extractFromPixels(
        leftEdgePixels: IntArray,
        bodyPixels: IntArray,
        fallbackSeed: Int,
    ): SpinePalette {
        if (leftEdgePixels.isEmpty() && bodyPixels.isEmpty()) {
            return fallbackPalette(fallbackSeed)
        }
        val baseBuckets = HashMap<Int, ColorBucket>()
        // Weight the left cover edge higher because physical book spines continue that color.
        accumulatePixels(leftEdgePixels, weight = 3, buckets = baseBuckets)
        accumulatePixels(bodyPixels, weight = 1, buckets = baseBuckets)

        val candidates = baseBuckets.values.toList()
        if (candidates.isEmpty()) return fallbackPalette(fallbackSeed)

        val bestBase = candidates.maxByOrNull { bucket ->
            val rgb = bucket.averageArgb()
            val hsv = rgbToHsv(rgb)
            val satBonus = 1f + hsv[1] * 0.85f
            val extremePenalty = when {
                hsv[2] > 0.96f && hsv[1] < 0.08f -> 0.42f // Avoid stark scanner-white borders
                hsv[2] < 0.06f -> 0.72f                   // Slightly soften pure black margins
                else -> 1f
            }
            bucket.weight * satBonus * extremePenalty
        } ?: return fallbackPalette(fallbackSeed)

        val rawBase = refineSpineBaseColor(bestBase.averageArgb())

        // Look for a contrasting accent color from the cover body.
        val bodyBuckets = HashMap<Int, ColorBucket>()
        accumulatePixels(bodyPixels, weight = 1, buckets = bodyBuckets)
        val rawAccent = bodyBuckets.values
            .map { it.averageArgb() to it.weight }
            .filter { (argb, _) ->
                val hsv = rgbToHsv(argb)
                hsv[1] >= 0.22f && colorDistance(rawBase, argb) >= 70f && contrastRatio(rawBase, argb) >= 2.1
            }
            .maxByOrNull { (argb, weight) ->
                val hsv = rgbToHsv(argb)
                weight * (0.6f + hsv[1] * 1.4f)
            }
            ?.first
            ?: defaultAccentFor(rawBase)

        return buildAccessiblePalette(rawBase, rawAccent)
    }

    internal fun buildAccessiblePalette(baseArgb: Int, accentArgb: Int): SpinePalette {
        val opaqueBase = baseArgb or (0xFF shl 24)
        val darkContrast = contrastRatio(opaqueBase, DARK_TEXT_ARGB)
        val lightContrast = contrastRatio(opaqueBase, LIGHT_TEXT_ARGB)
        val useLightText = lightContrast >= darkContrast

        // Nudge midtone bases subtly so text contrast always clears >= 4.5:1.
        val adjustedBase = if (max(darkContrast, lightContrast) >= 4.5) {
            opaqueBase
        } else {
            val hsv = rgbToHsv(opaqueBase)
            hsv[2] = if (useLightText) min(hsv[2], 0.34f) else max(hsv[2], 0.82f)
            hsvToArgb(hsv[0], hsv[1], hsv[2])
        }

        val finalLightContrast = contrastRatio(adjustedBase, LIGHT_TEXT_ARGB)
        val finalDarkContrast = contrastRatio(adjustedBase, DARK_TEXT_ARGB)
        val isDarkBase = finalLightContrast >= finalDarkContrast
        val textArgb = if (isDarkBase) LIGHT_TEXT_ARGB else DARK_TEXT_ARGB
        val secondaryTextArgb = if (isDarkBase) LIGHT_SUBTEXT_ARGB else DARK_SUBTEXT_ARGB
        val safeAccent = if (contrastRatio(adjustedBase, accentArgb) >= 2.2) {
            accentArgb or (0xFF shl 24)
        } else {
            defaultAccentFor(adjustedBase)
        }

        return SpinePalette(
            baseArgb = adjustedBase,
            accentArgb = safeAccent,
            textArgb = textArgb,
            secondaryTextArgb = secondaryTextArgb,
            isDarkBase = isDarkBase,
        )
    }

    private fun refineSpineBaseColor(argb: Int): Int {
        val hsv = rgbToHsv(argb)
        // Tone down overly neon digital covers so they feel like printed cloth/paper bookbinding.
        val sat = hsv[1].coerceAtMost(0.76f)
        val value = when {
            hsv[2] < 0.14f -> 0.16f // Keep near-black spines distinguishable from dark UI background
            hsv[2] > 0.93f && sat < 0.12f -> 0.86f // Warm paper cream instead of harsh #FFFFFF
            else -> hsv[2]
        }
        val warmHue = if (sat < 0.08f && value > 0.78f) 38f else hsv[0]
        val warmSat = if (sat < 0.08f && value > 0.78f) 0.14f else sat
        return hsvToArgb(warmHue, warmSat, value)
    }

    private fun defaultAccentFor(baseArgb: Int): Int {
        return if (relativeLuminance(baseArgb) < 0.36) {
            0xFFE5C17B.toInt() // Warm bookbinding gold foil
        } else {
            0xFF6B3E26.toInt() // Deep warm bronze/terracotta ink
        }
    }

    private fun accumulatePixels(pixels: IntArray, weight: Int, buckets: MutableMap<Int, ColorBucket>) {
        for (px in pixels) {
            val alpha = (px ushr 24) and 0xFF
            if (alpha < 128) continue
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            val bucket = buckets.getOrPut(key) { ColorBucket() }
            bucket.rSum += r.toLong() * weight
            bucket.gSum += g.toLong() * weight
            bucket.bSum += b.toLong() * weight
            bucket.weight += weight
        }
    }

    fun relativeLuminance(argb: Int): Double {
        fun linear(channel: Int): Double {
            val srgb = channel / 255.0
            return if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
        }
        val r = linear((argb ushr 16) and 0xFF)
        val g = linear((argb ushr 8) and 0xFF)
        val b = linear(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun contrastRatio(argbA: Int, argbB: Int): Double {
        val a = relativeLuminance(argbA)
        val b = relativeLuminance(argbB)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    internal fun rgbToHsv(argb: Int): FloatArray {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        val maxVal = max(r, max(g, b))
        val minVal = min(r, min(g, b))
        val delta = maxVal - minVal
        val hue = when {
            delta < 1e-5f -> 0f
            maxVal == r -> 60f * (((g - b) / delta) % 6f)
            maxVal == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val sat = if (maxVal < 1e-5f) 0f else delta / maxVal
        return floatArrayOf(hue, sat, maxVal)
    }

    internal fun hsvToArgb(hue: Float, sat: Float, value: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = sat.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (rf, gf, bf) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun colorDistance(argbA: Int, argbB: Int): Float {
        val dr = ((argbA ushr 16) and 0xFF) - ((argbB ushr 16) and 0xFF)
        val dg = ((argbA ushr 8) and 0xFF) - ((argbB ushr 8) and 0xFF)
        val db = (argbA and 0xFF) - (argbB and 0xFF)
        return kotlin.math.sqrt((dr * dr + dg * dg + db * db).toFloat())
    }

    private fun positiveMod(value: Int, mod: Int): Int = ((value % mod) + mod) % mod

    private class ColorBucket {
        var rSum: Long = 0L
        var gSum: Long = 0L
        var bSum: Long = 0L
        var weight: Int = 0

        fun averageArgb(): Int {
            if (weight <= 0) return 0xFF334550.toInt()
            val r = (rSum / weight).toInt().coerceIn(0, 255)
            val g = (gSum / weight).toInt().coerceIn(0, 255)
            val b = (bSum / weight).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}

/**
 * Two-tier cache (instant in-memory LRU + lightweight SharedPreferences persistence) for
 * extracted [SpinePalette]s and book file sizes.
 *
 * After a book's spine color is sampled once, subsequent app launches render its exact spine
 * color and thickness on the very first frame with zero bitmap decoding or disk I/O.
 */
object SpinePaletteCache {
    private const val PREFS_NAME = "spine_appearance_cache_v1"
    private const val PALETTE_PREFIX = "p:"
    private const val SIZE_PREFIX = "s:"

    private val cache = LruCache<String, SpinePalette>(256)
    private val fileSizes = ConcurrentHashMap<String, Long>()
    private val warmedUp = AtomicBoolean(false)

    @Volatile
    private var prefs: SharedPreferences? = null

    /** Bounded dispatcher so cold first-run palette extraction never saturates UI/IO threads. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val extractionDispatcher = Dispatchers.IO.limitedParallelism(2)

    /**
     * Loads previously persisted spine palettes and file sizes into memory once on [Dispatchers.IO].
     * Safe to call repeatedly; subsequent calls are O(1) no-ops.
     */
    suspend fun warmUp(context: Context) {
        if (!warmedUp.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        withContext(Dispatchers.IO) {
            val sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = sp
            sp.all.forEach { (key, value) ->
                when {
                    key.startsWith(PALETTE_PREFIX) && value is String -> {
                        val path = key.removePrefix(PALETTE_PREFIX)
                        decodePalette(value)?.let { cache.put(path, it) }
                    }
                    key.startsWith(SIZE_PREFIX) && value is Long -> {
                        val path = key.removePrefix(SIZE_PREFIX)
                        if (value > 0L) fileSizes[path] = value
                    }
                }
            }
        }
    }

    fun get(coverPath: String): SpinePalette? = cache.get(coverPath)

    fun put(coverPath: String, palette: SpinePalette) {
        cache.put(coverPath, palette)
        prefs?.edit()?.putString(PALETTE_PREFIX + coverPath, encodePalette(palette))?.apply()
    }

    fun evict(coverPath: String?, filePath: String? = null) {
        if (!coverPath.isNullOrBlank()) {
            cache.remove(coverPath)
            prefs?.edit()?.remove(PALETTE_PREFIX + coverPath)?.apply()
        }
        if (!filePath.isNullOrBlank()) {
            fileSizes.remove(filePath)
            prefs?.edit()?.remove(SIZE_PREFIX + filePath)?.apply()
        }
    }

    fun getCachedFileSize(filePath: String): Long? = fileSizes[filePath]

    fun resolveFileSize(filePath: String): Long? {
        fileSizes[filePath]?.let { return it }
        if (filePath.isBlank()) return null
        val size = runCatching { File(filePath).takeIf(File::isFile)?.length() }.getOrNull() ?: return null
        fileSizes[filePath] = size
        prefs?.edit()?.putLong(SIZE_PREFIX + filePath, size)?.apply()
        return size
    }

    internal fun encodePalette(palette: SpinePalette): String =
        "${palette.baseArgb},${palette.accentArgb}"

    internal fun decodePalette(encoded: String): SpinePalette? {
        val parts = encoded.split(',')
        if (parts.size != 2) return null
        val base = parts[0].toIntOrNull() ?: return null
        val accent = parts[1].toIntOrNull() ?: return null
        return SpineAppearance.buildAccessiblePalette(base, accent)
    }
}
