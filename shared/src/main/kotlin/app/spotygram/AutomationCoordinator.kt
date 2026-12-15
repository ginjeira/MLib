package app.spotygram

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class AutomationExecutionResult {
    STARTED,
    CAR_PROFILE_APPLIED,
    NO_MATCH,
    NO_PLAYER,
    ALREADY_PLAYING,
    ON_COOLDOWN,
    NO_FAVORITE,
    RADIO_UNAVAILABLE,
    RADIO_HTTPS_ONLY,
    RADIO_FAILED,
    NO_PODCAST,
    PODCAST_FAILED,
    NO_TRACKS,
    PLAYBACK_FAILED,
    NO_CAR_SESSION,
    BUSY,
    INVALID,
    FAILED,
}

data class AutomationTimeParts(
    val isoDayOfWeek: Int,
    val minuteOfDay: Int,
)

data class AutomationEventOutcome(
    val matched: Boolean,
    val playbackStarted: Boolean,
    val playbackResult: AutomationExecutionResult?,
    val carProfileResult: AutomationExecutionResult?,
    val cooldown: Boolean = false,
    val executedRuleIds: Set<String> = emptySet(),
)

fun automationTimeParts(
    nowMillis: Long,
    timeZone: TimeZone = TimeZone.getDefault(),
): AutomationTimeParts {
    val calendar = GregorianCalendar(timeZone)
    calendar.timeInMillis = nowMillis
    val calendarDay = calendar.get(Calendar.DAY_OF_WEEK)
    val isoDay = if (calendarDay == Calendar.SUNDAY) 7 else calendarDay - 1
    val minute = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
    return AutomationTimeParts(isoDay, minute)
}

class AutomationRuntimeGate(val cooldownMs: Long = 60_000L) {
    private val lock = Any()
    private val lastClaimed = HashMap<String, Long>()

    fun claim(ruleIds: Collection<String>, nowMillis: Long): Set<String> {
        val allowed = LinkedHashSet<String>()
        val cooldown = cooldownMs.coerceAtLeast(0L)
        synchronized(lock) {
            for (id in ruleIds) {
                if (id.isBlank()) continue
                if (id in allowed) continue
                val last = lastClaimed[id]
                val claimable =
                    last == null ||
                        cooldown <= 0L ||
                        !withinCooldown(last, nowMillis, cooldown)
                if (claimable) {
                    allowed += id
                    lastClaimed[id] = nowMillis
                }
            }
        }
        return allowed
    }

    fun reset() {
        synchronized(lock) { lastClaimed.clear() }
    }

    private fun withinCooldown(last: Long, now: Long, cooldown: Long): Boolean {
        if (now < last) return false
        val elapsed = now - last
        if (elapsed < 0L) return false
        return elapsed < cooldown
    }
}

class AutomationCoordinator(
    private val app: SpotygramApp,
    private val gate: AutomationRuntimeGate = AutomationRuntimeGate(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val timeZone: TimeZone? = null,
    private val rulesProvider: (() -> List<AutomationRule>)? = null,
    private val rulesLoader: (suspend () -> Unit)? = null,
) {
    private val eventMutex = Mutex()
    private val carConnectionMutex = Mutex()
    private val playbackActions =
        setOf(
            AutomationActionKind.PLAY_FAVORITE_RADIO,
            AutomationActionKind.CONTINUE_PODCAST,
            AutomationActionKind.PLAY_MUSIC_QUEUE,
        )

    fun planForEvent(kind: AutomationTriggerKind): AutomationPlan {
        val parts = automationTimeParts(clock(), resolveTimeZone())
        return previewPlan(kind, parts.isoDayOfWeek, parts.minuteOfDay)
    }

    fun previewPlan(
        kind: AutomationTriggerKind,
        isoDayOfWeek: Int,
        minuteOfDay: Int,
    ): AutomationPlan =
        AutomationEngine.plan(
            currentRules(),
            AutomationEvent(kind, isoDayOfWeek, minuteOfDay),
        )

    fun hasCarConnectedPlaybackRule(): Boolean {
        val parts = automationTimeParts(clock(), resolveTimeZone())
        val plan =
            AutomationEngine.plan(
                currentRules(),
                AutomationEvent(
                    AutomationTriggerKind.CAR_CONNECTED,
                    parts.isoDayOfWeek,
                    parts.minuteOfDay,
                ),
            )
        return plan.playbackRule != null
    }

    /**
     * Fire-and-forget dispatcher. The Boolean reports whether the event matches a rule at
     * dispatch time; execution, cooldown and action results are observed through [handleEvent].
     */
    fun triggerEvent(kind: AutomationTriggerKind, onlyRuleIds: Set<String>? = null): Boolean {
        val matched = planEvent(kind, onlyRuleIds, clock(), resolveTimeZone()).matched.isNotEmpty()
        if (!app.scope.isActive) return false
        return try {
            app.scope.launch {
                try {
                    handleEvent(kind, onlyRuleIds)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                }
            }
            matched
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Loads rules, plans the event and executes the car profile then the first playback rule
     * sequentially while holding the event mutex. Concurrent events wait for the lock and then
     * re-plan/re-check cooldown instead of being dropped; cooldown is only claimed after the
     * lock is acquired and never when the event does not match. When [onlyRuleIds] is non-null,
     * only rules in that set are planned. Setting [respectCooldown] to false bypasses the gate.
     */
    suspend fun handleEvent(
        kind: AutomationTriggerKind,
        onlyRuleIds: Set<String>? = null,
        respectCooldown: Boolean = true,
    ): AutomationEventOutcome =
        eventMutex.withLock {
            ensureRulesReady()
            val now = clock()
            val zone = resolveTimeZone()
            val rules =
                if (onlyRuleIds == null) {
                    currentRules()
                } else {
                    currentRules().filter { it.id in onlyRuleIds }
                }
            val parts = automationTimeParts(now, zone)
            val plan =
                AutomationEngine.plan(
                    rules,
                    AutomationEvent(kind, parts.isoDayOfWeek, parts.minuteOfDay),
                )
            if (plan.matched.isEmpty()) {
                return@withLock AutomationEventOutcome(
                    matched = false,
                    playbackStarted = false,
                    playbackResult = null,
                    carProfileResult = null,
                )
            }
            val allowedIds =
                if (respectCooldown) {
                    val claimed = gate.claim(plan.matched.map { it.id }, now)
                    if (claimed.isEmpty()) {
                        return@withLock AutomationEventOutcome(
                            matched = true,
                            playbackStarted = false,
                            playbackResult = null,
                            carProfileResult = null,
                            cooldown = true,
                        )
                    }
                    claimed
                } else {
                    plan.matched.mapTo(LinkedHashSet()) { it.id }
                }
            val allowedRules = plan.matched.filter { it.id in allowedIds }
            val carProfileRule =
                allowedRules.firstOrNull {
                    automationAction(it) == AutomationActionKind.APPLY_CAR_PROFILE
                }
            val playbackRule =
                allowedRules.firstOrNull { automationAction(it) in playbackActions }
            val executed = linkedSetOf<String>()
            var carProfileResult: AutomationExecutionResult? = null
            var playbackResult: AutomationExecutionResult? = null
            if (carProfileRule != null) {
                carProfileResult = executeRuleAction(carProfileRule)
                executed += carProfileRule.id
            }
            if (playbackRule != null) {
                playbackResult = executeRuleAction(playbackRule)
                executed += playbackRule.id
            }
            AutomationEventOutcome(
                matched = true,
                playbackStarted = playbackResult == AutomationExecutionResult.STARTED,
                playbackResult = playbackResult,
                carProfileResult = carProfileResult,
                cooldown = false,
                executedRuleIds = executed,
            )
        }

    /**
     * Runs a car connection automation flow serialized with other car connection callbacks.
     * For a new car session the legacy auto-resume runs only when the automation did not
     * actually start playback. For an additional controller connection automation is skipped,
     * and the legacy resume runs only when no enabled, time-valid car-connected playback rule
     * exists (avoiding a duplicate start while automation owns car playback).
     */
    suspend fun handleCarConnection(wasCar: Boolean, legacyResume: () -> Unit) {
        carConnectionMutex.withLock {
            if (!wasCar) {
                val outcome = handleEvent(AutomationTriggerKind.CAR_CONNECTED)
                if (!outcome.playbackStarted) legacyResume()
            } else {
                ensureRulesReady()
                if (!hasCarConnectedPlaybackRule()) legacyResume()
            }
        }
    }

    /**
     * Manual rule execution does not wait for an event in flight: it returns [BUSY] instead of
     * queuing behind [handleEvent], preserving the existing UI contract.
     */
    suspend fun executeRuleNow(rule: AutomationRule): AutomationExecutionResult {
        if (!validateAutomationRule(rule).valid) return AutomationExecutionResult.INVALID
        if (!eventMutex.tryLock()) return AutomationExecutionResult.BUSY
        return try {
            try {
                executeRuleAction(rule)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                AutomationExecutionResult.FAILED
            }
        } finally {
            eventMutex.unlock()
        }
    }

    fun runRuleNow(
        rule: AutomationRule,
        onResult: (AutomationExecutionResult) -> Unit,
    ) {
        app.scope.launch {
            val result = executeRuleNow(rule)
            withContext(Dispatchers.Main.immediate) { onResult(result) }
        }
    }

    fun runActionNow(
        rule: AutomationRule,
        onResult: (AutomationExecutionResult) -> Unit,
    ) = runRuleNow(rule, onResult)

    suspend fun resolveContinuePodcast(
        episode: PodcastEpisode? = null,
    ): Pair<PodcastShow, PodcastEpisode>? =
        when (val resolution = resolvePodcastForAutomation(episode)) {
            is PodcastResolution.Ready -> resolution.show to resolution.episode
            else -> null
        }

    suspend fun canContinuePodcast(): Boolean =
        resolvePodcastForAutomation() is PodcastResolution.Ready

    private fun resolveTimeZone(): TimeZone = timeZone ?: TimeZone.getDefault()

    private fun currentRules(): List<AutomationRule> =
        rulesProvider?.invoke() ?: app.automations.rules.value

    private fun planEvent(
        kind: AutomationTriggerKind,
        onlyRuleIds: Set<String>?,
        now: Long,
        zone: TimeZone,
    ): AutomationPlan {
        val rules =
            if (onlyRuleIds == null) {
                currentRules()
            } else {
                currentRules().filter { it.id in onlyRuleIds }
            }
        val parts = automationTimeParts(now, zone)
        return AutomationEngine.plan(
            rules,
            AutomationEvent(kind, parts.isoDayOfWeek, parts.minuteOfDay),
        )
    }

    private suspend fun ensureRulesReady() {
        val loader = rulesLoader
        if (loader != null) {
            try {
                loader()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
            }
            return
        }
        if (rulesProvider != null) return
        try {
            app.awaitLibrary()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
        }
        try {
            app.automations.ensureLoaded()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
        }
    }

    private suspend fun executeRuleAction(rule: AutomationRule): AutomationExecutionResult {
        val action = automationAction(rule) ?: return AutomationExecutionResult.INVALID
        return try {
            when (action) {
                AutomationActionKind.PLAY_FAVORITE_RADIO -> playFavoriteRadio(rule)
                AutomationActionKind.CONTINUE_PODCAST -> continuePodcast()
                AutomationActionKind.PLAY_MUSIC_QUEUE -> playMusicQueue(rule)
                AutomationActionKind.APPLY_CAR_PROFILE -> applyCarProfile(rule)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            AutomationExecutionResult.FAILED
        }
    }

    private suspend fun playFavoriteRadio(
        rule: AutomationRule,
    ): AutomationExecutionResult =
        withContext(Dispatchers.Main.immediate) {
            val favorites = app.radio.favorites.value
            val uuid = rule.radioUuid.trim()
            if (uuid.isEmpty()) return@withContext AutomationExecutionResult.NO_FAVORITE
            val favorite =
                favorites.firstOrNull { it.uuid.trim() == uuid }
                    ?: return@withContext AutomationExecutionResult.NO_FAVORITE
            if (!favorite.isHttpsPlayable) {
                return@withContext AutomationExecutionResult.RADIO_HTTPS_ONLY
            }
            val station =
                resolveAutomationRadio(rule, favorites)
                    ?: return@withContext AutomationExecutionResult.NO_FAVORITE
            if (app.player == null) return@withContext AutomationExecutionResult.NO_PLAYER
            if (app.player?.isPlaying == true) {
                return@withContext AutomationExecutionResult.ALREADY_PLAYING
            }
            when (app.radio.playAndRecordResult(station)) {
                RadioPlayResult.STARTED -> AutomationExecutionResult.STARTED
                RadioPlayResult.UNAVAILABLE -> AutomationExecutionResult.RADIO_UNAVAILABLE
                RadioPlayResult.HTTPS_ONLY -> AutomationExecutionResult.RADIO_HTTPS_ONLY
                RadioPlayResult.FAILED -> AutomationExecutionResult.RADIO_FAILED
            }
        }

    private sealed class PodcastResolution {
        data class Ready(
            val show: PodcastShow,
            val episode: PodcastEpisode,
        ) : PodcastResolution()

        object None : PodcastResolution()

        object NonPlayable : PodcastResolution()
    }

    private suspend fun continuePodcast(): AutomationExecutionResult {
        val precheck =
            withContext(Dispatchers.Main.immediate) {
                when {
                    app.player == null -> AutomationExecutionResult.NO_PLAYER
                    app.player?.isPlaying == true -> AutomationExecutionResult.ALREADY_PLAYING
                    else -> null
                }
            }
        if (precheck != null) return precheck
        val resolution = resolvePodcastForAutomation()
        val ready =
            when (resolution) {
                is PodcastResolution.Ready -> resolution
                PodcastResolution.None -> return AutomationExecutionResult.NO_PODCAST
                PodcastResolution.NonPlayable -> return AutomationExecutionResult.PODCAST_FAILED
            }
        return withContext(Dispatchers.Main.immediate) {
            if (app.player == null) return@withContext AutomationExecutionResult.NO_PLAYER
            if (app.player?.isPlaying == true) {
                return@withContext AutomationExecutionResult.ALREADY_PLAYING
            }
            if (app.playPodcastEpisode(ready.show, ready.episode)) {
                AutomationExecutionResult.STARTED
            } else {
                AutomationExecutionResult.PODCAST_FAILED
            }
        }
    }

    private suspend fun resolvePodcastForAutomation(
        fallbackEpisode: PodcastEpisode? = null,
    ): PodcastResolution =
        withContext(Dispatchers.IO) {
            val podcasts = app.podcasts
            val shows = podcasts.shows.value.associateBy { it.id }
            val continues = podcasts.continueListening.value.filter { !it.played }
            val orderedContinues =
                continues.sortedByDescending { shows[it.showId]?.subscribed == true }
            var nonPlayable = false
            for (episode in orderedContinues) {
                val show = shows[episode.showId] ?: podcasts.show(episode.showId) ?: continue
                if (!podcastAudioPlayable(episode)) {
                    nonPlayable = true
                    continue
                }
                return@withContext PodcastResolution.Ready(show, episode)
            }
            val lastEpisode =
                fallbackEpisode
                    ?: app.lastPodcastEpisodeId()?.let { podcasts.episodeById(it) }
            if (lastEpisode != null && !lastEpisode.played) {
                val show =
                    shows[lastEpisode.showId] ?: podcasts.show(lastEpisode.showId) ?: return@withContext if (nonPlayable) {
                        PodcastResolution.NonPlayable
                    } else {
                        PodcastResolution.None
                    }
                if (podcastAudioPlayable(lastEpisode)) {
                    return@withContext PodcastResolution.Ready(show, lastEpisode)
                }
                nonPlayable = true
            }
            if (nonPlayable) PodcastResolution.NonPlayable else PodcastResolution.None
        }

    private suspend fun playMusicQueue(
        rule: AutomationRule,
    ): AutomationExecutionResult {
        val state = withContext(Dispatchers.Main.immediate) { app.library.state.value }
        val tracks = withContext(Dispatchers.Default) { resolveAutomationMusicQueue(rule, state) }
        if (tracks.isEmpty()) return AutomationExecutionResult.NO_TRACKS
        return withContext(Dispatchers.Main.immediate) {
            val playback =
                app.playback ?: return@withContext AutomationExecutionResult.NO_PLAYER
            val player = app.player ?: return@withContext AutomationExecutionResult.NO_PLAYER
            if (player.isPlaying) return@withContext AutomationExecutionResult.ALREADY_PLAYING
            val started =
                playback.startAndReport(
                    tracks = tracks,
                    index = 0,
                    order = PlaybackOrder.ORDERED,
                    repeat = Player.REPEAT_MODE_OFF,
                    persistMode = false,
                    sourcePlaylistId =
                        if (rule.musicSource == AutomationMusicSource.PLAYLIST) {
                            rule.playlistId
                        } else {
                            null
                        },
                )
            if (started) {
                AutomationExecutionResult.STARTED
            } else {
                AutomationExecutionResult.PLAYBACK_FAILED
            }
        }
    }

    private suspend fun applyCarProfile(
        rule: AutomationRule,
    ): AutomationExecutionResult =
        withContext(Dispatchers.Main.immediate) {
            val key = rule.carPresetKey.trim()
            if (key.isEmpty()) {
                return@withContext if (app.carSession.value) {
                    AutomationExecutionResult.CAR_PROFILE_APPLIED
                } else {
                    AutomationExecutionResult.NO_CAR_SESSION
                }
            }
            val preset =
                automationCarPreset(rule)
                    ?: return@withContext AutomationExecutionResult.INVALID
            app.changeEqualizerPreset(preset.key, EqualizerTarget.CAR)
            AutomationExecutionResult.CAR_PROFILE_APPLIED
        }
}
