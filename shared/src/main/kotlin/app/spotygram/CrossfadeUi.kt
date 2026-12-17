package app.spotygram

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

private fun trackLabel(value: String): String =
    value.ifBlank { tr(R.string.crossfade_unknown_track) }

/**
 * Compact crossfade chip for the full player. It deliberately shows no A/B bars, gains or
 * timeline: an XF badge, "Crossfade · N s" and, while overlapping, the two titles.
 */
@Composable
fun CrossfadeCard(
    state: CrossfadeUiState,
    configuredSeconds: Int,
    onOpenSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val active = state.visible
    val mix = active && state.kind == CrossfadeTransitionKind.MIX
    val accent =
        if (mix) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    val seconds = crossfadeDisplaySeconds(state, configuredSeconds)
    val description =
        if (active)
            tr(
                state.accessibilityRes(),
                trackLabel(state.outgoingTitle),
                trackLabel(state.incomingTitle),
                crossfadePercent(state),
            )
        else tr(R.string.crossfade_configured_help, seconds)
    val badgeRes =
        if (active) crossfadeBadgeLabel(state.badge())
        else R.string.crossfade_badge_xf
    val clickable =
        if (onOpenSettings != null)
            Modifier.clickable(role = Role.Button, onClick = onOpenSettings)
        else Modifier
    Row(
        modifier
            .fillMaxWidth()
            .liquidGlass(20.dp)
            .clip(RoundedCornerShape(20.dp))
            .then(clickable)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            color = accent.copy(alpha = 0.16f),
            shape = RoundedCornerShape(8.dp),
        ) {
            Text(
                tr(badgeRes),
                Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                tr(state.summaryRes(), seconds),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            if (active &&
                (state.outgoingTitle.isNotBlank() || state.incomingTitle.isNotBlank())
            ) {
                Text(
                    tr(
                        R.string.crossfade_track_pair,
                        trackLabel(state.outgoingTitle),
                        trackLabel(state.incomingTitle),
                    ),
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = true,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (active) {
            Text(
                tr(R.string.crossfade_countdown, crossfadeCountdownSeconds(state)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Compact mini-player badge shown only while an overlap is visible. */
@Composable
fun CrossfadeMiniBadge(state: CrossfadeUiState, modifier: Modifier = Modifier) {
    if (!state.visible) return
    val badge = state.badge()
    val mix = badge == CrossfadeBadge.MIX
    val accent =
        if (mix) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    val description =
        tr(
            if (mix) R.string.mix_mini_accessibility
            else R.string.crossfade_mini_accessibility,
            trackLabel(state.outgoingTitle),
            trackLabel(state.incomingTitle),
        )
    Row(
        modifier
            .semantics(mergeDescendants = true) { contentDescription = description }
            .clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            Icons.Rounded.SwapVert,
            null,
            Modifier.size(14.dp),
            tint = accent,
        )
        Text(
            tr(crossfadeBadgeLabel(badge)),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = accent,
        )
    }
}

/**
 * Next-track cue card (MIX-03). Hidden when the cue is unavailable; when available it shows
 * safe Deck B metadata, artwork and a text + icon status (never colour alone). When an action
 * is wired, the whole card is a button that triggers Mix Next Now (or finishes an active mix).
 */
@Composable
fun NextCueCard(
    state: PlaybackCueState,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    mixActive: Boolean = false,
    mixPending: Boolean = false,
    mixFailed: Boolean = false,
) {
    if (!state.isAvailable) return
    val ready = state.isReady
    val cueFailed = state.isFailed
    val cueStalled = state.isStalled
    val failed = cueFailed || cueStalled
    val showsError = !mixPending && (failed || mixFailed)
    val showsSpinner = mixPending || state.status == CueStatus.PREPARING
    val showsCheck = !mixPending && !mixFailed && !failed && ready
    val statusLabel =
        tr(
            when {
                mixPending -> R.string.mix_preparing
                mixFailed -> R.string.mix_failed
                cueFailed -> R.string.cue_failed
                cueStalled -> R.string.cue_stalled
                ready -> R.string.cue_ready
                else -> R.string.cue_preparing
            }
        )
    val deckLabel = tr(R.string.cue_deck_label)
    val title = state.title?.trim().orEmpty()
    val artist = state.artist?.trim().orEmpty()
    val album = state.album?.trim().orEmpty()
    val displayTitle = title.ifEmpty { tr(R.string.crossfade_unknown_track) }
    val meta = listOf(artist, album).filter { it.isNotEmpty() }.joinToString(" · ")
    val trackSummary = if (meta.isEmpty()) displayTitle else "$displayTitle · $meta"
    val actionLabel =
        tr(
            when {
                mixActive -> R.string.mix_finish
                mixPending -> R.string.mix_preparing
                mixFailed -> R.string.mix_failed
                failed -> R.string.cue_retry
                else -> R.string.mix_next_now
            }
        )
    val description =
        if (onClick != null)
            tr(R.string.cue_action_accessibility, trackSummary, statusLabel, actionLabel)
        else tr(R.string.cue_accessibility, trackSummary, statusLabel)
    val accent =
        if (ready && !failed && !mixFailed)
            MaterialTheme.colorScheme.tertiary
        else MaterialTheme.colorScheme.primary
    val artwork = sanitizeCueArtwork(state.artwork)
    val actionable =
        if (onClick != null)
            Modifier.clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
        else Modifier
    Row(
        modifier
            .fillMaxWidth()
            .liquidGlass(20.dp)
            .clip(RoundedCornerShape(20.dp))
            .then(actionable)
            .semantics(mergeDescendants = true) {
                contentDescription = description
                stateDescription = statusLabel
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.QueueMusic,
                null,
                Modifier.size(22.dp),
                tint = accent,
            )
            if (artwork != null)
                AsyncImage(
                    model = artwork,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                deckLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                displayTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (meta.isNotEmpty())
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                when {
                    showsCheck ->
                        Icon(
                            Icons.Rounded.CheckCircle,
                            null,
                            Modifier.size(14.dp),
                            tint = accent,
                        )
                    showsError ->
                        Icon(
                            Icons.Rounded.ErrorOutline,
                            null,
                            Modifier.size(14.dp),
                            tint = accent,
                        )
                    showsSpinner ->
                        CircularProgressIndicator(
                            Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = accent,
                        )
                    else ->
                        Icon(
                            Icons.Rounded.ErrorOutline,
                            null,
                            Modifier.size(14.dp),
                            tint = accent,
                        )
                }
                Text(
                    statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (ready || showsError) accent
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Per-row queue indicator. Incoming rows show a progress ring ("entering") or "preparing";
 * outgoing rows show the XF icon while the overlap is running.
 */
@Composable
fun QueueCrossfadeStatus(
    state: CrossfadeUiState,
    trackId: String,
    modifier: Modifier = Modifier,
) {
    if (!state.visible) return
    val outgoing = state.outgoingId == trackId
    val incoming = state.incomingId == trackId
    if (!outgoing && !incoming) return
    val entering = incoming && state.safeIncomingGain > 0.01f
    val preparing = incoming && !entering
    val overlapping = outgoing && state.safeOutgoingGain < 0.99f
    if (!entering && !preparing && !overlapping) return
    val mix = state.kind == CrossfadeTransitionKind.MIX
    val accent =
        if (mix) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when {
            entering -> {
                CircularProgressIndicator(
                    progress = { state.safeProgress },
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = accent,
                )
                Text(
                    tr(R.string.crossfade_entering),
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                )
            }
            preparing -> {
                Text(
                    tr(R.string.crossfade_preparing),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (mix) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            overlapping -> {
                val tint = if (mix) accent else MaterialTheme.colorScheme.onSurfaceVariant
                Icon(
                    Icons.Rounded.SwapVert,
                    tr(R.string.crossfade_outgoing),
                    Modifier.size(14.dp),
                    tint = tint,
                )
                Text(
                    tr(R.string.crossfade_outgoing),
                    style = MaterialTheme.typography.labelSmall,
                    color = tint,
                )
            }
        }
    }
}
