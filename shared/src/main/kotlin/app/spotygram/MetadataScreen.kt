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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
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
    val jobState by app.metadataJob.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(FILTER_MISSING) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var busyText by remember { mutableStateOf("") }
    var confirmUndo by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var wizard by remember { mutableStateOf(false) }
    var providers by remember {
        mutableStateOf(setOf(MetadataProvider.ITUNES, MetadataProvider.DEEZER))
    }
    var startedAt by remember { mutableStateOf(System.currentTimeMillis()) }
    var elapsedSeconds by remember { mutableStateOf(0L) }
    var reviewOpen by remember { mutableStateOf(false) }
    var bulkOpen by remember { mutableStateOf(false) }
    var bulkPlan by remember { mutableStateOf<BulkMetadataPlan?>(null) }

    val summary = remember(library.tracks) { summarizeMetadata(library.tracks) }
    val tracks = remember(library.tracks, filter) { filterMetadataTracks(library.tracks, filter) }
    val jobActive = jobState is MetadataJobState.Running || jobState is MetadataJobState.Ready

    LaunchedEffect(Unit) { app.reloadMetadataJob() }

    val runningKey = jobState is MetadataJobState.Running
    val readyKey = (jobState as? MetadataJobState.Ready)?.createdAt
    LaunchedEffect(runningKey, readyKey) {
        when {
            runningKey -> {
                startedAt = System.currentTimeMillis()
                elapsedSeconds = 0L
                while (true) {
                    elapsedSeconds =
                        ((System.currentTimeMillis() - startedAt) / 1_000L).coerceAtLeast(0L)
                    delay(1_000L)
                }
            }
            readyKey != null -> {
                elapsedSeconds = 0L
                reviewOpen = true
            }
            else -> {
                elapsedSeconds = 0L
                reviewOpen = false
            }
        }
    }

    fun stageLabel(value: String): String =
        when (value) {
            METADATA_STAGE_LOCAL -> tr(R.string.metadata_job_stage_local)
            METADATA_STAGE_ONLINE -> tr(R.string.metadata_job_stage_online)
            else -> tr(R.string.metadata_job_running)
        }

    fun startCombined() {
        if (busy || jobActive) return
        wizard = false
        app.startMetadataJob(providers)
    }

    fun cancelCombined() {
        app.cancelMetadataJob()
    }

    fun applyCombined() {
        if (busy || jobState !is MetadataJobState.Ready) return
        busy = true
        busyText = tr(R.string.metadata_busy_apply)
        scope.launch {
            try {
                val applied = app.applyMetadataJob()
                app.library.reload()
                message =
                    if (applied > 0) tr(R.string.metadata_job_applied, applied)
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

    fun discardCombined() {
        if (busy) return
        reviewOpen = false
        app.discardMetadataJob()
        message = tr(R.string.metadata_job_discarded)
    }

    fun applyBulk(plan: BulkMetadataPlan) {
        bulkPlan = null
        if (busy || plan.updates.isEmpty()) return
        busy = true
        busyText = tr(R.string.metadata_busy_apply)
        scope.launch {
            try {
                var applied = 0
                for (update in plan.updates) {
                    val current = app.library.state.value.byId[update.trackId] ?: continue
                    val year =
                        if (!plan.includeLocked &&
                            update.year != current.year &&
                            current.yearLocked
                        ) {
                            current.year
                        } else update.year
                    val genre =
                        if (!plan.includeLocked &&
                            update.genre != current.genre &&
                            current.genreLocked
                        ) {
                            current.genre
                        } else update.genre
                    if (year == current.year && genre == current.genre) continue
                    app.library.updateTrackMetadata(update.trackId, year, genre, update.protect)
                    applied++
                }
                app.library.reload()
                message =
                    if (applied > 0) tr(R.string.metadata_bulk_applied, applied)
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
            item(key = "actions") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { wizard = true },
                        enabled = !busy && !jobActive,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(tr(R.string.metadata_fill_missing)) }
                    when (val state = jobState) {
                        is MetadataJobState.Running -> {
                            val rate =
                                if (state.stage == METADATA_STAGE_ONLINE &&
                                    elapsedSeconds > 0
                                ) {
                                    state.done.toDouble() / elapsedSeconds
                                } else 0.0
                            Surface(
                                Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color =
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            ) {
                                Column(
                                    Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CircularProgressIndicator(
                                            Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Text(
                                            tr(R.string.metadata_job_running),
                                            style = MaterialTheme.typography.titleSmall,
                                        )
                                    }
                                    Text(stageLabel(state.stage))
                                    if (state.stage == METADATA_STAGE_ONLINE &&
                                        state.total > 0
                                    ) {
                                        Text(
                                            tr(
                                                R.string.metadata_job_progress,
                                                state.done,
                                                state.total,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(
                                            tr(
                                                R.string.metadata_elapsed,
                                                durationText(elapsedSeconds),
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (state.stage == METADATA_STAGE_ONLINE) {
                                            val remaining =
                                                if (rate > 0.0 && state.total > state.done) {
                                                    ((state.total - state.done) / rate).toLong()
                                                } else null
                                            Text(
                                                if (remaining != null) {
                                                    tr(
                                                        R.string.metadata_eta,
                                                        durationText(remaining),
                                                    )
                                                } else {
                                                    tr(R.string.metadata_eta_estimating)
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color =
                                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = ::cancelCombined,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) { Text(tr(R.string.metadata_job_cancel)) }
                                }
                            }
                        }
                        is MetadataJobState.Ready -> {
                            Surface(
                                Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                            ) {
                                Column(
                                    Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        tr(R.string.metadata_job_ready_title),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        tr(
                                            R.string.metadata_job_ready_counts,
                                            state.preview.fill.yearCount,
                                            state.preview.fill.genreCount,
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text(
                                        tr(R.string.metadata_job_waiting),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { reviewOpen = true },
                                            enabled = !busy,
                                        ) { Text(tr(R.string.metadata_job_review)) }
                                        TextButton(
                                            onClick = ::discardCombined,
                                            enabled = !busy,
                                        ) { Text(tr(R.string.metadata_job_discard)) }
                                    }
                                }
                            }
                        }
                        is MetadataJobState.Failed -> {
                            Surface(
                                Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                            ) {
                                Column(
                                    Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        tr(R.string.metadata_job_failed),
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        state.message,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    TextButton(
                                        onClick = ::discardCombined,
                                        enabled = !busy,
                                    ) { Text(tr(R.string.metadata_job_discard)) }
                                }
                            }
                        }
                        MetadataJobState.Idle -> Unit
                    }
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
                    OutlinedButton(
                        onClick = { bulkOpen = true },
                        enabled = !busy && tracks.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(tr(R.string.metadata_bulk_edit)) }
                    Text(
                        tr(R.string.metadata_bulk_scope, tracks.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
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

    val readyState = jobState as? MetadataJobState.Ready
    if (readyState != null && reviewOpen) {
        val result = readyState.preview
        val empty = result.fill.candidates.isEmpty()
        GlassDialog(
            onDismissRequest = { if (!busy) reviewOpen = false },
            title = { Text(tr(R.string.metadata_preview)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val local = result.local
                    val counts = result.localCounts
                    Text(
                        tr(
                            R.string.metadata_local_counts,
                            local.yearCount,
                            counts.tagYear,
                            counts.albumYear,
                            local.genreCount,
                            counts.tagGenre,
                            counts.albumGenre,
                            counts.lockedSkipped,
                        )
                    )
                    result.online?.let { online ->
                        Text(
                            tr(
                                R.string.metadata_online_counts,
                                online.providerCounts[METADATA_SOURCE_ITUNES] ?: 0,
                                online.providerCounts[METADATA_SOURCE_DEEZER] ?: 0,
                                online.providerCounts[METADATA_SOURCE_MUSICBRAINZ] ?: 0,
                            )
                        )
                        Text(
                            tr(R.string.metadata_ambiguous) +
                                ": " +
                                online.ambiguous +
                                " · " +
                                tr(R.string.metadata_no_match) +
                                ": " +
                                online.noMatch +
                                " · " +
                                tr(R.string.metadata_errors) +
                                ": " +
                                online.errors
                        )
                    } ?: Text(
                        tr(R.string.metadata_online_skipped),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (empty) {
                        Text(tr(R.string.metadata_none_missing))
                    } else {
                        Text(
                            tr(R.string.metadata_examples),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        result.fill.examples.forEach { candidate ->
                            val title = library.byId[candidate.trackId]?.title ?: candidate.trackId
                            Text("• $title — ${candidateSummary(candidate)}")
                            val onlineExample =
                                result.online?.examples?.firstOrNull {
                                    it.trackId == candidate.trackId
                                }
                            if (onlineExample != null) {
                                Text(
                                    tr(
                                        R.string.metadata_confidence,
                                        (onlineExample.confidence.coerceIn(0f, 1f) * 100f)
                                            .roundToInt(),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Text(
                        tr(R.string.metadata_fill_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = result.fill.candidates.isNotEmpty() && !busy,
                    onClick = ::applyCombined,
                ) { Text(tr(R.string.metadata_apply)) }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = !busy, onClick = ::discardCombined) {
                        Text(tr(R.string.metadata_job_discard))
                    }
                    TextButton(enabled = !busy, onClick = { reviewOpen = false }) {
                        Text(tr(R.string.done))
                    }
                }
            },
        )
    }

    if (wizard) {
        GlassDialog(
            onDismissRequest = { if (!busy) wizard = false },
            title = { Text(tr(R.string.metadata_fill_missing)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(tr(R.string.metadata_fill_help))
                    Text(
                        tr(R.string.metadata_local_always),
                        style = MaterialTheme.typography.titleSmall,
                    )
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
                    if (providers.isEmpty()) {
                        Text(
                            tr(R.string.metadata_local_only_selection),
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
                TextButton(
                    enabled = !busy,
                    onClick = ::startCombined,
                ) { Text(tr(R.string.metadata_start)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { wizard = false }) {
                    Text(tr(R.string.metadata_cancel))
                }
            },
        )
    }

    bulkPlan?.let { plan ->
        GlassDialog(
            onDismissRequest = { bulkPlan = null },
            title = { Text(tr(R.string.metadata_bulk_confirm)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        tr(
                            R.string.metadata_bulk_preview,
                            plan.updates.size,
                            plan.lockedSkipped,
                        )
                    )
                    if (plan.updates.isEmpty()) {
                        Text(tr(R.string.metadata_none_missing))
                    } else {
                        plan.updates.take(5).forEach { update ->
                            val title = library.byId[update.trackId]?.title ?: update.trackId
                            val year =
                                update.year.takeIf { it != 0 }?.toString()
                                    ?: tr(R.string.unknown_year)
                            val genre = update.genre.ifBlank { tr(R.string.unknown_genre) }
                            Text("• $title — $year · $genre")
                        }
                        if (plan.updates.size > 5) Text("…")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = plan.updates.isNotEmpty() && !busy,
                    onClick = { applyBulk(plan) },
                ) { Text(tr(R.string.metadata_apply)) }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { bulkPlan = null }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }

    if (bulkOpen) {
        BulkMetadataDialog(
            count = tracks.size,
            onDismiss = { bulkOpen = false },
            onPreview = { year, genre, protect, includeLocked ->
                bulkOpen = false
                bulkPlan = planBulkMetadata(tracks, year, genre, protect, includeLocked)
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
private fun BulkMetadataDialog(
    count: Int,
    onDismiss: () -> Unit,
    onPreview: (year: Int?, genre: String?, protect: Boolean, includeLocked: Boolean) -> Unit,
) {
    var yearText by rememberSaveable { mutableStateOf("") }
    var genreText by rememberSaveable { mutableStateOf("") }
    var clearGenre by rememberSaveable { mutableStateOf(false) }
    var protect by rememberSaveable { mutableStateOf(true) }
    var includeLocked by rememberSaveable { mutableStateOf(false) }
    val parsedYear = yearText.trim().toIntOrNull()
    val yearValid =
        yearText.isBlank() || (parsedYear != null && (parsedYear == 0 || parsedYear in 1000..2100))
    val hasFields = yearText.isNotBlank() || clearGenre || genreText.isNotBlank()
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.metadata_bulk_edit)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(tr(R.string.metadata_bulk_scope, count))
                Text(
                    tr(R.string.metadata_bulk_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = yearText,
                    onValueChange = { value -> yearText = value.filter(Char::isDigit).take(4) },
                    label = { Text(tr(R.string.metadata_bulk_year)) },
                    singleLine = true,
                    isError = yearText.isNotBlank() && !yearValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = genreText,
                    onValueChange = { genreText = it.take(128) },
                    label = { Text(tr(R.string.metadata_bulk_genre)) },
                    singleLine = true,
                    enabled = !clearGenre,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    Modifier.fillMaxWidth().toggleable(
                        value = clearGenre,
                        role = Role.Checkbox,
                        onValueChange = { clearGenre = it },
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = clearGenre, onCheckedChange = null)
                    Text(
                        tr(R.string.metadata_bulk_clear_genre),
                        Modifier.padding(start = 8.dp),
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tr(R.string.metadata_protect),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(checked = protect, onCheckedChange = { protect = it })
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tr(R.string.metadata_bulk_include_locked),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(checked = includeLocked, onCheckedChange = { includeLocked = it })
                }
                if (includeLocked) {
                    Text(
                        tr(R.string.metadata_bulk_locked_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = yearValid && hasFields,
                onClick = {
                    onPreview(
                        yearText.trim().toIntOrNull(),
                        if (clearGenre) "" else genreText.trim().takeIf { it.isNotEmpty() },
                        protect,
                        includeLocked,
                    )
                },
            ) { Text(tr(R.string.metadata_bulk_preview_action)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) }
        },
    )
}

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
