package app.spotygram

import org.json.JSONArray
import org.json.JSONObject

enum class RadioFavoriteResult {
    ADDED,
    REMOVED,
    LIMIT,
    FAILED,
    INVALID,
    HTTPS_ONLY,
}

/**
 * Persistent radio favorites and recents backed by [Preferences].
 *
 * Each list is stored as a versioned envelope `{"version":1,"stations":[...]}` under its
 * own key. Loading is defensive: a missing, malformed, empty or wrong-version envelope
 * yields an empty list and never throws. Stations are deduplicated by UUID while keeping
 * insertion order; favorites cap at [FAVORITES_CAP] and recents at [RECENTS_CAP].
 *
 * The store keeps whatever it is given. HTTPS eligibility for Android playback is a
 * repository policy, not a storage rule, so an existing snapshot is never dropped only
 * because a stream is temporarily unavailable over HTTP.
 */
class RadioStore(private val prefs: Preferences) {
    fun favorites(): List<RadioStation> = load(FAVORITES_KEY)

    fun recents(): List<RadioStation> = load(RECENTS_KEY)

    /**
     * Adds [station] when absent or removes it when present. Returns the new favorite
     * state. A blank UUID is ignored and reported as not favorite; adding beyond
     * [FAVORITES_CAP] is rejected instead of silently truncating the list.
     */
    fun toggleFavorite(station: RadioStation): Boolean =
        when (toggleFavoriteResult(station)) {
            RadioFavoriteResult.ADDED -> true
            else -> false
        }

    /**
     * Detailed toggle used by the UI so a full list, an HTTPS rejection and a failed commit
     * are not all reported as the same state.
     */
    fun toggleFavoriteResult(station: RadioStation): RadioFavoriteResult {
        if (station.uuid.isBlank()) return RadioFavoriteResult.INVALID
        val current = favorites()
        val existing = current.any { it.uuid == station.uuid }
        if (!existing) {
            val updated = dedupe(current + station)
            if (updated.size > FAVORITES_CAP) return RadioFavoriteResult.LIMIT
            return if (save(FAVORITES_KEY, updated, FAVORITES_CAP)) {
                RadioFavoriteResult.ADDED
            } else {
                RadioFavoriteResult.FAILED
            }
        }
        return if (
            save(FAVORITES_KEY, current.filterNot { it.uuid == station.uuid }, FAVORITES_CAP)
        ) {
            RadioFavoriteResult.REMOVED
        } else {
            RadioFavoriteResult.FAILED
        }
    }

    fun isFavorite(uuid: String): Boolean =
        uuid.isNotBlank() && favorites().any { it.uuid == uuid }

    /**
     * Moves a favourite from [fromIndex] to [toIndex] while keeping every station. Out-of-range
     * or no-op moves are ignored and report false so the UI can skip a redundant save.
     */
    fun reorderFavorites(fromIndex: Int, toIndex: Int): Boolean {
        val current = favorites()
        if (fromIndex !in current.indices || toIndex !in current.indices) return false
        if (fromIndex == toIndex) return false
        val updated = current.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        return save(FAVORITES_KEY, updated, FAVORITES_CAP)
    }

    /** Moves [station] to the front, deduplicating by UUID and capping the list. */
    fun recordRecent(station: RadioStation) {
        if (station.uuid.isBlank()) return
        save(RECENTS_KEY, dedupe(listOf(station) + recents()), RECENTS_CAP)
    }

    /** Replaces cached snapshots of the same UUID in both favorites and recents. */
    fun refresh(station: RadioStation) {
        if (station.uuid.isBlank()) return
        replace(FAVORITES_KEY, FAVORITES_CAP, station)
        replace(RECENTS_KEY, RECENTS_CAP, station)
    }

    private fun replace(key: String, cap: Int, station: RadioStation) {
        val current = load(key)
        if (current.none { it.uuid == station.uuid }) return
        save(key, current.map { if (it.uuid == station.uuid) station else it }, cap)
    }

    private fun load(key: String): List<RadioStation> {
        val raw = runCatching { prefs.getString(key, null) }.getOrNull()
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val envelope = JSONObject(raw)
            if (envelope.optInt("version", 0) != VERSION) return emptyList()
            val array = envelope.optJSONArray("stations") ?: return emptyList()
            buildList {
                for (index in 0 until array.length()) {
                    array.optJSONObject(index)?.let(RadioStation::fromJson)?.let(::add)
                }
            }
        }
            .getOrDefault(emptyList())
            .let(::dedupe)
            .take(capFor(key))
    }

    private fun save(key: String, stations: List<RadioStation>, cap: Int): Boolean {
        val bounded = dedupe(stations).take(cap)
        val envelope =
            JSONObject()
                .put("version", VERSION)
                .put(
                    "stations",
                    JSONArray().apply {
                        for (station in bounded) put(station.toJson())
                    },
                )
        return runCatching { prefs.edit().putString(key, envelope.toString()).commit() }
            .getOrDefault(false)
    }

    private fun dedupe(stations: List<RadioStation>): List<RadioStation> {
        val seen = LinkedHashMap<String, RadioStation>()
        for (station in stations) {
            if (station.uuid.isNotBlank()) seen.putIfAbsent(station.uuid, station)
        }
        return seen.values.toList()
    }

    private fun capFor(key: String): Int =
        when (key) {
            RECENTS_KEY -> RECENTS_CAP
            else -> FAVORITES_CAP
        }

    companion object {
        const val FAVORITES_KEY = "radio_favorites"
        const val RECENTS_KEY = "radio_recents"
        const val VERSION = 1
        const val FAVORITES_CAP = 200
        const val RECENTS_CAP = 30
    }
}
