package app.spotygram

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal data class LibraryRemovalCounts(
    val total: Int = 0,
    val imported: Int = 0,
    val localCopies: Int = 0,
    val streamAvailable: Int = 0,
    val streamUnavailable: Int = 0,
    val profiles: Int = 0,
)

internal fun libraryRemovalCounts(tracks: List<Track>): LibraryRemovalCounts {
    var imported = 0
    var localCopies = 0
    var streamAvailable = 0
    var streamUnavailable = 0
    var profiles = 0
    for (track in tracks) {
        when {
            track.profileUserId != 0L -> profiles++
            track.imported -> imported++
            track.path.isNotBlank() -> localCopies++
            track.available -> streamAvailable++
            else -> streamUnavailable++
        }
    }
    return LibraryRemovalCounts(
        total = tracks.size,
        imported = imported,
        localCopies = localCopies,
        streamAvailable = streamAvailable,
        streamUnavailable = streamUnavailable,
        profiles = profiles,
    )
}

internal fun libraryRemovalReasonLabel(reason: String): String =
    when (reason) {
        LocalRemovalReason.STREAM_ONLY -> tr(R.string.local_removal_reason_stream_only)
        LocalRemovalReason.INVALID_TRACK -> tr(R.string.local_removal_reason_invalid_track)
        LocalRemovalReason.INVALID_PATH -> tr(R.string.local_removal_reason_invalid_path)
        LocalRemovalReason.DUPLICATE -> tr(R.string.local_removal_reason_duplicate)
        LocalRemovalReason.GHOST_IMPORTED -> tr(R.string.local_removal_reason_ghost_imported)
        LocalRemovalReason.PATH_OUTSIDE_IMPORTS ->
            tr(R.string.local_removal_reason_path_outside_imports)
        LocalRemovalReason.AUDIO_DELETE_FAILED ->
            tr(R.string.local_removal_reason_audio_delete_failed)
        LocalRemovalReason.FILE_DELETE_FAILED ->
            tr(R.string.local_removal_reason_file_delete_failed)
        LocalRemovalReason.FILE_IN_USE -> tr(R.string.local_removal_reason_file_in_use)
        LocalRemovalReason.UNSUPPORTED -> tr(R.string.local_removal_reason_unsupported)
        LocalRemovalReason.DELETE_FAILED -> tr(R.string.local_removal_reason_delete_failed)
        LocalRemovalReason.LIBRARY_DELETE_FAILED ->
            tr(R.string.library_removal_reason_library_delete_failed)
        LocalRemovalReason.TELEGRAM_PERMISSION ->
            tr(R.string.library_removal_reason_telegram_permission)
        LocalRemovalReason.TELEGRAM_FLOOD -> tr(R.string.library_removal_reason_telegram_flood)
        LocalRemovalReason.TELEGRAM_OFFLINE -> tr(R.string.library_removal_reason_telegram_offline)
        LocalRemovalReason.TELEGRAM_OTHER -> tr(R.string.library_removal_reason_telegram_other)
        LocalRemovalReason.PROFILE_NOT_OWNER ->
            tr(R.string.library_removal_reason_profile_not_owner)
        else -> tr(R.string.local_removal_reason_unknown)
    }

internal fun libraryRemovalNotice(summary: LibraryRemovalSummary): String {
    if (summary.libraryRemoved == 0 && summary.failed.isEmpty() && summary.skipped.isEmpty())
        return tr(R.string.library_removal_nothing)
    val parts = mutableListOf<String>()
    parts +=
        tr(
            R.string.library_removal_summary,
            summary.libraryRemoved,
            summary.importedDeleted,
            summary.copiesRemoved,
            summary.streamOnlyRemoved,
            summary.telegramMessagesDeleted,
            summary.profileAudioRemoved,
        )
    if (summary.failed.isNotEmpty() || summary.skipped.isNotEmpty())
        parts +=
            tr(
                R.string.library_removal_failure_counts,
                summary.failed.size,
                summary.skipped.size,
            )
    val failure = summary.failed.firstOrNull()
    val skip = if (failure == null) summary.skipped.firstOrNull() else null
    val detail =
        failure?.let {
            tr(
                R.string.library_removal_failed_detail,
                it.title.ifBlank { tr(R.string.local_removal_unknown_track) },
                libraryRemovalReasonLabel(it.reason),
            )
        }
            ?: skip?.let {
                tr(
                    R.string.library_removal_skipped_detail,
                    it.title.ifBlank { tr(R.string.local_removal_unknown_track) },
                    libraryRemovalReasonLabel(it.reason),
                )
            }
    if (!detail.isNullOrEmpty()) parts += detail
    return parts.joinToString("\n")
}

@Composable
internal fun LibraryRemovalConfirmDialog(
    title: String,
    track: Track? = null,
    tracks: List<Track>? = null,
    deleteFromTelegram: Boolean,
    onDeleteFromTelegramChange: (Boolean) -> Unit,
    loading: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val counts = tracks?.let(::libraryRemovalCounts)
    GlassDialog(
        onDismissRequest = { if (!loading) onDismiss() },
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (track != null) {
                    Text(track.title, style = MaterialTheme.typography.titleSmall)
                    if (track.subtitle.isNotBlank())
                        Text(
                            track.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                }
                if (counts != null) {
                    Text(tr(R.string.library_removal_count_total, counts.total))
                    if (counts.imported > 0)
                        Text(tr(R.string.library_removal_count_imported, counts.imported))
                    if (counts.localCopies > 0)
                        Text(tr(R.string.library_removal_count_local, counts.localCopies))
                    if (counts.streamAvailable > 0)
                        Text(
                            tr(
                                R.string.library_removal_count_stream_available,
                                counts.streamAvailable,
                            )
                        )
                    if (counts.streamUnavailable > 0)
                        Text(
                            tr(
                                R.string.library_removal_count_stream_unavailable,
                                counts.streamUnavailable,
                            )
                        )
                    if (counts.profiles > 0)
                        Text(tr(R.string.library_removal_count_profile, counts.profiles))
                }
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = deleteFromTelegram,
                            enabled = !loading,
                            role = Role.Checkbox,
                            onValueChange = onDeleteFromTelegramChange,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = deleteFromTelegram,
                        onCheckedChange = null,
                        enabled = !loading,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        tr(R.string.library_removal_telegram_toggle),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (track != null && track.imported)
                    Text(
                        tr(R.string.library_removal_no_telegram_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                Text(
                    tr(R.string.library_removal_warning_common),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    tr(
                        if (deleteFromTelegram) R.string.library_removal_warning_telegram_on
                        else R.string.library_removal_warning_telegram_off
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    tr(R.string.library_removal_warning_devices),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (loading)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(tr(R.string.library_removal_progress))
                    }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !loading,
                colors =
                    ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
            ) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(tr(R.string.delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !loading) { Text(tr(R.string.cancel)) }
        },
    )
}
