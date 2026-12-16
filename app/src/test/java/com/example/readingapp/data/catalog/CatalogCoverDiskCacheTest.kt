package com.example.readingapp.data.catalog

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogCoverDiskCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `stores and retrieves cover bytes across instances`() {
        val dir = folder.newFolder("covers-roundtrip")
        val payload = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte())

        val writer = CatalogCoverDiskCache(dir, maxBytes = 1024, maxEntries = 10)
        writer.put("cover-a", payload)

        val reader = CatalogCoverDiskCache(dir, maxBytes = 1024, maxEntries = 10)
        val loaded = reader.get("cover-a")
        assertNotNull(loaded)
        assertArrayEquals(payload, loaded)
        assertNull(reader.get("missing-key"))
    }

    @Test
    fun `evicts oldest entries when entry count or byte budget is exceeded`() {
        val dir = folder.newFolder("covers-evict")
        val cache = CatalogCoverDiskCache(dir, maxBytes = 250, maxEntries = 2)
        val a = ByteArray(100) { 1 }
        val b = ByteArray(100) { 2 }
        val c = ByteArray(100) { 3 }

        cache.put("k1", a)
        Thread.sleep(15)
        cache.put("k2", b)
        Thread.sleep(15)
        // Touch k1 so k2 becomes the oldest.
        assertArrayEquals(a, cache.get("k1"))
        Thread.sleep(15)
        cache.put("k3", c)

        assertArrayEquals(a, cache.get("k1"))
        assertNull("oldest unaccessed entry should be evicted", cache.get("k2"))
        assertArrayEquals(c, cache.get("k3"))
    }
}
