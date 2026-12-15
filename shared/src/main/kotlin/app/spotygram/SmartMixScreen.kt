package app.spotygram

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private data class SmartFilterChip(val label: String, val negative: Boolean = false)

internal fun smartMixFallbackHintRes(fallback: SmartMixFallback): Int? =
    when (fallback) {
        SmartMixFallback.RELAXED_KEYWORDS -> R.string.smart_mix_relaxed_hint
        SmartMixFallback.RELAXED_FILTERS -> R.string.smart_mix_relaxed_filters_hint
        SmartMixFallback.NONE, SmartMixFallback.NO_MATCH -> null
    }

private data class SmartMixUiState(
    val query: String = "",
    val hideDuplicates: Boolean = true,
    val librarySnapshot: LibraryState? = null,
    val loading: Boolean = false,
    val error: Boolean = false,
    val result: SmartMixResult? = null,
)

private val smartMixPlaylistSaveMutex = Mutex()

private fun smartIntentLabel(intent: SmartIntent): String =
    tr(
        when (intent) {
            SmartIntent.CALM -> R.string.smart_mix_intent_calm
            SmartIntent.ENERGETIC -> R.string.smart_mix_intent_energetic
            SmartIntent.HAPPY -> R.string.smart_mix_intent_happy
            SmartIntent.SAD -> R.string.smart_mix_intent_sad
            SmartIntent.ROMANTIC -> R.string.smart_mix_intent_romantic
            SmartIntent.AGGRESSIVE -> R.string.smart_mix_intent_aggressive
            SmartIntent.FOCUS -> R.string.smart_mix_intent_focus
            SmartIntent.PARTY -> R.string.smart_mix_intent_party
            SmartIntent.WORKOUT -> R.string.smart_mix_intent_workout
            SmartIntent.SLEEP -> R.string.smart_mix_intent_sleep
            SmartIntent.DRIVE -> R.string.smart_mix_intent_drive
            SmartIntent.RAINY -> R.string.smart_mix_intent_rainy
            SmartIntent.NIGHT -> R.string.smart_mix_intent_night
            SmartIntent.MORNING -> R.string.smart_mix_intent_morning
        }
    )

private fun smartFilterChips(parsed: SmartQuery): List<SmartFilterChip> {
    val chips = ArrayList<SmartFilterChip>()
    parsed.years.sorted().forEach { year ->
        chips += SmartFilterChip(tr(R.string.smart_mix_filter_year, year))
    }
    parsed.decades.sorted().forEach { decade ->
        chips += SmartFilterChip(tr(R.string.smart_mix_filter_decade, decade))
    }
    parsed.excludedYears.sorted().forEach { year ->
        chips +=
            SmartFilterChip(
                tr(R.string.smart_mix_filter_excluded_year, year),
                negative = true,
            )
    }
    parsed.excludedDecades.sorted().forEach { decade ->
        chips +=
            SmartFilterChip(
                tr(R.string.smart_mix_filter_excluded_decade, decade),
                negative = true,
            )
    }
    parsed.genres.forEach { genre ->
        chips += SmartFilterChip(tr(R.string.smart_mix_filter_genre, genre))
    }
    parsed.excludedGenres.sorted().forEach { genre ->
        chips += SmartFilterChip(tr(R.string.smart_mix_filter_excluded_genre, genre), negative = true)
    }
    parsed.intents.sortedBy { it.ordinal }.forEach { intent ->
        chips += SmartFilterChip(tr(R.string.smart_mix_filter_intent, smartIntentLabel(intent)))
    }
    parsed.excludedIntents.sortedBy { it.ordinal }.forEach { intent ->
        chips +=
            SmartFilterChip(
                tr(R.string.smart_mix_filter_excluded_intent, smartIntentLabel(intent)),
                negative = true,
            )
    }
    parsed.keywords.forEach { keyword ->
        chips += SmartFilterChip(tr(R.string.smart_mix_filter_keyword, keyword))
    }
    parsed.excludedKeywords.sorted().forEach { keyword ->
        chips +=
            SmartFilterChip(
                tr(R.string.smart_mix_filter_excluded_keyword, keyword),
                negative = true,
            )
    }
    val min = parsed.durationMinSec
    val max = parsed.durationMaxSec
    when {
        min != null && max != null ->
            chips +=
                SmartFilterChip(
                    tr(
                        R.string.smart_mix_filter_duration_between,
                        seconds(min.toLong()),
                        seconds(max.toLong()),
                    )
                )
        min != null ->
            chips +=
                SmartFilterChip(
                    tr(R.string.smart_mix_filter_duration_min, seconds(min.toLong()))
                )
        max != null ->
            chips +=
                SmartFilterChip(
                    tr(R.string.smart_mix_filter_duration_max, seconds(max.toLong()))
                )
    }
    if (parsed.offlineOnly) chips += SmartFilterChip(tr(R.string.smart_mix_filter_offline))
    if (parsed.likedOnly) chips += SmartFilterChip(tr(R.string.smart_mix_filter_liked))
    return chips
}

@Composable
fun SmartMixScreen(
    app: SpotygramApp,
    onBack: () -> Unit,
    onPlayMix: (tracks: List<Track>, startIndex: Int, shuffle: Boolean, query: String) -> Unit,
) {
    val libraryState by app.library.state.collectAsStateWithLifecycle()
    val hideDuplicates by app.hideDuplicates.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val trimmed = query.trim()
    val focus = LocalFocusManager.current
    var searchState by remember { mutableStateOf(SmartMixUiState()) }
    LaunchedEffect(trimmed, hideDuplicates, libraryState) {
        val snapshot = libraryState
        if (trimmed.isEmpty()) {
            searchState =
                SmartMixUiState(
                    query = "",
                    hideDuplicates = hideDuplicates,
                    librarySnapshot = snapshot,
                )
            return@LaunchedEffect
        }
        val text = trimmed
        val options = SmartMixOptions(hideDuplicates = hideDuplicates)
        searchState =
            SmartMixUiState(
                query = text,
                hideDuplicates = hideDuplicates,
                librarySnapshot = snapshot,
                loading = true,
            )
        try {
            delay(200)
            val computed =
                withContext(Dispatchers.Default) {
                    SmartMix.search(snapshot, text, options)
                }
            currentCoroutineContext().ensureActive()
            searchState =
                SmartMixUiState(
                    query = text,
                    hideDuplicates = hideDuplicates,
                    librarySnapshot = snapshot,
                    result = computed,
                )
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            searchState =
                SmartMixUiState(
                    query = text,
                    hideDuplicates = hideDuplicates,
                    librarySnapshot = snapshot,
                    error = true,
                )
        }
    }
    val state =
        when {
            trimmed.isEmpty() ->
                SmartMixUiState(
                    query = "",
                    hideDuplicates = hideDuplicates,
                    librarySnapshot = libraryState,
                )
            searchState.query != trimmed ||
                searchState.hideDuplicates != hideDuplicates ||
                searchState.librarySnapshot != libraryState ->
                SmartMixUiState(
                    query = trimmed,
                    hideDuplicates = hideDuplicates,
                    librarySnapshot = libraryState,
                    loading = true,
                )
            else -> searchState
        }
    val hasPlayableTracks =
        remember(libraryState.tracks) {
            libraryState.tracks.any { it.inLibrary && (it.local || it.available) }
        }
    val currentResult = state.result
    val mixTracks = currentResult?.let { it.mixTracks.ifEmpty { it.tracks } }.orEmpty()
    val displayTracks = mixTracks
    val canPlay = currentResult != null && displayTracks.isNotEmpty()
    val filterChips = currentResult?.let { smartFilterChips(it.parsed) }.orEmpty()
    var saveDialogOpen by rememberSaveable { mutableStateOf(false) }
    var playlistName by rememberSaveable { mutableStateOf("") }
    var dialogError by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var savedPlaylistName by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(trimmed, hideDuplicates) {
        if (savedPlaylistName.isNotEmpty()) savedPlaylistName = ""
        if (saveDialogOpen && !saving) {
            saveDialogOpen = false
            dialogError = ""
        }
    }

    fun openSaveDialog() {
        if (!canPlay) return
        playlistName = tr(R.string.smart_mix_playlist_default_name, trimmed).trim().take(80)
        dialogError = ""
        saveDialogOpen = true
    }

    fun savePlaylist() {
        val name = playlistName.trim().take(80)
        if (name.isEmpty()) {
            dialogError = tr(R.string.smart_mix_playlist_name_required)
            return
        }
        val ids = displayTracks.map { it.id }.distinct()
        if (!canPlay || ids.isEmpty() || saving) return
        val description = trimmed.take(512)
        val queryAtSave = trimmed
        saving = true
        dialogError = ""
        app.scope.launch {
            try {
                var alreadySaved = false
                smartMixPlaylistSaveMutex.withLock {
                    val existing =
                        app.library.state.value.playlists.firstOrNull { playlist ->
                            playlist.name == name &&
                                playlist.description == description &&
                                playlist.mixEnabled &&
                                playlist.tracks.toSet() == ids.toSet()
                        }
                    if (existing != null) {
                        alreadySaved = true
                    } else {
                        app.library.createPlaylist(
                            name,
                            ids,
                            description = description,
                            mixEnabled = true,
                        )
                    }
                }
                val message =
                    if (alreadySaved) {
                        tr(R.string.smart_mix_playlist_already_saved, name)
                    } else {
                        tr(R.string.smart_mix_playlist_saved, name)
                    }
                if (queryAtSave == trimmed) {
                    saveDialogOpen = false
                    savedPlaylistName = name
                    dialogError = ""
                }
                app.notices.tryEmit(message)
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                val message = tr(R.string.smart_mix_playlist_save_failed)
                dialogError = message
                app.notices.tryEmit(message)
            } finally {
                saving = false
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
                    tr(R.string.smart_mix_title),
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    tr(R.string.smart_mix_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon =
                    if (query.isNotEmpty()) {
                        {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Rounded.Close, tr(R.string.smart_mix_clear_query))
                            }
                        }
                    } else null,
                placeholder = { Text(tr(R.string.smart_mix_query_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            )
        }
        Row(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                    R.string.smart_mix_example_rock,
                    R.string.smart_mix_example_jazz,
                    R.string.smart_mix_example_relax,
                ).forEach { example ->
                FilterChip(
                    selected = query == tr(example),
                    onClick = {
                        query = tr(example)
                        focus.clearFocus()
                    },
                    label = { Text(tr(example)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        if (trimmed.isEmpty()) {
            Column(
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Rounded.Tune,
                    null,
                    Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.secondary,
                )
                Text(
                    tr(R.string.smart_mix_blank_title),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    tr(R.string.smart_mix_blank_help),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            if (currentResult != null && filterChips.isNotEmpty()) {
                Row(
                    Modifier.fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    filterChips.forEach { chip ->
                        val background =
                            if (chip.negative) MaterialTheme.colorScheme.errorContainer
                            else MaterialTheme.colorScheme.surfaceVariant
                        val foreground =
                            if (chip.negative) MaterialTheme.colorScheme.onErrorContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        Text(
                            chip.label,
                            Modifier.clip(RoundedCornerShape(12.dp))
                                .background(background)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = foreground,
                        )
                    }
                }
            }
            if (state.error) {
                Box(
                    Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Info,
                            null,
                            Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            tr(R.string.smart_mix_error),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else if (state.loading || currentResult == null) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            tr(R.string.smart_mix_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                val fallbackHintRes = smartMixFallbackHintRes(currentResult.fallback)
                if (fallbackHintRes != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.Info,
                            null,
                            Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.tertiary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            tr(fallbackHintRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
                if (displayTracks.isEmpty()) {
                    Box(
                        Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.QueueMusic,
                                null,
                                Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                tr(
                                    if (hasPlayableTracks) R.string.smart_mix_no_match_title
                                    else R.string.smart_mix_no_playable_title
                                ),
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                tr(
                                    if (hasPlayableTracks) R.string.smart_mix_no_match_help
                                    else R.string.smart_mix_no_playable_help
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    Text(
                        tr(R.string.smart_mix_results_count, displayTracks.size),
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GlassButton(
                            onClick = { onPlayMix(displayTracks, 0, false, trimmed) },
                            enabled = canPlay,
                            tint = spectrumAccent(0),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(R.string.smart_mix_play_action))
                        }
                        GlassButton(
                            onClick = { onPlayMix(displayTracks, 0, true, trimmed) },
                            enabled = canPlay,
                            tint = spectrumAccent(1),
                        ) {
                            Icon(Icons.Rounded.Shuffle, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(R.string.smart_mix_shuffle_action))
                        }
                        GlassButton(
                            onClick = { openSaveDialog() },
                            enabled = canPlay && !saving,
                            tint = spectrumAccent(2),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(R.string.smart_mix_save_action))
                        }
                    }
                    if (savedPlaylistName.isNotEmpty()) {
                        Text(
                            tr(R.string.smart_mix_playlist_saved, savedPlaylistName),
                            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                    LazyColumn(
                        Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
                    ) {
                        itemsIndexed(displayTracks, key = { _, track -> track.id }) { index, track ->
                            val album = libraryState.albumTitleByTrack[track.id].orEmpty()
                            val subtitle =
                                listOf(track.subtitle, album)
                                    .filter { it.isNotBlank() }
                                    .joinToString(" · ")
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(role = Role.Button) {
                                        onPlayMix(displayTracks, index, false, trimmed)
                                    }
                                    .semantics {
                                        contentDescription =
                                            tr(R.string.smart_mix_play_track, track.title)
                                    }
                                    .heightIn(min = 64.dp)
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Artwork(track, 44.dp)
                                Column(Modifier.weight(1f).padding(start = 10.dp, end = 4.dp)) {
                                    Text(
                                        track.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    if (subtitle.isNotEmpty()) {
                                        Text(
                                            subtitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (track.duration > 0) {
                                    Text(
                                        seconds(track.duration.toLong()),
                                        Modifier.padding(start = 4.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (saveDialogOpen) {
        val nameError =
            dialogError.ifBlank {
                if (playlistName.isBlank()) tr(R.string.smart_mix_playlist_name_required) else ""
            }
        GlassDialog(
            onDismissRequest = {
                if (!saving) {
                    saveDialogOpen = false
                    dialogError = ""
                }
            },
            title = { Text(tr(R.string.smart_mix_save_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        tr(R.string.smart_mix_save_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = playlistName,
                        onValueChange = {
                            playlistName = it.take(80)
                            if (dialogError.isNotEmpty()) dialogError = ""
                        },
                        label = { Text(tr(R.string.smart_mix_save_name_label)) },
                        singleLine = true,
                        enabled = !saving,
                        isError = nameError.isNotEmpty(),
                        supportingText =
                            if (nameError.isNotEmpty()) {
                                { Text(nameError) }
                            } else null,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !saving && playlistName.isNotBlank() && canPlay,
                    onClick = { savePlaylist() },
                ) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(tr(R.string.smart_mix_playlist_saving))
                    } else {
                        Text(tr(R.string.save))
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        saveDialogOpen = false
                        dialogError = ""
                    },
                ) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
}
