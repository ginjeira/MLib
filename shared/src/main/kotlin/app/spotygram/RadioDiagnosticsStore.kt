package app.spotygram

import org.json.JSONArray
import org.json.JSONObject

/** One localization-safe radio diagnostic event. Event codes are stable ASCII identifiers. */
data class RadioDiagnosticEvent(
    val timestampMillis: Long = 0L,
    val stationUuid: String = "",
    val stationName: String = "",
    val url: String = "",
    val event: String = "",
    val detail: String? = null,
    val errorCode: String? = null,
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("timestampMillis", timestampMillis)
            .put("stationUuid", stationUuid)
            .put("stationName", stationName)
            .put("url", url)
            .put("event", event)
            .put("detail", detail ?: JSONObject.NULL)
            .put("errorCode", errorCode ?: JSONObject.NULL)

    companion object {
        const val LOAD_ERROR = "load_error"
        const val PLAYER_ERROR = "player_error"
        const val PROBE_OK = "probe_ok"
        const val PROBE_FAILED = "probe_failed"
        const val FAILOVER_SELECTED = "failover_selected"

        fun fromJson(row: JSONObject): RadioDiagnosticEvent? {
            val event = row.text("event")
            if (event.isEmpty()) return null
            return RadioDiagnosticEvent(
                timestampMillis = row.optLong("timestampMillis", 0L),
                stationUuid = row.text("stationUuid"),
                stationName = row.text("stationName"),
                url = row.text("url"),
                event = event,
                detail = row.optionalText("detail"),
                errorCode = row.optionalText("errorCode"),
            )
        }

        private fun JSONObject.text(key: String): String =
            when (val value = opt(key)) {
                null, JSONObject.NULL -> ""
                else ->
                    value.toString().trim().trim('\uFEFF').filterNot(Char::isISOControl)
            }

        private fun JSONObject.optionalText(key: String): String? =
            text(key).takeIf { it.isNotEmpty() }
    }
}

/**
 * Local-only bounded ring of radio diagnostic events persisted as a versioned JSON envelope.
 * Loading is defensive and a malformed or wrong-version payload yields an empty list.
 */
class RadioDiagnosticsStore(private val prefs: Preferences? = null) {
    private val lock = Any()
    private val events = ArrayList<RadioDiagnosticEvent>()

    init {
        loadFromPrefs()
    }

    /** Immutable snapshot ordered oldest to newest. */
    fun all(): List<RadioDiagnosticEvent> = synchronized(lock) { events.toList() }

    /** Reloads persisted diagnostics and returns an immutable snapshot. */
    fun load(): List<RadioDiagnosticEvent> {
        loadFromPrefs()
        return all()
    }

    fun append(event: RadioDiagnosticEvent): Boolean {
        if (event.event.isBlank()) return false
        synchronized(lock) {
            events += event
            while (events.size > MAX_EVENTS) {
                events.removeAt(0)
            }
            persistLocked()
        }
        return true
    }

    fun appendDiagnostic(event: RadioDiagnosticEvent): Boolean = append(event)

    fun clear() {
        synchronized(lock) {
            events.clear()
            persistLocked()
        }
    }

    fun clearDiagnostics() {
        clear()
    }

    private fun loadFromPrefs() {
        val loaded = ArrayList<RadioDiagnosticEvent>()
        val preferences = prefs
        if (preferences != null) {
            val raw = runCatching { preferences.getString(KEY, null) }.getOrNull()
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val envelope = JSONObject(raw)
                    if (envelope.optInt("version", 0) != VERSION) return@runCatching
                    val array = envelope.optJSONArray("events") ?: return@runCatching
                    for (index in 0 until array.length()) {
                        array.optJSONObject(index)
                            ?.let(RadioDiagnosticEvent::fromJson)
                            ?.let(loaded::add)
                    }
                }
            }
        }
        synchronized(lock) {
            events.clear()
            events.addAll(loaded.takeLast(MAX_EVENTS))
        }
    }

    private fun persistLocked() {
        val preferences = prefs ?: return
        val array =
            JSONArray().apply {
                for (event in events) put(event.toJson())
            }
        val payload = JSONObject().put("version", VERSION).put("events", array).toString()
        runCatching { preferences.edit().putString(KEY, payload).apply() }
    }

    companion object {
        const val KEY = "radio_diagnostics_v1"
        const val VERSION = 1
        const val MAX_EVENTS = 200
    }
}
