package app.spotygram

import java.util.Locale
import org.json.JSONObject

internal const val AUTOMATION_TRAVEL_PRESET = "travel"
private const val AUTOMATION_TRAVEL_MODE_KEY = "travel_mode_enabled"
private const val AUTOMATION_META_TABLE = "automation_meta"
private const val AUTOMATION_RULES_TABLE = "automation_rules"

private val AUTOMATION_RULE_ALTER_COLUMNS =
    listOf(
        "name" to "TEXT NOT NULL DEFAULT ''",
        "enabled" to "INTEGER NOT NULL DEFAULT 0",
        "position" to "INTEGER NOT NULL DEFAULT 0",
        "trigger_kind" to "TEXT NOT NULL DEFAULT ''",
        "trigger_params" to "TEXT NOT NULL DEFAULT '{}'",
        "action_kind" to "TEXT NOT NULL DEFAULT ''",
        "action_params" to "TEXT NOT NULL DEFAULT '{}'",
        "preset" to "TEXT NOT NULL DEFAULT ''",
        "created_at" to "INTEGER NOT NULL DEFAULT 0",
        "updated_at" to "INTEGER NOT NULL DEFAULT 0",
    )

private const val CREATE_AUTOMATION_RULES_SQL =
    "CREATE TABLE IF NOT EXISTS automation_rules(id TEXT PRIMARY KEY, name TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 0, position INTEGER NOT NULL DEFAULT 0, trigger_kind TEXT NOT NULL, trigger_params TEXT NOT NULL DEFAULT '{}', action_kind TEXT NOT NULL, action_params TEXT NOT NULL DEFAULT '{}', preset TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL DEFAULT 0)"

private const val CREATE_AUTOMATION_META_SQL =
    "CREATE TABLE IF NOT EXISTS automation_meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)"

private fun tableColumnInfo(db: SqlDatabase, table: String): Map<String, Int> =
    db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
        buildMap {
            while (cursor.moveToNext()) {
                put(cursor.getString(1), cursor.getInt(5))
            }
        }
    }

private fun repairAutomationRuleTable(db: SqlDatabase): Boolean {
    val columns = tableColumnInfo(db, AUTOMATION_RULES_TABLE)
    if (columns.isEmpty()) {
        db.execSQL(CREATE_AUTOMATION_RULES_SQL)
        return false
    }
    if ("id" !in columns) {
        // A table without its primary key cannot be repaired predictably; rebuild it.
        db.execSQL("DROP TABLE $AUTOMATION_RULES_TABLE")
        db.execSQL(CREATE_AUTOMATION_RULES_SQL)
        return false
    }
    for ((name, definition) in AUTOMATION_RULE_ALTER_COLUMNS) {
        if (name !in columns) {
            db.execSQL("ALTER TABLE $AUTOMATION_RULES_TABLE ADD COLUMN $name $definition")
        }
    }
    return columns["id"] != 1
}

private fun repairAutomationMetaTable(db: SqlDatabase) {
    val columns = tableColumnInfo(db, AUTOMATION_META_TABLE)
    if (columns.isEmpty()) {
        db.execSQL(CREATE_AUTOMATION_META_SQL)
        return
    }
    if ("key" !in columns || "value" !in columns) {
        db.execSQL("DROP TABLE $AUTOMATION_META_TABLE")
        db.execSQL(CREATE_AUTOMATION_META_SQL)
    }
}

private fun parseStoredLong(raw: String, default: Long): Long =
    raw.trim().toLongOrNull()
        ?: raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
        ?: default

private fun parseStoredInt(raw: String, default: Int): Int {
    val value = parseStoredLong(raw, default.toLong())
    return when {
        value > Int.MAX_VALUE -> Int.MAX_VALUE
        value < Int.MIN_VALUE -> Int.MIN_VALUE
        else -> value.toInt()
    }
}

private fun parseStoredBool(raw: String): Boolean =
    when (raw.trim().lowercase(Locale.ROOT)) {
        "1",
        "true" -> true
        else -> false
    }

private data class RepairedAutomationRow(
    val rowId: Long,
    val rawId: String,
    val rawPosition: String,
    val rule: AutomationRule,
)

private fun repairAutomationRows(db: SqlDatabase) {
    db.execSQL("DELETE FROM $AUTOMATION_RULES_TABLE WHERE id IS NULL OR TRIM(id)=''")
    val decodedRows = mutableListOf<RepairedAutomationRow>()
    val invalidRowIds = mutableListOf<Long>()
    db.rawQuery(
            "SELECT rowid,id,name,enabled,position,trigger_kind,trigger_params,action_kind,action_params,preset,created_at,updated_at FROM $AUTOMATION_RULES_TABLE",
            null,
        )
        .use { cursor ->
            while (cursor.moveToNext()) {
                val rowId = cursor.getLong(0)
                val rawId = cursor.getString(1)
                val rawPosition = cursor.getString(4)
                val rule =
                    decodeRule(
                        idRaw = rawId,
                        nameRaw = cursor.getString(2),
                        enabledRaw = cursor.getString(3),
                        positionRaw = rawPosition,
                        triggerKindRaw = cursor.getString(5),
                        triggerParamsRaw = cursor.getString(6),
                        actionKindRaw = cursor.getString(7),
                        actionParamsRaw = cursor.getString(8),
                        presetRaw = cursor.getString(9),
                        createdAtRaw = cursor.getString(10),
                        updatedAtRaw = cursor.getString(11),
                    )
                if (rule == null) {
                    invalidRowIds += rowId
                } else {
                    decodedRows += RepairedAutomationRow(rowId, rawId, rawPosition, rule)
                }
            }
        }
    for (rowId in invalidRowIds) {
        db.execSQL("DELETE FROM $AUTOMATION_RULES_TABLE WHERE rowid=?", arrayOf<Any?>(rowId))
    }
    val rowsById = LinkedHashMap<String, RepairedAutomationRow>()
    for (row in decodedRows) {
        val existing = rowsById[row.rule.id]
        if (existing == null || row.rowId > existing.rowId) {
            rowsById[row.rule.id] = row
        }
    }
    for (row in decodedRows) {
        val keeper = rowsById[row.rule.id]
        if (keeper == null || keeper.rowId != row.rowId) {
            db.execSQL("DELETE FROM $AUTOMATION_RULES_TABLE WHERE rowid=?", arrayOf<Any?>(row.rowId))
        }
    }
    val ordered =
        rowsById.values.sortedWith(
            compareBy<RepairedAutomationRow> { it.rule.position }.thenBy { it.rule.id }
        )
    val kept = ordered.take(MAX_RULES)
    for (row in ordered.drop(MAX_RULES)) {
        db.execSQL("DELETE FROM $AUTOMATION_RULES_TABLE WHERE rowid=?", arrayOf<Any?>(row.rowId))
    }
    kept.forEachIndexed { index, row ->
        val trimmedId = row.rule.id
        val needsIdUpdate = row.rawId != trimmedId
        val needsPositionUpdate = row.rawPosition.trim() != index.toString()
        if (needsIdUpdate || needsPositionUpdate) {
            db.execSQL(
                "UPDATE $AUTOMATION_RULES_TABLE SET id=?, position=? WHERE rowid=?",
                arrayOf<Any?>(trimmedId, index, row.rowId),
            )
        }
    }
}

/**
 * Creates and repairs the local-only automation rules storage idempotently.
 * These tables are never part of [LibraryState], export or cloud sync.
 */
internal fun createAutomationStorage(db: SqlDatabase) {
    val needsUniqueIdIndex = repairAutomationRuleTable(db)
    repairAutomationMetaTable(db)
    repairAutomationRows(db)
    if (needsUniqueIdIndex) {
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS automation_rules_id_unique ON automation_rules(id)"
        )
    }
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS automation_rules_position ON automation_rules(position, id)"
    )
}

internal fun isAutomationTravelRule(rule: AutomationRule): Boolean =
    rule.preset.trim().equals(AUTOMATION_TRAVEL_PRESET, ignoreCase = true)

private fun encodeTriggerParams(rule: AutomationRule): String =
    JSONObject()
        .put("daysMask", rule.daysMask)
        .apply {
            rule.startMinute?.let { put("startMinute", it) }
            rule.endMinute?.let { put("endMinute", it) }
        }
        .toString()

private fun encodeActionParams(rule: AutomationRule): String =
    JSONObject()
        .put("radioUuid", rule.radioUuid)
        .put("musicSource", rule.musicSource.name)
        .put("shuffle", rule.shuffle)
        .put("carPresetKey", rule.carPresetKey)
        .apply {
            rule.playlistId?.let { put("playlistId", it) }
        }
        .toString()

private fun parseParamsObject(raw: String): JSONObject? =
    try {
        JSONObject(raw)
    } catch (_: Exception) {
        null
    }

private fun jsonInt(obj: JSONObject, key: String, default: Int): Int {
    if (!obj.has(key) || obj.isNull(key)) return default
    return when (val value = obj.opt(key)) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull() ?: default
        else -> default
    }
}

private fun jsonNullableInt(obj: JSONObject, key: String): Int? {
    if (!obj.has(key) || obj.isNull(key)) return null
    return when (val value = obj.opt(key)) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    }
}

private fun jsonNullableLong(obj: JSONObject, key: String): Long? {
    if (!obj.has(key) || obj.isNull(key)) return null
    return when (val value = obj.opt(key)) {
        is Number -> value.toLong()
        is String -> value.trim().toLongOrNull()
        else -> null
    }
}

private fun jsonBool(obj: JSONObject, key: String, default: Boolean): Boolean {
    if (!obj.has(key) || obj.isNull(key)) return default
    return when (val value = obj.opt(key)) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        is String ->
            when (value.trim().lowercase(Locale.ROOT)) {
                "1",
                "true" -> true
                "0",
                "false" -> false
                else -> default
            }
        else -> default
    }
}

private fun jsonString(obj: JSONObject, key: String, default: String): String {
    if (!obj.has(key) || obj.isNull(key)) return default
    return when (val value = obj.opt(key)) {
        is String -> value
        else -> default
    }
}

private fun decodeRule(
    idRaw: String,
    nameRaw: String,
    enabledRaw: String,
    positionRaw: String,
    triggerKindRaw: String,
    triggerParamsRaw: String,
    actionKindRaw: String,
    actionParamsRaw: String,
    presetRaw: String,
    createdAtRaw: String,
    updatedAtRaw: String,
): AutomationRule? {
    val id = idRaw.trim()
    if (id.isEmpty()) return null
    val trigger =
        AutomationTriggerKind.entries.firstOrNull { it.name == triggerKindRaw.trim() }
            ?: return null
    val action =
        actionKindRaw.trim().let { raw ->
            if (raw.isEmpty()) {
                null
            } else {
                AutomationActionKind.entries.firstOrNull { it.name == raw } ?: return null
            }
        }
    val triggerParams = parseParamsObject(triggerParamsRaw) ?: return null
    val actionParams = parseParamsObject(actionParamsRaw) ?: return null
    val musicSourceRaw = jsonString(actionParams, "musicSource", AutomationMusicSource.FAVORITES.name)
    val musicSource =
        AutomationMusicSource.entries.firstOrNull {
            it.name.equals(musicSourceRaw.trim(), ignoreCase = true)
        } ?: AutomationMusicSource.FAVORITES
    val rule =
        AutomationRule(
            id = id,
            name = nameRaw,
            enabled = parseStoredBool(enabledRaw),
            position = parseStoredInt(positionRaw, 0),
            trigger = trigger,
            daysMask = jsonInt(triggerParams, "daysMask", ALL_DAYS_MASK),
            startMinute = jsonNullableInt(triggerParams, "startMinute"),
            endMinute = jsonNullableInt(triggerParams, "endMinute"),
            radioUuid = jsonString(actionParams, "radioUuid", ""),
            musicSource = musicSource,
            playlistId = jsonNullableLong(actionParams, "playlistId"),
            shuffle = jsonBool(actionParams, "shuffle", false),
            carPresetKey = jsonString(actionParams, "carPresetKey", ""),
            preset = presetRaw,
            createdAt = parseStoredLong(createdAtRaw, 0L).coerceAtLeast(0L),
            updatedAt = parseStoredLong(updatedAtRaw, 0L).coerceAtLeast(0L),
            action = action,
        )
    return if (validateAutomationRule(rule).valid) rule else null
}

/**
 * Synchronous defensive SQLite store for local automation rules and travel mode.
 * Callers must run this off the UI thread. Methods never throw on malformed input
 * or database failure.
 */
class AutomationStore(private val db: SqlDatabase) {
    fun loadRules(): List<AutomationRule> = loadRulesOrNull() ?: emptyList()

    internal fun loadRulesOrNull(): List<AutomationRule>? =
        try {
            val decoded =
                db.rawQuery(
                        "SELECT id,name,enabled,position,trigger_kind,trigger_params,action_kind,action_params,preset,created_at,updated_at FROM automation_rules",
                        null,
                    )
                    .use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) {
                                val rule =
                                    decodeRule(
                                        idRaw = cursor.getString(0),
                                        nameRaw = cursor.getString(1),
                                        enabledRaw = cursor.getString(2),
                                        positionRaw = cursor.getString(3),
                                        triggerKindRaw = cursor.getString(4),
                                        triggerParamsRaw = cursor.getString(5),
                                        actionKindRaw = cursor.getString(6),
                                        actionParamsRaw = cursor.getString(7),
                                        presetRaw = cursor.getString(8),
                                        createdAtRaw = cursor.getString(9),
                                        updatedAtRaw = cursor.getString(10),
                                    )
                                if (rule != null) add(rule)
                            }
                        }
                    }
            val seen = HashSet<String>()
            val sorted =
                decoded
                    .asSequence()
                    .filter { seen.add(it.id) }
                    .sortedWith(compareBy<AutomationRule> { it.position }.thenBy { it.id })
                    .toList()
            val needsPositionRepair =
                sorted.any { it.position < 0 } ||
                    sorted.map { it.position }.distinct().size != sorted.size
            val canonical =
                if (needsPositionRepair) {
                    sorted.mapIndexed { index, rule -> rule.copy(position = index) }
                } else {
                    sorted
                }
            canonical.take(MAX_RULES)
        } catch (_: Exception) {
            null
        }

    fun putRule(rule: AutomationRule): Boolean =
        safe(false) {
            val id = rule.id.trim()
            if (id.isEmpty()) return@safe false
            val normalized = rule.copy(id = id)
            if (!validateAutomationRule(normalized).valid) return@safe false
            val storedIds =
                db.rawQuery(
                        "SELECT id FROM automation_rules WHERE TRIM(id)=?",
                        arrayOf(id),
                    )
                    .use { cursor ->
                        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
                    }
            val exists = storedIds.isNotEmpty()
            if (!exists && count() >= MAX_RULES) return@safe false
            val sanitized =
                normalized.copy(
                    position = normalized.position.coerceAtLeast(0),
                    createdAt = normalized.createdAt.coerceAtLeast(0L),
                    updatedAt = normalized.updatedAt.coerceAtLeast(0L),
                )
            db.transaction {
                if (storedIds.any { it != id } || storedIds.size > 1) {
                    execSQL(
                        "DELETE FROM automation_rules WHERE TRIM(id)=?",
                        arrayOf<Any?>(id),
                    )
                }
                insertRule(this, sanitized)
            }
            true
        }

    fun deleteRule(id: String): Boolean =
        safe(false) {
            val cleanId = id.trim()
            if (cleanId.isEmpty()) return@safe false
            db.delete("automation_rules", "TRIM(id)=?", arrayOf(cleanId)) > 0
        }

    /**
     * Replaces every stored rule in one transaction, preserving each rule's supplied position.
     * When [travelModeEnabled] is non-null, the meta flag is updated in the same transaction.
     */
    fun replaceRules(
        rules: List<AutomationRule>,
        travelModeEnabled: Boolean? = null,
    ): Boolean =
        safe(false) {
            if (rules.size > MAX_RULES) return@safe false
            val prepared =
                rules.map { rule ->
                    rule.copy(
                        id = rule.id.trim(),
                        position = rule.position.coerceAtLeast(0),
                        createdAt = rule.createdAt.coerceAtLeast(0L),
                        updatedAt = rule.updatedAt.coerceAtLeast(0L),
                    )
                }
            if (
                prepared.any { it.id.isEmpty() || !validateAutomationRule(it).valid } ||
                    prepared.map { it.id }.distinct().size != prepared.size
            ) {
                return@safe false
            }
            db.transaction {
                execSQL("DELETE FROM automation_rules")
                prepared.forEach { rule -> insertRule(this, rule) }
                if (travelModeEnabled != null) {
                    writeTravelModeLocked(this, travelModeEnabled)
                }
            }
            true
        }

    fun travelModeEnabled(): Boolean = travelModeEnabledOrNull() ?: false

    internal fun travelModeEnabledOrNull(): Boolean? =
        try {
            db.rawQuery(
                    "SELECT value FROM automation_meta WHERE key=?",
                    arrayOf(AUTOMATION_TRAVEL_MODE_KEY),
                )
                .use { cursor ->
                    if (!cursor.moveToFirst()) false else parseStoredBool(cursor.getString(0))
                }
        } catch (_: Exception) {
            null
        }

    fun setTravelModeEnabled(enabled: Boolean): Boolean =
        safe(false) {
            writeTravelModeLocked(db, enabled)
            true
        }

    fun clearRules(): Boolean =
        safe(false) {
            db.delete("automation_rules", null, null)
            true
        }

    fun clear(): Boolean =
        safe(false) {
            db.transaction {
                execSQL("DELETE FROM automation_rules")
                delete("automation_meta", null, null)
            }
            true
        }

    fun count(): Int = loadRulesOrNull()?.size ?: 0

    private fun insertRule(db: SqlDatabase, rule: AutomationRule) {
        db.execSQL(
            "INSERT OR REPLACE INTO automation_rules(id,name,enabled,position,trigger_kind,trigger_params,action_kind,action_params,preset,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(
                rule.id,
                rule.name,
                if (rule.enabled) 1 else 0,
                rule.position,
                rule.trigger.name,
                encodeTriggerParams(rule),
                rule.action?.name.orEmpty(),
                encodeActionParams(rule),
                rule.preset,
                rule.createdAt,
                rule.updatedAt,
            ),
        )
    }

    private fun writeTravelModeLocked(db: SqlDatabase, enabled: Boolean) {
        db.execSQL(
            "INSERT OR REPLACE INTO automation_meta(key,value) VALUES(?,?)",
            arrayOf<Any?>(AUTOMATION_TRAVEL_MODE_KEY, if (enabled) "1" else "0"),
        )
    }

    private inline fun <T> safe(default: T, block: () -> T): T =
        try {
            block()
        } catch (_: Exception) {
            default
        }
}
