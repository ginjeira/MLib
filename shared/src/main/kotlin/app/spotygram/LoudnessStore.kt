package app.spotygram

import java.io.File
import java.security.MessageDigest

/** Lifecycle state of a cached loudness measurement. */
enum class LoudnessStatus { PENDING, READY, UNSUPPORTED, ERROR }

/**
 * Cached loudness analysis for one audio payload.
 *
 * [contentKey] is produced by [loudnessContentKey]. Gain and peak fields are null when
 * the analysis never produced a finite value (for example silence, too-short input or a
 * pending/error entry).
 */
data class LoudnessTrackRecord(
    val contentKey: String,
    val fileKey: String = "",
    val contentHash: String = "",
    val sourceSize: Long = 0,
    val sourceMtime: Long = 0,
    val lufs: Double? = null,
    val truePeakDbtp: Double? = null,
    val samplePeakDbfs: Double? = null,
    val analysisVersion: Int = LOUDNESS_ANALYSIS_VERSION,
    val analyzedAt: Long = 0,
    val status: LoudnessStatus = LoudnessStatus.PENDING,
    val error: String = "",
)

/** Cached album-level loudness derived from the current track membership. */
data class LoudnessAlbumRecord(
    val albumId: String,
    val account: Long = 0,
    val lufs: Double? = null,
    val truePeakDbtp: Double? = null,
    val trackCount: Int = 0,
    val memberFingerprint: String = "",
    val analysisVersion: Int = LOUDNESS_ANALYSIS_VERSION,
    val analyzedAt: Long = 0,
    val status: LoudnessStatus = LoudnessStatus.PENDING,
    val error: String = "",
)

/**
 * Stable identity for a cached measurement. A bound Telegram file key wins because the
 * same file can be reached without re-reading its bytes; a content hash is the fallback.
 */
fun loudnessContentKey(fileKey: String, contentHash: String): String =
    if (fileKey.isNotEmpty()) "fk:$fileKey" else "sha256:$contentHash"

/**
 * True when [LoudnessTrackRecord] is keyed by payload identity (`fk:`/`sha256:`) rather
 * than only a path. Those records survive a file move/re-download with a new mtime, so
 * freshness only needs the size to match; path-only records still compare mtime.
 */
internal fun LoudnessTrackRecord.isPayloadKeyed(): Boolean =
    fileKey.isNotEmpty() ||
        contentHash.isNotEmpty() ||
        contentKey.startsWith("fk:") ||
        contentKey.startsWith("sha256:")

/** Streams [file] through SHA-256. Returns null when the file cannot be read. */
fun sha256File(file: File): String? {
    return try {
        if (!file.isFile) return null
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { byte ->
            val value = byte.toInt() and 0xff
            val hex = "0123456789abcdef"
            "${hex[value ushr 4]}${hex[value and 0x0f]}"
        }
    } catch (_: Throwable) {
        null
    }
}

/**
 * Persistent loudness cache backed by [SqlDatabase].
 *
 * Every method performs synchronous SQLite I/O on the calling thread. Callers on a UI
 * thread must move access to an IO dispatcher; the catalog itself never calls this store
 * yet, so no playback or sync path depends on it.
 */
class LoudnessStore(private val db: SqlDatabase) {
    fun track(contentKey: String): LoudnessTrackRecord? =
        db.rawQuery(
            "SELECT content_key,file_key,content_hash,source_size,source_mtime,lufs,true_peak_dbtp,sample_peak_dbfs,analysis_version,analyzed_at,status,error FROM loudness_tracks WHERE content_key=?",
            arrayOf(contentKey),
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else cursor.track()
        }

    fun upsertTrack(record: LoudnessTrackRecord) {
        db.execSQL(
            "INSERT OR REPLACE INTO loudness_tracks(content_key,file_key,content_hash,source_size,source_mtime,lufs,true_peak_dbtp,sample_peak_dbfs,analysis_version,analyzed_at,status,error) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(
                record.contentKey,
                record.fileKey,
                record.contentHash,
                record.sourceSize,
                record.sourceMtime,
                record.lufs.stored(),
                record.truePeakDbtp.stored(),
                record.samplePeakDbfs.stored(),
                record.analysisVersion,
                record.analyzedAt,
                record.status.name,
                record.error,
            ),
        )
    }

    fun deleteTrack(contentKey: String) {
        db.delete("loudness_tracks", "content_key=?", arrayOf(contentKey))
    }

    fun linkTrack(trackId: String, contentKey: String) {
        db.execSQL(
            "INSERT OR REPLACE INTO loudness_links(track_id,content_key,updated_at) VALUES(?,?,?)",
            arrayOf<Any?>(trackId, contentKey, System.currentTimeMillis()),
        )
    }

    fun contentKeyForTrack(trackId: String): String? =
        db.rawQuery(
            "SELECT content_key FROM loudness_links WHERE track_id=?",
            arrayOf(trackId),
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else cursor.getString(0)
        }

    /**
     * Measured record linked to [trackId]. Returns null when the track has no link; a link
     * whose cached record is missing also yields null rather than guessing a payload identity.
     */
    fun analysisForTrack(trackId: String): LoudnessTrackRecord? {
        val contentKey = contentKeyForTrack(trackId) ?: return null
        return track(contentKey)
    }

    fun deleteLink(trackId: String) {
        db.delete("loudness_links", "track_id=?", arrayOf(trackId))
    }

    fun album(albumId: String): LoudnessAlbumRecord? =
        db.rawQuery(
            "SELECT album_id,account,lufs,true_peak_dbtp,track_count,member_fingerprint,analysis_version,analyzed_at,status,error FROM loudness_albums WHERE album_id=?",
            arrayOf(albumId),
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else cursor.album()
        }

    fun upsertAlbum(record: LoudnessAlbumRecord) {
        db.execSQL(
            "INSERT OR REPLACE INTO loudness_albums(album_id,account,lufs,true_peak_dbtp,track_count,member_fingerprint,analysis_version,analyzed_at,status,error) VALUES(?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(
                record.albumId,
                record.account,
                record.lufs.stored(),
                record.truePeakDbtp.stored(),
                record.trackCount,
                record.memberFingerprint,
                record.analysisVersion,
                record.analyzedAt,
                record.status.name,
                record.error,
            ),
        )
    }

    /** Counts every status, including zeros for statuses with no rows. */
    fun countByStatus(): Map<LoudnessStatus, Int> {
        val counts = LinkedHashMap<LoudnessStatus, Int>()
        for (status in LoudnessStatus.entries) counts[status] = 0
        db.rawQuery(
            "SELECT status,COUNT(*) FROM loudness_tracks GROUP BY status",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val status = parseStatus(cursor.getString(0))
                counts[status] = (counts[status] ?: 0) + cursor.getInt(1)
            }
        }
        return counts
    }

    /** Number of track rows whose analysis was produced by another contract version. */
    fun staleCount(analysisVersion: Int = LOUDNESS_ANALYSIS_VERSION): Int =
        db.rawQuery(
            "SELECT COUNT(*) FROM loudness_tracks WHERE analysis_version<>?",
            arrayOf(analysisVersion.toString()),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    /**
     * Deletes track and album rows from other contract versions and returns the removed
     * track-row count. Links are left in place; a link without a record resolves as missing
     * and triggers fresh analysis.
     */
    fun deleteStale(analysisVersion: Int = LOUDNESS_ANALYSIS_VERSION): Int {
        db.delete(
            "loudness_albums",
            "analysis_version<>?",
            arrayOf(analysisVersion.toString()),
        )
        return db.delete(
            "loudness_tracks",
            "analysis_version<>?",
            arrayOf(analysisVersion.toString()),
        )
    }

    private fun SqlCursor.track() = LoudnessTrackRecord(
        contentKey = getString(0),
        fileKey = getString(1),
        contentHash = getString(2),
        sourceSize = longOrZero(3),
        sourceMtime = longOrZero(4),
        lufs = doubleOrNull(5),
        truePeakDbtp = doubleOrNull(6),
        samplePeakDbfs = doubleOrNull(7),
        analysisVersion = intOrZero(8),
        analyzedAt = longOrZero(9),
        status = parseStatus(getString(10)),
        error = getString(11),
    )

    private fun SqlCursor.album() = LoudnessAlbumRecord(
        albumId = getString(0),
        account = longOrZero(1),
        lufs = doubleOrNull(2),
        truePeakDbtp = doubleOrNull(3),
        trackCount = intOrZero(4),
        memberFingerprint = getString(5),
        analysisVersion = intOrZero(6),
        analyzedAt = longOrZero(7),
        status = parseStatus(getString(8)),
        error = getString(9),
    )

    private fun SqlCursor.doubleOrNull(index: Int): Double? =
        getString(index).trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun SqlCursor.longOrZero(index: Int): Long =
        getString(index).trim().toLongOrNull() ?: 0L

    private fun SqlCursor.intOrZero(index: Int): Int =
        longOrZero(index).toInt()

    private fun parseStatus(value: String): LoudnessStatus =
        LoudnessStatus.entries.firstOrNull { it.name == value.trim().uppercase() }
            ?: LoudnessStatus.PENDING
}

private fun Double?.stored(): Double? = this?.takeIf { it.isFinite() }
