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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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

private data class RadioHistoryStationOption(
    val key: String,
    val stationUuid: String,
    val stationName: String,
)

private data class RadioHistoryVisibleGroup(
    val group: RadioSongHistoryGroup,
    val occurrences: List<RadioSongStationOccurrence>,
)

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
    var stationFilter by rememberSaveable { mutableStateOf<String?>(null) }

    val groups = remember(history) { groupRadioSongHistory(history) }
    val stationOptions = remember(groups) { buildRadioHistoryStationOptions(groups) }
    val stationKeys = remember(stationOptions) { stationOptions.map { it.key }.toSet() }
    val activeStationKey = radioHistoryResolvedStationFilter(stationFilter, stationKeys)
    LaunchedEffect(stationKeys, activeStationKey) {
        if (stationFilter != null && stationFilter != activeStationKey) {
            stationFilter = null
        }
    }

    val matches by
        produceState<Map<String, RadioSongMatchStatus>?>(
            initialValue = null,
            groups,
            libraryState,
        ) {
            value =
                withContext(Dispatchers.Default) {
                    val cache = HashMap<Pair<String, String>, RadioSongMatchStatus>()
                    buildMap {
                        groups.forEach { group ->
                            put(
                                group.songKey,
                                cache.getOrPut(group.artist to group.title) {
                                    libraryState
                                        .matchRadioSong(group.artist, group.title)
                                        .status
                                },
                            )
                        }
                    }
                }
        }

    val visibleGroups =
        remember(groups, wishlist, matches, filter, activeStationKey) {
            groups.mapNotNull { group ->
                val occurrences =
                    radioHistoryFilteredOccurrences(group, activeStationKey)
                if (activeStationKey != null && occurrences.isEmpty()) return@mapNotNull null
                val saved = group.songKey in wishlist
                val status = matches?.get(group.songKey)
                val passes =
                    when (filter) {
                        RadioHistoryFilter.ALL -> true
                        RadioHistoryFilter.SAVED -> saved
                        RadioHistoryFilter.IN_LIBRARY ->
                            status == RadioSongMatchStatus.IN_LIBRARY
                        RadioHistoryFilter.MISSING -> status == RadioSongMatchStatus.MISSING
                    }
                if (!passes) null else RadioHistoryVisibleGroup(group, occurrences)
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
            if (groups.isNotEmpty()) {
                Text(
                    tr(R.string.radio_history_count, groups.size),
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

        if (stationOptions.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = activeStationKey == null,
                    onClick = { stationFilter = null },
                    label = { Text(tr(R.string.radio_history_all_stations)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                stationOptions.forEach { option ->
                    val station = app.radio.station(option.stationUuid)
                    val stationName =
                        radioHistoryStationDisplayName(
                            option.stationName,
                            station?.name.orEmpty(),
                            tr(R.string.radio),
                        )
                    FilterChip(
                        selected = activeStationKey == option.key,
                        onClick = { stationFilter = option.key },
                        label = {
                            Text(
                                stationName,
                                Modifier.widthIn(max = 200.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            StationArtwork(
                                url = station?.logoUrl.orEmpty(),
                                size = 22.dp,
                                modifier = Modifier.clearAndSetSemantics {},
                                label = stationName,
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }

        if (visibleGroups.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                RadioHistoryEmptyState(history.isEmpty())
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visibleGroups, key = { it.group.songKey }) { visible ->
                    val group = visible.group
                    val query =
                        remember(group.artist, group.title) {
                            listOf(group.artist.trim(), group.title.trim())
                                .filter { it.isNotEmpty() }
                                .joinToString(" ")
                        }
                    val representative =
                        remember(group.songKey, history, activeStationKey) {
                            radioHistoryRepresentativeEntry(history, group, activeStationKey)
                        }
                    RadioHistoryRow(
                        app = app,
                        group = group,
                        occurrences = visible.occurrences,
                        saved = group.songKey in wishlist,
                        status = matches?.get(group.songKey),
                        onToggleWishlist = {
                            representative?.let { app.radioHistory.toggleWishlist(it) }
                        },
                        onAcquire = { if (query.isNotEmpty()) onAcquire(query) },
                    )
                }
            }
        }
    }
}

internal fun radioHistoryResolvedStationFilter(
    stationFilter: String?,
    stationKeys: Set<String>,
): String? = stationFilter?.takeIf { it in stationKeys }

internal fun radioHistoryStationKey(stationUuid: String, stationName: String): String =
    if (stationUuid.isNotBlank()) {
        "uuid:$stationUuid"
    } else {
        "name:${radioSongNormalizeText(stationName, RADIO_SONG_HISTORY_MAX_STATION_NAME_CHARS)}"
    }

internal fun radioHistoryFilteredOccurrences(
    group: RadioSongHistoryGroup,
    stationKey: String?,
): List<RadioSongStationOccurrence> =
    if (stationKey == null) {
        group.occurrences
    } else {
        group.occurrences.filter {
            radioHistoryStationKey(it.stationUuid, it.stationName) == stationKey
        }
    }

internal fun radioHistoryOccurrencesLastSeen(
    occurrences: List<RadioSongStationOccurrence>
): Long = occurrences.maxOfOrNull { it.lastSeenAt } ?: 0L

internal fun radioHistoryOccurrencesSeenCount(
    occurrences: List<RadioSongStationOccurrence>
): Int = occurrences.sumOf { it.seenCount }

private fun buildRadioHistoryStationOptions(
    groups: List<RadioSongHistoryGroup>,
): List<RadioHistoryStationOption> {
    val options = LinkedHashMap<String, RadioHistoryStationOption>()
    groups
        .flatMap { it.occurrences }
        .sortedWith(
            compareByDescending<RadioSongStationOccurrence> { it.lastSeenAt }
                .thenBy { it.stationUuid }
                .thenBy { it.stationName }
        )
        .forEach { occurrence ->
            val key = radioHistoryStationKey(occurrence.stationUuid, occurrence.stationName)
            val existing = options[key]
            if (existing == null) {
                options[key] =
                    RadioHistoryStationOption(
                        key = key,
                        stationUuid = occurrence.stationUuid,
                        stationName = occurrence.stationName,
                    )
            } else if (existing.stationName.isBlank() && occurrence.stationName.isNotBlank()) {
                options[key] = existing.copy(stationName = occurrence.stationName)
            }
        }
    return options.values.toList()
}

private fun radioHistoryRepresentativeEntry(
    entries: List<RadioSongHistoryEntry>,
    group: RadioSongHistoryGroup,
    stationKey: String?,
): RadioSongHistoryEntry? {
    val matching =
        entries.filter { entry ->
            entry.songKey.ifBlank { radioSongKey(entry.artist, entry.title) } == group.songKey
        }
    val ordered =
        matching.sortedWith(
            compareByDescending<RadioSongHistoryEntry> { it.lastSeenAt }
                .thenByDescending { it.id }
                .thenByDescending { it.firstSeenAt }
        )
    val preferred =
        if (stationKey == null) {
            null
        } else {
            ordered.firstOrNull {
                radioHistoryStationKey(it.stationUuid, it.stationName) == stationKey
            }
        }
    val chosen = preferred ?: ordered.firstOrNull()
    return chosen?.let { entry ->
        if (entry.songKey.isBlank() && group.songKey.isNotBlank()) {
            entry.copy(songKey = group.songKey)
        } else {
            entry
        }
    }
        ?: group.occurrences.firstOrNull()?.let { occurrence ->
            RadioSongHistoryEntry(
                stationUuid = occurrence.stationUuid,
                stationName = occurrence.stationName,
                artist = group.artist,
                title = group.title,
                songKey = group.songKey,
                firstSeenAt = occurrence.firstSeenAt,
                lastSeenAt = occurrence.lastSeenAt,
                seenCount = occurrence.seenCount,
            )
        }
}

private fun radioHistoryStationDisplayName(
    name: String,
    stationName: String,
    fallback: String,
): String =
    name.trim().ifBlank { stationName.trim() }.ifBlank { fallback }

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
    app: SpotygramApp,
    group: RadioSongHistoryGroup,
    occurrences: List<RadioSongStationOccurrence>,
    saved: Boolean,
    status: RadioSongMatchStatus?,
    onToggleWishlist: () -> Unit,
    onAcquire: () -> Unit,
) {
    val firstStation = occurrences.firstOrNull()
    val fallbackStation =
        firstStation?.let { occurrence ->
            radioHistoryStationDisplayName(
                occurrence.stationName,
                app.radio.station(occurrence.stationUuid)?.name.orEmpty(),
                tr(R.string.radio),
            )
        } ?: tr(R.string.radio)
    val title = group.title.trim().ifBlank { tr(R.string.radio) }
    val artist = group.artist.trim().ifBlank { fallbackStation }
    val lastSeenAt = radioHistoryOccurrencesLastSeen(occurrences)
    val lastSeen = if (lastSeenAt > 0L) formatRadioHistoryDate(lastSeenAt) else ""
    val totalSeen = radioHistoryOccurrencesSeenCount(occurrences)
    val metadata =
        buildList {
                if (lastSeen.isNotEmpty()) add(tr(R.string.radio_history_last_seen, lastSeen))
                if (totalSeen > 1) {
                    add(tr(R.string.radio_history_seen_count, totalSeen))
                }
            }
            .joinToString(" · ")
    val query =
        listOf(group.artist.trim(), group.title.trim())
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
        if (occurrences.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                occurrences.forEach { occurrence ->
                    RadioHistoryStationOccurrenceRow(app, occurrence)
                }
            }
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
private fun RadioHistoryStationOccurrenceRow(
    app: SpotygramApp,
    occurrence: RadioSongStationOccurrence,
) {
    val station = app.radio.station(occurrence.stationUuid)
    val stationName =
        radioHistoryStationDisplayName(
            occurrence.stationName,
            station?.name.orEmpty(),
            tr(R.string.radio),
        )
    val logoDescription = tr(R.string.radio_history_station_logo, stationName)
    val lastSeen =
        if (occurrence.lastSeenAt > 0L) formatRadioHistoryDate(occurrence.lastSeenAt) else ""
    val metadata =
        buildList {
                if (lastSeen.isNotEmpty()) add(tr(R.string.radio_history_last_seen, lastSeen))
                if (occurrence.seenCount > 1) {
                    add(tr(R.string.radio_history_seen_count, occurrence.seenCount))
                }
            }
            .joinToString(" · ")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StationArtwork(
                url = station?.logoUrl.orEmpty(),
                size = 28.dp,
                modifier =
                    Modifier.clearAndSetSemantics {
                        contentDescription = logoDescription
                    },
                label = stationName,
            )
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(
                    tr(R.string.radio_history_heard_on_station, stationName),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (metadata.isNotEmpty()) {
                    Text(
                        metadata,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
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
