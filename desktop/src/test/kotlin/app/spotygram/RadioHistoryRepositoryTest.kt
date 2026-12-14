package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioHistoryRepositoryTest {
    @Test
    fun recordPublishesHistoryWithoutTouchingStoreOnConstruction() {
        val root = Files.createTempDirectory("mlib-radio-repo-record").toFile()
        val db = openHistoryDb(root)
        try {
            var now = 1_000L
            val store = RadioSongHistoryStore(db) { now }
            var providerCalls = 0
            val repository =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    storeProvider = {
                        providerCalls += 1
                        store
                    },
                    ioDispatcher = Dispatchers.Unconfined,
                    nowMillis = { now },
                )

            assertEquals(0, providerCalls)
            assertTrue(repository.history.value.isEmpty())
            assertTrue(repository.wishlist.value.isEmpty())

            now = 2_000L
            repository.record("u1", "Station", "Artist", "Song")

            assertEquals(1, providerCalls)
            val entry = repository.history.value.single()
            assertEquals("u1", entry.stationUuid)
            assertEquals("Station", entry.stationName)
            assertEquals("Artist", entry.artist)
            assertEquals("Song", entry.title)
            assertEquals("a:artist|t:song", entry.songKey)
            assertEquals(2_000L, entry.firstSeenAt)
            assertEquals(2_000L, entry.lastSeenAt)
            assertEquals(1, entry.seenCount)
            assertTrue(repository.wishlist.value.isEmpty())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun recordDedupesWithinWindowThroughRepository() {
        val root = Files.createTempDirectory("mlib-radio-repo-dedupe").toFile()
        val db = openHistoryDb(root)
        try {
            val start = 10_000_000L
            var now = start
            val store = RadioSongHistoryStore(db) { now }
            val repository =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    nowMillis = { now },
                )

            repository.record("u1", "Station", "Artist", "Song")
            assertEquals(1, repository.history.value.single().seenCount)

            now = start + 29 * 60 * 1000L
            repository.record("u1", "Station", "Artist", "Song")
            val unchanged = repository.history.value.single()
            assertEquals(1, unchanged.seenCount)
            assertEquals(start, unchanged.lastSeenAt)

            now = start + 30 * 60 * 1000L
            repository.record("u1", "Station", "Artist", "Song")
            val updated = repository.history.value.single()
            assertEquals(2, updated.seenCount)
            assertEquals(now, updated.lastSeenAt)
            assertEquals(start, updated.firstSeenAt)
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun refreshLoadsLazilyAndToggleWishlistAndClearAllUpdateFlows() {
        val root = Files.createTempDirectory("mlib-radio-repo-refresh").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            assertTrue(store.record("u1", "Station", "Artist", "Song", 1_000L))
            val stored = store.history().single()
            assertTrue(store.toggleWishlist(stored, 2_000L))

            var providerCalls = 0
            val repository =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    storeProvider = {
                        providerCalls += 1
                        store
                    },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(0, providerCalls)
            assertTrue(repository.history.value.isEmpty())
            assertTrue(repository.wishlist.value.isEmpty())

            repository.refresh()
            assertEquals(1, providerCalls)
            assertEquals(1, repository.history.value.size)
            assertEquals(setOf(stored.songKey), repository.wishlist.value)

            assertTrue(store.record("u2", "Station 2", "Other", "Track", 3_000L))
            repository.refresh()
            val added = repository.history.value.first { it.songKey == "a:other|t:track" }
            repository.toggleWishlist(added)
            assertEquals(
                setOf(stored.songKey, added.songKey),
                repository.wishlist.value,
            )
            repository.toggleWishlist(added)
            assertEquals(setOf(stored.songKey), repository.wishlist.value)

            repository.clearAll()
            assertTrue(repository.history.value.isEmpty())
            assertTrue(repository.wishlist.value.isEmpty())
            assertEquals(0, store.count())
            assertTrue(store.wishlistKeys().isEmpty())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun recordDefensivelyRejectsStationSelfMetadataThroughRepository() {
        val root = Files.createTempDirectory("mlib-radio-repo-self").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            val repository =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    nowMillis = { 1_000L },
                )

            repository.record("u1", "M80 Radio", "M80 Radio", "M80 96.0 FM")
            repository.record("u1", "M80 Radio", "M80", "M80 Radio")
            repository.record("u2", "Rádio Comercial", "Artist", "Comercial FM")
            assertTrue(repository.history.value.isEmpty())
            assertEquals(0, store.count())

            repository.record("u1", "M80 Radio", "Queen", "Radio Ga Ga")
            assertEquals("Radio Ga Ga", repository.history.value.single().title)
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun refreshPrunesExistingPollutedHistoryAndWishlistRows() {
        val root = Files.createTempDirectory("mlib-radio-repo-prune").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            db.execSQL(
                "INSERT INTO radio_song_history(station_uuid,station_name,artist,title,song_key,first_seen_at,last_seen_at,seen_count) VALUES(?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(
                    "u1",
                    "M80 Radio",
                    "M80 Radio",
                    "M80 96.0 FM",
                    "a:m80 radio|t:m80 96 0 fm",
                    1_000L,
                    1_000L,
                    1,
                ),
            )
            db.execSQL(
                "INSERT INTO radio_song_wishlist(song_key,artist,title,station_uuid,station_name,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
                arrayOf<Any?>(
                    "a:m80 radio|t:m80 radio",
                    "M80 Radio",
                    "M80 Radio",
                    "u1",
                    "M80 Radio",
                    1_000L,
                    1_000L,
                ),
            )
            insertWishlistRow(
                db,
                songKey = "a:artist|t:radio ga ga",
                artist = "Artist",
                title = "Radio Ga Ga",
                stationUuid = "u1",
                stationName = "M80 Radio",
            )
            assertTrue(store.record("u1", "M80 Radio", "Queen", "Radio Ga Ga", 2_000L))
            assertTrue(store.record("u3", "Other Station", "Artist", "Comercial FM", 3_000L))

            val repository =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            repository.refresh()
            assertEquals(2, repository.history.value.size)
            assertEquals(
                setOf("Radio Ga Ga", "Comercial FM"),
                repository.history.value.map { it.title }.toSet(),
            )
            assertEquals(setOf("a:artist|t:radio ga ga"), repository.wishlist.value)
            assertEquals(2, store.count())
            assertEquals(setOf("a:artist|t:radio ga ga"), store.wishlistKeys())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun recordToggleClearAndRefreshNeverCrashWhenStoreUnavailableOrFails() {
        val root = Files.createTempDirectory("mlib-radio-repo-errors").toFile()
        try {
            val throwing =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    storeProvider = { throw IllegalStateException("library unavailable") },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            throwing.record("u1", "Station", "Artist", "Song")
            throwing.toggleWishlist(RadioSongHistoryEntry(songKey = "a:a|t:b"))
            throwing.clearAll()
            throwing.refresh()
            assertTrue(throwing.history.value.isEmpty())
            assertTrue(throwing.wishlist.value.isEmpty())

            val nullStore =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    storeProvider = { null },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            nullStore.record("u1", "Station", "Artist", "Song")
            nullStore.refresh()
            assertTrue(nullStore.history.value.isEmpty())

            val db = openHistoryDb(root)
            val closedStore = RadioSongHistoryStore(db)
            db.close()
            val failing =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    store = closedStore,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            failing.record("u1", "Station", "Artist", "Song")
            failing.toggleWishlist(RadioSongHistoryEntry(songKey = "a:a|t:b"))
            failing.refresh()
            failing.clearAll()
            assertTrue(failing.history.value.isEmpty())
            assertTrue(failing.wishlist.value.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun storeFailurePreservesPublishedStateAndReportsFailure() {
        val root = Files.createTempDirectory("mlib-radio-repo-preserve").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            val repository =
                RadioHistoryRepository(
                    scope = CoroutineScope(Dispatchers.Unconfined),
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                )
            repository.record("u1", "Station", "Artist", "Song", 1_000L)
            val entry = repository.history.value.single()
            repository.toggleWishlist(entry)
            assertEquals(setOf(entry.songKey), repository.wishlist.value)

            db.close()
            repository.refresh()
            repository.toggleWishlist(entry)
            repository.clearAll()
            assertEquals(listOf(entry), repository.history.value)
            assertEquals(setOf(entry.songKey), repository.wishlist.value)

            val failedClear =
                runBlocking {
                    RadioHistoryRepository(
                        scope = CoroutineScope(Dispatchers.Unconfined),
                        store = store,
                        ioDispatcher = Dispatchers.Unconfined,
                    ).clearAllNow()
                }
            assertFalse(failedClear)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun recordRunsOnInjectedIoDispatcherOffCallerThread() {
        val root = Files.createTempDirectory("mlib-radio-repo-io").toFile()
        val db = openHistoryDb(root)
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val store = RadioSongHistoryStore(db)
            val started = CountDownLatch(1)
            var providerThread = ""
            val repository =
                RadioHistoryRepository(
                    scope = scope,
                    storeProvider = {
                        providerThread = Thread.currentThread().name
                        started.countDown()
                        store
                    },
                    ioDispatcher = dispatcher,
                    nowMillis = { 1_000L },
                )
            repository.record("u1", "Station", "Artist", "Song")
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertTrue(providerThread != Thread.currentThread().name)
            runBlocking {
                withTimeout(2_000) {
                    while (repository.history.value.isEmpty()) delay(10)
                }
            }
            assertEquals(1, repository.history.value.size)
        } finally {
            scope.cancel()
            dispatcher.close()
            executor.shutdownNow()
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun concurrentRecordsAreSerializedByRepository() = runBlocking {
        val root = Files.createTempDirectory("mlib-radio-repo-concurrent").toFile()
        val db = openHistoryDb(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val store = RadioSongHistoryStore(db)
            val repository =
                RadioHistoryRepository(
                    scope = scope,
                    store = store,
                    ioDispatcher = Dispatchers.Default,
                    nowMillis = { 1_000L },
                )
            repeat(30) { index ->
                repository.record("u1", "Station", "Artist", "Song $index", 1_000L + index)
            }
            withTimeout(5_000) {
                while (repository.history.value.size < 30) delay(10)
            }
            assertEquals(30, repository.history.value.size)
            assertEquals(30, store.count())
        } finally {
            scope.cancel()
            db.close()
            root.deleteRecursively()
        }
    }

    private fun insertWishlistRow(
        db: DesktopDatabase,
        songKey: String,
        artist: String,
        title: String,
        stationUuid: String,
        stationName: String,
    ) {
        db.execSQL(
            "INSERT INTO radio_song_wishlist(song_key,artist,title,station_uuid,station_name,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any?>(songKey, artist, title, stationUuid, stationName, 1_000L, 1_000L),
        )
    }

    private fun openHistoryDb(root: File): DesktopDatabase {
        val db = DesktopDatabase(File(root, "history.db"))
        try {
            createRadioHistoryStorage(db)
        } catch (error: Throwable) {
            db.close()
            throw error
        }
        return db
    }
}
