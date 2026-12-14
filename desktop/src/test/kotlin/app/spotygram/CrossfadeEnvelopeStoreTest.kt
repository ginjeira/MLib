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

class CrossfadeEnvelopeStoreTest {
    @Test
    fun roundTripsOverwritesDeletesAndClearsRecords() = runBlocking {
        val root = Files.createTempDirectory("mlib-crossfade-store").toFile()
        try {
            val library = envelopeLibrary(root)
            try {
                library.reload()
                val store = library.crossfadeEnvelopeStore
                assertNull(store.get("missing"))

                val first =
                    CrossfadeEnvelopeRecord(
                        trackId = "track-1",
                        fileKey = "file-key-1",
                        sourceSize = 4_096L,
                        sourceMtime = 1_700_000_000_000L,
                        analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                        analyzedAt = 1_700_000_001_000L,
                        summary =
                            TrackEnvelopeSummary(
                                headSilenceMs = 250L,
                                headAttackMs = 100L,
                                tailSilenceMs = 750L,
                                tailFadeMs = 1_500L,
                                bodyRmsDbfs = -14.25,
                                durationMs = 180_000L,
                                analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                            ),
                    )
                assertTrue(store.put(first))
                assertEquals(first, store.get("track-1"))

                val second =
                    CrossfadeEnvelopeRecord(
                        trackId = "track-1",
                        fileKey = "file-key-2",
                        sourceSize = 8_192L,
                        sourceMtime = 1_700_000_002_000L,
                        analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                        analyzedAt = 1_700_000_003_000L,
                        summary =
                            TrackEnvelopeSummary(
                                headSilenceMs = 0L,
                                headAttackMs = 0L,
                                tailSilenceMs = 2_000L,
                                tailFadeMs = 500L,
                                bodyRmsDbfs = -18.5,
                                durationMs = 200_000L,
                            ),
                    )
                assertTrue(store.put(second))
                assertEquals(second, store.get("track-1"))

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
            val reopened = envelopeLibrary(root)
            try {
                reopened.reload()
                assertNull(reopened.crossfadeEnvelopeStore.get("track-2"))
                val persisted =
                    CrossfadeEnvelopeRecord(
                        trackId = "track-3",
                        fileKey = "persisted",
                        sourceSize = 10L,
                        sourceMtime = 20L,
                        analyzedAt = 30L,
                        summary =
                            TrackEnvelopeSummary(
                                headSilenceMs = 100L,
                                headAttackMs = 50L,
                                tailSilenceMs = 200L,
                                tailFadeMs = 300L,
                                bodyRmsDbfs = -12.0,
                                durationMs = 60_000L,
                            ),
                    )
                assertTrue(reopened.crossfadeEnvelopeStore.put(persisted))
            } finally {
                reopened.close()
            }
            val verified = envelopeLibrary(root)
            try {
                verified.reload()
                assertEquals(
                    "persisted",
                    verified.crossfadeEnvelopeStore.get("track-3")?.fileKey,
                )
            } finally {
                verified.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun getFreshValidatesVersionFileKeySizeAndMtime() = runBlocking {
        val root = Files.createTempDirectory("mlib-crossfade-fresh").toFile()
        try {
            val library = envelopeLibrary(root)
            try {
                library.reload()
                val store = library.crossfadeEnvelopeStore
                val record =
                    CrossfadeEnvelopeRecord(
                        trackId = "track-1",
                        fileKey = "fk-1",
                        sourceSize = 1_000L,
                        sourceMtime = 2_000L,
                        analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                        analyzedAt = 3_000L,
                        summary = TrackEnvelopeSummary(durationMs = 1_000L),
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
                assertFalse(record.isFresh(analysisVersion = ENVELOPE_ANALYSIS_VERSION + 1))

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
    fun defensiveAgainstBlankIdsInvalidValuesAndMissingTables() = runBlocking {
        val root = Files.createTempDirectory("mlib-crossfade-defensive").toFile()
        try {
            val library = envelopeLibrary(root)
            try {
                library.reload()
                val store = library.crossfadeEnvelopeStore
                assertFalse(store.put(CrossfadeEnvelopeRecord(trackId = "  ")))
                assertFalse(store.delete(" "))
                assertNull(store.get(" "))
                assertNull(store.getFresh(" "))

                val badBody =
                    CrossfadeEnvelopeRecord(
                        trackId = "track-1",
                        fileKey = "fk",
                        sourceSize = -5L,
                        sourceMtime = -10L,
                        analyzedAt = -20L,
                        summary =
                            TrackEnvelopeSummary(
                                tailSilenceMs = -20L,
                                headSilenceMs = -30L,
                                headAttackMs = -40L,
                                tailFadeMs = -50L,
                                bodyRmsDbfs = Double.NaN,
                                durationMs = -60L,
                            ),
                    )
                assertTrue(store.put(badBody))
                val stored = store.get("track-1")
                assertNotNull(stored)
                assertEquals(0L, stored?.sourceSize)
                assertEquals(0L, stored?.sourceMtime)
                assertEquals(0L, stored?.analyzedAt)
                assertEquals(0L, stored?.summary?.headSilenceMs)
                assertEquals(0L, stored?.summary?.headAttackMs)
                assertEquals(0L, stored?.summary?.tailSilenceMs)
                assertEquals(0L, stored?.summary?.tailFadeMs)
                assertEquals(0L, stored?.summary?.durationMs)
                assertEquals(-120.0, stored?.summary?.bodyRmsDbfs!!, 0.0)

                assertTrue(store.put(badBody.copy(trackId = "track-kept", sourceSize = 100L)))
                assertFalse(store.put(badBody.copy(trackId = "")))
                assertEquals(100L, store.get("track-kept")?.sourceSize)
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }

        val missingRoot = Files.createTempDirectory("mlib-crossfade-missing-table").toFile()
        try {
            DesktopDatabase(File(missingRoot, "empty.db")).use { db ->
                val store = CrossfadeEnvelopeStore(db)
                assertNull(store.get("x"))
                assertFalse(store.put(CrossfadeEnvelopeRecord(trackId = "x")))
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
        val root = Files.createTempDirectory("mlib-crossfade-repair-key").toFile()
        try {
            val initial = envelopeLibrary(root)
            try {
                initial.reload()
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP TABLE crossfade_envelopes")
                db.execSQL(
                    "CREATE TABLE crossfade_envelopes(file_key TEXT,source_size INTEGER,source_mtime INTEGER,analysis_version INTEGER,analyzed_at INTEGER,head_silence_ms INTEGER,head_attack_ms INTEGER,tail_silence_ms INTEGER,tail_fade_ms INTEGER,body_rms_dbfs REAL,duration_ms INTEGER)"
                )
                db.execSQL(
                    "INSERT INTO crossfade_envelopes(file_key,source_size,analysis_version,analyzed_at,head_silence_ms,head_attack_ms,tail_silence_ms,tail_fade_ms,body_rms_dbfs,duration_ms) VALUES('orphan',10,1,2,0,0,0,0,-20,1000)"
                )
            }
            val repaired = envelopeLibrary(root)
            try {
                repaired.reload()
                val store = repaired.crossfadeEnvelopeStore
                assertNull(store.get("orphan"))
                val record =
                    CrossfadeEnvelopeRecord(
                        trackId = "track-1",
                        fileKey = "fk-1",
                        sourceSize = 100L,
                        sourceMtime = 200L,
                        analyzedAt = 300L,
                        summary = TrackEnvelopeSummary(tailFadeMs = 400L),
                    )
                assertTrue(store.put(record))
                assertTrue(store.put(record.copy(summary = TrackEnvelopeSummary(tailFadeMs = 500L))))
                assertEquals(500L, store.get("track-1")?.summary?.tailFadeMs)
            } finally {
                repaired.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val columns =
                    db.rawQuery("PRAGMA table_info(crossfade_envelopes)", null).use { c ->
                        buildMap {
                            while (c.moveToNext()) put(c.getString(1), c.getString(4))
                        }
                    }
                assertTrue(columns.containsKey("track_id"))
                assertEquals("0", columns["analysis_version"])
                assertEquals("0", columns["analyzed_at"])
                val count =
                    db.rawQuery("SELECT COUNT(*) FROM crossfade_envelopes", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(1, count)
                val duplicates =
                    db.rawQuery(
                            "SELECT COUNT(*) FROM crossfade_envelopes GROUP BY track_id HAVING COUNT(*)>1",
                            null,
                        )
                        .use { it.moveToFirst() }
                assertFalse(duplicates)
            }
        } finally {
            root.deleteRecursively()
        }

        val duplicateRoot = Files.createTempDirectory("mlib-crossfade-repair-dupes").toFile()
        try {
            val initial = envelopeLibrary(duplicateRoot)
            try {
                initial.reload()
            } finally {
                initial.close()
            }
            DesktopDatabase(File(duplicateRoot, "library.db")).use { db ->
                db.execSQL("DROP TABLE crossfade_envelopes")
                db.execSQL(
                    "CREATE TABLE crossfade_envelopes(track_id TEXT,file_key TEXT,source_size INTEGER,source_mtime INTEGER,analysis_version INTEGER,analyzed_at INTEGER,head_silence_ms INTEGER,head_attack_ms INTEGER,tail_silence_ms INTEGER,tail_fade_ms INTEGER,body_rms_dbfs REAL,duration_ms INTEGER)"
                )
                db.execSQL(
                    "INSERT INTO crossfade_envelopes(track_id,file_key,analysis_version,analyzed_at,tail_fade_ms) VALUES('dup','old',0,0,111)"
                )
                db.execSQL(
                    "INSERT INTO crossfade_envelopes(track_id,file_key,analysis_version,analyzed_at,tail_fade_ms) VALUES('dup','new',0,0,222)"
                )
                db.execSQL(
                    "INSERT INTO crossfade_envelopes(track_id,file_key,analysis_version,analyzed_at,tail_fade_ms) VALUES(NULL,'null-key',0,0,333)"
                )
            }
            val repaired = envelopeLibrary(duplicateRoot)
            try {
                repaired.reload()
                val store = repaired.crossfadeEnvelopeStore
                assertEquals("new", store.get("dup")?.fileKey)
                assertEquals(222L, store.get("dup")?.summary?.tailFadeMs)
                assertTrue(store.put(CrossfadeEnvelopeRecord(trackId = "dup", fileKey = "latest")))
                assertEquals("latest", store.get("dup")?.fileKey)
            } finally {
                repaired.close()
            }
            DesktopDatabase(File(duplicateRoot, "library.db")).use { db ->
                val count =
                    db.rawQuery(
                            "SELECT COUNT(*) FROM crossfade_envelopes WHERE track_id='dup'",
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
        val root = Files.createTempDirectory("mlib-crossfade-malformed").toFile()
        try {
            val library = envelopeLibrary(root)
            try {
                library.reload()
            } finally {
                library.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT OR REPLACE INTO crossfade_envelopes(track_id,file_key,source_size,source_mtime,analysis_version,analyzed_at,head_silence_ms,head_attack_ms,tail_silence_ms,tail_fade_ms,body_rms_dbfs,duration_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        "bad",
                        "fk",
                        "not-a-number",
                        "bad-mtime",
                        "oops",
                        "bad-analyzed",
                        "bad-head",
                        "bad-attack",
                        "bad-tail",
                        "bad-fade",
                        "NaN",
                        "bad-duration",
                    ),
                )
                val store = CrossfadeEnvelopeStore(db)
                val record = store.get("bad")
                assertNotNull(record)
                val found = record!!
                assertEquals("bad", found.trackId)
                assertEquals("fk", found.fileKey)
                assertEquals(0L, found.sourceSize)
                assertEquals(0L, found.sourceMtime)
                assertEquals(0, found.analysisVersion)
                assertEquals(0L, found.analyzedAt)
                assertEquals(0L, found.summary.headSilenceMs)
                assertEquals(0L, found.summary.headAttackMs)
                assertEquals(0L, found.summary.tailSilenceMs)
                assertEquals(0L, found.summary.tailFadeMs)
                assertEquals(-120.0, found.summary.bodyRmsDbfs, 0.0)
                assertEquals(0L, found.summary.durationMs)
            }
        } finally {
            root.deleteRecursively()
        }
    }
}

private class EnvelopeTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "envelope-test"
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
    private val preferences = mutableMapOf<String, EnvelopeTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { EnvelopeTestPreferences() }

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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in envelope tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class EnvelopeTestPreferences : Preferences {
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

private fun envelopeLibrary(root: File): Library {
    val platform = EnvelopeTestPlatform(root)
    AppText.initialize(platform)
    return Library(platform)
}
