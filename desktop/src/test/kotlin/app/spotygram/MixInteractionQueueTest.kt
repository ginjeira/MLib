package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MixInteractionQueueTest {
    private fun analysis(bpm: Double = 120.0) =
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

    private fun track(
        id: String,
        file: File,
        title: String = "Song $id",
        artist: String = "Artist $id",
        art: String = "",
        fileKey: String = "key-$id",
        available: Boolean = true,
    ) =
        Track(
            id = id,
            chatId = 0,
            messageId = id.hashCode().toLong(),
            fileId = 0,
            title = title,
            artist = artist,
            duration = 20,
            size = file.length(),
            source = "Local",
            date = 0,
            art = art,
            path = file.path,
            available = available,
            fileKey = fileKey,
        )

    private suspend fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(10)
        }
    }

    /** Flushes already-queued main-dispatcher work (used after releasing test latches). */
    private suspend fun awaitMainIdle() {
        repeat(3) { withContext(Dispatchers.Main) { yield() } }
    }

    private fun preserveWindow(queue: PlaybackQueue) {
        val method =
            PlaybackQueue::class.java.getDeclaredMethod(
                "window",
                Boolean::class.javaPrimitiveType,
                Long::class.javaObjectType,
            )
        method.isAccessible = true
        method.invoke(queue, true, null)
    }

    private fun setQueuePreparedTrueMix(queue: PlaybackQueue, value: Boolean) {
        val field = PlaybackQueue::class.java.getDeclaredField("preparedTrueMix")
        field.isAccessible = true
        field.setBoolean(queue, value)
    }

    private fun setQueueIdsAndPath(
        queue: PlaybackQueue,
        ids: List<String>,
        path: List<Int>,
    ) {
        val idsField = PlaybackQueue::class.java.getDeclaredField("ids")
        idsField.isAccessible = true
        idsField.set(queue, ids)
        val pathField = PlaybackQueue::class.java.getDeclaredField("path")
        pathField.isAccessible = true
        pathField.set(queue, path)
    }

    private fun getQueueField(queue: PlaybackQueue, name: String): Any? {
        val field = PlaybackQueue::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(queue)
    }

    private fun setQueueField(queue: PlaybackQueue, name: String, value: Any?) {
        val field = PlaybackQueue::class.java.getDeclaredField(name)
        field.isAccessible = true
        if (field.type == Boolean::class.javaPrimitiveType) {
            field.setBoolean(queue, value as Boolean)
        } else {
            field.set(queue, value)
        }
    }

    private fun invokeQueueBoolean(queue: PlaybackQueue, name: String): Boolean {
        val method = PlaybackQueue::class.java.getDeclaredMethod(name)
        method.isAccessible = true
        return method.invoke(queue) as Boolean
    }

    private fun resetStaleTransitionBookkeeping(queue: PlaybackQueue) {
        setQueuePreparedTrueMix(queue, true)
        setQueueField(queue, "interactionMixActive", true)
        setQueueField(queue, "pendingCrossfadeHandoff", true)
        setQueueField(queue, "pendingHandoffGainId", "b")
        setQueueField(queue, "pendingHandoffGainDb", -2f)
        setQueueField(queue, "queueBlendPending", true)
        setQueueField(queue, "queueBlendActive", true)
        setQueueField(queue, "queueBlendOutgoingId", "a")
        setQueueField(queue, "queueBlendIncomingId", "b")
        setQueueField(queue, "pendingQueueBlendHandoff", true)
    }

    private fun assertTransitionFlagsCleared(queue: PlaybackQueue) {
        assertFalse(invokeQueueBoolean(queue, "transitionBusy"))
        assertFalse(invokeQueueBoolean(queue, "crossfadeActive"))
        assertEquals(false, getQueueField(queue, "interactionMixActive"))
        assertEquals(false, getQueueField(queue, "pendingCrossfadeHandoff"))
        assertNull(getQueueField(queue, "pendingHandoffGainId"))
        assertNull(getQueueField(queue, "pendingHandoffGainDb"))
        assertEquals(false, getQueueField(queue, "queueBlendPending"))
        assertEquals(false, getQueueField(queue, "queueBlendActive"))
        assertNull(getQueueField(queue, "queueBlendOutgoingId"))
        assertNull(getQueueField(queue, "queueBlendIncomingId"))
        assertEquals(false, getQueueField(queue, "pendingQueueBlendHandoff"))
        assertEquals(false, getQueueField(queue, "preparedTrueMix"))
        assertNull(getQueueField(queue, "preparedTrueMixCurrentId"))
        assertNull(getQueueField(queue, "preparedTrueMixNextId"))
    }

    private fun withMixApp(
        mixAnalyses: Map<String, TrackMixAnalysis> = emptyMap(),
        desktop: Boolean = false,
        started: Boolean = false,
        block: suspend (SpotygramApp, MixPlatform, File) -> Unit,
    ) = runBlocking {
        TestAppText.install()
        val root = Files.createTempDirectory("mlib-mix-queue").toFile()
        val platform = MixPlatform(root, mixAnalyses, desktop)
        val app = SpotygramApp(platform)
        if (started) {
            app.start()
            app.awaitLibrary()
        } else {
            app.library = Library(platform)
            app.telegram = Telegram(platform, app.scope) {}
        }
        try {
            block(app, platform, root)
        } finally {
            app.library.close()
            app.scope.cancel()
            root.deleteRecursively()
        }
    }

    private suspend fun startQueue(
        app: SpotygramApp,
        player: MixTestPlayer,
        tracks: List<Track>,
        index: Int = 0,
        crossfadeSeconds: Int = 4,
        sourcePlaylistId: Long? = null,
        mixOverride: Boolean = false,
        albums: List<Album> = emptyList(),
        playlists: List<Playlist> = emptyList(),
        userMixWaitMs: Long = DEFAULT_USER_MIX_READY_WAIT_MS,
        cueStallTimeoutMs: Long = DEFAULT_CUE_STALL_TIMEOUT_MS,
        configureQueue: (SpotygramApp, PlaybackQueue) -> Unit = { _, _ -> },
    ): PlaybackQueue {
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        app.changeCrossfadeSeconds(crossfadeSeconds)
        app.library.state.value =
            LibraryState(tracks = tracks, playlists = playlists, albums = albums)
        val queue = PlaybackQueue(app, player, userMixWaitMs, cueStallTimeoutMs)
        configureQueue(app, queue)
        queue.awaitRestore()
        queue.start(
            tracks,
            index,
            PlaybackOrder.ORDERED,
            Player.REPEAT_MODE_OFF,
            persistMode = false,
            sourcePlaylistId = sourcePlaylistId,
            mixOverride = mixOverride,
        )
        player.attachedQueue = queue
        return queue
    }

    private fun readyLookup(app: SpotygramApp) =
        PlaybackGainLookup.Ready(neutralGainTarget(app.loudnessSettings()), null)

    private fun gatedLookup(app: SpotygramApp, gatedId: String, gate: CountDownLatch) =
        { id: String, _: Boolean ->
            if (id == gatedId) gate.await(5, TimeUnit.SECONDS)
            readyLookup(app)
        }

    private suspend fun awaitCueReady(app: SpotygramApp) {
        awaitCondition { app.cueState.value.status == CueStatus.READY }
    }

    private fun mixPlaylist(mixEnabled: Boolean = true) =
        Playlist(id = 1L, name = "Mix", tracks = emptyList(), mixEnabled = mixEnabled)

    @Test
    fun manualMixUsesConfiguredDefaultAndTwelveSecondCapWithoutMutatingPreference() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(4, 5, 6)) })

            listOf(0 to 8_000L, 15 to 12_000L, 30 to 12_000L, 4 to 4_000L).forEach {
                (configured, expectedFade) ->
                val player = MixTestPlayer()
                val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = configured)
                try {
                    awaitCueReady(app)
                    assertTrue(queue.canMixNow())
                    assertEquals(configured, app.crossfadeSeconds.value)
                    assertTrue(queue.mixNextNow())
                    assertEquals(listOf(expectedFade), player.beginMixCrossfadeCalls.toList())
                    assertEquals(0, player.beginCrossfadeCalls.size)
                    assertEquals(
                        "manual mix must not persist the preference",
                        configured,
                        app.crossfadeSeconds.value,
                    )
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun manualMixClampsToRemainingTimeAndSpeed() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val player = MixTestPlayer()
        val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
        try {
            awaitCueReady(app)
            player.durationMs = 10_000L
            player.position = 9_000L
            assertTrue(queue.mixNextNow())
            assertEquals(listOf(1_000L), player.beginMixCrossfadeCalls.toList())
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }

        val speedPlayer = MixTestPlayer()
        val speedQueue = startQueue(app, speedPlayer, listOf(a, b), crossfadeSeconds = 8)
        try {
            awaitCueReady(app)
            speedPlayer.durationMs = 10_000L
            speedPlayer.position = 0L
            speedPlayer.speedValue = 4f
            assertTrue(speedQueue.mixNextNow())
            assertEquals(listOf(2_500L), speedPlayer.beginMixCrossfadeCalls.toList())
        } finally {
            speedPlayer.notifyPlaying(false)
            runBlocking { speedQueue.close().join() }
        }
    }

    @Test
    fun manualMixSecondPressHardFinishesActiveTransition() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val player =
            MixTestPlayer().apply { uiStateListener = { app.crossfadeState.value = it } }
        val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
        try {
            awaitCueReady(app)
            assertTrue(queue.mixNextNow())
            assertEquals(1, player.beginMixCrossfadeCalls.size)
            assertTrue(player.transitionActive)
            assertTrue(app.crossfadeState.value.visible)
            assertTrue(queue.mixNextNow())
            assertEquals(1, player.finishTransitionCalls.get())
            assertEquals(1, player.beginMixCrossfadeCalls.size)
            assertEquals("b", player.currentMediaItem?.mediaId)
            assertEquals(CrossfadeUiState.IDLE, app.crossfadeState.value)
            assertFalse(player.transitionActive)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun manualMixSecondPressFinishesDeterministicallyWhenFinishFails() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val player =
                MixTestPlayer().apply {
                    finishTransitionResult = false
                    uiStateListener = { app.crossfadeState.value = it }
                }
            val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                assertTrue(queue.mixNextNow())
                assertEquals(1, player.beginMixCrossfadeCalls.size)
                assertTrue(player.transitionActive)
                assertTrue(app.crossfadeState.value.visible)

                assertTrue(queue.mixNextNow())
                assertEquals(1, player.finishTransitionCalls.get())
                assertTrue(player.cancelCrossfadeCalls.get() >= 1)
                assertEquals(1, player.hardSkipCalls.get())
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertEquals(CrossfadeUiState.IDLE, app.crossfadeState.value)
                assertEquals(1, player.beginMixCrossfadeCalls.size)
                assertFalse(player.transitionActive)
                assertTrue(
                    platform.logs.any {
                        it.contains("manual mix finish failed; cancelling transition and hard skipping")
                    }
                )
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun manualMixSecondPressDuringPendingGainWaitCancelsAndHardSkips() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val gate = CountDownLatch(1)
            val player =
                MixTestPlayer().apply { uiStateListener = { app.crossfadeState.value = it } }
            val queue =
                startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", gate)
                }
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(queue.mixNextNow())
                assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                assertFalse(queue.canMixNow())

                assertTrue(queue.mixNextNow())
                assertTrue(platform.logs.any { it.contains("manual mix pending cancelled") })
                assertEquals(1, player.hardSkipCalls.get())
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                assertFalse(player.transitionActive)
                assertEquals(CrossfadeUiState.IDLE, app.crossfadeState.value)

                gate.countDown()
                awaitCondition {
                    platform.logs.any { it.contains("apply gain resolved id=b") }
                }
                assertEquals(1, player.hardSkipCalls.get())
                assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertFalse(player.transitionActive)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun manualMixSecondPressPartialFinishFailureDoesNotSkipExtraTrack() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val player =
                MixTestPlayer().apply {
                    failFinishAfterAdvance = true
                    uiStateListener = { app.crossfadeState.value = it }
                }
            val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                assertTrue(queue.mixNextNow())
                assertEquals(1, player.beginMixCrossfadeCalls.size)
                assertTrue(player.transitionActive)
                assertTrue(app.crossfadeState.value.visible)

                assertTrue(queue.mixNextNow())
                assertEquals(1, player.finishTransitionCalls.get())
                assertEquals(0, player.hardSkipCalls.get())
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertEquals(CrossfadeUiState.IDLE, app.crossfadeState.value)
                assertFalse(player.transitionActive)
                assertTrue(
                    platform.logs.any {
                        it.contains(
                            "manual mix finish failed after handoff; completing without extra hard skip"
                        )
                    }
                )
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun manualMixFallsBackToHardSkipWithoutPartialState() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
        val player = MixTestPlayer().apply { acceptBeginMixCrossfade = false }
        val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
        try {
            awaitCueReady(app)
            assertTrue(queue.mixNextNow())
            assertEquals(1, player.beginMixCrossfadeCalls.size)
            assertEquals(1, player.hardSkipCalls.get())
            assertEquals("b", player.currentMediaItem?.mediaId)
            assertTrue(queue.canMixNow())
            player.acceptBeginMixCrossfade = true
            queue.onGainDataChanged()
            assertTrue(queue.mixNextNow())
            awaitCondition { player.beginMixCrossfadeCalls.size == 2 }
            assertEquals(1, player.hardSkipCalls.get())
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun manualMixUnavailableForRepeatOneExternalPausedNoNextRadioPodcastAndDesktop() {
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })

            val repeatPlayer = MixTestPlayer()
            val repeatQueue = startQueue(app, repeatPlayer, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                repeatQueue.setMode(repeat = Player.REPEAT_MODE_ONE)
                assertFalse(repeatQueue.canMixNow())
                assertFalse(repeatQueue.mixNextNow())
            } finally {
                repeatPlayer.notifyPlaying(false)
                runBlocking { repeatQueue.close().join() }
            }

            val externalPlayer = MixTestPlayer()
            val externalQueue = startQueue(app, externalPlayer, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                externalPlayer.externalMode = true
                externalPlayer.notifyPlaying(true)
                assertFalse(externalQueue.canMixNow())
                assertFalse(externalQueue.mixNextNow())
            } finally {
                externalPlayer.notifyPlaying(false)
                runBlocking { externalQueue.close().join() }
            }

            val pausedPlayer = MixTestPlayer()
            val pausedQueue = startQueue(app, pausedPlayer, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                pausedPlayer.pause()
                assertFalse(pausedQueue.canMixNow())
                assertFalse(pausedQueue.mixNextNow())
            } finally {
                pausedPlayer.notifyPlaying(false)
                runBlocking { pausedQueue.close().join() }
            }

            val singlePlayer = MixTestPlayer()
            val singleQueue = startQueue(app, singlePlayer, listOf(a), crossfadeSeconds = 4)
            try {
                assertFalse(singleQueue.canMixNow())
                assertFalse(singleQueue.mixNextNow())
            } finally {
                singlePlayer.notifyPlaying(false)
                runBlocking { singleQueue.close().join() }
            }

            val radio = track("radio:station", File(root, "r.mp3").apply { writeBytes(byteArrayOf(3)) })
            val radioPlayer = MixTestPlayer()
            val radioQueue = startQueue(app, radioPlayer, listOf(radio, b), crossfadeSeconds = 4)
            try {
                assertFalse(radioQueue.canMixNow())
                assertFalse(radioQueue.mixNextNow())
            } finally {
                radioPlayer.notifyPlaying(false)
                runBlocking { radioQueue.close().join() }
            }

            val podcast =
                track("podcast:episode:1", File(root, "p.mp3").apply { writeBytes(byteArrayOf(4)) })
            val podcastPlayer = MixTestPlayer()
            val podcastQueue = startQueue(app, podcastPlayer, listOf(a, podcast), crossfadeSeconds = 4)
            try {
                assertFalse(podcastQueue.canMixNow())
                assertFalse(podcastQueue.mixNextNow())
            } finally {
                podcastPlayer.notifyPlaying(false)
                runBlocking { podcastQueue.close().join() }
            }
        }

        withMixApp(desktop = true) { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
            try {
                assertFalse(queue.canMixNow())
                assertFalse(queue.mixNextNow())
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    @Test
    fun quickNextUsesManualMixFadeAndMixCurveByQueueType() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })

        val normalPlayer = MixTestPlayer()
        val normalQueue = startQueue(app, normalPlayer, listOf(a, b), crossfadeSeconds = 6)
        try {
            awaitCueReady(app)
            assertTrue(normalQueue.attemptQuickMixNext())
            assertEquals(listOf(6_000L), normalPlayer.beginMixCrossfadeCalls.toList())
            assertTrue(normalPlayer.beginCrossfadeCalls.isEmpty())
        } finally {
            normalPlayer.notifyPlaying(false)
            runBlocking { normalQueue.close().join() }
        }

        val twoSecondPlayer = MixTestPlayer()
        val twoSecondQueue = startQueue(app, twoSecondPlayer, listOf(a, b), crossfadeSeconds = 2)
        try {
            awaitCueReady(app)
            assertTrue(twoSecondQueue.attemptQuickMixNext())
            assertEquals(listOf(2_000L), twoSecondPlayer.beginMixCrossfadeCalls.toList())
            assertTrue(twoSecondPlayer.beginCrossfadeCalls.isEmpty())
        } finally {
            twoSecondPlayer.notifyPlaying(false)
            runBlocking { twoSecondQueue.close().join() }
        }

        val mixPlayer = MixTestPlayer()
        val mixQueue =
            startQueue(
                app,
                mixPlayer,
                listOf(a, b),
                crossfadeSeconds = 0,
                sourcePlaylistId = 1L,
                playlists = listOf(mixPlaylist()),
            )
        try {
            awaitCueReady(app)
            assertTrue(mixQueue.attemptQuickMixNext())
            assertEquals(listOf(8_000L), mixPlayer.beginMixCrossfadeCalls.toList())
            assertTrue(mixPlayer.beginCrossfadeCalls.isEmpty())
        } finally {
            mixPlayer.notifyPlaying(false)
            runBlocking { mixQueue.close().join() }
        }
    }

    @Test
    fun quickNextMixesAtFadeZeroAndRejectsIneligibleStates() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })

        val fadeZeroPlayer = MixTestPlayer()
        val fadeZeroQueue = startQueue(app, fadeZeroPlayer, listOf(a, b), crossfadeSeconds = 0)
        try {
            awaitCueReady(app)
            assertTrue(fadeZeroQueue.attemptQuickMixNext())
            assertEquals(listOf(8_000L), fadeZeroPlayer.beginMixCrossfadeCalls.toList())
            assertTrue(fadeZeroPlayer.beginCrossfadeCalls.isEmpty())
            assertEquals(0, fadeZeroPlayer.hardSkipCalls.get())
        } finally {
            fadeZeroPlayer.notifyPlaying(false)
            runBlocking { fadeZeroQueue.close().join() }
        }

        val repeatPlayer = MixTestPlayer()
        val repeatQueue = startQueue(app, repeatPlayer, listOf(a, b), crossfadeSeconds = 4)
        try {
            awaitCueReady(app)
            repeatQueue.setMode(repeat = Player.REPEAT_MODE_ONE)
            assertFalse(repeatQueue.attemptQuickMixNext())
            assertTrue(repeatPlayer.beginCrossfadeCalls.isEmpty())
        } finally {
            repeatPlayer.notifyPlaying(false)
            runBlocking { repeatQueue.close().join() }
        }

        val externalPlayer = MixTestPlayer()
        val externalQueue = startQueue(app, externalPlayer, listOf(a, b), crossfadeSeconds = 4)
        try {
            awaitCueReady(app)
            externalPlayer.externalMode = true
            externalPlayer.notifyPlaying(true)
            assertFalse(externalQueue.attemptQuickMixNext())
            assertTrue(externalPlayer.beginCrossfadeCalls.isEmpty())
        } finally {
            externalPlayer.notifyPlaying(false)
            runBlocking { externalQueue.close().join() }
        }

        val noNextPlayer = MixTestPlayer()
        val noNextQueue = startQueue(app, noNextPlayer, listOf(a), crossfadeSeconds = 4)
        try {
            assertFalse(noNextQueue.attemptQuickMixNext())
            assertTrue(noNextPlayer.beginCrossfadeCalls.isEmpty())
        } finally {
            noNextPlayer.notifyPlaying(false)
            runBlocking { noNextQueue.close().join() }
        }

        val activePlayer = MixTestPlayer()
        val activeQueue = startQueue(app, activePlayer, listOf(a, b), crossfadeSeconds = 4)
        try {
            awaitCueReady(app)
            app.crossfadeState.value =
                CrossfadeUiState(active = true, phase = CrossfadePhase.CROSSFADING, fadeMs = 2_000)
            assertTrue(
                "Next during an active transition must finish/skip it, not be unhandled",
                activeQueue.attemptQuickMixNext(),
            )
            assertEquals(1, activePlayer.hardSkipCalls.get())
            assertEquals("b", activePlayer.currentMediaItem?.mediaId)
            assertTrue(activePlayer.beginCrossfadeCalls.isEmpty())
            assertTrue(activePlayer.beginMixCrossfadeCalls.isEmpty())
        } finally {
            activePlayer.notifyPlaying(false)
            runBlocking { activeQueue.close().join() }
        }

        val radio = track("radio:station", File(root, "r.mp3").apply { writeBytes(byteArrayOf(3)) })
        val radioPlayer = MixTestPlayer()
        val radioQueue = startQueue(app, radioPlayer, listOf(radio, b), crossfadeSeconds = 4)
        try {
            assertFalse(radioQueue.attemptQuickMixNext())
            assertTrue(radioPlayer.beginCrossfadeCalls.isEmpty())
        } finally {
            radioPlayer.notifyPlaying(false)
            runBlocking { radioQueue.close().join() }
        }

        val podcast =
            track("podcast:episode:1", File(root, "p.mp3").apply { writeBytes(byteArrayOf(4)) })
        val podcastPlayer = MixTestPlayer()
        val podcastQueue = startQueue(app, podcastPlayer, listOf(a, podcast), crossfadeSeconds = 4)
        try {
            assertFalse(podcastQueue.attemptQuickMixNext())
            assertTrue(podcastPlayer.beginCrossfadeCalls.isEmpty())
        } finally {
            podcastPlayer.notifyPlaying(false)
            runBlocking { podcastQueue.close().join() }
        }
    }

    @Test
    fun quickNextRefusalFallsBackToHardSkipAndDoesNotLatch() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
        val player = MixTestPlayer().apply { acceptBeginMixCrossfade = false }
        val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
        try {
            awaitCueReady(app)
            assertTrue(queue.attemptQuickMixNext())
            assertEquals(listOf(4_000L), player.beginMixCrossfadeCalls.toList())
            assertTrue(player.beginCrossfadeCalls.isEmpty())
            assertEquals(1, player.hardSkipCalls.get())
            assertEquals("b", player.currentMediaItem?.mediaId)

            // A refusal must not latch the interaction state: the next attempt can mix.
            player.acceptBeginMixCrossfade = true
            awaitCondition {
                player.currentMediaItem?.mediaId == "b" &&
                    app.cueState.value.nextTrackId == "c" &&
                    app.cueState.value.status == CueStatus.READY
            }
            assertTrue(queue.attemptQuickMixNext())
            assertEquals(2, player.beginMixCrossfadeCalls.size)
            assertEquals(1, player.hardSkipCalls.get())
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun quickNextWaitsBoundedlyForGainAndStartsWhenResolved() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        app.changeMoodContinuationMode(MoodContinuationMode.OFF)
        app.changeCrossfadeSeconds(4)
        app.library.state.value = LibraryState(tracks = listOf(a, b))
        val player = MixTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            queue.awaitRestore()
            queue.start(
                listOf(a, b),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            // The next gain lookup is still in flight here; the quick mix must wait for it.
            assertTrue(queue.attemptQuickMixNext())
            awaitCondition { player.beginMixCrossfadeCalls.size == 1 }
            assertEquals(listOf(4_000L), player.beginMixCrossfadeCalls.toList())
            assertTrue(player.beginCrossfadeCalls.isEmpty())
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun cueStateReportsPreparingReadyMetadataAndInvalidations() = withMixApp { app, _, root ->
        val a =
            track(
                "a",
                File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) },
                title = "Alpha",
                artist = "Artist A",
            )
        val b =
            track(
                "b",
                File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) },
                title = "Beta",
                artist = "Artist B",
                art = "https://art.example/beta.jpg",
                fileKey = "secret-file-key",
            )
        val album = Album(id = "alb1", title = "Album One", artist = "Artist", createdAt = 0, updatedAt = 0, tracks = listOf("b"))
        val player = MixTestPlayer().apply { nextCuePrepared = false }
        val queue =
            startQueue(app, player, listOf(a, b), crossfadeSeconds = 4, albums = listOf(album))
        try {
            awaitCondition { app.cueState.value.status == CueStatus.PREPARING }
            val preparing = app.cueState.value
            assertEquals("b", preparing.nextTrackId)
            assertEquals("Beta", preparing.title)
            assertEquals("Artist B", preparing.artist)
            assertEquals("Album One", preparing.album)
            assertEquals("https://art.example/beta.jpg", preparing.artwork)
            assertFalse(preparing.toString().contains("secret-file-key"))
            assertFalse(preparing.toString().contains(root.path))
            assertFalse(preparing.trueMixPlanAvailable)

            player.nextCuePrepared = true
            queue.onGainDataChanged()
            awaitCueReady(app)
            assertEquals(CueStatus.READY, app.cueState.value.status)
            assertTrue(app.cueState.value.isReady)

            player.nextCuePrepared = false
            player.fireSeekDiscontinuity()
            awaitCondition { app.cueState.value.status == CueStatus.PREPARING }

            player.nextCuePrepared = true
            queue.setMode(repeat = Player.REPEAT_MODE_ONE)
            assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            queue.setMode(repeat = Player.REPEAT_MODE_OFF)
            queue.onGainDataChanged()
            awaitCueReady(app)

            player.fireError()
            assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)

            queue.onGainDataChanged()
            awaitCueReady(app)
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            app.library.state.value =
                app.library.state.value.copy(tracks = app.library.state.value.tracks + c)
            queue.addNext(c)
            awaitCondition { app.cueState.value.nextTrackId == "c" }
            awaitCueReady(app)
            assertEquals("Song c", app.cueState.value.title)

            queue.removeTrack("c")
            awaitCondition { app.cueState.value.nextTrackId == "b" }
            awaitCueReady(app)

            app.musicCache.state.value = app.musicCache.state.value.copy(clearing = true)
            queue.onGainDataChanged()
            assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            app.musicCache.state.value = app.musicCache.state.value.copy(clearing = false)
            queue.onGainDataChanged()
            awaitCueReady(app)

            player.externalMode = true
            player.notifyPlaying(true)
            assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            player.externalMode = false
            player.notifyPlaying(true)
            queue.onGainDataChanged()
            awaitCueReady(app)

            queue.clear()
            assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
        assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
    }

    @Test
    fun cueStateExposesPreparedTrueMixFlagAndIsUnavailableForRadioPodcast() =
        withMixApp(
            mixAnalyses = mapOf("a.mp3" to analysis(), "b.mp3" to analysis()),
        ) { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player = MixTestPlayer().apply { durationMs = 20_000L }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b),
                    crossfadeSeconds = 4,
                    sourcePlaylistId = 1L,
                    playlists = listOf(mixPlaylist()),
                )
            try {
                awaitCondition {
                    app.cachedMixAnalysis("a") != null && app.cachedMixAnalysis("b") != null
                }
                player.position = 15_900L
                player.notifyPlaying(true)
                awaitCondition { player.prepareTrueMixCalls.get() > 0 }
                awaitCondition { app.cueState.value.trueMixPlanAvailable }
                assertTrue(app.cueState.value.trueMixPlanAvailable)
                assertNotNull(player.preparedMixPlan)
                // Starting a manual mix must clean up the engine-side prepared true mix too.
                assertTrue(queue.mixNextNow())
                assertNull(player.preparedMixPlan)
                assertTrue(player.cancelCrossfadeCalls.get() >= 1)
                assertEquals(1, player.beginMixCrossfadeCalls.size)
                assertFalse(app.cueState.value.trueMixPlanAvailable)

                player.fireError()
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
                assertFalse(app.cueState.value.trueMixPlanAvailable)
                player.fireEvents()
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }

            val radio =
                track("radio:station", File(root, "r.mp3").apply { writeBytes(byteArrayOf(3)) })
            val radioPlayer = MixTestPlayer()
            val radioQueue = startQueue(app, radioPlayer, listOf(radio, b), crossfadeSeconds = 4)
            try {
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            } finally {
                radioPlayer.notifyPlaying(false)
                runBlocking { radioQueue.close().join() }
            }

            val podcast =
                track("podcast:episode:1", File(root, "p.mp3").apply { writeBytes(byteArrayOf(4)) })
            val podcastPlayer = MixTestPlayer()
            val podcastQueue = startQueue(app, podcastPlayer, listOf(a, podcast), crossfadeSeconds = 4)
            try {
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            } finally {
                podcastPlayer.notifyPlaying(false)
                runBlocking { podcastQueue.close().join() }
            }
        }

    @Test
    fun manualMixAsyncGainWaitIgnoresGainEventsAndStartsWhenResolved() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val gate = CountDownLatch(1)
            val player =
                MixTestPlayer().apply { uiStateListener = { app.crossfadeState.value = it } }
            val queue =
                startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", gate)
                }
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(queue.mixNextNow())
                queue.onGainDataChanged()
                queue.onFileReady(0)
                assertEquals(0, player.beginMixCrossfadeCalls.size)
                gate.countDown()
                awaitCondition { player.beginMixCrossfadeCalls.size == 1 }
                assertEquals(listOf(4_000L), player.beginMixCrossfadeCalls.toList())
                assertEquals(0, player.hardSkipCalls.get())
                assertTrue(player.transitionActive)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun quickNextGainNotReadyFallsBackToHardSkip() = withMixApp { app, platform, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val player = MixTestPlayer()
        val queue =
            startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                q.gainLookupOverride = { id, _ ->
                    if (id == "b") PlaybackGainLookup.NotReady else readyLookup(app)
                }
            }
        try {
            awaitCondition { app.cueState.value.nextTrackId == "b" }
            assertTrue(queue.attemptQuickMixNext())
            awaitCondition { player.hardSkipCalls.get() == 1 }
            assertTrue(player.beginCrossfadeCalls.isEmpty())
            assertTrue(player.beginMixCrossfadeCalls.isEmpty())
            assertEquals("b", player.currentMediaItem?.mediaId)
            assertTrue(
                platform.logs.any { it.contains("quick_next_gain_not_ready") }
            )
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun quickNextGainWaitIsBoundedAndTimesOutToHardSkip() = withMixApp { app, platform, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val gate = CountDownLatch(1)
        val player = MixTestPlayer()
        val queue =
            startQueue(
                app,
                player,
                listOf(a, b),
                crossfadeSeconds = 4,
                userMixWaitMs = 200L,
            ) { app, q ->
                q.gainLookupOverride = gatedLookup(app, "b", gate)
            }
        try {
            awaitCondition {
                app.cueState.value.nextTrackId == "b" &&
                    app.cueState.value.status == CueStatus.PREPARING
            }
            assertTrue(queue.attemptQuickMixNext())
            awaitCondition(timeoutMs = 3_000L) { player.hardSkipCalls.get() == 1 }
            assertTrue(player.beginCrossfadeCalls.isEmpty())
            assertTrue(player.beginMixCrossfadeCalls.isEmpty())
            assertEquals("b", player.currentMediaItem?.mediaId)
            assertTrue(platform.logs.any { it.contains("quick_next_gain_not_ready") })
        } finally {
            gate.countDown()
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun pendingQuickMixSurvivesPlaylistChangedWindowMaintenance() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val gate = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue =
                startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", gate)
                }
            val logsBefore = platform.logs.size
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(queue.attemptQuickMixNext())
                player.firePlaylistChanged()
                assertFalse(
                    platform.logs.drop(logsBefore).any {
                        it.contains("mix interaction cancelled reason=playlist_changed")
                    }
                )
                assertFalse(queue.canMixNow())

                gate.countDown()
                awaitCondition { player.beginMixCrossfadeCalls.size == 1 }
                assertEquals(listOf(4_000L), player.beginMixCrossfadeCalls.toList())
                assertTrue(player.beginCrossfadeCalls.isEmpty())
                assertEquals(0, player.hardSkipCalls.get())
                assertEquals("a", player.currentMediaItem?.mediaId)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun pendingQuickMixPauseCancelsButBufferingWaitsNotFails() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val cases: List<Pair<String, (MixTestPlayer) -> Unit>> =
                listOf(
                    "paused" to { player -> player.pause() },
                    "buffering" to { player -> player.simulateBuffering() },
                )
            cases.forEach { (reason, action) ->
                val gate = CountDownLatch(1)
                val player = MixTestPlayer()
                val queue =
                    startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                        q.gainLookupOverride = gatedLookup(app, "b", gate)
                    }
                val logsBefore = platform.logs.size
                try {
                    awaitCondition {
                        app.cueState.value.nextTrackId == "b" &&
                            app.cueState.value.status == CueStatus.PREPARING
                    }
                    assertTrue(queue.attemptQuickMixNext())
                    action(player)
                    if (reason == "paused") {
                        // The production onIsPlayingChanged listener must cancel the pending
                        // interaction immediately, before the gain lookup resolves.
                        assertTrue(
                            platform.logs.drop(logsBefore).any {
                                it.contains("mix interaction cancelled reason=paused")
                            }
                        )
                        gate.countDown()
                        assertEquals(0, player.hardSkipCalls.get())
                        assertEquals(CrossfadeUiState.IDLE, app.crossfadeState.value)
                    } else {
                        // Buffering with playWhenReady intent stays pending and never falls
                        // back to a hard skip while the bounded wait is still active.
                        gate.countDown()
                        awaitCondition {
                            app.cueState.value.status == CueStatus.READY
                        }
                        delay(150)
                        assertEquals(0, player.hardSkipCalls.get())
                        assertTrue(app.playbackInteraction.value.isPending)
                        assertTrue(player.beginCrossfadeCalls.isEmpty())
                        assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                        // Once the outgoing deck is playing again the pending mix starts.
                        player.notifyPlaying(true)
                        awaitCondition {
                            player.beginCrossfadeCalls.isNotEmpty() ||
                                player.beginMixCrossfadeCalls.isNotEmpty()
                        }
                        assertTrue(app.playbackInteraction.value.isRunning)
                    }
                    if (reason == "paused") {
                        assertTrue(player.beginCrossfadeCalls.isEmpty())
                        assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                    }
                } finally {
                    gate.countDown()
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun pendingQuickMixBufferingFallsBackOnlyAtTimeout() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val gate = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b),
                    crossfadeSeconds = 4,
                    userMixWaitMs = 250,
                ) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", gate)
                }
            val logsBefore = platform.logs.size
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(queue.attemptQuickMixNext())
                player.simulateBuffering()
                gate.countDown()
                delay(100)
                assertEquals(0, player.hardSkipCalls.get())
                awaitCondition { player.hardSkipCalls.get() == 1 }
                assertTrue(
                    platform.logs.drop(logsBefore).any {
                        it.contains("quick mix fallback reason=buffering_timeout")
                    }
                )
                assertEquals("b", player.currentMediaItem?.mediaId)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun quickNextInvalidReasonsAfterWaitFallBackToHardSkip() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val reasons = listOf("prepared_mix", "transition_active", "next_changed")
            reasons.forEach { reason ->
                val gate = CountDownLatch(1)
                val player = MixTestPlayer()
                val queue =
                    startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                        q.gainLookupOverride = gatedLookup(app, "b", gate)
                    }
                val logsBefore = platform.logs.size
                try {
                    awaitCondition {
                        app.cueState.value.nextTrackId == "b" &&
                            app.cueState.value.status == CueStatus.PREPARING
                    }
                    assertTrue(queue.attemptQuickMixNext())
                    when (reason) {
                        "prepared_mix" -> setQueuePreparedTrueMix(queue, true)
                        "transition_active" ->
                            app.crossfadeState.value =
                                CrossfadeUiState(
                                    active = true,
                                    phase = CrossfadePhase.CROSSFADING,
                                    fadeMs = 2_000,
                                )
                        "next_changed" -> setQueueIdsAndPath(queue, listOf("a"), listOf(0))
                    }
                    gate.countDown()
                    awaitCondition { player.hardSkipCalls.get() == 1 }
                    assertTrue(
                        platform.logs.drop(logsBefore).any {
                            it.contains("quick mix fallback reason=$reason")
                        }
                    )
                    assertTrue(player.beginCrossfadeCalls.isEmpty())
                    assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                    // For next_changed the queue was mutated by the test, so its follow-up
                    // window maintenance may resync the engine after the hard skip.
                    if (reason != "next_changed") {
                        assertEquals("b", player.currentMediaItem?.mediaId)
                    }
                    assertEquals(CrossfadeUiState.IDLE, app.crossfadeState.value)
                } finally {
                    gate.countDown()
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun manualMixInvalidAfterWaitFallsBackToHardSkipButPauseDoesNot() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val bufferingGate = CountDownLatch(1)
            val bufferingPlayer = MixTestPlayer()
            val bufferingQueue =
                startQueue(app, bufferingPlayer, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", bufferingGate)
                }
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(bufferingQueue.mixNextNow())
                bufferingPlayer.simulateBuffering()
                bufferingGate.countDown()
                awaitCondition { app.cueState.value.status == CueStatus.READY }
                delay(150)
                assertEquals(0, bufferingPlayer.hardSkipCalls.get())
                assertTrue(app.playbackInteraction.value.isPending)
                assertTrue(bufferingPlayer.beginMixCrossfadeCalls.isEmpty())
                assertTrue(bufferingPlayer.beginCrossfadeCalls.isEmpty())
                bufferingPlayer.notifyPlaying(true)
                awaitCondition { bufferingPlayer.beginMixCrossfadeCalls.isNotEmpty() }
                assertEquals(0, bufferingPlayer.hardSkipCalls.get())
            } finally {
                bufferingGate.countDown()
                bufferingPlayer.notifyPlaying(false)
                runBlocking { bufferingQueue.close().join() }
            }

            val pauseGate = CountDownLatch(1)
            val pausePlayer = MixTestPlayer()
            val pauseQueue =
                startQueue(app, pausePlayer, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", pauseGate)
                }
            val logsBefore = platform.logs.size
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(pauseQueue.mixNextNow())
                pausePlayer.pause()
                pauseGate.countDown()
                awaitCondition {
                    platform.logs.drop(logsBefore).any {
                        it.contains("mix interaction cancelled reason=paused")
                    }
                }
                assertEquals(0, pausePlayer.hardSkipCalls.get())
                assertTrue(pausePlayer.beginMixCrossfadeCalls.isEmpty())
                assertEquals("a", pausePlayer.currentMediaItem?.mediaId)
            } finally {
                pauseGate.countDown()
                pausePlayer.notifyPlaying(false)
                runBlocking { pauseQueue.close().join() }
            }
        }

    @Test
    fun schedulerDoesNotPrepareTrueMixDuringPendingInteraction() =
        withMixApp(mixAnalyses = mapOf("a.mp3" to analysis(), "b.mp3" to analysis())) {
            app,
            _,
            root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val gate = CountDownLatch(1)
            val player =
                MixTestPlayer().apply {
                    durationMs = 60_000L
                    uiStateListener = { app.crossfadeState.value = it }
                }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b),
                    crossfadeSeconds = 4,
                    sourcePlaylistId = 1L,
                    playlists = listOf(mixPlaylist()),
                ) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", gate)
                }
            try {
                awaitCondition {
                    app.cachedMixAnalysis("a") != null && app.cachedMixAnalysis("b") != null
                }
                player.position = 30_000L
                player.notifyPlaying(true)
                awaitCondition {
                    player.prepareTrueMixCalls.get() > 0 &&
                        app.cueState.value.trueMixPlanAvailable
                }
                assertNotNull(player.preparedMixPlan)

                assertTrue(queue.attemptQuickMixNext())
                assertNull(player.preparedMixPlan)
                assertFalse(app.cueState.value.trueMixPlanAvailable)
                val prepareCallsWhilePending = player.prepareTrueMixCalls.get()

                // Automatic scheduler paths must not replan while the interaction waits.
                player.notifyPlaying(true)
                player.fireEvents(Player.EVENT_PLAYBACK_STATE_CHANGED)
                awaitMainIdle()
                assertEquals(prepareCallsWhilePending, player.prepareTrueMixCalls.get())
                assertNull(player.preparedMixPlan)
                assertFalse(app.cueState.value.trueMixPlanAvailable)

                gate.countDown()
                awaitCondition {
                    player.beginMixCrossfadeCalls.size == 1 ||
                        player.beginCrossfadeCalls.size == 1
                }
                assertEquals(0, player.hardSkipCalls.get())
                assertNull(player.preparedMixPlan)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun pendingQuickMixCancelledByQueueEditDoesNotSkipOrMixWrongTrack() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val gate = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue =
                startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", gate)
                }
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(queue.attemptQuickMixNext())
                app.library.state.value =
                    app.library.state.value.copy(tracks = app.library.state.value.tracks + c)
                queue.addNext(c)
                gate.countDown()
                awaitCondition { queue.canMixNow() }
                assertEquals(0, player.hardSkipCalls.get())
                assertTrue(player.beginCrossfadeCalls.isEmpty())
                assertEquals("c", app.cueState.value.nextTrackId)

                assertTrue(queue.attemptQuickMixNext())
                awaitCondition { player.beginMixCrossfadeCalls.size == 1 }
                assertEquals(listOf(4_000L), player.beginMixCrossfadeCalls.toList())
                assertTrue(player.beginCrossfadeCalls.isEmpty())
                assertEquals(0, player.hardSkipCalls.get())
                assertEquals("a", player.currentMediaItem?.mediaId)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun playerErrorCancelsPendingInteractionAndKeepsCueUnavailableUntilNewEvent() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val gate = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue =
                startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", gate)
                }
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(queue.attemptQuickMixNext())
                player.fireError()
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
                assertNull(app.cueState.value.nextTrackId)
                // A normal onEvents refresh must not immediately resurrect the cue.
                player.fireEvents()
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)

                gate.countDown()
                awaitCondition { platform.logs.any { it.contains("next gain ready id=b") } }
                assertEquals(0, player.beginCrossfadeCalls.size)
                assertEquals(0, player.hardSkipCalls.get())
                assertEquals("a", player.currentMediaItem?.mediaId)

                // A relevant new event clears the error invalidation.
                queue.onGainDataChanged()
                awaitCueReady(app)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun noOpModeChangeAfterCueErrorRepublishesCueState() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val player = MixTestPlayer()
        val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
        try {
            awaitCueReady(app)
            // Clear the transient start mode so the next identical setMode is a true no-op.
            queue.setMode(PlaybackOrder.ORDERED, Player.REPEAT_MODE_OFF)
            awaitCueReady(app)
            player.fireError()
            assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            assertNull(app.cueState.value.nextTrackId)

            queue.setMode(PlaybackOrder.ORDERED, Player.REPEAT_MODE_OFF)
            assertEquals(CueStatus.READY, app.cueState.value.status)
            assertEquals("b", app.cueState.value.nextTrackId)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun cueStateArtworkOnlyExposesSafeRemoteUrls() = withMixApp { app, platform, root ->
        val localArt = File(root, "local-cover.jpg").path
        val cases: List<Pair<String, String?>> =
            listOf(
                localArt to null,
                "file://$localArt" to null,
                "data:image/png;base64,AAAA" to null,
                "https://art.example/beta.jpg" to "https://art.example/beta.jpg",
                "http://art.example/beta.jpg" to "http://art.example/beta.jpg",
                "https://user:pass@art.example/beta.jpg" to null,
                "https://token@art.example/beta.jpg" to null,
                "https://art.example/beta.jpg?token=secret" to
                    "https://art.example/beta.jpg",
                "https://art.example/beta.jpg#fragment-token" to
                    "https://art.example/beta.jpg",
            )
        cases.forEach { (art, expected) ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b =
                track(
                    "b",
                    File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) },
                    art = art,
                )
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCondition { app.cueState.value.nextTrackId == "b" }
                assertEquals(expected, app.cueState.value.artwork)
                if (expected == null) {
                    assertFalse(app.cueState.value.toString().contains(root.path))
                    assertFalse(app.cueState.value.toString().contains(art))
                }
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }
    }

    private fun queueBlendGainLookup(app: SpotygramApp, targetId: String, gainDb: Float) =
        { id: String, _: Boolean ->
            if (id == targetId) {
                PlaybackGainLookup.Ready(
                    GainTarget(gainDb, -1f, GainSource.MEASURED, true),
                    null,
                )
            } else {
                readyLookup(app)
            }
        }

    @Test
    fun queueBlendStartsMixOverlapAndHandsOffToNewQueueAtIndexZero() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val player =
                MixTestPlayer().apply { uiStateListener = { app.crossfadeState.value = it } }
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 30)
            try {
                awaitCueReady(app)
                queue.gainLookupOverride = queueBlendGainLookup(app, "c", -7f)
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_ALL,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                    mixOverride = false,
                )
                val installed = queue.snapshot()
                assertEquals(listOf("c", "d"), installed.ids)
                assertEquals(0, installed.current)
                assertTrue(installed.mixActive)
                assertEquals(1L, queue.sourcePlaylistId.value)
                assertFalse(queue.mixOverride)

                awaitCondition { player.beginQueueBlendCalls.size == 1 }
                val call = player.beginQueueBlendCalls.single()
                assertEquals(12_000L, call.fadeMs)
                assertEquals(0, call.index)
                assertEquals(
                    List(64) { index -> if (index % 2 == 0) "c" else "d" },
                    call.window.map { it.mediaId },
                )
                assertTrue(call.window.none { it.mediaId == "a" || it.mediaId == "b" })
                assertEquals(-7f, call.gainDb!!, 0.001f)
                assertEquals(-7f, player.incomingGainDb!!, 0.001f)
                assertTrue(
                    platform.logs.any { it.contains("next gain ready id=c") } ||
                        platform.logs.any { it.contains("queue blend") }
                )
                assertEquals(CrossfadeTransitionKind.MIX, app.crossfadeState.value.kind)
                assertEquals("a", app.crossfadeState.value.outgoingId)
                assertEquals("c", app.crossfadeState.value.incomingId)
                assertEquals("a", player.currentMediaItem?.mediaId)
                assertTrue(player.queueBlendActive)

                player.completeQueueBlendHandoff()
                awaitCondition { player.currentMediaItem?.mediaId == "c" }
                assertEquals(0, player.currentMediaItemIndex)
                assertEquals(0, queue.snapshot().current)
                assertEquals("c", queue.snapshot().ids[queue.snapshot().current])
                assertEquals(call.window.map { it.mediaId }, player.itemIds())
                assertEquals(CrossfadePhase.IDLE, app.crossfadeState.value.phase)
                assertFalse(app.crossfadeState.value.visible)
                assertTrue(platform.logs.any { it.contains("handoff id=c") })
                assertTrue(
                    platform.logs.any {
                        it.contains("apply gain skipped id=c (handoff kept=-7.0)")
                    }
                )
                awaitCondition {
                    app.getSharedPreferences("playback_queue")
                        .getString("ids", "")
                        .orEmpty()
                        .contains("\"c\"")
                }
                val queuePrefs = app.getSharedPreferences("playback_queue")
                assertEquals("[\"c\",\"d\"]", queuePrefs.getString("ids", ""))
                assertEquals(0, queuePrefs.getInt("cursor", -1))
                assertEquals(1L, queuePrefs.getLong("playlist_id", -1L))
                assertFalse(queuePrefs.getBoolean("mix_override", true))
                val positionPrefs = app.getSharedPreferences("playback_position")
                assertEquals(
                    Player.REPEAT_MODE_ALL,
                    positionPrefs.getInt("path_repeat", -1),
                )
                assertEquals(0L, positionPrefs.getLong("position", -1L))
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun queueBlendRandomNewQueueWindowIncludesNextItemForHandoffPreload() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val e = track("e", File(root, "e.mp3").apply { writeBytes(byteArrayOf(5)) })
            val player =
                MixTestPlayer().apply { uiStateListener = { app.crossfadeState.value = it } }
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
            try {
                awaitCueReady(app)
                queue.gainLookupOverride = queueBlendGainLookup(app, c.id, -5f)
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d, e),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue.start(
                    listOf(c, d, e),
                    0,
                    PlaybackOrder.RANDOM,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition { player.beginQueueBlendCalls.size == 1 }
                val call = player.beginQueueBlendCalls.single()
                assertTrue(call.window.size in 2..64)
                assertEquals("c", call.window[0].mediaId)
                val snapshot = queue.snapshot()
                assertTrue(snapshot.next in snapshot.ids.indices)
                assertEquals(snapshot.ids[snapshot.next], call.window[1].mediaId)
                assertTrue(call.window.none { it.mediaId == "a" || it.mediaId == "b" })

                player.completeQueueBlendHandoff()
                awaitCondition { player.currentMediaItem?.mediaId == "c" }
                assertEquals(0, queue.snapshot().current)
                assertEquals(snapshot.next, queue.snapshot().next)
                assertEquals(call.window.map { it.mediaId }, player.itemIds())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun queueBlendSecondPressPartialHandoffFailureDoesNotSkipOrCancel() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val player =
                MixTestPlayer().apply {
                    failFinishAfterAdvance = true
                    uiStateListener = { app.crossfadeState.value = it }
                }
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
            try {
                awaitCueReady(app)
                queue.gainLookupOverride = queueBlendGainLookup(app, c.id, -5f)
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition { player.beginQueueBlendCalls.size == 1 }
                assertTrue(player.queueBlendActive)
                assertEquals(listOf("c", "d"), queue.snapshot().ids)
                assertEquals(0, queue.snapshot().current)
                assertEquals("a", player.currentMediaItem?.mediaId)

                assertTrue(queue.mixNextNow())
                assertEquals(1, player.finishTransitionCalls.get())
                assertEquals(0, player.hardSkipCalls.get())
                assertEquals("c", player.currentMediaItem?.mediaId)
                assertEquals(0, player.currentMediaItemIndex)
                assertEquals(listOf("c", "d"), queue.snapshot().ids)
                assertEquals(0, queue.snapshot().current)
                assertEquals(listOf("c", "d"), player.itemIds())
                assertFalse(player.transitionActive)
                assertFalse(player.queueBlendActive)
                assertEquals(CrossfadeUiState.IDLE, app.crossfadeState.value)
                assertTrue(
                    platform.logs.any {
                        it.contains(
                            "manual mix finish failed after handoff; completing without extra hard skip"
                        )
                    }
                )
                assertTrue(
                    platform.logs.none {
                        it.contains(
                            "manual mix finish failed; cancelling transition and hard skipping"
                        )
                    }
                )
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun automaticCrossfadeSchedulerRemainsEligibleForPodcastQueues() =
        withMixApp { app, _, root ->
            val podcast =
                track(
                    "podcast:episode:1",
                    File(root, "podcast.mp3").apply { writeBytes(byteArrayOf(1)) },
                )
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player = MixTestPlayer().apply { durationMs = 20_000L }
            val queue = startQueue(app, player, listOf(podcast, b), crossfadeSeconds = 4)
            try {
                awaitCondition { player.isPlaying }
                assertFalse(queue.canMixNow())
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
                player.position = 16_000L
                player.notifyPlaying(true)
                awaitCondition { player.beginCrossfadeCalls.isNotEmpty() }
                assertTrue(player.beginMixCrossfadeCalls.isEmpty())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun queueBlendUsesManualPolicyCapFallbackAndRemainingSpeedClamp() =
        withMixApp { app, _, root ->
            val cases =
                listOf(
                    listOf(30, 180_000L, 0L, 1f, 12_000L),
                    listOf(0, 180_000L, 0L, 1f, 8_000L),
                    listOf(8, 10_000L, 9_000L, 1f, 1_000L),
                    listOf(8, 10_000L, 0L, 4f, 2_500L),
                )
            cases.forEachIndexed { i, case ->
                val configured = case[0] as Int
                val durationMs = case[1] as Long
                val position = case[2] as Long
                val speed = case[3] as Float
                val expectedFade = case[4] as Long
                val a = track("a$i", File(root, "a$i.mp3").apply { writeBytes(byteArrayOf(1)) })
                val b = track("b$i", File(root, "b$i.mp3").apply { writeBytes(byteArrayOf(2)) })
                val c = track("c$i", File(root, "c$i.mp3").apply { writeBytes(byteArrayOf(3)) })
                val d = track("d$i", File(root, "d$i.mp3").apply { writeBytes(byteArrayOf(4)) })
                val player = MixTestPlayer()
                val queue =
                    startQueue(app, player, listOf(a, b), crossfadeSeconds = configured)
                try {
                    awaitCueReady(app)
                    queue.gainLookupOverride = queueBlendGainLookup(app, c.id, -4f)
                    app.library.state.value =
                        LibraryState(
                            tracks = listOf(a, b, c, d),
                            playlists = listOf(mixPlaylist(mixEnabled = true)),
                        )
                    player.durationMs = durationMs
                    player.position = position
                    player.speedValue = speed
                    queue.start(
                        listOf(c, d),
                        0,
                        PlaybackOrder.ORDERED,
                        Player.REPEAT_MODE_OFF,
                        persistMode = false,
                        sourcePlaylistId = 1L,
                    )
                    awaitCondition { player.beginQueueBlendCalls.size == 1 }
                    assertEquals(expectedFade, player.beginQueueBlendCalls.single().fadeMs)
                    assertTrue(player.beginCrossfadeCalls.isEmpty())
                    assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun queueBlendSkippedWhenPreconditionsFail() = withMixApp { app, _, root ->
        var n = 0
        fun tracks(vararg ids: String): List<Track> =
            ids.map { id ->
                track(id, File(root, "$id-${n++}.mp3").apply { writeBytes(byteArrayOf(1)) })
            }

        suspend fun assertNoBlend(
            old: List<Track>,
            dest: List<Track>,
            configureOld: (MixTestPlayer, PlaybackQueue) -> Unit = { _, _ -> },
            mixOverride: Boolean = true,
            sourcePlaylistId: Long? = null,
            playlists: List<Playlist> = emptyList(),
            oldCrossfade: Int = 8,
            destRepeat: Int = Player.REPEAT_MODE_OFF,
        ) {
            val player = MixTestPlayer()
            val queue = startQueue(app, player, old, crossfadeSeconds = oldCrossfade)
            try {
                awaitCondition { player.isPlaying }
                configureOld(player, queue)
                app.library.state.value =
                    LibraryState(
                        tracks = (old + dest).distinctBy { it.id },
                        playlists = playlists,
                    )
                queue.start(
                    dest,
                    0,
                    PlaybackOrder.ORDERED,
                    destRepeat,
                    persistMode = false,
                    sourcePlaylistId = sourcePlaylistId,
                    mixOverride = mixOverride,
                )
                assertTrue(player.prepareQueueBlendItems.isEmpty())
                assertTrue(player.beginQueueBlendCalls.isEmpty())
                assertFalse(player.transitionActive)
                assertEquals(dest.map { it.id }, queue.snapshot().ids)
                assertEquals(0, queue.snapshot().current)
                assertEquals(dest.first().id, player.currentMediaItem?.mediaId)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

        // First new track is the current outgoing track.
        val (a1, b1, c1) = tracks("a1", "b1", "c1")
        assertNoBlend(listOf(a1, b1), listOf(a1, c1))

        // Outgoing track later in the requested new queue (including duplicates).
        val (a1b, b1b, c1b, d1b) = tracks("a1b", "b1b", "c1b", "d1b")
        assertNoBlend(listOf(a1b, b1b), listOf(c1b, a1b, d1b))
        val (a1c, b1c, c1c, d1c) = tracks("a1c", "b1c", "c1c", "d1c")
        assertNoBlend(
            listOf(a1c, b1c),
            listOf(c1c, d1c, a1c, a1c),
        )

        // Destination is not a Mix queue.
        val (a2, b2, c2, d2) = tracks("a2", "b2", "c2", "d2")
        assertNoBlend(
            listOf(a2, b2),
            listOf(c2, d2),
            mixOverride = false,
            sourcePlaylistId = null,
        )

        // Playlist exists but Mix is disabled.
        val (a3, b3, c3, d3) = tracks("a3", "b3", "c3", "d3")
        assertNoBlend(
            listOf(a3, b3),
            listOf(c3, d3),
            mixOverride = false,
            sourcePlaylistId = 1L,
            playlists = listOf(mixPlaylist(mixEnabled = false)),
        )

        // Repeat-one on the outgoing queue.
        val (a4, b4, c4, d4) = tracks("a4", "b4", "c4", "d4")
        assertNoBlend(
            listOf(a4, b4),
            listOf(c4, d4),
            configureOld = { _, queue -> queue.setMode(repeat = Player.REPEAT_MODE_ONE) },
        )

        // New queue requested with repeat-one.
        val (a5, b5, c5, d5) = tracks("a5", "b5", "c5", "d5")
        assertNoBlend(listOf(a5, b5), listOf(c5, d5), destRepeat = Player.REPEAT_MODE_ONE)

        // Engine does not support overlap.
        val (a6, b6, c6, d6) = tracks("a6", "b6", "c6", "d6")
        assertNoBlend(
            listOf(a6, b6),
            listOf(c6, d6),
            configureOld = { player, _ -> player.trueCrossfade = false },
        )

        // Radio/podcast outgoing queues are not mixable music.
        val radio = track("radio:station", File(root, "r.mp3").apply { writeBytes(byteArrayOf(3)) })
        val (b7, c7, d7) = tracks("b7", "c7", "d7")
        assertNoBlend(listOf(radio, b7), listOf(c7, d7))
        val podcast =
            track("podcast:episode:1", File(root, "p.mp3").apply { writeBytes(byteArrayOf(4)) })
        val (b8, c8, d8) = tracks("b8", "c8", "d8")
        assertNoBlend(listOf(podcast, b8), listOf(c8, d8))

        // External stream owns the engine.
        val (a9, b9, c9, d9) = tracks("a9", "b9", "c9", "d9")
        assertNoBlend(
            listOf(a9, b9),
            listOf(c9, d9),
            configureOld = { player, _ ->
                player.externalMode = true
                player.notifyPlaying(true)
            },
        )

        // New first item is radio/unplayable.
        val (a10, b10, c10) = tracks("a10", "b10", "c10")
        val radioFirst =
            track("radio:new", File(root, "nr.mp3").apply { writeBytes(byteArrayOf(5)) })
        assertNoBlend(listOf(a10, b10), listOf(radioFirst, c10))

        // Manual fade resolves to zero (already at end of the outgoing track).
        val (a11, b11, c11, d11) = tracks("a11", "b11", "c11", "d11")
        assertNoBlend(
            listOf(a11, b11),
            listOf(c11, d11),
            configureOld = { player, _ ->
                player.durationMs = 10_000L
                player.position = 10_000L
            },
        )
    }

    @Test
    fun queueBlendInactiveOnDesktop() = withMixApp(desktop = true) { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
        val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
        val player = MixTestPlayer()
        val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
        try {
            awaitCondition { player.isPlaying }
            app.library.state.value =
                LibraryState(
                    tracks = listOf(a, b, c, d),
                    playlists = listOf(mixPlaylist(mixEnabled = true)),
                )
            queue.start(
                listOf(c, d),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
                sourcePlaylistId = 1L,
            )
            assertTrue(player.prepareQueueBlendItems.isEmpty())
            assertTrue(player.beginQueueBlendCalls.isEmpty())
            assertEquals(listOf("c", "d"), queue.snapshot().ids)
            assertEquals(0, queue.snapshot().current)
            assertEquals("c", player.currentMediaItem?.mediaId)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun queueBlendRefusalTimeoutErrorAndReadinessFallbackToHardSwitch() =
        withMixApp { app, platform, root ->
            suspend fun assertHardFallback(
                suffix: String,
                onPlayer: (MixTestPlayer) -> Unit = {},
                onQueue: (PlaybackQueue) -> Unit = {},
                expectedLog: String,
                timeoutMs: Long = 5_000L,
            ) {
                val a = track("a$suffix", File(root, "a$suffix.mp3").apply { writeBytes(byteArrayOf(1)) })
                val b = track("b$suffix", File(root, "b$suffix.mp3").apply { writeBytes(byteArrayOf(2)) })
                val c = track("c$suffix", File(root, "c$suffix.mp3").apply { writeBytes(byteArrayOf(3)) })
                val d = track("d$suffix", File(root, "d$suffix.mp3").apply { writeBytes(byteArrayOf(4)) })
                val player = MixTestPlayer()
                val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
                try {
                    awaitCueReady(app)
                    app.library.state.value =
                        LibraryState(
                            tracks = listOf(a, b, c, d),
                            playlists = listOf(mixPlaylist(mixEnabled = true)),
                        )
                    onPlayer(player)
                    onQueue(queue)
                    queue.start(
                        listOf(c, d),
                        0,
                        PlaybackOrder.ORDERED,
                        Player.REPEAT_MODE_OFF,
                        persistMode = false,
                        sourcePlaylistId = 1L,
                    )
                    awaitCondition(timeoutMs = timeoutMs) {
                        platform.logs.any { it.contains(expectedLog) }
                    }
                    awaitCondition { player.currentMediaItem?.mediaId == c.id }
                    assertTrue(player.prepareQueueBlendItems.isNotEmpty())
                    assertEquals(listOf(c.id, d.id), queue.snapshot().ids)
                    assertEquals(0, queue.snapshot().current)
                    assertEquals(c.id, queue.snapshot().ids[queue.snapshot().current])
                    assertTrue(player.currentMediaItem?.mediaId != a.id)
                    assertEquals(c.id, player.currentMediaItem?.mediaId)
                    assertFalse(player.transitionActive)
                    assertFalse(player.queueBlendActive)
                    assertTrue(player.itemIds().none { it == a.id || it == b.id })
                    assertTrue(queue.snapshot().mixActive)
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }

            assertHardFallback(
                suffix = "prep",
                onPlayer = { it.acceptPrepareQueueBlend = false },
                expectedLog = "queue blend prepare refused",
            )
            // prepare refusal logs before the hard start; current item is already installed.
            // Validate begin refusal, begin error, gain NotReady and bounded timeouts.
            assertHardFallback(
                suffix = "begin",
                onPlayer = { it.acceptBeginQueueBlend = false },
                expectedLog = "queue blend fallback reason=begin_rejected",
            )
            assertHardFallback(
                suffix = "throw",
                onPlayer = { it.throwOnBeginQueueBlend = true },
                expectedLog = "queue blend fallback reason=begin_rejected",
            )
            assertHardFallback(
                suffix = "notready",
                onQueue = { queue ->
                    val appRef = app
                    queue.gainLookupOverride = { id, _ ->
                        if (id.startsWith("cnotready")) PlaybackGainLookup.NotReady
                        else readyLookup(appRef)
                    }
                },
                expectedLog = "queue blend fallback reason=gain_not_ready",
            )
            assertHardFallback(
                suffix = "enginewait",
                onPlayer = { it.queueBlendPreparedReady = false },
                expectedLog = "queue blend fallback reason=incoming_not_ready",
                timeoutMs = 4_000L,
            )
            val gate = CountDownLatch(1)
            try {
                assertHardFallback(
                    suffix = "gate",
                    onQueue = { queue ->
                        queue.gainLookupOverride = { id, _ ->
                            if (id == "cgate") gate.await(5, TimeUnit.SECONDS)
                            readyLookup(app)
                        }
                    },
                    expectedLog = "queue blend fallback reason=gain_not_ready",
                    timeoutMs = 4_000L,
                )
            } finally {
                gate.countDown()
            }
        }

    @Test
    fun queueBlendCancellationByEditsErrorAndStopLeavesCoherentNewQueue() =
        withMixApp { app, platform, root ->
            suspend fun startActiveBlend(
                suffix: String,
                mixOverride: Boolean = true,
            ): Triple<MixTestPlayer, PlaybackQueue, List<Track>> {
                val a = track("a$suffix", File(root, "a$suffix.mp3").apply { writeBytes(byteArrayOf(1)) })
                val b = track("b$suffix", File(root, "b$suffix.mp3").apply { writeBytes(byteArrayOf(2)) })
                val c = track("c$suffix", File(root, "c$suffix.mp3").apply { writeBytes(byteArrayOf(3)) })
                val d = track("d$suffix", File(root, "d$suffix.mp3").apply { writeBytes(byteArrayOf(4)) })
                val e = track("e$suffix", File(root, "e$suffix.mp3").apply { writeBytes(byteArrayOf(5)) })
                val player = MixTestPlayer()
                val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
                awaitCueReady(app)
                queue.gainLookupOverride = queueBlendGainLookup(app, c.id, -5f)
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d, e),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = if (mixOverride) null else 1L,
                    mixOverride = mixOverride,
                )
                awaitCondition { player.beginQueueBlendCalls.size == 1 }
                assertTrue(player.queueBlendActive)
                assertEquals(listOf(c.id, d.id), queue.snapshot().ids)
                assertEquals(a.id, player.currentMediaItem?.mediaId)
                return Triple(player, queue, listOf(a, b, c, d, e))
            }

            // Edit during active blend: addNext cancels to incoming and keeps the new queue.
            run {
                val (player, queue, tracks) = startActiveBlend("add")
                try {
                    queue.addNext(tracks[4])
                    awaitCondition { player.currentMediaItem?.mediaId == tracks[2].id }
                    assertFalse(player.transitionActive)
                    assertFalse(player.queueBlendActive)
                    assertEquals(
                        listOf(tracks[2].id, tracks[4].id, tracks[3].id),
                        queue.snapshot().ids,
                    )
                    assertEquals(0, queue.snapshot().current)
                    assertTrue(
                        player.itemIds().none { it == tracks[0].id || it == tracks[1].id }
                    )
                    assertTrue(
                        platform.logs.any { it.contains("queue blend cancelled") }
                    )
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }

            // Player error during active blend switches to the installed incoming queue.
            run {
                val (player, queue, tracks) = startActiveBlend("err")
                try {
                    player.fireError()
                    awaitCondition {
                        player.currentMediaItem?.mediaId == tracks[2].id &&
                            !player.transitionActive
                    }
                    assertEquals(listOf(tracks[2].id, tracks[3].id), queue.snapshot().ids)
                    assertEquals(0, queue.snapshot().current)
                    assertTrue(
                        player.itemIds().none { it == tracks[0].id || it == tracks[1].id }
                    )
                    assertTrue(
                        platform.logs.any {
                            it.contains("queue blend cancelled reason=player_error")
                        }
                    )
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }

            // Stop during active blend leaves the new queue at incoming, not playing.
            run {
                val (player, queue, tracks) = startActiveBlend("stop")
                try {
                    player.stop()
                    player.fireEvents(Player.EVENT_PLAYBACK_STATE_CHANGED)
                    awaitCondition {
                        player.currentMediaItem?.mediaId == tracks[2].id &&
                            !player.transitionActive
                    }
                    assertEquals(listOf(tracks[2].id, tracks[3].id), queue.snapshot().ids)
                    assertEquals(0, queue.snapshot().current)
                    assertTrue(
                        player.itemIds().none { it == tracks[0].id || it == tracks[1].id }
                    )
                    assertFalse(player.isPlaying)
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }

            // Select during active blend lands on the selected new-queue track.
            run {
                val (player, queue, tracks) = startActiveBlend("select")
                try {
                    queue.select(1)
                    awaitCondition { player.currentMediaItem?.mediaId == tracks[3].id }
                    assertFalse(player.transitionActive)
                    assertEquals(listOf(tracks[2].id, tracks[3].id), queue.snapshot().ids)
                    assertEquals(1, queue.snapshot().current)
                    assertTrue(
                        player.itemIds().none { it == tracks[0].id || it == tracks[1].id }
                    )
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun queueBlendPendingCancellationOnEditAndClearLeavesCoherentQueue() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val gate1 = CountDownLatch(1)
            val lookup1Started = CountDownLatch(1)
            val lookup1Done = CountDownLatch(1)
            val player1 = MixTestPlayer()
            val queue1 = startQueue(app, player1, listOf(a, b), crossfadeSeconds = 8)
            try {
                awaitCueReady(app)
                queue1.gainLookupOverride = { id, _ ->
                    if (id == "c") {
                        lookup1Started.countDown()
                        try {
                            gate1.await(5, TimeUnit.SECONDS)
                        } finally {
                            lookup1Done.countDown()
                        }
                    }
                    readyLookup(app)
                }
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue1.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition { player1.prepareQueueBlendItems.size == 1 }
                awaitCondition { lookup1Started.count == 0L }
                assertTrue(player1.beginQueueBlendCalls.isEmpty())
                assertEquals("a", player1.currentMediaItem?.mediaId)
                // Pending blend edit cancels the preparation and hard-switches to incoming.
                queue1.removeTrack("d")
                awaitCondition { player1.currentMediaItem?.mediaId == "c" }
                assertEquals(listOf("c"), queue1.snapshot().ids)
                assertEquals(0, queue1.snapshot().current)
                assertEquals(listOf("c"), player1.itemIds())
                assertFalse(player1.transitionActive)
                assertTrue(player1.beginQueueBlendCalls.isEmpty())
                gate1.countDown()
                assertTrue(lookup1Done.await(5, TimeUnit.SECONDS))
                awaitMainIdle()
                assertTrue(player1.beginQueueBlendCalls.isEmpty())
            } finally {
                gate1.countDown()
                player1.notifyPlaying(false)
                runBlocking { queue1.close().join() }
            }

            val gate2 = CountDownLatch(1)
            val lookup2Started = CountDownLatch(1)
            val lookup2Done = CountDownLatch(1)
            val player2 = MixTestPlayer()
            val queue2 = startQueue(app, player2, listOf(a, b), crossfadeSeconds = 8)
            try {
                awaitCueReady(app)
                queue2.gainLookupOverride = { id, _ ->
                    if (id == "c") {
                        lookup2Started.countDown()
                        try {
                            gate2.await(5, TimeUnit.SECONDS)
                        } finally {
                            lookup2Done.countDown()
                        }
                    }
                    readyLookup(app)
                }
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue2.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition { player2.prepareQueueBlendItems.size == 1 }
                awaitCondition { lookup2Started.count == 0L }
                queue2.clear()
                awaitCondition { queue2.snapshot().ids.isEmpty() }
                assertNull(player2.currentMediaItem)
                assertFalse(player2.isPlaying)
                assertFalse(player2.transitionActive)
                gate2.countDown()
                assertTrue(lookup2Done.await(5, TimeUnit.SECONDS))
                awaitMainIdle()
                assertTrue(player2.beginQueueBlendCalls.isEmpty())
            } finally {
                gate2.countDown()
                player2.notifyPlaying(false)
                runBlocking { queue2.close().join() }
            }
        }

    @Test
    fun queueBlendDuplicateStartCancelsFirstAttemptAndInstallsSecondQueue() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val e = track("e", File(root, "e.mp3").apply { writeBytes(byteArrayOf(5)) })
            val f = track("f", File(root, "f.mp3").apply { writeBytes(byteArrayOf(6)) })
            val gate = CountDownLatch(1)
            val lookupStarted = CountDownLatch(1)
            val lookupDone = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
            try {
                awaitCueReady(app)
                queue.gainLookupOverride = { id, _ ->
                    when (id) {
                        "c" -> {
                            lookupStarted.countDown()
                            try {
                                gate.await(5, TimeUnit.SECONDS)
                            } finally {
                                lookupDone.countDown()
                            }
                            readyLookup(app)
                        }
                        "e" -> PlaybackGainLookup.Ready(
                            GainTarget(-3f, -1f, GainSource.MEASURED, true),
                            null,
                        )
                        else -> readyLookup(app)
                    }
                }
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d, e, f),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition { player.prepareQueueBlendItems.size == 1 }
                awaitCondition { lookupStarted.count == 0L }
                assertTrue(player.beginQueueBlendCalls.isEmpty())
                // A second start while the first blend is pending cancels it and wins.
                queue.start(
                    listOf(e, f),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition { player.currentMediaItem?.mediaId == "e" }
                assertEquals(listOf("e", "f"), queue.snapshot().ids)
                assertEquals(0, queue.snapshot().current)
                assertTrue(queue.snapshot().mixActive)
                assertFalse(player.transitionActive)
                assertTrue(player.itemIds().none { it == "a" || it == "b" || it == "c" })
                assertTrue(player.beginQueueBlendCalls.isEmpty())
                gate.countDown()
                assertTrue(lookupDone.await(5, TimeUnit.SECONDS))
                awaitMainIdle()
                assertTrue(player.beginQueueBlendCalls.isEmpty())
                assertEquals(listOf("e", "f"), queue.snapshot().ids)
                assertEquals(0, queue.snapshot().current)
                assertEquals("e", player.currentMediaItem?.mediaId)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun queueBlendPersistenceAndRestoreRepresentNewQueueAtIndexZero() =
        withMixApp(started = true) { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val gate = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
            queue.gainLookupOverride = { id, _ ->
                if (id == "c") gate.await(5, TimeUnit.SECONDS)
                readyLookup(app)
            }
            app.library.state.value =
                LibraryState(
                    tracks = listOf(a, b, c, d),
                    playlists = listOf(mixPlaylist(mixEnabled = false)),
                )
            queue.start(
                listOf(c, d),
                0,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
                mixOverride = true,
            )
            awaitCondition { player.prepareQueueBlendItems.size == 1 }
            // Interrupt while the blend is still pending; persistence must already be the new
            // queue at index 0 with no trace of the outgoing track.
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
            gate.countDown()
            val queuePrefs = app.getSharedPreferences("playback_queue")
            assertEquals("[\"c\",\"d\"]", queuePrefs.getString("ids", ""))
            assertEquals(0, queuePrefs.getInt("cursor", -1))
            assertTrue(queuePrefs.getBoolean("mix_override", false))
            val positionPrefs = app.getSharedPreferences("playback_position")
            assertEquals(0, positionPrefs.getInt("cursor", -1))
            assertEquals(0L, positionPrefs.getLong("position", -1L))

            val restoredPlayer = MixTestPlayer()
            val restored = PlaybackQueue(app, restoredPlayer)
            try {
                awaitCondition {
                    restored.snapshot().ids == listOf("c", "d") &&
                        restoredPlayer.currentMediaItem?.mediaId == "c"
                }
                assertEquals(0, restored.snapshot().current)
                assertTrue(restored.snapshot().mixActive)
                assertTrue(restored.mixOverride)
                assertTrue(restoredPlayer.itemIds().none { it == "a" || it == "b" })
            } finally {
                restoredPlayer.notifyPlaying(false)
                runBlocking { restored.close().join() }
            }
        }

    @Test
    fun mixQueuePreparedTrueMixDoesNotBlockQuickOrManualMix() =
        withMixApp(mixAnalyses = mapOf("a.mp3" to analysis(), "b.mp3" to analysis())) { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            for (manual in listOf(false, true)) {
                val player =
                    MixTestPlayer().apply {
                        durationMs = 60_000L
                        uiStateListener = { app.crossfadeState.value = it }
                    }
                val queue =
                    startQueue(
                        app,
                        player,
                        listOf(a, b),
                        crossfadeSeconds = 4,
                        sourcePlaylistId = 1L,
                        playlists = listOf(mixPlaylist()),
                    )
                try {
                    awaitCondition {
                        app.cachedMixAnalysis("a") != null && app.cachedMixAnalysis("b") != null
                    }
                    player.position = 30_000L
                    player.notifyPlaying(true)
                    awaitCondition { player.prepareTrueMixCalls.get() > 0 }
                    awaitCondition { app.cueState.value.trueMixPlanAvailable }
                    awaitCondition { app.cueState.value.status == CueStatus.READY }
                    assertNotNull(player.preparedMixPlan)
                    assertTrue(queue.canMixNow())
                    if (manual) {
                        assertTrue(queue.mixNextNow())
                    } else {
                        assertTrue(queue.attemptQuickMixNext())
                    }
                    assertEquals(listOf(4_000L), player.beginMixCrossfadeCalls.toList())
                    assertTrue(player.beginCrossfadeCalls.isEmpty())
                    assertEquals(0, player.hardSkipCalls.get())
                    assertNull(player.preparedMixPlan)
                    assertTrue(player.cancelCrossfadeCalls.get() >= 1)
                    assertFalse(app.cueState.value.trueMixPlanAvailable)
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun preparedTrueMixPreloadsNextGainOnRefreshAndWindowPreserveThenQuickMixStarts() =
        withMixApp(mixAnalyses = mapOf("a.mp3" to analysis(), "b.mp3" to analysis())) {
            app,
            platform,
            root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            var lookupReady = false
            val player =
                MixTestPlayer().apply {
                    durationMs = 60_000L
                    uiStateListener = { app.crossfadeState.value = it }
                }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b),
                    crossfadeSeconds = 4,
                    sourcePlaylistId = 1L,
                    playlists = listOf(mixPlaylist()),
                ) { _, q ->
                    q.gainLookupOverride = { id, _ ->
                        if (id == "b" && !lookupReady) PlaybackGainLookup.NotReady
                        else readyLookup(app)
                    }
                }
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING &&
                        platform.logs.any { it.contains("next gain not ready id=b") }
                }
                awaitCondition {
                    app.cachedMixAnalysis("a") != null && app.cachedMixAnalysis("b") != null
                }
                player.position = 30_000L
                player.notifyPlaying(true)
                awaitCondition { player.prepareTrueMixCalls.get() > 0 }
                awaitCondition { app.cueState.value.trueMixPlanAvailable }
                assertNotNull(player.preparedMixPlan)
                assertEquals(CueStatus.PREPARING, app.cueState.value.status)

                // A gain refresh while the true mix is merely prepared must resolve the next
                // gain and show READY instead of deferring forever.
                lookupReady = true
                queue.onGainDataChanged("b")
                awaitCondition {
                    app.cueState.value.status == CueStatus.READY &&
                        platform.logs.any { it.contains("next gain ready id=b") }
                }
                assertNotNull(player.preparedMixPlan)

                // Make the target unresolved again, then let a playback-state event retry it.
                lookupReady = false
                queue.onGainDataChanged("b")
                awaitCondition {
                    app.cueState.value.status == CueStatus.PREPARING &&
                        platform.logs.count { it.contains("next gain not ready id=b") } >= 2
                }
                val startsBeforeEvents =
                    platform.logs.count { it.contains("next gain preload start id=b") }
                lookupReady = true
                player.fireEvents(Player.EVENT_PLAYBACK_STATE_CHANGED)
                awaitCondition {
                    app.cueState.value.status == CueStatus.READY &&
                        platform.logs.count { it.contains("next gain preload start id=b") } >
                            startsBeforeEvents
                }
                awaitMainIdle()
                assertNotNull(player.preparedMixPlan)

                // Make the target unresolved again, then refresh through window preservation.
                lookupReady = false
                queue.onGainDataChanged("b")
                awaitCondition {
                    app.cueState.value.status == CueStatus.PREPARING &&
                        platform.logs.count { it.contains("next gain not ready id=b") } >= 3
                }
                awaitMainIdle()
                val startsBeforeWindow =
                    platform.logs.count { it.contains("next gain preload start id=b") }
                lookupReady = true
                preserveWindow(queue)
                awaitCondition {
                    app.cueState.value.status == CueStatus.READY &&
                        platform.logs.count { it.contains("next gain preload start id=b") } >
                            startsBeforeWindow
                }
                assertNotNull(player.preparedMixPlan)
                assertTrue(app.cueState.value.trueMixPlanAvailable)

                assertTrue(queue.attemptQuickMixNext())
                assertEquals(listOf(4_000L), player.beginMixCrossfadeCalls.toList())
                assertTrue(player.beginCrossfadeCalls.isEmpty())
                assertEquals(0, player.hardSkipCalls.get())
                assertNull(player.preparedMixPlan)
                assertTrue(platform.logs.any { it.contains("quick mix start mode=immediate") })
                assertFalse(app.cueState.value.trueMixPlanAvailable)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun windowMaintenanceChangingNextInvalidatesPreparedMixConsistently() =
        withMixApp(mixAnalyses = mapOf("a.mp3" to analysis(), "b.mp3" to analysis())) {
            app,
            platform,
            root ->
            val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) }
            val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) }
            val cFile = File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) }
            val a = track("a", aFile)
            val b = track("b", bFile)
            val c = track("c", cFile)
            val player = MixTestPlayer().apply { durationMs = 60_000L }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b),
                    crossfadeSeconds = 4,
                    sourcePlaylistId = 1L,
                    playlists = listOf(mixPlaylist()),
                )
            try {
                awaitCueReady(app)
                awaitCondition {
                    app.cachedMixAnalysis("a") != null && app.cachedMixAnalysis("b") != null
                }
                player.position = 30_000L
                player.notifyPlaying(true)
                awaitCondition {
                    player.prepareTrueMixCalls.get() > 0 &&
                        app.cueState.value.trueMixPlanAvailable
                }
                assertNotNull(player.preparedMixPlan)
                val cancelsBefore = player.cancelCrossfadeCalls.get()

                app.library.state.value =
                    app.library.state.value.copy(tracks = listOf(a, b, c))
                setQueueIdsAndPath(queue, listOf("a", "c"), listOf(0, 1))
                preserveWindow(queue)

                assertNull(player.preparedMixPlan)
                assertFalse(app.cueState.value.trueMixPlanAvailable)
                assertTrue(player.cancelCrossfadeCalls.get() > cancelsBefore)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun maintenancePlaylistChangedCallbackInvalidatesPreparedMixBothSides() =
        withMixApp(mixAnalyses = mapOf("a.mp3" to analysis(), "b.mp3" to analysis())) {
            app,
            platform,
            root ->
            val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) }
            val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) }
            val cFile = File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) }
            val a = track("a", aFile)
            val b = track("b", bFile)
            val c = track("c", cFile)
            val player = MixTestPlayer().apply { durationMs = 60_000L }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b),
                    crossfadeSeconds = 4,
                    sourcePlaylistId = 1L,
                    playlists = listOf(mixPlaylist()),
                )
            try {
                awaitCueReady(app)
                awaitCondition {
                    app.cachedMixAnalysis("a") != null && app.cachedMixAnalysis("b") != null
                }
                player.position = 30_000L
                player.notifyPlaying(true)
                awaitCondition {
                    player.prepareTrueMixCalls.get() > 0 &&
                        app.cueState.value.trueMixPlanAvailable
                }
                assertNotNull(player.preparedMixPlan)
                val cancelsBefore = player.cancelCrossfadeCalls.get()

                app.library.state.value =
                    app.library.state.value.copy(tracks = listOf(a, b, c))
                setQueueIdsAndPath(queue, listOf("a", "c"), listOf(0, 1))
                player.firePlaylistChanged()

                assertNull(player.preparedMixPlan)
                assertFalse(app.cueState.value.trueMixPlanAvailable)
                assertTrue(player.cancelCrossfadeCalls.get() > cancelsBefore)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun moodAppendDefersWhileTrueMixPreparedAndPreservesPlan() =
        withMixApp(mixAnalyses = mapOf("a.mp3" to analysis(), "b.mp3" to analysis())) {
            app,
            platform,
            root ->
            val aFile = File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) }
            val bFile = File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) }
            val a = track("a", aFile)
            val b = track("b", bFile)
            val candidates =
                (1..4).map { i ->
                    track("c$i", File(root, "c$i.mp3").apply { writeBytes(byteArrayOf(9)) })
                }
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            app.changeCrossfadeSeconds(4)
            app.library.state.value =
                LibraryState(tracks = listOf(a, b) + candidates, playlists = listOf(mixPlaylist()))
            val player = MixTestPlayer().apply { durationMs = 60_000L }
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
                awaitCueReady(app)
                awaitCondition {
                    app.cachedMixAnalysis("a") != null && app.cachedMixAnalysis("b") != null
                }
                player.position = 30_000L
                player.notifyPlaying(true)
                awaitCondition {
                    player.prepareTrueMixCalls.get() > 0 &&
                        app.cueState.value.trueMixPlanAvailable
                }
                assertNotNull(player.preparedMixPlan)
                val idsBefore = queue.snapshot().ids

                app.changeMoodContinuationMode(MoodContinuationMode.ALWAYS)
                queue.continueMoodNow()
                delay(250)
                assertEquals(0, queue.moodContinuation.value.appendedCount)
                assertEquals(idsBefore, queue.snapshot().ids)
                assertNotNull(player.preparedMixPlan)
                assertTrue(app.cueState.value.trueMixPlanAvailable)

                // Once the prepared mix hands off/clears, mood continuation can append again.
                assertTrue(queue.attemptQuickMixNext())
                assertFalse(app.cueState.value.trueMixPlanAvailable)
                assertTrue(player.finishTransitionNow())
                queue.continueMoodNow()
                awaitCondition {
                    !queue.moodContinuation.value.busy &&
                        queue.moodContinuation.value.appendedCount > 0
                }
                assertTrue(queue.snapshot().ids.size > idsBefore.size)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun quickMixWaitsForNextEngineReadinessAndStartsWhenReady() = withMixApp { app, platform, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val player = MixTestPlayer().apply { nextCuePrepared = false }
        val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
        try {
            awaitCondition {
                app.cueState.value.nextTrackId == "b" &&
                    platform.logs.any { it.contains("next gain ready id=b") }
            }
            assertEquals(CueStatus.PREPARING, app.cueState.value.status)
            assertTrue(queue.canMixNow())
            assertTrue(queue.attemptQuickMixNext())
            assertTrue(player.beginCrossfadeCalls.isEmpty())
            assertTrue(player.beginMixCrossfadeCalls.isEmpty())
            player.publishNextCueReady(true)
            awaitCondition { player.beginMixCrossfadeCalls.size == 1 }
            assertEquals(listOf(4_000L), player.beginMixCrossfadeCalls.toList())
            assertTrue(player.beginCrossfadeCalls.isEmpty())
            assertEquals(0, player.hardSkipCalls.get())
            assertEquals("a", player.currentMediaItem?.mediaId)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun quickMixReadinessTimeoutFallsBackToHardSkip() = withMixApp { app, platform, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val player = MixTestPlayer().apply { nextCuePrepared = false }
        val queue =
            startQueue(
                app,
                player,
                listOf(a, b),
                crossfadeSeconds = 4,
                userMixWaitMs = 200L,
            )
        try {
            awaitCondition {
                app.cueState.value.nextTrackId == "b" &&
                    platform.logs.any { it.contains("next gain ready id=b") }
            }
            assertTrue(queue.attemptQuickMixNext())
            awaitCondition(timeoutMs = 2_000L) { player.hardSkipCalls.get() == 1 }
            assertTrue(player.beginCrossfadeCalls.isEmpty())
            assertTrue(player.beginMixCrossfadeCalls.isEmpty())
            assertEquals("b", player.currentMediaItem?.mediaId)
            assertTrue(platform.logs.any { it.contains("quick_next_cue_not_ready") })
            assertEquals(1, player.retryNextCueCalls.get())
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun manualMixReadinessTimeoutFallsBackToHardSkip() = withMixApp { app, platform, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val player = MixTestPlayer().apply { nextCuePrepared = false }
        val queue =
            startQueue(
                app,
                player,
                listOf(a, b),
                crossfadeSeconds = 4,
                userMixWaitMs = 200L,
            )
        try {
            awaitCondition {
                app.cueState.value.nextTrackId == "b" &&
                    platform.logs.any { it.contains("next gain ready id=b") }
            }
            assertTrue(queue.mixNextNow())
            awaitCondition(timeoutMs = 2_000L) { player.hardSkipCalls.get() == 1 }
            assertTrue(player.beginCrossfadeCalls.isEmpty())
            assertTrue(player.beginMixCrossfadeCalls.isEmpty())
            assertEquals("b", player.currentMediaItem?.mediaId)
            assertTrue(platform.logs.any { it.contains("manual_cue_not_ready") })
            assertEquals(1, player.retryNextCueCalls.get())
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun userMixWaitUsesLongerBudgetThanAutoSchedulerAndSecondTapCancels() =
        withMixApp { app, platform, root ->
            assertEquals(8_000L, DEFAULT_USER_MIX_READY_WAIT_MS)
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val gate = CountDownLatch(1)
            val player =
                MixTestPlayer().apply { uiStateListener = { app.crossfadeState.value = it } }
            val queue =
                startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                    q.gainLookupOverride = gatedLookup(app, "b", gate)
                }
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(queue.mixNextNow())
                assertTrue(queue.isMixInteractionPending())
                // Default user wait is 8 s; still pending after the auto scheduler's 750 ms.
                delay(900)
                assertEquals(0, player.hardSkipCalls.get())
                assertTrue(queue.isMixInteractionPending())
                assertEquals("a", player.currentMediaItem?.mediaId)
                assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                // Second tap (or Next) cancels the pending wait and hard-skips immediately.
                assertTrue(queue.mixNextNow())
                assertEquals(1, player.hardSkipCalls.get())
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertTrue(
                    platform.logs.any { it.contains("manual mix pending cancelled") }
                )
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun autoSchedulerGainWaitRemainsBoundedAt750ms() = withMixApp { app, platform, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val gate = CountDownLatch(1)
        val player = MixTestPlayer().apply { durationMs = 20_000L }
        val queue =
            startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { app, q ->
                q.gainLookupOverride = gatedLookup(app, "b", gate)
            }
        try {
            awaitCondition {
                app.cueState.value.nextTrackId == "b" &&
                    platform.logs.any { it.contains("next gain preload start id=b") }
            }
            val logsBefore = platform.logs.size
            player.position = 16_000L
            val startedNs = System.nanoTime()
            player.notifyPlaying(true)
            awaitCondition(timeoutMs = 3_000L) {
                platform.logs.drop(logsBefore).any {
                    it.contains("next gain not ready after up to 750ms")
                }
            }
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            assertTrue("auto scheduler waited only ${elapsedMs}ms", elapsedMs >= 700L)
            assertTrue("auto scheduler wait too long: ${elapsedMs}ms", elapsedMs < 2_500L)
            assertTrue(player.beginCrossfadeCalls.isEmpty())
            assertTrue(player.beginMixCrossfadeCalls.isEmpty())
            assertEquals(0, player.hardSkipCalls.get())
            assertEquals("a", player.currentMediaItem?.mediaId)
        } finally {
            gate.countDown()
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun retryNextCueRecoversStalledCueForQuickAndManualMix() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            listOf(false, true).forEach { manual ->
                val player =
                    MixTestPlayer().apply {
                        nextCuePrepared = false
                        retryNextCueResult = true
                        retryNextCueOnCall = { publishNextCueReady(true) }
                    }
                val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
                val logsBefore = platform.logs.size
                try {
                    awaitCondition {
                        app.cueState.value.nextTrackId == "b" &&
                            platform.logs.any { it.contains("next gain ready id=b") }
                    }
                    assertTrue(if (manual) queue.mixNextNow() else queue.attemptQuickMixNext())
                    awaitCondition { player.beginMixCrossfadeCalls.size == 1 }
                    assertTrue(player.beginCrossfadeCalls.isEmpty())
                    assertEquals(0, player.hardSkipCalls.get())
                    assertEquals(1, player.retryNextCueCalls.get())
                    assertTrue(
                        platform.logs.drop(logsBefore).any {
                            it.contains("next cue retry next=b armed=true")
                        }
                    )
                    assertEquals("a", player.currentMediaItem?.mediaId)
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun quickMixPendingReadinessCancelsOnPauseEditAndDuplicateNext() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })

            val pausePlayer = MixTestPlayer().apply { nextCuePrepared = false }
            val pauseLogsBefore = platform.logs.size
            val pauseQueue = startQueue(app, pausePlayer, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        platform.logs.drop(pauseLogsBefore).any {
                            it.contains("next gain ready id=b")
                        }
                }
                assertTrue(pauseQueue.attemptQuickMixNext())
                pausePlayer.pause()
                awaitCondition {
                    platform.logs.any { it.contains("mix interaction cancelled reason=paused") }
                }
                assertEquals(0, pausePlayer.hardSkipCalls.get())
                assertTrue(pausePlayer.beginCrossfadeCalls.isEmpty())
                assertTrue(pausePlayer.beginMixCrossfadeCalls.isEmpty())
            } finally {
                pausePlayer.notifyPlaying(false)
                runBlocking { pauseQueue.close().join() }
            }

            val editPlayer = MixTestPlayer().apply { nextCuePrepared = false }
            val editLogsBefore = platform.logs.size
            val editQueue = startQueue(app, editPlayer, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        platform.logs.drop(editLogsBefore).any {
                            it.contains("next gain ready id=b")
                        }
                }
                assertTrue(editQueue.attemptQuickMixNext())
                app.library.state.value =
                    app.library.state.value.copy(tracks = app.library.state.value.tracks + c)
                editQueue.addNext(c)
                awaitCondition { app.cueState.value.nextTrackId == "c" }
                editPlayer.publishNextCueReady(true)
                awaitMainIdle()
                assertEquals(0, editPlayer.hardSkipCalls.get())
                assertTrue(editPlayer.beginCrossfadeCalls.isEmpty())
                assertTrue(editPlayer.beginMixCrossfadeCalls.isEmpty())
                assertTrue(editQueue.canMixNow())
            } finally {
                editPlayer.notifyPlaying(false)
                runBlocking { editQueue.close().join() }
            }

            val dupPlayer = MixTestPlayer().apply { nextCuePrepared = false }
            val dupLogsBefore = platform.logs.size
            val dupQueue = startQueue(app, dupPlayer, listOf(a, b, c), crossfadeSeconds = 4)
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        platform.logs.drop(dupLogsBefore).any {
                            it.contains("next gain ready id=b")
                        }
                }
                assertTrue(dupQueue.attemptQuickMixNext())
                assertTrue(dupPlayer.beginCrossfadeCalls.isEmpty())
                // Second Next during the pending wait hard-skips deterministically like Mix.
                assertTrue(dupQueue.attemptQuickMixNext())
                dupPlayer.publishNextCueReady(true)
                awaitMainIdle()
                assertEquals(1, dupPlayer.hardSkipCalls.get())
                assertEquals("b", dupPlayer.currentMediaItem?.mediaId)
                assertTrue(dupPlayer.beginCrossfadeCalls.isEmpty())
                assertTrue(dupPlayer.beginMixCrossfadeCalls.isEmpty())
                assertTrue(dupQueue.canMixNow())

                // Manual mix second tap during the same readiness wait hard-skips deterministically.
                val manualPlayer = MixTestPlayer().apply { nextCuePrepared = false }
                val manualLogsBefore = platform.logs.size
                val manualQueue = startQueue(app, manualPlayer, listOf(a, b, c), crossfadeSeconds = 4)
                try {
                    awaitCondition {
                        app.cueState.value.nextTrackId == "b" &&
                            platform.logs.drop(manualLogsBefore).any {
                                it.contains("next gain ready id=b")
                            }
                    }
                    assertTrue(manualQueue.mixNextNow())
                    assertFalse(manualQueue.canMixNow())
                    assertTrue(manualQueue.mixNextNow())
                    assertEquals(1, manualPlayer.hardSkipCalls.get())
                    assertTrue(manualPlayer.beginMixCrossfadeCalls.isEmpty())
                    assertTrue(
                        platform.logs.any { it.contains("manual mix pending cancelled") }
                    )
                } finally {
                    manualPlayer.notifyPlaying(false)
                    runBlocking { manualQueue.close().join() }
                }
            } finally {
                dupPlayer.notifyPlaying(false)
                runBlocking { dupQueue.close().join() }
            }
        }

    @Test
    fun cueStateTransitionsOnNextReadyCallbackAndInvalidations() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player = MixTestPlayer().apply { nextCuePrepared = false }
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING &&
                        platform.logs.any { it.contains("next gain ready id=b") }
                }
                player.publishNextCueReady(true)
                assertEquals(CueStatus.READY, app.cueState.value.status)

                player.fireError()
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
                player.fireNextCueChanged()
                assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
                queue.onGainDataChanged()
                awaitCueReady(app)

                player.nextCuePrepared = false
                player.fireSeekDiscontinuity()
                awaitCondition { app.cueState.value.status == CueStatus.PREPARING }
                player.publishNextCueReady(true)
                assertEquals(CueStatus.READY, app.cueState.value.status)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun cueStateCallbackStaysUnavailableOnDesktop() = withMixApp(desktop = true) { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val player = MixTestPlayer().apply { nextCuePrepared = false }
        val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
        try {
            player.publishNextCueReady(true)
            assertEquals(CueStatus.UNAVAILABLE, app.cueState.value.status)
            assertNull(app.cueState.value.nextTrackId)
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun handoffRecoversDeferredGainAndPreloadsNewNextOnce() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val lookups = CopyOnWriteArrayList<String>()
            val player =
                MixTestPlayer().apply { uiStateListener = { app.crossfadeState.value = it } }
            val queue =
                startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4) { appRef, q ->
                    q.gainLookupOverride = { id, _ ->
                        lookups.add(id)
                        readyLookup(appRef)
                    }
                }
            try {
                awaitCueReady(app)
                assertEquals("b", app.cueState.value.nextTrackId)
                assertEquals(0, lookups.count { it == "c" })
                assertTrue(queue.mixNextNow())
                assertTrue(player.transitionActive)
                queue.onGainDataChanged()
                assertTrue(
                    platform.logs.any { it.contains("refresh deferred (transition busy)") }
                )
                assertTrue(queue.mixNextNow())
                awaitCondition { player.currentMediaItem?.mediaId == "b" }
                awaitCondition {
                    app.cueState.value.nextTrackId == "c" &&
                        app.cueState.value.status == CueStatus.READY
                }
                awaitCondition {
                    platform.logs.any { it.contains("next gain ready id=c") } &&
                        platform.logs.any { it.contains("apply gain handoff resolved id=b") }
                }
                assertEquals(1, lookups.count { it == "c" })
                assertFalse(player.transitionActive)
                assertEquals(CrossfadeUiState.IDLE, app.crossfadeState.value)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun normalQueueFadeZeroExplicitNextMixesWithManualFallback() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val nextPlayer = MixTestPlayer()
            val nextQueue = startQueue(app, nextPlayer, listOf(a, b), crossfadeSeconds = 0)
            try {
                awaitCueReady(app)
                assertTrue("explicit Next must mix even with auto crossfade disabled", nextQueue.attemptQuickMixNext())
                assertEquals(listOf(8_000L), nextPlayer.beginMixCrossfadeCalls.toList())
                assertTrue(nextPlayer.beginCrossfadeCalls.isEmpty())
                assertEquals(0, nextPlayer.hardSkipCalls.get())
            } finally {
                nextPlayer.notifyPlaying(false)
                runBlocking { nextQueue.close().join() }
            }

            val manualPlayer = MixTestPlayer()
            val manualQueue = startQueue(app, manualPlayer, listOf(a, b), crossfadeSeconds = 0)
            try {
                awaitCueReady(app)
                assertTrue(manualQueue.canMixNow())
                assertTrue(manualQueue.mixNextNow())
                assertEquals(listOf(8_000L), manualPlayer.beginMixCrossfadeCalls.toList())
                assertTrue(manualPlayer.beginCrossfadeCalls.isEmpty())
                assertEquals(0, manualPlayer.hardSkipCalls.get())
            } finally {
                manualPlayer.notifyPlaying(false)
                runBlocking { manualQueue.close().join() }
            }
        }

    @Test
    fun engineNextReportedAsPlaylistChangedReconcilesCursorWindowAndCue() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                assertEquals("b", app.cueState.value.nextTrackId)
                assertTrue(
                    player.engineNext(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                )
                awaitCondition {
                    queue.snapshot().current == 1 &&
                        player.itemIds() == listOf("a", "b", "c")
                }
                awaitCondition {
                    app.cueState.value.nextTrackId == "c" &&
                        app.cueState.value.status == CueStatus.READY
                }
                assertFalse(app.cueState.value.nextTrackId == "b")
                assertEquals("b", player.currentMediaItem?.mediaId)

                // A following Next request must advance from B to C, not restart B.
                assertTrue(player.engineNext(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK))
                awaitCondition { queue.snapshot().current == 2 }
                assertEquals("c", player.currentMediaItem?.mediaId)
                awaitCondition { player.itemIds() == listOf("b", "c") }
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun engineNextPlaylistChangedReconcilesAdjacentDuplicateOccurrence() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, a, b), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                assertEquals(0, queue.snapshot().current)
                assertTrue(
                    player.engineNext(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                )
                awaitCondition {
                    queue.snapshot().current == 1 &&
                        player.currentMediaItem?.mediaId == "a"
                }
                assertEquals(1, player.currentMediaItemIndex)
                assertEquals("a", player.currentMediaItem?.mediaId)
                assertEquals("a", player.itemIds()[0])
                assertEquals("a", player.itemIds()[1])
                assertTrue(player.itemIds().contains("b"))

                assertTrue(
                    player.engineNext(Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                )
                awaitCondition {
                    queue.snapshot().current == 2 &&
                        player.currentMediaItem?.mediaId == "b"
                }
                assertEquals("b", player.currentMediaItem?.mediaId)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun singleTrackRepeatAllOccurrenceAdvanceReconcilesCursorWithoutStop() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val player = MixTestPlayer()
            app.changeMoodContinuationMode(MoodContinuationMode.OFF)
            app.changeCrossfadeSeconds(4)
            app.library.state.value = LibraryState(tracks = listOf(a))
            val queue = PlaybackQueue(app, player)
            try {
                queue.awaitRestore()
                queue.start(
                    listOf(a),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_ALL,
                    persistMode = false,
                )
                awaitCondition { queue.snapshot().current == 0 }
                assertTrue(player.itemIds().all { it == "a" })
                repeat(5) { step ->
                    assertTrue(
                        "single-track repeat-all engine advance $step must keep looping",
                        player.engineNext(
                            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED
                        ),
                    )
                    awaitMainIdle()
                    awaitCondition {
                        player.currentMediaItem?.mediaId == "a" &&
                            queue.snapshot().current == 0 &&
                            player.playbackState != Player.STATE_ENDED
                    }
                    assertTrue(player.itemIds().all { it == "a" })
                    assertTrue(player.currentMediaItemIndex in player.itemIds().indices)
                }
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun cueNeverShowsCurrentTrackAsNextAfterEngineHardSkip() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                assertEquals("b", app.cueState.value.nextTrackId)
                player.hardSkipToNext()
                awaitCondition {
                    queue.snapshot().current == 1 &&
                        player.itemIds() == listOf("a", "b", "c") &&
                        app.cueState.value.nextTrackId == "c" &&
                        app.cueState.value.status == CueStatus.READY
                }
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertEquals("c", app.cueState.value.nextTrackId)
                assertTrue(app.cueState.value.nextTrackId != player.currentMediaItem?.mediaId)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun engineSeekAndAutoTransitionsStillAdvanceCursorAndCue() =
        withMixApp { app, _, root ->
            val reasons =
                listOf(
                    Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
                    Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
                )
            reasons.forEach { reason ->
                val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
                val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
                val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
                val player = MixTestPlayer()
                val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
                try {
                    awaitCueReady(app)
                    assertTrue(player.engineNext(reason))
                    awaitCondition {
                        queue.snapshot().current == 1 &&
                            player.itemIds() == listOf("a", "b", "c")
                    }
                    awaitCondition {
                        app.cueState.value.nextTrackId == "c" &&
                            app.cueState.value.status == CueStatus.READY
                    }
                    assertEquals("b", player.currentMediaItem?.mediaId)
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun queueBlendAppliesToStartWithMoodContinuation() = withMixApp { app, _, root ->
        val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
        val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
        val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
        val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
        val player =
            MixTestPlayer().apply { uiStateListener = { app.crossfadeState.value = it } }
        val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
        try {
            awaitCueReady(app)
            queue.gainLookupOverride = queueBlendGainLookup(app, "c", -6f)
            app.library.state.value =
                LibraryState(
                    tracks = listOf(a, b, c, d),
                    playlists = listOf(mixPlaylist(mixEnabled = true)),
                )
            assertTrue(
                queue.startWithMoodContinuation(
                    listOf(c, d),
                    0,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                    mixOverride = false,
                )
            )
            awaitCondition { player.beginQueueBlendCalls.size == 1 }
            assertEquals(listOf("c", "d"), queue.snapshot().ids)
            assertEquals(0, queue.snapshot().current)
            player.completeQueueBlendHandoff()
            awaitCondition { player.currentMediaItem?.mediaId == "c" }
            assertEquals(0, queue.snapshot().current)
            assertEquals(listOf("c", "d"), queue.snapshot().ids)
            assertTrue(player.queueBlendActive.not())
        } finally {
            player.notifyPlaying(false)
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun interactionStateFlowPublishesPendingRunningIdleAndRevisions() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val states = CopyOnWriteArrayList<PlaybackInteractionState>()
            val collector = app.scope.launch { app.playbackInteraction.collect { states.add(it) } }
            val gate = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue =
                startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { appRef, q ->
                    q.gainLookupOverride = gatedLookup(appRef, "b", gate)
                }
            try {
                delay(30)
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                val revisionBefore = app.queueRevision.value
                assertTrue(queue.attemptQuickMixNext())
                awaitCondition {
                    val state = queue.interactionState.value
                    state is PlaybackInteractionState.Pending &&
                        state.kind == PlaybackInteractionKind.QUICK_MIX_NEXT &&
                        state.outgoingId == "a" &&
                        state.incomingId == "b" &&
                        state.deadlineMs > System.currentTimeMillis()
                }
                assertTrue(app.queueRevision.value > revisionBefore)
                assertEquals(app.playbackInteraction.value, queue.interactionState.value)
                gate.countDown()
                awaitCondition { queue.interactionState.value.isRunning }
                assertEquals(app.playbackInteraction.value, queue.interactionState.value)
                assertTrue(player.finishTransitionNow())
                awaitCondition {
                    queue.interactionState.value == PlaybackInteractionState.Idle
                }
                assertEquals(app.playbackInteraction.value, queue.interactionState.value)
                assertTrue(states.any { it is PlaybackInteractionState.Pending })
                assertTrue(states.any { it is PlaybackInteractionState.Running })
                assertTrue(states.last() == PlaybackInteractionState.Idle)
            } finally {
                gate.countDown()
                collector.cancel()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun pendingRetryFalseErrorResolvesPromptlyWithoutWaitingFullWindow() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player =
                MixTestPlayer().apply {
                    nextCuePrepared = false
                    retryNextCueResult = false
                    nextCueDiagnosticsValue =
                        NextCueDiagnostics(
                            issue = NextCueIssue.ERROR,
                            reason = "error",
                            retryable = true,
                            attempt = 1,
                        )
                }
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.FAILED
                }
                assertTrue(queue.attemptQuickMixNext())
                awaitCondition(timeoutMs = 1_500L) {
                    player.hardSkipCalls.get() == 1 &&
                        queue.interactionState.value.isFailed
                }
                assertTrue(
                    platform.logs.any { it.contains("quick mix fallback reason=error") }
                )
                val failed = queue.interactionState.value
                assertTrue(failed is PlaybackInteractionState.Failed)
                assertEquals("error", (failed as PlaybackInteractionState.Failed).reason)
                assertEquals(1, player.retryNextCueCalls.get())
                assertEquals("b", player.currentMediaItem?.mediaId)
                assertTrue(player.beginCrossfadeCalls.isEmpty())
                assertTrue(player.beginMixCrossfadeCalls.isEmpty())
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun settingsChangeDuringPendingResolvesDeterministicallyWithoutSilentCancel() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val cases =
                listOf(
                    "crossfade" to { app.changeCrossfadeSeconds(6) },
                    "automix" to { app.changeAutomixMaxTempoPercent(8) },
                )
            cases.forEach { (name, changeSetting) ->
                val gate = CountDownLatch(1)
                val player = MixTestPlayer()
                val playlists =
                    if (name == "automix") listOf(mixPlaylist(mixEnabled = true)) else emptyList()
                val queue =
                    startQueue(
                        app,
                        player,
                        listOf(a, b),
                        crossfadeSeconds = 4,
                        sourcePlaylistId = if (name == "automix") 1L else null,
                        playlists = playlists,
                    ) { appRef, q ->
                        q.gainLookupOverride = gatedLookup(appRef, "b", gate)
                    }
                val logsBefore = platform.logs.size
                try {
                    if (name == "automix") {
                        assertTrue(queue.isMixQueueActive())
                    }
                    awaitCondition {
                        app.cueState.value.nextTrackId == "b" &&
                            app.cueState.value.status == CueStatus.PREPARING
                    }
                    assertTrue(queue.attemptQuickMixNext())
                    awaitCondition { queue.interactionState.value.isPending }
                    changeSetting()
                    awaitCondition(timeoutMs = 1_500L) {
                        player.hardSkipCalls.get() == 1 &&
                            queue.interactionState.value is PlaybackInteractionState.Failed
                    }
                    assertTrue(
                        platform.logs.drop(logsBefore).any {
                            it.contains("mix interaction settings changed")
                        }
                    )
                    assertTrue(
                        platform.logs.drop(logsBefore).any {
                            it.contains("fallback reason=settings_changed")
                        }
                    )
                    val failed = queue.interactionState.value
                    assertTrue(failed is PlaybackInteractionState.Failed)
                    assertEquals("settings_changed", (failed as PlaybackInteractionState.Failed).reason)
                    assertTrue(player.beginCrossfadeCalls.isEmpty())
                    assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                } finally {
                    gate.countDown()
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun externalEntryDuringPendingCancelsWithoutHardSkippingExternal() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val gate = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue =
                startQueue(app, player, listOf(a, b), crossfadeSeconds = 4) { appRef, q ->
                    q.gainLookupOverride = gatedLookup(appRef, "b", gate)
                }
            val logsBefore = platform.logs.size
            try {
                awaitCondition {
                    app.cueState.value.nextTrackId == "b" &&
                        app.cueState.value.status == CueStatus.PREPARING
                }
                assertTrue(queue.attemptQuickMixNext())
                awaitCondition { queue.interactionState.value.isPending }
                // External playback takes over; the early-returning transition listener path
                // must still cancel the pending command immediately with no skip.
                player.externalMode = true
                player.fireSeekDiscontinuity()
                awaitCondition {
                    platform.logs.drop(logsBefore).any {
                        it.contains("mix interaction cancelled reason=external")
                    }
                }
                awaitCondition { queue.interactionState.value == PlaybackInteractionState.Idle }
                assertEquals(0, player.hardSkipCalls.get())
                assertEquals("a", player.currentMediaItem?.mediaId)
                assertTrue(player.beginCrossfadeCalls.isEmpty())
                assertTrue(player.beginMixCrossfadeCalls.isEmpty())
                gate.countDown()
                delay(100)
                assertEquals(0, player.hardSkipCalls.get())
                assertFalse(queue.interactionState.value.isFailed)
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun cueDiagnosticsExposeFailedAndEndedAndReadyResets() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                player.publishNextCueReady(false)
                awaitCondition { app.cueState.value.status == CueStatus.PREPARING }

                player.nextCueDiagnosticsValue =
                    NextCueDiagnostics(NextCueIssue.ERROR, "error", true, 1)
                player.fireNextCueChanged()
                awaitCondition { app.cueState.value.status == CueStatus.FAILED }
                val failed = app.cueState.value
                assertTrue(failed.isAvailable)
                assertTrue(failed.isFailed)
                assertTrue(failed.needsRetry)
                assertEquals("error", failed.reason)
                assertTrue(failed.retryable)
                assertEquals(1, failed.attempt)
                assertEquals("b", failed.nextTrackId)

                player.nextCueDiagnosticsValue =
                    NextCueDiagnostics(NextCueIssue.ENDED, "ended", true, 1)
                player.fireNextCueChanged()
                awaitCondition { app.cueState.value.status == CueStatus.FAILED }
                assertEquals("ended", app.cueState.value.reason)

                player.nextCueDiagnosticsValue =
                    NextCueDiagnostics(NextCueIssue.RETRY_LIMIT, "retry_limit", true, 2)
                player.fireNextCueChanged()
                awaitCondition { app.cueState.value.status == CueStatus.FAILED }
                assertEquals("retry_limit", app.cueState.value.reason)
                assertEquals(2, app.cueState.value.attempt)

                player.nextCueDiagnosticsValue = NextCueDiagnostics()
                player.publishNextCueReady(true)
                awaitCondition { app.cueState.value.status == CueStatus.READY }
                assertEquals(null, app.cueState.value.reason)
                assertFalse(app.cueState.value.retryable)
                assertFalse(app.cueState.value.needsRetry)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun cuePreparingTimesOutToStalledAndRetryResetsState() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player = MixTestPlayer().apply { nextCuePrepared = false }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b),
                    crossfadeSeconds = 4,
                    cueStallTimeoutMs = 200,
                )
            try {
                awaitCondition(timeoutMs = 2_000L) {
                    app.cueState.value.status == CueStatus.STALLED
                }
                val stalled = app.cueState.value
                assertTrue(stalled.isAvailable)
                assertTrue(stalled.isStalled)
                assertTrue(stalled.needsRetry)
                assertEquals("timeout", stalled.reason)
                assertTrue(stalled.retryable)

                player.retryNextCueResult = true
                player.retryNextCueOnCall = { player.nextCuePrepared = true }
                assertTrue(queue.attemptQuickMixNext())
                awaitCondition(timeoutMs = 2_000L) {
                    queue.interactionState.value.isRunning
                }
                awaitCondition { app.cueState.value.status == CueStatus.READY }
                assertEquals(1, player.retryNextCueCalls.get())
                assertFalse(app.cueState.value.needsRetry)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun windowLookaheadSupportsFiftyRapidEngineAdvancesBeyondOldSixteenItemBoundary() =
        withMixApp { app, _, root ->
            val tracks =
                (0 until 80).map { index ->
                    track(
                        "t$index",
                        File(root, "t$index.mp3").apply { writeBytes(byteArrayOf((index + 1).toByte())) },
                    )
                }
            val player = MixTestPlayer()
            val queue = startQueue(app, player, tracks, crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                val windowIds = player.itemIds()
                assertEquals("window must be bounded to the raised lookahead", 64, windowIds.size)
                assertEquals("t0", windowIds.first())
                assertEquals("t0", player.currentMediaItem?.mediaId)

                // Model fifty rapid Next transitions before the asynchronous slide can run.
                repeat(50) {
                    assertTrue(
                        "rapid engine advance $it must have a windowed target",
                        player.engineNext(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO),
                    )
                }
                awaitCondition { queue.snapshot().current == 50 }
                val snapshot = queue.snapshot()
                assertEquals("t50", snapshot.ids[snapshot.current])
                awaitCondition { app.cueState.value.nextTrackId == "t51" }
                awaitCondition { player.itemIds().size in 2..64 }
                assertTrue(player.itemIds().contains("t51"))
                assertEquals("t50", player.currentMediaItem?.mediaId)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun windowLookaheadSequentialSkipsSlideAcrossWindowsBeyondOldBoundary() =
        withMixApp { app, _, root ->
            val tracks =
                (0 until 100).map { index ->
                    track(
                        "t$index",
                        File(root, "t$index.mp3").apply { writeBytes(byteArrayOf((index + 1).toByte())) },
                    )
                }
            val player = MixTestPlayer()
            val queue = startQueue(app, player, tracks, crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                repeat(70) { step ->
                    player.hardSkipToNext()
                    awaitCondition { queue.snapshot().current == step + 1 }
                    preserveWindow(queue)
                    assertEquals("t${step + 1}", player.currentMediaItem?.mediaId)
                }
                assertEquals("t70", queue.snapshot().ids[queue.snapshot().current])
                assertTrue(player.itemIds().contains("t71"))
                assertTrue(player.itemIds().size in 2..64)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun queueBlendPendingExternalEntryCancelsWithoutInstallingWindowOrPlaying() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val gate = CountDownLatch(1)
            val lookupStarted = CountDownLatch(1)
            val lookupDone = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
            try {
                awaitCueReady(app)
                queue.gainLookupOverride = { id, _ ->
                    if (id == "c") {
                        lookupStarted.countDown()
                        try {
                            gate.await(5, TimeUnit.SECONDS)
                        } finally {
                            lookupDone.countDown()
                        }
                    }
                    readyLookup(app)
                }
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition { player.prepareQueueBlendItems.size == 1 }
                awaitCondition { lookupStarted.count == 0L }
                assertTrue(player.beginQueueBlendCalls.isEmpty())
                val itemsBefore = player.itemIds()
                val currentBefore = player.currentMediaItem?.mediaId
                val setCallsBefore = player.setMediaItemsCalls.size
                val playCallsBefore = player.playCalls.get()
                val logsBefore = platform.logs.size

                player.externalMode = true
                queue.onExternalPlaybackEntered()
                awaitCondition {
                    platform.logs.drop(logsBefore).any {
                        it.contains("queue blend cancelled reason=external")
                    }
                }
                gate.countDown()
                assertTrue(lookupDone.await(5, TimeUnit.SECONDS))
                awaitMainIdle()
                delay(100)

                assertEquals(itemsBefore, player.itemIds())
                assertEquals(currentBefore, player.currentMediaItem?.mediaId)
                assertEquals(setCallsBefore, player.setMediaItemsCalls.size)
                assertEquals(playCallsBefore, player.playCalls.get())
                assertTrue(player.beginQueueBlendCalls.isEmpty())
                assertTrue(player.externalMode)
                assertFalse(player.queueBlendActive)
                assertEquals(false, getQueueField(queue, "queueBlendPending"))
                assertEquals(false, getQueueField(queue, "queueBlendActive"))
                assertEquals(false, getQueueField(queue, "pendingQueueBlendHandoff"))
                assertNull(getQueueField(queue, "queueBlendOutgoingId"))
                assertNull(getQueueField(queue, "queueBlendIncomingId"))
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun queueBlendFallbackAbortsWhenExternalModeOwnsEngine() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val gate = CountDownLatch(1)
            val lookupStarted = CountDownLatch(1)
            val lookupDone = CountDownLatch(1)
            val player = MixTestPlayer()
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 8)
            try {
                awaitCueReady(app)
                queue.gainLookupOverride = { id, _ ->
                    if (id == "c") {
                        lookupStarted.countDown()
                        try {
                            gate.await(5, TimeUnit.SECONDS)
                        } finally {
                            lookupDone.countDown()
                        }
                    }
                    readyLookup(app)
                }
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                queue.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition { player.prepareQueueBlendItems.size == 1 }
                awaitCondition { lookupStarted.count == 0L }
                val itemsBefore = player.itemIds()
                val currentBefore = player.currentMediaItem?.mediaId
                val setCallsBefore = player.setMediaItemsCalls.size
                val playCallsBefore = player.playCalls.get()
                val logsBefore = platform.logs.size

                // External mode is already authoritative when the pending blend job wakes.
                player.externalMode = true
                gate.countDown()
                assertTrue(lookupDone.await(5, TimeUnit.SECONDS))
                awaitCondition {
                    platform.logs.drop(logsBefore).any {
                        it.contains("queue blend fallback reason=external") &&
                            it.contains("aborted external")
                    }
                }
                awaitMainIdle()
                delay(100)

                assertEquals(itemsBefore, player.itemIds())
                assertEquals(currentBefore, player.currentMediaItem?.mediaId)
                assertEquals(setCallsBefore, player.setMediaItemsCalls.size)
                assertEquals(playCallsBefore, player.playCalls.get())
                assertTrue(player.beginQueueBlendCalls.isEmpty())
                assertTrue(player.externalMode)
                assertFalse(player.queueBlendActive)
                assertEquals(false, getQueueField(queue, "queueBlendPending"))
                assertEquals(false, getQueueField(queue, "queueBlendActive"))
            } finally {
                gate.countDown()
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun externalCleanupResetsStaleTransitionFlagsAndRestoresScheduler() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val player = MixTestPlayer().apply { durationMs = 20_000L }
            val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                resetStaleTransitionBookkeeping(queue)
                assertTrue(invokeQueueBoolean(queue, "transitionBusy"))
                assertTrue(invokeQueueBoolean(queue, "crossfadeActive"))

                player.externalMode = true
                queue.onExternalPlaybackEntered()
                assertTransitionFlagsCleared(queue)
                assertTrue(player.externalMode)

                // External exit: the scheduler must schedule normally, not skip on stale flags.
                player.externalMode = false
                val logsBefore = platform.logs.size
                player.position = 16_000L
                player.notifyPlaying(true)
                awaitCondition(timeoutMs = 3_000L) {
                    player.beginCrossfadeCalls.isNotEmpty() ||
                        player.beginMixCrossfadeCalls.isNotEmpty()
                }
                assertTrue(player.beginCrossfadeCalls.isNotEmpty())
                assertTrue(
                    platform.logs.drop(logsBefore).none {
                        it.contains("schedule skip reason=mix_interaction") ||
                            it.contains("schedule skip reason=queue_blend")
                    }
                )
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun externalCleanupRestoresQuickMixAndQueueBlendBehavior() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val quickPlayer = MixTestPlayer()
            val quickQueue = startQueue(app, quickPlayer, listOf(a, b, c), crossfadeSeconds = 4)
            try {
                awaitCueReady(app)
                resetStaleTransitionBookkeeping(quickQueue)
                quickPlayer.externalMode = true
                quickQueue.onExternalPlaybackEntered()
                assertTransitionFlagsCleared(quickQueue)
                quickPlayer.externalMode = false
                quickPlayer.notifyPlaying(true)
                assertTrue(quickQueue.attemptQuickMixNext())
                awaitCondition(timeoutMs = 3_000L) {
                    quickPlayer.beginMixCrossfadeCalls.isNotEmpty() ||
                        quickPlayer.beginCrossfadeCalls.isNotEmpty()
                }
                awaitCondition(timeoutMs = 3_000L) {
                    quickQueue.interactionState.value.isRunning
                }
            } finally {
                quickPlayer.notifyPlaying(false)
                runBlocking { quickQueue.close().join() }
            }

            val blendPlayer = MixTestPlayer()
            val blendQueue = startQueue(app, blendPlayer, listOf(a, b), crossfadeSeconds = 8)
            try {
                awaitCueReady(app)
                resetStaleTransitionBookkeeping(blendQueue)
                blendPlayer.externalMode = true
                blendQueue.onExternalPlaybackEntered()
                assertTransitionFlagsCleared(blendQueue)
                blendPlayer.externalMode = false
                blendPlayer.notifyPlaying(true)
                blendQueue.gainLookupOverride = queueBlendGainLookup(app, "c", -5f)
                app.library.state.value =
                    LibraryState(
                        tracks = listOf(a, b, c, d),
                        playlists = listOf(mixPlaylist(mixEnabled = true)),
                    )
                blendQueue.start(
                    listOf(c, d),
                    0,
                    PlaybackOrder.ORDERED,
                    Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId = 1L,
                )
                awaitCondition(timeoutMs = 3_000L) {
                    blendPlayer.beginQueueBlendCalls.size == 1
                }
                assertTrue(blendPlayer.queueBlendActive)
                assertEquals("c", blendPlayer.beginQueueBlendCalls.single().window.first().mediaId)
            } finally {
                blendPlayer.notifyPlaying(false)
                runBlocking { blendQueue.close().join() }
            }
        }

    @Test
    fun failedInteractionStateClearsOnPauseSeekEditAndCancelReset() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val cases =
                listOf(
                    "pause" to { _: PlaybackQueue, p: MixTestPlayer -> p.notifyPlaying(false) },
                    "seek" to { _: PlaybackQueue, p: MixTestPlayer -> p.fireSeekDiscontinuity() },
                    "edit" to { q: PlaybackQueue, _: MixTestPlayer -> q.addNext(d) },
                    "cancel_reset" to { _: PlaybackQueue, _: MixTestPlayer ->
                        app.changeCrossfadeSeconds(6)
                    },
                )
            cases.forEach { (name, trigger) ->
                val player =
                    MixTestPlayer().apply {
                        nextCuePrepared = false
                        retryNextCueResult = false
                        nextCueDiagnosticsValue =
                            NextCueDiagnostics(
                                issue = NextCueIssue.ERROR,
                                reason = "error",
                                retryable = true,
                                attempt = 1,
                            )
                    }
                val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
                try {
                    awaitCondition {
                        app.cueState.value.nextTrackId == "b" &&
                            app.cueState.value.status == CueStatus.FAILED
                    }
                    assertTrue(queue.attemptQuickMixNext())
                    awaitCondition(timeoutMs = 1_500L) {
                        player.hardSkipCalls.get() == 1 &&
                            queue.interactionState.value.isFailed
                    }
                    val revisionBefore = app.queueRevision.value
                    val logsBefore = platform.logs.size
                    trigger(queue, player)
                    awaitCondition {
                        queue.interactionState.value == PlaybackInteractionState.Idle
                    }
                    assertTrue(
                        "$name: stale Failed must reset with a new revision and reset log",
                        app.queueRevision.value > revisionBefore &&
                            platform.logs.drop(logsBefore).any {
                                it.contains("interaction state reset reason=")
                            },
                    )
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun runningInteractionStateClearsOnPauseSeekEditExternalAndClear() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val cases =
                listOf(
                    "pause" to { q: PlaybackQueue, p: MixTestPlayer -> p.notifyPlaying(false) },
                    "seek" to { _: PlaybackQueue, p: MixTestPlayer -> p.fireSeekDiscontinuity() },
                    "edit" to { q: PlaybackQueue, _: MixTestPlayer -> q.addNext(d) },
                    "external" to { _: PlaybackQueue, p: MixTestPlayer ->
                        p.externalMode = true
                        p.fireSeekDiscontinuity()
                    },
                    "clear" to { q: PlaybackQueue, _: MixTestPlayer -> q.clear() },
                )
            cases.forEach { (name, trigger) ->
                val player = MixTestPlayer()
                val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
                try {
                    awaitCueReady(app)
                    assertTrue("$name: quick mix should start", queue.attemptQuickMixNext())
                    awaitCondition { queue.interactionState.value.isRunning }
                    val revisionBefore = app.queueRevision.value
                    trigger(queue, player)
                    awaitCondition { queue.interactionState.value == PlaybackInteractionState.Idle }
                    assertTrue(
                        "$name: clearing Running must publish a new queue revision " +
                            "($revisionBefore -> ${app.queueRevision.value})",
                        app.queueRevision.value > revisionBefore,
                    )
                    assertTrue(
                        "$name: stale running marker must not survive",
                        platform.logs.any { it.contains("interaction state reset reason=") },
                    )
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun failedInteractionStateClearsOnTrackChangeExternalNewInteractionAndClear() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val cases =
                listOf(
                    "track_change",
                    "external",
                    "new_interaction",
                    "clear",
                )
            cases.forEach { name ->
                val player =
                    MixTestPlayer().apply {
                        nextCuePrepared = false
                        retryNextCueResult = false
                        nextCueDiagnosticsValue =
                            NextCueDiagnostics(
                                issue = NextCueIssue.ERROR,
                                reason = "error",
                                retryable = true,
                                attempt = 1,
                            )
                    }
                val queue = startQueue(app, player, listOf(a, b, c), crossfadeSeconds = 4)
                try {
                    awaitCondition {
                        app.cueState.value.nextTrackId == "b" &&
                            app.cueState.value.status == CueStatus.FAILED
                    }
                    assertTrue(queue.attemptQuickMixNext())
                    awaitCondition(timeoutMs = 1_500L) {
                        player.hardSkipCalls.get() == 1 &&
                            queue.interactionState.value.isFailed
                    }
                    assertEquals("b", player.currentMediaItem?.mediaId)
                    val revisionBefore = app.queueRevision.value
                    when (name) {
                        "track_change" -> {
                            player.hardSkipToNext()
                            awaitCondition {
                                queue.snapshot().current == 2 &&
                                    queue.interactionState.value == PlaybackInteractionState.Idle
                            }
                            assertEquals("c", player.currentMediaItem?.mediaId)
                        }
                        "external" -> {
                            player.externalMode = true
                            player.fireSeekDiscontinuity()
                            awaitCondition {
                                queue.interactionState.value == PlaybackInteractionState.Idle
                            }
                        }
                        "new_interaction" -> {
                            player.nextCueDiagnosticsValue = NextCueDiagnostics()
                            player.nextCuePrepared = true
                            player.fireNextCueChanged()
                            awaitCondition {
                                app.cueState.value.nextTrackId == "c" &&
                                    app.cueState.value.status == CueStatus.READY
                            }
                            assertTrue(queue.attemptQuickMixNext())
                            awaitCondition {
                                val state = queue.interactionState.value
                                state != PlaybackInteractionState.Idle && !state.isFailed
                            }
                            assertFalse(queue.interactionState.value.isFailed)
                        }
                        "clear" -> {
                            queue.clear()
                            awaitCondition {
                                queue.interactionState.value == PlaybackInteractionState.Idle
                            }
                        }
                    }
                    assertTrue(
                        "$name: stale Failed must publish a new queue revision " +
                            "($revisionBefore -> ${app.queueRevision.value})",
                        app.queueRevision.value > revisionBefore,
                    )
                } finally {
                    player.notifyPlaying(false)
                    runBlocking { queue.close().join() }
                }
            }
        }

    @Test
    fun regressionConsecutiveManualMixHandoffsKeepNextCueReadyAndMixAvailable() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val player =
                MixTestPlayer().apply {
                    durationMs = 20_000L
                    uiStateListener = { app.crossfadeState.value = it }
                }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b, c, d),
                    crossfadeSeconds = 4,
                    sourcePlaylistId = 1L,
                    playlists = listOf(mixPlaylist()),
                )
            val cycles = listOf(Triple("a", "b", "c"), Triple("b", "c", "d"))
            try {
                awaitCueReady(app)
                cycles.forEachIndexed { index, (expectedCurrent, expectedIncoming, expectedNext) ->
                    val beforeLogs = platform.logs.size
                    assertTrue(
                        "cycle${index + 1}: canMixNow should be true before mix " +
                            "current=${player.currentMediaItem?.mediaId} " +
                            "queue=${queue.snapshot()} cue=${app.cueState.value} " +
                            "interaction=${queue.interactionState.value}",
                        queue.canMixNow(),
                    )
                    assertTrue(
                        "cycle${index + 1}: mixNextNow should start a new mix " +
                            "current=${player.currentMediaItem?.mediaId} " +
                            "queue=${queue.snapshot()} cue=${app.cueState.value}",
                        queue.mixNextNow(),
                    )
                    assertEquals(
                        "cycle${index + 1}: expected a new beginMixCrossfade call " +
                            "calls=${player.beginMixCrossfadeCalls} " +
                            "hardSkips=${player.hardSkipCalls.get()} " +
                            "logs=${platform.logs.drop(beforeLogs)}",
                        index + 1,
                        player.beginMixCrossfadeCalls.size,
                    )
                    assertTrue("cycle${index + 1}: mix transition must be active", player.transitionActive)
                    assertEquals(expectedCurrent, player.currentMediaItem?.mediaId)
                    player.completeAutomaticMixHandoff()
                    awaitCondition {
                        player.currentMediaItem?.mediaId == expectedIncoming &&
                            queue.snapshot().current == index + 1
                    }
                    val crossfadeAfter = app.crossfadeState.value
                    assertFalse(
                        "cycle${index + 1}: handoff state must be visually idle: $crossfadeAfter",
                        crossfadeAfter.visible,
                    )
                    assertEquals(
                        "cycle${index + 1}: handoff state phase must be IDLE: $crossfadeAfter",
                        CrossfadePhase.IDLE,
                        crossfadeAfter.phase,
                    )
                    assertFalse(
                        "cycle${index + 1}: handoff must clear pendingCrossfadeHandoff",
                        getQueueField(queue, "pendingCrossfadeHandoff") as Boolean,
                    )
                    assertTrue(
                        "cycle${index + 1}: after automatic handoff the next mix must remain " +
                            "available (canMixNow=false means the metadata-bearing idle " +
                            "CrossfadeUiState is treated as an active transition). " +
                            "current=${player.currentMediaItem?.mediaId} " +
                            "queue=${queue.snapshot()} cue=${app.cueState.value} " +
                            "crossfade=$crossfadeAfter " +
                            "prepared=${getQueueField(queue, "preparedTrueMix")} " +
                            "interactionMixActive=${getQueueField(queue, "interactionMixActive")} " +
                            "interaction=${queue.interactionState.value} " +
                            "logs=${platform.logs.drop(beforeLogs)}",
                        queue.canMixNow(),
                    )
                    try {
                        awaitCondition {
                            app.cueState.value.nextTrackId == expectedNext &&
                                app.cueState.value.status == CueStatus.READY
                        }
                    } catch (t: Throwable) {
                        throw AssertionError(
                            "cycle${index + 1}: next cue did not reach READY after handoff " +
                                "(expected next=$expectedNext): cue=${app.cueState.value} " +
                                "crossfade=$crossfadeAfter " +
                                "queue=${queue.snapshot()} " +
                                "logs=${platform.logs.drop(beforeLogs)}",
                            t,
                        )
                    }
                    assertEquals(PlaybackInteractionState.Idle, queue.interactionState.value)
                    assertFalse(queue.isMixInteractionPending())
                    assertFalse(player.transitionActive)
                }
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun regressionSecondMixNowAfterAutomaticHandoffMustMixNotHardSkipAndThirdRecovers() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val player =
                MixTestPlayer().apply {
                    durationMs = 20_000L
                    uiStateListener = { app.crossfadeState.value = it }
                }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b, c, d),
                    crossfadeSeconds = 4,
                    sourcePlaylistId = 1L,
                    playlists = listOf(mixPlaylist()),
                )
            try {
                awaitCueReady(app)
                assertTrue(queue.mixNextNow())
                assertEquals(1, player.beginMixCrossfadeCalls.size)
                player.completeAutomaticMixHandoff()
                awaitCondition {
                    player.currentMediaItem?.mediaId == "b" && queue.snapshot().current == 1
                }

                val logsBeforeSecond = platform.logs.size
                val crossfadeBeforeSecond = app.crossfadeState.value
                val secondHandled = queue.mixNextNow()
                val secondStarts = player.beginMixCrossfadeCalls.size
                val hardSkipsAfterSecond = player.hardSkipCalls.get()
                val currentAfterSecond = player.currentMediaItem?.mediaId
                val crossfadeAfterSecond = app.crossfadeState.value
                val secondLogs = platform.logs.drop(logsBeforeSecond)

                if (secondStarts != 2) {
                    // Current failure path: the second command is interpreted as a stale
                    // active transition, clears it and hard-skips B->C. The third Mix Now then
                    // works because that skip reset the metadata-bearing idle UI state.
                    awaitCondition {
                        player.currentMediaItem?.mediaId == "c" && queue.snapshot().current == 2
                    }
                    awaitCueReady(app)
                    val thirdHandled = queue.mixNextNow()
                    val thirdStarts = player.beginMixCrossfadeCalls.size
                    val thirdActive = player.transitionActive
                    throw AssertionError(
                        "second Mix Now after A->B handoff must start B->C mix, not hard skip: " +
                            "handled=$secondHandled starts=$secondStarts " +
                            "hardSkips=$hardSkipsAfterSecond current=$currentAfterSecond " +
                            "crossfadeBefore=$crossfadeBeforeSecond " +
                            "crossfadeAfter=$crossfadeAfterSecond " +
                            "thirdHandled=$thirdHandled thirdStarts=$thirdStarts " +
                            "thirdActive=$thirdActive thirdCurrent=${player.currentMediaItem?.mediaId} " +
                            "logs=$secondLogs",
                    )
                }
                assertTrue("second mix must be active", player.transitionActive)
                assertEquals(0, hardSkipsAfterSecond)
                assertEquals("b", currentAfterSecond)
                player.completeAutomaticMixHandoff()
                awaitCondition {
                    player.currentMediaItem?.mediaId == "c" && queue.snapshot().current == 2
                }
                awaitCueReady(app)
                assertTrue("third Mix Now should start C->D", queue.mixNextNow())
                assertEquals(3, player.beginMixCrossfadeCalls.size)
                assertTrue(player.transitionActive)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun regressionHardNextAfterAutomaticHandoffUsesQuickMixNotHardSkip() =
        withMixApp { app, platform, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val c = track("c", File(root, "c.mp3").apply { writeBytes(byteArrayOf(3)) })
            val d = track("d", File(root, "d.mp3").apply { writeBytes(byteArrayOf(4)) })
            val player =
                MixTestPlayer().apply {
                    durationMs = 20_000L
                    uiStateListener = { app.crossfadeState.value = it }
                }
            val queue =
                startQueue(
                    app,
                    player,
                    listOf(a, b, c, d),
                    crossfadeSeconds = 4,
                    sourcePlaylistId = 1L,
                    playlists = listOf(mixPlaylist()),
                )
            try {
                awaitCueReady(app)
                assertTrue(queue.mixNextNow())
                player.completeAutomaticMixHandoff()
                awaitCondition {
                    player.currentMediaItem?.mediaId == "b" && queue.snapshot().current == 1
                }

                val logsBefore = platform.logs.size
                val crossfadeBefore = app.crossfadeState.value
                val handled = queue.attemptQuickMixNext()
                val starts = player.beginMixCrossfadeCalls.size
                val hardSkips = player.hardSkipCalls.get()
                assertTrue(
                    "hard Next after A->B handoff must quick-mix B->C instead of rejecting " +
                        "the metadata-bearing idle state as crossfade_active: " +
                        "handled=$handled starts=$starts hardSkips=$hardSkips " +
                        "current=${player.currentMediaItem?.mediaId} " +
                        "crossfadeBefore=$crossfadeBefore " +
                        "crossfadeNow=${app.crossfadeState.value} " +
                        "logs=${platform.logs.drop(logsBefore)}",
                    handled && starts == 2,
                )
                assertTrue(player.transitionActive)
                assertEquals("b", player.currentMediaItem?.mediaId)
            } finally {
                player.notifyPlaying(false)
                runBlocking { queue.close().join() }
            }
        }

    @Test
    fun failedInteractionStateClearsOnClose() =
        withMixApp { app, _, root ->
            val a = track("a", File(root, "a.mp3").apply { writeBytes(byteArrayOf(1)) })
            val b = track("b", File(root, "b.mp3").apply { writeBytes(byteArrayOf(2)) })
            val player =
                MixTestPlayer().apply {
                    nextCuePrepared = false
                    retryNextCueResult = false
                    nextCueDiagnosticsValue =
                        NextCueDiagnostics(
                            issue = NextCueIssue.ERROR,
                            reason = "error",
                            retryable = true,
                            attempt = 1,
                        )
                }
            val queue = startQueue(app, player, listOf(a, b), crossfadeSeconds = 4)
            awaitCondition {
                app.cueState.value.nextTrackId == "b" &&
                    app.cueState.value.status == CueStatus.FAILED
            }
            assertTrue(queue.attemptQuickMixNext())
            awaitCondition(timeoutMs = 1_500L) {
                player.hardSkipCalls.get() == 1 && queue.interactionState.value.isFailed
            }
            runBlocking { queue.close().join() }
            assertEquals(PlaybackInteractionState.Idle, app.playbackInteraction.value)
        }
}

private data class QueueBlendCall(
    val window: List<MediaItem>,
    val index: Int,
    val fadeMs: Long,
    val gainDb: Float?,
    val peak: Float?,
)

private class MixTestPlayer : Player {
    private val listeners = CopyOnWriteArrayList<Player.Listener>()
    @Volatile private var nextCueChangedListener: (() -> Unit)? = null
    private val items = mutableListOf<MediaItem>()
    private var index = 0
    private var playing = false
    private var ready = false
    private var whenReady = false
    private var buffering = false
    private var state = Player.STATE_IDLE
    @Volatile var durationMs = 180_000L
    @Volatile var position = 0L
    @Volatile var speedValue = 1f
    @Volatile var externalMode = false
    @Volatile var nextCuePrepared = true
    @Volatile var nextCueDiagnosticsValue = NextCueDiagnostics()
    @Volatile var retryNextCueResult = false
    @Volatile var retryNextCueOnCall: (() -> Unit)? = null
    @Volatile var acceptBeginCrossfade = true
    @Volatile var acceptBeginMixCrossfade = true
    @Volatile var acceptPrepareTrueMix = true
    @Volatile var finishTransitionResult = true
    @Volatile var failFinishAfterAdvance = false
    @Volatile var transitionActive = false
    @Volatile var preparedMixPlan: MixTransitionPlan? = null
    @Volatile var uiStateListener: ((CrossfadeUiState) -> Unit)? = null
    @Volatile var attachedQueue: PlaybackQueue? = null
    @Volatile var trueCrossfade = true
    @Volatile var acceptPrepareQueueBlend = true
    @Volatile var acceptBeginQueueBlend = true
    @Volatile var throwOnBeginQueueBlend = false
    @Volatile var queueBlendPreparedReady = true
    @Volatile var queueBlendPreparedItem: MediaItem? = null
    @Volatile var queueBlendActive = false
    @Volatile var queueBlendWindow: List<MediaItem> = emptyList()
    @Volatile var queueBlendIndex = 0
    @Volatile var incomingGainDb: Float? = null
    @Volatile var incomingGainPeak: Float? = null
    val prepareQueueBlendItems = CopyOnWriteArrayList<MediaItem>()
    val beginQueueBlendCalls = CopyOnWriteArrayList<QueueBlendCall>()
    val nextTrackGainCalls = CopyOnWriteArrayList<Float?>()
    val nextTrackReplayGainCalls = CopyOnWriteArrayList<Pair<Float?, Float?>>()
    val trackGainCalls = CopyOnWriteArrayList<Float?>()
    val beginCrossfadeCalls = CopyOnWriteArrayList<Long>()
    val beginMixCrossfadeCalls = CopyOnWriteArrayList<Long>()
    val finishTransitionCalls = AtomicInteger()
    val hardSkipCalls = AtomicInteger()
    val prepareTrueMixCalls = AtomicInteger()
    val beginTrueMixCalls = AtomicInteger()
    val cancelCrossfadeCalls = AtomicInteger()
    val retryNextCueCalls = AtomicInteger()
    val setMediaItemsCalls = CopyOnWriteArrayList<List<String>>()
    val playCalls = AtomicInteger()

    override val isPlaying: Boolean
        get() = playing && ready && !buffering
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
    override val playbackParameters: PlaybackParameters
        get() = PlaybackParameters(speedValue)
    override var repeatMode = Player.REPEAT_MODE_OFF
    override var volume = 1f
    override val supportsTrueCrossfade: Boolean
        get() = trueCrossfade

    fun itemIds(): List<String> = items.map { it.mediaId }

    override fun prepare() {
        ready = true
        if (state == Player.STATE_IDLE) state = Player.STATE_READY
    }

    override fun play() {
        playCalls.incrementAndGet()
        ready = true
        playing = true
        whenReady = true
        buffering = false
        state = Player.STATE_READY
    }

    override fun pause() {
        val wasPlaying = isPlaying
        playing = false
        whenReady = false
        buffering = false
        if (wasPlaying) {
            listeners.toList().forEach { it.onIsPlayingChanged(false) }
        }
    }

    override fun stop() {
        playing = false
        whenReady = false
        buffering = false
        transitionActive = false
        queueBlendActive = false
        queueBlendPreparedItem = null
        queueBlendWindow = emptyList()
        queueBlendIndex = 0
        state = Player.STATE_IDLE
    }

    override fun seekTo(position: Long) {
        this.position = position
    }

    override fun seekToDefaultPosition() {
        position = 0L
    }

    override fun seekToPreviousMediaItem() = Unit
    override fun seekToNextMediaItem() = Unit
    override fun hardSkipToNext() {
        hardSkipCalls.incrementAndGet()
        val target = index + 1
        if (target !in items.indices) {
            if (transitionActive || preparedMixPlan != null) cancelCrossfade()
            return
        }
        if (transitionActive || preparedMixPlan != null) cancelCrossfade()
        val oldIndex = index
        val oldItem = currentMediaItem
        val oldPosition = position
        index = target
        position = 0L
        val newItem = currentMediaItem
        listeners.toList().forEach {
            it.onPositionDiscontinuity(
                Player.PositionInfo(oldIndex, oldItem, oldPosition),
                Player.PositionInfo(index, newItem, 0L),
                Player.DISCONTINUITY_REASON_SEEK,
            )
        }
        listeners.toList().forEach {
            it.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        }
        listeners.toList().forEach {
            it.onEvents(
                this,
                Player.Events(
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                ),
            )
        }
    }

    fun engineNext(reason: Int): Boolean {
        val target = index + 1
        if (target !in items.indices) return false
        index = target
        position = 0L
        val newItem = currentMediaItem
        listeners.toList().forEach { it.onMediaItemTransition(newItem, reason) }
        return true
    }

    override fun setPlaybackSpeed(speed: Float) {
        speedValue = speed
    }

    override fun isCommandAvailable(command: Int) = false

    private fun publishUi(phase: CrossfadePhase, fadeMs: Long, kind: CrossfadeTransitionKind) {
        val incomingItem =
            if (queueBlendActive) queueBlendWindow.getOrNull(queueBlendIndex)
            else items.getOrNull(index + 1)
        val state =
            CrossfadeUiState(
                active = phase == CrossfadePhase.CROSSFADING || phase == CrossfadePhase.HANDOFF,
                phase = phase,
                progress = if (phase == CrossfadePhase.HANDOFF) 1f else 0f,
                fadeMs = fadeMs.toInt(),
                outgoingId = currentMediaItem?.mediaId.orEmpty(),
                incomingId = incomingItem?.mediaId.orEmpty(),
                outgoingTitle = currentMediaItem?.title.orEmpty(),
                incomingTitle = incomingItem?.title.orEmpty(),
                outgoingGain = if (phase == CrossfadePhase.HANDOFF) 0f else 1f,
                incomingGain = if (phase == CrossfadePhase.HANDOFF) 1f else 0f,
                kind = kind,
            )
        uiStateListener?.invoke(state)
    }

    private fun startTimedTransition(fadeMs: Long, kind: CrossfadeTransitionKind): Boolean {
        preparedMixPlan = null
        transitionActive = true
        publishUi(CrossfadePhase.CROSSFADING, fadeMs, kind)
        return true
    }

    override fun setTrackReplayGain(gainDb: Float?, peak: Float?) {
        trackGainCalls.add(gainDb)
    }

    override fun setTrackGain(gainDb: Float?) {
        trackGainCalls.add(gainDb)
    }

    override fun setNextTrackGain(gainDb: Float?) {
        nextTrackGainCalls.add(gainDb)
        if (queueBlendPreparedItem != null && gainDb != null) incomingGainDb = gainDb
    }

    override fun setNextTrackReplayGain(gainDb: Float?, peak: Float?) {
        nextTrackReplayGainCalls.add(gainDb to peak)
        if (queueBlendPreparedItem != null && gainDb != null) {
            incomingGainDb = gainDb
            incomingGainPeak = peak
        }
    }

    override fun prepareQueueBlend(item: MediaItem, gainDb: Float?, peak: Float?): Boolean {
        prepareQueueBlendItems.add(item)
        if (!acceptPrepareQueueBlend) return false
        if (queueBlendActive) return false
        queueBlendPreparedItem = item
        if (gainDb != null) incomingGainDb = gainDb
        if (peak != null) incomingGainPeak = peak
        return true
    }

    override fun isQueueBlendPrepared(itemId: String): Boolean =
        queueBlendPreparedItem?.mediaId == itemId && queueBlendPreparedReady

    override fun beginQueueBlend(
        window: List<MediaItem>,
        index: Int,
        fadeMs: Long,
        gainDb: Float?,
        peak: Float?,
    ): Boolean {
        beginQueueBlendCalls.add(QueueBlendCall(window, index, fadeMs, gainDb, peak))
        if (throwOnBeginQueueBlend) throw IllegalStateException("queue blend begin error")
        if (!acceptBeginQueueBlend) return false
        val prepared = queueBlendPreparedItem ?: return false
        if (prepared.mediaId != window.getOrNull(index)?.mediaId) return false
        if (!queueBlendPreparedReady) return false
        queueBlendWindow = window
        queueBlendIndex = index
        queueBlendActive = true
        transitionActive = true
        preparedMixPlan = null
        if (gainDb != null) incomingGainDb = gainDb
        if (peak != null) incomingGainPeak = peak
        publishUi(CrossfadePhase.CROSSFADING, fadeMs, CrossfadeTransitionKind.MIX)
        return true
    }

    fun completeQueueBlendHandoff(throwAfterAdvance: Boolean = false) {
        if (!queueBlendActive) return
        val oldIndex = index
        val oldItem = currentMediaItem
        val oldPosition = position
        items.clear()
        items.addAll(queueBlendWindow)
        index = queueBlendIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        position = 0L
        transitionActive = false
        queueBlendActive = false
        queueBlendPreparedItem = null
        val newItem = currentMediaItem
        listeners.toList().forEach { it.onCrossfadeHandoff(newItem) }
        listeners.toList().forEach {
            it.onPositionDiscontinuity(
                Player.PositionInfo(oldIndex, oldItem, oldPosition),
                Player.PositionInfo(index, newItem, 0L),
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            )
        }
        listeners.toList().forEach {
            it.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
        if (throwAfterAdvance) throw IllegalStateException("queue blend partial handoff failure")
        publishUi(CrossfadePhase.IDLE, 0L, CrossfadeTransitionKind.CROSSFADE)
        listeners.toList().forEach {
            it.onEvents(
                this,
                Player.Events(
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                ),
            )
        }
    }

    override fun beginCrossfade(fadeMs: Long): Boolean {
        beginCrossfadeCalls.add(fadeMs)
        if (!acceptBeginCrossfade) return false
        return startTimedTransition(fadeMs, CrossfadeTransitionKind.CROSSFADE)
    }

    override fun beginMixCrossfade(fadeMs: Long): Boolean {
        beginMixCrossfadeCalls.add(fadeMs)
        if (!acceptBeginMixCrossfade) return false
        return startTimedTransition(fadeMs, CrossfadeTransitionKind.MIX)
    }

    override fun prepareTrueMix(plan: MixTransitionPlan): Boolean {
        prepareTrueMixCalls.incrementAndGet()
        if (!acceptPrepareTrueMix) return false
        preparedMixPlan = plan
        return true
    }

    override fun hasPreparedMix(plan: MixTransitionPlan?): Boolean {
        val prepared = preparedMixPlan ?: return false
        return plan == null || prepared == plan
    }

    override fun beginTrueMix(plan: MixTransitionPlan): Boolean {
        beginTrueMixCalls.incrementAndGet()
        return false
    }

    override fun finishTransitionNow(): Boolean {
        finishTransitionCalls.incrementAndGet()
        if (!finishTransitionResult || !transitionActive) return false
        if (queueBlendActive) {
            completeQueueBlendHandoff(throwAfterAdvance = failFinishAfterAdvance)
            return true
        }
        val target = index + 1
        if (target !in items.indices) return false
        val oldIndex = index
        val oldItem = currentMediaItem
        val oldPosition = position
        index = target
        position = 0L
        transitionActive = false
        preparedMixPlan = null
        val newItem = currentMediaItem
        listeners.toList().forEach { it.onCrossfadeHandoff(newItem) }
        listeners.toList().forEach {
            it.onPositionDiscontinuity(
                Player.PositionInfo(oldIndex, oldItem, oldPosition),
                Player.PositionInfo(index, newItem, 0L),
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            )
        }
        listeners.toList().forEach {
            it.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
        if (failFinishAfterAdvance) throw IllegalStateException("partial finish failure")
        publishUi(CrossfadePhase.IDLE, 0L, CrossfadeTransitionKind.CROSSFADE)
        listeners.toList().forEach {
            it.onEvents(
                this,
                Player.Events(
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                ),
            )
        }
        return true
    }

    fun completeAutomaticMixHandoff() {
        if (queueBlendActive) {
            completeQueueBlendHandoff()
            return
        }
        val target = index + 1
        if (target !in items.indices) return
        val oldIndex = index
        val oldItem = currentMediaItem
        val oldPosition = position
        index = target
        position = 0L
        transitionActive = false
        preparedMixPlan = null
        val newItem = currentMediaItem
        listeners.toList().forEach { it.onCrossfadeHandoff(newItem) }
        publishUi(CrossfadePhase.IDLE, 0L, CrossfadeTransitionKind.CROSSFADE)
        listeners.toList().forEach {
            it.onPositionDiscontinuity(
                Player.PositionInfo(oldIndex, oldItem, oldPosition),
                Player.PositionInfo(index, newItem, 0L),
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            )
        }
        listeners.toList().forEach {
            it.onMediaItemTransition(newItem, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }
        listeners.toList().forEach {
            it.onEvents(
                this,
                Player.Events(
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                ),
            )
        }
        val nextId = items.getOrNull(index + 1)?.mediaId
        if (nextId != null) {
            val queue = attachedQueue
            val deadline = System.currentTimeMillis() + 2_000L
            while (queue != null && System.currentTimeMillis() < deadline) {
                val target = getQueueNextGain(queue)
                if (target?.matches(nextId) == true) break
                Thread.sleep(1)
            }
        }
    }

    private fun getQueueNextGain(queue: PlaybackQueue): NextGainTarget? =
        runCatching {
                val field = PlaybackQueue::class.java.getDeclaredField("nextGain")
                field.isAccessible = true
                field.get(queue) as? NextGainTarget
            }
            .getOrNull()

    override fun isNextCuePrepared(): Boolean = nextCuePrepared
    override fun nextCueDiagnostics(): NextCueDiagnostics = nextCueDiagnosticsValue
    override fun retryNextCue(): Boolean {
        retryNextCueCalls.incrementAndGet()
        retryNextCueOnCall?.invoke()
        return retryNextCueResult
    }
    override fun setNextCueChangedListener(listener: (() -> Unit)?) {
        nextCueChangedListener = listener
    }
    override fun isExternalMode(): Boolean = externalMode

    override fun cancelCrossfade() {
        cancelCrossfadeCalls.incrementAndGet()
        val wasActive = transitionActive
        val hadPrepared = preparedMixPlan != null
        val hadQueueBlend = queueBlendActive || queueBlendPreparedItem != null
        transitionActive = false
        preparedMixPlan = null
        queueBlendActive = false
        queueBlendPreparedItem = null
        queueBlendWindow = emptyList()
        queueBlendIndex = 0
        if (wasActive || hadQueueBlend) {
            publishUi(CrossfadePhase.IDLE, 0L, CrossfadeTransitionKind.CROSSFADE)
        } else if (hadPrepared) {
            publishUi(CrossfadePhase.IDLE, 0L, CrossfadeTransitionKind.CROSSFADE)
        }
    }

    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) {
        setMediaItemsCalls.add(items.map { it.mediaId })
        queueBlendActive = false
        queueBlendPreparedItem = null
        queueBlendWindow = emptyList()
        queueBlendIndex = 0
        this.items.clear()
        this.items.addAll(items)
        this.index = index.coerceIn(0, (this.items.size - 1).coerceAtLeast(0))
        this.position = position
    }

    override fun clearMediaItems() {
        queueBlendActive = false
        queueBlendPreparedItem = null
        queueBlendWindow = emptyList()
        queueBlendIndex = 0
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
        buffering = false
        if (value) {
            ready = true
            state = Player.STATE_READY
        }
        listeners.toList().forEach { it.onIsPlayingChanged(value) }
    }

    fun simulateBuffering() {
        buffering = true
        state = Player.STATE_BUFFERING
        listeners.toList().forEach { it.onIsPlayingChanged(false) }
    }

    fun fireSeekDiscontinuity() {
        val item = currentMediaItem
        val old = Player.PositionInfo(index, item, position)
        val new = Player.PositionInfo(index, item, position)
        listeners.toList().forEach {
            it.onPositionDiscontinuity(old, new, Player.DISCONTINUITY_REASON_SEEK)
        }
    }

    fun firePlaylistChanged() {
        val item = currentMediaItem
        listeners.toList().forEach {
            it.onMediaItemTransition(item, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        }
    }

    fun fireError() {
        listeners.toList().forEach {
            it.onPlayerError(PlaybackException(2000, "test_error"))
        }
    }

    fun fireEvents(vararg events: Int) {
        listeners.toList().forEach {
            it.onEvents(this, Player.Events(*events))
        }
    }

    fun fireEvents() {
        fireEvents(Player.EVENT_PLAYBACK_STATE_CHANGED)
    }

    fun publishNextCueReady(value: Boolean) {
        nextCuePrepared = value
        fireNextCueChanged()
    }

    fun fireNextCueChanged() {
        nextCueChangedListener?.invoke()
    }
}

private class MixPlatform(
    override val filesDir: File,
    private val analyses: Map<String, TrackMixAnalysis>,
    override val isDesktop: Boolean,
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "mix-queue-test"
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
    private val preferences = mutableMapOf<String, MixPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { MixPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()
    override val supportsMixAnalysis: Boolean
        get() = analyses.isNotEmpty()
    override fun analyzeMixAnalysis(file: File): TrackMixAnalysis? = analyses[file.name]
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

private class MixPreferences : Preferences {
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
