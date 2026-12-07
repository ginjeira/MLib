package app.spotygram

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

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
    val seconds = crossfadeDisplaySeconds(state, configuredSeconds)
    val description =
        if (active)
            tr(
                R.string.crossfade_accessibility,
                trackLabel(state.outgoingTitle),
                trackLabel(state.incomingTitle),
                crossfadePercent(state),
            )
        else tr(R.string.crossfade_configured_help, seconds)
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
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
            shape = RoundedCornerShape(8.dp),
        ) {
            Text(
                tr(R.string.crossfade_badge_xf),
                Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                tr(R.string.crossfade_summary, seconds),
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
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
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
    val description =
        tr(
            R.string.crossfade_mini_accessibility,
            trackLabel(state.outgoingTitle),
            trackLabel(state.incomingTitle),
        )
    Row(
        modifier
            .semantics(mergeDescendants = true) { contentDescription = description }
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            Icons.Rounded.SwapVert,
            null,
            Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            tr(crossfadeBadgeLabel(badge)),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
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
                )
                Text(
                    tr(R.string.crossfade_entering),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            preparing -> {
                Text(
                    tr(R.string.crossfade_preparing),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            overlapping -> {
                Icon(
                    Icons.Rounded.SwapVert,
                    tr(R.string.crossfade_outgoing),
                    Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    tr(R.string.crossfade_outgoing),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
