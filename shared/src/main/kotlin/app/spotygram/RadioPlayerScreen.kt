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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun radioStationId(item: MediaItem?): String? =
    item?.mediaId
        ?.takeIf { it.startsWith("radio:") }
        ?.removePrefix("radio:")
        ?.takeIf { it.isNotBlank() }

internal fun favoritePosition(favorites: List<RadioStation>, uuid: String?): Int =
    if (uuid == null) -1 else favorites.indexOfFirst { it.uuid == uuid }

@Composable
internal fun RadioMiniPlayer(
    item: MediaItem,
    station: RadioStation?,
    nowPlaying: RadioNowPlaying,
    favorites: List<RadioStation>,
    playing: Boolean,
    loading: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onFavorite: (RadioStation) -> Unit,
) {
    val resolvedLogos by RadioLogoRegistry.logos.collectAsStateWithLifecycle()
    val narrow = LocalConfiguration.current.screenWidthDp < 360
    val stationId = station?.uuid ?: radioStationId(item)
    val activeNow = nowPlaying.takeIf { it.stationUuid.isBlank() || it.stationUuid == stationId }
    val song = activeNow?.songTitle.orEmpty()
    val artist = activeNow?.artist.orEmpty()
    val stationName = station?.name?.takeIf { it.isNotBlank() } ?: item.title.ifBlank { tr(R.string.radio) }
    val title = song.ifBlank { stationName }
    val subtitle =
        if (song.isBlank()) ""
        else
            listOf(artist, stationName)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
    val artwork =
        radioArtworkChain(
            activeNow?.artworkUri.orEmpty(),
            station?.let { resolvedLogos[it.uuid] } ?: station?.logoUrl.orEmpty(),
            item.artwork,
        )
    val position = favoritePosition(favorites, station?.uuid ?: radioStationId(item))
    val previous = favorites.getOrNull(position - 1).takeIf { position > 0 }
    val next = favorites.getOrNull(position + 1).takeIf { position >= 0 }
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
                label = stationName,
            )
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (subtitle.isNotBlank()) {
                        Text(
                            subtitle,
                            Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LiveBadge()
                }
            }
            IconButton(
                onClick = { previous?.let(onFavorite) },
                enabled = previous != null,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Rounded.SkipPrevious, tr(R.string.radio_previous_station))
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
            IconButton(
                onClick = { next?.let(onFavorite) },
                enabled = next != null,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Rounded.SkipNext, tr(R.string.radio_next_station))
            }
            IconButton(onClick = onOpen, modifier = Modifier.size(44.dp)) {
                Icon(
                    Icons.Rounded.KeyboardArrowUp,
                    tr(R.string.radio_open_player),
                )
            }
        }
    }
}

@Composable
internal fun RadioPlayerScreen(
    app: SpotygramApp,
    item: MediaItem,
    station: RadioStation?,
    nowPlaying: RadioNowPlaying,
    state: Playing,
    player: Player?,
    onBack: () -> Unit,
    onOpenHistory: () -> Unit = {},
) {
    val favorites by app.radio.favorites.collectAsStateWithLifecycle()
    val resolvedLogos by RadioLogoRegistry.logos.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val largeText = LocalConfiguration.current.fontScale > 1.2f
    val currentUuid = station?.uuid ?: radioStationId(item)
    var showSources by remember(currentUuid) { mutableStateOf(false) }
    val activeNow = nowPlaying.takeIf { it.stationUuid.isBlank() || it.stationUuid == currentUuid }
    val song = activeNow?.songTitle.orEmpty()
    val nowArtist = activeNow?.artist.orEmpty()
    val position = favoritePosition(favorites, currentUuid)
    val previous = favorites.getOrNull(position - 1).takeIf { position > 0 }
    val next = favorites.getOrNull(position + 1).takeIf { position >= 0 }
    val favorite = currentUuid != null && favorites.any { it.uuid == currentUuid }
    val homepage =
        station?.homepage
            ?.trim()
            ?.takeIf {
                it.startsWith("https://", ignoreCase = true) ||
                    it.startsWith("http://", ignoreCase = true)
            }
    val stationName =
        station?.name?.takeIf { it.isNotBlank() }
            ?: item.title.ifBlank { tr(R.string.radio) }
    val subtitle =
        station?.let(::stationSubtitle)?.takeIf { it.isNotBlank() }
            ?: item.artist.takeIf { it.isNotBlank() }
            ?: tr(R.string.radio_live)
    val displayTitle = song.ifBlank { stationName }
    val displaySubtitle =
        if (song.isBlank()) subtitle
        else nowArtist.ifBlank { stationName }
    val artwork =
        radioArtworkChain(
            activeNow?.artworkUri.orEmpty(),
            station?.let { resolvedLogos[it.uuid] } ?: station?.logoUrl.orEmpty(),
            item.artwork,
        )

    fun play(target: RadioStation) {
        scope.launch {
            val started =
                try {
                    app.radio.playAndRecord(target)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    false
                }
            if (!started) app.notices.tryEmit(tr(R.string.radio_play_failed))
        }
    }

    fun toggleFavorite() {
        val target = station ?: return
        when (app.radio.toggleFavoriteResult(target)) {
            RadioFavoriteResult.ADDED,
            RadioFavoriteResult.REMOVED,
            RadioFavoriteResult.INVALID -> Unit
            RadioFavoriteResult.LIMIT ->
                app.notices.tryEmit(tr(R.string.radio_favorite_limit))
            RadioFavoriteResult.HTTPS_ONLY ->
                app.notices.tryEmit(tr(R.string.radio_https_only))
            RadioFavoriteResult.FAILED ->
                app.notices.tryEmit(tr(R.string.radio_favorite_failed))
        }
    }

    val details: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                displayTitle,
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(8.dp))
            LiveBadge()
        }
        Text(
            displaySubtitle,
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(20.dp))
        Row(
            Modifier.fillMaxWidth()
                .padding(vertical = 12.dp)
                .liquidGlass(38.dp)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { previous?.let(::play) },
                enabled = previous != null,
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    Icons.Rounded.SkipPrevious,
                    tr(R.string.radio_previous_station),
                    Modifier.size(36.dp),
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
            IconButton(
                onClick = { next?.let(::play) },
                enabled = next != null,
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    Icons.Rounded.SkipNext,
                    tr(R.string.radio_next_station),
                    Modifier.size(36.dp),
                )
            }
            IconToggleButton(
                checked = favorite,
                onCheckedChange = { toggleFavorite() },
                enabled = station != null,
                modifier = Modifier.size(56.dp),
            ) {
                Icon(
                    if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    tr(
                        if (favorite) R.string.radio_favorite_remove
                        else R.string.radio_favorite_add
                    ),
                    tint =
                        if (favorite) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (homepage != null) {
            Spacer(Modifier.height(8.dp))
            GlassButton(
                onClick = { runCatching { app.platform.openUrl(homepage) } },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            ) {
                Icon(Icons.Rounded.OpenInNew, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(tr(R.string.radio_open_homepage), maxLines = 1)
            }
        }
        Spacer(Modifier.height(8.dp))
        GlassButton(
            onClick = onOpenHistory,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Icon(Icons.Rounded.History, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr(R.string.radio_history_title), maxLines = 1)
        }
        Spacer(Modifier.height(8.dp))
        GlassButton(
            onClick = { if (station != null) showSources = true },
            enabled = station != null,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Icon(Icons.Rounded.Tune, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(tr(R.string.sources), maxLines = 1)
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
                label = stationName,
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
                label = stationName,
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
                        tr(R.string.radio),
                        fontSize = 10.sp,
                        letterSpacing = 1.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stationName,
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
                        label = stationName,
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
    val activeStation = station
    if (showSources && activeStation != null) {
        RadioSourcesDialog(
            app = app,
            station = activeStation,
            onDismiss = { showSources = false },
        )
    }
}
