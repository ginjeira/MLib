package app.spotygram

data class CrossfadeEnvelopeRecord(
    val trackId: String,
    val fileKey: String = "",
    val sourceSize: Long = 0L,
    val sourceMtime: Long = 0L,
    val analysisVersion: Int = ENVELOPE_ANALYSIS_VERSION,
    val analyzedAt: Long = 0L,
    val summary: TrackEnvelopeSummary = TrackEnvelopeSummary(),
)

private val CROSSFADE_ENVELOPE_COLUMNS =
    listOf(
        "track_id" to "TEXT PRIMARY KEY",
        "file_key" to "TEXT NOT NULL DEFAULT ''",
        "source_size" to "INTEGER NOT NULL DEFAULT 0",
        "source_mtime" to "INTEGER NOT NULL DEFAULT 0",
        "analysis_version" to "INTEGER NOT NULL DEFAULT 0",
        "analyzed_at" to "INTEGER NOT NULL DEFAULT 0",
        "head_silence_ms" to "INTEGER NOT NULL DEFAULT 0",
        "head_attack_ms" to "INTEGER NOT NULL DEFAULT 0",
        "tail_silence_ms" to "INTEGER NOT NULL DEFAULT 0",
        "tail_fade_ms" to "INTEGER NOT NULL DEFAULT 0",
        "body_rms_dbfs" to "REAL NOT NULL DEFAULT -120",
        "duration_ms" to "INTEGER NOT NULL DEFAULT 0",
    )

private fun createCrossfadeEnvelopeTableSql(): String =
    "CREATE TABLE IF NOT EXISTS crossfade_envelopes(" +
        CROSSFADE_ENVELOPE_COLUMNS.joinToString(",") { (name, definition) -> "$name $definition" } +
        ")"

internal fun createCrossfadeEnvelopeStorage(db: SqlDatabase) {
    fun existingColumns(): Set<String> =
        db.rawQuery("PRAGMA table_info(crossfade_envelopes)", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(1))
            }
        }
    var existing = existingColumns()
    if (existing.isNotEmpty() && "track_id" !in existing) {
        // A cache table without its key cannot be repaired losslessly; it is local,
        // recomputable data, so rebuild it with the canonical schema instead of adding a
        // nullable track_id that would allow duplicate rows.
        db.execSQL("DROP TABLE crossfade_envelopes")
        existing = emptySet()
    }
    if (existing.isEmpty()) {
        db.execSQL(createCrossfadeEnvelopeTableSql())
    } else {
        for ((name, definition) in CROSSFADE_ENVELOPE_COLUMNS) {
            if (name !in existing && name != "track_id") {
                db.execSQL("ALTER TABLE crossfade_envelopes ADD COLUMN $name $definition")
            }
        }
    }
    // Repair tables whose track_id column lacked a unique constraint and may contain
    // unkeyed or duplicate rows before enforcing one.
    db.execSQL(
        "DELETE FROM crossfade_envelopes WHERE track_id IS NULL OR TRIM(track_id)=''"
    )
    db.execSQL(
        "DELETE FROM crossfade_envelopes WHERE rowid NOT IN (SELECT MAX(rowid) FROM crossfade_envelopes GROUP BY track_id)"
    )
    db.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS crossfade_envelopes_track_id ON crossfade_envelopes(track_id)"
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS crossfade_envelopes_version ON crossfade_envelopes(analysis_version)"
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS crossfade_envelopes_file_key ON crossfade_envelopes(file_key)"
    )
}

fun CrossfadeEnvelopeRecord.isFresh(
    fileKey: String? = null,
    sourceSize: Long = 0L,
    sourceMtime: Long = 0L,
    analysisVersion: Int = ENVELOPE_ANALYSIS_VERSION,
): Boolean {
    if (this.analysisVersion != analysisVersion) return false
    val requestedFileKey = fileKey?.trim().orEmpty()
    if (requestedFileKey.isNotEmpty() && this.fileKey != requestedFileKey) return false
    if (sourceSize > 0L && this.sourceSize != sourceSize) return false
    if (sourceMtime > 0L && this.sourceMtime != sourceMtime) return false
    return true
}

class CrossfadeEnvelopeStore(private val db: SqlDatabase) {
    fun get(trackId: String): CrossfadeEnvelopeRecord? =
        safe(null) {
            val id = trackId.trim()
            if (id.isEmpty()) return@safe null
            db.rawQuery(
                    "SELECT track_id,file_key,source_size,source_mtime,analysis_version,analyzed_at,head_silence_ms,head_attack_ms,tail_silence_ms,tail_fade_ms,body_rms_dbfs,duration_ms FROM crossfade_envelopes WHERE track_id=?",
                    arrayOf(id),
                )
                .use { cursor ->
                    if (!cursor.moveToFirst()) null else cursor.record()
                }
        }

    fun put(record: CrossfadeEnvelopeRecord): Boolean =
        safe(false) {
            val id = record.trackId.trim()
            if (id.isEmpty()) return@safe false
            val summary = record.summary
            val bodyRms =
                if (summary.bodyRmsDbfs.isFinite()) summary.bodyRmsDbfs
                else -120.0
            db.execSQL(
                "INSERT OR REPLACE INTO crossfade_envelopes(track_id,file_key,source_size,source_mtime,analysis_version,analyzed_at,head_silence_ms,head_attack_ms,tail_silence_ms,tail_fade_ms,body_rms_dbfs,duration_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(
                    id,
                    record.fileKey,
                    record.sourceSize.coerceAtLeast(0L),
                    record.sourceMtime.coerceAtLeast(0L),
                    record.analysisVersion,
                    record.analyzedAt.coerceAtLeast(0L),
                    summary.headSilenceMs.coerceAtLeast(0L),
                    summary.headAttackMs.coerceAtLeast(0L),
                    summary.tailSilenceMs.coerceAtLeast(0L),
                    summary.tailFadeMs.coerceAtLeast(0L),
                    bodyRms,
                    summary.durationMs.coerceAtLeast(0L),
                ),
            )
            true
        }

    fun delete(trackId: String): Boolean =
        safe(false) {
            val id = trackId.trim()
            if (id.isEmpty()) return@safe false
            db.delete("crossfade_envelopes", "track_id=?", arrayOf(id))
            true
        }

    fun clear(): Boolean =
        safe(false) {
            db.delete("crossfade_envelopes", null, null)
            true
        }

    fun getFresh(
        trackId: String,
        fileKey: String? = null,
        sourceSize: Long = 0L,
        sourceMtime: Long = 0L,
        analysisVersion: Int = ENVELOPE_ANALYSIS_VERSION,
    ): CrossfadeEnvelopeRecord? {
        val record = get(trackId) ?: return null
        return if (record.isFresh(fileKey, sourceSize, sourceMtime, analysisVersion)) record else null
    }

    private fun SqlCursor.record(): CrossfadeEnvelopeRecord {
        val analysisVersion = intOrZero(4)
        val summary =
            TrackEnvelopeSummary(
                headSilenceMs = longOrZero(6).coerceAtLeast(0L),
                headAttackMs = longOrZero(7).coerceAtLeast(0L),
                tailSilenceMs = longOrZero(8).coerceAtLeast(0L),
                tailFadeMs = longOrZero(9).coerceAtLeast(0L),
                bodyRmsDbfs = doubleOr(10, -120.0),
                durationMs = longOrZero(11).coerceAtLeast(0L),
                analysisVersion = analysisVersion,
            )
        return CrossfadeEnvelopeRecord(
            trackId = getString(0),
            fileKey = getString(1),
            sourceSize = longOrZero(2).coerceAtLeast(0L),
            sourceMtime = longOrZero(3).coerceAtLeast(0L),
            analysisVersion = analysisVersion,
            analyzedAt = longOrZero(5).coerceAtLeast(0L),
            summary = summary,
        )
    }

    private fun SqlCursor.longOrZero(index: Int): Long =
        getString(index).trim().toLongOrNull() ?: 0L

    private fun SqlCursor.intOrZero(index: Int): Int =
        longOrZero(index).let {
            if (it > Int.MAX_VALUE) Int.MAX_VALUE else if (it < Int.MIN_VALUE) Int.MIN_VALUE else it.toInt()
        }

    private fun SqlCursor.doubleOr(index: Int, default: Double): Double =
        getString(index).trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: default

    private inline fun <T> safe(default: T, block: () -> T): T =
        try {
            block()
        } catch (_: Exception) {
            default
        }
}
