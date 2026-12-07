package app.spotygram

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val FILTER_MISSING = "missing"
private const val FILTER_YEAR = "year"
private const val FILTER_GENRE = "genre"
private const val FILTER_LOCKED = "locked"
private const val FILTER_LEGACY = "legacy"

private data class MetadataSummary(
    val total: Int,
    val missingYear: Int,
    val missingGenre: Int,
    val locked: Int,
    val legacy: Int,
    val user: Int,
    val tag: Int,
    val album: Int,
    val unknown: Int,
)

private fun summarizeMetadata(tracks: List<Track>): MetadataSummary =
    MetadataSummary(
        total = tracks.size,
        missingYear = tracks.count { it.year == 0 },
        missingGenre = tracks.count { it.genre.isBlank() },
        locked = tracks.count { it.yearLocked || it.genreLocked },
        legacy = tracks.count {
            it.yearSource == METADATA_SOURCE_LEGACY || it.genreSource == METADATA_SOURCE_LEGACY
        },
        user = tracks.count {
            it.yearSource == METADATA_SOURCE_USER || it.genreSource == METADATA_SOURCE_USER
        },
        tag = tracks.count {
            it.yearSource == METADATA_SOURCE_TAG || it.genreSource == METADATA_SOURCE_TAG
        },
        album = tracks.count {
            it.yearSource == METADATA_SOURCE_ALBUM || it.genreSource == METADATA_SOURCE_ALBUM
        },
        unknown = tracks.count {
            (it.year != 0 && it.yearSource.isBlank()) ||
                (it.genre.isNotBlank() && it.genreSource.isBlank())
        },
    )

private fun filterMetadataTracks(tracks: List<Track>, filter: String): List<Track> {
    val filtered =
        when (filter) {
            FILTER_YEAR -> tracks.filter { it.year == 0 }
            FILTER_GENRE -> tracks.filter { it.genre.isBlank() }
            FILTER_LOCKED -> tracks.filter { it.yearLocked || it.genreLocked }
            FILTER_LEGACY ->
                tracks.filter {
                    it.yearSource == METADATA_SOURCE_LEGACY ||
                        it.genreSource == METADATA_SOURCE_LEGACY
                }
            else -> tracks.filter { it.year == 0 || it.genre.isBlank() }
        }
    return filtered.sortedBy { it.title.lowercase() }
}

/**
 * M1 Metadata Center. Previews and applies only the safe "fill missing" batch backed by
 * local file tags and the linked album. No online provider is consulted in M1.
 */
@Composable
fun MetadataScreen(
    app: SpotygramApp,
    library: LibraryState,
    playingId: String,
    onBack: () -> Unit,
    onPlay: (Track, List<Track>) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var filter by rememberSaveable { mutableStateOf(FILTER_MISSING) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<MetadataFillPreview?>(null) }
    var confirmUndo by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    val summary = remember(library.tracks) { summarizeMetadata(library.tracks) }
    val tracks = remember(library.tracks, filter) { filterMetadataTracks(library.tracks, filter) }

    fun startPreview() {
        if (busy) return
        busy = true
        busyText = tr(R.string.metadata_busy_preview)
        scope.launch {
            try {
                preview = app.library.previewMissingMetadata()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = friendly(e)
            } finally {
                busy = false
                busyText = ""
            }
        }
    }

    fun applyPreview(result: MetadataFillPreview) {
        preview = null
        if (busy) return
        busy = true
        busyText = tr(R.string.metadata_busy_apply)
        scope.launch {
            try {
                val applied = app.library.applyMissingMetadata(result)
                app.library.reload()
                message =
                    if (applied > 0) tr(R.string.metadata_applied, applied)
                    else tr(R.string.metadata_none_missing)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = friendly(e)
            } finally {
                busy = false
                busyText = ""
            }
        }
    }

    fun undo() {
        confirmUndo = false
        if (busy) return
        busy = true
        busyText = tr(R.string.metadata_busy_undo)
        scope.launch {
            try {
                val restored = app.library.undoLastMetadataJob()
                app.library.reload()
                message =
                    if (restored > 0) tr(R.string.metadata_undone, restored)
                    else tr(R.string.metadata_nothing_to_undo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = friendly(e)
            } finally {
                busy = false
                busyText = ""
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back))
            }
            Column(Modifier.weight(1f)) {
                Text(tr(R.string.metadata_center), style = MaterialTheme.typography.headlineSmall)
                Text(
                    tr(R.string.metadata_summary_scope),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (busy) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
        ) {
            item(key = "summary") { SummaryCard(summary, busyText) }
            item(key = "local-only") {
                Text(
                    tr(R.string.metadata_local_only),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item(key = "actions") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = ::startPreview,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(tr(R.string.metadata_fill_missing)) }
                    Text(
                        tr(R.string.metadata_fill_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { confirmUndo = true },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(tr(R.string.metadata_undo)) }
                }
            }
            item(key = "filters") {
                FilterRow(current = filter, onSelect = { filter = it })
            }
            item(key = "list-header") {
                Text(
                    tr(R.string.metadata_missing_fields) + " · " + trackCount(tracks.size),
                    Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            if (tracks.isEmpty()) {
                item(key = "empty") {
                    Text(
                        tr(
                            if (filter == FILTER_MISSING) R.string.metadata_none_missing
                            else R.string.no_tracks
                        ),
                        Modifier.padding(24.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(tracks, key = { "metadata:${it.id}" }) { track ->
                    MetadataTrackRow(
                        track = track,
                        playing = track.id == playingId,
                        onPlay = { onPlay(track, tracks) },
                        onEdit = { editingId = track.id },
                    )
                }
            }
        }
    }

    preview?.let { result ->
        GlassDialog(
            onDismissRequest = { if (!busy) preview = null },
            title = { Text(tr(R.string.metadata_preview)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        tr(
                            R.string.metadata_preview_counts,
                            result.yearCount,
                            result.genreCount,
                            result.lockedSkipped,
                        )
                    )
                    if (result.candidates.isEmpty()) {
                        Text(tr(R.string.metadata_none_missing))
                    } else {
                        Text(
                            tr(R.string.metadata_examples),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        result.examples.forEach { candidate ->
                            val title = library.byId[candidate.trackId]?.title ?: candidate.trackId
                            Text("• $title — ${candidateSummary(candidate)}")
                        }
                    }
                    Text(
                        tr(R.string.metadata_local_only),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = result.candidates.isNotEmpty() && !busy,
                    onClick = { applyPreview(result) },
                ) { Text(tr(R.string.metadata_apply)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { preview = null }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }

    if (confirmUndo) {
        GlassDialog(
            onDismissRequest = { confirmUndo = false },
            title = { Text(tr(R.string.metadata_undo)) },
            text = { Text(tr(R.string.metadata_undo_confirm)) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = ::undo) { Text(tr(R.string.metadata_undo)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUndo = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }

    message?.let { text ->
        GlassDialog(
            onDismissRequest = { message = null },
            title = { Text(tr(R.string.metadata_center)) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { message = null }) { Text(tr(R.string.done)) }
            },
        )
    }

    val editing = editingId?.let(library.byId::get)
    if (editing != null) {
        TrackMetadataDialog(
            track = editing,
            library = library,
            onDismiss = { editingId = null },
            onSave = { year, genre, protect ->
                editingId = null
                app.action {
                    app.library.updateTrackMetadata(editing.id, year, genre, protect)
                }
            },
        )
    }
}

private fun candidateSummary(candidate: MetadataCandidate): String =
    buildList {
            if (candidate.year != 0)
                add(
                    "${tr(R.string.year)} ${candidate.year} " +
                        "(${metadataSourceLabel(candidate.yearSource)})"
                )
            if (candidate.genre.isNotEmpty())
                add(
                    "${tr(R.string.genre)} ${candidate.genre} " +
                        "(${metadataSourceLabel(candidate.genreSource)})"
                )
        }
        .joinToString(" · ")

@Composable
private fun SummaryCard(summary: MetadataSummary, busyText: String) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryStat(tr(R.string.metadata_total), summary.total, Modifier.weight(1f))
                SummaryStat(
                    tr(R.string.metadata_missing_year),
                    summary.missingYear,
                    Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryStat(
                    tr(R.string.metadata_missing_genre),
                    summary.missingGenre,
                    Modifier.weight(1f),
                )
                SummaryStat(tr(R.string.metadata_locked), summary.locked, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryStat(tr(R.string.metadata_legacy), summary.legacy, Modifier.weight(1f))
                SummaryStat(
                    tr(R.string.metadata_unknown_source),
                    summary.unknown,
                    Modifier.weight(1f),
                )
            }
            Text(
                tr(R.string.metadata_source),
                Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.titleSmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryStat(tr(R.string.metadata_user), summary.user, Modifier.weight(1f))
                SummaryStat(tr(R.string.metadata_tag), summary.tag, Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryStat(tr(R.string.metadata_album), summary.album, Modifier.weight(1f))
                Spacer(Modifier.weight(1f))
            }
            if (busyText.isNotEmpty()) {
                Text(
                    busyText,
                    Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SummaryStat(label: String, value: Int, modifier: Modifier = Modifier) {
    Column(modifier.padding(vertical = 2.dp)) {
        Text("$value", style = MaterialTheme.typography.titleLarge)
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FilterRow(current: String, onSelect: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOf(
                FILTER_MISSING to R.string.metadata_missing_fields,
                FILTER_YEAR to R.string.metadata_missing_year,
                FILTER_GENRE to R.string.metadata_missing_genre,
                FILTER_LOCKED to R.string.metadata_locked,
                FILTER_LEGACY to R.string.metadata_legacy,
            )
            .forEach { (key, label) ->
                FilterChip(
                    selected = current == key,
                    onClick = { onSelect(key) },
                    label = { Text(tr(label)) },
                )
            }
    }
}

@Composable
private fun MetadataTrackRow(
    track: Track,
    playing: Boolean,
    onPlay: () -> Unit,
    onEdit: () -> Unit,
) {
    val year = track.year.takeIf { it != 0 }?.toString().orEmpty().ifBlank {
        tr(R.string.unknown_year)
    }
    val genre = track.genre.ifBlank { tr(R.string.unknown_genre) }
    val sources =
        listOf(track.yearSource, track.genreSource)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" · ") { metadataSourceLabel(it) }
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onPlay)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(track, 44.dp)
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(
                track.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color =
                    if (playing) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "$year · $genre",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (sources.isNotEmpty())
                Text(
                    tr(R.string.metadata_source_label, sources),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        if (track.yearLocked || track.genreLocked)
            Icon(
                Icons.Rounded.Lock,
                tr(R.string.metadata_locked),
                Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        IconButton(onClick = onEdit) {
            Icon(
                Icons.Rounded.Edit,
                tr(R.string.metadata_edit_track, track.title),
            )
        }
    }
}
