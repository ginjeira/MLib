package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueHandoffGainTest {
    private val eps = 0.01f

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(10)
        }
    }

    private fun track(id: String, file: File) =
        Track(
            id = id,
            chatId = 0,
            messageId = id.hashCode().toLong(),
            fileId = 0,
            title = "Song $id",
            artist = "Artist $id",
            duration = 60,
            size = file.length(),
            source = "Local",
            date = 0,
            path = file.path,
            available = true,
            fileKey = "key-$id",
        )

    private fun saveMeasurement(
        app: SpotygramApp,
        track: Track,
        file: File,
        lufs: Double,
        peak: Double = -1.0,
    ) {
        val contentKey = "fk:${track.fileKey}"
        app.library.saveLoudness(
            LoudnessTrackRecord(
                contentKey = contentKey,
                fileKey = track.fileKey,
                sourceSize = file.length(),
                sourceMtime = file.lastModified(),
                lufs = lufs,
                truePeakDbtp = peak,
                status = LoudnessStatus.READY,
                analysisVersion = LOUDNESS_ANALYSIS_VERSION,
            )
        )
        app.library.loudnessStore().linkTrack(track.id, contentKey)
    }

    private fun expectedMeasuredGain(lufs: Double, peak: Double = -1.0): Float =
        measuredGainTarget(lufs, peak, LoudnessSettings(mode = LoudnessMode.MEASURED)).gainDb!!

    private fun withQueueApp(
        mixAnalysis: Boolean = false,
        loudnessOutcome: ((File) -> LoudnessAnalyzeOutcome)? = null,
        block: suspend (SpotygramApp, HandoffGainPlatform, File) -> Unit,
    ) = runBlocking {
        TestAppText.install()
        val root = Files.createTempDirectory("mlib-handoff-gain").toFile()
        val platform = HandoffGainPlatform(root, mixAnalysis, loudnessOutcome)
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

    private suspend fun startedQueue(
        app: SpotygramApp,
        tracks: List<Track>,
        player: HandoffGainPlayer,
        sourcePlaylistId: Long? = null,
    ): PlaybackQueue {
        app.changeLoudnessMode(LoudnessMode.MEASURED)
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        app.changeCrossfadeSeconds(0)
        app.library.state.value =
            LibraryState(
                tracks = tracks,
                playlists =
                    sourcePlaylistId?.let {
                        listOf(Playlist(id = it, name = "Mix", tracks = emptyList(), mixEnabled = true))
                    } ?: emptyList(),
            )
        val queue = PlaybackQueue(app, player)
        delay(100)
        queue.start(
            tracks,
            0,
            PlaybackOrder.ORDERED,
            Player.REPEAT_MODE_OFF,
            persistMode = false,
            sourcePlaylistId = sourcePlaylistId,
        )
        return queue
    }

    @Test
    fun handoffDeferredRefreshSkipsFallbackAndAppliesOnlyNewResolvedTarget() = withQueueApp { app, platform, root ->
        val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val a = track("a", aFile)
        val b = track("b", bFile)
        saveMeasurement(app, a, aFile, lufs = -15.0)
        saveMeasurement(app, b, bFile, lufs = -10.0)
        val oldTarget = expectedMeasuredGain(-10.0)
        val player = HandoffGainPlayer()
        val queue = startedQueue(app, listOf(a, b), player)
        try {
            awaitCondition { player.nextTrackGainCalls.any { it != null } }
            assertEquals(oldTarget, player.nextTrackGainCalls.last()!!, eps)
            player.trackGainCalls.clear()
            platform.logs.clear()
            app.crossfadeState.value =
                CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING, fadeMs = 2_000)

            // A measurement change during the fade is deferred, not applied to either engine.
            saveMeasurement(app, b, bFile, lufs = -6.0)
            val newTarget = expectedMeasuredGain(-6.0)
            queue.onGainDataChanged("b")
            delay(120)
            assertTrue("deferred refresh must not apply current target", player.trackGainCalls.isEmpty())

            // Even if the UI state publishes IDLE before the transition, the pending handoff
            // still owns the engines until the media transition is handled.
            val nextItem = player.fireHandoffOnly()
            app.crossfadeState.value = CrossfadeUiState.IDLE
            queue.onGainDataChanged("b")
            delay(80)
            assertTrue(player.trackGainCalls.isEmpty())
            player.completeHandoff(nextItem!!)
            awaitCondition { platform.logs.any { it.contains("apply gain handoff resolved id=b") } }
            delay(80)

            assertFalse(
                "handoff must not apply the intermediate fallback",
                player.trackGainCalls.any { it.gainDb == null || abs(it.gainDb) <= eps },
            )
            assertEquals(1, player.trackGainCalls.size)
            assertEquals(newTarget, player.trackGainCalls.single().gainDb!!, eps)
            assertTrue("handoff refresh applies directly", player.trackGainCalls.single().immediate)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun handoffSkipsRampWhenResolvedTargetMatchesInstalledIncomingGain() = withQueueApp { app, platform, root ->
        val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1, 2)) }
        val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(3, 4)) }
        val a = track("a", aFile)
        val b = track("b", bFile)
        saveMeasurement(app, a, aFile, lufs = -15.0)
        saveMeasurement(app, b, bFile, lufs = -10.0)
        val target = expectedMeasuredGain(-10.0)
        val player = HandoffGainPlayer()
        val queue = startedQueue(app, listOf(a, b), player)
        try {
            awaitCondition { player.nextTrackGainCalls.any { it != null } }
            player.trackGainCalls.clear()
            platform.logs.clear()
            app.crossfadeState.value =
                CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING, fadeMs = 1_000)
            queue.onGainDataChanged("b")
            delay(80)
            assertTrue(player.trackGainCalls.isEmpty())

            player.handoffToNext()
            awaitCondition {
                platform.logs.any {
                    it.contains("apply gain handoff resolved id=b") ||
                        it.contains("current gain unchanged id=b")
                }
            }
            delay(80)
            assertTrue(
                "equal installed target must not call setTrackGain",
                player.trackGainCalls.isEmpty(),
            )
            assertEquals(target, player.nextTrackGainCalls.last()!!, eps)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun handoffPendingTargetKeepsInstalledGainWithoutFallback() = withQueueApp { app, platform, root ->
        val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) }
        val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) }
        val a = track("a", aFile)
        val b = track("b", bFile)
        saveMeasurement(app, a, aFile, lufs = -15.0)
        val player = HandoffGainPlayer()
        val queue = startedQueue(app, listOf(a, b), player)
        try {
            awaitCondition { player.nextTrackGainCalls.any { it != null } }
            player.trackGainCalls.clear()
            platform.logs.clear()
            app.crossfadeState.value =
                CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING, fadeMs = 1_000)
            queue.onGainDataChanged("b")
            delay(80)
            player.handoffToNext()
            awaitCondition { platform.logs.any { it.contains("apply gain handoff pending id=b") } }
            delay(80)
            assertTrue(
                "pending handoff must keep the installed gain and never apply fallback",
                player.trackGainCalls.isEmpty(),
            )
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun unrelatedGainDataNotificationDoesNotTouchCurrentOrPreloadedGain() = withQueueApp { app, _, root ->
        val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) }
        val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) }
        val cFile = File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) }
        val a = track("a", aFile)
        val b = track("b", bFile)
        val c = track("c", cFile)
        saveMeasurement(app, a, aFile, lufs = -15.0)
        saveMeasurement(app, b, bFile, lufs = -10.0)
        saveMeasurement(app, c, cFile, lufs = -8.0)
        val player = HandoffGainPlayer()
        val queue = startedQueue(app, listOf(a, b, c), player)
        try {
            awaitCondition { player.nextTrackGainCalls.any { it != null } }
            delay(120)
            player.trackGainCalls.clear()
            player.nextTrackGainCalls.clear()
            val enabledCalls = player.gainEnabledCalls.size

            queue.onGainDataChanged("c")
            delay(150)

            assertTrue("unrelated current gain must not be re-applied", player.trackGainCalls.isEmpty())
            assertTrue("unrelated next gain must not be reloaded", player.nextTrackGainCalls.isEmpty())
            assertEquals(enabledCalls, player.gainEnabledCalls.size)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun normalAdvanceAppliesCachedTargetImmediatelyAtBoundary() = withQueueApp { app, _, root ->
        val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) }
        val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) }
        val a = track("a", aFile)
        val b = track("b", bFile)
        saveMeasurement(app, a, aFile, lufs = -15.0)
        saveMeasurement(app, b, bFile, lufs = -10.0)
        val target = expectedMeasuredGain(-10.0)
        val player = HandoffGainPlayer()
        val queue = startedQueue(app, listOf(a, b), player)
        try {
            awaitCondition { player.nextTrackGainCalls.any { it != null } }
            player.trackGainCalls.clear()
            assertTrue(player.autoAdvance())
            awaitCondition { player.trackGainCalls.isNotEmpty() }
            delay(80)
            assertEquals(1, player.trackGainCalls.size)
            assertEquals(target, player.trackGainCalls.single().gainDb!!, eps)
            assertTrue(
                "first automatic transition must not ramp from the outgoing target",
                player.trackGainCalls.single().immediate,
            )
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun unsupportedLoudnessCompletionNotifiesPlaybackGainRefresh() = withQueueApp(
        loudnessOutcome = { LoudnessAnalyzeOutcome.Unsupported("audio/made-up") },
    ) { app, platform, root ->
        val file = File(root, "unsupported.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val item = track("unsupported", file).copy(fileId = 7, size = file.length())
        app.telegram.files[7] =
            FileState(
                id = 7,
                path = file.path,
                size = file.length(),
                downloaded = file.length(),
                offset = 0,
                prefix = 0,
                complete = true,
                active = false,
            )
        val player = HandoffGainPlayer()
        val queue = startedQueue(app, listOf(item), player)
        try {
            awaitCondition {
                app.library.loudnessStore().track("fk:key-unsupported")?.status ==
                    LoudnessStatus.UNSUPPORTED
            }
            // The terminal UNSUPPORTED completion must trigger a playback gain refresh even
            // though the fallback gain value itself stays the same.
            awaitCondition { platform.logs.any { it.contains("reapply gain id=unsupported") } }
            assertFalse(app.ensureTrackLoudness(item.id))
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun gainDataChangeDuringPreparedTrueMixRefreshesNextGainWithoutTouchingCurrent() = withQueueApp(mixAnalysis = true) { app, platform, root ->
        val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) }
        val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) }
        val a = track("a", aFile)
        val b = track("b", bFile)
        saveMeasurement(app, a, aFile, lufs = -15.0)
        saveMeasurement(app, b, bFile, lufs = -10.0)
        val player = HandoffGainPlayer().apply {
            supportsTrueCrossfade = true
            durationMs = 60_000L
        }
        app.changeLoudnessMode(LoudnessMode.MEASURED)
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        app.changeCrossfadeSeconds(4)
        app.library.state.value =
            LibraryState(
                tracks = listOf(a, b),
                playlists = listOf(Playlist(id = 1L, name = "Mix", tracks = emptyList(), mixEnabled = true)),
            )
        val queue = PlaybackQueue(app, player)
        try {
            delay(100)
            queue.start(
                listOf(a, b),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
                sourcePlaylistId = 1L,
            )
            awaitCondition {
                app.cachedMixAnalysis("a") != null && app.cachedMixAnalysis("b") != null
            }
            awaitCondition { player.nextTrackGainCalls.any { it != null } }
            player.notifyPlaying(true)
            awaitCondition { player.prepareTrueMixCalls.get() > 0 }
            delay(120)
            player.trackGainCalls.clear()
            player.nextTrackGainCalls.clear()
            platform.logs.clear()

            // A prepared true mix still needs the next target gain. A new measurement must
            // refresh the next gain (cue readiness / quick mix) without touching the audible
            // current target or cancelling the prepared plan.
            saveMeasurement(app, b, bFile, lufs = -6.0)
            val newTarget = expectedMeasuredGain(-6.0)
            queue.onGainDataChanged("b")
            awaitCondition {
                player.nextTrackGainCalls.any { it != null && abs(it - newTarget) <= eps }
            }
            delay(80)

            assertTrue(
                "prepared mix refresh must not re-apply the current target",
                player.trackGainCalls.isEmpty(),
            )
            assertEquals(newTarget, player.nextTrackGainCalls.last()!!, eps)
            val clearIndex = player.nextTrackGainCalls.indexOf(null)
            val resolvedIndex =
                player.nextTrackGainCalls.indexOfFirst { it != null && abs(it - newTarget) <= eps }
            assertTrue(
                "prepared true mix must clear the stale next target before the new resolution: " +
                    player.nextTrackGainCalls,
                clearIndex >= 0 && clearIndex < resolvedIndex,
            )
            assertTrue(platform.logs.any { it.contains("next gain preload start id=b") })
            assertTrue(platform.logs.any { it.contains("next gain ready id=b") })
            assertTrue(
                platform.logs.none { it.contains("refresh deferred (transition busy)") }
            )
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }
}

private data class HandoffGainCall(val gainDb: Float?, val immediate: Boolean)

private class HandoffGainPlayer : Player, ImmediateGainPlayer {
    private val listeners = CopyOnWriteArrayList<Player.Listener>()
    private val items = mutableListOf<MediaItem>()
    private var index = 0
    private var playing = false
    private var ready = false
    private var whenReady = false
    private var position = 0L
    private var state = Player.STATE_IDLE
    @Volatile var durationMs = 60_000L
    @Volatile override var supportsTrueCrossfade = false
    val trackGainCalls = CopyOnWriteArrayList<HandoffGainCall>()
    val nextTrackGainCalls = CopyOnWriteArrayList<Float?>()
    val gainEnabledCalls = CopyOnWriteArrayList<Boolean>()
    val prepareTrueMixCalls = java.util.concurrent.atomic.AtomicInteger()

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
    override val duration: Long
        get() = durationMs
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
        position = 0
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

    override fun setGainEnabled(enabled: Boolean) {
        gainEnabledCalls.add(enabled)
    }

    override fun setTrackGain(gainDb: Float?) {
        trackGainCalls.add(HandoffGainCall(gainDb, immediate = false))
    }

    override fun setTrackGainImmediate(gainDb: Float?) {
        trackGainCalls.add(HandoffGainCall(gainDb, immediate = true))
    }

    override fun setNextTrackGain(gainDb: Float?) {
        nextTrackGainCalls.add(gainDb)
    }

    @Volatile private var preparedMixPlan: MixTransitionPlan? = null

    override fun prepareTrueMix(plan: MixTransitionPlan): Boolean {
        prepareTrueMixCalls.incrementAndGet()
        preparedMixPlan = plan
        return true
    }

    override fun hasPreparedMix(plan: MixTransitionPlan?): Boolean {
        val prepared = preparedMixPlan ?: return false
        return plan == null || prepared == plan
    }

    override fun cancelCrossfade() {
        preparedMixPlan = null
    }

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

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
    }

    override fun release() = Unit

    fun notifyPlaying(value: Boolean) {
        playing = value
        whenReady = value
        if (value) {
            ready = true
            state = Player.STATE_READY
        }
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

    fun fireHandoffOnly(): MediaItem? {
        val item = items.getOrNull(index + 1) ?: return null
        listeners.toList().forEach { it.onCrossfadeHandoff(item) }
        return item
    }

    fun completeHandoff(item: MediaItem) {
        val next = items.indexOfFirst { it.mediaId == item.mediaId }
        if (next >= 0) index = next
        position = 0
        state = Player.STATE_READY
        ready = true
        playing = true
        whenReady = true
        listeners.toList().forEach {
            it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
    }

    fun handoffToNext() {
        val item = fireHandoffOnly() ?: return
        completeHandoff(item)
    }
}

private class HandoffGainPlatform(
    override val filesDir: File,
    private val mixAnalysis: Boolean,
    private val loudnessOutcome: ((File) -> LoudnessAnalyzeOutcome)? = null,
) : Platform {
    override val supportsLoudnessAnalysis: Boolean
        get() = loudnessOutcome != null

    override fun analyzeLoudnessOutcome(file: File): LoudnessAnalyzeOutcome =
        loudnessOutcome?.invoke(file) ?: super.analyzeLoudnessOutcome(file)
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "handoff-gain-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    val logs = CopyOnWriteArrayList<String>()
    override val tdlib =
        object : TdClient {
            override fun createClientId() = 1
            override fun send(client: Int, request: String) = Unit
            override fun receive(timeout: Double): String? = null
            override fun execute(request: String): String? = null
        }
    private val preferences = mutableMapOf<String, HandoffGainPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { HandoffGainPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()
    override val supportsMixAnalysis: Boolean
        get() = mixAnalysis
    override fun analyzeMixAnalysis(file: File): TrackMixAnalysis? =
        if (mixAnalysis) {
            TrackMixAnalysis(
                bpm = 120.0,
                beatPeriodMs = 500.0,
                firstBeatMs = 0,
                firstDownbeatMs = 0,
                firstAudibleMs = 0,
                phraseBeats = 16,
                confidence = 0.9f,
                energy = 0.5f,
                durationMs = 60_000,
                analysisVersion = MIX_ANALYSIS_VERSION,
            )
        } else {
            null
        }

    override fun logCrossfade(message: String) {
        logs.add(message)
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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class HandoffGainPreferences : Preferences {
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
