package com.example.readingapp.data.catalog

import java.io.File
import java.security.MessageDigest

/**
 * Bounded, file-backed LRU cache for remote catalog cover images.
 *
 * Pure JVM/File implementation so it is fast, dependency-free, and unit-tested
 * directly. Entries are keyed by opaque cover ids hashed to safe filenames.
 * Reads touch `lastModified` to approximate LRU order; writes enforce both
 * entry-count and total-byte caps by evicting the oldest entries first.
 */
internal class CatalogCoverDiskCache(
    private val directory: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private val lock = Any()

    fun get(key: String): ByteArray? = synchronized(lock) {
        val file = fileFor(key)
        if (!file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.isEmpty()) {
            file.delete()
            return null
        }
        file.setLastModified(System.currentTimeMillis())
        bytes
    }

    fun put(key: String, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size > maxBytes) return
        synchronized(lock) {
            if (!directory.exists() && !directory.mkdirs()) return
            val target = fileFor(key)
            val tmp = File(directory, "${target.name}.tmp")
            val written = runCatching {
                tmp.writeBytes(bytes)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    target.writeBytes(bytes)
                    tmp.delete()
                }
                true
            }.getOrDefault(false)
            if (!written) {
                tmp.delete()
                return
            }
            evictIfNeeded()
        }
    }

    private fun evictIfNeeded() {
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(EXT) } ?: return
        var totalBytes = files.sumOf { it.length() }
        var count = files.size
        if (totalBytes <= maxBytes && count <= maxEntries) return

        val oldestFirst = files.sortedBy { it.lastModified() }
        for (file in oldestFirst) {
            if (totalBytes <= maxBytes && count <= maxEntries) break
            val size = file.length()
            if (file.delete()) {
                totalBytes -= size
                count--
            }
        }
    }

    private fun fileFor(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = digest.take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return File(directory, "$hex$EXT")
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 20L * 1024 * 1024
        const val DEFAULT_MAX_ENTRIES: Int = 250
        private const val EXT = ".img"
    }
}
