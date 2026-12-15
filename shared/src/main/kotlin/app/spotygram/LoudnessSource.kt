package app.spotygram

import java.io.File

/**
 * Chooses the file an on-demand loudness measurement may read for [track].
 *
 * A valid non-empty local [Track.path] wins unless TDLib reports that same path as an
 * incomplete download. Otherwise a TDLib [FileState] is used only when it is
 * [FileState.complete], its path exists with non-zero bytes and its recorded size matches
 * the file on disk, so a partially downloaded/growing or stale cache file is never measured.
 */
internal fun loudnessSourceFile(
    track: Track,
    files: Map<Int, FileState>,
): File? {
    val fileState = track.fileId.takeIf { it > 0 }?.let(files::get)
    val local = track.path.takeIf { it.isNotEmpty() }?.let(::File)
    if (local != null && local.isFile && local.length() > 0L) {
        val sameAsIncomplete =
            fileState != null &&
                !fileState.complete &&
                fileState.path.isNotEmpty() &&
                samePath(fileState.path, local)
        if (!sameAsIncomplete) return local
    }
    val state = fileState ?: return null
    if (!state.complete || state.path.isEmpty()) return null
    val cached = File(state.path)
    if (!cached.isFile) return null
    val length = cached.length()
    if (length <= 0L) return null
    if (state.size > 0L && length != state.size) return null
    return cached
}

private fun samePath(first: String, second: File): Boolean {
    val other = File(first)
    val firstCanonical = runCatching { other.canonicalPath }.getOrNull()
    val secondCanonical = runCatching { second.canonicalPath }.getOrNull()
    if (firstCanonical != null && secondCanonical != null) return firstCanonical == secondCanonical
    return other.absolutePath == second.absolutePath
}
