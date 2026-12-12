package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastRepositoryTest {
    @Test
    fun subscribePersistsShowAndEpisodesAndUpdatesFlows() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-subscribe").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val show = sampleShow(1, "Tiny Show")
            val first = sampleEpisode(show, 1, publishedAt = 1_000)
            val second = sampleEpisode(show, 2, publishedAt = 2_000)
            source.handler = {
                PodcastFetchResult.Success(
                    PodcastFeed(show, listOf(first, second)),
                    "\"etag-1\"",
                    LAST_MODIFIED,
                )
            }
            var now = 5_000L
            val repository = PodcastRepository(scope, store, source) { now }
            repository.reloadNow()

            now = 6_000L
            val result = repository.subscribe("http://example.com/feed/1")

            val success = result as PodcastResult.Success
            assertEquals(show.id, success.show.id)
            assertEquals("\"etag-1\"", success.show.etag)
            assertEquals(LAST_MODIFIED, success.show.lastModified)
            assertEquals(6_000L, success.show.lastFetchedAt)

            val stored = store.show(show.id)!!
            assertEquals("Tiny Show", stored.title)
            assertEquals("https://example.com/feed/1", stored.feedUrl)
            assertEquals("\"etag-1\"", stored.etag)
            assertEquals(LAST_MODIFIED, stored.lastModified)
            assertEquals(6_000L, stored.lastFetchedAt)
            assertEquals("", stored.lastError)

            val storedEpisodes = store.episodes(show.id)
            assertEquals(listOf(second.id, first.id), storedEpisodes.map { it.id })
            assertEquals(listOf(second.id, first.id), repository.episodes(show.id).value.map { it.id })
            assertEquals(listOf(show.id), repository.shows.value.map { it.id })
            assertEquals(listOf(second.id, first.id), repository.recent.value.map { it.id })
            assertTrue(repository.continueListening.value.isEmpty())
            assertNotNull(repository.episode(first.id))
            assertEquals("https://example.com/feed/1", source.calls.single().url)
            assertEquals("", source.calls.single().etag)
            assertEquals("", source.calls.single().lastModified)
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun duplicateSubscribeRefreshesWithStoredValidators() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-duplicate").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val show = sampleShow(2)
            val episode = sampleEpisode(show, 1)
            source.handler = {
                PodcastFetchResult.Success(
                    PodcastFeed(show, listOf(episode)),
                    "\"etag-1\"",
                    LAST_MODIFIED,
                )
            }
            var now = 1_000L
            val repository = PodcastRepository(scope, store, source) { now }
            repository.reloadNow()
            repository.subscribe(show.feedUrl)

            now = 2_000L
            source.handler = { PodcastFetchResult.NotModified }
            val result = repository.subscribe("https://example.com/feed/2#fragment")

            assertEquals(PodcastResult.NotModified, result)
            assertEquals(2, source.calls.size)
            assertEquals("", source.calls[0].etag)
            assertEquals("\"etag-1\"", source.calls[1].etag)
            assertEquals(LAST_MODIFIED, source.calls[1].lastModified)
            val stored = store.show(show.id)!!
            assertEquals("\"etag-1\"", stored.etag)
            assertEquals(LAST_MODIFIED, stored.lastModified)
            assertEquals(2_000L, stored.lastFetchedAt)
            assertEquals("", stored.lastError)
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun refreshFailureStoresLastError() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-failure").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val show = sampleShow(3)
            val episode = sampleEpisode(show, 1)
            source.handler = {
                PodcastFetchResult.Success(
                    PodcastFeed(show, listOf(episode)),
                    "\"etag-1\"",
                    LAST_MODIFIED,
                )
            }
            var now = 1_000L
            val repository = PodcastRepository(scope, store, source) { now }
            repository.reloadNow()
            repository.subscribe(show.feedUrl)

            now = 9_000L
            source.handler = { PodcastFetchResult.Failure("boom", 503) }
            val result = repository.refresh(store.show(show.id)!!)

            val failure = result as PodcastResult.Failure
            assertEquals("boom", failure.message)
            assertEquals(503, failure.status)
            val stored = store.show(show.id)!!
            assertEquals("boom", stored.lastError)
            assertEquals(1_000L, stored.lastFetchedAt)
            assertEquals("\"etag-1\"", stored.etag)
            assertEquals(LAST_MODIFIED, stored.lastModified)
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun subscribeFailureDoesNotPersistShow() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-subscribe-failure").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val show = sampleShow(4)
            source.handler = { PodcastFetchResult.Failure("down", 500) }
            val repository = PodcastRepository(scope, store, source) { 1_000L }
            repository.reloadNow()

            val result = repository.subscribe(show.feedUrl)

            val failure = result as PodcastResult.Failure
            assertEquals("down", failure.message)
            assertEquals(500, failure.status)
            assertTrue(store.shows().isEmpty())
            assertTrue(repository.shows.value.isEmpty())
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun progressUpdatesFlowsAndMarksPlayedAtNinetyFivePercent() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-progress").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val show = sampleShow(5)
            val first = sampleEpisode(show, 1, publishedAt = 3_000)
            val second = sampleEpisode(show, 2, publishedAt = 2_000)
            source.handler = {
                PodcastFetchResult.Success(PodcastFeed(show, listOf(first, second)), "", "")
            }
            var now = 1_000L
            val repository = PodcastRepository(scope, store, source) { now }
            repository.reloadNow()
            repository.subscribe(show.feedUrl)

            now = 2_000L
            repository.updateProgress(first.id, 50_000, 100_000)
            assertFalse(repository.episode(first.id)!!.played)
            assertEquals(50_000L, repository.episode(first.id)!!.positionMs)
            assertEquals(listOf(first.id), repository.continueListening.value.map { it.id })
            assertEquals(
                50_000L,
                repository.recent.value.first { it.id == first.id }.positionMs,
            )
            assertEquals(
                50_000L,
                repository.episodes(show.id).value.first { it.id == first.id }.positionMs,
            )
            awaitUntil { store.episode(first.id)?.positionMs == 50_000L }

            now = 3_000L
            repository.updateProgress(second.id, 95_000, 100_000)
            assertTrue(repository.episode(second.id)!!.played)
            assertEquals(listOf(first.id), repository.continueListening.value.map { it.id })
            assertEquals(listOf(first.id, second.id), repository.recent.value.map { it.id })
            assertTrue(repository.recent.value.first { it.id == second.id }.played)
            awaitUntil { store.episode(second.id)?.played == true }

            now = 4_000L
            repository.updateProgress(first.id, 95_000, 100_000)
            assertTrue(repository.episode(first.id)!!.played)
            assertTrue(repository.continueListening.value.isEmpty())
            awaitUntil { store.episode(first.id)?.played == true }
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun setPlayedUpdatesContinueAndRecent() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-played").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val show = sampleShow(6)
            val episode = sampleEpisode(show, 1)
            source.handler = {
                PodcastFetchResult.Success(PodcastFeed(show, listOf(episode)), "", "")
            }
            var now = 1_000L
            val repository = PodcastRepository(scope, store, source) { now }
            repository.reloadNow()
            repository.subscribe(show.feedUrl)

            now = 2_000L
            repository.updateProgress(episode.id, 50_000, 100_000)
            awaitUntil { store.episode(episode.id)?.positionMs == 50_000L }
            assertEquals(listOf(episode.id), repository.continueListening.value.map { it.id })

            now = 3_000L
            repository.setPlayed(episode.id, true)
            assertTrue(repository.episode(episode.id)!!.played)
            assertTrue(repository.continueListening.value.isEmpty())
            assertTrue(repository.recent.value.first { it.id == episode.id }.played)
            awaitUntil { store.episode(episode.id)?.played == true }

            now = 4_000L
            repository.setPlayed(episode.id, false)
            assertFalse(repository.episode(episode.id)!!.played)
            assertEquals(listOf(episode.id), repository.continueListening.value.map { it.id })
            awaitUntil { store.episode(episode.id)?.played == false }
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun removeDeletesShowEpisodesAndFlows() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-remove").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val show = sampleShow(7)
            val episode = sampleEpisode(show, 1)
            source.handler = {
                PodcastFetchResult.Success(PodcastFeed(show, listOf(episode)), "", "")
            }
            val repository = PodcastRepository(scope, store, source) { 1_000L }
            repository.reloadNow()
            repository.subscribe(show.feedUrl)
            val flow = repository.episodes(show.id)
            assertEquals(listOf(episode.id), flow.value.map { it.id })

            repository.remove(show.id)
            awaitUntil {
                store.show(show.id) == null && repository.shows.value.isEmpty()
            }

            assertNull(store.show(show.id))
            assertTrue(repository.shows.value.isEmpty())
            assertTrue(flow.value.isEmpty())
            assertTrue(repository.episodes(show.id).value.isEmpty())
            assertNull(repository.episode(episode.id))
            assertTrue(repository.recent.value.isEmpty())
            assertTrue(repository.continueListening.value.isEmpty())
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun subscriptionCapReturnsFailure() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-cap").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            for (index in 0 until 200) {
                assertTrue(store.upsertFeed(PodcastFeed(sampleShow(index), emptyList())))
            }
            val source = FakeFeedSource()
            val overflow = sampleShow(500, "Overflow")
            source.handler = {
                PodcastFetchResult.Success(PodcastFeed(overflow, emptyList()), "", "")
            }
            val repository = PodcastRepository(scope, store, source) { 1_000L }
            repository.reloadNow()
            assertEquals(200, repository.shows.value.size)

            val result = repository.subscribe(overflow.feedUrl)

            val failure = result as PodcastResult.Failure
            assertEquals("subscription limit", failure.message)
            assertNull(store.show(overflow.id))
            assertEquals(200, store.shows().size)
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun refreshAllRefreshesEveryShow() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-refresh-all").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val showA = sampleShow(8, "Show A")
            val showB = sampleShow(9, "Show B")
            val episodeA = sampleEpisode(showA, 1)
            val episodeB = sampleEpisode(showB, 1)
            source.handler = { call ->
                if (call.url == showA.feedUrl) {
                    PodcastFetchResult.Success(PodcastFeed(showA, listOf(episodeA)), "", "")
                } else {
                    PodcastFetchResult.Success(PodcastFeed(showB, listOf(episodeB)), "", "")
                }
            }
            val repository = PodcastRepository(scope, store, source) { 1_000L }
            repository.reloadNow()
            repository.subscribe(showA.feedUrl)
            repository.subscribe(showB.feedUrl)
            source.calls.clear()

            source.handler = { call ->
                if (call.url == showA.feedUrl) {
                    PodcastFetchResult.Success(
                        PodcastFeed(showA, listOf(episodeA)),
                        "\"etag-a\"",
                        LAST_MODIFIED,
                    )
                } else {
                    PodcastFetchResult.Success(
                        PodcastFeed(showB, listOf(episodeB)),
                        "\"etag-b\"",
                        LAST_MODIFIED,
                    )
                }
            }
            repository.refreshAll()

            awaitUntil { source.calls.size == 2 }
            assertEquals(
                setOf(showA.feedUrl, showB.feedUrl),
                source.calls.map { it.url }.toSet(),
            )
            awaitUntil { repository.shows.value.all { it.lastError.isEmpty() } }
            assertEquals("\"etag-a\"", store.show(showA.id)?.etag)
            assertEquals("\"etag-b\"", store.show(showB.id)?.etag)
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun episodeByIdReadsTheStoredEpisode() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-episode-by-id").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val source = FakeFeedSource()
            val show = sampleShow(11)
            val first = sampleEpisode(show, 1, publishedAt = 2_000)
            val second = sampleEpisode(show, 2, publishedAt = 1_000)
            source.handler = {
                PodcastFetchResult.Success(PodcastFeed(show, listOf(first, second)), "", "")
            }
            val repository = PodcastRepository(scope, store, source) { 1_000L }
            repository.reloadNow()
            repository.subscribe(show.feedUrl)

            assertEquals(first.id, repository.episodeById(first.id)?.id)
            assertEquals(first.title, repository.episodeById(first.id)?.title)
            assertEquals(show.id, repository.episodeById(first.id)?.showId)
            assertNull(repository.episodeById("episode:missing"))
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun initLoadsStoredShowsAndRecentEpisodes() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-init").toFile()
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            val show = sampleShow(10)
            val episode = sampleEpisode(show, 1)
            assertTrue(store.upsertFeed(PodcastFeed(show, listOf(episode))))

            val repository = PodcastRepository(scope, store, FakeFeedSource()) { 1_000L }

            awaitUntil { repository.shows.value.any { it.id == show.id } }
            assertEquals(listOf(episode.id), repository.recent.value.map { it.id })
            assertNotNull(repository.episode(episode.id))
        } finally {
            scope.cancel()
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun reorderShowsUpdatesShowsFlowAndPersists() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-repo-reorder").toFile()
        val showA = sampleShow(50, "A Show")
        val showB = sampleShow(51, "B Show")
        val showC = sampleShow(52, "C Show")
        val library = repositoryLibrary(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            library.reload()
            val store = library.podcastStore
            for (show in listOf(showA, showB, showC)) {
                assertTrue(store.upsertFeed(PodcastFeed(show, emptyList())))
            }
            val repository = PodcastRepository(scope, store, FakeFeedSource()) { 1_000L }
            repository.reloadNow()
            assertEquals(
                listOf(showA.id, showB.id, showC.id),
                repository.shows.value.map { it.id },
            )

            assertTrue(repository.reorderShows(listOf(showC.id, showA.id, showB.id)))

            assertEquals(
                listOf(showC.id, showA.id, showB.id),
                repository.shows.value.map { it.id },
            )
            assertEquals(
                listOf(showC.id, showA.id, showB.id),
                store.shows().map { it.id },
            )
        } finally {
            scope.cancel()
            library.close()
        }
        try {
            val reopened = repositoryLibrary(root)
            try {
                reopened.reload()
                assertEquals(
                    listOf(showC.id, showA.id, showB.id),
                    reopened.podcastStore.shows().map { it.id },
                )
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private suspend fun awaitUntil(
        timeoutMillis: Long = 5_000,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMillis) {
            while (!condition()) delay(10)
        }
    }

    private fun sampleShow(index: Int, title: String = "Show $index"): PodcastShow {
        val feedUrl = "https://example.com/feed/$index"
        return PodcastShow(
            id = podcastShowId(feedUrl),
            feedUrl = feedUrl,
            title = title,
        )
    }

    private fun sampleEpisode(
        show: PodcastShow,
        number: Int,
        publishedAt: Long = 1_000,
        duration: Long = 100_000,
    ): PodcastEpisode =
        PodcastEpisode(
            id = podcastEpisodeId(show.id, "guid-$number", "https://example.com/$number.mp3"),
            showId = show.id,
            guid = "guid-$number",
            title = "Episode $number",
            description = "Description $number",
            audioUrl = "https://example.com/$number.mp3",
            mimeType = "audio/mpeg",
            durationMs = duration,
            publishedAt = publishedAt,
        )

    private class FakeFeedSource : PodcastFeedSource {
        data class Call(val url: String, val etag: String, val lastModified: String)

        val calls = mutableListOf<Call>()
        var handler: (Call) -> PodcastFetchResult = {
            PodcastFetchResult.Failure("unexpected fetch")
        }

        override suspend fun fetch(
            url: String,
            etag: String,
            lastModified: String,
        ): PodcastFetchResult {
            val call = Call(url, etag, lastModified)
            calls += call
            return handler(call)
        }
    }

    private companion object {
        const val LAST_MODIFIED = "Wed, 01 Jan 2025 00:00:00 GMT"
    }
}

private fun repositoryLibrary(root: File): Library {
    val platform = PodcastRepositoryTestPlatform(root)
    AppText.initialize(platform)
    return Library(platform)
}

private class PodcastRepositoryTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "podcast-repository-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = object : TdClient {
        override fun createClientId() = 1
        override fun send(client: Int, request: String) = Unit
        override fun receive(timeout: Double): String? = null
        override fun execute(request: String): String? = null
    }
    private val preferences = mutableMapOf<String, PodcastRepositoryTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { PodcastRepositoryTestPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase {
        val db = DesktopDatabase(File(filesDir, name))
        try {
            val old = db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
            db.transaction {
                if (old == 0) create(this) else if (old < version) upgrade(this, old, version)
                execSQL("PRAGMA user_version=$version")
            }
            opened(db)
            return db
        } catch (error: Throwable) {
            db.close()
            throw error
        }
    }

    override fun databaseKey() = "unused"
    override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}
    override fun metadata(path: String, name: String) = AudioMetadata(0)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation =
        error("Not used in podcast repository tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class PodcastRepositoryTestPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun remove(key: String) = apply { values.remove(key) }
        override fun clear() = apply { values.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }
}
