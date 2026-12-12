package app.spotygram

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun formatPodcastTime(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) "$hours:${twoDigits(minutes)}:${twoDigits(seconds)}"
    else "$minutes:${twoDigits(seconds)}"
}

private fun twoDigits(value: Long): String = value.toString().padStart(2, '0')

private fun podcastPlayerArtwork(
    item: MediaItem,
    episode: PodcastEpisode?,
    show: PodcastShow?,
): String {
    val source =
        episode?.imageUrl?.takeIf { it.isNotBlank() }
            ?: show?.imageUrl?.takeIf { it.isNotBlank() }
            ?: item.artwork
    return podcastArtwork(source).ifBlank { item.artwork }
}

@Composable
internal fun PodcastMiniPlayer(
    item: MediaItem,
    episode: PodcastEpisode?,
    show: PodcastShow?,
    playing: Boolean,
    loading: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
) {
    val narrow = LocalConfiguration.current.screenWidthDp < 360
    val title = episode?.title?.takeIf { it.isNotBlank() } ?: item.title
    val showTitle = show?.title?.takeIf { it.isNotBlank() } ?: item.artist
    val artwork = podcastPlayerArtwork(item, episode, show)
    Column(
        Modifier.widthIn(max = 720.dp)
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(26.dp))
            .border(
                1.dp,
                MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                RoundedCornerShape(26.dp),
            )
            .clip(RoundedCornerShape(26.dp))
            .clickable(onClick = onOpen)
    ) {
        Row(
            Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StationArtwork(
                artwork,
                if (narrow) 36.dp else 44.dp,
                label = showTitle,
            )
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (showTitle.isNotBlank()) {
                    Text(
                        showTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            GlassIconButton(
                onClick = onToggle,
                tint = spectrumAccent(0),
                size = 48.dp,
            ) {
                if (loading)
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else
                    Icon(
                        if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (playing) tr(R.string.pause) else tr(R.string.continue_action),
                    )
            }
            IconButton(onClick = onOpen, modifier = Modifier.size(44.dp)) {
                Icon(
                    Icons.Rounded.KeyboardArrowUp,
                    tr(R.string.podcast_player),
                )
            }
        }
    }
}

@Composable
internal fun PodcastPlayerScreen(
    item: MediaItem,
    episode: PodcastEpisode?,
    show: PodcastShow?,
    player: Player?,
    onBack: () -> Unit,
    onMarkPlayed: (Boolean) -> Unit,
) {
    val state = observePlayer(player, positionUpdates = true)
    var scrub by remember { mutableStateOf<Float?>(null) }
    val largeText = LocalConfiguration.current.fontScale > 1.2f
    val episodeTitle = episode?.title?.takeIf { it.isNotBlank() } ?: item.title
    val showTitle = show?.title?.takeIf { it.isNotBlank() } ?: item.artist
    val author = show?.author.orEmpty()
    val subtitle =
        listOf(showTitle, author).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    val artwork = podcastPlayerArtwork(item, episode, show)
    val durationMs = state.duration.takeIf { it > 0L } ?: episode?.durationMs ?: 0L
    val sliderMax = durationMs.coerceAtLeast(1L)
    val positionMs = (scrub?.toLong() ?: state.position).coerceIn(0L, sliderMax)
    var playedOverride by remember(episode?.id, episode?.played) {
        mutableStateOf<Boolean?>(null)
    }
    val played = playedOverride ?: (episode?.played == true)
    val canSeek = durationMs > 0L

    fun seek(position: Long) {
        player?.seekTo(position.coerceAtLeast(0L))
    }

    fun skipBack() {
        seek((positionMs - 15_000L).coerceAtLeast(0L))
    }

    fun skipForward() {
        seek(positionMs + 30_000L)
    }

    val details: @Composable () -> Unit = {
        Text(
            episodeTitle,
            style = MaterialTheme.typography.headlineMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            subtitle,
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(16.dp))
        Slider(
            value = positionMs.toFloat(),
            onValueChange = { scrub = it },
            onValueChangeFinished = {
                scrub?.let { seek(it.toLong()) }
                scrub = null
            },
            valueRange = 0f..sliderMax.toFloat(),
            enabled = canSeek,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                formatPodcastTime(positionMs),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                formatPodcastTime(durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth()
                .padding(vertical = 12.dp)
                .liquidGlass(38.dp)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = ::skipBack, modifier = Modifier.size(56.dp)) {
                Icon(
                    Icons.Rounded.FastRewind,
                    tr(R.string.podcast_skip_back_15),
                    Modifier.size(32.dp),
                )
            }
            GlassIconButton(
                onClick = { togglePlayback(player) },
                size = 64.dp,
                tint = spectrumAccent(0),
            ) {
                if (state.loading)
                    CircularProgressIndicator(
                        Modifier.size(32.dp),
                        color = MaterialTheme.colorScheme.onSurface,
                        strokeWidth = 3.dp,
                    )
                else
                    Icon(
                        if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (state.playing) tr(R.string.pause) else tr(R.string.play),
                        Modifier.size(42.dp),
                    )
            }
            IconButton(onClick = ::skipForward, modifier = Modifier.size(56.dp)) {
                Icon(
                    Icons.Rounded.FastForward,
                    tr(R.string.podcast_skip_forward_30),
                    Modifier.size(32.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                val next = !played
                playedOverride = next
                onMarkPlayed(next)
            },
            enabled = episode != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                if (played) Icons.Rounded.Replay else Icons.Rounded.Check,
                null,
                Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                tr(
                    if (played) R.string.podcast_mark_unplayed
                    else R.string.podcast_mark_played
                )
            )
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val wide = maxWidth >= 600.dp && maxWidth > maxHeight
        val cover =
            minOf(
                if (wide) maxWidth * 0.43f else maxWidth - 48.dp,
                if (wide) maxHeight * 0.7f
                else
                    minOf(
                        maxHeight * 0.42f,
                        (maxHeight - (if (largeText) 360.dp else 340.dp)).coerceAtLeast(112.dp),
                    ),
                300.dp,
            )
        val ambientSize = (maxWidth * 1.4f).coerceAtLeast(240.dp)
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            StationArtwork(
                artwork,
                ambientSize,
                Modifier.blur(80.dp, BlurredEdgeTreatment.Unbounded).alpha(0.3f),
                label = showTitle,
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(
                        Color.Transparent,
                        MaterialTheme.colorScheme.background.copy(alpha = 0.35f),
                        MaterialTheme.colorScheme.background.copy(alpha = 0.92f),
                    )
                )
            )
        )
        Box(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(180.dp)
                .glassContent(0.5f),
            contentAlignment = Alignment.Center,
        ) {
            StationArtwork(
                artwork,
                160.dp,
                Modifier.blur(48.dp, BlurredEdgeTreatment.Unbounded).alpha(0.18f),
                label = showTitle,
            )
        }
        Column(
            Modifier.widthIn(max = if (wide) 1000.dp else 600.dp)
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                Modifier.fillMaxWidth().height(56.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassIconButton(onClick = onBack) {
                    Icon(Icons.Rounded.KeyboardArrowDown, tr(R.string.close_player))
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        tr(R.string.podcast_player),
                        fontSize = 10.sp,
                        letterSpacing = 1.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (showTitle.isNotBlank()) showTitle else tr(R.string.podcast_episode),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.size(48.dp))
            }
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (wide) 32.dp else 0.dp),
            ) {
                Box(
                    Modifier.then(if (wide) Modifier else Modifier.weight(1f)),
                    contentAlignment = Alignment.Center,
                ) {
                    StationArtwork(
                        artwork,
                        cover,
                        Modifier.glassContent(),
                        label = showTitle,
                    )
                }
                if (wide)
                    Column(Modifier.weight(1f)) {
                        details()
                    }
            }
            if (!wide) {
                Spacer(Modifier.height(20.dp))
                details()
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
