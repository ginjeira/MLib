package app.spotygram

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationRulesTest {
    private fun rule(
        id: String = "r1",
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
        preset: String = "",
        action: AutomationActionKind? = null,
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
            preset = preset,
            action = action,
        )

    private fun radioRule(
        id: String = "r1",
        uuid: String = "station-1",
        position: Int = 0,
        trigger: AutomationTriggerKind = AutomationTriggerKind.CAR_CONNECTED,
        daysMask: Int = ALL_DAYS_MASK,
        startMinute: Int? = null,
        endMinute: Int? = null,
        enabled: Boolean = true,
    ) =
        rule(
            id = id,
            position = position,
            trigger = trigger,
            daysMask = daysMask,
            startMinute = startMinute,
            endMinute = endMinute,
            radioUuid = uuid,
            action = AutomationActionKind.PLAY_FAVORITE_RADIO,
            enabled = enabled,
        )

    private fun track(
        id: String,
        liked: Boolean = false,
        local: Boolean = false,
        available: Boolean = true,
        inLibrary: Boolean = true,
        temporary: Boolean = false,
    ) =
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
            path = if (local) "/tmp/$id.mp3" else "",
            liked = liked,
            available = available,
            temporary = temporary,
            inLibrary = inLibrary,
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

    private fun assertIssue(issue: AutomationIssue, rule: AutomationRule) {
        val validation = validateAutomationRule(rule)
        assertFalse(validation.valid)
        assertTrue("Expected $issue in ${validation.issues}", issue in validation.issues)
    }

    @Test
    fun constantsMatchContract() {
        assertEquals(0x7F, ALL_DAYS_MASK)
        assertEquals(50, MAX_RULES)
        assertEquals(80, AUTOMATION_NAME_MAX_CHARS)
    }

    @Test
    fun validRulesPassValidation() {
        assertTrue(validateAutomationRule(radioRule()).valid)
        assertTrue(
            validateAutomationRule(
                rule(
                    trigger = AutomationTriggerKind.TIME_WINDOW,
                    startMinute = 8 * 60,
                    endMinute = 9 * 60,
                    action = AutomationActionKind.CONTINUE_PODCAST,
                )
            ).valid
        )
        assertTrue(
            validateAutomationRule(
                rule(
                    musicSource = AutomationMusicSource.PLAYLIST,
                    playlistId = 7,
                    action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                )
            ).valid
        )
        assertTrue(
            validateAutomationRule(
                rule(carPresetKey = "rock", action = AutomationActionKind.APPLY_CAR_PROFILE)
            ).valid
        )
        assertTrue(
            validateAutomationRule(
                rule(carPresetKey = "", action = AutomationActionKind.APPLY_CAR_PROFILE)
            ).valid
        )
    }

    @Test
    fun validationChecksIdAndNameBounds() {
        assertIssue(AutomationIssue.INVALID_ID, radioRule().copy(id = "  "))
        assertIssue(AutomationIssue.INVALID_NAME, radioRule().copy(name = "   "))
        assertIssue(AutomationIssue.INVALID_NAME, radioRule().copy(name = "a".repeat(81)))
        assertTrue(validateAutomationRule(radioRule().copy(name = "a".repeat(80))).valid)
    }

    @Test
    fun validationChecksDaysMask() {
        assertIssue(AutomationIssue.INVALID_DAYS, radioRule(daysMask = 0))
        assertIssue(AutomationIssue.INVALID_DAYS, radioRule(daysMask = 0x80))
        assertIssue(AutomationIssue.INVALID_DAYS, radioRule(daysMask = -1))
        assertTrue(validateAutomationRule(radioRule(daysMask = 0x7F)).valid)
    }

    @Test
    fun validationChecksWindowBoundsAndTimeWindowRequirement() {
        assertIssue(AutomationIssue.INVALID_WINDOW, radioRule(startMinute = 10, endMinute = null))
        assertIssue(AutomationIssue.INVALID_WINDOW, radioRule(startMinute = null, endMinute = 10))
        assertIssue(AutomationIssue.INVALID_WINDOW, radioRule(startMinute = -1, endMinute = 10))
        assertIssue(AutomationIssue.INVALID_WINDOW, radioRule(startMinute = 10, endMinute = 1440))
        assertIssue(
            AutomationIssue.INVALID_WINDOW,
            radioRule(trigger = AutomationTriggerKind.TIME_WINDOW),
        )
        assertTrue(
            validateAutomationRule(
                radioRule(startMinute = 0, endMinute = 0)
            ).valid
        )
    }

    @Test
    fun validationChecksActionSpecificRequirements() {
        assertIssue(AutomationIssue.MISSING_RADIO, radioRule(uuid = "  "))
        assertIssue(
            AutomationIssue.MISSING_PLAYLIST,
            rule(
                musicSource = AutomationMusicSource.PLAYLIST,
                playlistId = null,
                action = AutomationActionKind.PLAY_MUSIC_QUEUE,
            )
        )
        assertIssue(
            AutomationIssue.INVALID_CAR_PROFILE,
            rule(carPresetKey = "custom", action = AutomationActionKind.APPLY_CAR_PROFILE)
        )
        assertIssue(
            AutomationIssue.INVALID_CAR_PROFILE,
            rule(carPresetKey = "unknown", action = AutomationActionKind.APPLY_CAR_PROFILE)
        )
        assertTrue(
            validateAutomationRule(
                rule(carPresetKey = "BASS", action = AutomationActionKind.APPLY_CAR_PROFILE)
            ).valid
        )
    }

    @Test
    fun validationInfersActionFromFieldsAndPreset() {
        assertIssue(AutomationIssue.MISSING_RADIO, rule(radioUuid = ""))
        assertTrue(validateAutomationRule(rule(radioUuid = "x")).valid)
        assertIssue(
            AutomationIssue.MISSING_PLAYLIST,
            rule(musicSource = AutomationMusicSource.PLAYLIST),
        )
        assertIssue(
            AutomationIssue.INVALID_CAR_PROFILE,
            rule(carPresetKey = "bogus"),
        )
        assertTrue(
            validateAutomationRule(rule(preset = "continue_podcast")).valid
        )
        assertTrue(
            validateAutomationRule(rule(preset = "APPLY_CAR_PROFILE")).valid
        )
        assertIssue(AutomationIssue.INVALID_ACTION, rule(preset = "made_up"))
        assertIssue(
            AutomationIssue.INVALID_ACTION,
            rule(radioUuid = "x", playlistId = 1),
        )
    }

    @Test
    fun dayBitMapsIsoWeekdays() {
        assertEquals(1, automationDayBit(1))
        assertEquals(2, automationDayBit(2))
        assertEquals(4, automationDayBit(3))
        assertEquals(8, automationDayBit(4))
        assertEquals(16, automationDayBit(5))
        assertEquals(32, automationDayBit(6))
        assertEquals(64, automationDayBit(7))
        assertEquals(0, automationDayBit(0))
        assertEquals(0, automationDayBit(8))
        assertEquals(0, automationDayBit(-1))
    }

    @Test
    fun normalWindowIsInclusiveStartExclusiveEnd() {
        val monday = automationDayBit(1)
        assertTrue(automationWindowContains(1, 9 * 60, monday, 9 * 60, 17 * 60))
        assertTrue(automationWindowContains(1, 16 * 60 + 59, monday, 9 * 60, 17 * 60))
        assertFalse(automationWindowContains(1, 17 * 60, monday, 9 * 60, 17 * 60))
        assertFalse(automationWindowContains(1, 9 * 60 - 1, monday, 9 * 60, 17 * 60))
        assertFalse(automationWindowContains(2, 12 * 60, monday, 9 * 60, 17 * 60))
    }

    @Test
    fun fullDayWindowMatchesWholeSelectedDay() {
        val tuesday = automationDayBit(2)
        assertTrue(automationWindowContains(2, 0, tuesday, null, null))
        assertTrue(automationWindowContains(2, 1439, tuesday, null, null))
        assertFalse(automationWindowContains(1, 600, tuesday, null, null))
        assertTrue(automationWindowContains(2, 0, tuesday, 600, 600))
        assertTrue(automationWindowContains(2, 1439, tuesday, 600, 600))
        assertFalse(automationWindowContains(1, 600, tuesday, 600, 600))
    }

    @Test
    fun crossMidnightWindowBelongsToStartDay() {
        val monday = automationDayBit(1)
        assertTrue(automationWindowContains(1, 22 * 60, monday, 22 * 60, 2 * 60))
        assertTrue(automationWindowContains(1, 23 * 60 + 59, monday, 22 * 60, 2 * 60))
        assertTrue(automationWindowContains(2, 0, monday, 22 * 60, 2 * 60))
        assertTrue(automationWindowContains(2, 60, monday, 22 * 60, 2 * 60))
        assertTrue(automationWindowContains(2, 119, monday, 22 * 60, 2 * 60))
        assertFalse(automationWindowContains(2, 120, monday, 22 * 60, 2 * 60))
        assertFalse(automationWindowContains(1, 21 * 60 + 59, monday, 22 * 60, 2 * 60))
        assertFalse(automationWindowContains(1, 60, monday, 22 * 60, 2 * 60))
    }

    @Test
    fun crossMidnightContinuationRequiresStartDayBit() {
        val tuesdayOnly = automationDayBit(2)
        assertFalse(automationWindowContains(2, 60, tuesdayOnly, 22 * 60, 2 * 60))
        assertTrue(automationWindowContains(2, 23 * 60, tuesdayOnly, 22 * 60, 2 * 60))
        val sunday = automationDayBit(7)
        assertTrue(automationWindowContains(1, 60, sunday, 22 * 60, 2 * 60))
        val mondayAndTuesday = automationDayBit(1) or automationDayBit(2)
        assertTrue(automationWindowContains(2, 60, mondayAndTuesday, 22 * 60, 2 * 60))
        assertFalse(automationWindowContains(4, 60, mondayAndTuesday, 22 * 60, 2 * 60))
    }

    @Test
    fun windowHelpersRejectInvalidInputsSafely() {
        val all = ALL_DAYS_MASK
        assertFalse(automationWindowContains(0, 60, all, 0, 120))
        assertFalse(automationWindowContains(8, 60, all, 0, 120))
        assertFalse(automationWindowContains(1, -1, all, 0, 120))
        assertFalse(automationWindowContains(1, 1440, all, 0, 120))
        assertFalse(automationWindowContains(1, 60, 0, 0, 120))
        assertFalse(automationWindowContains(1, 60, 0x80, 0, 120))
        assertFalse(automationWindowContains(1, 60, all, 10, null))
        assertFalse(automationWindowContains(1, 60, all, null, 10))
        assertFalse(automationWindowContains(1, 60, all, -1, 120))
        assertFalse(automationWindowContains(1, 60, all, 0, 1440))
    }

    @Test
    fun engineFiltersDisabledInvalidAndNonMatchingTriggers() {
        val rules =
            listOf(
                radioRule(id = "disabled", enabled = false),
                radioRule(id = "invalid", uuid = ""),
                radioRule(id = "other", trigger = AutomationTriggerKind.WIFI_CONNECTED),
                radioRule(id = "match"),
            )
        val plan =
            AutomationEngine.plan(
                rules,
                AutomationEvent(AutomationTriggerKind.CAR_CONNECTED, 1, 600),
            )
        assertEquals(listOf("match"), plan.matched.map { it.id })
        assertEquals("match", plan.playbackRule?.id)
        assertNull(plan.carProfileRule)
    }

    @Test
    fun engineSortsByPositionThenId() {
        val rules =
            listOf(
                radioRule(id = "b", position = 1),
                radioRule(id = "c", position = 0),
                radioRule(id = "a", position = 1),
                radioRule(id = "d", position = -1),
            )
        val plan =
            AutomationEngine.plan(
                rules,
                AutomationEvent(AutomationTriggerKind.CAR_CONNECTED, 1, 600),
            )
        assertEquals(listOf("d", "c", "a", "b"), plan.matched.map { it.id })
        assertEquals("d", plan.playbackRule?.id)
    }

    @Test
    fun enginePicksFirstPlaybackAndFirstCarProfileSeparately() {
        val rules =
            listOf(
                rule(
                    id = "car-first",
                    position = 0,
                    action = AutomationActionKind.APPLY_CAR_PROFILE,
                    carPresetKey = "rock",
                ),
                rule(
                    id = "car-second",
                    position = 1,
                    action = AutomationActionKind.APPLY_CAR_PROFILE,
                ),
                rule(
                    id = "podcast",
                    position = 2,
                    action = AutomationActionKind.CONTINUE_PODCAST,
                ),
                radioRule(id = "radio", position = 3),
                rule(
                    id = "music",
                    position = 4,
                    action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                    radioUuid = "",
                ),
            )
        val plan =
            AutomationEngine.plan(
                rules,
                AutomationEvent(AutomationTriggerKind.CAR_CONNECTED, 1, 600),
            )
        assertEquals(
            listOf("car-first", "car-second", "podcast", "radio", "music"),
            plan.matched.map { it.id },
        )
        assertEquals("podcast", plan.playbackRule?.id)
        assertEquals("car-first", plan.carProfileRule?.id)
    }

    @Test
    fun engineHonorsDaysAndOptionalWindowsForEventTriggers() {
        val monday = automationDayBit(1)
        val tuesday = automationDayBit(2)
        val rules =
            listOf(
                radioRule(
                    id = "monday-window",
                    daysMask = monday,
                    startMinute = 8 * 60,
                    endMinute = 9 * 60,
                ),
                radioRule(id = "tuesday-only", daysMask = tuesday),
                radioRule(id = "monday-day", daysMask = monday),
            )
        val event = AutomationEvent(AutomationTriggerKind.CAR_CONNECTED, 1, 8 * 60 + 30)
        val plan = AutomationEngine.plan(rules, event)
        assertEquals(listOf("monday-day", "monday-window"), plan.matched.map { it.id })

        val outside = AutomationEngine.plan(
            rules,
            AutomationEvent(AutomationTriggerKind.CAR_CONNECTED, 1, 9 * 60),
        )
        assertEquals(listOf("monday-day"), outside.matched.map { it.id })
    }

    @Test
    fun engineMatchesTimeWindowOnlyForTimeWindowEventsInsideWindow() {
        val rules =
            listOf(
                radioRule(
                    id = "window",
                    trigger = AutomationTriggerKind.TIME_WINDOW,
                    startMinute = 22 * 60,
                    endMinute = 2 * 60,
                ),
                radioRule(
                    id = "car",
                    trigger = AutomationTriggerKind.CAR_CONNECTED,
                    startMinute = 22 * 60,
                    endMinute = 2 * 60,
                ),
            )
        val inside =
            AutomationEngine.plan(
                rules,
                AutomationEvent(AutomationTriggerKind.TIME_WINDOW, 2, 60),
            )
        assertEquals(listOf("window"), inside.matched.map { it.id })
        val outside =
            AutomationEngine.plan(
                rules,
                AutomationEvent(AutomationTriggerKind.TIME_WINDOW, 2, 2 * 60),
            )
        assertTrue(outside.matched.isEmpty())
        val carAtNight =
            AutomationEngine.plan(
                rules,
                AutomationEvent(AutomationTriggerKind.CAR_CONNECTED, 1, 23 * 60),
            )
        assertEquals(listOf("car"), carAtNight.matched.map { it.id })
    }

    @Test
    fun radioResolverMatchesFavoriteUuidTrimmedAndHttpsOnly() {
        val good = station(uuid = "abc")
        val favorites = listOf(station(uuid = "other"), good)
        assertSame(
            good,
            resolveAutomationRadio(rule(radioUuid = " abc "), favorites),
        )
        assertNull(resolveAutomationRadio(rule(radioUuid = " abc "), listOf(station(uuid = "abc", url = "http://insecure"))))
        assertNull(resolveAutomationRadio(rule(radioUuid = "missing"), favorites))
        assertNull(resolveAutomationRadio(rule(radioUuid = "  "), favorites))
    }

    @Test
    fun favoritesResolverFiltersPlayableLikedInLibraryAndDedupesInOrder() {
        val tracks =
            listOf(
                track("a", liked = true, local = true),
                track("b", liked = false, available = true),
                track("c", liked = true, available = true),
                track("d", liked = true, local = false, available = false),
                track("e", liked = true, available = true, inLibrary = false),
                track("a", liked = true, available = true),
            )
        val queue =
            resolveAutomationMusicQueue(
                rule(musicSource = AutomationMusicSource.FAVORITES),
                LibraryState(tracks = tracks),
            )
        assertEquals(listOf("a", "c"), queue.map { it.id })
    }

    @Test
    fun offlineResolverKeepsInLibraryLocalNonTemporaryAndDedupes() {
        val tracks =
            listOf(
                track("a", local = true),
                track("b", local = false, available = true),
                track("c", local = true, temporary = true),
                track("d", local = true, inLibrary = false),
                track("e", local = true, available = false),
                track("a", local = true),
            )
        val queue =
            resolveAutomationMusicQueue(
                rule(musicSource = AutomationMusicSource.OFFLINE),
                LibraryState(tracks = tracks),
            )
        assertEquals(listOf("a", "e"), queue.map { it.id })
    }

    @Test
    fun playlistResolverPreservesOrderPlayabilityDedupeAndMissingPlaylist() {
        val tracks =
            listOf(
                track("a", available = true, inLibrary = false),
                track("b", local = false, available = false),
                track("c", local = true),
                track("d", local = true),
                track("e", available = true),
            )
        val state =
            LibraryState(
                tracks = tracks,
                playlists =
                    listOf(
                        Playlist(
                            id = 5,
                            name = "Mix",
                            tracks = listOf("e", "b", "missing", "a", "c", "a", "d"),
                        )
                    ),
            )
        val queue =
            resolveAutomationMusicQueue(
                rule(
                    musicSource = AutomationMusicSource.PLAYLIST,
                    playlistId = 5,
                    action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                ),
                state,
            )
        assertEquals(listOf("e", "a", "c", "d"), queue.map { it.id })
        assertTrue(
            resolveAutomationMusicQueue(
                rule(musicSource = AutomationMusicSource.PLAYLIST, playlistId = 99),
                state,
            ).isEmpty()
        )
        assertTrue(
            resolveAutomationMusicQueue(
                rule(musicSource = AutomationMusicSource.PLAYLIST, playlistId = null),
                state,
            ).isEmpty()
        )
    }

    @Test
    fun musicQueueCapsAtMaxTracksIncludingNonPositiveLimit() {
        val tracks = (1..10).map { track("t$it", liked = true, available = true) }
        val state = LibraryState(tracks = tracks)
        val base = rule(musicSource = AutomationMusicSource.FAVORITES)
        assertEquals(4, resolveAutomationMusicQueue(base, state, maxTracks = 4).size)
        assertEquals(
            listOf("t1", "t2", "t3", "t4"),
            resolveAutomationMusicQueue(base, state, maxTracks = 4).map { it.id },
        )
        assertTrue(resolveAutomationMusicQueue(base, state, maxTracks = 0).isEmpty())
        assertTrue(resolveAutomationMusicQueue(base, state, maxTracks = -1).isEmpty())
    }

    @Test
    fun shuffleIsDeterministicPerNormalizedRuleIdAndDoesNotMutateInput() {
        val tracks = (1..12).map { track("t$it", liked = true, available = true) }
        val state = LibraryState(tracks = tracks)
        val a = rule(id = "rule-a", musicSource = AutomationMusicSource.FAVORITES, shuffle = true)
        val aAgain = rule(id = " Rule-A ", musicSource = AutomationMusicSource.FAVORITES, shuffle = true)
        val b = rule(id = "rule-b", musicSource = AutomationMusicSource.FAVORITES, shuffle = true)
        val first = resolveAutomationMusicQueue(a, state)
        val second = resolveAutomationMusicQueue(a, state)
        val normalized = resolveAutomationMusicQueue(aAgain, state)
        val other = resolveAutomationMusicQueue(b, state)
        assertEquals(first.map { it.id }, second.map { it.id })
        assertEquals(first.map { it.id }, normalized.map { it.id })
        assertNotEquals(first.map { it.id }, other.map { it.id })
        assertNotEquals(tracks.map { it.id }, first.map { it.id })
        assertEquals(tracks.map { it.id }, tracks.map { it.id })
        assertEquals(12, first.size)
    }

    @Test
    fun shuffledQueueStillCapsAtMaxTracks() {
        val tracks = (1..12).map { track("t$it", liked = true, available = true) }
        val state = LibraryState(tracks = tracks)
        val shuffled = rule(id = "seed", musicSource = AutomationMusicSource.FAVORITES, shuffle = true)
        val full = resolveAutomationMusicQueue(shuffled, state)
        val capped = resolveAutomationMusicQueue(shuffled, state, maxTracks = 5)
        assertEquals(full.take(5).map { it.id }, capped.map { it.id })
    }

    @Test
    fun podcastEpisodeSelectionPrefersContinueThenUnplayedLast() {
        assertEquals(
            "continue",
            resolveAutomationPodcastEpisodeId(" continue ", "last", lastEpisodePlayed = false),
        )
        assertEquals(
            "last",
            resolveAutomationPodcastEpisodeId("  ", " last ", lastEpisodePlayed = false),
        )
        assertEquals(
            "last",
            resolveAutomationPodcastEpisodeId(null, "last", lastEpisodePlayed = false),
        )
        assertNull(resolveAutomationPodcastEpisodeId(null, "last", lastEpisodePlayed = true))
        assertNull(resolveAutomationPodcastEpisodeId("", "", lastEpisodePlayed = false))
        assertNull(resolveAutomationPodcastEpisodeId("   ", "  ", lastEpisodePlayed = false))
    }

    @Test
    fun carPresetResolverHandlesBlankValidCustomAndInvalid() {
        assertNull(automationCarPreset(rule(carPresetKey = "")))
        assertNull(automationCarPreset(rule(carPresetKey = "   ")))
        assertEquals(EqualizerPreset.ROCK, automationCarPreset(rule(carPresetKey = "rock")))
        assertEquals(EqualizerPreset.BASS, automationCarPreset(rule(carPresetKey = " BASS ")))
        assertEquals(EqualizerPreset.OFF, automationCarPreset(rule(carPresetKey = "off")))
        assertNull(automationCarPreset(rule(carPresetKey = "custom")))
        assertNull(automationCarPreset(rule(carPresetKey = "CUSTOM")))
        assertNull(automationCarPreset(rule(carPresetKey = "nonsense")))
    }

    @Test
    fun carPresetOptionsExcludeCustomAndMatchValidKeys() {
        val options = automationCarPresetOptions()
        val keys = validAutomationCarPresetKeys()
        assertFalse(EqualizerPreset.CUSTOM in options)
        assertEquals(options.map { it.key }, keys)
        assertEquals(
            listOf("off", "flat", "rock", "pop", "jazz", "bass", "vocal"),
            keys,
        )
        assertTrue(isValidAutomationCarPresetKey("ROCK"))
        assertFalse(isValidAutomationCarPresetKey("custom"))
        assertFalse(isValidAutomationCarPresetKey(""))
    }

    @Test
    fun playlistExistsHelperUsesStatePlaylists() {
        val state = LibraryState(playlists = listOf(Playlist(id = 3, name = "P", tracks = emptyList())))
        assertTrue(automationPlaylistExists(rule(playlistId = 3), state))
        assertFalse(automationPlaylistExists(rule(playlistId = 4), state))
        assertFalse(automationPlaylistExists(rule(playlistId = null), state))
    }

    @Test
    fun sharedAutomationSourceHasNoAndroidImports() {
        var current: File? = File("").absoluteFile
        var root: File? = null
        repeat(5) {
            val candidate = current ?: return@repeat
            if (File(candidate, "shared/src/main/kotlin/app/spotygram/AutomationRules.kt").isFile) {
                root = candidate
                return@repeat
            }
            current = candidate.parentFile
        }
        val source = File(root!!, "shared/src/main/kotlin/app/spotygram/AutomationRules.kt").readText()
        assertFalse(source.contains("android."))
        assertFalse(source.contains("androidx."))
    }
}
