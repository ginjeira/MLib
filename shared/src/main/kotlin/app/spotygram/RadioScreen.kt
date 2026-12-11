package app.spotygram

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RadioScreen(app: SpotygramApp, player: Player?) {
    val favorites by app.radio.favorites.collectAsStateWithLifecycle()
    val recents by app.radio.recents.collectAsStateWithLifecycle()
    val top by app.radio.top.collectAsStateWithLifecycle()
    val playing = observePlayer(player)
    val scope = rememberCoroutineScope()
    val desktop = app.platform.isDesktop
    val favoritesById = remember(favorites) { favorites.associateBy { it.uuid } }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<RadioStation>>(emptyList()) }
    var searchLoading by remember { mutableStateOf(false) }
    var searchFailed by remember { mutableStateOf(false) }
    var searchAttempt by remember { mutableIntStateOf(0) }
    var topLoading by remember { mutableStateOf(false) }
    var topFailed by remember { mutableStateOf(false) }
    var topAttempt by remember { mutableIntStateOf(0) }
    var playFailure by remember { mutableStateOf<RadioStation?>(null) }
    var favoriteFailure by remember { mutableStateOf<RadioStation?>(null) }
    val hasQuery = query.isNotBlank()

    LaunchedEffect(query, searchAttempt) {
        val text = query.trim()
        if (text.isEmpty()) {
            results = emptyList()
            searchLoading = false
            searchFailed = false
            return@LaunchedEffect
        }
        searchLoading = true
        searchFailed = false
        delay(300)
        try {
            results = withContext(Dispatchers.IO) { app.radio.search(text) }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            results = emptyList()
            searchFailed = true
        } finally {
            searchLoading = false
        }
    }

    LaunchedEffect(topAttempt) {
        if (topAttempt == 0 && app.radio.top.value.isNotEmpty()) return@LaunchedEffect
        topLoading = true
        topFailed = false
        try {
            topFailed = app.radio.refreshTop().isEmpty()
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            topFailed = true
        } finally {
            topLoading = false
        }
    }

    fun play(station: RadioStation) {
        if (desktop) return
        playFailure = null
        scope.launch {
            val started =
                try {
                    app.radio.playAndRecord(station)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    false
                }
            if (!started) playFailure = station
        }
    }

    fun toggleFavorite(station: RadioStation) {
        val wasFavorite = favoritesById.containsKey(station.uuid)
        val favorite = app.radio.toggleFavorite(station)
        favoriteFailure = if (!wasFavorite && !favorite) station else null
    }

    val currentItem = player?.takeIf { it.isExternalMode() }?.currentMediaItem

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
    ) {
        item(key = "header") {
            Text(
                tr(R.string.radio),
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                style = MaterialTheme.typography.headlineSmall,
            )
        }
        if (desktop) {
            item(key = "desktop") {
                RadioNotice(title = tr(R.string.radio_unsupported_desktop))
            }
        }
        if (currentItem != null) {
            item(key = "nowPlaying") {
                NowPlayingCard(
                    item = currentItem,
                    playing = playing.playing,
                    onToggle = { togglePlayback(player) },
                )
            }
        }
        item(key = "search") {
            Column {
                MusicSearch(
                    value = query,
                    onChange = { query = it },
                    placeholder = tr(R.string.radio_search),
                )
                if (!hasQuery)
                    Text(
                        tr(R.string.radio_search_hint),
                        Modifier.padding(horizontal = 20.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
            }
        }
        playFailure?.let { station ->
            item(key = "playFailure") {
                RadioNotice(
                    title =
                        tr(
                            if (station.isHttpsPlayable) R.string.radio_play_failed
                            else R.string.radio_https_only
                        ),
                    help = if (station.isHttpsPlayable) null else tr(R.string.radio_https_only_help),
                    onRetry = { play(station) },
                    onDismiss = { playFailure = null },
                )
            }
        }
        favoriteFailure?.let {
            item(key = "favoriteFailure") {
                RadioNotice(
                    title =
                        tr(
                            if (it.isHttpsPlayable) R.string.radio_favorite_limit
                            else R.string.radio_https_only
                        ),
                    help =
                        tr(
                            if (it.isHttpsPlayable) R.string.radio_favorite_limit_help
                            else R.string.radio_https_only_help
                        ),
                    onDismiss = { favoriteFailure = null },
                )
            }
        }
        if (hasQuery) {
            item(key = "resultsHeader") {
                SectionTitle(tr(R.string.radio_search))
            }
            when {
                searchLoading ->
                    item(key = "searchLoading") {
                        LoadingRow()
                    }
                searchFailed ->
                    item(key = "searchFailed") {
                        RadioNotice(
                            title = tr(R.string.radio_search_failed),
                            onRetry = { searchAttempt++ },
                        )
                    }
                results.isEmpty() ->
                    item(key = "noResults") {
                        Text(
                            tr(R.string.radio_no_results),
                            Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                else ->
                    items(results, key = { "result:${it.uuid}" }) { station ->
                        RadioStationRow(
                            station = station,
                            favorite = favoritesById.containsKey(station.uuid),
                            playEnabled = !desktop,
                            onPlay = { play(station) },
                            onToggleFavorite = { toggleFavorite(station) },
                            onOpenHomepage = { url -> runCatching { app.platform.openUrl(url) } },
                        )
                    }
            }
        } else {
            if (favorites.isNotEmpty()) {
                item(key = "favoritesHeader") {
                    SectionTitle(tr(R.string.radio_favorites))
                }
                items(favorites, key = { "favorite:${it.uuid}" }) { station ->
                    RadioStationRow(
                        station = station,
                        favorite = true,
                        playEnabled = !desktop,
                        onPlay = { play(station) },
                        onToggleFavorite = { toggleFavorite(station) },
                        onOpenHomepage = { url -> runCatching { app.platform.openUrl(url) } },
                    )
                }
            }
            if (recents.isNotEmpty()) {
                item(key = "recentsHeader") {
                    SectionTitle(tr(R.string.radio_recent))
                }
                items(recents, key = { "recent:${it.uuid}" }) { station ->
                    RadioStationRow(
                        station = station,
                        favorite = favoritesById.containsKey(station.uuid),
                        playEnabled = !desktop,
                        onPlay = { play(station) },
                        onToggleFavorite = { toggleFavorite(station) },
                        onOpenHomepage = { url -> runCatching { app.platform.openUrl(url) } },
                    )
                }
            }
            when {
                topLoading ->
                    item(key = "topLoading") {
                        LoadingRow()
                    }
                topFailed ->
                    item(key = "topFailed") {
                        RadioNotice(
                            title = tr(R.string.radio_search_failed),
                            onRetry = { topAttempt++ },
                        )
                    }
                top.isNotEmpty() -> {
                    item(key = "topHeader") {
                        SectionTitle(tr(R.string.radio_top))
                    }
                    items(top, key = { "top:${it.uuid}" }) { station ->
                        RadioStationRow(
                            station = station,
                            favorite = favoritesById.containsKey(station.uuid),
                            playEnabled = !desktop,
                            onPlay = { play(station) },
                            onToggleFavorite = { toggleFavorite(station) },
                            onOpenHomepage = { url -> runCatching { app.platform.openUrl(url) } },
                        )
                    }
                }
            }
            if (
                favorites.isEmpty() &&
                    recents.isEmpty() &&
                    top.isEmpty() &&
                    !topLoading &&
                    !topFailed
            ) {
                item(key = "empty") { RadioEmptyState() }
            }
        }
    }
}

@Composable
private fun RadioStationRow(
    station: RadioStation,
    favorite: Boolean,
    playEnabled: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenHomepage: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationArtwork(station.favicon, 52.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    station.name,
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(6.dp))
                LiveBadge()
            }
            val subtitle = stationSubtitle(station)
            if (subtitle.isNotEmpty())
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            if (!station.isHttpsPlayable)
                Text(
                    tr(R.string.radio_https_only),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
        }
        val homepage = station.homepage.trim()
        if (homepage.startsWith("https://", true) || homepage.startsWith("http://", true))
            IconButton(onClick = { onOpenHomepage(homepage) }) {
                Icon(
                    Icons.Rounded.OpenInNew,
                    tr(R.string.radio_open_homepage),
                    Modifier.size(20.dp),
                )
            }
        IconToggleButton(checked = favorite, onCheckedChange = { onToggleFavorite() }) {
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
        IconButton(onClick = onPlay, enabled = playEnabled) {
            Icon(
                Icons.Rounded.PlayArrow,
                tr(R.string.radio_station_actions),
                tint =
                    if (playEnabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            )
        }
    }
}

@Composable
private fun NowPlayingCard(
    item: MediaItem,
    playing: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                RoundedCornerShape(18.dp),
            )
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationArtwork(item.artwork, 64.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.title.ifBlank { tr(R.string.radio) },
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(6.dp))
                LiveBadge()
            }
            if (item.artist.isNotBlank())
                Text(
                    item.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        IconButton(onClick = onToggle) {
            Icon(
                if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                tr(R.string.radio_station_actions),
                Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun StationArtwork(url: String, size: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier.size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Rounded.Radio,
            null,
            Modifier.size(size * 0.45f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        safeArtwork(url)?.let { artwork ->
            AsyncImage(
                model = artwork,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
private fun LiveBadge() {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            tr(R.string.radio_live),
            Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun LoadingRow() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            tr(R.string.radio_search),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RadioNotice(
    title: String,
    help: String? = null,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        if (help != null)
            Text(
                help,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        if (onRetry != null || onDismiss != null)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onRetry != null)
                    TextButton(onClick = onRetry) {
                        Text(tr(R.string.radio_retry))
                    }
                if (onDismiss != null)
                    TextButton(onClick = onDismiss) {
                        Text(tr(R.string.close))
                    }
            }
    }
}

@Composable
private fun RadioEmptyState() {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Rounded.Radio,
            null,
            Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            tr(R.string.radio_empty_title),
            Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            tr(R.string.radio_empty_help),
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

private fun stationSubtitle(station: RadioStation): String {
    val tags =
        station.tags
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(3)
            .joinToString(" · ")
    return listOfNotNull(
        station.countryCode.takeIf { it.isNotBlank() },
        tags.takeIf { it.isNotEmpty() },
        station.codec.takeIf { it.isNotBlank() },
        station.bitrate.takeIf { it > 0 }?.let { "$it kbps" },
    )
        .joinToString(" · ")
}

private fun safeArtwork(url: String): String? =
    url.trim().takeIf {
        it.startsWith("https://", ignoreCase = true) ||
            it.startsWith("data:image/", ignoreCase = true)
    }
