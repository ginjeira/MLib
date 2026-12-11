package app.spotygram

import java.security.MessageDigest
import kotlin.math.log10
import kotlin.math.pow

/** One track contributing to an album-level measurement. */
data class AlbumMember(
    val trackId: String,
    val durationSeconds: Int,
    val record: LoudnessTrackRecord,
)

/** Aggregated album loudness derived from the current member measurements. */
data class AlbumLoudnessAggregate(
    val lufs: Double,
    val truePeakDbtp: Double?,
    val trackCount: Int,
    val memberFingerprint: String,
    val analysisVersion: Int,
)

/**
 * Energy-weighted album loudness from [members].
 *
 * Each member is weighted by its duration in seconds (at least one) so a long track
 * contributes proportionally more than a short interlude. Returns null unless every
 * member has a current READY record with finite LUFS; an album is never partially
 * aggregated.
 *
 * The fingerprint is a SHA-256 over the sorted `trackId:contentKey:sourceSize:analysisVersion`
 * lines, so a membership or payload edit invalidates a cached album record.
 */
fun aggregateAlbumLoudness(members: List<AlbumMember>): AlbumLoudnessAggregate? {
    if (members.isEmpty()) return null
    var energySum = 0.0
    var weightSum = 0.0
    var maxPeak: Double? = null
    for (member in members) {
        val record = member.record
        if (record.status != LoudnessStatus.READY) return null
        if (record.analysisVersion != LOUDNESS_ANALYSIS_VERSION) return null
        val lufs = record.lufs ?: return null
        if (!lufs.isFinite()) return null
        val weight = member.durationSeconds.coerceAtLeast(1)
        energySum += 10.0.pow(lufs / 10.0) * weight
        weightSum += weight
        val peak = record.truePeakDbtp
        if (peak != null && peak.isFinite()) {
            maxPeak = if (maxPeak == null) peak else maxOf(maxPeak, peak)
        }
    }
    if (weightSum <= 0.0 || energySum <= 0.0) return null
    val albumLufs = 10.0 * log10(energySum / weightSum)
    if (!albumLufs.isFinite()) return null
    return AlbumLoudnessAggregate(
        lufs = albumLufs,
        truePeakDbtp = maxPeak,
        trackCount = members.size,
        memberFingerprint = albumMemberFingerprint(members),
        analysisVersion = LOUDNESS_ANALYSIS_VERSION,
    )
}

private fun albumMemberFingerprint(members: List<AlbumMember>): String {
    val lines =
        members
            .map { member ->
                val record = member.record
                "${member.trackId}:${record.contentKey}:${record.sourceSize}:${record.analysisVersion}"
            }
            .sorted()
    val digest = MessageDigest.getInstance("SHA-256")
    for (line in lines) {
        digest.update(line.toByteArray(Charsets.UTF_8))
        digest.update('\n'.code.toByte())
    }
    val hex = "0123456789abcdef"
    return buildString(64) {
        for (byte in digest.digest()) {
            val value = byte.toInt() and 0xff
            append(hex[value ushr 4])
            append(hex[value and 0x0f])
        }
    }
}
