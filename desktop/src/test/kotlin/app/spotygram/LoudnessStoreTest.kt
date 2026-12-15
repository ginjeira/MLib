package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessStoreTest {
    @Test
    fun schemaFifteenUpgradesToSixteenPreservingTracksAndRepairsOnOpen() = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-schema").toFile()
        val key = loudnessContentKey("file-key", "")
        try {
            val initial = loudnessLibrary(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track(
                            "1:10", 1, 10, 100, "Track", "Artist", 180, 1_000, "Source", 1,
                        ),
                    ),
                )
            } finally {
                initial.close()
            }

            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP TABLE loudness_tracks")
                db.execSQL("DROP TABLE loudness_albums")
                db.execSQL("DROP TABLE loudness_links")
                db.execSQL("PRAGMA user_version=15")
            }

            val upgraded = loudnessLibrary(root)
            try {
                upgraded.reload()
                assertEquals("Track", upgraded.state.value.tracks.single().title)
                upgraded.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = key,
                        fileKey = "file-key",
                        lufs = -14.0,
                        truePeakDbtp = -1.0,
                        status = LoudnessStatus.READY,
                        analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                    ),
                )
                assertNotNull(upgraded.loudnessRecord(key))
            } finally {
                upgraded.close()
            }

            DesktopDatabase(File(root, "library.db")).use { db ->
                val tables =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(
                    tables.containsAll(
                        listOf("loudness_tracks", "loudness_albums", "loudness_links")
                    )
                )
                val version =
                    db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
                assertEquals(24, version)
            }

            val reopened = loudnessLibrary(root)
            try {
                reopened.reload()
                assertEquals("Track", reopened.state.value.tracks.single().title)
                assertEquals(
                    LoudnessStatus.READY,
                    reopened.loudnessRecord(key)?.status,
                )
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun contentKeyPrefersFileKeyAndFallsBackToHash() {
        assertEquals("fk:telegram-file", loudnessContentKey("telegram-file", "abc123"))
        assertEquals("sha256:abc123", loudnessContentKey("", "abc123"))
    }

    @Test
    fun sha256FileStreamsContentAndFailsSoftly() {
        val root = Files.createTempDirectory("mlib-loudness-hash").toFile()
        try {
            val file = File(root, "audio.bin").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
            assertEquals(
                "054edec1d0211f624fed0cbca9d4f9400b0e491c43742af2c5b0abebf0c990d8",
                sha256File(file),
            )
            assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                sha256File(File(root, "empty").apply { writeBytes(byteArrayOf()) }),
            )
            assertNull(sha256File(File(root, "missing")))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun reopeningLibraryDropsRecordsFromOldAnalysisVersion() = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-version-open").toFile()
        try {
            val initial = loudnessLibrary(root)
            try {
                initial.reload()
                initial.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:old",
                        fileKey = "old",
                        status = LoudnessStatus.READY,
                        analysisVersion = LOUDNESS_ANALYSIS_VERSION - 1,
                    ),
                )
                assertNotNull(initial.loudnessStore().track("fk:old"))
            } finally {
                initial.close()
            }
            val reopened = loudnessLibrary(root)
            try {
                reopened.reload()
                assertNull(reopened.loudnessStore().track("fk:old"))
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun upsertReadRoundTripsEveryStatusAndNullableFields() = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-records").toFile()
        try {
            val library = loudnessLibrary(root)
            try {
                library.reload()
                val store = library.loudnessStore()
                val ready =
                    LoudnessTrackRecord(
                        contentKey = "fk:ready",
                        fileKey = "ready",
                        contentHash = "hash-ready",
                        sourceSize = 1234,
                        sourceMtime = 5678,
                        lufs = -9.5,
                        truePeakDbtp = -0.25,
                        samplePeakDbfs = -0.5,
                        analysisVersion = 1,
                        analyzedAt = 999,
                        status = LoudnessStatus.READY,
                    )
                val pending =
                    LoudnessTrackRecord(
                        contentKey = "fk:pending",
                        fileKey = "pending",
                        status = LoudnessStatus.PENDING,
                    )
                val unsupported =
                    LoudnessTrackRecord(
                        contentKey = "sha256:unsupported",
                        contentHash = "unsupported",
                        status = LoudnessStatus.UNSUPPORTED,
                        error = "stereo 96 kHz",
                    )
                val error =
                    LoudnessTrackRecord(
                        contentKey = "fk:error",
                        fileKey = "error",
                        status = LoudnessStatus.ERROR,
                        error = "decode failed",
                    )
                for (record in listOf(ready, pending, unsupported, error)) store.upsertTrack(record)

                assertEquals(ready, store.track(ready.contentKey))
                assertEquals(pending, store.track(pending.contentKey))
                assertEquals(unsupported, store.track(unsupported.contentKey))
                assertEquals(error, store.track(error.contentKey))
                assertNull(store.track("fk:missing"))
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun countsAndStaleCleanupTrackAnalysisVersions() = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-counts").toFile()
        try {
            val library = loudnessLibrary(root)
            try {
                library.reload()
                val store = library.loudnessStore()
                assertEquals(
                    mapOf(
                        LoudnessStatus.PENDING to 0,
                        LoudnessStatus.READY to 0,
                        LoudnessStatus.UNSUPPORTED to 0,
                        LoudnessStatus.ERROR to 0,
                    ),
                    store.countByStatus(),
                )
                assertEquals(2, LOUDNESS_ANALYSIS_VERSION)
                store.upsertTrack(record("a", LoudnessStatus.READY, 2))
                store.upsertTrack(record("b", LoudnessStatus.READY, 2))
                store.upsertTrack(record("c", LoudnessStatus.PENDING, 2))
                store.upsertTrack(record("d", LoudnessStatus.ERROR, 1))
                store.upsertTrack(record("e", LoudnessStatus.UNSUPPORTED, 3))

                assertEquals(2, store.countByStatus()[LoudnessStatus.READY])
                assertEquals(1, store.countByStatus()[LoudnessStatus.PENDING])
                assertEquals(1, store.countByStatus()[LoudnessStatus.ERROR])
                assertEquals(1, store.countByStatus()[LoudnessStatus.UNSUPPORTED])
                assertEquals(2, store.staleCount())
                assertEquals(4, store.staleCount(1))
                assertEquals(5, store.staleCount(99))

                assertEquals(4, store.deleteStale(1))
                assertEquals(0, store.staleCount(1))
                assertEquals(1, store.countByStatus().values.sum())
                assertNull(store.track("fk:a"))
                assertNull(store.track("fk:e"))
                assertNotNull(store.track("fk:d"))
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun albumRoundTripsIncludingNullGain() = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-album").toFile()
        try {
            val library = loudnessLibrary(root)
            try {
                library.reload()
                val store = library.loudnessStore()
                val album =
                    LoudnessAlbumRecord(
                        albumId = "album-1",
                        account = 123,
                        lufs = -12.5,
                        truePeakDbtp = null,
                        trackCount = 10,
                        memberFingerprint = "fingerprint",
                        analysisVersion = 1,
                        analyzedAt = 777,
                        status = LoudnessStatus.READY,
                    )
                store.upsertAlbum(album)
                assertEquals(album, store.album("album-1"))
                assertNull(store.album("album-missing"))

                store.upsertAlbum(album.copy(lufs = null, status = LoudnessStatus.ERROR, error = "no tracks"))
                assertEquals(
                    LoudnessAlbumRecord(
                        albumId = "album-1",
                        account = 123,
                        lufs = null,
                        truePeakDbtp = null,
                        trackCount = 10,
                        memberFingerprint = "fingerprint",
                        analysisVersion = 1,
                        analyzedAt = 777,
                        status = LoudnessStatus.ERROR,
                        error = "no tracks",
                    ),
                    store.album("album-1"),
                )
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun trackLinksRoundTripAndResolveOnlyWhenLinked() = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-links").toFile()
        try {
            val library = loudnessLibrary(root)
            try {
                library.reload()
                val store = library.loudnessStore()
                val record =
                    LoudnessTrackRecord(
                        contentKey = "fk:linked",
                        fileKey = "linked",
                        lufs = -18.0,
                        status = LoudnessStatus.READY,
                    )
                store.upsertTrack(record)

                assertNull(store.contentKeyForTrack("track-1"))
                assertNull(store.analysisForTrack("track-1"))

                store.linkTrack("track-1", "fk:linked")
                assertEquals("fk:linked", store.contentKeyForTrack("track-1"))
                assertEquals(record, store.analysisForTrack("track-1"))
                assertEquals(record, library.loudnessForTrack("track-1"))

                store.linkTrack("track-1", "fk:missing")
                assertEquals("fk:missing", store.contentKeyForTrack("track-1"))
                assertNull(store.analysisForTrack("track-1"))

                store.linkTrack("track-1", "fk:linked")
                store.deleteLink("track-1")
                assertNull(store.contentKeyForTrack("track-1"))
                assertNull(store.analysisForTrack("track-1"))
                assertNull(library.loudnessForTrack("track-1"))
                assertEquals(record, store.track("fk:linked"))
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun linkTableIsRepairedIdempotentlyWithExistingVersion() = runBlocking {
        val root = Files.createTempDirectory("mlib-loudness-link-repair").toFile()
        try {
            val library = loudnessLibrary(root)
            try {
                library.reload()
                library.loudnessStore()
                    .upsertTrack(record("kept", LoudnessStatus.READY, LOUDNESS_ANALYSIS_VERSION))
                library.loudnessStore().linkTrack("track-1", "fk:kept")
            } finally {
                library.close()
            }

            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP TABLE loudness_links")
            }

            val repaired = loudnessLibrary(root)
            try {
                repaired.reload()
                assertNull(repaired.loudnessStore().contentKeyForTrack("track-1"))
                repaired.loudnessStore().linkTrack("track-1", "fk:kept")
                assertEquals("fk:kept", repaired.loudnessStore().contentKeyForTrack("track-1"))
                assertEquals(
                    LoudnessStatus.READY,
                    repaired.loudnessForTrack("track-1")?.status,
                )
            } finally {
                repaired.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun record(key: String, status: LoudnessStatus, version: Int) =
        LoudnessTrackRecord(
            contentKey = "fk:$key",
            fileKey = key,
            analysisVersion = version,
            status = status,
        )
}

private class LoudnessTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "loudness-test"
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
    private val preferences = mutableMapOf<String, LoudnessTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { LoudnessTestPreferences() }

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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in loudness tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class LoudnessTestPreferences : Preferences {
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

private fun loudnessLibrary(root: File): Library {
    val platform = LoudnessTestPlatform(root)
    AppText.initialize(platform)
    return Library(platform)
}
