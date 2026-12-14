package app.spotygram

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class RadioHistoryFilter(val label: Int) {
    ALL(R.string.radio_history_filter_all),
    SAVED(R.string.radio_history_filter_saved),
    IN_LIBRARY(R.string.radio_history_filter_in_library),
    MISSING(R.string.radio_history_filter_missing),
}

@Composable
fun RadioHistoryScreen(
    app: SpotygramApp,
    onBack: () -> Unit,
    onAcquire: (String) -> Unit,
) {
    LaunchedEffect(Unit) { app.radioHistory.refresh() }
    val history by app.radioHistory.history.collectAsStateWithLifecycle()
    val wishlist by app.radioHistory.wishlist.collectAsStateWithLifecycle()
    val libraryState by app.library.state.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(RadioHistoryFilter.ALL) }

    val matches by
        produceState<Map<Long, RadioSongMatchStatus>?>(
            initialValue = null,
            history,
            libraryState,
        ) {
            value =
                withContext(Dispatchers.Default) {
                    val cache = HashMap<Pair<String, String>, RadioSongMatchStatus>()
                    buildMap {
                        history.forEach { entry ->
                            put(
                                entry.id,
                                cache.getOrPut(entry.artist to entry.title) {
                                    libraryState
                                        .matchRadioSong(entry.artist, entry.title)
                                        .status
                                },
                            )
                        }
                    }
                }
        }
    val ordered = remember(history) {
        history.sortedWith(
            compareByDescending<RadioSongHistoryEntry> { it.lastSeenAt }
                .thenByDescending { it.id }
        )
    }
    val visible = remember(ordered, wishlist, matches, filter) {
        ordered.filter { entry ->
            val saved = entry.songKey in wishlist
            val status = matches?.get(entry.id)
            when (filter) {
                RadioHistoryFilter.ALL -> true
                RadioHistoryFilter.SAVED -> saved
                RadioHistoryFilter.IN_LIBRARY -> status == RadioSongMatchStatus.IN_LIBRARY
                RadioHistoryFilter.MISSING -> status == RadioSongMatchStatus.MISSING
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back))
            }
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(
                    tr(R.string.radio_history_title),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    tr(R.string.radio_history_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (history.isNotEmpty()) {
                Text(
                    tr(R.string.radio_history_count, history.size),
                    Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Row(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RadioHistoryFilter.entries.forEach { option ->
                FilterChip(
                    selected = filter == option,
                    onClick = { filter = option },
                    label = { Text(tr(option.label)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }

        if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                RadioHistoryEmptyState(history.isEmpty())
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible, key = { it.id }) { entry ->
                    val query =
                        remember(entry.artist, entry.title) {
                            listOf(entry.artist.trim(), entry.title.trim())
                                .filter { it.isNotEmpty() }
                                .joinToString(" ")
                        }
                    RadioHistoryRow(
                        entry = entry,
                        saved = entry.songKey in wishlist,
                        status = matches?.get(entry.id),
                        onToggleWishlist = { app.radioHistory.toggleWishlist(entry) },
                        onAcquire = { if (query.isNotEmpty()) onAcquire(query) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RadioHistoryEmptyState(emptyHistory: Boolean) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Rounded.History,
            null,
            Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            tr(
                if (emptyHistory) R.string.radio_history_empty_title
                else R.string.radio_history_filter_empty_title
            ),
            Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            tr(
                if (emptyHistory) R.string.radio_history_empty_help
                else R.string.radio_history_filter_empty_help
            ),
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun RadioHistoryRow(
    entry: RadioSongHistoryEntry,
    saved: Boolean,
    status: RadioSongMatchStatus?,
    onToggleWishlist: () -> Unit,
    onAcquire: () -> Unit,
) {
    val stationName =
        entry.stationName.trim().ifBlank { tr(R.string.radio) }
    val title = entry.title.trim().ifBlank { tr(R.string.radio) }
    val artist = entry.artist.trim().ifBlank { stationName }
    val lastSeen =
        if (entry.lastSeenAt > 0L) formatRadioHistoryDate(entry.lastSeenAt) else ""
    val metadata =
        buildList {
                if (lastSeen.isNotEmpty()) add(tr(R.string.radio_history_last_seen, lastSeen))
                if (entry.seenCount > 1) {
                    add(tr(R.string.radio_history_seen_count, entry.seenCount))
                }
            }
            .joinToString(" · ")
    val query =
        listOf(entry.artist.trim(), entry.title.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp)
            .liquidGlass(22.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    artist,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stationName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            RadioHistoryMatchBadge(status)
        }
        if (metadata.isNotEmpty()) {
            Text(
                metadata,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconToggleButton(
                checked = saved,
                onCheckedChange = { onToggleWishlist() },
                modifier =
                    Modifier.size(48.dp).semantics {
                        stateDescription =
                            tr(
                                if (saved) R.string.radio_history_saved
                                else R.string.radio_history_not_saved
                            )
                    },
            ) {
                Icon(
                    if (saved) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    tr(
                        if (saved) R.string.radio_history_remove_saved
                        else R.string.radio_history_save
                    ),
                    tint =
                        if (saved) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = onAcquire,
                enabled = query.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.Search, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    tr(R.string.radio_history_search_telegram),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RadioHistoryMatchBadge(status: RadioSongMatchStatus?) {
    if (status == null) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {
            Box(
                Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            }
        }
        return
    }
    val label =
        when (status) {
            RadioSongMatchStatus.IN_LIBRARY -> R.string.radio_history_match_in_library
            RadioSongMatchStatus.POSSIBLE -> R.string.radio_history_match_possible
            RadioSongMatchStatus.MISSING -> R.string.radio_history_match_missing
        }
    val container =
        when (status) {
            RadioSongMatchStatus.IN_LIBRARY -> MaterialTheme.colorScheme.secondaryContainer
            RadioSongMatchStatus.POSSIBLE -> MaterialTheme.colorScheme.tertiaryContainer
            RadioSongMatchStatus.MISSING -> MaterialTheme.colorScheme.surfaceVariant
        }
    val content =
        when (status) {
            RadioSongMatchStatus.IN_LIBRARY ->
                MaterialTheme.colorScheme.onSecondaryContainer
            RadioSongMatchStatus.POSSIBLE -> MaterialTheme.colorScheme.onTertiaryContainer
            RadioSongMatchStatus.MISSING -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = container,
        contentColor = content,
    ) {
        Text(
            tr(label),
            Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}

private fun formatRadioHistoryDate(timestamp: Long): String =
    SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(timestamp))
