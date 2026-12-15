package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationCoordinatorTest {
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private fun utcMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
    ): Long =
        GregorianCalendar(utc).apply {
            set(year, month, day, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun rule(
        id: String = "rule-1",
        name: String = "Rule",
        enabled: Boolean = true,
        position: Int = 0,
        trigger: AutomationTriggerKind = AutomationTriggerKind.CAR_CONNECTED,
        daysMask: Int = ALL_DAYS_MASK,
        startMinute: Int? = null,
        endMinute: Int? = null,
        radioUuid: String = "",
        musicSource: AutomationMusicSource = AutomationMusicSource.FAVORITES,
        playlistId: Long? = null,
        shuffle: Boolean = false,
        carPresetKey: String = "",
        action: AutomationActionKind = AutomationActionKind.APPLY_CAR_PROFILE,
    ) =
        AutomationRule(
            id = id,
            name = name,
            enabled = enabled,
            position = position,
            trigger = trigger,
            daysMask = daysMask,
            startMinute = startMinute,
            endMinute = endMinute,
            radioUuid = radioUuid,
            musicSource = musicSource,
            playlistId = playlistId,
            shuffle = shuffle,
            carPresetKey = carPresetKey,
            action = action,
        )

    private fun station(
        uuid: String = "station-1",
        url: String = "https://stream.example/radio",
    ) =
        RadioStation(
            uuid = uuid,
            name = "Station",
            urlResolved = url,
            homepage = "",
            favicon = "",
            tags = "",
            countryCode = "",
            language = "",
            codec = "MP3",
            bitrate = 128,
            hls = false,
            lastCheckOk = true,
            sslError = false,
            clickCount = 0,
            votes = 0,
        )

    private fun track(id: String = "track-1") =
        Track(
            id = id,
            chatId = 1,
            messageId = 1,
            fileId = 1,
            title = id,
            artist = "Artist",
            duration = 120,
            size = 100,
            source = "Source",
            date = 0,
            path = "",
            liked = true,
            available = true,
            inLibrary = true,
        )

    private fun savePodcast(
        app: SpotygramApp,
        showId: String = "show:1",
        episodeId: String = "episode:1",
        audioUrl: String = "https://example.com/$episodeId.mp3",
        played: Boolean = false,
        positionMs: Long = 0L,
        subscribed: Boolean = true,
    ): Pair<PodcastShow, PodcastEpisode> {
        val show =
            PodcastShow(
                id = showId,
                feedUrl = "https://example.com/$showId.xml",
                title = "Show $showId",
                subscribed = subscribed,
            )
        val episode =
            PodcastEpisode(
                id = episodeId,
                showId = showId,
                guid = episodeId,
                title = "Episode $episodeId",
                audioUrl = audioUrl,
                durationMs = 120_000L,
                played = played,
                positionMs = positionMs,
            )
        assertTrue(
            app.library.podcastStore.upsertFeed(
                PodcastFeed(show, listOf(episode)),
                subscribed = subscribed,
            )
        )
        return show to episode
    }

    private fun withApp(block: (SpotygramApp, File) -> Unit) {
        val root = Files.createTempDirectory("mlib-automation-coordinator").toFile()
        val platform = CoordinatorTestPlatform(root)
        val app = SpotygramApp(platform)
        app.library = Library(platform)
        try {
            block(app, root)
        } finally {
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun timePartsMapIsoWeekdayAndMinuteInInjectedZone() {
        val sundayLate = utcMillis(2024, Calendar.JANUARY, 7, 23, 59)
        val utcParts = automationTimeParts(sundayLate, utc)
        assertEquals(7, utcParts.isoDayOfWeek)
        assertEquals(23 * 60 + 59, utcParts.minuteOfDay)

        val mondayStart = utcMillis(2024, Calendar.JANUARY, 8, 0, 0)
        val mondayParts = automationTimeParts(mondayStart, utc)
        assertEquals(1, mondayParts.isoDayOfWeek)
        assertEquals(0, mondayParts.minuteOfDay)

        val shifted = automationTimeParts(sundayLate, TimeZone.getTimeZone("GMT+02:00"))
        assertEquals(1, shifted.isoDayOfWeek)
        assertEquals(1 * 60 + 59, shifted.minuteOfDay)
    }

    @Test
    fun gateBlocksWithinCooldownAndAllowsAtExpiry() {
        val gate = AutomationRuntimeGate(cooldownMs = 60_000L)
        assertEquals(setOf("a"), gate.claim(listOf("a"), 1_000L))
        assertTrue(gate.claim(listOf("a"), 60_999L).isEmpty())
        assertEquals(setOf("a"), gate.claim(listOf("a"), 61_000L))
        assertTrue(gate.claim(listOf("a"), 120_999L).isEmpty())
        assertEquals(setOf("a"), gate.claim(listOf("a"), 121_000L))
    }

    @Test
    fun gateTracksRulesIndependentlyAndIgnoresBlankIds() {
        val gate = AutomationRuntimeGate(cooldownMs = 10_000L)
        assertEquals(setOf("a", "b"), gate.claim(listOf("a", "b"), 500L))
        assertEquals(setOf("c"), gate.claim(listOf("a", "", "  ", "c", "c"), 1_000L))
        assertEquals(setOf("a", "b"), gate.claim(listOf("a", "b", "c"), 10_500L))
        assertEquals(setOf("c"), gate.claim(listOf("a", "b", "c"), 11_000L))
    }

    @Test
    fun gateHandlesNegativeBackwardsAndExtremeTime() {
        val gate = AutomationRuntimeGate(cooldownMs = 60_000L)
        assertEquals(setOf("a"), gate.claim(listOf("a"), -100_000L))
        assertTrue(gate.claim(listOf("a"), -50_000L).isEmpty())
        assertEquals(setOf("a"), gate.claim(listOf("a"), -40_000L))

        assertEquals(setOf("b"), gate.claim(listOf("b"), 100_000L))
        assertEquals(setOf("b"), gate.claim(listOf("b"), 50_000L))
        assertTrue(gate.claim(listOf("b"), 50_000L).isEmpty())
        assertEquals(setOf("b"), gate.claim(listOf("b"), 110_000L))

        assertEquals(setOf("c"), gate.claim(listOf("c"), Long.MIN_VALUE))
        assertEquals(setOf("c"), gate.claim(listOf("c"), Long.MAX_VALUE))
        assertTrue(gate.claim(listOf("c"), Long.MAX_VALUE).isEmpty())
    }

    @Test
    fun gateResetAndNonPositiveCooldown() {
        val gate = AutomationRuntimeGate(cooldownMs = 60_000L)
        assertEquals(setOf("a"), gate.claim(listOf("a"), 1_000L))
        assertTrue(gate.claim(listOf("a"), 2_000L).isEmpty())
        gate.reset()
        assertEquals(setOf("a"), gate.claim(listOf("a"), 3_000L))

        val zero = AutomationRuntimeGate(cooldownMs = 0L)
        assertEquals(setOf("a"), zero.claim(listOf("a"), 100L))
        assertEquals(setOf("a"), zero.claim(listOf("a"), 100L))
        val negative = AutomationRuntimeGate(cooldownMs = -5_000L)
        assertEquals(setOf("a"), negative.claim(listOf("a"), 100L))
        assertEquals(setOf("a"), negative.claim(listOf("a"), 101L))
    }

    @Test
    fun planPreviewAndPlanForEventUseRulesTimeAndWindow() = withApp { app, _ ->
        val mondayEight = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val rules =
            listOf(
                rule(
                    id = "a",
                    position = 2,
                    trigger = AutomationTriggerKind.TIME_WINDOW,
                    daysMask = automationDayBit(1),
                    startMinute = 8 * 60,
                    endMinute = 9 * 60,
                    carPresetKey = "rock",
                ),
                rule(
                    id = "b",
                    position = 1,
                    trigger = AutomationTriggerKind.TIME_WINDOW,
                    daysMask = automationDayBit(1),
                    startMinute = 8 * 60,
                    endMinute = 9 * 60,
                    radioUuid = "station-1",
                    action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                ),
                rule(
                    id = "disabled",
                    enabled = false,
                    trigger = AutomationTriggerKind.TIME_WINDOW,
                    daysMask = automationDayBit(1),
                    startMinute = 8 * 60,
                    endMinute = 9 * 60,
                    carPresetKey = "jazz",
                ),
                rule(
                    id = "other-trigger",
                    trigger = AutomationTriggerKind.HEADSET_CONNECTED,
                    carPresetKey = "bass",
                ),
            )
        val coordinator =
            AutomationCoordinator(
                app = app,
                clock = { mondayEight },
                timeZone = utc,
                rulesProvider = { rules },
            )
        val plan = coordinator.planForEvent(AutomationTriggerKind.TIME_WINDOW)
        assertEquals(listOf("b", "a"), plan.matched.map { it.id })
        assertEquals("b", plan.playbackRule?.id)
        assertEquals("a", plan.carProfileRule?.id)

        assertTrue(
            coordinator
                .previewPlan(AutomationTriggerKind.TIME_WINDOW, 1, 9 * 60)
                .matched
                .isEmpty()
        )
        assertTrue(
            coordinator
                .previewPlan(AutomationTriggerKind.TIME_WINDOW, 2, 8 * 60)
                .matched
                .isEmpty()
        )
        assertTrue(
            coordinator
                .previewPlan(AutomationTriggerKind.HEADSET_CONNECTED, 1, 8 * 60)
                .matched
                .map { it.id } == listOf("other-trigger")
        )
    }

    @Test
    fun executeRuleNowValidatesAndHandlesCarProfileWithoutPlayback() = withApp { app, _ ->
        val coordinator = AutomationCoordinator(app)
        runBlocking {
            assertEquals(
                AutomationExecutionResult.INVALID,
                coordinator.executeRuleNow(rule(name = " ")),
            )
            assertEquals(
                AutomationExecutionResult.NO_CAR_SESSION,
                coordinator.executeRuleNow(rule(carPresetKey = "")),
            )
            app.setCarSession(true)
            assertEquals(
                AutomationExecutionResult.CAR_PROFILE_APPLIED,
                coordinator.executeRuleNow(rule(carPresetKey = " ")),
            )
            app.setCarSession(false)
            assertEquals(
                AutomationExecutionResult.CAR_PROFILE_APPLIED,
                coordinator.executeRuleNow(rule(carPresetKey = "rock")),
            )
            assertEquals("rock", app.carEqualizerPreset.value)
        }
    }

    @Test
    fun executeRuleNowReportsMissingDependencies() = withApp { app, _ ->
        val coordinator = AutomationCoordinator(app)
        runBlocking {
            val radioRule =
                rule(
                    trigger = AutomationTriggerKind.CAR_CONNECTED,
                    radioUuid = "missing",
                    action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                )
            assertEquals(
                AutomationExecutionResult.NO_FAVORITE,
                coordinator.executeRuleNow(radioRule),
            )

            val podcastRule =
                rule(action = AutomationActionKind.CONTINUE_PODCAST)
            assertEquals(
                AutomationExecutionResult.NO_PLAYER,
                coordinator.executeRuleNow(podcastRule),
            )

            val musicRule =
                rule(action = AutomationActionKind.PLAY_MUSIC_QUEUE)
            assertEquals(
                AutomationExecutionResult.NO_TRACKS,
                coordinator.executeRuleNow(musicRule),
            )
            app.library.state.value = LibraryState(tracks = listOf(track()))
            assertEquals(
                AutomationExecutionResult.NO_PLAYER,
                coordinator.executeRuleNow(musicRule),
            )
        }
    }

    @Test
    fun executeRuleNowRadioRespectsFavoritePlayerAndActivePlayback() = withApp { app, _ ->
        val coordinator = AutomationCoordinator(app)
        val station = station()
        assertTrue(app.radio.toggleFavorite(station))
        val radioRule =
            rule(
                radioUuid = station.uuid,
                action = AutomationActionKind.PLAY_FAVORITE_RADIO,
            )
        runBlocking {
            assertEquals(
                AutomationExecutionResult.NO_PLAYER,
                coordinator.executeRuleNow(radioRule),
            )
            val player = CoordinatorTestPlayer()
            player.isPlaying = true
            app.player = player
            assertEquals(
                AutomationExecutionResult.ALREADY_PLAYING,
                coordinator.executeRuleNow(radioRule),
            )
        }
    }

    @Test
    fun triggerEventOnlyRuleIdsFiltersPlanAndClaimsOnlyThoseRules() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val first =
            rule(
                id = "first",
                trigger = AutomationTriggerKind.TIME_WINDOW,
                daysMask = automationDayBit(1),
                startMinute = 8 * 60,
                endMinute = 9 * 60,
                carPresetKey = "rock",
            )
        val second =
            rule(
                id = "second",
                name = "Rule 2",
                position = 1,
                trigger = AutomationTriggerKind.TIME_WINDOW,
                daysMask = automationDayBit(1),
                startMinute = 8 * 60,
                endMinute = 9 * 60,
                carPresetKey = "jazz",
            )
        val coordinator =
            AutomationCoordinator(
                app = app,
                gate = AutomationRuntimeGate(60_000L),
                clock = { now },
                timeZone = utc,
                rulesProvider = { listOf(first, second) },
            )
        runBlocking {
            assertFalse(
                coordinator.triggerEvent(
                    AutomationTriggerKind.TIME_WINDOW,
                    onlyRuleIds = emptySet(),
                )
            )
            assertFalse(
                coordinator.triggerEvent(
                    AutomationTriggerKind.TIME_WINDOW,
                    onlyRuleIds = setOf("missing"),
                )
            )
            assertTrue(
                coordinator.triggerEvent(
                    AutomationTriggerKind.TIME_WINDOW,
                    onlyRuleIds = setOf("first"),
                )
            )
            withTimeout(3_000L) {
                while (app.carEqualizerPreset.value != "rock") delay(10)
            }
            delay(150)
            assertEquals("rock", app.carEqualizerPreset.value)

            assertTrue(
                coordinator.triggerEvent(
                    AutomationTriggerKind.TIME_WINDOW,
                    onlyRuleIds = setOf("second"),
                )
            )
            withTimeout(3_000L) {
                while (app.carEqualizerPreset.value != "jazz") delay(10)
            }

            app.changeEqualizerPreset("bass", EqualizerTarget.CAR)
            assertTrue(
                coordinator.triggerEvent(
                    AutomationTriggerKind.TIME_WINDOW,
                    onlyRuleIds = setOf("first"),
                )
            )
            delay(150)
            assertEquals("bass", app.carEqualizerPreset.value)
            assertFalse(
                coordinator.triggerEvent(
                    AutomationTriggerKind.TIME_WINDOW,
                    onlyRuleIds = setOf("missing"),
                )
            )
        }
    }

    @Test
    fun triggerEventMatchesSuppressesOverlapAndHonoursCooldown() = withApp { app, _ ->
        var now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val carRule =
            rule(
                id = "window-car",
                trigger = AutomationTriggerKind.TIME_WINDOW,
                daysMask = automationDayBit(1),
                startMinute = 8 * 60,
                endMinute = 9 * 60,
                carPresetKey = "rock",
            )
        val disabledRule = carRule.copy(id = "disabled", enabled = false)
        val mismatchRule = carRule.copy(id = "mismatch", trigger = AutomationTriggerKind.HEADSET_CONNECTED)
        val coordinator =
            AutomationCoordinator(
                app = app,
                gate = AutomationRuntimeGate(60_000L),
                clock = { now },
                timeZone = utc,
                rulesProvider = { listOf(disabledRule) },
            )
        assertFalse(coordinator.triggerEvent(AutomationTriggerKind.TIME_WINDOW))

        val mismatchCoordinator =
            AutomationCoordinator(
                app = app,
                gate = AutomationRuntimeGate(60_000L),
                clock = { now },
                timeZone = utc,
                rulesProvider = { listOf(mismatchRule) },
            )
        assertFalse(mismatchCoordinator.triggerEvent(AutomationTriggerKind.TIME_WINDOW))

        val active =
            AutomationCoordinator(
                app = app,
                gate = AutomationRuntimeGate(60_000L),
                clock = { now },
                timeZone = utc,
                rulesProvider = { listOf(carRule) },
            )
        runBlocking {
            assertTrue(active.triggerEvent(AutomationTriggerKind.TIME_WINDOW))
            withTimeout(3_000L) {
                while (app.carEqualizerPreset.value != "rock") delay(10)
            }
            app.changeEqualizerPreset("jazz", EqualizerTarget.CAR)
            assertTrue(active.triggerEvent(AutomationTriggerKind.TIME_WINDOW))
            delay(150)
            assertEquals("jazz", app.carEqualizerPreset.value)

            now = utcMillis(2024, Calendar.JANUARY, 8, 9, 0)
            assertFalse(active.triggerEvent(AutomationTriggerKind.TIME_WINDOW))
            assertEquals("jazz", app.carEqualizerPreset.value)

            now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0) + 60_000L
            assertTrue(active.triggerEvent(AutomationTriggerKind.TIME_WINDOW))
            withTimeout(3_000L) {
                while (app.carEqualizerPreset.value != "rock") delay(10)
            }
        }
    }
    @Test
    fun handleEventReportsOutcomesCooldownAndOnlyRuleIds() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val monday = automationDayBit(1)
        val carRule =
            rule(
                id = "car",
                trigger = AutomationTriggerKind.TIME_WINDOW,
                daysMask = monday,
                startMinute = 8 * 60,
                endMinute = 9 * 60,
                carPresetKey = "rock",
                action = AutomationActionKind.APPLY_CAR_PROFILE,
            )
        val failingPlayback =
            rule(
                id = "radio",
                position = 1,
                trigger = AutomationTriggerKind.TIME_WINDOW,
                daysMask = monday,
                startMinute = 8 * 60,
                endMinute = 9 * 60,
                radioUuid = "missing",
                action = AutomationActionKind.PLAY_FAVORITE_RADIO,
            )
        runBlocking {
            val empty =
                AutomationCoordinator(
                    app = app,
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = { emptyList() },
                )
            val none = empty.handleEvent(AutomationTriggerKind.TIME_WINDOW)
            assertFalse(none.matched)
            assertFalse(none.playbackStarted)
            assertNull(none.playbackResult)
            assertNull(none.carProfileResult)
            assertFalse(none.cooldown)
            assertTrue(none.executedRuleIds.isEmpty())

            val coordinator =
                AutomationCoordinator(
                    app = app,
                    gate = AutomationRuntimeGate(60_000L),
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = { listOf(carRule, failingPlayback) },
                )
            val outcome = coordinator.handleEvent(AutomationTriggerKind.TIME_WINDOW)
            assertTrue(outcome.matched)
            assertFalse(outcome.playbackStarted)
            assertEquals(
                AutomationExecutionResult.CAR_PROFILE_APPLIED,
                outcome.carProfileResult,
            )
            assertEquals(AutomationExecutionResult.NO_FAVORITE, outcome.playbackResult)
            assertEquals(setOf("car", "radio"), outcome.executedRuleIds)
            assertEquals("rock", app.carEqualizerPreset.value)

            val cooled = coordinator.handleEvent(AutomationTriggerKind.TIME_WINDOW)
            assertTrue(cooled.matched)
            assertTrue(cooled.cooldown)
            assertFalse(cooled.playbackStarted)
            assertNull(cooled.playbackResult)
            assertNull(cooled.carProfileResult)
            assertTrue(cooled.executedRuleIds.isEmpty())

            val bypass =
                coordinator.handleEvent(
                    AutomationTriggerKind.TIME_WINDOW,
                    respectCooldown = false,
                )
            assertFalse(bypass.cooldown)
            assertEquals(
                AutomationExecutionResult.CAR_PROFILE_APPLIED,
                bypass.carProfileResult,
            )
            assertEquals(AutomationExecutionResult.NO_FAVORITE, bypass.playbackResult)

            val filtered =
                AutomationCoordinator(
                    app = app,
                    gate = AutomationRuntimeGate(60_000L),
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = { listOf(carRule, failingPlayback) },
                )
            val onlyCar =
                filtered.handleEvent(
                    AutomationTriggerKind.TIME_WINDOW,
                    onlyRuleIds = setOf("car"),
                )
            assertTrue(onlyCar.matched)
            assertEquals(setOf("car"), onlyCar.executedRuleIds)
            assertNull(onlyCar.playbackResult)
            assertFalse(onlyCar.playbackStarted)
            assertFalse(
                filtered
                    .handleEvent(
                        AutomationTriggerKind.TIME_WINDOW,
                        onlyRuleIds = emptySet(),
                    )
                    .matched
            )
        }
    }

    @Test
    fun playbackStartedIsTrueOnlyWhenPlaybackActionStarted() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val player = CoordinatorTestPlayer().apply { playExternalResult = true }
        app.player = player
        runBlocking {
            val (_, episode) =
                savePodcast(
                    app,
                    episodeId = "episode:play",
                    positionMs = 5_000L,
                )
            app.podcasts.reloadNow()
            val coordinator =
                AutomationCoordinator(
                    app = app,
                    gate = AutomationRuntimeGate(60_000L),
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = {
                        listOf(rule(id = "podcast", action = AutomationActionKind.CONTINUE_PODCAST))
                    },
                )
            val outcome = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertTrue(outcome.matched)
            assertTrue(outcome.playbackStarted)
            assertEquals(AutomationExecutionResult.STARTED, outcome.playbackResult)
            assertNull(outcome.carProfileResult)
            assertEquals(setOf("podcast"), outcome.executedRuleIds)
            assertEquals(episode.id, app.lastPodcastEpisodeId())
        }
    }

    @Test
    fun concurrentEventsSerializeAndExecuteRuleNowReportsBusy() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val firstRule =
            rule(
                id = "first",
                trigger = AutomationTriggerKind.CAR_CONNECTED,
                carPresetKey = "rock",
                action = AutomationActionKind.APPLY_CAR_PROFILE,
            )
        val secondRule =
            rule(
                id = "second",
                name = "Second",
                position = 1,
                trigger = AutomationTriggerKind.CAR_CONNECTED,
                carPresetKey = "jazz",
                action = AutomationActionKind.APPLY_CAR_PROFILE,
            )
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var loads = 0
        val coordinator =
            AutomationCoordinator(
                app = app,
                gate = AutomationRuntimeGate(0L),
                clock = { now },
                timeZone = utc,
                rulesProvider = { listOf(firstRule, secondRule) },
                rulesLoader = {
                    loads++
                    if (loads == 1) {
                        entered.complete(Unit)
                        release.await()
                    }
                },
            )
        runBlocking {
            val first =
                async(kotlinx.coroutines.Dispatchers.Default) {
                    coordinator.handleEvent(
                        AutomationTriggerKind.CAR_CONNECTED,
                        onlyRuleIds = setOf("first"),
                    )
                }
            withTimeout(3_000L) { entered.await() }
            assertEquals(
                AutomationExecutionResult.BUSY,
                coordinator.executeRuleNow(secondRule),
            )
            val second =
                async(kotlinx.coroutines.Dispatchers.Default) {
                    coordinator.handleEvent(
                        AutomationTriggerKind.CAR_CONNECTED,
                        onlyRuleIds = setOf("second"),
                    )
                }
            delay(75)
            assertFalse(second.isCompleted)
            release.complete(Unit)
            val firstOutcome = first.await()
            val secondOutcome = second.await()
            assertTrue(firstOutcome.matched)
            assertTrue(secondOutcome.matched)
            assertEquals(setOf("first"), firstOutcome.executedRuleIds)
            assertEquals(setOf("second"), secondOutcome.executedRuleIds)
            assertEquals("jazz", app.carEqualizerPreset.value)
        }
    }

    @Test
    fun concurrentEventCooldownIsNotBurnedWhileWaiting() = withApp { app, _ ->
        var now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val carRule =
            rule(
                id = "car",
                trigger = AutomationTriggerKind.CAR_CONNECTED,
                carPresetKey = "rock",
                action = AutomationActionKind.APPLY_CAR_PROFILE,
            )
        val coordinator =
            AutomationCoordinator(
                app = app,
                gate = AutomationRuntimeGate(60_000L),
                clock = { now },
                timeZone = utc,
                rulesProvider = { listOf(carRule) },
            )
        runBlocking {
            val first = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertTrue(first.matched)
            assertFalse(first.cooldown)
            assertEquals(setOf("car"), first.executedRuleIds)
            val second = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertTrue(second.matched)
            assertTrue(second.cooldown)
            assertTrue(second.executedRuleIds.isEmpty())
            now += 60_000L
            val third = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertTrue(third.matched)
            assertFalse(third.cooldown)
            assertEquals(setOf("car"), third.executedRuleIds)
        }
    }

    @Test
    fun handleCarConnectionFallsBackLegacyWhenNoPlaybackStarts() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        runBlocking {
            val noRules =
                AutomationCoordinator(
                    app = app,
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = { emptyList() },
                )
            var legacy = 0
            noRules.handleCarConnection(false) { legacy++ }
            assertEquals(1, legacy)

            val carOnly =
                AutomationCoordinator(
                    app = app,
                    gate = AutomationRuntimeGate(60_000L),
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = {
                        listOf(
                            rule(
                                id = "car",
                                carPresetKey = "rock",
                                action = AutomationActionKind.APPLY_CAR_PROFILE,
                            )
                        )
                    },
                )
            legacy = 0
            carOnly.handleCarConnection(false) { legacy++ }
            assertEquals(1, legacy)
            assertEquals("rock", app.carEqualizerPreset.value)
            legacy = 0
            carOnly.handleCarConnection(false) { legacy++ }
            assertEquals(1, legacy)

            val failing =
                AutomationCoordinator(
                    app = app,
                    gate = AutomationRuntimeGate(60_000L),
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = {
                        listOf(
                            rule(
                                id = "radio",
                                radioUuid = "missing",
                                action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                            )
                        )
                    },
                )
            legacy = 0
            failing.handleCarConnection(false) { legacy++ }
            assertEquals(1, legacy)

            val player = CoordinatorTestPlayer().apply { playExternalResult = true }
            app.player = player
            savePodcast(app, episodeId = "episode:car", positionMs = 3_000L)
            app.podcasts.reloadNow()
            val starting =
                AutomationCoordinator(
                    app = app,
                    gate = AutomationRuntimeGate(60_000L),
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = {
                        listOf(rule(id = "podcast", action = AutomationActionKind.CONTINUE_PODCAST))
                    },
                )
            legacy = 0
            starting.handleCarConnection(false) { legacy++ }
            assertEquals(0, legacy)
            assertEquals("episode:car", app.lastPodcastEpisodeId())
        }
    }

    @Test
    fun handleCarConnectionRespectsPlaybackRuleForAdditionalController() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val monday = automationDayBit(1)
        val timedRule =
            rule(
                id = "radio",
                trigger = AutomationTriggerKind.CAR_CONNECTED,
                daysMask = monday,
                startMinute = 8 * 60,
                endMinute = 9 * 60,
                radioUuid = "station-1",
                action = AutomationActionKind.PLAY_FAVORITE_RADIO,
            )
        runBlocking {
            val active =
                AutomationCoordinator(
                    app = app,
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = { listOf(timedRule) },
                )
            assertTrue(active.hasCarConnectedPlaybackRule())
            var legacy = 0
            active.handleCarConnection(true) { legacy++ }
            assertEquals(0, legacy)

            val outside =
                AutomationCoordinator(
                    app = app,
                    clock = { utcMillis(2024, Calendar.JANUARY, 8, 9, 0) },
                    timeZone = utc,
                    rulesProvider = { listOf(timedRule) },
                )
            assertFalse(outside.hasCarConnectedPlaybackRule())
            legacy = 0
            outside.handleCarConnection(true) { legacy++ }
            assertEquals(1, legacy)

            val disabled =
                AutomationCoordinator(
                    app = app,
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = { listOf(timedRule.copy(enabled = false)) },
                )
            assertFalse(disabled.hasCarConnectedPlaybackRule())
            legacy = 0
            disabled.handleCarConnection(true) { legacy++ }
            assertEquals(1, legacy)

            val carOnly =
                AutomationCoordinator(
                    app = app,
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = {
                        listOf(
                            rule(
                                id = "car",
                                carPresetKey = "rock",
                                action = AutomationActionKind.APPLY_CAR_PROFILE,
                            )
                        )
                    },
                )
            assertFalse(carOnly.hasCarConnectedPlaybackRule())
            legacy = 0
            carOnly.handleCarConnection(true) { legacy++ }
            assertEquals(1, legacy)
        }
    }

    @Test
    fun freshDefaultTimeZoneIsResolvedPerPlanAndDstPartsAreExact() = withApp { app, _ ->
        val previous = TimeZone.getDefault()
        try {
            val now = utcMillis(2024, Calendar.JANUARY, 7, 23, 59)
            val sundayRule =
                rule(
                    id = "sunday",
                    trigger = AutomationTriggerKind.CAR_CONNECTED,
                    daysMask = automationDayBit(7),
                    carPresetKey = "rock",
                    action = AutomationActionKind.APPLY_CAR_PROFILE,
                )
            val coordinator =
                AutomationCoordinator(
                    app = app,
                    clock = { now },
                    timeZone = null,
                    rulesProvider = { listOf(sundayRule) },
                )
            TimeZone.setDefault(utc)
            assertEquals(
                listOf("sunday"),
                coordinator.planForEvent(AutomationTriggerKind.CAR_CONNECTED).matched.map { it.id },
            )
            TimeZone.setDefault(TimeZone.getTimeZone("GMT+02:00"))
            assertTrue(
                coordinator
                    .planForEvent(AutomationTriggerKind.CAR_CONNECTED)
                    .matched
                    .isEmpty()
            )
            runBlocking {
                assertEquals(
                    AutomationEventOutcome(
                        matched = false,
                        playbackStarted = false,
                        playbackResult = null,
                        carProfileResult = null,
                    ),
                    coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED),
                )
                TimeZone.setDefault(utc)
                val outcome = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
                assertTrue(outcome.matched)
                assertEquals(
                    AutomationExecutionResult.CAR_PROFILE_APPLIED,
                    outcome.carProfileResult,
                )
            }
        } finally {
            TimeZone.setDefault(previous)
        }
        val newYork = TimeZone.getTimeZone("America/New_York")
        assertEquals(
            AutomationTimeParts(7, 1 * 60 + 59),
            automationTimeParts(utcMillis(2024, Calendar.MARCH, 10, 6, 59), newYork),
        )
        assertEquals(
            AutomationTimeParts(7, 3 * 60),
            automationTimeParts(utcMillis(2024, Calendar.MARCH, 10, 7, 0), newYork),
        )
    }

    @Test
    fun handleEventLoadsStoredRulesOnColdStartBeforePlanning() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val stored =
            rule(
                id = "cold",
                carPresetKey = "rock",
                action = AutomationActionKind.APPLY_CAR_PROFILE,
            )
        assertTrue(app.library.automationStore.putRule(stored))
        var loads = 0
        val coordinator =
            AutomationCoordinator(
                app = app,
                clock = { now },
                timeZone = utc,
                rulesLoader = {
                    loads++
                    app.automations.ensureLoaded()
                },
            )
        runBlocking {
            val outcome = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertTrue(outcome.matched)
            assertEquals(1, loads)
            assertEquals(setOf("cold"), outcome.executedRuleIds)
            assertEquals("rock", app.carEqualizerPreset.value)
        }
    }

    @Test
    fun defaultLoaderEnsuresAutomationsLoadedBeforePlanningColdStartEvent() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        assertTrue(
            app.library.automationStore.putRule(
                rule(
                    id = "cold-default",
                    carPresetKey = "jazz",
                    action = AutomationActionKind.APPLY_CAR_PROFILE,
                )
            )
        )
        val coordinator =
            AutomationCoordinator(
                app = app,
                clock = { now },
                timeZone = utc,
            )
        runBlocking {
            val outcome = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertTrue(outcome.matched)
            assertTrue(app.automations.loaded.value)
            assertEquals(setOf("cold-default"), outcome.executedRuleIds)
            assertEquals("jazz", app.carEqualizerPreset.value)
        }
    }

    @Test
    fun podcastResolutionUsesContinueAndLastUnplayedFallback() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val coordinator =
            AutomationCoordinator(
                app = app,
                clock = { now },
                timeZone = utc,
                rulesProvider = { emptyList() },
            )
        runBlocking {
            val (show, episode) =
                savePodcast(
                    app,
                    showId = "show:last",
                    episodeId = "episode:last",
                    positionMs = 0L,
                )
            app.recordLastPodcast(episode.id)
            app.podcasts.reloadNow()
            assertTrue(coordinator.canContinuePodcast())
            val resolved = coordinator.resolveContinuePodcast()
            assertEquals(show.id, resolved?.first?.id)
            assertEquals(episode.id, resolved?.second?.id)

            app.library.podcastStore.setPlayed(episode.id, true)
            app.podcasts.reloadNow()
            assertFalse(coordinator.canContinuePodcast())
            assertNull(coordinator.resolveContinuePodcast())

            savePodcast(
                app,
                showId = "show:excluded",
                episodeId = "episode:excluded",
                positionMs = 5_000L,
                subscribed = false,
            )
            app.podcasts.reloadNow()
            assertFalse(coordinator.canContinuePodcast())

            val (_, httpEpisode) =
                savePodcast(
                    app,
                    showId = "show:http",
                    episodeId = "episode:http",
                    audioUrl = "http://example.com/plain.mp3",
                    positionMs = 0L,
                )
            app.recordLastPodcast(httpEpisode.id)
            app.podcasts.reloadNow()
            assertFalse(coordinator.canContinuePodcast())
            assertNull(coordinator.resolveContinuePodcast())

            val orphan =
                PodcastEpisode(
                    id = "episode:orphan",
                    showId = "show:missing",
                    title = "Orphan",
                    audioUrl = "https://example.com/orphan.mp3",
                )
            assertNull(coordinator.resolveContinuePodcast(orphan))

            val (continueShow, continueEpisode) =
                savePodcast(
                    app,
                    showId = "show:continue",
                    episodeId = "episode:continue",
                    positionMs = 4_000L,
                )
            app.podcasts.reloadNow()
            val continued = coordinator.resolveContinuePodcast()
            assertEquals(continueShow.id, continued?.first?.id)
            assertEquals(continueEpisode.id, continued?.second?.id)

            app.library.podcastStore.setPlayed(continueEpisode.id, true)
            app.podcasts.reloadNow()
            val (_, httpContinueEpisode) =
                savePodcast(
                    app,
                    showId = "show:http-continue",
                    episodeId = "episode:http-continue",
                    audioUrl = "http://example.com/continue.mp3",
                    positionMs = 4_000L,
                )
            app.podcasts.reloadNow()
            assertFalse(podcastAudioPlayable(httpContinueEpisode))
            assertNull(coordinator.resolveContinuePodcast())
            assertNull(coordinator.resolveContinuePodcast(httpContinueEpisode))

            val (playableShow, playableEpisode) =
                savePodcast(
                    app,
                    showId = "show:continue-ok",
                    episodeId = "episode:continue-ok",
                    positionMs = 4_000L,
                )
            app.podcasts.reloadNow()
            val continuedPlayable = coordinator.resolveContinuePodcast()
            assertEquals(playableShow.id, continuedPlayable?.first?.id)
            assertEquals(playableEpisode.id, continuedPlayable?.second?.id)
        }
    }

    @Test
    fun continuePodcastActionUsesSharedResolutionAndReportsNonPlayable() = withApp { app, _ ->
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val player = CoordinatorTestPlayer().apply { playExternalResult = true }
        app.player = player
        runBlocking {
            val (_, episode) =
                savePodcast(
                    app,
                    showId = "show:action",
                    episodeId = "episode:action",
                    positionMs = 2_000L,
                )
            app.podcasts.reloadNow()
            val coordinator =
                AutomationCoordinator(
                    app = app,
                    gate = AutomationRuntimeGate(0L),
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = {
                        listOf(
                            rule(
                                id = "podcast",
                                action = AutomationActionKind.CONTINUE_PODCAST,
                            )
                        )
                    },
                )
            val started = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertTrue(started.playbackStarted)
            assertEquals(AutomationExecutionResult.STARTED, started.playbackResult)
            assertEquals(episode.id, app.lastPodcastEpisodeId())

            app.library.podcastStore.setPlayed(episode.id, true)
            app.podcasts.reloadNow()
            val none = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertFalse(none.playbackStarted)
            assertEquals(AutomationExecutionResult.NO_PODCAST, none.playbackResult)

            savePodcast(
                app,
                showId = "show:bad",
                episodeId = "episode:bad",
                audioUrl = "http://example.com/bad.mp3",
                positionMs = 2_000L,
            )
            app.podcasts.reloadNow()
            val failed = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
            assertFalse(failed.playbackStarted)
            assertEquals(AutomationExecutionResult.PODCAST_FAILED, failed.playbackResult)
        }
    }

    @Test
    fun musicQueueStartForwardsSourcePlaylistOnlyForPlaylistSource() = withApp { app, _ ->
        TestAppText.install()
        val track = track("track-mix")
        val playlist =
            Playlist(
                id = 42L,
                name = "Mix playlist",
                tracks = listOf(track.id),
                mixEnabled = true,
            )
        app.library.state.value =
            LibraryState(tracks = listOf(track), playlists = listOf(playlist))
        val player = CoordinatorTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            val coordinator =
                AutomationCoordinator(
                    app = app,
                    clock = { utcMillis(2024, Calendar.JANUARY, 8, 8, 0) },
                    timeZone = utc,
                )
            runBlocking {
                val playlistRule =
                    rule(
                        id = "mix",
                        action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                        musicSource = AutomationMusicSource.PLAYLIST,
                        playlistId = playlist.id,
                    )
                assertEquals(
                    AutomationExecutionResult.STARTED,
                    coordinator.executeRuleNow(playlistRule),
                )
                withTimeout(3_000L) {
                    while (queue.sourcePlaylistId.value != playlist.id) delay(10)
                }
                assertEquals(playlist.id, queue.sourcePlaylistId.value)
                assertTrue(queue.snapshot().mixActive)

                val favoritesRule =
                    rule(
                        id = "favorites",
                        action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                        musicSource = AutomationMusicSource.FAVORITES,
                    )
                assertEquals(
                    AutomationExecutionResult.STARTED,
                    coordinator.executeRuleNow(favoritesRule),
                )
                withTimeout(3_000L) {
                    while (queue.sourcePlaylistId.value != null) delay(10)
                }
                assertNull(queue.sourcePlaylistId.value)
                assertFalse(queue.snapshot().mixActive)
            }
        } finally {
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun musicQueueStartAndReportReportsFailureAndKeepsTransientRepeatOff() = withApp { app, _ ->
        TestAppText.install()
        val now = utcMillis(2024, Calendar.JANUARY, 8, 8, 0)
        val track = track("track-music")
        app.library.state.value = LibraryState(tracks = listOf(track))
        val player = CoordinatorTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            assertFalse(queue.startAndReport(listOf(track), 5))
            assertFalse(queue.startAndReport(emptyList(), 0))
            app.startupError.value = "startup failed"
            assertFalse(queue.startAndReport(listOf(track), 0))
            app.startupError.value = ""
            app.musicCache.state.value = app.musicCache.state.value.copy(clearing = true)
            assertFalse(queue.startAndReport(listOf(track), 0))
            app.musicCache.state.value = app.musicCache.state.value.copy(clearing = false)

            val rule =
                rule(
                    id = "music",
                    trigger = AutomationTriggerKind.CAR_CONNECTED,
                    action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                    musicSource = AutomationMusicSource.FAVORITES,
                )
            val coordinator =
                AutomationCoordinator(
                    app = app,
                    gate = AutomationRuntimeGate(60_000L),
                    clock = { now },
                    timeZone = utc,
                    rulesProvider = { listOf(rule) },
                )
            runBlocking {
                app.startupError.value = "startup failed"
                val failed = coordinator.handleEvent(AutomationTriggerKind.CAR_CONNECTED)
                assertTrue(failed.matched)
                assertFalse(failed.playbackStarted)
                assertEquals(AutomationExecutionResult.PLAYBACK_FAILED, failed.playbackResult)
                app.startupError.value = ""
                app.playbackMode.value =
                    PlaybackMode(PlaybackOrder.SHUFFLE, Player.REPEAT_MODE_ALL)
                val started =
                    coordinator.handleEvent(
                        AutomationTriggerKind.CAR_CONNECTED,
                        respectCooldown = false,
                    )
                assertTrue(started.matched)
                assertTrue(started.playbackStarted)
                assertEquals(AutomationExecutionResult.STARTED, started.playbackResult)
                assertEquals(
                    PlaybackMode(PlaybackOrder.SHUFFLE, Player.REPEAT_MODE_ALL),
                    app.playbackMode.value,
                )
                withTimeout(3_000L) {
                    while (player.setMediaItemsCalls == 0) delay(10)
                }
                assertEquals(Player.REPEAT_MODE_OFF, player.repeatMode)
                assertTrue(player.playCalls > 0)
            }
        } finally {
            runBlocking { queue.close().join() }
        }
    }

}

private class CoordinatorTestPlayer : Player {
    override var isPlaying = false
    var playExternalResult = false
    var setMediaItemsCalls = 0
    var playCalls = 0
    override val currentMediaItem: MediaItem? = null
    override val currentMediaItemIndex = 0
    override val mediaItemCount = 0
    override val currentPosition = 0L
    override val duration = 0L
    override val playbackState = Player.STATE_IDLE
    override val playWhenReady = false
    override val playbackParameters = PlaybackParameters()
    override var repeatMode = Player.REPEAT_MODE_OFF
    override var volume = 1f

    override fun prepare() = Unit
    override fun play() {
        playCalls++
    }
    override fun pause() = Unit
    override fun stop() = Unit
    override fun seekTo(position: Long) = Unit
    override fun seekToDefaultPosition() = Unit
    override fun seekToPreviousMediaItem() = Unit
    override fun seekToNextMediaItem() = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun isCommandAvailable(command: Int) = false
    override fun playExternal(
        uri: String,
        title: String,
        artist: String?,
        artworkUri: String?,
        mimeType: String?,
        isLive: Boolean,
        mediaId: String?,
    ): Boolean = playExternalResult

    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) {
        setMediaItemsCalls++
    }
    override fun clearMediaItems() = Unit
    override fun removeMediaItems(from: Int, to: Int) = Unit
    override fun addMediaItem(index: Int, item: MediaItem) = Unit
    override fun addListener(listener: Player.Listener) = Unit
    override fun removeListener(listener: Player.Listener) = Unit
    override fun release() = Unit
}

private class CoordinatorTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = false
    override val deviceModel = "automation-coordinator-test"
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
    private val preferences = mutableMapOf<String, CoordinatorTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { CoordinatorTestPreferences() }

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
        error("Not used in coordinator tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class CoordinatorTestPreferences : Preferences {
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
