package app.spotygram

import java.util.Locale

const val ALL_DAYS_MASK = 0x7F
const val MAX_RULES = 50
const val AUTOMATION_NAME_MAX_CHARS = 80

enum class AutomationTriggerKind {
    CAR_CONNECTED,
    HEADSET_CONNECTED,
    WIFI_CONNECTED,
    NETWORK_LOST,
    BATTERY_LOW,
    TIME_WINDOW,
}

enum class AutomationActionKind {
    PLAY_FAVORITE_RADIO,
    CONTINUE_PODCAST,
    PLAY_MUSIC_QUEUE,
    APPLY_CAR_PROFILE,
}

enum class AutomationMusicSource {
    FAVORITES,
    OFFLINE,
    PLAYLIST,
}

enum class AutomationIssue {
    INVALID_ID,
    INVALID_NAME,
    INVALID_TRIGGER,
    INVALID_DAYS,
    INVALID_WINDOW,
    MISSING_RADIO,
    MISSING_PLAYLIST,
    INVALID_CAR_PROFILE,
    INVALID_ACTION,
}

data class AutomationValidation(
    val valid: Boolean,
    val issues: Set<AutomationIssue>,
)

data class AutomationRule(
    val id: String,
    val name: String,
    val enabled: Boolean = false,
    val position: Int = 0,
    val trigger: AutomationTriggerKind,
    val daysMask: Int = ALL_DAYS_MASK,
    val startMinute: Int? = null,
    val endMinute: Int? = null,
    val radioUuid: String = "",
    val musicSource: AutomationMusicSource = AutomationMusicSource.FAVORITES,
    val playlistId: Long? = null,
    val shuffle: Boolean = false,
    val carPresetKey: String = "",
    val preset: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    /** Optional explicit action. When null, the action is inferred from the preset/action fields. */
    val action: AutomationActionKind? = null,
)

fun automationDayBit(isoDayOfWeek: Int): Int =
    if (isoDayOfWeek in 1..7) 1 shl (isoDayOfWeek - 1) else 0

/**
 * Pure window matcher. Local day bits use ISO weekdays: Monday is bit 0, Sunday is bit 6.
 * A start/end pair with start less than end is inclusive at start and exclusive at end.
 * A start greater than end crosses midnight; the whole window belongs to the start day's bit,
 * so the continuation after midnight requires the previous day's bit, not the current day's.
 * Equal start/end times (and omitted start/end) mean the full selected day.
 */
fun automationWindowContains(
    isoDayOfWeek: Int,
    minuteOfDay: Int,
    daysMask: Int,
    startMinute: Int?,
    endMinute: Int?,
): Boolean {
    if (minuteOfDay !in 0..1439) return false
    if (daysMask == 0 || (daysMask and ALL_DAYS_MASK.inv()) != 0) return false
    val todayBit = automationDayBit(isoDayOfWeek)
    if (todayBit == 0) return false
    if (startMinute == null && endMinute == null) {
        return (daysMask and todayBit) != 0
    }
    if (startMinute == null || endMinute == null) return false
    if (startMinute !in 0..1439 || endMinute !in 0..1439) return false
    if (startMinute == endMinute) return (daysMask and todayBit) != 0
    if (startMinute < endMinute) {
        return (daysMask and todayBit) != 0 &&
            minuteOfDay >= startMinute &&
            minuteOfDay < endMinute
    }
    if (minuteOfDay >= startMinute) return (daysMask and todayBit) != 0
    if (minuteOfDay < endMinute) {
        val previousDay = if (isoDayOfWeek == 1) 7 else isoDayOfWeek - 1
        return (daysMask and automationDayBit(previousDay)) != 0
    }
    return false
}

private fun actionFromPreset(preset: String): AutomationActionKind? {
    val raw = preset.trim()
    if (raw.isEmpty()) return null
    val normalized = raw.lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
    return when (normalized) {
        "play_favorite_radio", "favorite_radio", "favourite_radio", "play_radio", "radio" ->
            AutomationActionKind.PLAY_FAVORITE_RADIO
        "continue_podcast", "continue_listening", "podcast" -> AutomationActionKind.CONTINUE_PODCAST
        "play_music_queue", "music_queue", "play_music", "music", "queue" ->
            AutomationActionKind.PLAY_MUSIC_QUEUE
        "apply_car_profile", "car_profile", "car_preset", "car" ->
            AutomationActionKind.APPLY_CAR_PROFILE
        else ->
            AutomationActionKind.entries.firstOrNull {
                it.name.equals(raw, ignoreCase = true) ||
                    it.name.replace("_", "").equals(normalized.replace("_", ""), ignoreCase = true)
            }
    }
}

/** Resolves the rule's action, supporting both explicit actions and legacy field inference. */
fun automationAction(rule: AutomationRule): AutomationActionKind? {
    rule.action?.let { return it }
    actionFromPreset(rule.preset)?.let { return it }
    val hasRadio = rule.radioUuid.isNotBlank()
    val hasMusic =
        rule.playlistId != null ||
            rule.musicSource != AutomationMusicSource.FAVORITES ||
            rule.shuffle
    val hasCar = rule.carPresetKey.isNotBlank()
    if (listOf(hasRadio, hasMusic, hasCar).count { it } > 1) return null
    if (hasRadio) return AutomationActionKind.PLAY_FAVORITE_RADIO
    if (hasMusic) return AutomationActionKind.PLAY_MUSIC_QUEUE
    if (hasCar) return AutomationActionKind.APPLY_CAR_PROFILE
    if (rule.preset.isNotBlank()) return null
    return AutomationActionKind.PLAY_FAVORITE_RADIO
}

fun isValidAutomationCarPresetKey(key: String): Boolean {
    val trimmed = key.trim()
    if (trimmed.isEmpty()) return false
    return EqualizerPreset.entries.any {
        it != EqualizerPreset.CUSTOM && it.key.equals(trimmed, ignoreCase = true)
    }
}

fun validateAutomationRule(rule: AutomationRule): AutomationValidation {
    val issues = linkedSetOf<AutomationIssue>()
    if (rule.id.isBlank()) issues += AutomationIssue.INVALID_ID
    val name = rule.name.trim()
    if (name.isEmpty() || name.length > AUTOMATION_NAME_MAX_CHARS) {
        issues += AutomationIssue.INVALID_NAME
    }
    if (rule.daysMask == 0 || (rule.daysMask and ALL_DAYS_MASK.inv()) != 0) {
        issues += AutomationIssue.INVALID_DAYS
    }
    val start = rule.startMinute
    val end = rule.endMinute
    val hasWindow = start != null && end != null
    val windowValid =
        when {
            start == null && end == null -> true
            start == null || end == null -> false
            else -> start in 0..1439 && end in 0..1439
        }
    if (!windowValid) issues += AutomationIssue.INVALID_WINDOW
    if (rule.trigger == AutomationTriggerKind.TIME_WINDOW && !hasWindow) {
        issues += AutomationIssue.INVALID_WINDOW
    }
    if (rule.trigger == AutomationTriggerKind.TIME_WINDOW && rule.daysMask == 0) {
        issues += AutomationIssue.INVALID_DAYS
    }
    when (automationAction(rule)) {
        null -> issues += AutomationIssue.INVALID_ACTION
        AutomationActionKind.PLAY_FAVORITE_RADIO -> {
            if (rule.radioUuid.isBlank()) issues += AutomationIssue.MISSING_RADIO
        }
        AutomationActionKind.CONTINUE_PODCAST -> Unit
        AutomationActionKind.PLAY_MUSIC_QUEUE -> {
            if (rule.musicSource == AutomationMusicSource.PLAYLIST && rule.playlistId == null) {
                issues += AutomationIssue.MISSING_PLAYLIST
            }
        }
        AutomationActionKind.APPLY_CAR_PROFILE -> {
            val key = rule.carPresetKey.trim()
            if (key.isNotEmpty() && !isValidAutomationCarPresetKey(key)) {
                issues += AutomationIssue.INVALID_CAR_PROFILE
            }
        }
    }
    return AutomationValidation(issues.isEmpty(), issues)
}

data class AutomationEvent(
    val kind: AutomationTriggerKind,
    val isoDayOfWeek: Int,
    val minuteOfDay: Int,
)

data class AutomationPlan(
    val matched: List<AutomationRule>,
    val playbackRule: AutomationRule?,
    val carProfileRule: AutomationRule?,
)

object AutomationEngine {
    private val playbackActions =
        setOf(
            AutomationActionKind.PLAY_FAVORITE_RADIO,
            AutomationActionKind.CONTINUE_PODCAST,
            AutomationActionKind.PLAY_MUSIC_QUEUE,
        )

    fun plan(rules: List<AutomationRule>, event: AutomationEvent): AutomationPlan {
        val matched =
            rules
                .asSequence()
                .filter { it.enabled }
                .filter { validateAutomationRule(it).valid }
                .filter { it.trigger == event.kind }
                .filter {
                    automationWindowContains(
                        event.isoDayOfWeek,
                        event.minuteOfDay,
                        it.daysMask,
                        it.startMinute,
                        it.endMinute,
                    )
                }
                .sortedWith(compareBy<AutomationRule> { it.position }.thenBy { it.id })
                .toList()
        val playbackRule = matched.firstOrNull { automationAction(it) in playbackActions }
        val carProfileRule =
            matched.firstOrNull { automationAction(it) == AutomationActionKind.APPLY_CAR_PROFILE }
        return AutomationPlan(matched, playbackRule, carProfileRule)
    }
}

fun resolveAutomationRadio(rule: AutomationRule, favorites: List<RadioStation>): RadioStation? {
    val uuid = rule.radioUuid.trim()
    if (uuid.isEmpty()) return null
    val station = favorites.firstOrNull { it.uuid.trim() == uuid } ?: return null
    return station.takeIf { it.isHttpsPlayable }
}

private fun distinctTracksById(tracks: List<Track>): List<Track> {
    val seen = HashSet<String>()
    val result = ArrayList<Track>()
    for (track in tracks) {
        if (seen.add(track.id)) result += track
    }
    return result
}

private fun stableShuffleSeed(id: String): Long {
    val normalized = id.trim().lowercase(Locale.ROOT)
    var hash = -3750763034362895579L
    for (byte in normalized.encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xFFL)
        hash *= 1099511628211L
    }
    return hash
}

private fun nextShuffleValue(state: Long): Pair<Long, Long> {
    var nextState = state + -7046029254386353131L
    var z = nextState
    z = (z xor (z ushr 30)) * -4658895280553007687L
    z = (z xor (z ushr 27)) * -7723592293110705685L
    z = z xor (z ushr 31)
    return nextState to z
}

private fun deterministicShuffle(tracks: List<Track>, id: String): List<Track> {
    if (tracks.size < 2) return tracks
    val result = tracks.toMutableList()
    var state = stableShuffleSeed(id)
    for (i in result.lastIndex downTo 1) {
        val (nextState, value) = nextShuffleValue(state)
        state = nextState
        val j = ((value ushr 1) % (i + 1)).toInt()
        val tmp = result[i]
        result[i] = result[j]
        result[j] = tmp
    }
    return result
}

fun resolveAutomationMusicQueue(
    rule: AutomationRule,
    state: LibraryState,
    maxTracks: Int = 500,
): List<Track> {
    if (maxTracks <= 0) return emptyList()
    val selected =
        when (rule.musicSource) {
            AutomationMusicSource.FAVORITES ->
                distinctTracksById(
                    state.tracks.filter {
                        it.inLibrary && (it.local || it.available) && it.liked
                    }
                )
            AutomationMusicSource.OFFLINE ->
                distinctTracksById(
                    state.tracks.filter {
                        it.inLibrary && it.local && !it.temporary
                    }
                )
            AutomationMusicSource.PLAYLIST -> {
                val playlist =
                    state.playlists.firstOrNull { it.id == rule.playlistId } ?: return emptyList()
                val seen = HashSet<String>()
                playlist.tracks.mapNotNull { trackId ->
                    val track = state.byId[trackId] ?: return@mapNotNull null
                    if (!(track.local || track.available)) return@mapNotNull null
                    if (!seen.add(track.id)) return@mapNotNull null
                    track
                }
            }
        }
    val ordered = if (rule.shuffle) deterministicShuffle(selected, rule.id) else selected
    return ordered.take(maxTracks)
}

fun resolveAutomationPodcastEpisodeId(
    continueListeningId: String?,
    lastEpisodeId: String?,
    lastEpisodePlayed: Boolean,
): String? {
    val continueId = continueListeningId?.trim().orEmpty()
    if (continueId.isNotEmpty()) return continueId
    val lastId = lastEpisodeId?.trim().orEmpty()
    if (lastId.isNotEmpty() && !lastEpisodePlayed) return lastId
    return null
}

fun automationCarPresetOptions(): List<EqualizerPreset> =
    EqualizerPreset.entries.filter { it != EqualizerPreset.CUSTOM }

fun validAutomationCarPresetKeys(): List<String> =
    automationCarPresetOptions().map { it.key }

fun automationCarPreset(rule: AutomationRule): EqualizerPreset? {
    val key = rule.carPresetKey.trim()
    if (key.isEmpty()) return null
    return EqualizerPreset.entries.firstOrNull {
        it != EqualizerPreset.CUSTOM && it.key.equals(key, ignoreCase = true)
    }
}

fun automationPlaylistExists(rule: AutomationRule, state: LibraryState): Boolean =
    rule.playlistId?.let { id -> state.playlists.any { it.id == id } } == true
