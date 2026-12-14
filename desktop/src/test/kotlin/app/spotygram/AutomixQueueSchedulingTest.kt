package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomixQueueSchedulingTest {
    private fun analysis(bpm: Double) =
        TrackMixAnalysis(
            bpm = bpm,
            beatPeriodMs = 60_000.0 / bpm,
            firstBeatMs = 0L,
            firstDownbeatMs = 0L,
            firstAudibleMs = 0L,
            phraseBeats = 16,
            confidence = 0.85f,
            energy = 0.5f,
            durationMs = 20_000L,
            analysisVersion = MIX_ANALYSIS_VERSION,
        )

    private fun track(id: String, file: File, key: String) =
        Track(
            id = id,
            chatId = 0,
            messageId = 0,
            fileId = 0,
            title = id,
            artist = "Artist",
            duration = 20,
            size = file.length(),
            source = "Local",
            date = 0,
            path = file.path,
            fileKey = key,
        )

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(10)
        }
    }

    private fun withQueueApp(
        analyses: Map<String, TrackMixAnalysis>,
        analyzeGate: CountDownLatch? = null,
        analyzeStarted: CountDownLatch? = null,
        block: suspend (SpotygramApp, AutomixQueuePlatform, File) -> Unit,
    ) = runBlocking {
        TestAppText.install()
        val root = Files.createTempDirectory("mlib-automix-queue").toFile()
        val platform = AutomixQueuePlatform(root, analyses, analyzeGate, analyzeStarted)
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

    @Test
    fun queueRequestsMixAnalysesAndPreparesAndBeginsTrueMix() = withQueueApp(
        mapOf("current.mp3" to analysis(120.0), "next.mp3" to analysis(120.0))
    ) { app, platform, root ->
        val currentFile = File(root, "current.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val nextFile = File(root, "next.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val current = track("current", currentFile, "current-key")
        val next = track("next", nextFile, "next-key")
        app.library.state.value = LibraryState(tracks = listOf(current, next))
        app.changeAutomixEnabled(true)
        app.changeCrossfadeSeconds(4)
        val player = TrueMixTestPlayer().apply { durationMs = 20_000L }
        val queue = PlaybackQueue(app, player)
        try {
            delay(150)
            queue.start(
                listOf(current, next),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            awaitCondition {
                app.cachedMixAnalysis(current.id) != null &&
                    app.cachedMixAnalysis(next.id) != null
            }
            assertEquals(2, platform.analyzedFiles.size)

            // At 120 BPM with a 4 s fade the plan starts at 16 s in a 20 s track.
            player.setPosition(16_000L)
            player.notifyPlaying(true)
            awaitCondition { player.beginTrueMixCalls.get() > 0 }
            assertTrue(platform.logs.any { it.contains("true mix schedule") })
            assertEquals(1, player.prepareTrueMixCalls.get())
            assertEquals(1, player.beginTrueMixCalls.get())
            assertEquals(0, player.beginCrossfadeCalls.get())
            val plan = player.begunPlan.get()
            assertNotNull(plan)
            assertEquals(16_000L, plan!!.outgoingStartMs)
            assertEquals(4_000L, plan.fadeDurationMs)
            assertTrue(platform.logs.any { it.contains("begin true mix") })
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun queuePromotesEarlyMixAnalysisBeforeAdaptiveFadeStarts() {
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        withQueueApp(
            mapOf("current.mp3" to analysis(120.0), "next.mp3" to analysis(120.0)),
            analyzeGate = gate,
            analyzeStarted = started,
        ) { app, platform, root ->
            val currentFile = File(root, "current.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val nextFile = File(root, "next.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val current = track("current", currentFile, "current-key")
            val next = track("next", nextFile, "next-key")
            app.library.state.value = LibraryState(tracks = listOf(current, next))
            app.changeAutomixEnabled(true)
            app.changeCrossfadeSeconds(4)
            val player = TrueMixTestPlayer().apply { durationMs = 20_000L }
            val queue = PlaybackQueue(app, player)
            try {
                delay(150)
                queue.start(
                    listOf(current, next),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                )
                assertTrue(started.await(5, TimeUnit.SECONDS))
                // Adaptive fade would start at 16 s (4 s configured fade), matching the true
                // mix plan start, so the analysis must be promoted well before that point.
                player.setPosition(9_000L)
                player.notifyPlaying(true)
                awaitCondition {
                    platform.logs.any {
                        it.contains("adaptive crossfade") &&
                            it.contains("automixFallback=analysis_missing")
                    }
                }
                assertEquals(0, player.prepareTrueMixCalls.get())
                assertEquals(0, player.beginCrossfadeCalls.get())

                gate.countDown()
                awaitCondition(timeoutMs = 4_000L) { player.prepareTrueMixCalls.get() > 0 }
                assertEquals(0, player.beginCrossfadeCalls.get())
                assertTrue(player.currentPosition < 16_000L)
                val prepared = player.preparedPlan.get()
                assertNotNull(prepared)
                assertEquals(16_000L, prepared!!.outgoingStartMs)
                assertEquals(4_000L, prepared.fadeDurationMs)
                assertTrue(platform.logs.any { it.contains("true mix schedule") })
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    @Test
    fun queueFallsBackToAdaptiveCrossfadeWhenMixPlanIsRejected() = withQueueApp(
        mapOf("current.mp3" to analysis(120.0), "next.mp3" to analysis(170.0))
    ) { app, platform, root ->
        val currentFile = File(root, "current.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val nextFile = File(root, "next.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val current = track("current", currentFile, "current-key")
        val next = track("next", nextFile, "next-key")
        app.library.state.value = LibraryState(tracks = listOf(current, next))
        app.changeAutomixEnabled(true)
        app.changeCrossfadeSeconds(4)
        val player = TrueMixTestPlayer().apply { durationMs = 20_000L }
        val queue = PlaybackQueue(app, player)
        try {
            delay(150)
            queue.start(
                listOf(current, next),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            awaitCondition {
                app.cachedMixAnalysis(current.id) != null &&
                    app.cachedMixAnalysis(next.id) != null
            }
            player.setPosition(16_000L)
            player.notifyPlaying(true)
            awaitCondition { player.beginCrossfadeCalls.get() > 0 }
            assertEquals(0, player.prepareTrueMixCalls.get())
            assertEquals(0, player.beginTrueMixCalls.get())
            assertEquals(1, player.beginCrossfadeCalls.get())
            assertTrue(player.lastCrossfadeFadeMs.get() > 0L)
            assertTrue(
                platform.logs.any {
                    it.contains("adaptive crossfade") && it.contains("automixFallback=plan_rejected")
                }
            )
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun changingAutomixSettingCancelsPreparedTrueMixAndReschedulesAdaptive() = withQueueApp(
        mapOf("current.mp3" to analysis(120.0), "next.mp3" to analysis(120.0))
    ) { app, platform, root ->
        val currentFile = File(root, "current.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val nextFile = File(root, "next.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val current = track("current", currentFile, "current-key")
        val next = track("next", nextFile, "next-key")
        app.library.state.value = LibraryState(tracks = listOf(current, next))
        app.changeAutomixEnabled(true)
        app.changeCrossfadeSeconds(4)
        val player = TrueMixTestPlayer().apply { durationMs = 20_000L }
        val queue = PlaybackQueue(app, player)
        try {
            delay(150)
            queue.start(
                listOf(current, next),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            awaitCondition {
                app.cachedMixAnalysis(current.id) != null &&
                    app.cachedMixAnalysis(next.id) != null
            }
            // 500 ms before the 16 s beat-plan start.
            player.setPosition(15_500L)
            player.notifyPlaying(true)
            awaitCondition { player.prepareTrueMixCalls.get() > 0 }
            assertEquals(0, player.beginTrueMixCalls.get())

            app.changeAutomixEnabled(false)
            awaitCondition { player.cancelCrossfadeCalls.get() > 0 }
            // The adaptive transition is rescheduled while playing and starts once the
            // 4 s configured fade window arrives (position advances in real time).
            awaitCondition(timeoutMs = 3_000L) { player.beginCrossfadeCalls.get() > 0 }
            assertEquals(0, player.beginTrueMixCalls.get())
            assertTrue(player.lastCrossfadeFadeMs.get() > 0L)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun queueEditCancelsPreparedTrueMix() = withQueueApp(
        mapOf("current.mp3" to analysis(120.0), "next.mp3" to analysis(120.0))
    ) { app, _platform, root ->
        val currentFile = File(root, "current.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val nextFile = File(root, "next.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val current = track("current", currentFile, "current-key")
        val next = track("next", nextFile, "next-key")
        app.library.state.value = LibraryState(tracks = listOf(current, next))
        app.changeAutomixEnabled(true)
        app.changeCrossfadeSeconds(4)
        val player = TrueMixTestPlayer().apply { durationMs = 20_000L }
        val queue = PlaybackQueue(app, player)
        try {
            delay(150)
            queue.start(
                listOf(current, next),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            awaitCondition {
                app.cachedMixAnalysis(current.id) != null &&
                    app.cachedMixAnalysis(next.id) != null
            }
            player.setPosition(15_500L)
            player.notifyPlaying(true)
            awaitCondition { player.prepareTrueMixCalls.get() > 0 }
            assertTrue(player.preparedPlan.get() != null)

            queue.removeTrack(next.id)
            awaitCondition { player.cancelCrossfadeCalls.get() > 0 }
            // The engine cleanup clears the prepared plan; no true mix may begin.
            assertTrue(player.preparedPlan.get() == null)
            assertEquals(0, player.beginTrueMixCalls.get())
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }
}

private class TrueMixTestPlayer : Player {
    private val listeners = CopyOnWriteArrayList<Player.Listener>()
    private val items = CopyOnWriteArrayList<MediaItem>()
    @Volatile private var index = 0
    @Volatile private var playing = false
    @Volatile private var ready = false
    @Volatile private var whenReady = false
    @Volatile private var state = Player.STATE_IDLE
    @Volatile private var basePosition = 0L
    @Volatile private var baseTimeNs = System.nanoTime()
    @Volatile var durationMs = 20_000L
    @Volatile private var playbackParams = PlaybackParameters()
    @Volatile override var repeatMode = Player.REPEAT_MODE_OFF
    @Volatile override var volume = 1f
    @Volatile var advancePosition = true
    val prepareTrueMixCalls = AtomicInteger()
    val beginTrueMixCalls = AtomicInteger()
    val beginCrossfadeCalls = AtomicInteger()
    val cancelCrossfadeCalls = AtomicInteger()
    val preparedPlan = AtomicReference<MixTransitionPlan?>(null)
    val begunPlan = AtomicReference<MixTransitionPlan?>(null)
    val lastCrossfadeFadeMs = AtomicLong(0L)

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
        get() {
            val base = basePosition
            if (!advancePosition || !isPlaying) return base
            val elapsed = ((System.nanoTime() - baseTimeNs) / 1_000_000L).coerceAtLeast(0L)
            return (base + elapsed).coerceAtMost(durationMs)
        }
    override val duration: Long
        get() = durationMs
    override val playbackState: Int
        get() = state
    override val playbackParameters: PlaybackParameters
        get() = playbackParams
    override val supportsTrueCrossfade: Boolean
        get() = true

    fun setPosition(position: Long) {
        basePosition = position
        baseTimeNs = System.nanoTime()
    }

    override fun prepare() {
        ready = true
        if (state == Player.STATE_IDLE) state = Player.STATE_READY
    }

    override fun play() {
        ready = true
        playing = true
        whenReady = true
        state = Player.STATE_READY
        baseTimeNs = System.nanoTime()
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

    override fun seekTo(position: Long) = setPosition(position)
    override fun seekToDefaultPosition() = setPosition(0L)
    override fun seekToPreviousMediaItem() = Unit
    override fun seekToNextMediaItem() = Unit
    override fun setPlaybackSpeed(speed: Float) {
        playbackParams = PlaybackParameters(speed)
    }
    override fun isCommandAvailable(command: Int) = false

    override fun prepareTrueMix(plan: MixTransitionPlan): Boolean {
        prepareTrueMixCalls.incrementAndGet()
        if (preparedPlan.get() != null) return false
        preparedPlan.set(plan)
        return true
    }

    override fun beginTrueMix(plan: MixTransitionPlan): Boolean {
        beginTrueMixCalls.incrementAndGet()
        if (preparedPlan.get() != plan) return false
        begunPlan.set(plan)
        preparedPlan.set(null)
        return true
    }

    override fun beginCrossfade(fadeMs: Long): Boolean {
        beginCrossfadeCalls.incrementAndGet()
        lastCrossfadeFadeMs.set(fadeMs)
        preparedPlan.set(null)
        return true
    }

    override fun cancelCrossfade() {
        cancelCrossfadeCalls.incrementAndGet()
        preparedPlan.set(null)
    }

    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) {
        this.items.clear()
        this.items.addAll(items)
        this.index = index.coerceIn(0, (this.items.size - 1).coerceAtLeast(0))
        setPosition(position)
    }

    override fun clearMediaItems() {
        items.clear()
        index = 0
    }

    override fun removeMediaItems(from: Int, to: Int) {
        if (from !in 0..items.size || to < from || to > items.size) return
        val updated = items.toMutableList()
        updated.subList(from, to).clear()
        items.clear()
        items.addAll(updated)
        index = if (items.isEmpty()) 0 else index.coerceIn(0, items.lastIndex)
    }

    override fun addMediaItem(index: Int, item: MediaItem) {
        val updated = items.toMutableList()
        updated.add(index.coerceIn(0, updated.size), item)
        items.clear()
        items.addAll(updated)
    }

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
}

private class AutomixQueuePlatform(
    override val filesDir: File,
    private val analyses: Map<String, TrackMixAnalysis>,
    private val analyzeGate: CountDownLatch? = null,
    private val analyzeStarted: CountDownLatch? = null,
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "automix-queue-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    val analyzedFiles = CopyOnWriteArrayList<String>()
    val logs = CopyOnWriteArrayList<String>()
    override val tdlib =
        object : TdClient {
            override fun createClientId() = 1
            override fun send(client: Int, request: String) = Unit
            override fun receive(timeout: Double): String? = null
            override fun execute(request: String): String? = null
        }
    private val preferences = mutableMapOf<String, AutomixQueuePreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { AutomixQueuePreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()
    override val supportsMixAnalysis: Boolean
        get() = true
    override fun analyzeMixAnalysis(file: File): TrackMixAnalysis? {
        analyzedFiles.add(file.name)
        analyzeStarted?.countDown()
        analyzeGate?.await(5, TimeUnit.SECONDS)
        return analyses[file.name]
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

private class AutomixQueuePreferences : Preferences {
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
