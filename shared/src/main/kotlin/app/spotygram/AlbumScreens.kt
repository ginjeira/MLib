package app.spotygram

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.compose.SubcomposeAsyncImage
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.launch

@Composable
fun AlbumsScreen(
    library: LibraryState,
    onOpen: (String) -> Unit,
    onPlay: (Track, List<Track>) -> Unit,
    onDelete: (String) -> Unit,
    onCreate: (String, String, List<String>) -> Unit,
    onDeduplicate: () -> Unit,
    onAutoDetect: () -> Unit,
    onDownload: (Album) -> Unit,
    onDownloadToDevice: (List<String>) -> Unit,
    download: DownloadState,
    onRemoveTrack: (String, String) -> Unit,
    onReorder: (String, List<String>) -> Unit,
    onUpdate: (String, String, String, String, String, String) -> Unit,
    onSuggestCovers: suspend (String, String) -> List<String>,
    onRepairUnavailable: suspend (Album) -> Unit,
    onEnrich: suspend (Album) -> AlbumEnrichment?,
    onKnowledge: suspend (Album) -> KnowledgeInfo?,
    onTracklist: suspend (Album) -> List<String>,
    onPickCover: ((ByteArray?) -> Unit) -> Unit,
    onPrepareCover: suspend (ByteArray) -> String?,
) {
    var query by remember { mutableStateOf("") }
    val prefs = LocalApp.current.prefs
    val defaultSort = SortSpec(SortField.ARTIST, SortDirection.ASC)
    var sortEncoded by rememberSaveable {
        mutableStateOf(SortPrefs.read(prefs, "albums", defaultSort).encode())
    }
    val sortSpec = remember(sortEncoded) { SortSpec.decode(sortEncoded) ?: defaultSort }
    val sortOptions = remember {
        listOf(
            SortOption(SortField.TITLE, R.string.title),
            SortOption(SortField.ARTIST, R.string.artist),
            SortOption(SortField.YEAR, R.string.year),
            SortOption(SortField.DATE_ADDED, R.string.sort_date_added, SortDirection.DESC),
            SortOption(SortField.TRACK_COUNT, R.string.sort_track_count),
            SortOption(SortField.GENRE, R.string.genre),
        )
    }
    fun applySort(next: SortSpec) {
        sortEncoded = next.encode()
        SortPrefs.write(prefs, "albums", next)
    }
    var selected by remember { mutableStateOf<Album?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDeduplicate by remember { mutableStateOf(false) }
    var confirmComplete by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }
    var newArtist by remember { mutableStateOf("") }
    var selectedTracks by remember { mutableStateOf(setOf<String>()) }
    var editing by remember { mutableStateOf(false) }
    var enriching by remember { mutableStateOf(false) }
    var enrichError by remember { mutableStateOf("") }
    var knowledgeOpen by remember { mutableStateOf(false) }
    var knowledgeBusy by remember { mutableStateOf(false) }
    var knowledgeInfo by remember { mutableStateOf<KnowledgeInfo?>(null) }
    var knowledgeError by remember { mutableStateOf("") }
    var tracklist by remember { mutableStateOf<List<String>?>(null) }
    var tracklistBusy by remember { mutableStateOf(false) }
    var expectedTracks by remember { mutableStateOf<List<String>>(emptyList()) }
    var expectedBusy by remember { mutableStateOf(false) }
    var editTitle by remember { mutableStateOf("") }
    var editArtist by remember { mutableStateOf("") }
    var editYear by remember { mutableStateOf("") }
    var editCover by remember { mutableStateOf("") }
    var editGenre by remember { mutableStateOf("") }
    var coverSuggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var coverSearchBusy by remember { mutableStateOf(false) }
    var coverSearchError by remember { mutableStateOf("") }
    var coverBusy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val current = selected?.let { album -> library.albums.firstOrNull { it.id == album.id } }
    LaunchedEffect(current?.id, library.albums) {
        if (selected != null && current == null) selected = null
    }
    if (current != null) {
        val tracks = current.tracks.mapNotNull { library.byId[it] }
        LaunchedEffect(current.id, current.tracks.size) {
            onRepairUnavailable(current)
        }
        LaunchedEffect(current.id) {
            expectedTracks = emptyList()
            expectedBusy = true
            expectedTracks = runCatching { onTracklist(current) }.getOrDefault(emptyList())
            expectedBusy = false
        }
        LaunchedEffect(confirmComplete, current.id) {
            if (!confirmComplete) return@LaunchedEffect
            tracklist = null
            tracklistBusy = true
            tracklist = runCatching { onTracklist(current) }.getOrDefault(emptyList())
            tracklistBusy = false
        }
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { selected = null }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = tr(R.string.back))
                    }
                    AlbumArtwork(current, tracks.firstOrNull { it.art.isNotBlank() }, 56.dp)
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(current.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(current.artist, current.year, current.genre).filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                val missingOnPage =
                    remember(expectedTracks, current.tracks, library.tracks) {
                        AlbumCompletion.missing(expectedTracks, tracks.map { it.title })
                    }
                if (expectedTracks.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        LinearProgressIndicator(
                            progress = {
                                (expectedTracks.size - missingOnPage.size).toFloat() /
                                    expectedTracks.size
                            },
                            modifier =
                                Modifier.fillMaxWidth().height(4.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                        )
                        Text(
                            tr(
                                R.string.album_completion_status,
                                expectedTracks.size - missingOnPage.size,
                                expectedTracks.size,
                                missingOnPage.size,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (expectedBusy) {
                    Text(
                        tr(R.string.album_tracklist_loading),
                        Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OfflineDownloadButton(
                        downloaded = tracks.isNotEmpty() && tracks.size == current.tracks.size && tracks.all { it.offlineCopyValid },
                        downloading = download.trackId in tracks.map { it.id },
                        enabled = tracks.any { it.available && !it.offlineCopyValid },
                        contentDescription = tr(R.string.album_download_offline),
                        onClick = { onDownloadToDevice(tracks.map { it.id }) },
                    )
                    TextButton(onClick = { confirmComplete = true }) { Text(tr(R.string.album_find_tracks)) }
                    TextButton(onClick = {
                        editTitle = current.title; editArtist = current.artist; editYear = current.year
                        editCover = current.coverUrl; editGenre = current.genre; coverSuggestions = emptyList(); coverSearchError = ""; editing = true
                    }) { Text(tr(R.string.edit)) }
                    IconButton(onClick = {
                        knowledgeInfo = null
                        knowledgeError = ""
                        knowledgeBusy = true
                        knowledgeOpen = true
                        val album = current
                        scope.launch {
                            knowledgeInfo = runCatching { onKnowledge(album) }
                                .getOrElse {
                                    knowledgeError = it.message ?: tr(R.string.album_knowledge_failed)
                                    null
                                }
                            knowledgeBusy = false
                        }
                    }) {
                        Icon(Icons.Rounded.Info, contentDescription = tr(R.string.album_knowledge))
                    }
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(Icons.Rounded.Delete, contentDescription = tr(R.string.album_delete))
                    }
                }
            }
            Text(tr(R.string.album_tracks, tracks.size), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp)) {
                items(tracks, key = { it.id }) { track ->
                    val index = tracks.indexOfFirst { it.id == track.id }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = {
                            if (index > 0) onReorder(current.id, tracks.map { it.id }.toMutableList().apply { add(index - 1, removeAt(index)) })
                        }, enabled = index > 0) {
                            Icon(Icons.Rounded.ArrowUpward, contentDescription = tr(R.string.move_up))
                        }
                        IconButton(onClick = {
                            if (index < tracks.lastIndex) onReorder(current.id, tracks.map { it.id }.toMutableList().apply { add(index + 1, removeAt(index)) })
                        }, enabled = index < tracks.lastIndex) {
                            Icon(Icons.Rounded.ArrowDownward, contentDescription = tr(R.string.move_down))
                        }
                        Column(Modifier.weight(1f).clickable { onPlay(track, tracks) }.padding(vertical = 8.dp)) {
                            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(seconds(track.duration.toLong()), style = MaterialTheme.typography.labelSmall)
                        IconButton(onClick = { onRemoveTrack(current.id, track.id) }) {
                            Icon(Icons.Rounded.RemoveCircleOutline, contentDescription = tr(R.string.album_remove_track))
                        }
                    }
                }
            }
        }
        if (editing) {
            AlertDialog(
                onDismissRequest = { editing = false },
                title = { Text(tr(R.string.album_edit_title)) },
                text = {
                    Column {
                        OutlinedTextField(value = editTitle, onValueChange = { editTitle = it }, label = { Text(tr(R.string.title)) }, singleLine = true)
                        OutlinedTextField(value = editArtist, onValueChange = { editArtist = it }, label = { Text(tr(R.string.artist)) }, singleLine = true)
                        OutlinedTextField(value = editYear, onValueChange = { editYear = it }, label = { Text(tr(R.string.year)) }, singleLine = true)
                        OutlinedTextField(value = editGenre, onValueChange = { editGenre = it }, label = { Text(tr(R.string.genre)) }, singleLine = true)
                        OutlinedTextField(value = editCover, onValueChange = { editCover = it }, label = { Text(tr(R.string.cover_url)) }, singleLine = true)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                enabled = !coverBusy,
                                onClick = {
                                    onPickCover { bytes ->
                                        if (bytes != null) {
                                            coverBusy = true
                                            scope.launch {
                                                val uri =
                                                    runCatching { onPrepareCover(bytes) }.getOrNull()
                                                if (uri != null) {
                                                    editCover = uri
                                                    coverSearchError = ""
                                                } else {
                                                    coverSearchError =
                                                        tr(R.string.album_cover_failed)
                                                }
                                                coverBusy = false
                                            }
                                        }
                                    }
                                },
                            ) {
                                Text(
                                    tr(
                                        if (coverBusy) R.string.album_cover_preparing
                                        else R.string.album_cover_pick
                                    )
                                )
                            }
                            if (editCover.isNotBlank()) {
                                TextButton(
                                    enabled = !coverBusy,
                                    onClick = { editCover = "" },
                                ) { Text(tr(R.string.album_cover_remove)) }
                            }
                        }
                        if (editCover.isNotBlank()) {
                            AsyncImage(
                                model = editCover,
                                contentDescription = null,
                                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                enabled = !enriching,
                                onClick = {
                                    scope.launch {
                                        enriching = true
                                        enrichError = ""
                                        val enriched =
                                            runCatching { onEnrich(current) }
                                                .getOrElse {
                                                    enrichError =
                                                        it.message ?: tr(R.string.album_enrich_failed)
                                                    null
                                                }
                                        if (enriched != null) {
                                            editTitle = editTitle.ifBlank { enriched.title }
                                            editArtist = editArtist.ifBlank { enriched.artist }
                                            editYear = editYear.ifBlank { enriched.year }
                                            editGenre = editGenre.ifBlank { enriched.genre }
                                            editCover = editCover.ifBlank { enriched.coverUrl }
                                        }
                                        enriching = false
                                    }
                                },
                            ) {
                                Text(
                                    tr(
                                        if (enriching) R.string.album_enriching
                                        else R.string.album_enrich
                                    )
                                )
                            }
                        }
                        if (enrichError.isNotBlank()) {
                            Text(
                                enrichError,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = !coverSearchBusy && editTitle.isNotBlank(), onClick = {
                                scope.launch {
                                    coverSearchBusy = true
                                    coverSearchError = ""
                                    coverSuggestions = runCatching { onSuggestCovers(editTitle, editArtist) }
                                        .getOrElse { coverSearchError = it.message ?: tr(R.string.album_cover_search_failed); emptyList() }
                                    coverSearchBusy = false
                                    if (coverSuggestions.isEmpty() && coverSearchError.isBlank()) coverSearchError = tr(R.string.album_no_covers)
                                }
                            }) { Text(tr(if (coverSearchBusy) R.string.album_searching_covers else R.string.album_search_covers)) }
                            if (coverSuggestions.isNotEmpty()) Text(tr(R.string.album_cover_suggestions, coverSuggestions.size), style = MaterialTheme.typography.labelSmall)
                        }
                        if (coverSearchError.isNotBlank()) Text(coverSearchError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        coverSuggestions.take(8).forEach { cover ->
                            Row(
                                Modifier.fillMaxWidth().clickable { editCover = cover }.padding(vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AsyncImage(model = cover, contentDescription = null, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                                Text(tr(R.string.album_use_cover), Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = editTitle.isNotBlank() && editArtist.isNotBlank(), onClick = {
                        onUpdate(current.id,editTitle.trim(),editArtist.trim(),editYear.trim(),editCover.trim(),editGenre.trim())
                        editing = false
                    }) { Text(tr(R.string.save)) }
                },
                dismissButton = { TextButton(onClick = { editing = false }) { Text(tr(R.string.cancel)) } },
            )
        }
        if (confirmComplete) {
                AlertDialog(
                    onDismissRequest = { confirmComplete = false },
                    title = { Text(tr(R.string.album_complete_title)) },
                    text = {
                        val existing =
                            current?.tracks.orEmpty().mapNotNull { library.byId[it] }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                tr(
                                    R.string.album_complete_help,
                                    current?.title.orEmpty(),
                                    existing.size,
                                )
                            )
                            Column(
                                Modifier.heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (existing.isNotEmpty()) {
                                    Text(
                                        tr(R.string.album_complete_existing, existing.size),
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                    existing.take(30).forEach { track ->
                                        Text(
                                            "• ${track.title}",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (existing.size > 30) {
                                        Text(
                                            tr(R.string.album_complete_more, existing.size - 30),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                val expected = tracklist
                                when {
                                    tracklistBusy ->
                                        Text(
                                            tr(R.string.album_tracklist_loading),
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    expected == null -> Unit
                                    expected.isEmpty() ->
                                        Text(
                                            tr(R.string.album_complete_unknown),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    else -> {
                                        val missing =
                                            AlbumCompletion.missing(expected, existing.map { it.title })
                                        Text(
                                            tr(R.string.album_complete_missing, missing.size),
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                        if (missing.isEmpty()) {
                                            Text(
                                                tr(R.string.album_complete_missing_none),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        } else {
                                            missing.take(30).forEach { title ->
                                                Text(
                                                    "• $title",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            if (missing.size > 30) {
                                                Text(
                                                    tr(
                                                        R.string.album_complete_more,
                                                        missing.size - 30,
                                                    ),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmComplete = false
                            val album = current
                            selected = null
                            onDownload(album)
                        }) { Text(tr(R.string.album_complete_action)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmComplete = false }) {
                            Text(tr(R.string.cancel))
                        }
                    },
                )
            }
        if (knowledgeOpen) {
            AlertDialog(
                onDismissRequest = { knowledgeOpen = false },
                title = { Text(tr(R.string.album_knowledge_title)) },
                text = {
                    Column(
                        Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (knowledgeBusy) Text(tr(R.string.album_knowledge_loading))
                        knowledgeError.takeIf { it.isNotBlank() }?.let {
                            Text(it, color = MaterialTheme.colorScheme.error)
                        }
                        val info = knowledgeInfo
                        if (info != null) {
                            if (info.releaseDate.isNotBlank() || info.kind.isNotBlank()) {
                                Text(
                                    listOf(info.releaseDate, info.kind).filter(String::isNotBlank)
                                        .joinToString(" · "),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                            if (info.genres.isNotBlank()) {
                                Text(info.genres, style = MaterialTheme.typography.bodySmall)
                            }
                            if (info.summary.isNotBlank()) {
                                Text(info.summary, style = MaterialTheme.typography.bodyMedium)
                            }
                            Text(
                                tr(R.string.album_knowledge_source, info.sourceNames),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (info.fetchedAt > 0) {
                                val collected =
                                    java.time.Instant.ofEpochMilli(info.fetchedAt)
                                        .atZone(java.time.ZoneId.systemDefault())
                                        .toLocalDate()
                                        .toString()
                                Text(
                                    tr(R.string.album_knowledge_updated, collected),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    val url = knowledgeInfo?.sourceUrl.orEmpty()
                    if (url.isNotBlank()) {
                        TextButton(onClick = { uriHandler.openUri(url) }) {
                            Text(tr(R.string.album_knowledge_open_source))
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { knowledgeOpen = false }) { Text(tr(R.string.close)) }
                },
            )
        }
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text(tr(R.string.album_delete)) },
                text = { Text(current.title) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete = false
                        onDelete(current.id)
                        selected = null
                    }) { Text(tr(R.string.delete)) }
                },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(tr(R.string.cancel)) } },
            )
        }
    } else {
        val albums = remember(library.visibleAlbums, library.albumCounts, query, sortSpec) {
            val filtered = library.visibleAlbums.filter {
                query.isBlank() || it.title.contains(query, true) || it.artist.contains(query, true)
            }
            LibrarySort.albums(filtered, sortSpec, library.albumCounts)
        }
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr(R.string.albums), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    LibrarySortButton(sortSpec, defaultSort, sortOptions, ::applySort)
                    Text(albums.size.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onAutoDetect, modifier = Modifier.weight(1f)) {
                        Text(tr(R.string.album_detect), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { confirmDeduplicate = true }, modifier = Modifier.weight(1f)) {
                        Text(tr(R.string.album_deduplicate), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { creating = true }, modifier = Modifier.weight(1f)) {
                        Text(tr(R.string.album_new), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (confirmDeduplicate) {
                AlertDialog(
                    onDismissRequest = { confirmDeduplicate = false },
                    title = { Text(tr(R.string.album_deduplicate_title)) },
                    text = { Text(tr(R.string.album_deduplicate_help)) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmDeduplicate = false
                            onDeduplicate()
                        }) { Text(tr(R.string.album_deduplicate_action)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmDeduplicate = false }) {
                            Text(tr(R.string.cancel))
                        }
                    },
                )
            }
            if (library.visibleAlbums.isNotEmpty()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    singleLine = true,
                    label = { Text(tr(R.string.acquisition_query)) },
                )
            }
            if (creating) {
                AlertDialog(
                    onDismissRequest = { creating = false },
                    title = { Text(tr(R.string.album_create)) },
                    text = {
                        Column(Modifier.heightIn(max = 520.dp)) {
                            OutlinedTextField(value = newTitle, onValueChange = { newTitle = it }, label = { Text(tr(R.string.title)) }, singleLine = true)
                            OutlinedTextField(value = newArtist, onValueChange = { newArtist = it }, label = { Text(tr(R.string.artist)) }, singleLine = true)
                            Text(tr(R.string.album_select_tracks), Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
                            LazyColumn(Modifier.weight(1f)) {
                                items(library.tracks.filter { it.inLibrary }, key = { it.id }) { track ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = track.id in selectedTracks, onCheckedChange = { checked ->
                                            selectedTracks = if (checked) selectedTracks + track.id else selectedTracks - track.id
                                        })
                                        Column(Modifier.weight(1f)) {
                                            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(track.artist, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(enabled = newTitle.isNotBlank() && newArtist.isNotBlank() && selectedTracks.isNotEmpty(), onClick = {
                            onCreate(newTitle.trim(), newArtist.trim(), library.tracks.map { it.id }.filter { it in selectedTracks })
                            creating = false
                            newTitle = ""; newArtist = ""; selectedTracks = emptySet()
                        }) { Text(tr(R.string.create)) }
                    },
                    dismissButton = { TextButton(onClick = { creating = false }) { Text(tr(R.string.cancel)) } },
                )
            }
            if (albums.isEmpty()) {
                Text(
                    if (query.isBlank()) tr(R.string.albums_empty) else tr(R.string.no_results),
                    Modifier.padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp)) {
                    items(albums, key = { it.id }) { album ->
                        Row(
                            Modifier.fillMaxWidth().clickable { selected = album; onOpen(album.id) }.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val albumTracks = album.tracks.mapNotNull { library.byId[it] }
                            AlbumArtwork(album, albumTracks.firstOrNull { it.art.isNotBlank() }, 52.dp)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(album.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                                Text(album.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(tr(R.string.album_tracks, library.albumCounts[album.id] ?: album.tracks.size), style = MaterialTheme.typography.labelSmall)
                            }
                            OfflineDownloadButton(
                                downloaded = albumTracks.isNotEmpty() && albumTracks.size == album.tracks.size && albumTracks.all { it.offlineCopyValid },
                                downloading = download.trackId in album.tracks,
                                enabled = albumTracks.any { it.available && !it.offlineCopyValid },
                                contentDescription = tr(R.string.album_download_offline),
                                onClick = { onDownloadToDevice(album.tracks) },
                            )
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun AlbumArtwork(album: Album, fallback: Track?, size: androidx.compose.ui.unit.Dp) {
    val cover = album.coverUrl
    val model: Any? =
        when {
            cover.startsWith("https://") ||
                cover.startsWith("http://") ||
                cover.startsWith("data:image/") -> cover
            cover.isNotBlank() && File(cover).isFile -> File(cover)
            else -> null
        }
    if (model != null) {
        SubcomposeAsyncImage(
            model = model,
            contentDescription = album.title,
            modifier = Modifier.size(size).clip(RoundedCornerShape(size * 0.23f)),
            contentScale = ContentScale.Crop,
            loading = { Artwork(fallback, size) },
            error = { Artwork(fallback, size) },
        )
    } else {
        Artwork(fallback, size)
    }
}


