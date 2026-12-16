package app.spotygram

data class MixAnalysisRecord(
    val trackId: String,
    val fileKey: String = "",
    val sourceSize: Long = 0L,
    val sourceMtime: Long = 0L,
    val analysisVersion: Int = MIX_ANALYSIS_VERSION,
    val analyzedAt: Long = 0L,
    val analysis: TrackMixAnalysis = TrackMixAnalysis(
        bpm = MIX_ANALYSIS_MIN_BPM,
        beatPeriodMs = 0.0,
        firstBeatMs = 0L,
        firstDownbeatMs = 0L,
        confidence = 0f,
        durationMs = 0L,
    ),
)

private const val MIX_ANALYSIS_MIN_PHRASE_BEATS = 1
private const val MIX_ANALYSIS_MAX_PHRASE_BEATS = 64

private val MIX_ANALYSIS_COLUMNS =
    listOf(
        "track_id" to "TEXT PRIMARY KEY",
        "file_key" to "TEXT NOT NULL DEFAULT ''",
        "source_size" to "INTEGER NOT NULL DEFAULT 0",
        "source_mtime" to "INTEGER NOT NULL DEFAULT 0",
        "analysis_version" to "INTEGER NOT NULL DEFAULT 0",
        "analyzed_at" to "INTEGER NOT NULL DEFAULT 0",
        "bpm" to "REAL NOT NULL DEFAULT 60",
        "beat_period_ms" to "REAL NOT NULL DEFAULT 0",
        "first_beat_ms" to "INTEGER NOT NULL DEFAULT 0",
        "first_downbeat_ms" to "INTEGER NOT NULL DEFAULT 0",
        "first_audible_ms" to "INTEGER NOT NULL DEFAULT 0",
        "phrase_beats" to "INTEGER NOT NULL DEFAULT 16",
        "confidence" to "REAL NOT NULL DEFAULT 0",
        "energy" to "REAL NOT NULL DEFAULT 0",
        "duration_ms" to "INTEGER NOT NULL DEFAULT 0",
    )

private fun createMixAnalysisTableSql(): String =
    "CREATE TABLE IF NOT EXISTS mix_analyses(" +
        MIX_ANALYSIS_COLUMNS.joinToString(",") { (name, definition) -> "$name $definition" } +
        ")"

internal fun createMixAnalysisStorage(db: SqlDatabase) {
    fun existingColumns(): Set<String> =
        db.rawQuery("PRAGMA table_info(mix_analyses)", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(1))
            }
        }
    var existing = existingColumns()
    if (existing.isNotEmpty() && "track_id" !in existing) {
        db.execSQL("DROP TABLE mix_analyses")
        existing = emptySet()
    }
    if (existing.isEmpty()) {
        db.execSQL(createMixAnalysisTableSql())
    } else {
        for ((name, definition) in MIX_ANALYSIS_COLUMNS) {
            if (name !in existing && name != "track_id") {
                db.execSQL("ALTER TABLE mix_analyses ADD COLUMN $name $definition")
            }
        }
    }
    db.execSQL(
        "DELETE FROM mix_analyses WHERE track_id IS NULL OR TRIM(track_id)=''"
    )
    db.execSQL(
        "DELETE FROM mix_analyses WHERE rowid NOT IN (SELECT MAX(rowid) FROM mix_analyses GROUP BY track_id)"
    )
    // Old analysis contracts are reanalyzed; never keep stale grids across version bumps.
    MixAnalysisStore(db).deleteStale()
    db.execSQL(
        "CREATE UNIQUE INDEX IF NOT EXISTS mix_analyses_track_id ON mix_analyses(track_id)"
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS mix_analyses_version ON mix_analyses(analysis_version)"
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS mix_analyses_file_key ON mix_analyses(file_key)"
    )
}

fun MixAnalysisRecord.isFresh(
    fileKey: String? = null,
    sourceSize: Long = 0L,
    sourceMtime: Long = 0L,
    analysisVersion: Int = MIX_ANALYSIS_VERSION,
): Boolean {
    if (this.analysisVersion != analysisVersion) return false
    val requestedFileKey = fileKey?.trim().orEmpty()
    if (requestedFileKey.isNotEmpty() && this.fileKey != requestedFileKey) return false
    if (sourceSize > 0L && this.sourceSize != sourceSize) return false
    if (sourceMtime > 0L && this.sourceMtime != sourceMtime) return false
    return true
}

class MixAnalysisStore(private val db: SqlDatabase) {
    fun get(trackId: String): MixAnalysisRecord? =
        safe(null) {
            val id = trackId.trim()
            if (id.isEmpty()) return@safe null
            db.rawQuery(
                    "SELECT track_id,file_key,source_size,source_mtime,analysis_version,analyzed_at,bpm,beat_period_ms,first_beat_ms,first_downbeat_ms,first_audible_ms,phrase_beats,confidence,energy,duration_ms FROM mix_analyses WHERE track_id=?",
                    arrayOf(id),
                )
                .use { cursor ->
                    if (!cursor.moveToFirst()) null else cursor.record()
                }
        }

    fun put(record: MixAnalysisRecord): Boolean =
        safe(false) {
            val id = record.trackId.trim()
            if (id.isEmpty()) return@safe false
            val analysis = record.analysis
            val bpm = sanitizeBpm(analysis.bpm)
            val period = sanitizePeriod(analysis.beatPeriodMs)
            val confidence = sanitizeUnit(analysis.confidence.toDouble())
            val energy = sanitizeUnit(analysis.energy.toDouble())
            val phraseBeats =
                analysis.phraseBeats.coerceIn(
                    MIX_ANALYSIS_MIN_PHRASE_BEATS,
                    MIX_ANALYSIS_MAX_PHRASE_BEATS,
                )
            db.execSQL(
                "INSERT OR REPLACE INTO mix_analyses(track_id,file_key,source_size,source_mtime,analysis_version,analyzed_at,bpm,beat_period_ms,first_beat_ms,first_downbeat_ms,first_audible_ms,phrase_beats,confidence,energy,duration_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(
                    id,
                    record.fileKey,
                    record.sourceSize.coerceAtLeast(0L),
                    record.sourceMtime.coerceAtLeast(0L),
                    record.analysisVersion,
                    record.analyzedAt.coerceAtLeast(0L),
                    bpm,
                    period,
                    analysis.firstBeatMs.coerceAtLeast(0L),
                    analysis.firstDownbeatMs.coerceAtLeast(0L),
                    analysis.firstAudibleMs.coerceAtLeast(0L),
                    phraseBeats,
                    confidence,
                    energy,
                    analysis.durationMs.coerceAtLeast(0L),
                ),
            )
            true
        }

    /** Number of rows whose analysis was produced by another contract version. */
    fun staleCount(analysisVersion: Int = MIX_ANALYSIS_VERSION): Int =
        safe(0) {
            db.rawQuery(
                    "SELECT COUNT(*) FROM mix_analyses WHERE analysis_version<>?",
                    arrayOf(analysisVersion.toString()),
                )
                .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        }

    /** Deletes rows from other contract versions and returns the removed row count. */
    fun deleteStale(analysisVersion: Int = MIX_ANALYSIS_VERSION): Int =
        safe(0) {
            db.delete(
                "mix_analyses",
                "analysis_version<>?",
                arrayOf(analysisVersion.toString()),
            )
        }

    fun delete(trackId: String): Boolean =
        safe(false) {
            val id = trackId.trim()
            if (id.isEmpty()) return@safe false
            db.delete("mix_analyses", "track_id=?", arrayOf(id))
            true
        }

    fun clear(): Boolean =
        safe(false) {
            db.delete("mix_analyses", null, null)
            true
        }

    fun getFresh(
        trackId: String,
        fileKey: String? = null,
        sourceSize: Long = 0L,
        sourceMtime: Long = 0L,
        analysisVersion: Int = MIX_ANALYSIS_VERSION,
    ): MixAnalysisRecord? {
        val record = get(trackId) ?: return null
        return if (record.isFresh(fileKey, sourceSize, sourceMtime, analysisVersion)) record else null
    }

    private fun SqlCursor.record(): MixAnalysisRecord {
        val analysisVersion = intOrZero(4)
        val bpm = sanitizeBpm(doubleOr(6, MIX_ANALYSIS_MIN_BPM))
        val period = sanitizePeriod(doubleOr(7, 0.0))
        val phraseBeats =
            intOr(11, MIX_ANALYSIS_PHRASE_BEATS).coerceIn(
                MIX_ANALYSIS_MIN_PHRASE_BEATS,
                MIX_ANALYSIS_MAX_PHRASE_BEATS,
            )
        val confidence = sanitizeUnit(doubleOr(12, 0.0))
        val energy = sanitizeUnit(doubleOr(13, 0.0))
        val analysis =
            TrackMixAnalysis(
                bpm = bpm,
                beatPeriodMs = period,
                firstBeatMs = longOrZero(8).coerceAtLeast(0L),
                firstDownbeatMs = longOrZero(9).coerceAtLeast(0L),
                firstAudibleMs = longOrZero(10).coerceAtLeast(0L),
                phraseBeats = phraseBeats,
                confidence = confidence.toFloat().coerceIn(0f, 1f),
                energy = energy.toFloat().coerceIn(0f, 1f),
                durationMs = longOrZero(14).coerceAtLeast(0L),
                analysisVersion = analysisVersion,
            )
        return MixAnalysisRecord(
            trackId = getString(0),
            fileKey = getString(1),
            sourceSize = longOrZero(2).coerceAtLeast(0L),
            sourceMtime = longOrZero(3).coerceAtLeast(0L),
            analysisVersion = analysisVersion,
            analyzedAt = longOrZero(5).coerceAtLeast(0L),
            analysis = analysis,
        )
    }

    private fun SqlCursor.longOrZero(index: Int): Long =
        getString(index).trim().toLongOrNull() ?: 0L

    private fun SqlCursor.intOrZero(index: Int): Int =
        longOrZero(index).let {
            if (it > Int.MAX_VALUE) Int.MAX_VALUE else if (it < Int.MIN_VALUE) Int.MIN_VALUE else it.toInt()
        }

    private fun SqlCursor.intOr(index: Int, default: Int): Int =
        getString(index).trim().toIntOrNull() ?: default

    private fun SqlCursor.doubleOr(index: Int, default: Double): Double =
        getString(index).trim().toDoubleOrNull()?.takeIf { it.isFinite() } ?: default

    private fun sanitizeBpm(value: Double): Double =
        if (value.isFinite()) {
            value.coerceIn(MIX_ANALYSIS_MIN_BPM, MIX_ANALYSIS_MAX_BPM)
        } else {
            MIX_ANALYSIS_MIN_BPM
        }

    private fun sanitizePeriod(value: Double): Double =
        if (value.isFinite()) value.coerceAtLeast(0.0) else 0.0

    private fun sanitizeUnit(value: Double): Double =
        if (value.isFinite()) value.coerceIn(0.0, 1.0) else 0.0

    private inline fun <T> safe(default: T, block: () -> T): T =
        try {
            block()
        } catch (_: Exception) {
            default
        }
}
