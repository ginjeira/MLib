package app.spotygram

import java.net.URI

/** Read-only readiness of the next logical track's cue. */
enum class CueStatus {
    UNAVAILABLE,
    PREPARING,
    READY,
    FAILED,
    STALLED,
}

/** Engine-reported reason the inactive next-cue preload is not usable. */
enum class NextCueIssue {
    ERROR,
    ENDED,
    RETRY_LIMIT,
}

/**
 * Shared, read-only diagnostics for the next logical track's cue preload. Engines report
 * inactive preload errors, ENDED decks and retry exhaustion through this seam; the queue turns
 * them into [CueStatus.FAILED] (or [CueStatus.STALLED] on timeout) without exposing internal
 * engine details to the UI.
 */
data class NextCueDiagnostics(
    val issue: NextCueIssue? = null,
    val reason: String? = null,
    val retryable: Boolean = true,
    val attempt: Int = 0,
)

private const val MAX_CUE_ARTWORK_URL_CHARS = 4_096

/**
 * Cue artwork is presentation metadata only: keep safe remote http(s) references and drop
 * local filesystem paths, data URIs and any other non-remote value.
 */
fun sanitizeCueArtwork(value: String?): String? {
    val art = value?.trim().orEmpty()
    if (art.isEmpty() || art.length > MAX_CUE_ARTWORK_URL_CHARS) return null
    val uri = runCatching { URI(art) }.getOrNull() ?: return null
    val scheme = uri.scheme ?: return null
    if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) {
        return null
    }
    if (uri.rawUserInfo != null || uri.rawAuthority?.contains('@') == true) return null
    val host = uri.host
    if (host.isNullOrBlank()) return null
    val authority = uri.rawAuthority ?: return null
    if (authority.any { it.isWhitespace() }) return null
    val path = uri.rawPath.orEmpty()
    return "${scheme.lowercase()}://$authority$path"
}

/**
 * Shared, read-only cue state for the next logical track (MIX-03 / D-063). Derivation is pure
 * and has no audible side effects: it starts no playback, triggers no network request and
 * mutates no queue. Only safe display metadata is carried; credentials, sessions, tokens and
 * signed URLs are never part of this state.
 */
data class PlaybackCueState(
    val status: CueStatus = CueStatus.UNAVAILABLE,
    val nextTrackId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val artwork: String? = null,
    val trueMixPlanAvailable: Boolean = false,
    val reason: String? = null,
    val retryable: Boolean = false,
    val attempt: Int = 0,
) {
    val isReady: Boolean get() = status == CueStatus.READY
    val isAvailable: Boolean get() = status != CueStatus.UNAVAILABLE
    val isFailed: Boolean get() = status == CueStatus.FAILED
    val isStalled: Boolean get() = status == CueStatus.STALLED
    val needsRetry: Boolean get() = status == CueStatus.FAILED || status == CueStatus.STALLED

    companion object {
        /**
         * Derives the cue state. `UNAVAILABLE` when the next track is not cue-eligible;
         * `READY` when both the incoming engine is prepared and gain is ready; `PREPARING`
         * otherwise. Metadata and the optional true-mix flag are only exposed when available.
         */
        fun derive(
            eligibility: MixEligibility,
            nextPrepared: Boolean,
            gainReady: Boolean,
            trueMixPlanAvailable: Boolean = false,
            nextTrackId: String? = null,
            title: String? = null,
            artist: String? = null,
            album: String? = null,
            artwork: String? = null,
            nextCueDiagnostics: NextCueDiagnostics = NextCueDiagnostics(),
            stalled: Boolean = false,
            stalledReason: String = "timeout",
        ): PlaybackCueState {
            if (!isCueEligible(eligibility)) return PlaybackCueState()
            val issue = nextCueDiagnostics.issue
            val status =
                when {
                    nextPrepared && gainReady -> CueStatus.READY
                    stalled -> CueStatus.STALLED
                    issue != null -> CueStatus.FAILED
                    else -> CueStatus.PREPARING
                }
            return PlaybackCueState(
                status = status,
                nextTrackId = nextTrackId,
                title = title,
                artist = artist,
                album = album,
                artwork = sanitizeCueArtwork(artwork),
                trueMixPlanAvailable = trueMixPlanAvailable,
                reason =
                    when (status) {
                        CueStatus.STALLED -> stalledReason
                        CueStatus.FAILED ->
                            nextCueDiagnostics.reason ?: issue?.name?.lowercase() ?: "failed"
                        else -> null
                    },
                retryable =
                    if (status == CueStatus.FAILED || status == CueStatus.STALLED) {
                        nextCueDiagnostics.retryable
                    } else {
                        false
                    },
                attempt = nextCueDiagnostics.attempt,
            )
        }

        fun derive(
            isMusic: Boolean,
            hasNext: Boolean,
            nextPlayable: Boolean,
            repeatOne: Boolean,
            supportsOverlap: Boolean,
            externalMode: Boolean,
            busyEditingOrRestoring: Boolean,
            nextPrepared: Boolean,
            gainReady: Boolean,
            trueMixPlanAvailable: Boolean = false,
            nextTrackId: String? = null,
            title: String? = null,
            artist: String? = null,
            album: String? = null,
            artwork: String? = null,
            nextCueDiagnostics: NextCueDiagnostics = NextCueDiagnostics(),
            stalled: Boolean = false,
            stalledReason: String = "timeout",
        ): PlaybackCueState =
            derive(
                eligibility =
                    MixEligibility(
                        isMusic = isMusic,
                        isPlaying = true,
                        hasNext = hasNext,
                        nextPlayable = nextPlayable,
                        repeatOne = repeatOne,
                        supportsOverlap = supportsOverlap,
                        externalMode = externalMode,
                        busyEditingOrRestoring = busyEditingOrRestoring,
                    ),
                nextPrepared = nextPrepared,
                gainReady = gainReady,
                trueMixPlanAvailable = trueMixPlanAvailable,
                nextTrackId = nextTrackId,
                title = title,
                artist = artist,
                album = album,
                artwork = artwork,
                nextCueDiagnostics = nextCueDiagnostics,
                stalled = stalled,
                stalledReason = stalledReason,
            )
    }
}
