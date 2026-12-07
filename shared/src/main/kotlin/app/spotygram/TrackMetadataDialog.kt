package app.spotygram

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal fun metadataSourceLabel(source: String): String =
    when (source) {
        METADATA_SOURCE_USER -> tr(R.string.metadata_user)
        METADATA_SOURCE_LEGACY -> tr(R.string.metadata_legacy)
        METADATA_SOURCE_TAG -> tr(R.string.metadata_tag)
        METADATA_SOURCE_ALBUM -> tr(R.string.metadata_album)
        METADATA_SOURCE_ITUNES -> tr(R.string.metadata_provider_itunes)
        METADATA_SOURCE_DEEZER -> tr(R.string.metadata_provider_deezer)
        METADATA_SOURCE_MUSICBRAINZ -> tr(R.string.metadata_provider_musicbrainz)
        "" -> "—"
        else -> tr(R.string.metadata_unknown_source)
    }

private fun resolvedYearSource(track: Track, facets: TrackFacets): String =
    when {
        track.year != 0 -> track.yearSource
        facets.year != 0 -> METADATA_SOURCE_ALBUM
        else -> ""
    }

private fun resolvedGenreSource(track: Track, facets: TrackFacets): String =
    when {
        track.genre.isNotBlank() -> track.genreSource
        facets.genre.isNotBlank() -> METADATA_SOURCE_ALBUM
        else -> ""
    }

/**
 * Shared year/genre editor for Browse, Music track actions and the Metadata Center.
 * Saving returns the values and whether the edited fields should be protected from
 * automatic updates. Untouched fields keep their existing provenance and lock state.
 */
@Composable
internal fun TrackMetadataDialog(
    track: Track,
    library: LibraryState,
    onDismiss: () -> Unit,
    onSave: (Int, String, Boolean) -> Unit,
) {
    val facets = library.facets(track)
    val yearSource = resolvedYearSource(track, facets)
    val genreSource = resolvedGenreSource(track, facets)
    var editYear by remember(track.id) {
        mutableStateOf(facets.year.takeIf { it != 0 }?.toString().orEmpty())
    }
    var editGenre by remember(track.id) { mutableStateOf(facets.genre) }
    var protect by remember(track.id) { mutableStateOf(true) }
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
                Text(
                    tr(R.string.metadata_source_label, metadataSourceLabel(yearSource)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = editGenre,
                    onValueChange = { editGenre = it },
                    label = { Text(tr(R.string.genre)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    tr(R.string.metadata_source_label, metadataSourceLabel(genreSource)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tr(R.string.metadata_protect),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(checked = protect, onCheckedChange = { protect = it })
                }
                if (!protect)
                    Text(
                        tr(R.string.metadata_allow_updates),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
            }
        },
        confirmButton = {
            TextButton(
                enabled = yearValid,
                onClick = { onSave(parsedYear ?: 0, editGenre.trim(), protect) },
            ) { Text(tr(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) }
        },
    )
}
