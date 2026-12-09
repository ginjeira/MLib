package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackGainResolverTest {
    @Test
    fun missingTrackPathAndMissingFileAreNotReady() {
        withApp { app, root ->
            val resolver = PlaybackGainResolver(app)
            assertEquals(PlaybackGainLookup.NotReady, resolver.load("absent"))

            app.library.state.value =
                LibraryState(tracks = listOf(track("no-path", path = "")))
            assertEquals(PlaybackGainLookup.NotReady, resolver.load("no-path"))

            app.library.state.value =
                LibraryState(tracks = listOf(track("missing", File(root, "missing.mp3").path)))
            assertEquals(PlaybackGainLookup.NotReady, resolver.load("missing"))
        }
    }

    @Test
    fun readyCurrentMeasurementIsUsedWhenFileMatches() {
        withApp { app, root ->
            val file = File(root, "audio.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("one", file.path, fileKey = "key")
            app.library.state.value = LibraryState(tracks = listOf(track))
            linkRecord(app, track.id, "fk:key", file, lufs = -20.0, truePeakDbtp = -2.0)

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertEquals(1f, lookup.target.gainDb!!, 0.001f)
            assertNull(lookup.replayGain)
        }
    }

    @Test
    fun changedFileSizeOrMtimeDoesNotReuseStaleMeasurement() {
        withApp { app, root ->
            val file = File(root, "changed.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("changed", file.path, fileKey = "changed")
            app.library.state.value = LibraryState(tracks = listOf(track))
            linkRecord(app, track.id, "fk:changed", file, lufs = -20.0, truePeakDbtp = -2.0)

            val resolver = PlaybackGainResolver(app)
            val before = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.MEASURED, before.target.source)

            file.appendBytes(byteArrayOf(9, 9))

            val lookup = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.NEUTRAL, lookup.target.source)
            assertEquals(0f, lookup.target.gainDb!!, 0.001f)
            assertTrue(lookup.target.resolved)
        }
    }

    @Test
    fun missingLinkFallsBackToResolvedNeutral() {
        withApp { app, root ->
            val file = File(root, "unlinked.mp3").apply { writeBytes(byteArrayOf(1)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("unlinked", file.path)
            app.library.state.value = LibraryState(tracks = listOf(track))
            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:unlinked",
                    fileKey = "unlinked",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    lufs = -20.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.NEUTRAL, lookup.target.source)
            assertTrue(lookup.target.resolved)
        }
    }

    @Test
    fun replayGainTagsAreUsedWhenMeasurementIsMissing() {
        withApp { app, root ->
            val file =
                File(root, "tags.mp3").apply {
                    writeBytes(
                        id3v23(
                            txxx("REPLAYGAIN_TRACK_GAIN", "-7.00 dB"),
                            txxx("REPLAYGAIN_TRACK_PEAK", "0.5"),
                        )
                    )
                }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("tags", file.path)
            app.library.state.value = LibraryState(tracks = listOf(track))

            val lookup = PlaybackGainResolver(app).load(track.id) as PlaybackGainLookup.Ready
            assertEquals(GainSource.REPLAYGAIN, lookup.target.source)
            assertTrue(lookup.target.resolved)
            assertEquals(-7f, lookup.target.gainDb!!, 0.001f)
            assertEquals(-7f, lookup.replayGain!!.gainDb, 0.001f)
        }
    }

    @Test
    fun invalidateDropsTheMemoizedTarget() {
        withApp { app, root ->
            val file = File(root, "cached.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            val track = track("cached", file.path, fileKey = "cached")
            app.library.state.value = LibraryState(tracks = listOf(track))
            linkRecord(app, track.id, "fk:cached", file, lufs = -20.0, truePeakDbtp = -2.0)

            val resolver = PlaybackGainResolver(app)
            val first = resolver.load(track.id) as PlaybackGainLookup.Ready
            assertEquals(1f, first.target.gainDb!!, 0.001f)

            app.library.saveLoudness(
                LoudnessTrackRecord(
                    contentKey = "fk:cached",
                    fileKey = "cached",
                    sourceSize = file.length(),
                    sourceMtime = file.lastModified(),
                    lufs = -10.0,
                    truePeakDbtp = -2.0,
                    status = LoudnessStatus.READY,
                    analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                ),
            )
            assertEquals(1f, (resolver.load(track.id) as PlaybackGainLookup.Ready).target.gainDb!!, 0.001f)

            resolver.invalidate()
            assertEquals(-6f, (resolver.load(track.id) as PlaybackGainLookup.Ready).target.gainDb!!, 0.001f)
        }
    }

    private fun linkRecord(
        app: SpotygramApp,
        trackId: String,
        contentKey: String,
        file: File,
        lufs: Double,
        truePeakDbtp: Double,
    ) {
        app.library.saveLoudness(
            LoudnessTrackRecord(
                contentKey = contentKey,
                fileKey = contentKey.removePrefix("fk:"),
                sourceSize = file.length(),
                sourceMtime = file.lastModified(),
                lufs = lufs,
                truePeakDbtp = truePeakDbtp,
                status = LoudnessStatus.READY,
                analysisVersion = LOUDNESS_ANALYSIS_VERSION,
            ),
        )
        app.library.loudnessStore().linkTrack(trackId, contentKey)
    }

    private fun withApp(block: (SpotygramApp, File) -> Unit) {
        val root = Files.createTempDirectory("mlib-gain-resolver").toFile()
        try {
            val platform = PlaybackGainTestPlatform(root)
            AppText.initialize(platform)
            val app = SpotygramApp(platform)
            app.library = Library(platform)
            try {
                block(app, root)
            } finally {
                app.library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun track(id: String, path: String, fileKey: String = "") =
        Track(
            id = id,
            chatId = 0,
            messageId = 0,
            fileId = 0,
            title = "Track $id",
            artist = "Artist",
            duration = 180,
            size = 1,
            source = "Local",
            date = 0,
            path = path,
            fileKey = fileKey,
        )

    private fun id3v23(vararg frames: ByteArray): ByteArray {
        val body = frames.fold(ByteArray(0)) { acc, frame -> acc + frame }
        return byteArrayOf(
            'I'.code.toByte(),
            'D'.code.toByte(),
            '3'.code.toByte(),
            3,
            0,
            0,
            ((body.size shr 21) and 0x7f).toByte(),
            ((body.size shr 14) and 0x7f).toByte(),
            ((body.size shr 7) and 0x7f).toByte(),
            (body.size and 0x7f).toByte(),
        ) + body
    }

    private fun txxx(description: String, value: String): ByteArray {
        val payload =
            byteArrayOf(0) +
                description.toByteArray(Charsets.ISO_8859_1) +
                byteArrayOf(0) +
                value.toByteArray(Charsets.ISO_8859_1)
        val size = payload.size
        return byteArrayOf(
            'T'.code.toByte(),
            'X'.code.toByte(),
            'X'.code.toByte(),
            'X'.code.toByte(),
            (size shr 24).toByte(),
            (size shr 16).toByte(),
            (size shr 8).toByte(),
            size.toByte(),
            0,
            0,
        ) + payload
    }
}

private class PlaybackGainTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "gain-resolver-test"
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
    private val preferences = mutableMapOf<String, PlaybackGainTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { PlaybackGainTestPreferences() }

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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in gain tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class PlaybackGainTestPreferences : Preferences {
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
