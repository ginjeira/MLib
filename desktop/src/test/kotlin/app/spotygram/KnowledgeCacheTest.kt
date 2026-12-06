package app.spotygram

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KnowledgeCacheTest {
    private fun tempFile(): File =
        File.createTempFile("knowledge-cache", ".json").also { it.deleteOnExit() }

    private val info =
        KnowledgeInfo(
            summary = "Discovery is the second studio album by Daft Punk.",
            sourceNames = "MusicBrainz · Wikipédia",
            sourceUrl = "https://en.wikipedia.org/wiki/Discovery",
            releaseDate = "2001-03-12",
            kind = "Album",
            genres = "French house, disco",
            fetchedAt = 1_600_000_000_000,
        )

    @Test
    fun storesAndReadsEntries() {
        val cache = KnowledgeCache(tempFile())
        cache.put("daft punk|discovery", info)
        val restored = cache.get("daft punk|discovery")
        assertEquals(info, restored)
    }

    @Test
    fun expiredEntriesAreIgnored() {
        val cache = KnowledgeCache(tempFile(), ttlMillis = 1_000)
        cache.put("daft punk|discovery", info, now = 10_000)
        assertNull(cache.get("daft punk|discovery", now = 12_000))
        assertEquals(info, cache.get("daft punk|discovery", now = 10_500))
    }

    @Test
    fun oldestEntriesAreEvicted() {
        val cache = KnowledgeCache(tempFile(), maxEntries = 2)
        cache.put("a|x", info, now = 1)
        cache.put("b|y", info, now = 2)
        cache.put("c|z", info, now = 3)
        assertNull(cache.get("a|x", now = 3))
        assertEquals(info, cache.get("b|y", now = 3))
        assertEquals(info, cache.get("c|z", now = 3))
    }

    @Test
    fun corruptCacheFileIsTreatedAsEmpty() {
        val file = tempFile()
        file.writeText("{not json")
        val cache = KnowledgeCache(file)
        assertNull(cache.get("daft punk|discovery"))
        cache.put("daft punk|discovery", info)
        assertEquals(info, cache.get("daft punk|discovery"))
    }

    @Test
    fun missingFileIsANoOp() {
        val cache = KnowledgeCache(null)
        cache.put("daft punk|discovery", info)
        assertNull(cache.get("daft punk|discovery"))
    }

    @Test
    fun emptyEntriesAreNotStored() {
        val file = tempFile()
        val cache = KnowledgeCache(file)
        cache.put("a|x", KnowledgeInfo(summary = "", sourceNames = "", sourceUrl = ""))
        assertNull(cache.get("a|x"))
    }
    @Test
    fun serializedCacheIsBoundedByBytesAsWellAsEntries() {
        val file = tempFile()
        val cache = KnowledgeCache(file, maxEntries = 100, maxBytes = 900)
        repeat(12) { index ->
            cache.put(
                "artist-$index|album-$index",
                info.copy(summary = "summary-$index ".repeat(40)),
                now = index.toLong() + 1,
            )
            assertTrue("cache file must stay bounded", file.length() <= 900L)
        }
        assertTrue(file.length() > 0L)
    }

    @Test
    fun longSummariesAreCappedBeforeTheyAreStored() {
        val file = tempFile()
        val cache = KnowledgeCache(file)
        cache.put("a|x", info.copy(summary = "x".repeat(KnowledgeCache.MAX_SUMMARY_CHARS * 3)))
        val restored = cache.get("a|x")!!
        assertEquals(KnowledgeCache.MAX_SUMMARY_CHARS, restored.summary.length)
    }

    @Test
    fun writesAtomicallyAndLeavesNoTemporaryFiles() {
        val file = tempFile()
        val cache = KnowledgeCache(file)
        cache.put("a|x", info, now = 1)
        cache.put("b|y", info, now = 2)
        val leftovers = file.parentFile.listFiles().orEmpty().filter {
            it.name.startsWith(".${file.name}-") && it.name.endsWith(".tmp")
        }
        assertTrue(leftovers.isEmpty())
        assertEquals(info, cache.get("b|y", now = 2))
    }

    @Test
    fun negativeCacheExpiresAndIsBounded() {
        val misses = KnowledgeMissCache(ttlMillis = 1_000, maxEntries = 2)
        misses.put("a", now = 10_000)
        assertTrue(misses.contains("a", now = 10_500))
        assertTrue(!misses.contains("a", now = 12_000))
        misses.put("b", now = 20_000)
        misses.put("c", now = 20_001)
        assertEquals(2, misses.size())
        assertTrue(!misses.contains("a", now = 20_002))
    }

    @Test
    fun boundedReaderRefusesResponsesAboveTheLimit() {
        val bytes = ByteArray(32) { it.toByte() }
        assertEquals(
            bytes.toList(),
            readBounded(ByteArrayInputStream(bytes), maxBytes = bytes.size).toList(),
        )
        try {
            readBounded(ByteArrayInputStream(bytes), maxBytes = bytes.size - 1)
            fail("An oversized response must be refused")
        } catch (_: IOException) {
            // Expected: the limit is enforced while reading, before a full allocation.
        }
    }

}
