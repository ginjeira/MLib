package app.spotygram

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.compose.SubcomposeAsyncImage
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun PlaylistMixBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier
            .semantics(mergeDescendants = true) {
                contentDescription = tr(R.string.playlist_mix_badge_description)
            },
        color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f),
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            tr(R.string.playlist_mix_badge),
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.secondary,
        )
    }
}

@Composable
internal fun PlaylistMixToggle(
    mixEnabled: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth()
            .toggleable(
                value = mixEnabled,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .semantics {
                stateDescription =
                    tr(
                        if (mixEnabled) R.string.crossfade_mode_mix
                        else R.string.playlist_mix_normal
                    )
            }
            .heightIn(min = 48.dp)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(tr(R.string.playlist_mix_title), style = MaterialTheme.typography.bodyMedium)
            Text(
                tr(R.string.playlist_mix_help),
                Modifier.padding(top = 2.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            tr(
                if (mixEnabled) R.string.crossfade_mode_mix
                else R.string.playlist_mix_normal
            ),
            style = MaterialTheme.typography.labelMedium,
            color =
                if (mixEnabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(6.dp))
        GlassSwitch(checked = mixEnabled, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun PlaylistCover(playlist: Playlist, library: LibraryState) {
    val tracks =
        remember(playlist.tracks, library.tracks) {
            playlist.tracks.asSequence().mapNotNull { library.byId[it] }.take(4).toList()
        }
    Box(
        Modifier.size(56.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val cover = playlist.coverUrl
        val coverModel: Any? =
            when {
                cover.startsWith("http://") ||
                    cover.startsWith("https://") ||
                    cover.startsWith("data:") -> cover
                cover.isNotBlank() && File(cover).isFile -> File(cover)
                else -> null
            }
        if (coverModel != null) {
            SubcomposeAsyncImage(
                model = coverModel,
                contentDescription = playlist.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                loading = { PlaylistCoverFallback(playlist, tracks) },
                error = { PlaylistCoverFallback(playlist, tracks) },
            )
        } else {
            PlaylistCoverFallback(playlist, tracks)
        }
    }
}

@Composable
private fun PlaylistCoverFallback(playlist: Playlist, tracks: List<Track>) {
    if (tracks.none { it.art.isNotBlank() })
        AsyncImage(
            model = MusicAcquisitionRules.genreCoverPreset(playlist.name),
            contentDescription = playlist.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
    else if (tracks.size == 1) Artwork(tracks.first(), 56.dp)
    else
        Column {
            repeat(2) { row ->
                Row {
                    repeat(2) { column -> Artwork(tracks.getOrNull(row * 2 + column), 28.dp) }
                }
            }
        }
}

@OptIn(ExperimentalFoundationApi::class, dev.chrisbanes.haze.ExperimentalHazeApi::class)
@Composable
fun PlaylistsScreen(
    library: LibraryState,
    onCreate: () -> Unit,
    onOpen: (Long) -> Unit,
    onMore: (Playlist) -> Unit,
    onDownloadToDevice: (List<String>) -> Unit,
    download: DownloadState,
    onReorder: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val prefs = LocalApp.current.prefs
    val default = SortSpec(SortField.TITLE, SortDirection.ASC)
    var encoded by rememberSaveable {
        mutableStateOf(SortPrefs.read(prefs, "playlists", default).encode())
    }
    val spec = remember(encoded) { SortSpec.decode(encoded) ?: default }
    fun applySort(next: SortSpec) {
        encoded = next.encode()
        SortPrefs.write(prefs, "playlists", next)
    }
    val playlists =
        remember(library.playlists, library.playlistCounts, query, spec) {
            val filtered =
                library.playlists.filter { it.name.contains(query.trim(), ignoreCase = true) }
            LibrarySort.playlists(filtered, spec, library.playlistCounts)
        }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                tr(R.string.playlists),
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
            )
            LibrarySortButton(
                spec = spec,
                default = default,
                options =
                    listOf(
                        SortOption(SortField.CUSTOM, R.string.sort_custom_order),
                        SortOption(SortField.TITLE, R.string.title),
                        SortOption(SortField.DATE_ADDED, R.string.sort_date_created, SortDirection.DESC),
                        SortOption(SortField.DATE_UPDATED, R.string.sort_last_updated, SortDirection.DESC),
                        SortOption(SortField.TRACK_COUNT, R.string.sort_track_count),
                    ),
                onSelect = ::applySort,
            )
            if (spec.field == SortField.CUSTOM && library.playlists.size > 1) {
                GlassIconButton(onClick = onReorder) {
                    Icon(Icons.Rounded.DragHandle, tr(R.string.reorder_playlists))
                }
            }
            CompositionLocalProvider(LocalGlassSourceSelection provides GlassEnvironmentSources) {
                GlassIconButton(onClick = onCreate, tint = spectrumAccent(2)) {
                    Icon(
                        Icons.Rounded.Add,
                        tr(R.string.new_playlist),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        if (library.playlists.isNotEmpty())
            MusicSearch(query, { query = it }, tr(R.string.find_playlist))
        LazyColumn(
            state = rememberLazyListState(cacheWindow = MusicListCacheWindow),
            modifier = Modifier.weight(1f).glassContent(),
            contentPadding = PaddingValues(top = 8.dp, bottom = LocalDockInset.current + 12.dp),
        ) {
            if (playlists.isEmpty())
                item {
                    Column(Modifier.padding(24.dp)) {
                        Text(
                            if (query.isBlank()) tr(R.string.playlists_empty_title)
                            else tr(R.string.no_results),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            tr(R.string.playlists_empty_help),
                            Modifier.padding(top = 12.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            items(playlists, key = { it.id }) { playlist ->
                val haptic = LocalHapticFeedback.current
                Row(
                    Modifier.fillMaxWidth()
                        .combinedClickable(
                            onClick = { onOpen(playlist.id) },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onMore(playlist)
                            },
                            onLongClickLabel = tr(R.string.playlist_actions),
                        )
                        .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlaylistCover(playlist, library)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(
                            playlist.name,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                trackCount(library.playlistCounts[playlist.id] ?: 0),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (playlist.mixEnabled) PlaylistMixBadge()
                        }
                        if (playlist.description.isNotBlank()) {
                            Text(
                                playlist.description,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    val playlistTracks = playlist.tracks.mapNotNull { library.byId[it] }
                    OfflineDownloadButton(
                        downloaded = playlistTracks.isNotEmpty() && playlistTracks.size == playlist.tracks.size && playlistTracks.all { it.offlineCopyValid },
                        downloading = download.trackId in playlist.tracks,
                        enabled = playlistTracks.any { it.available && !it.offlineCopyValid },
                        contentDescription = tr(R.string.playlist_download_offline),
                        onClick = { onDownloadToDevice(playlist.tracks) },
                    )
                    IconButton(onClick = { onMore(playlist) }) {
                        Icon(
                            Icons.Rounded.MoreVert,
                            tr(R.string.playlist_actions_named, playlist.name),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(
    ExperimentalLayoutApi::class,
    ExperimentalFoundationApi::class,
    dev.chrisbanes.haze.ExperimentalHazeApi::class,
)
@Composable
fun PlaylistEditor(
    app: SpotygramApp,
    library: LibraryState,
    addingTo: Long?,
    onClose: () -> Unit,
    onSaved: (Long) -> Unit,
    onPickCover: ((ByteArray?) -> Unit) -> Unit = { callback -> callback(null) },
) {
    var name by rememberSaveable { mutableStateOf("") }
    var description by rememberSaveable { mutableStateOf("") }
    var coverUrl by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var mixEnabled by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var coverSuggestions by remember { mutableStateOf(emptyList<String>()) }
    var coverBusy by remember { mutableStateOf(false) }
    var coverError by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val compact = LocalConfiguration.current.screenHeightDp < 480 || imeVisible()
    val playlist = library.playlists.firstOrNull { it.id == addingTo }
    val members = remember(playlist) { playlist?.tracks?.toSet().orEmpty() }
    val chosen = remember(selected) { selected.toSet() }
    val tracks by
        produceState(emptyList<Track>(), library.tracks, query, members) {
            value =
                withContext(Dispatchers.Default) {
                    val search = query.trim()
                    library.tracks.filter {
                        ensureActive()
                        it.inLibrary && it.id !in members && it.matches(search)
                    }
                }
        }
    fun leave() {
        if (!saving) {
            if (name.isNotBlank() || selected.isNotEmpty()) discard = true else onClose()
        }
    }
    BackHandler { leave() }
    LaunchedEffect(library.tracks, members) {
        selected = ArrayList(selected.filter { it in library.byId && it !in members })
    }
    Column(Modifier.widthIn(max = 720.dp).fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(onClick = ::leave, enabled = !saving) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back))
            }
            Text(
                if (addingTo == null) tr(R.string.new_playlist) else tr(R.string.add_tracks),
                style = MaterialTheme.typography.headlineSmall,
            )
        }
        if (addingTo == null)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fieldWidth = if (compact) maxWidth / 2 else maxWidth
                FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (compact) 2 else 1) {
                    Box(Modifier.width(fieldWidth).align(Alignment.CenterVertically)) {
                        OutlinedTextField(
                            name,
                            { name = it.take(80) },
                            label = {
                                Text(
                                    tr(R.string.playlist_name),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyMedium,
                            singleLine = true,
                            enabled = !saving,
                            modifier =
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp)
                                    .liquidGlass(24.dp, sourceSelection = GlassEnvironmentSources),
                            colors = glassFieldColors(),
                        )
                    }
                    Box(Modifier.width(fieldWidth).align(Alignment.CenterVertically)) {
                        MusicSearch(
                            query,
                            { query = it },
                            tr(R.string.title_or_artist),
                            Modifier.fillMaxWidth(),
                        )
                    }
                    OutlinedTextField(
                            value = description,
                            onValueChange = { description = it.take(512) },
                            label = { Text(tr(R.string.playlist_description)) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            minLines = 2,
                            maxLines = 3,
                            enabled = !saving,
                        )
                    OutlinedTextField(
                        value = coverUrl,
                        onValueChange = { coverUrl = it.take(400_000) },
                        label = { Text(tr(R.string.playlist_cover_optional)) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        singleLine = true,
                        enabled = !saving,
                    )
                    Row(
                        Modifier.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                onPickCover { bytes ->
                                    if (bytes != null) {
                                        coverBusy = true
                                        coverError = ""
                                        scope.launch {
                                            val prepared =
                                                runCatching { app.prepareCover(bytes) }.getOrNull()
                                            if (prepared != null) {
                                                coverUrl = prepared
                                            } else {
                                                coverError = tr(R.string.album_cover_failed)
                                            }
                                            coverBusy = false
                                        }
                                    }
                                }
                            },
                            enabled = !saving && !coverBusy,
                        ) {
                            Text(
                                tr(
                                    if (coverBusy) R.string.album_cover_preparing
                                    else R.string.album_cover_pick
                                )
                            )
                        }
                        if (coverUrl.isNotBlank()) {
                            TextButton(
                                onClick = { coverUrl = "" },
                                enabled = !saving,
                            ) { Text(tr(R.string.album_cover_remove)) }
                        }
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                coverBusy = true
                                coverError = ""
                                coverSuggestions =
                                    runCatching {
                                            app.suggestAlbumCovers(
                                                name,
                                                "",
                                            )
                                        }
                                        .getOrElse {
                                            coverError =
                                                it.message ?: tr(R.string.album_cover_search_failed)
                                            emptyList()
                                        }
                                coverBusy = false
                            }
                        },
                        enabled = name.isNotBlank() && !saving && !coverBusy,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    ) {
                        Text(
                            tr(
                                if (coverBusy) R.string.album_searching_covers
                                else R.string.album_search_covers
                            )
                        )
                    }
                    PlaylistMixToggle(
                        mixEnabled = mixEnabled,
                        enabled = !saving,
                        onCheckedChange = { mixEnabled = it },
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    if (coverError.isNotBlank()) {
                        Text(
                            coverError,
                            Modifier.padding(horizontal = 16.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (coverSuggestions.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(coverSuggestions) { url ->
                                AsyncImage(
                                    model = url,
                                    contentDescription = tr(R.string.album_use_cover),
                                    modifier =
                                        Modifier.size(84.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { coverUrl = url },
                                    contentScale = ContentScale.Crop,
                                )
                            }
                        }
                    }
                }
            }
        else
            Text(
                playlist?.name ?: tr(R.string.playlist_deleted),
                Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        if (addingTo != null) MusicSearch(query, { query = it }, tr(R.string.title_or_artist))
        Row(
            Modifier.padding(horizontal = 8.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                tr(R.string.selected_count, selected.size),
                Modifier.weight(1f).padding(start = 8.dp),
            )
            TextButton(
                enabled = !saving && tracks.isNotEmpty(),
                onClick = {
                    val ids = tracks.map { it.id }.toSet()
                    selected =
                        ArrayList(
                            if (ids.all { it in chosen }) selected.filter { it !in ids }
                            else (selected + ids).distinct()
                        )
                },
            ) {
                Text(
                    if (tracks.isNotEmpty() && tracks.all { it.id in chosen })
                        tr(R.string.deselect_visible)
                    else tr(R.string.select_all)
                )
            }
        }
        LazyColumn(
            Modifier.weight(1f).glassContent(),
            state = rememberLazyListState(cacheWindow = MusicListCacheWindow),
        ) {
            if (tracks.isEmpty())
                item {
                    Text(
                        if (query.isBlank()) tr(R.string.playlist_all_added)
                        else tr(R.string.no_results),
                        Modifier.padding(24.dp),
                    )
                }
            items(tracks, key = { it.id }, contentType = { "track" }) { track ->
                TrackRow(
                    track,
                    selected = track.id in chosen,
                    onClick = {
                        if (!saving)
                            selected =
                                ArrayList(
                                    if (track.id in chosen) selected - track.id
                                    else selected + track.id
                                )
                    },
                )
            }
        }
        GlassButton(
            tint = spectrumAccent(2),
            enabled =
                !saving &&
                    (if (addingTo == null) name.isNotBlank()
                    else playlist != null && selected.isNotEmpty()),
            onClick = {
                saving = true
                keyboard?.hide()
                val title = name
                val ids = selected.toList()
                app.action {
                    try {
                        val id =
                            if (addingTo == null)
                                app.library.createPlaylist(
                                    title,
                                    ids,
                                    description,
                                    coverUrl,
                                    mixEnabled,
                                )
                            else {
                                app.library.addToPlaylist(addingTo, ids)
                                addingTo
                            }
                        onSaved(id)
                    } finally {
                        saving = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 48.dp),
        ) {
            if (saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else
                Text(
                    if (addingTo == null)
                        if (selected.isEmpty()) tr(R.string.create_playlist)
                        else tr(R.string.create_tracks, trackCount(selected.size))
                    else tr(R.string.add_tracks_count, trackCount(selected.size))
                )
        }
    }
    if (discard)
        GlassDialog(
            onDismissRequest = { discard = false },
            title = { Text(tr(R.string.discard_title)) },
            text = { Text(tr(R.string.discard_help)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        discard = false
                        onClose()
                    }
                ) {
                    Text(tr(R.string.leave))
                }
            },
            dismissButton = {
                TextButton(onClick = { discard = false }) { Text(tr(R.string.continue_action)) }
            },
        )
}

@Composable
fun AddToPlaylistSheet(
    app: SpotygramApp,
    library: LibraryState,
    ids: List<String>,
    onDone: () -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var mixEnabled by rememberSaveable { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf<Long?>(null) }
    var saving by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    Column(
        Modifier.fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Text(tr(R.string.add_to_playlist), style = MaterialTheme.typography.headlineSmall)
        Text(
            tr(R.string.selected_count, ids.size),
            Modifier.padding(top = 4.dp, bottom = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
            items(library.playlists, key = { it.id }) { playlist ->
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !saving) {
                            target = playlist.id
                            creating = false
                            keyboard?.hide()
                        }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlaylistCover(playlist, library)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            trackCount(playlist.tracks.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    RadioButton(
                        selected = !creating && target == playlist.id,
                        onClick = {
                            if (!saving) {
                                target = playlist.id
                                creating = false
                                keyboard?.hide()
                            }
                        },
                    )
                }
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        TextButton(
            enabled = !saving,
            onClick = {
                creating = true
                target = null
            },
        ) {
            Icon(Icons.Rounded.Add, null)
            Spacer(Modifier.width(8.dp))
            Text(tr(R.string.new_playlist))
        }
        if (creating) {
            OutlinedTextField(
                name,
                { name = it.take(80) },
                label = { Text(tr(R.string.playlist_name)) },
                singleLine = true,
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            )
            PlaylistMixToggle(
                mixEnabled = mixEnabled,
                enabled = !saving,
                onCheckedChange = { mixEnabled = it },
            )
        }
        GlassButton(
            tint = spectrumAccent(2),
            enabled =
                !saving &&
                    ids.isNotEmpty() &&
                    (if (creating) name.isNotBlank()
                    else library.playlists.any { it.id == target }),
            onClick = {
                saving = true
                keyboard?.hide()
                val title = name
                val create = creating
                val id = target
                app.action {
                    try {
                        if (create)
                            app.library.createPlaylist(title, ids, mixEnabled = mixEnabled)
                        else if (id != null) app.library.addToPlaylist(id, ids)
                        onDone()
                    } finally {
                        saving = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).heightIn(min = 48.dp),
        ) {
            Text(
                if (saving) tr(R.string.saving)
                else if (creating) tr(R.string.create_and_add)
                else tr(R.string.add_tracks_count, trackCount(ids.size))
            )
        }
    }
}

@Composable
fun PlaylistOrderSheet(
    app: SpotygramApp,
    library: LibraryState,
    playlistId: Long,
    onDone: () -> Unit,
) {
    val playlist = library.playlists.firstOrNull { it.id == playlistId }
    var order by
        remember(playlistId) {
            mutableStateOf(playlist?.tracks.orEmpty().filter { it in library.byId })
        }
    var dragged by remember { mutableStateOf<String?>(null) }
    var beforeDrag by remember { mutableStateOf(emptyList<String>()) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    var saving by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val edge = with(LocalDensity.current) { 48.dp.toPx() }
    fun save() {
        val ids = order.toList()
        saving = true
        app.action {
            try {
                app.library.reorderPlaylist(playlistId, ids)
            } finally {
                saving = false
            }
        }
    }
    fun move(from: Int, to: Int) {
        if (from !in order.indices || to !in order.indices || from == to) return
        order = order.toMutableList().apply { add(to, removeAt(from)) }
    }
    fun moveToFinger() {
        val id = dragged ?: return
        val target =
            scroll.layoutInfo.visibleItemsInfo.firstOrNull {
                fingerY >= it.offset && fingerY < it.offset + it.size
            } ?: return
        move(order.indexOf(id), order.indexOf(target.key as String))
    }
    LaunchedEffect(dragged) {
        while (dragged != null) {
            val layout = scroll.layoutInfo
            val delta =
                when {
                    fingerY < layout.viewportStartOffset + edge -> -edge / 5
                    fingerY > layout.viewportEndOffset - edge -> edge / 5
                    else -> 0f
                }
            if (delta != 0f) {
                scroll.scrollBy(delta)
                moveToFinger()
            }
            delay(16)
        }
    }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
        Text(tr(R.string.track_order), style = MaterialTheme.typography.headlineSmall)
        Text(
            tr(R.string.reorder_help),
            Modifier.padding(vertical = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyColumn(
            state = scroll,
            modifier = Modifier.weight(1f, fill = false).heightIn(max = 440.dp),
        ) {
            items(order, key = { it }) { id ->
                library.byId[id]?.let { track ->
                    val index = order.indexOf(id)
                    Row(
                        Modifier.fillMaxWidth()
                            .zIndex(if (dragged == id) 1f else 0f)
                            .graphicsLayer {
                                translationY =
                                    if (dragged == id)
                                        scroll.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.key == id }
                                            ?.let { fingerY - it.offset - it.size / 2 } ?: 0f
                                    else 0f
                            }
                            .background(
                                if (dragged == id) MaterialTheme.colorScheme.surfaceVariant
                                else MaterialTheme.colorScheme.surface
                            )
                            .heightIn(min = 64.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Artwork(track, 36.dp)
                        Text(
                            track.title,
                            Modifier.weight(1f).padding(start = 8.dp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        IconButton(
                            enabled = !saving && dragged == null && index > 0,
                            onClick = {
                                move(index, index - 1)
                                save()
                            },
                        ) {
                            Icon(Icons.Rounded.ArrowUpward, tr(R.string.move_track_up, track.title))
                        }
                        IconButton(
                            enabled = !saving && dragged == null && index < order.lastIndex,
                            onClick = {
                                move(index, index + 1)
                                save()
                            },
                        ) {
                            Icon(
                                Icons.Rounded.ArrowDownward,
                                tr(R.string.move_track_down, track.title),
                            )
                        }
                        Box(
                            Modifier.size(48.dp)
                                .semantics {
                                    contentDescription = tr(R.string.drag_track, track.title)
                                }
                                .pointerInput(id, saving) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            if (!saving) {
                                                beforeDrag = order
                                                dragged = id
                                                scroll.layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == id }
                                                    ?.let { fingerY = it.offset + it.size / 2f }
                                                haptic.performHapticFeedback(
                                                    HapticFeedbackType.LongPress
                                                )
                                            }
                                        },
                                        onDrag = { change, amount ->
                                            if (dragged == id) {
                                                change.consume()
                                                fingerY += amount.y
                                                moveToFinger()
                                            }
                                        },
                                        onDragEnd = {
                                            if (dragged == id) {
                                                dragged = null
                                                if (order != beforeDrag) save()
                                            }
                                        },
                                        onDragCancel = {
                                            if (dragged == id) {
                                                order = beforeDrag
                                                dragged = null
                                            }
                                        },
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.DragHandle, null)
                        }
                    }
                }
            }
        }
        TextButton(
            onClick = onDone,
            enabled = !saving && dragged == null,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        ) {
            Text(if (saving) tr(R.string.saving) else tr(R.string.done))
        }
    }
}

@Composable
fun PlaylistCatalogOrderSheet(
    app: SpotygramApp,
    library: LibraryState,
    onDone: () -> Unit,
) {
    var order by remember { mutableStateOf(library.playlists.map { it.id }) }
    var dragged by remember { mutableStateOf<Long?>(null) }
    var beforeDrag by remember { mutableStateOf(emptyList<Long>()) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    var saving by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val edge = with(LocalDensity.current) { 48.dp.toPx() }
    fun save() {
        val ids = order.toList()
        saving = true
        app.action {
            try {
                app.library.reorderPlaylists(ids)
            } finally {
                saving = false
            }
        }
    }
    fun move(from: Int, to: Int) {
        if (from !in order.indices || to !in order.indices || from == to) return
        order = order.toMutableList().apply { add(to, removeAt(from)) }
    }
    fun moveToFinger() {
        val id = dragged ?: return
        val target =
            scroll.layoutInfo.visibleItemsInfo.firstOrNull {
                fingerY >= it.offset && fingerY < it.offset + it.size
            } ?: return
        move(order.indexOf(id), order.indexOf(target.key as Long))
    }
    LaunchedEffect(dragged) {
        while (dragged != null) {
            val layout = scroll.layoutInfo
            val delta =
                when {
                    fingerY < layout.viewportStartOffset + edge -> -edge / 5
                    fingerY > layout.viewportEndOffset - edge -> edge / 5
                    else -> 0f
                }
            if (delta != 0f) {
                scroll.scrollBy(delta)
                moveToFinger()
            }
            delay(16)
        }
    }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp)) {
        Text(tr(R.string.playlist_order), style = MaterialTheme.typography.headlineSmall)
        Text(
            tr(R.string.reorder_playlists_help),
            Modifier.padding(vertical = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyColumn(
            state = scroll,
            modifier = Modifier.weight(1f, fill = false).heightIn(max = 440.dp),
        ) {
            items(order, key = { it }) { id ->
                library.playlists.firstOrNull { it.id == id }?.let { playlist ->
                    val index = order.indexOf(id)
                    Row(
                        Modifier.fillMaxWidth()
                            .zIndex(if (dragged == id) 1f else 0f)
                            .graphicsLayer {
                                translationY =
                                    if (dragged == id)
                                        scroll.layoutInfo.visibleItemsInfo
                                            .firstOrNull { it.key == id }
                                            ?.let { fingerY - it.offset - it.size / 2 } ?: 0f
                                    else 0f
                            }
                            .background(
                                if (dragged == id) MaterialTheme.colorScheme.surfaceVariant
                                else MaterialTheme.colorScheme.surface
                            )
                            .heightIn(min = 64.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(
                                playlist.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                trackCount(playlist.tracks.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            enabled = !saving && dragged == null && index > 0,
                            onClick = {
                                move(index, index - 1)
                                save()
                            },
                        ) {
                            Icon(
                                Icons.Rounded.ArrowUpward,
                                tr(R.string.move_playlist_up, playlist.name),
                            )
                        }
                        IconButton(
                            enabled = !saving && dragged == null && index < order.lastIndex,
                            onClick = {
                                move(index, index + 1)
                                save()
                            },
                        ) {
                            Icon(
                                Icons.Rounded.ArrowDownward,
                                tr(R.string.move_playlist_down, playlist.name),
                            )
                        }
                        Box(
                            Modifier.size(48.dp)
                                .semantics {
                                    contentDescription = tr(R.string.drag_playlist, playlist.name)
                                }
                                .pointerInput(id, saving) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            if (!saving) {
                                                beforeDrag = order
                                                dragged = id
                                                scroll.layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == id }
                                                    ?.let { fingerY = it.offset + it.size / 2f }
                                                haptic.performHapticFeedback(
                                                    HapticFeedbackType.LongPress
                                                )
                                            }
                                        },
                                        onDrag = { change, amount ->
                                            if (dragged == id) {
                                                change.consume()
                                                fingerY += amount.y
                                                moveToFinger()
                                            }
                                        },
                                        onDragEnd = {
                                            if (dragged == id) {
                                                dragged = null
                                                if (order != beforeDrag) save()
                                            }
                                        },
                                        onDragCancel = {
                                            if (dragged == id) {
                                                order = beforeDrag
                                                dragged = null
                                            }
                                        },
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Rounded.DragHandle, null)
                        }
                    }
                }
            }
        }
        TextButton(
            onClick = onDone,
            enabled = !saving && dragged == null,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        ) {
            Text(if (saving) tr(R.string.saving) else tr(R.string.done))
        }
    }
}
