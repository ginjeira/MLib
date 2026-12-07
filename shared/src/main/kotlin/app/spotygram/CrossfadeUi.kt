package app.spotygram

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private fun trackLabel(value: String): String =
    value.ifBlank { tr(R.string.crossfade_unknown_track) }

/**
 * Rich phone/desktop card. Active transitions show both engines, gains, a playhead and a
 * countdown; the compact idle form shows the configured envelope. Tap opens Playback quality.
 */
@Composable
fun CrossfadeCard(
    state: CrossfadeUiState,
    mode: CrossfadeMode,
    configuredSeconds: Int,
    onOpenSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val active = state.visible
    val displayMode = if (active) state.displayMode() else mode
    val badge = if (active) state.badge() else mode.badge()
    val fadeMs = if (state.fadeMs > 0) state.fadeMs else configuredSeconds * 1000
    val reduceMotion = LocalConfiguration.current.reduceMotion
    val percent = crossfadePercent(state)
    val description =
        if (active)
            tr(
                R.string.crossfade_accessibility,
                trackLabel(state.outgoingTitle),
                trackLabel(state.incomingTitle),
                percent,
            )
        else tr(R.string.crossfade_configured_help, tr(crossfadeModeLabel(displayMode)), fadeMs / 1000)
    val clickable =
        if (onOpenSettings != null)
            Modifier.clickable(role = Role.Button, onClick = onOpenSettings)
        else Modifier
    Column(
        modifier
            .fillMaxWidth()
            .liquidGlass(20.dp)
            .clip(RoundedCornerShape(20.dp))
            .then(clickable)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(
                    tr(crossfadeBadgeLabel(badge)),
                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    tr(R.string.crossfade),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    tr(crossfadeModeLabel(displayMode)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (fadeMs > 0)
                Text(
                    if (active) tr(R.string.crossfade_countdown, crossfadeCountdownSeconds(state))
                    else tr(R.string.crossfade_seconds, configuredSeconds),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
        if (active) {
            Spacer(Modifier.height(12.dp))
            CrossfadeLevel(
                letter = tr(R.string.crossfade_engine_a),
                label = tr(R.string.crossfade_outgoing),
                title = trackLabel(state.outgoingTitle),
                subtitle = state.outgoingSubtitle,
                gain = state.safeOutgoingGain,
                reduceMotion = reduceMotion,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.height(8.dp))
            CrossfadeLevel(
                letter = tr(R.string.crossfade_engine_b),
                label = tr(R.string.crossfade_incoming),
                title = trackLabel(state.incomingTitle),
                subtitle = state.incomingSubtitle,
                gain = state.safeIncomingGain,
                reduceMotion = reduceMotion,
                tint = MaterialTheme.colorScheme.tertiary,
            )
            Spacer(Modifier.height(12.dp))
            CrossfadeTimeline(
                progress = state.safeProgress,
                reduceMotion = reduceMotion,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when (state.phase) {
                    CrossfadePhase.PREROLL -> tr(R.string.crossfade_preparing)
                    CrossfadePhase.HANDOFF -> tr(R.string.crossfade_handoff)
                    else ->
                        tr(
                            R.string.crossfade_progress,
                            crossfadeCountdownSeconds(state),
                            percent,
                        )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (fadeMs > 0) {
            Spacer(Modifier.height(10.dp))
            CrossfadeEnvelope(
                progress = 1f,
                fadeMs = fadeMs,
                active = false,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(tr(R.string.crossfade_engine_a), style = MaterialTheme.typography.labelSmall)
                Text(tr(R.string.crossfade_seconds, configuredSeconds), style = MaterialTheme.typography.labelSmall)
                Text(tr(R.string.crossfade_engine_b), style = MaterialTheme.typography.labelSmall)
            }
        } else {
            Spacer(Modifier.height(4.dp))
            Text(
                tr(R.string.crossfade_help),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CrossfadeLevel(
    letter: String,
    label: String,
    title: String,
    subtitle: String,
    gain: Float,
    reduceMotion: Boolean,
    tint: androidx.compose.ui.graphics.Color,
) {
    val animated by
        animateFloatAsState(
            targetValue = gain.coerceIn(0f, 1f),
            animationSpec = tween(durationMillis = if (reduceMotion) 0 else 120),
            label = "crossfade gain $letter",
        )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            color = tint.copy(alpha = 0.16f),
            shape = CircleShape,
        ) {
            Text(
                letter,
                Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = tint,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    tr(R.string.crossfade_gain_percent, (animated * 100).toInt()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (subtitle.isNotBlank())
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier.fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Box(
                    Modifier.fillMaxWidth(animated)
                        .fillMaxHeight()
                        .background(tint)
                )
            }
        }
    }
}

@Composable
private fun CrossfadeTimeline(progress: Float, reduceMotion: Boolean) {
    val animated by
        animateFloatAsState(
            targetValue = progress.coerceIn(0f, 1f),
            animationSpec = tween(durationMillis = if (reduceMotion) 0 else 120),
            label = "crossfade playhead",
        )
    val track = MaterialTheme.colorScheme.surfaceVariant
    val fill = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(12.dp)) {
        val y = size.height / 2f
        val stroke = 4.dp.toPx()
        drawLine(track, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(
            fill,
            Offset(0f, y),
            Offset(size.width * animated, y),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawCircle(fill, radius = 4.dp.toPx(), center = Offset(size.width * animated, y))
    }
}

/** Static two-engine envelope; [active] adds an honest playhead for the live card. */
@Composable
fun CrossfadeEnvelope(
    progress: Float,
    fadeMs: Int,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val a = MaterialTheme.colorScheme.primary
    val b = MaterialTheme.colorScheme.tertiary
    val playhead = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(
        modifier
            .fillMaxWidth()
            .height(38.dp)
            .semantics {
                contentDescription =
                    tr(R.string.crossfade_envelope_accessibility, fadeMs.coerceAtLeast(0) / 1000)
            }
    ) {
        val bottom = size.height - 1.dp.toPx()
        val top = 1.dp.toPx()
        val stroke = 2.dp.toPx()
        drawLine(a, Offset(0f, top), Offset(size.width, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(b, Offset(0f, bottom), Offset(size.width, top), strokeWidth = stroke, cap = StrokeCap.Round)
        if (active) {
            val x = size.width * progress.coerceIn(0f, 1f)
            drawLine(playhead, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
        }
    }
}

/** Settings summary: effective mode plus a static envelope for the selected duration. */
@Composable
fun CrossfadeModeSummary(
    mode: CrossfadeMode,
    seconds: Int,
    desktopNote: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .liquidGlass(16.dp)
            .clip(RoundedCornerShape(16.dp))
            .padding(12.dp)
            .semantics(mergeDescendants = true) {
                contentDescription =
                    tr(R.string.crossfade_effective_help, tr(crossfadeModeLabel(mode)), seconds)
            },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                tr(R.string.crossfade_effective_mode),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                tr(crossfadeModeLabel(mode)),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (seconds > 0) {
            Spacer(Modifier.height(8.dp))
            CrossfadeEnvelope(
                progress = 1f,
                fadeMs = seconds * 1000,
                active = false,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(tr(R.string.crossfade_engine_a), style = MaterialTheme.typography.labelSmall)
                Text(tr(R.string.crossfade_seconds, seconds), style = MaterialTheme.typography.labelSmall)
                Text(tr(R.string.crossfade_engine_b), style = MaterialTheme.typography.labelSmall)
            }
        }
        if (desktopNote) {
            Spacer(Modifier.height(6.dp))
            Text(
                tr(R.string.crossfade_desktop_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Compact mini-player badge shown only while a transition is visible. */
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
 * outgoing rows show a fade icon during the overlap.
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
    val entering = incoming && (state.trueCrossfade || state.safeIncomingGain > 0.01f)
    val preparing = incoming && !entering
    val fading = outgoing && state.safeOutgoingGain < 0.99f
    if (!entering && !preparing && !fading) return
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
            fading -> {
                Icon(
                    Icons.Rounded.SwapVert,
                    tr(R.string.crossfade_fading_out),
                    Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    tr(R.string.crossfade_fading_out),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
