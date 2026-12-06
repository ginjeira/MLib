package app.spotygram

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCacheTest {
    @After
    fun clearProperty() {
        System.clearProperty("mlib.server.data")
    }

    private fun config(): ServerConfig {
        val directory = Files.createTempDirectory("mlib-cache-test").toFile().apply { deleteOnExit() }
        System.setProperty("mlib.server.data", directory.absolutePath)
        return ServerConfig()
    }

    private fun track(id: String, fileId: Int, path: String = ""): Track =
        Track(
            id = id,
            chatId = 1,
            messageId = 1,
            fileId = fileId,
            title = id,
            artist = "artist",
            duration = 1,
            size = 1,
            source = "source",
            date = 0,
            path = path,
        )

    private fun mediaFile(name: String = "song.mp3"): File {
        val directory = Files.createTempDirectory("mlib-media").toFile().apply { deleteOnExit() }
        return File(directory, name).apply { writeBytes(ByteArray(8) { it.toByte() }) }
    }

    private class FakeSource(
        private val tracks: Map<String, Track>,
        private val files: Map<Int, File>,
    ) : MediaSource {
        @Volatile var downloads = 0
        @Volatile var evictions = 0
        @Volatile var beforeFile: suspend () -> Unit = {}

        override fun track(trackId: String): Track? = tracks[trackId]

        override suspend fun file(track: Track): File? {
            downloads++
            beforeFile()
            return files[track.fileId]
        }

        override suspend fun evict(fileId: Int) {
            evictions++
        }
    }

    @Test
    fun aliasTracksShareOneEntryAndEvictionWaitsForEveryReader() = runBlocking {
        val file = mediaFile()
        val source =
            FakeSource(
                mapOf("a" to track("a", 7), "b" to track("b", 7)),
                mapOf(7 to file),
            )
        var now = 0L
        val cache =
            MediaCache(
                config(),
                source,
                clock = { now },
                ttlMillis = 1_000,
                maxBytes = 1_000_000,
                downloadTimeoutMillis = 5_000,
                maxDownloads = 2,
            )

        val first = cache.acquire("a") as MediaCache.AcquireResult.Ready
        val second = cache.acquire("b") as MediaCache.AcquireResult.Ready
        assertSame(first.entry, second.entry)
        assertEquals(2, first.entry.readers)
        assertEquals(1, source.downloads)

        now = 10_000
        cache.sweepNow()
        assertEquals(0, source.evictions)

        cache.release(first.entry)
        assertEquals(0, source.evictions)
        cache.release(second.entry)

        now = 20_000
        cache.sweepNow()
        assertEquals(1, source.evictions)
        assertTrue(first.entry.closed)

        val third = cache.acquire("a") as MediaCache.AcquireResult.Ready
        assertNotSame(first.entry, third.entry)
        assertEquals(2, source.downloads)
        cache.release(third.entry)
    }

    @Test
    fun pendingDownloadReturnsBusyQuickly() = runBlocking {
        val file = mediaFile()
        val source = FakeSource(mapOf("a" to track("a", 9)), mapOf(9 to file))
        val started = CompletableDeferred<Unit>()
        source.beforeFile = {
            started.complete(Unit)
            delay(1_000)
        }
        val cache =
            MediaCache(
                config(),
                source,
                clock = { 0L },
                ttlMillis = 10_000,
                maxBytes = 1_000_000,
                downloadTimeoutMillis = 5_000,
                maxDownloads = 1,
            )

        val first = async(Dispatchers.Default) { cache.acquire("a") }
        started.await()
        val before = System.nanoTime()
        val second = cache.acquire("a")
        val elapsedMillis = (System.nanoTime() - before) / 1_000_000
        assertTrue(second is MediaCache.AcquireResult.Busy)
        assertTrue("Busy should be quick, was $elapsedMillis ms", elapsedMillis < 500)

        val ready = first.await() as MediaCache.AcquireResult.Ready
        cache.release(ready.entry)
    }

    @Test
    fun downloadGateCapsConcurrentDownloads() = runBlocking {
        val source =
            FakeSource(
                mapOf("a" to track("a", 11), "b" to track("b", 12)),
                mapOf(11 to mediaFile("a.mp3"), 12 to mediaFile("b.mp3")),
            )
        val started = CompletableDeferred<Unit>()
        source.beforeFile = {
            started.complete(Unit)
            delay(1_000)
        }
        val cache =
            MediaCache(
                config(),
                source,
                clock = { 0L },
                ttlMillis = 10_000,
                maxBytes = 1_000_000,
                downloadTimeoutMillis = 5_000,
                maxDownloads = 1,
            )

        val first = async(Dispatchers.Default) { cache.acquire("a") }
        started.await()
        val second = cache.acquire("b")
        assertTrue(second is MediaCache.AcquireResult.Busy)

        val ready = first.await() as MediaCache.AcquireResult.Ready
        cache.release(ready.entry)
        assertEquals(1, source.downloads)
    }

    @Test
    fun localTracksAreNeverDeletedByTheCache() = runBlocking {
        val file = mediaFile("local.mp3")
        val source = FakeSource(emptyMap(), emptyMap())
        var now = 0L
        val local = track("local", 0, file.absolutePath)
        val cache =
            MediaCache(
                config(),
                object : MediaSource {
                    override fun track(trackId: String): Track? = local
                    override suspend fun file(track: Track): File? = file
                    override suspend fun evict(fileId: Int) {
                        source.evictions++
                    }
                },
                clock = { now },
                ttlMillis = 1_000,
                maxBytes = 1_000_000,
                downloadTimeoutMillis = 5_000,
                maxDownloads = 1,
            )

        val ready = cache.acquire("local") as MediaCache.AcquireResult.Ready
        cache.release(ready.entry)
        now = 10_000
        cache.sweepNow()
        assertEquals(0, source.evictions)
    }

    @Test
    fun idleSweepEnforcesTheByteCeiling() = runBlocking {
        val source =
            FakeSource(
                mapOf("a" to track("a", 21), "b" to track("b", 22)),
                mapOf(21 to mediaFile("a.mp3"), 22 to mediaFile("b.mp3")),
            )
        var now = 0L
        val cache =
            MediaCache(
                config(),
                source,
                clock = { now },
                // Large TTL means the entries are not TTL victims: only the
                // byte ceiling can evict them during the sweep.
                ttlMillis = 1_000_000,
                maxBytes = 10,
                downloadTimeoutMillis = 5_000,
                maxDownloads = 2,
                enforceInBackground = false,
            )

        val first = cache.acquire("a") as MediaCache.AcquireResult.Ready
        val second = cache.acquire("b") as MediaCache.AcquireResult.Ready
        assertTrue(cachedBytes(cache) > 10)

        cache.release(first.entry)
        cache.release(second.entry)
        now = 5_000
        cache.sweepNow()
        assertTrue("cache stayed above maxBytes: ${cachedBytes(cache)}", cachedBytes(cache) <= 10)
        assertTrue(source.evictions >= 1)
    }

    @Test
    fun evictionClaimBlocksAcquireUntilDeleteCompletes() = runBlocking {
        val file = mediaFile()
        val track = track("a", 31)
        val evictStarted = CompletableDeferred<Unit>()
        val allowEvict = CompletableDeferred<Unit>()
        val source =
            object : MediaSource {
                @Volatile var downloads = 0

                override fun track(trackId: String): Track? = track

                override suspend fun file(track: Track): File? {
                    downloads++
                    return file
                }

                override suspend fun evict(fileId: Int) {
                    evictStarted.complete(Unit)
                    allowEvict.await()
                }
            }
        var now = 0L
        val cache =
            MediaCache(
                config(),
                source,
                clock = { now },
                ttlMillis = 1_000,
                maxBytes = 1_000_000,
                downloadTimeoutMillis = 5_000,
                maxDownloads = 2,
            )

        cache.release((cache.acquire("a") as MediaCache.AcquireResult.Ready).entry)
        now = 10_000
        val sweeping = async(Dispatchers.Default) { cache.sweepNow() }
        evictStarted.await()

        // The fileId is tombstoned while deleteFile is in flight: a concurrent
        // acquire must not create a new entry for the file being removed.
        val during = cache.acquire("a")
        assertTrue(during is MediaCache.AcquireResult.Busy)
        assertEquals(1, source.downloads)

        allowEvict.complete(Unit)
        sweeping.await()
        val after = cache.acquire("a") as MediaCache.AcquireResult.Ready
        assertEquals(2, source.downloads)
        cache.release(after.entry)
    }

    private fun cachedBytes(cache: MediaCache): Long =
        JSONObject(cache.stats()).getLong("bytes")
}
