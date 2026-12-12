package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastStoreTest {
    @Test
    fun schemaEighteenCreatesPodcastStorage() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-schema").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                assertTrue(library.podcastStore.shows().isEmpty())
            } finally {
                library.close()
            }

            DesktopDatabase(File(root, "library.db")).use { db ->
                val tables =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(tables.contains("podcast_shows"))
                assertTrue(tables.contains("podcast_episodes"))
                val indexes =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(indexes.contains("podcast_episodes_show"))
                assertTrue(indexes.contains("podcast_shows_subscribed"))
                assertTrue(indexes.contains("podcast_shows_feed_url"))
                val columns =
                    db.rawQuery("PRAGMA table_info(podcast_shows)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(columns.contains("sort_order"))
                val version =
                    db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
                assertEquals(18, version)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun upsertReadsShowsAndEpisodesWithSortingAndSubscription() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-crud").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                val showB = show(2, "B Show")
                val showA = show(1, "A Show")
                val showC = show(3, "C Show")
                val episodeB1 = episode(showB, 1, publishedAt = 2_000)
                val episodeB2 = episode(showB, 2, publishedAt = 1_000)
                val episodeC = episode(showC, 1, publishedAt = 3_000)

                assertTrue(store.upsertFeed(PodcastFeed(showB, listOf(episodeB1, episodeB2))))
                assertTrue(store.upsertFeed(PodcastFeed(showA, emptyList())))
                assertTrue(
                    store.upsertFeed(
                        PodcastFeed(showC, listOf(episodeC)),
                        subscribed = false,
                    ),
                )

                assertEquals(listOf(showB.id, showA.id), store.shows().map { it.id })
                assertEquals(2, store.subscribedCount())
                assertEquals(showB.id, store.show(showB.id)?.id)
                assertEquals("https://example.com/feed/2", store.show(showB.id)?.feedUrl)
                assertEquals(showC.id, store.show(showC.id)?.id)
                assertEquals(showC.id, store.showByFeed("http://example.com/feed/3#top")?.id)
                assertNull(store.show("missing"))

                assertEquals(
                    listOf(episodeB1.id, episodeB2.id),
                    store.episodes(showB.id).map { it.id },
                )
                assertEquals(listOf(episodeB1.id), store.episodes(showB.id, limit = 1).map { it.id })
                assertEquals(episodeB1.id, store.episode(episodeB1.id)?.id)
                assertNull(store.episode("missing"))

                assertEquals(
                    listOf(episodeB1.id, episodeB2.id),
                    store.recentEpisodes().map { it.id },
                )

                store.updateFetch(showB.id, "\"etag\"", "last-modified", 4_242, "failure")
                val fetched = store.show(showB.id)
                assertNotNull(fetched)
                assertEquals("\"etag\"", fetched?.etag)
                assertEquals("last-modified", fetched?.lastModified)
                assertEquals(4_242L, fetched?.lastFetchedAt)
                assertEquals("failure", fetched?.lastError)
                assertTrue((fetched?.updatedAt ?: 0) > 0)
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun upsertPreservesLocalProgressAndCreatedAt() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-preserve").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                val show = show(10, "Original Show")
                val episode =
                    episode(show, 1, publishedAt = 1_000, duration = 100_000)
                assertTrue(store.upsertFeed(PodcastFeed(show, listOf(episode))))
                val createdShow = store.show(show.id)!!.createdAt
                val createdEpisode = store.episode(episode.id)!!.createdAt
                assertTrue(createdShow > 0)
                assertTrue(createdEpisode > 0)

                store.updateProgress(episode.id, 40_000, 0)
                Thread.sleep(2)

                val refreshedShow = show.copy(title = "Renamed Show", description = "Updated")
                val refreshedEpisode =
                    episode.copy(
                        title = "Renamed Episode",
                        description = "Updated description",
                        audioUrl = "https://example.com/new.mp3",
                        mimeType = "audio/ogg",
                        durationMs = 120_000,
                        publishedAt = 5_000,
                        imageUrl = "https://example.com/new.jpg",
                        season = 3,
                        episodeNumber = 7,
                        explicit = true,
                    )
                assertTrue(
                    store.upsertFeed(
                        PodcastFeed(refreshedShow, listOf(refreshedEpisode)),
                    ),
                )

                val storedShow = store.show(show.id)!!
                assertEquals("Renamed Show", storedShow.title)
                assertEquals("Updated", storedShow.description)
                assertEquals("https://example.com/feed/10", storedShow.feedUrl)
                assertEquals(createdShow, storedShow.createdAt)
                assertTrue(storedShow.updatedAt >= createdShow)

                val storedEpisode = store.episode(episode.id)!!
                assertEquals("Renamed Episode", storedEpisode.title)
                assertEquals("Updated description", storedEpisode.description)
                assertEquals("https://example.com/new.mp3", storedEpisode.audioUrl)
                assertEquals("audio/ogg", storedEpisode.mimeType)
                assertEquals(120_000L, storedEpisode.durationMs)
                assertEquals(5_000L, storedEpisode.publishedAt)
                assertEquals("https://example.com/new.jpg", storedEpisode.imageUrl)
                assertEquals(3, storedEpisode.season)
                assertEquals(7, storedEpisode.episodeNumber)
                assertTrue(storedEpisode.explicit)
                assertEquals(40_000L, storedEpisode.positionMs)
                assertFalse(storedEpisode.played)
                assertEquals(createdEpisode, storedEpisode.createdAt)
                assertTrue(storedEpisode.updatedAt >= createdEpisode)
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun updateProgressMarksPlayedAtNinetyFivePercentAndUsesStoredDuration() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-progress").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                val show = show(20)
                val known = episode(show, 1, duration = 100_000)
                val unknown = episode(show, 2, duration = 0)
                assertTrue(store.upsertFeed(PodcastFeed(show, listOf(known, unknown))))

                store.updateProgress(known.id, 94_999, 0)
                assertFalse(store.episode(known.id)!!.played)
                store.updateProgress(known.id, 95_000, 0)
                assertTrue(store.episode(known.id)!!.played)
                store.updateProgress(known.id, 10_000, 0)
                assertTrue(store.episode(known.id)!!.played)

                store.setPlayed(known.id, false)
                assertFalse(store.episode(known.id)!!.played)
                store.updateProgress(known.id, -10, 100_000)
                val clamped = store.episode(known.id)!!
                assertEquals(0L, clamped.positionMs)
                assertFalse(clamped.played)

                store.updateProgress(unknown.id, 50_000, 0)
                val unknownStored = store.episode(unknown.id)!!
                assertEquals(50_000L, unknownStored.positionMs)
                assertFalse(unknownStored.played)

                store.updateProgress(unknown.id, 95_000, 100_000)
                assertTrue(store.episode(unknown.id)!!.played)
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun continueListeningAndRecentEpisodesRespectSubscriptionAndPlayed() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-lists").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                val showA = show(30, "A Show")
                val showB = show(31, "B Show")
                val episodeA1 = episode(showA, 1, publishedAt = 1_000)
                val episodeA2 = episode(showA, 2, publishedAt = 3_000)
                val episodeB = episode(showB, 1, publishedAt = 5_000)
                assertTrue(
                    store.upsertFeed(PodcastFeed(showA, listOf(episodeA1, episodeA2))),
                )
                assertTrue(
                    store.upsertFeed(
                        PodcastFeed(showB, listOf(episodeB)),
                        subscribed = false,
                    ),
                )

                store.updateProgress(episodeA1.id, 10_000, 100_000)
                store.updateProgress(episodeA2.id, 95_000, 100_000)
                store.updateProgress(episodeB.id, 10_000, 100_000)

                assertEquals(
                    listOf(episodeA1.id),
                    store.continueListening().map { it.id },
                )
                assertEquals(
                    listOf(episodeA2.id, episodeA1.id),
                    store.recentEpisodes().map { it.id },
                )

                assertTrue(store.upsertFeed(PodcastFeed(showB, emptyList()), subscribed = true))
                assertEquals(
                    listOf(episodeB.id, episodeA1.id),
                    store.continueListening().map { it.id },
                )
                assertEquals(
                    listOf(episodeB.id, episodeA2.id, episodeA1.id),
                    store.recentEpisodes().map { it.id },
                )
                assertEquals(
                    listOf(episodeB.id),
                    store.continueListening(limit = 1).map { it.id },
                )
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun removeShowDeletesItsEpisodesOnly() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-remove").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                val removed = show(40)
                val kept = show(41)
                val removedEpisode = episode(removed, 1)
                val keptEpisode = episode(kept, 1)
                assertTrue(store.upsertFeed(PodcastFeed(removed, listOf(removedEpisode))))
                assertTrue(store.upsertFeed(PodcastFeed(kept, listOf(keptEpisode))))

                store.removeShow(removed.id)

                assertNull(store.show(removed.id))
                assertNull(store.episode(removedEpisode.id))
                assertNotNull(store.show(kept.id))
                assertNotNull(store.episode(keptEpisode.id))
                assertEquals(1, store.subscribedCount())
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun subscribedCapBlocksNewShowsAndAllowsExistingRefresh() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-cap").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                for (index in 0 until 200) {
                    assertTrue(store.upsertFeed(PodcastFeed(show(index), emptyList())))
                }
                assertEquals(200, store.subscribedCount())

                val overflow = show(200)
                assertFalse(store.upsertFeed(PodcastFeed(overflow, emptyList())))
                assertEquals(200, store.subscribedCount())
                assertNull(store.show(overflow.id))

                assertTrue(
                    store.upsertFeed(PodcastFeed(show(0, "Updated Show"), emptyList())),
                )
                assertEquals("Updated Show", store.show(show(0).id)?.title)
                assertEquals(200, store.subscribedCount())

                store.removeShow(show(1).id)
                assertEquals(199, store.subscribedCount())
                assertTrue(store.upsertFeed(PodcastFeed(overflow, emptyList())))
                assertEquals(200, store.subscribedCount())
                assertNotNull(store.show(overflow.id))
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun reorderShowsPersistsCustomOrder() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-reorder").toFile()
        val showA = show(50, "A Show")
        val showB = show(51, "B Show")
        val showC = show(52, "C Show")
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                assertTrue(store.upsertFeed(PodcastFeed(showA, emptyList())))
                assertTrue(store.upsertFeed(PodcastFeed(showB, emptyList())))
                assertTrue(store.upsertFeed(PodcastFeed(showC, emptyList())))
                assertEquals(
                    listOf(showA.id, showB.id, showC.id),
                    store.shows().map { it.id },
                )

                assertTrue(store.reorderShows(listOf(showC.id, showA.id, showB.id)))
                assertEquals(
                    listOf(showC.id, showA.id, showB.id),
                    store.shows().map { it.id },
                )
            } finally {
                library.close()
            }

            val reopened = podcastLibrary(root)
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

    @Test
    fun reorderIgnoresUnknownKeepsOmittedAndRejectsNoOps() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-reorder-merge").toFile()
        val showA = show(60, "A Show")
        val showB = show(61, "B Show")
        val showC = show(62, "C Show")
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                for (show in listOf(showA, showB, showC)) {
                    assertTrue(store.upsertFeed(PodcastFeed(show, emptyList())))
                }
                assertEquals(
                    listOf(showA.id, showB.id, showC.id),
                    store.shows().map { it.id },
                )

                assertTrue(
                    store.reorderShows(listOf(showC.id, "unknown-show", showA.id)),
                )
                assertEquals(
                    listOf(showC.id, showA.id, showB.id),
                    store.shows().map { it.id },
                )

                assertFalse(store.reorderShows(emptyList()))
                assertFalse(store.reorderShows(listOf("unknown-show")))
                assertFalse(store.reorderShows(listOf(showC.id, showA.id, showB.id)))
                assertEquals(
                    listOf(showC.id, showA.id, showB.id),
                    store.shows().map { it.id },
                )
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun newSubscriptionAppendsToCustomOrder() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-reorder-append").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                val showA = show(70, "A Show")
                val showB = show(71, "B Show")
                val showC = show(72, "C Show")
                val showD = show(73, "D Show")
                for (show in listOf(showA, showB, showC)) {
                    assertTrue(store.upsertFeed(PodcastFeed(show, emptyList())))
                }
                assertTrue(store.reorderShows(listOf(showC.id, showA.id, showB.id)))

                assertTrue(store.upsertFeed(PodcastFeed(showD, emptyList())))
                assertEquals(
                    listOf(showC.id, showA.id, showB.id, showD.id),
                    store.shows().map { it.id },
                )
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun refreshKeepsExistingShowPosition() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-reorder-refresh").toFile()
        try {
            val library = podcastLibrary(root)
            try {
                library.reload()
                val store = library.podcastStore
                val showA = show(80, "A Show")
                val showB = show(81, "B Show")
                assertTrue(store.upsertFeed(PodcastFeed(showA, emptyList())))
                assertTrue(store.upsertFeed(PodcastFeed(showB, emptyList())))
                assertTrue(store.reorderShows(listOf(showB.id, showA.id)))

                assertTrue(
                    store.upsertFeed(
                        PodcastFeed(showB.copy(title = "B Renamed"), emptyList()),
                    ),
                )
                assertEquals(
                    listOf(showB.id, showA.id),
                    store.shows().map { it.id },
                )
                assertEquals("B Renamed", store.show(showB.id)?.title)
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun schemaSeventeenUpgradesToEighteenAddingSortOrderAndKeepingTitleOrder() = runBlocking {
        val root = Files.createTempDirectory("mlib-podcast-migration").toFile()
        try {
            val initial = podcastLibrary(root)
            try {
                initial.reload()
            } finally {
                initial.close()
            }

            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP TABLE podcast_shows")
                db.execSQL(
                    "CREATE TABLE podcast_shows(id TEXT PRIMARY KEY,feed_url TEXT NOT NULL UNIQUE,title TEXT NOT NULL,author TEXT NOT NULL DEFAULT '',description TEXT NOT NULL DEFAULT '',image_url TEXT NOT NULL DEFAULT '',language TEXT NOT NULL DEFAULT '',explicit INTEGER NOT NULL DEFAULT 0,subscribed INTEGER NOT NULL DEFAULT 1,etag TEXT NOT NULL DEFAULT '',last_modified TEXT NOT NULL DEFAULT '',last_fetched_at INTEGER NOT NULL DEFAULT 0,last_error TEXT NOT NULL DEFAULT '',created_at INTEGER NOT NULL DEFAULT 0,updated_at INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX podcast_shows_feed_url ON podcast_shows(feed_url)"
                )
                db.execSQL(
                    "CREATE INDEX podcast_shows_subscribed ON podcast_shows(subscribed)"
                )
                for (title in listOf("Bravo", "Alpha", "Charlie")) {
                    db.execSQL(
                        "INSERT INTO podcast_shows(id,feed_url,title) VALUES(?,?,?)",
                        arrayOf("id-$title", "https://example.com/$title", title),
                    )
                }
                db.execSQL("PRAGMA user_version=17")
            }

            val upgraded = podcastLibrary(root)
            try {
                upgraded.reload()
                assertEquals(
                    listOf("id-Alpha", "id-Bravo", "id-Charlie"),
                    upgraded.podcastStore.shows().map { it.id },
                )
            } finally {
                upgraded.close()
            }

            DesktopDatabase(File(root, "library.db")).use { db ->
                val columns =
                    db.rawQuery("PRAGMA table_info(podcast_shows)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(columns.contains("sort_order"))
                val version =
                    db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
                assertEquals(18, version)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun show(index: Int, title: String = "Show $index") =
        PodcastShow(
            id = podcastShowId("https://example.com/feed/$index"),
            feedUrl = "https://example.com/feed/$index",
            title = title,
        )

    private fun episode(
        show: PodcastShow,
        number: Int,
        publishedAt: Long = 1_000,
        duration: Long = 100_000,
    ) =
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

    private fun podcastLibrary(root: File): Library {
        val platform = PodcastTestPlatform(root)
        AppText.initialize(platform)
        return Library(platform)
    }
}

private class PodcastTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "podcast-test"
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
    private val preferences = mutableMapOf<String, PodcastTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { PodcastTestPreferences() }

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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in podcast tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class PodcastTestPreferences : Preferences {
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
