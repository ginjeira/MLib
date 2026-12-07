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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val BrowsePathSaver =
    listSaver<FacetPath, String>(
        save = { path -> path.filters.map(::encodeFacet) },
        restore = { values -> FacetPath(values.mapNotNull(::decodeFacet)) },
    )

private fun encodeFacet(filter: FacetFilter): String =
    when (filter) {
        is FacetFilter.Decade -> "d:${filter.start}"
        is FacetFilter.Genre -> "g:${filter.token}"
        is FacetFilter.Artist -> "a:${filter.normalized}"
        is FacetFilter.Album -> "l:${filter.id}"
    }

private fun decodeFacet(value: String): FacetFilter? {
    val kind = value.substringBefore(':', "")
    val raw = value.substringAfter(':', "")
    return when (kind) {
        "d" -> FacetFilter.Decade(raw.toIntOrNull() ?: 0)
        "g" -> FacetFilter.Genre(raw)
        "a" -> FacetFilter.Artist(raw)
        "l" -> FacetFilter.Album(raw)
        else -> null
    }
}

/**
 * Read-only Smart Library browser: decades → genres → artists → albums → tracks, with a
 * shortcut to tracks at every level, breadcrumb truncation and metadata editing.
 */
@Composable
fun BrowseScreen(
    library: LibraryState,
    playingId: String,
    hideDuplicates: Boolean,
    onBack: () -> Unit,
    onPlay: (Track, List<Track>) -> Unit,
    onEditMetadata: (Track, Int, String) -> Unit,
) {
    var path by rememberSaveable(stateSaver = BrowsePathSaver) { mutableStateOf(FacetPath()) }
    var showTracks by rememberSaveable { mutableStateOf(false) }
    var metadataOnly by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }

    val last = path.filters.lastOrNull()
    val allPlayable = remember(library, hideDuplicates) { library.browseTracks(hideDuplicates) }
    val tracks =
        remember(library, path, hideDuplicates, metadataOnly) {
            if (metadataOnly) library.needsMetadata(hideDuplicates)
            else library.tracksFor(path, hideDuplicates)
        }
    val metadataTracks = remember(library, hideDuplicates) { library.needsMetadata(hideDuplicates) }
    val decades = remember(library, hideDuplicates) { library.decades(hideDuplicates) }
    val rootGenres = remember(library, hideDuplicates) { library.genres(FacetPath(), hideDuplicates) }
    val rootArtists = remember(library, hideDuplicates) { library.artists(FacetPath(), hideDuplicates) }
    val rootAlbums = remember(library, hideDuplicates) { library.albums(FacetPath(), hideDuplicates) }
    val levelGenres = remember(library, path, hideDuplicates) { library.genres(path, hideDuplicates) }
    val levelArtists = remember(library, path, hideDuplicates) { library.artists(path, hideDuplicates) }
    val levelAlbums = remember(library, path, hideDuplicates) { library.albums(path, hideDuplicates) }
    val totalDurationMs = remember(tracks) { tracks.sumOf { it.duration.toLong() * 1000L } }

    fun truncate(keep: Int) {
        path = FacetPath(path.filters.take(keep))
        showTracks = false
        metadataOnly = false
    }
    fun push(filter: FacetFilter) {
        path = FacetPath(path.filters + filter)
        showTracks = false
        metadataOnly = false
    }
    fun goBack() {
        when {
            showTracks -> showTracks = false
            metadataOnly -> metadataOnly = false
            path.filters.isNotEmpty() -> truncate(path.filters.size - 1)
            else -> onBack()
        }
    }
    fun playAll() {
        if (tracks.isNotEmpty()) onPlay(tracks.first(), tracks)
    }
    fun shuffle() {
        if (tracks.isEmpty()) return
        val shuffled = tracks.shuffled()
        onPlay(shuffled.first(), shuffled)
    }

    BackHandler(enabled = path.filters.isNotEmpty() || showTracks || metadataOnly) { goBack() }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = ::goBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back))
            }
            Column(Modifier.weight(1f)) {
                Text(tr(R.string.explore), style = MaterialTheme.typography.headlineSmall)
                Text(
                    "${trackCount(tracks.size)} · ${seconds(totalDurationMs / 1000)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = path.filters.isEmpty() && !metadataOnly && !showTracks,
                onClick = { truncate(0) },
                label = { Text(tr(R.string.explore)) },
            )
            path.filters.forEachIndexed { index, filter ->
                FilterChip(
                    selected = true,
                    onClick = { truncate(index + 1) },
                    label = { Text(crumbLabel(library, filter)) },
                )
            }
            if (metadataOnly) {
                FilterChip(
                    selected = true,
                    onClick = { metadataOnly = false },
                    label = { Text(tr(R.string.needs_metadata)) },
                )
            }
            if (showTracks) {
                FilterChip(
                    selected = true,
                    onClick = { showTracks = false },
                    label = { Text(tr(R.string.view_tracks)) },
                )
            }
        }
        Row(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(enabled = tracks.isNotEmpty(), onClick = ::playAll) {
                Icon(Icons.Rounded.PlayArrow, null)
                Spacer(Modifier.width(4.dp))
                Text(tr(R.string.play_all))
            }
            TextButton(enabled = tracks.isNotEmpty(), onClick = ::shuffle) {
                Icon(Icons.Rounded.Shuffle, null)
                Spacer(Modifier.width(4.dp))
                Text(tr(R.string.shuffle))
            }
            if (!metadataOnly && !showTracks && last !is FacetFilter.Album) {
                TextButton(enabled = tracks.isNotEmpty(), onClick = { showTracks = true }) {
                    Text(tr(R.string.view_tracks))
                }
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
        ) {
            when {
                allPlayable.isEmpty() ->
                    item(key = "empty-library") { BrowseEmpty(tr(R.string.no_tracks)) }
                metadataOnly ->
                    trackRows(
                        tracks = tracks,
                        library = library,
                        playingId = playingId,
                        onEdit = { editingId = it.id },
                        onPlay = { track -> onPlay(track, tracks) },
                    )
                showTracks || last is FacetFilter.Album ->
                    trackRows(
                        tracks = tracks,
                        library = library,
                        playingId = playingId,
                        onEdit = { editingId = it.id },
                        onPlay = { track -> onPlay(track, tracks) },
                    )
                last == null -> {
                    item(key = "header-decades") { SectionHeader(tr(R.string.decades)) }
                    optionRows(decades, "decade") { option ->
                        push(FacetFilter.Decade(option.value.toIntOrNull() ?: 0))
                    }
                    item(key = "header-genres") { SectionHeader(tr(R.string.genres)) }
                    optionRows(rootGenres, "genre") { option ->
                        push(FacetFilter.Genre(option.value))
                    }
                    item(key = "header-artists") { SectionHeader(tr(R.string.artists)) }
                    optionRows(rootArtists, "artist") { option ->
                        push(FacetFilter.Artist(option.value))
                    }
                    if (rootAlbums.isNotEmpty()) {
                        item(key = "header-albums") { SectionHeader(tr(R.string.albums)) }
                        optionRows(rootAlbums, "album") { option ->
                            push(FacetFilter.Album(option.value))
                        }
                    }
                    item(key = "header-metadata") { SectionHeader(tr(R.string.needs_metadata)) }
                    item(key = "metadata-option") {
                        OptionRow(
                            label = tr(R.string.needs_metadata),
                            count = metadataTracks.size,
                            durationMs = metadataTracks.sumOf { it.duration.toLong() * 1000L },
                            onClick = {
                                metadataOnly = true
                                showTracks = false
                            },
                        )
                    }
                }
                last is FacetFilter.Decade -> {
                    item(key = "all-genres") {
                        SkipRow(tr(R.string.all_genres), tracks) { showTracks = true }
                    }
                    optionRows(levelGenres, "level-genre") { option ->
                        push(FacetFilter.Genre(option.value))
                    }
                }
                last is FacetFilter.Genre -> {
                    item(key = "all-artists") {
                        SkipRow(tr(R.string.all_artists), tracks) { showTracks = true }
                    }
                    optionRows(levelArtists, "level-artist") { option ->
                        push(FacetFilter.Artist(option.value))
                    }
                }
                last is FacetFilter.Artist -> {
                    item(key = "all-albums") {
                        SkipRow(tr(R.string.all_albums), tracks) { showTracks = true }
                    }
                    optionRows(levelAlbums, "level-album") { option ->
                        push(FacetFilter.Album(option.value))
                    }
                }
            }
        }
    }

    val editing = editingId?.let(library.byId::get)
    if (editing != null) {
        MetadataDialog(
            track = editing,
            library = library,
            onDismiss = { editingId = null },
            onSave = { year, genre ->
                editingId = null
                onEditMetadata(editing, year, genre)
            },
        )
    }
}

private fun crumbLabel(library: LibraryState, filter: FacetFilter): String =
    when (filter) {
        is FacetFilter.Decade ->
            "${tr(R.string.decade)}: " +
                if (filter.start == 0) tr(R.string.unknown_year) else filter.start.toString()
        is FacetFilter.Genre ->
            "${tr(R.string.genre)}: " +
                filter.token.ifBlank { tr(R.string.unknown_genre) }
        is FacetFilter.Artist -> {
            val name =
                library.tracks
                    .firstOrNull { ArtistCatalog.normalize(it.artist) == filter.normalized }
                    ?.artist
                    ?.trim()
                    .orEmpty()
                    .ifBlank { tr(R.string.unknown_artist) }
            "${tr(R.string.artist)}: $name"
        }
        is FacetFilter.Album -> {
            val title = library.albums.firstOrNull { it.id == filter.id }?.title.orEmpty()
            "${tr(R.string.album)}: ${title.ifBlank { filter.id }}"
        }
    }

private fun optionLabel(option: FacetOption): String =
    if (option.value.isNotEmpty()) option.label
    else
        when (option.kind) {
            FacetOption.Kind.DECADE -> tr(R.string.unknown_year)
            FacetOption.Kind.GENRE -> tr(R.string.unknown_genre)
            FacetOption.Kind.ARTIST -> tr(R.string.unknown_artist)
            FacetOption.Kind.ALBUM -> option.label
        }

private fun LazyListScope.optionRows(
    options: List<FacetOption>,
    keyPrefix: String,
    onSelect: (FacetOption) -> Unit,
) {
    items(options, key = { "$keyPrefix:${it.value}" }) { option ->
        OptionRow(
            label = optionLabel(option),
            count = option.count,
            durationMs = option.durationMs,
            onClick = { onSelect(option) },
        )
    }
}

private fun LazyListScope.trackRows(
    tracks: List<Track>,
    library: LibraryState,
    playingId: String,
    onEdit: (Track) -> Unit,
    onPlay: (Track) -> Unit,
) {
    if (tracks.isEmpty()) {
        item(key = "empty-tracks") { BrowseEmpty(tr(R.string.no_tracks)) }
        return
    }
    items(tracks, key = { "track:${it.id}" }) { track ->
        TrackRow(
            track = track,
            playing = track.id == playingId,
            library = library,
            onPlay = { onPlay(track) },
            onEdit = { onEdit(track) },
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        title,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun OptionRow(
    label: String,
    count: Int,
    durationMs: Long,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${trackCount(count)} · ${seconds(durationMs / 1000)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.Rounded.ChevronRight,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SkipRow(label: String, tracks: List<Track>, onClick: () -> Unit) {
    OptionRow(
        label = label,
        count = tracks.size,
        durationMs = tracks.sumOf { it.duration.toLong() * 1000L },
        onClick = onClick,
    )
}

@Composable
private fun TrackRow(
    track: Track,
    playing: Boolean,
    library: LibraryState,
    onPlay: () -> Unit,
    onEdit: () -> Unit,
) {
    val facets = library.facets(track)
    val details =
        listOf(
                track.artist.ifBlank { tr(R.string.unknown_artist) },
                facets.year.takeIf { it != 0 }?.toString().orEmpty(),
                facets.genre,
            )
            .filter { it.isNotBlank() }
            .joinToString(" · ")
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
                details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onEdit) {
            Icon(Icons.Rounded.Edit, tr(R.string.edit_metadata))
        }
    }
}

@Composable
private fun MetadataDialog(
    track: Track,
    library: LibraryState,
    onDismiss: () -> Unit,
    onSave: (Int, String) -> Unit,
) {
    val facets = library.facets(track)
    var editYear by remember(track.id) {
        mutableStateOf(facets.year.takeIf { it != 0 }?.toString().orEmpty())
    }
    var editGenre by remember(track.id) { mutableStateOf(facets.genre) }
    val parsedYear = editYear.trim().toIntOrNull()
    val yearValid = editYear.isBlank() || (parsedYear != null && parsedYear in 1000..2100)
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.edit_metadata)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    track.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                )
                OutlinedTextField(
                    value = editYear,
                    onValueChange = { value -> editYear = value.filter(Char::isDigit).take(4) },
                    label = { Text(tr(R.string.year)) },
                    singleLine = true,
                    isError = editYear.isNotBlank() && !yearValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = editGenre,
                    onValueChange = { editGenre = it },
                    label = { Text(tr(R.string.genre)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = yearValid,
                onClick = { onSave(parsedYear ?: 0, editGenre.trim()) },
            ) { Text(tr(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) }
        },
    )
}

@Composable
private fun BrowseEmpty(message: String) {
    Column(
        Modifier.fillMaxWidth().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(message, style = MaterialTheme.typography.titleMedium)
    }
}
