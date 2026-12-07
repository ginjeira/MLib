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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.LaunchedEffect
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
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    var wizard by remember { mutableStateOf(false) }
    var providers by remember {
        mutableStateOf(setOf(MetadataProvider.ITUNES, MetadataProvider.DEEZER))
    }
    var externalPreview by remember { mutableStateOf<ExternalPreview?>(null) }
    var onlineRunning by remember { mutableStateOf(false) }
    var onlineDone by remember { mutableStateOf(0) }
    var onlineTotal by remember { mutableStateOf(0) }
    var onlineStartedAt by remember { mutableStateOf(0L) }
    var onlineElapsedSeconds by remember { mutableStateOf(0L) }
    var onlineJob by remember { mutableStateOf<Job?>(null) }

    val summary = remember(library.tracks) { summarizeMetadata(library.tracks) }
    val tracks = remember(library.tracks, filter) { filterMetadataTracks(library.tracks, filter) }

    LaunchedEffect(onlineRunning, onlineStartedAt) {
        while (onlineRunning) {
            onlineElapsedSeconds =
                ((System.currentTimeMillis() - onlineStartedAt) / 1_000L).coerceAtLeast(0L)
            delay(1_000L)
        }
    }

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

    fun startExternal() {
        if (busy || providers.isEmpty()) return
        val selected = providers
        wizard = false
        externalPreview = null
        busy = true
        onlineRunning = true
        onlineDone = 0
        onlineTotal = 0
        onlineElapsedSeconds = 0
        onlineStartedAt = System.currentTimeMillis()
        val job =
            scope.launch {
                try {
                    val result =
                        app.previewExternalMetadata(selected) { done, total ->
                            scope.launch(Dispatchers.Main.immediate) {
                                onlineDone = done
                                onlineTotal = total
                            }
                        }
                    externalPreview = result
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = friendly(e)
                } finally {
                    onlineRunning = false
                    busy = false
                    onlineJob = null
                }
            }
        onlineJob = job
    }

    fun cancelExternal() {
        onlineJob?.cancel()
        onlineJob = null
    }

    fun applyExternal(result: ExternalPreview) {
        externalPreview = null
        if (busy) return
        busy = true
        busyText = tr(R.string.metadata_busy_apply)
        scope.launch {
            try {
                val applied = app.applyExternalMetadata(result)
                app.library.reload()
                message =
                    if (applied > 0) tr(R.string.metadata_applied_online, applied)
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
                        onClick = { wizard = true },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(tr(R.string.metadata_online)) }
                    Text(
                        tr(R.string.metadata_online_help),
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

    if (wizard) {
        GlassDialog(
            onDismissRequest = { if (!busy) wizard = false },
            title = { Text(tr(R.string.metadata_online)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(tr(R.string.metadata_online_help))
                    Text(
                        tr(R.string.metadata_providers),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    MetadataProviderChoice(
                        label = tr(R.string.metadata_provider_itunes),
                        checked = MetadataProvider.ITUNES in providers,
                        onCheckedChange = { checked ->
                            providers = providers.toggle(MetadataProvider.ITUNES, checked)
                        },
                    )
                    MetadataProviderChoice(
                        label = tr(R.string.metadata_provider_deezer),
                        checked = MetadataProvider.DEEZER in providers,
                        onCheckedChange = { checked ->
                            providers = providers.toggle(MetadataProvider.DEEZER, checked)
                        },
                    )
                    MetadataProviderChoice(
                        label = tr(R.string.metadata_provider_musicbrainz),
                        checked = MetadataProvider.MUSICBRAINZ in providers,
                        onCheckedChange = { checked ->
                            providers = providers.toggle(MetadataProvider.MUSICBRAINZ, checked)
                        },
                    )
                    Text(
                        tr(R.string.metadata_musicbrainz_slower),
                        Modifier.padding(start = 32.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        tr(R.string.metadata_online_privacy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        tr(R.string.metadata_offline_mode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            wizard = false
                            startPreview()
                        },
                        enabled = !busy,
                    ) { Text(tr(R.string.metadata_fill_missing)) }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = providers.isNotEmpty() && !busy,
                    onClick = ::startExternal,
                ) { Text(tr(R.string.metadata_start_online)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { wizard = false }) {
                    Text(tr(R.string.metadata_cancel))
                }
            },
        )
    }

    if (onlineRunning) {
        GlassDialog(
            onDismissRequest = {},
            title = { Text(tr(R.string.metadata_online)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text(tr(R.string.metadata_progress, onlineDone, onlineTotal))
                    }
                    val rate =
                        if (onlineElapsedSeconds > 0) {
                            onlineDone.toDouble() / onlineElapsedSeconds
                        } else 0.0
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            tr(
                                R.string.metadata_elapsed,
                                durationText(onlineElapsedSeconds),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val remaining =
                            if (rate > 0.0 && onlineTotal > onlineDone) {
                                ((onlineTotal - onlineDone) / rate).toLong()
                            } else null
                        Text(
                            if (remaining != null) {
                                tr(R.string.metadata_eta, durationText(remaining))
                            } else {
                                tr(R.string.metadata_eta_estimating)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        tr(R.string.metadata_online_privacy),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = ::cancelExternal) {
                    Text(tr(R.string.metadata_cancel))
                }
            },
        )
    }

    externalPreview?.let { result ->
        val empty = result.fill.candidates.isEmpty()
        GlassDialog(
            onDismissRequest = { if (!busy) externalPreview = null },
            title = { Text(tr(R.string.metadata_preview)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        tr(
                            R.string.metadata_preview_counts,
                            result.fill.yearCount,
                            result.fill.genreCount,
                            result.fill.lockedSkipped,
                        )
                    )
                    Text(
                        tr(
                            R.string.metadata_provider_counts,
                            result.providerCounts[METADATA_SOURCE_ITUNES] ?: 0,
                            result.providerCounts[METADATA_SOURCE_DEEZER] ?: 0,
                            result.providerCounts[METADATA_SOURCE_MUSICBRAINZ] ?: 0,
                        )
                    )
                    val localFills = result.providerCounts[METADATA_SOURCE_TAG] ?: 0
                    if (localFills > 0) {
                        Text(
                            tr(R.string.metadata_local_fills, localFills),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        tr(R.string.metadata_ambiguous) +
                            ": " +
                            result.ambiguous +
                            " · " +
                            tr(R.string.metadata_no_match) +
                            ": " +
                            result.noMatch +
                            " · " +
                            tr(R.string.metadata_errors) +
                            ": " +
                            result.errors
                    )
                    if (empty) {
                        Text(tr(R.string.metadata_online_empty))
                    } else {
                        Text(
                            tr(R.string.metadata_examples),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        result.examples.forEach { example ->
                            val year =
                                example.year.takeIf { it != 0 }?.toString()
                                    ?: tr(R.string.unknown_year)
                            val genre = example.genre.ifBlank { tr(R.string.unknown_genre) }
                            Text("• ${example.title} — ${example.artist}")
                            Text(
                                "$year · $genre · ${metadataSourceLabel(example.provider)} · " +
                                    tr(
                                        R.string.metadata_confidence,
                                        (example.confidence.coerceIn(0f, 1f) * 100f)
                                            .roundToInt(),
                                    ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(
                        tr(R.string.metadata_online_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        if (empty) externalPreview = null else applyExternal(result)
                    },
                ) {
                    Text(
                        tr(
                            if (empty) R.string.done
                            else R.string.metadata_apply_online
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { externalPreview = null }) {
                    Text(tr(R.string.metadata_cancel))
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

private fun durationText(seconds: Long): String {
    val total = seconds.coerceAtLeast(0L)
    val hours = total / 3_600L
    val minutes = (total % 3_600L) / 60L
    val secs = total % 60L
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    } else {
        "$minutes:${secs.toString().padStart(2, '0')}"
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
private fun MetadataProviderChoice(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(
            value = checked,
            role = Role.Checkbox,
            onValueChange = onCheckedChange,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

private fun Set<MetadataProvider>.toggle(
    provider: MetadataProvider,
    enabled: Boolean,
): Set<MetadataProvider> = if (enabled) this + provider else this - provider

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
