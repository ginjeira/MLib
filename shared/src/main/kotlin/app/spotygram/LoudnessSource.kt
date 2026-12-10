package app.spotygram

import java.io.File

/**
 * Chooses the file an on-demand loudness measurement may read for [track].
 *
 * A valid local [Track.path] wins. Otherwise a TDLib [FileState] is used only when it is
 * [FileState.complete], so a partially downloaded/growing cache file is never measured.
 */
internal fun loudnessSourceFile(
    track: Track,
    files: Map<Int, FileState>,
): File? {
    track.path.takeIf { it.isNotEmpty() }?.let(::File)?.takeIf { it.isFile }?.let { return it }
    val state = files[track.fileId] ?: return null
    if (!state.complete || state.path.isEmpty()) return null
    return File(state.path).takeIf { it.isFile }
}
