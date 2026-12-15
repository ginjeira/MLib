package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueuePrefetchTest {
    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(10)
        }
    }

    private fun track(id: String, file: File? = null, available: Boolean = true) =
        Track(
            id = id,
            chatId = 0,
            messageId = id.hashCode().toLong(),
            fileId = 0,
            title = "Song $id",
            artist = "Artist $id",
            duration = 180,
            size = file?.length() ?: 1,
            source = "Local",
            date = 0,
            path = file?.path.orEmpty(),
            available = available,
            fileKey = "key-$id",
        )

    private fun withPrefetchApp(
        loudness: Boolean = true,
        envelope: Boolean = false,
        mix: Boolean = false,
        loudnessEnvelope: Boolean = false,
        block: suspend (SpotygramApp, PrefetchPlatform, File) -> Unit,
    ) = runBlocking {
        TestAppText.install()
        val root = Files.createTempDirectory("mlib-prefetch").toFile()
        val platform = PrefetchPlatform(root, loudness, envelope, mix, loudnessEnvelope)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        app.telegram = Telegram(platform, app.scope) {}
        try {
            block(app, platform, root)
        } finally {
            app.library.close()
            app.scope.cancel()
            root.deleteRecursively()
        }
    }

    private fun files(root: File, ids: List<String>): List<Track> =
        ids.map { id -> track(id, File(root, "$id.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }) }

    @Test
    fun prefetchRequestsCurrentAndNextFiveLoudnessAndUpdatesAfterSkip() {
        withPrefetchApp(loudness = true, envelope = false, mix = false) { app, platform, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            val tracks = files(root, (0..7).map { "t$it" })
            app.library.state.value = LibraryState(tracks = tracks)
            val player = PrefetchPlayer()
            val queue = PlaybackQueue(app, player)
            try {
                delay(100)
                queue.start(
                    tracks,
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                )
                val first = (0..5).map { "t$it.mp3" }.toSet()
                awaitCondition { platform.loudnessFiles.containsAll(first) }
                delay(150)
                assertEquals(first, platform.loudnessFiles.toSet())

                assertTrue(player.autoAdvance())
                awaitCondition { platform.loudnessFiles.contains("t6.mp3") }
                delay(150)
                val afterSkip = platform.loudnessFiles.toSet()
                assertEquals((0..6).map { "t$it.mp3" }.toSet(), afterSkip)
                assertFalse("t7.mp3" in afterSkip)

                val count = platform.loudnessCalls.get()
                player.notifyPlaying(true)
                queue.onGainDataChanged()
                player.notifyPlaying(true)
                delay(150)
                assertEquals(count, platform.loudnessCalls.get())
                assertTrue(platform.envelopeFiles.isEmpty())
                assertTrue(platform.mixFiles.isEmpty())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    @Test
    fun prefetchRequestsCrossfadeEnvelopeNextTwoOnlyWhenEffectiveFadeIsActive() {
        withPrefetchApp(loudness = true, envelope = true, mix = false) { app, platform, root ->
            app.changeLoudnessMode(LoudnessMode.REPLAYGAIN)
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            val tracks = files(root, (0..6).map { "t$it" })
            app.library.state.value = LibraryState(tracks = tracks)
            app.changeCrossfadeSeconds(0)
            val player = PrefetchPlayer()
            val queue = PlaybackQueue(app, player)
            try {
                delay(100)
                queue.start(
                    tracks,
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                )
                delay(200)
                assertTrue(platform.envelopeFiles.isEmpty())

                app.changeCrossfadeSeconds(4)
                awaitCondition { platform.envelopeFiles.containsAll(listOf("t1.mp3", "t2.mp3")) }
                delay(150)
                assertEquals(setOf("t1.mp3", "t2.mp3"), platform.envelopeFiles.toSet())
                assertFalse("t3.mp3" in platform.envelopeFiles)
                assertTrue(platform.mixFiles.isEmpty())
                assertTrue(platform.loudnessFiles.isEmpty())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    @Test
    fun prefetchRequestsMixAnalysisCurrentAndNextThreeOnlyWhenMixActive() {
        withPrefetchApp(loudness = false, envelope = false, mix = true) { app, platform, root ->
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            val tracks = files(root, (0..6).map { "t$it" })
            val playlist = Playlist(id = 1L, name = "Mix", tracks = emptyList(), mixEnabled = false)
            app.library.state.value = LibraryState(tracks = tracks, playlists = listOf(playlist))
            val player = PrefetchPlayer()
            val queue = PlaybackQueue(app, player)
            try {
                delay(100)
                queue.start(
                    tracks,
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                delay(200)
                assertTrue(platform.mixFiles.isEmpty())

                app.library.state.value =
                    app.library.state.value.copy(
                        playlists = listOf(playlist.copy(mixEnabled = true))
                    )
                val expected = (0..3).map { "t$it.mp3" }.toSet()
                awaitCondition { platform.mixFiles.containsAll(expected) }
                delay(150)
                assertEquals(expected, platform.mixFiles.toSet())
                assertFalse("t4.mp3" in platform.mixFiles)
                assertTrue(platform.envelopeFiles.isEmpty())
                assertTrue(platform.loudnessFiles.isEmpty())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    @Test
    fun prefetchWarmsAppendedMoodTracksAndSkipsUnplayableAndExternalRequests() {
        withPrefetchApp(loudness = true, envelope = false, mix = false) { app, platform, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
            val seed = track("seed", File(root, "seed.mp3").apply { writeBytes(byteArrayOf(1)) })
            val candidates = files(root, (1..7).map { "m$it" })
            app.library.state.value = LibraryState(tracks = candidates + seed)
            val player = PrefetchPlayer()
            val queue = PlaybackQueue(app, player)
            try {
                delay(100)
                queue.start(
                    listOf(seed),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                )
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount == 7
                }
                val expectedAfterAppend =
                    (setOf("seed.mp3") + (1..5).map { "m$it.mp3" }).toSet()
                awaitCondition { platform.loudnessFiles.containsAll(expectedAfterAppend) }
                delay(150)
                assertEquals(expectedAfterAppend, platform.loudnessFiles.toSet())
                assertFalse("m6.mp3" in platform.loudnessFiles)
                assertFalse("m7.mp3" in platform.loudnessFiles)

                // External mode clears the prefetch key and suppresses all new requests.
                val externalFile = File(root, "external.mp3").apply { writeBytes(byteArrayOf(2)) }
                val externalTrack = track("external", externalFile)
                app.library.state.value =
                    app.library.state.value.copy(tracks = app.library.state.value.tracks + externalTrack)
                player.externalMode = true
                val before = platform.loudnessCalls.get()
                queue.onGainDataChanged()
                queue.addNext(externalTrack)
                delay(150)
                assertEquals(before, platform.loudnessCalls.get())
                assertFalse("external.mp3" in platform.loudnessFiles)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    @Test
    fun prefetchMeasuredUsesEnvelopeDecodeForCachedReadyTracksWithoutEnvelope() {
        withPrefetchApp(
            loudness = true,
            envelope = true,
            mix = false,
            loudnessEnvelope = true,
        ) { app, platform, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            app.changeCrossfadeSeconds(4)
            val tracks = files(root, (0..6).map { "t$it" })
            app.library.state.value = LibraryState(tracks = tracks)
            for (track in tracks) {
                val file = File(track.path)
                app.library.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:${track.fileKey}",
                        fileKey = track.fileKey,
                        sourceSize = file.length(),
                        sourceMtime = file.lastModified(),
                        lufs = -18.0,
                        truePeakDbtp = -1.5,
                        status = LoudnessStatus.READY,
                        analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                    ),
                )
            }
            val player = PrefetchPlayer()
            val queue = PlaybackQueue(app, player)
            try {
                delay(100)
                queue.start(
                    tracks,
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                )
                awaitCondition {
                    platform.envelopeFiles.containsAll(listOf("t1.mp3", "t2.mp3"))
                }
                delay(150)
                assertEquals(setOf("t1.mp3", "t2.mp3"), platform.envelopeFiles.toSet())
                assertEquals(setOf("t1.mp3", "t2.mp3"), platform.loudnessFiles.toSet())
                assertEquals(2, platform.loudnessCalls.get())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    private fun assertSwitchToMeasuredTriggersPrefetch(initialMode: LoudnessMode) {
        withPrefetchApp(loudness = true, envelope = false, mix = false) { app, platform, root ->
            app.changeLoudnessMode(initialMode)
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            app.changeCrossfadeSeconds(0)
            val tracks = files(root, (0..7).map { "t$it" })
            app.library.state.value = LibraryState(tracks = tracks)
            val player = PrefetchPlayer()
            val queue = PlaybackQueue(app, player)
            try {
                delay(100)
                queue.start(
                    tracks,
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                )
                delay(150)
                assertTrue(platform.loudnessFiles.isEmpty())
                app.changeLoudnessMode(LoudnessMode.MEASURED)
                val expected = (0..5).map { "t$it.mp3" }.toSet()
                awaitCondition { platform.loudnessFiles.containsAll(expected) }
                delay(150)
                assertEquals(expected, platform.loudnessFiles.toSet())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    @Test
    fun switchingOffToMeasuredMidTrackPrefetchesCurrentAndUpcomingLoudness() {
        assertSwitchToMeasuredTriggersPrefetch(LoudnessMode.OFF)
    }

    @Test
    fun switchingReplayGainToMeasuredMidTrackPrefetchesCurrentAndUpcomingLoudness() {
        assertSwitchToMeasuredTriggersPrefetch(LoudnessMode.REPLAYGAIN)
    }

    @Test
    fun prefetchSkipsCrossfadeAndMixUnderRepeatOneButKeepsLoudness() {
        withPrefetchApp(loudness = true, envelope = true, mix = true) { app, platform, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            app.changeCrossfadeSeconds(4)
            val tracks = files(root, (0..6).map { "t$it" })
            val playlist = Playlist(id = 1L, name = "Mix", tracks = emptyList(), mixEnabled = true)
            app.library.state.value =
                LibraryState(tracks = tracks, playlists = listOf(playlist))
            // Cached READY without envelope: an envelope request would force reanalysis.
            for (name in listOf("t1", "t2")) {
                val track = tracks.first { it.id == name }
                val file = File(track.path)
                app.library.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:${track.fileKey}",
                        fileKey = track.fileKey,
                        sourceSize = file.length(),
                        sourceMtime = file.lastModified(),
                        lufs = -18.0,
                        truePeakDbtp = -1.5,
                        status = LoudnessStatus.READY,
                        analysisVersion = LOUDNESS_ANALYSIS_VERSION,
                    ),
                )
            }
            val player = PrefetchPlayer()
            val queue = PlaybackQueue(app, player)
            try {
                delay(100)
                queue.start(
                    tracks,
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_ONE,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                val expectedLoudness = setOf("t0.mp3", "t3.mp3", "t4.mp3", "t5.mp3")
                awaitCondition { platform.loudnessFiles.containsAll(expectedLoudness) }
                delay(200)
                assertEquals(expectedLoudness, platform.loudnessFiles.toSet())
                assertTrue(platform.envelopeFiles.isEmpty())
                assertTrue(platform.mixFiles.isEmpty())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    @Test
    fun prefetchSkipsUnplayableRadioAndPodcastPathEntries() {
        withPrefetchApp(loudness = true, envelope = false, mix = false) { app, platform, root ->
            app.changeLoudnessMode(LoudnessMode.MEASURED)
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            val playable = files(root, listOf("t0", "t2", "t3"))
            val radio = track("radio:r1", available = false)
            val podcast = track("podcast:episode:p1", available = false)
            val ordered = listOf(playable[0], radio, podcast) + playable.drop(1)
            app.library.state.value = LibraryState(tracks = ordered)
            val player = PrefetchPlayer()
            val queue = PlaybackQueue(app, player)
            try {
                delay(100)
                queue.start(
                    ordered,
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                )
                awaitCondition {
                    platform.loudnessFiles.containsAll(listOf("t0.mp3", "t2.mp3", "t3.mp3"))
                }
                delay(150)
                assertEquals(setOf("t0.mp3", "t2.mp3", "t3.mp3"), platform.loudnessFiles.toSet())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }
}

private class PrefetchPlayer : Player {
    private val listeners = CopyOnWriteArrayList<Player.Listener>()
    private val items = mutableListOf<MediaItem>()
    private var index = 0
    private var playing = false
    private var ready = false
    private var whenReady = false
    private var position = 0L
    private var state = Player.STATE_IDLE
    var externalMode = false
    override val isPlaying: Boolean
        get() = playing && ready
    override val playWhenReady: Boolean
        get() = whenReady && ready
    override val currentMediaItem: MediaItem?
        get() = items.getOrNull(index)
    override val currentMediaItemIndex: Int
        get() = index
    override val mediaItemCount: Int
        get() = items.size
    override val currentPosition: Long
        get() = position
    override val duration: Long = 180_000L
    override val playbackState: Int
        get() = state
    override val playbackParameters = PlaybackParameters()
    override var repeatMode = Player.REPEAT_MODE_OFF
    override var volume = 1f

    override fun prepare() {
        ready = true
        if (state == Player.STATE_IDLE) state = Player.STATE_READY
    }

    override fun play() {
        ready = true
        playing = true
        whenReady = true
        state = Player.STATE_READY
    }

    override fun pause() {
        playing = false
        whenReady = false
    }

    override fun stop() {
        playing = false
        whenReady = false
        state = Player.STATE_IDLE
    }

    override fun seekTo(position: Long) {
        this.position = position
    }

    override fun seekToDefaultPosition() {
        position = 0
    }

    override fun seekToPreviousMediaItem() = Unit
    override fun seekToNextMediaItem() = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun isCommandAvailable(command: Int) = false

    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) {
        this.items.clear()
        this.items.addAll(items)
        this.index = index.coerceIn(0, (this.items.size - 1).coerceAtLeast(0))
        this.position = position
    }

    override fun clearMediaItems() {
        items.clear()
        index = 0
    }

    override fun removeMediaItems(from: Int, to: Int) {
        if (from !in 0..items.size || to < from || to > items.size) return
        val removed = to - from
        val oldIndex = index
        items.subList(from, to).clear()
        if (items.isEmpty()) {
            index = 0
            return
        }
        index =
            when {
                oldIndex < from -> oldIndex
                oldIndex < to -> from.coerceAtMost(items.lastIndex)
                else -> (oldIndex - removed).coerceAtMost(items.lastIndex)
            }
    }

    override fun addMediaItem(index: Int, item: MediaItem) {
        val at = index.coerceIn(0, items.size)
        val wasEmpty = items.isEmpty()
        items.add(at, item)
        if (wasEmpty) this.index = 0 else if (at <= this.index) this.index++
        this.index = this.index.coerceIn(0, items.lastIndex)
    }

    override fun isExternalMode(): Boolean = externalMode

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
    }

    override fun release() = Unit

    fun notifyPlaying(value: Boolean) {
        listeners.toList().forEach { it.onIsPlayingChanged(value) }
    }

    fun autoAdvance(): Boolean {
        val next = index + 1
        if (next !in items.indices) return false
        index = next
        position = 0
        state = Player.STATE_READY
        ready = true
        playing = true
        whenReady = true
        listeners.toList().forEach {
            it.onMediaItemTransition(items[index], Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
        return true
    }
}

private class PrefetchPlatform(
    override val filesDir: File,
    private val loudness: Boolean,
    private val envelope: Boolean,
    private val mix: Boolean,
    private val loudnessEnvelope: Boolean,
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "prefetch-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    val loudnessFiles = CopyOnWriteArrayList<String>()
    val envelopeFiles = CopyOnWriteArrayList<String>()
    val mixFiles = CopyOnWriteArrayList<String>()
    val loudnessCalls = AtomicInteger()
    override val tdlib =
        object : TdClient {
            override fun createClientId() = 1
            override fun send(client: Int, request: String) = Unit
            override fun receive(timeout: Double): String? = null
            override fun execute(request: String): String? = null
        }
    private val preferences = mutableMapOf<String, PrefetchPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { PrefetchPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()
    override val supportsLoudnessAnalysis: Boolean
        get() = loudness
    override fun analyzeLoudness(file: File): LoudnessAnalysis? {
        loudnessCalls.incrementAndGet()
        loudnessFiles.add(file.name)
        val summary =
            if (loudnessEnvelope && envelope) {
                envelopeFiles.add(file.name)
                TrackEnvelopeSummary(
                    headSilenceMs = 0,
                    headAttackMs = 100,
                    tailSilenceMs = 0,
                    tailFadeMs = 500,
                    bodyRmsDbfs = -18.0,
                    durationMs = 180_000,
                )
            } else {
                null
            }
        return LoudnessAnalysis(
            lufs = -18.0,
            truePeakDbtp = -1.5,
            samplePeakDbfs = -1.0,
            blockCount = 10,
            sampleRate = 44_100,
            channels = 2,
            envelope = summary,
        )
    }
    override val supportsCrossfadeEnvelopeAnalysis: Boolean
        get() = envelope
    override fun analyzeCrossfadeEnvelope(file: File): TrackEnvelopeSummary? {
        envelopeFiles.add(file.name)
        return TrackEnvelopeSummary(
            headSilenceMs = 0,
            headAttackMs = 100,
            tailSilenceMs = 0,
            tailFadeMs = 500,
            bodyRmsDbfs = -18.0,
            durationMs = 180_000,
        )
    }
    override val supportsMixAnalysis: Boolean
        get() = mix
    override fun analyzeMixAnalysis(file: File): TrackMixAnalysis? {
        mixFiles.add(file.name)
        return TrackMixAnalysis(
            bpm = 120.0,
            beatPeriodMs = 500.0,
            firstBeatMs = 0,
            firstDownbeatMs = 0,
            firstAudibleMs = 0,
            phraseBeats = 16,
            confidence = 0.85f,
            energy = 0.5f,
            durationMs = 180_000,
            analysisVersion = MIX_ANALYSIS_VERSION,
        )
    }

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase {
        val db = DesktopDatabase(File(filesDir, name))
        try {
            val old =
                db.rawQuery("PRAGMA user_version", null).use {
                    it.moveToFirst()
                    it.getInt(0)
                }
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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class PrefetchPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default
    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply {
            if (value == null) values.remove(key) else values[key] = value
        }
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
