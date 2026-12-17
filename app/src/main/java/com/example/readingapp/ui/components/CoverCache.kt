package com.example.readingapp.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Target decode bucket so small list thumbnails decode rapidly and stay light in RAM,
 * while detail covers remain crisp.
 */
enum class CoverBucket(val reqWidth: Int, val reqHeight: Int) {
    THUMBNAIL(220, 330),
    CARD(320, 480),
    DETAIL(640, 960),
}

/**
 * Process-wide in-memory LRU cache of decoded cover [Bitmap]s shared across Home,
 * Library, Book Detail, and Discover screens.
 *
 * Checking [getCached] synchronously during composition eliminates placeholder flicker
 * when scrolling lists or switching tabs.
 */
object CoverBitmapCache {
    private val maxCacheKb: Int = run {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        (maxKb / 8).coerceIn(6 * 1024, 24 * 1024)
    }

    private val cache = object : LruCache<String, Bitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun localKey(path: String, bucket: CoverBucket): String = "local:$path:${bucket.name}"

    fun catalogKey(sourceId: String, coverId: String, bucket: CoverBucket): String =
        "catalog:$sourceId:$coverId:${bucket.name}"

    /** Synchronous O(1) lookup for zero-flicker rendering in Compose. */
    fun getCached(key: String): Bitmap? = cache.get(key)?.takeUnless { it.isRecycled }

    fun put(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) {
            cache.put(key, bitmap)
        }
    }

    /** Removes every cached bucket for a local cover file (e.g., when a book is deleted or replaced). */
    fun evictLocal(path: String?) {
        if (path.isNullOrBlank()) return
        CoverBucket.entries.forEach { bucket ->
            cache.remove(localKey(path, bucket))
        }
    }

    /** Loads and downsamples a local cover file on [Dispatchers.IO], populating the LRU cache. */
    suspend fun loadLocal(path: String, bucket: CoverBucket): Bitmap? {
        val key = localKey(path, bucket)
        getCached(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            getCached(key)?.let { return@withContext it }
            val file = File(path)
            if (!file.isFile) return@withContext null
            val decoded = decodeFileDownsampled(path, bucket.reqWidth, bucket.reqHeight)
            if (decoded != null) put(key, decoded)
            decoded
        }
    }

    /**
     * Decodes a tiny (~32x48) bitmap solely for fast color sampling without polluting the main
     * cover bitmap cache or spending CPU decoding full thumbnails on startup.
     * Reuses any already-cached bucket if present.
     */
    fun decodeMicroForPaletteSync(path: String): Bitmap? {
        for (bucket in CoverBucket.entries) {
            getCached(localKey(path, bucket))?.let { return it }
        }
        val file = File(path)
        if (!file.isFile) return null
        return decodeFileDownsampled(path, reqWidth = 32, reqHeight = 48)
    }

    /** Decodes and caches catalog cover bytes on [Dispatchers.IO]. */
    suspend fun decodeCatalog(
        sourceId: String,
        coverId: String,
        bytes: ByteArray,
        bucket: CoverBucket,
    ): Bitmap? {
        val key = catalogKey(sourceId, coverId, bucket)
        getCached(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            getCached(key)?.let { return@withContext it }
            val decoded = decodeBytesDownsampled(bytes, bucket.reqWidth, bucket.reqHeight)
            if (decoded != null) put(key, decoded)
            decoded
        }
    }

    private fun decodeFileDownsampled(path: String, reqWidth: Int, reqHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
        return BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            },
        )
    }

    private fun decodeBytesDownsampled(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight)
        return BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            },
        )
    }

    internal fun computeInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= reqWidth && height / (sample * 2) >= reqHeight) {
            sample *= 2
        }
        return sample
    }
}
