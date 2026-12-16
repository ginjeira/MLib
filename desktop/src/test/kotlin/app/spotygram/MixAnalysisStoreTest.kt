package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixAnalysisStoreTest {
    private fun analysis(
        bpm: Double = 128.0,
        confidence: Float = 0.82f,
        energy: Float = 0.71f,
    ) = TrackMixAnalysis(
        bpm = bpm,
        beatPeriodMs = 60_000.0 / bpm,
        firstBeatMs = 120L,
        firstDownbeatMs = 589L,
        firstAudibleMs = 80L,
        phraseBeats = 16,
        confidence = confidence,
        energy = energy,
        durationMs = 180_000L,
        analysisVersion = MIX_ANALYSIS_VERSION,
    )

    private fun assertRecordEquals(expected: MixAnalysisRecord, actual: MixAnalysisRecord?) {
        assertNotNull(actual)
        val found = actual!!
        assertEquals(expected.trackId, found.trackId)
        assertEquals(expected.fileKey, found.fileKey)
        assertEquals(expected.sourceSize, found.sourceSize)
        assertEquals(expected.sourceMtime, found.sourceMtime)
        assertEquals(expected.analysisVersion, found.analysisVersion)
        assertEquals(expected.analyzedAt, found.analyzedAt)
        assertEquals(expected.analysis.bpm, found.analysis.bpm, 0.0)
        assertEquals(expected.analysis.beatPeriodMs, found.analysis.beatPeriodMs, 1e-6)
        assertEquals(expected.analysis.firstBeatMs, found.analysis.firstBeatMs)
        assertEquals(expected.analysis.firstDownbeatMs, found.analysis.firstDownbeatMs)
        assertEquals(expected.analysis.firstAudibleMs, found.analysis.firstAudibleMs)
        assertEquals(expected.analysis.phraseBeats, found.analysis.phraseBeats)
        assertEquals(expected.analysis.confidence, found.analysis.confidence, 0f)
        assertEquals(expected.analysis.energy, found.analysis.energy, 0f)
        assertEquals(expected.analysis.durationMs, found.analysis.durationMs)
        assertEquals(expected.analysis.analysisVersion, found.analysis.analysisVersion)
    }

    @Test
    fun roundTripsOverwritesDeletesAndClearsRecords() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-store").toFile()
        try {
            val library = mixLibrary(root)
            try {
                library.reload()
                val store = library.mixAnalysisStore
                assertNull(store.get("missing"))

                val first =
                    MixAnalysisRecord(
                        trackId = "track-1",
                        fileKey = "file-key-1",
                        sourceSize = 4_096L,
                        sourceMtime = 1_700_000_000_000L,
                        analysisVersion = MIX_ANALYSIS_VERSION,
                        analyzedAt = 1_700_000_001_000L,
                        analysis = analysis(),
                    )
                assertTrue(store.put(first))
                assertRecordEquals(first, store.get("track-1"))

                val second =
                    first.copy(
                        fileKey = "file-key-2",
                        sourceSize = 8_192L,
                        sourceMtime = 1_700_000_002_000L,
                        analyzedAt = 1_700_000_003_000L,
                        analysis = analysis(bpm = 90.0, confidence = 0.9f, energy = 0.4f),
                    )
                assertTrue(store.put(second))
                assertRecordEquals(second, store.get("track-1"))

                assertTrue(store.put(first.copy(trackId = "track-2", fileKey = "file-key-3")))
                assertNotNull(store.get("track-2"))
                assertTrue(store.delete("track-1"))
                assertNull(store.get("track-1"))
                assertNotNull(store.get("track-2"))
                assertTrue(store.delete("missing"))
                assertNull(store.get("missing"))

                assertTrue(store.clear())
                assertNull(store.get("track-2"))
            } finally {
                library.close()
            }
            val reopened = mixLibrary(root)
            try {
                reopened.reload()
                assertNull(reopened.mixAnalysisStore.get("track-2"))
                val persisted =
                    MixAnalysisRecord(
                        trackId = "track-3",
                        fileKey = "persisted",
                        sourceSize = 10L,
                        sourceMtime = 20L,
                        analyzedAt = 30L,
                        analysis = analysis(bpm = 140.0),
                    )
                assertTrue(reopened.mixAnalysisStore.put(persisted))
            } finally {
                reopened.close()
            }
            val verified = mixLibrary(root)
            try {
                verified.reload()
                assertEquals(
                    "persisted",
                    verified.mixAnalysisStore.get("track-3")?.fileKey,
                )
                assertEquals(140.0, verified.mixAnalysisStore.get("track-3")?.analysis?.bpm)
            } finally {
                verified.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun getFreshValidatesVersionFileKeySizeAndMtime() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-fresh").toFile()
        try {
            val library = mixLibrary(root)
            try {
                library.reload()
                val store = library.mixAnalysisStore
                val record =
                    MixAnalysisRecord(
                        trackId = "track-1",
                        fileKey = "fk-1",
                        sourceSize = 1_000L,
                        sourceMtime = 2_000L,
                        analysisVersion = MIX_ANALYSIS_VERSION,
                        analyzedAt = 3_000L,
                        analysis = analysis(),
                    )
                assertTrue(store.put(record))
                assertEquals(record, store.getFresh("track-1", "fk-1", 1_000L, 2_000L))
                assertEquals(record, store.getFresh("track-1"))
                assertNull(store.getFresh("track-1", "other", 1_000L, 2_000L))
                assertNull(store.getFresh("track-1", "fk-1", 1_001L, 2_000L))
                assertNull(store.getFresh("track-1", "fk-1", 1_000L, 2_001L))
                assertNull(store.getFresh("missing", "fk-1", 1_000L, 2_000L))
                assertTrue(record.isFresh("fk-1", 1_000L, 2_000L))
                assertFalse(record.isFresh("fk-1", 1_000L, 2_001L))
                assertFalse(record.isFresh(analysisVersion = MIX_ANALYSIS_VERSION + 1))

                val old = record.copy(trackId = "track-old", analysisVersion = 0)
                assertTrue(store.put(old))
                assertNull(store.getFresh("track-old"))
                assertNotNull(store.getFresh("track-old", analysisVersion = 0))
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun staleVersionsArePurgedOnDeleteAndDatabaseOpen() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-stale").toFile()
        try {
            val library = mixLibrary(root)
            try {
                library.reload()
                val store = library.mixAnalysisStore
                val current =
                    MixAnalysisRecord(
                        trackId = "current",
                        fileKey = "fk-current",
                        analysisVersion = MIX_ANALYSIS_VERSION,
                        analysis = analysis(bpm = 128.0),
                    )
                val stale =
                    current.copy(
                        trackId = "stale",
                        fileKey = "fk-stale",
                        analysisVersion = MIX_ANALYSIS_VERSION - 1,
                    )
                assertTrue(store.put(current))
                assertTrue(store.put(stale))
                assertEquals(1, store.staleCount())
                assertEquals(1, store.staleCount(MIX_ANALYSIS_VERSION - 1))
                assertEquals(1, store.deleteStale())
                assertNull(store.get("stale"))
                assertNotNull(store.get("current"))
                assertEquals(0, store.staleCount())

                assertTrue(store.put(stale))
                assertTrue(store.put(current.copy(trackId = "current-2", fileKey = "fk-2")))
            } finally {
                library.close()
            }
            val reopened = mixLibrary(root)
            try {
                reopened.reload()
                val store = reopened.mixAnalysisStore
                assertNull(store.get("stale"))
                assertNotNull(store.get("current"))
                assertNotNull(store.get("current-2"))
                assertEquals(0, store.staleCount())
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun defensiveAgainstBlankIdsInvalidValuesAndMissingTables() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-defensive").toFile()
        try {
            val library = mixLibrary(root)
            try {
                library.reload()
                val store = library.mixAnalysisStore
                assertFalse(store.put(MixAnalysisRecord(trackId = "  ")))
                assertFalse(store.delete(" "))
                assertNull(store.get(" "))
                assertNull(store.getFresh(" "))

                val bad =
                    MixAnalysisRecord(
                        trackId = "track-1",
                        fileKey = "fk",
                        sourceSize = -5L,
                        sourceMtime = -10L,
                        analyzedAt = -20L,
                        analysis =
                            TrackMixAnalysis(
                                bpm = Double.NaN,
                                beatPeriodMs = -5.0,
                                firstBeatMs = -1L,
                                firstDownbeatMs = -2L,
                                firstAudibleMs = -3L,
                                phraseBeats = 0,
                                confidence = Double.NaN.toFloat(),
                                energy = -1f,
                                durationMs = -60L,
                            ),
                    )
                assertTrue(store.put(bad))
                val stored = store.get("track-1")
                assertNotNull(stored)
                assertEquals(0L, stored?.sourceSize)
                assertEquals(0L, stored?.sourceMtime)
                assertEquals(0L, stored?.analyzedAt)
                val found = stored!!.analysis
                assertEquals(MIX_ANALYSIS_MIN_BPM, found.bpm, 0.0)
                assertEquals(0.0, found.beatPeriodMs, 0.0)
                assertEquals(0L, found.firstBeatMs)
                assertEquals(0L, found.firstDownbeatMs)
                assertEquals(0L, found.firstAudibleMs)
                assertEquals(1, found.phraseBeats)
                assertEquals(0f, found.confidence, 0f)
                assertEquals(0f, found.energy, 0f)
                assertEquals(0L, found.durationMs)

                val clamped =
                    MixAnalysisRecord(
                        trackId = "track-2",
                        analysis =
                            TrackMixAnalysis(
                                bpm = 500.0,
                                beatPeriodMs = Double.POSITIVE_INFINITY,
                                firstBeatMs = 1L,
                                firstDownbeatMs = 2L,
                                phraseBeats = 100,
                                confidence = 2f,
                                energy = 0.5f,
                                durationMs = 10L,
                            ),
                    )
                assertTrue(store.put(clamped))
                val clampedFound = store.get("track-2")!!.analysis
                assertEquals(MIX_ANALYSIS_MAX_BPM, clampedFound.bpm, 0.0)
                assertEquals(0.0, clampedFound.beatPeriodMs, 0.0)
                assertEquals(64, clampedFound.phraseBeats)
                assertEquals(1f, clampedFound.confidence, 0f)
                assertEquals(0.5f, clampedFound.energy, 0f)
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }

        val missingRoot = Files.createTempDirectory("mlib-mix-missing-table").toFile()
        try {
            DesktopDatabase(File(missingRoot, "empty.db")).use { db ->
                val store = MixAnalysisStore(db)
                assertNull(store.get("x"))
                assertFalse(store.put(MixAnalysisRecord(trackId = "x")))
                assertFalse(store.delete("x"))
                assertFalse(store.clear())
                assertNull(store.getFresh("x"))
            }
        } finally {
            missingRoot.deleteRecursively()
        }
    }

    @Test
    fun repairRecreatesUnkeyedTableAndDeduplicatesTrackIds() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-repair-key").toFile()
        try {
            val initial = mixLibrary(root)
            try {
                initial.reload()
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP TABLE mix_analyses")
                db.execSQL(
                    "CREATE TABLE mix_analyses(file_key TEXT,source_size INTEGER,source_mtime INTEGER,analysis_version INTEGER,analyzed_at INTEGER,bpm REAL,beat_period_ms REAL,first_beat_ms INTEGER,first_downbeat_ms INTEGER,first_audible_ms INTEGER,phrase_beats INTEGER,confidence REAL,energy REAL,duration_ms INTEGER)"
                )
                db.execSQL(
                    "INSERT INTO mix_analyses(file_key,source_size,analysis_version,analyzed_at,bpm,beat_period_ms,first_beat_ms,first_downbeat_ms,first_audible_ms,phrase_beats,confidence,energy,duration_ms) VALUES('orphan',10,1,2,120,500,0,0,0,16,0.8,0.5,1000)"
                )
            }
            val repaired = mixLibrary(root)
            try {
                repaired.reload()
                val store = repaired.mixAnalysisStore
                assertNull(store.get("orphan"))
                val record =
                    MixAnalysisRecord(
                        trackId = "track-1",
                        fileKey = "fk-1",
                        sourceSize = 100L,
                        sourceMtime = 200L,
                        analyzedAt = 300L,
                        analysis = analysis(bpm = 100.0),
                    )
                assertTrue(store.put(record))
                assertTrue(store.put(record.copy(analysis = analysis(bpm = 110.0))))
                assertEquals(110.0, store.get("track-1")?.analysis?.bpm)
            } finally {
                repaired.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val columns =
                    db.rawQuery("PRAGMA table_info(mix_analyses)", null).use { c ->
                        buildMap {
                            while (c.moveToNext()) put(c.getString(1), c.getString(4))
                        }
                    }
                assertTrue(columns.containsKey("track_id"))
                assertEquals("0", columns["analysis_version"])
                assertEquals("0", columns["analyzed_at"])
                val count =
                    db.rawQuery("SELECT COUNT(*) FROM mix_analyses", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(1, count)
                val duplicates =
                    db.rawQuery(
                            "SELECT COUNT(*) FROM mix_analyses GROUP BY track_id HAVING COUNT(*)>1",
                            null,
                        )
                        .use { it.moveToFirst() }
                assertFalse(duplicates)
            }
        } finally {
            root.deleteRecursively()
        }

        val duplicateRoot = Files.createTempDirectory("mlib-mix-repair-dupes").toFile()
        try {
            val initial = mixLibrary(duplicateRoot)
            try {
                initial.reload()
            } finally {
                initial.close()
            }
            DesktopDatabase(File(duplicateRoot, "library.db")).use { db ->
                db.execSQL("DROP TABLE mix_analyses")
                db.execSQL(
                    "CREATE TABLE mix_analyses(track_id TEXT,file_key TEXT,source_size INTEGER,source_mtime INTEGER,analysis_version INTEGER,analyzed_at INTEGER,bpm REAL,beat_period_ms REAL,first_beat_ms INTEGER,first_downbeat_ms INTEGER,first_audible_ms INTEGER,phrase_beats INTEGER,confidence REAL,energy REAL,duration_ms INTEGER)"
                )
                db.execSQL(
                    "INSERT INTO mix_analyses(track_id,file_key,analysis_version,analyzed_at,bpm) VALUES('dup','old',${MIX_ANALYSIS_VERSION},0,90)"
                )
                db.execSQL(
                    "INSERT INTO mix_analyses(track_id,file_key,analysis_version,analyzed_at,bpm) VALUES('dup','new',${MIX_ANALYSIS_VERSION},0,128)"
                )
                db.execSQL(
                    "INSERT INTO mix_analyses(track_id,file_key,analysis_version,analyzed_at,bpm) VALUES(NULL,'null-key',${MIX_ANALYSIS_VERSION},0,100)"
                )
            }
            val repaired = mixLibrary(duplicateRoot)
            try {
                repaired.reload()
                val store = repaired.mixAnalysisStore
                assertEquals("new", store.get("dup")?.fileKey)
                assertEquals(128.0, store.get("dup")?.analysis?.bpm)
                assertTrue(store.put(MixAnalysisRecord(trackId = "dup", fileKey = "latest")))
                assertEquals("latest", store.get("dup")?.fileKey)
            } finally {
                repaired.close()
            }
            DesktopDatabase(File(duplicateRoot, "library.db")).use { db ->
                val count =
                    db.rawQuery(
                            "SELECT COUNT(*) FROM mix_analyses WHERE track_id='dup'",
                            null,
                        )
                        .use {
                            it.moveToFirst()
                            it.getInt(0)
                        }
                assertEquals(1, count)
            }
        } finally {
            duplicateRoot.deleteRecursively()
        }
    }

    @Test
    fun malformedStoredTextIsParsedDefensively() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-malformed").toFile()
        try {
            val library = mixLibrary(root)
            try {
                library.reload()
            } finally {
                library.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT OR REPLACE INTO mix_analyses(track_id,file_key,source_size,source_mtime,analysis_version,analyzed_at,bpm,beat_period_ms,first_beat_ms,first_downbeat_ms,first_audible_ms,phrase_beats,confidence,energy,duration_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        "bad",
                        "fk",
                        "not-a-number",
                        "bad-mtime",
                        "oops",
                        "bad-analyzed",
                        "NaN",
                        "bad-period",
                        "bad-beat",
                        "bad-downbeat",
                        "bad-audible",
                        "bad-phrase",
                        "NaN",
                        "NaN",
                        "bad-duration",
                    ),
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO mix_analyses(track_id,file_key,source_size,source_mtime,analysis_version,analyzed_at,bpm,beat_period_ms,first_beat_ms,first_downbeat_ms,first_audible_ms,phrase_beats,confidence,energy,duration_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        "bad2",
                        "fk",
                        "not-a-number",
                        "bad-mtime",
                        "oops",
                        "bad-analyzed",
                        -5.0,
                        Double.POSITIVE_INFINITY,
                        "bad-beat",
                        "bad-downbeat",
                        "bad-audible",
                        "bad-phrase",
                        "NaN",
                        "NaN",
                        "bad-duration",
                    ),
                )
                val store = MixAnalysisStore(db)
                val record = store.get("bad")
                assertNotNull(record)
                val found = record!!
                assertEquals("bad", found.trackId)
                assertEquals("fk", found.fileKey)
                assertEquals(0L, found.sourceSize)
                assertEquals(0L, found.sourceMtime)
                assertEquals(0, found.analysisVersion)
                assertEquals(0L, found.analyzedAt)
                val parsed = found.analysis
                assertEquals(MIX_ANALYSIS_MIN_BPM, parsed.bpm, 0.0)
                assertEquals(0.0, parsed.beatPeriodMs, 0.0)
                assertEquals(0L, parsed.firstBeatMs)
                assertEquals(0L, parsed.firstDownbeatMs)
                assertEquals(0L, parsed.firstAudibleMs)
                assertEquals(16, parsed.phraseBeats)
                assertEquals(0f, parsed.confidence, 0f)
                assertEquals(0f, parsed.energy, 0f)
                assertEquals(0L, parsed.durationMs)
                assertEquals(MIX_ANALYSIS_MIN_BPM, store.get("bad2")!!.analysis.bpm, 0.0)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mixAnalysesAreExcludedFromExportAndSyncSettings() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-export").toFile()
        val library = mixLibrary(root)
        try {
            library.reload()
            library.sync.bind(123L)
            assertTrue(
                library.mixAnalysisStore.put(
                    MixAnalysisRecord(
                        trackId = "MIX_SECRET_TRACK_ID",
                        fileKey = "MIX_SECRET_FILE_KEY",
                        analysis = analysis(bpm = 128.0),
                    ),
                ),
            )
            val export = library.exportJson()
            val diagnostic = library.exportJson(includeDiagnostics = true)
            assertEquals(
                setOf("schema", "exported_at", "tracks", "albums", "playlists", "sources"),
                JSONObject(export).keys().asSequence().toSet(),
            )
            for (json in listOf(export, diagnostic)) {
                assertFalse(json.contains("mix_analyses"))
                assertFalse(json.contains("MIX_SECRET_TRACK_ID"))
                assertFalse(json.contains("MIX_SECRET_FILE_KEY"))
            }
            assertEquals(
                setOf(
                    "theme",
                    "language",
                    "hide_duplicates",
                    "resume_long_audio",
                    "resume_minutes",
                    "wifi_only",
                    "discard_listened",
                ),
                LibrarySync.settings,
            )
            assertTrue(runCatching { library.sync.setting("mix_analysis", true) }.isFailure)
            val records = library.sync.records()
            assertFalse(
                records.any {
                    it.key.contains("mix_analys") ||
                        it.value.contains("MIX_SECRET_TRACK_ID") ||
                        it.value.contains("MIX_SECRET_FILE_KEY")
                },
            )
            library.reload()
            assertEquals(
                "MIX_SECRET_FILE_KEY",
                library.mixAnalysisStore.get("MIX_SECRET_TRACK_ID")?.fileKey,
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }
}

private class MixStoreTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "mix-store-test"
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
    private val preferences = mutableMapOf<String, MixStoreTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { MixStoreTestPreferences() }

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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in mix store tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class MixStoreTestPreferences : Preferences {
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

private fun mixLibrary(root: File): Library {
    val platform = MixStoreTestPlatform(root)
    AppText.initialize(platform)
    return Library(platform)
}
