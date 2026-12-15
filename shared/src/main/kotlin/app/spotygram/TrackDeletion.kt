package app.spotygram

import java.io.File

/** Stable reason codes reported by local track deletion. */
object LocalRemovalReason {
    const val STREAM_ONLY = "stream_only"
    const val INVALID_TRACK = "invalid_track"
    const val INVALID_PATH = "invalid_path"
    const val DUPLICATE = "duplicate"
    const val GHOST_IMPORTED = "ghost_imported"
    const val PATH_OUTSIDE_IMPORTS = "path_outside_imports"
    const val AUDIO_DELETE_FAILED = "audio_delete_failed"
    const val FILE_DELETE_FAILED = "file_delete_failed"
    const val FILE_IN_USE = "file_in_use"
    const val UNSUPPORTED = "unsupported"
    const val DELETE_FAILED = "delete_failed"
    const val LIBRARY_DELETE_FAILED = "library_delete_failed"
    const val TELEGRAM_PERMISSION = "telegram_permission"
    const val TELEGRAM_FLOOD = "telegram_flood"
    const val TELEGRAM_OFFLINE = "telegram_offline"
    const val TELEGRAM_OTHER = "telegram_other"
    const val PROFILE_NOT_OWNER = "profile_not_owner"
}

data class LocalRemovalFailure(
    val trackIds: List<String>,
    val titles: List<String>,
    val reason: String,
    val message: String = "",
) {
    val trackId: String get() = trackIds.firstOrNull().orEmpty()
    val title: String get() = titles.firstOrNull().orEmpty()
    val ids: List<String> get() = trackIds
    val code: String get() = reason
}

data class LocalRemovalSkip(
    val trackIds: List<String>,
    val titles: List<String>,
    val reason: String,
    val message: String = "",
) {
    val trackId: String get() = trackIds.firstOrNull().orEmpty()
    val title: String get() = titles.firstOrNull().orEmpty()
    val ids: List<String> get() = trackIds
    val code: String get() = reason
}

data class LocalRemovalSummary(
    val importedDeleted: Int = 0,
    val copiesRemoved: Int = 0,
    val failed: List<LocalRemovalFailure> = emptyList(),
    val skipped: List<LocalRemovalSkip> = emptyList(),
) {
    val removed: Int get() = importedDeleted + copiesRemoved
    val hasFailures: Boolean get() = failed.isNotEmpty()

    companion object {
        val EMPTY = LocalRemovalSummary()
    }
}

data class CopyRemovalOutcome(
    val removed: Boolean,
    val reason: String = "",
    val message: String = "",
)

enum class TrackDeletionKind {
    IMPORTED,
    GHOST_IMPORTED,
    LOCAL_COPY,
    STREAM_ONLY,
    INVALID,
}

data class TrackDeletionClassification(
    val track: Track,
    val kind: TrackDeletionKind,
    val reason: String = "",
)

data class ImportedDeletion(
    val track: Track,
    val ghost: Boolean,
    val kind: TrackDeletionKind,
)

data class LocalCopyDeletion(
    val tracks: List<Track>,
    val path: String,
    val paths: List<String>,
    val fileKeys: List<String>,
) {
    val representative: Track get() = tracks.first()
    val trackIds: List<String> get() = tracks.map { it.id }
    val titles: List<String> get() = tracks.map { it.title }
}

data class TrackDeletionPlan(
    val imported: List<ImportedDeletion>,
    val copies: List<LocalCopyDeletion>,
    val skipped: List<LocalRemovalSkip>,
) {
    val isEmpty: Boolean
        get() = imported.isEmpty() && copies.isEmpty()
}

/**
 * Pure classification and planning helpers for local track deletion. Filesystem access is
 * supplied as a predicate so planning can be tested without touching disk.
 */
object TrackDeletion {
    fun classify(
        track: Track,
        exists: (String) -> Boolean = { it.isNotBlank() && File(it).exists() },
    ): TrackDeletionClassification =
        when {
            track.id.isBlank() ->
                TrackDeletionClassification(track, TrackDeletionKind.INVALID, LocalRemovalReason.INVALID_TRACK)
            track.path.contains('\u0000') ->
                TrackDeletionClassification(track, TrackDeletionKind.INVALID, LocalRemovalReason.INVALID_PATH)
            track.imported -> {
                val path = track.path
                if (path.isBlank() || !exists(path))
                    TrackDeletionClassification(
                        track,
                        TrackDeletionKind.GHOST_IMPORTED,
                        LocalRemovalReason.GHOST_IMPORTED,
                    )
                else
                    TrackDeletionClassification(track, TrackDeletionKind.IMPORTED)
            }
            track.path.isNotBlank() -> TrackDeletionClassification(track, TrackDeletionKind.LOCAL_COPY)
            else -> TrackDeletionClassification(
                track,
                TrackDeletionKind.STREAM_ONLY,
                LocalRemovalReason.STREAM_ONLY,
            )
        }

    fun plan(
        tracks: List<Track>,
        exists: (String) -> Boolean = { it.isNotBlank() && File(it).exists() },
    ): TrackDeletionPlan {
        val imported = mutableListOf<ImportedDeletion>()
        val local = mutableListOf<TrackDeletionClassification>()
        val skipped = mutableListOf<LocalRemovalSkip>()
        val seenIds = HashSet<String>()
        for (track in tracks) {
            if (track.id.isNotBlank() && !seenIds.add(track.id)) {
                skipped += skip(track, LocalRemovalReason.DUPLICATE)
                continue
            }
            val classification = classify(track, exists)
            when (classification.kind) {
                TrackDeletionKind.IMPORTED ->
                    imported += ImportedDeletion(track, ghost = false, kind = classification.kind)
                TrackDeletionKind.GHOST_IMPORTED ->
                    imported += ImportedDeletion(track, ghost = true, kind = classification.kind)
                TrackDeletionKind.LOCAL_COPY -> local += classification
                TrackDeletionKind.STREAM_ONLY ->
                    skipped += skip(track, LocalRemovalReason.STREAM_ONLY)
                TrackDeletionKind.INVALID ->
                    skipped += skip(
                        track,
                        classification.reason.ifBlank { LocalRemovalReason.INVALID_TRACK },
                    )
            }
        }
        return TrackDeletionPlan(imported, groupLocalCopies(local), skipped)
    }

    private fun groupLocalCopies(entries: List<TrackDeletionClassification>): List<LocalCopyDeletion> {
        if (entries.isEmpty()) return emptyList()
        val tracks = entries.map { it.track }
        val parent = IntArray(tracks.size) { it }
        fun find(index: Int): Int {
            var current = index
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[maxOf(ra, rb)] = minOf(ra, rb)
        }
        val byPath = HashMap<String, Int>()
        val byKey = HashMap<String, Int>()
        tracks.forEachIndexed { index, track ->
            val normalizedPath = canonicalPath(track.path) ?: track.path
            if (normalizedPath.isNotEmpty()) {
                byPath.put(normalizedPath, index)?.let { union(index, it) }
            }
            if (track.fileKey.isNotEmpty()) {
                byKey.put(track.fileKey, index)?.let { union(index, it) }
            }
        }
        val groups = LinkedHashMap<Int, MutableList<Track>>()
        tracks.forEachIndexed { index, track ->
            groups.getOrPut(find(index)) { mutableListOf() }.add(track)
        }
        return groups.values.map { members ->
            val distinctTracks = members.distinctBy { it.id.ifBlank { it.path + "|" + it.fileKey } }
            val paths = distinctTracks.map { it.path }.filter { it.isNotBlank() }.distinct()
            val fileKeys = distinctTracks.map { it.fileKey }.filter { it.isNotBlank() }.distinct()
            LocalCopyDeletion(
                tracks = distinctTracks,
                path = paths.firstOrNull().orEmpty(),
                paths = paths,
                fileKeys = fileKeys,
            )
        }
    }

    fun canonicalPath(path: String): String? {
        if (path.isBlank() || path.contains('\u0000')) return null
        return runCatching { File(path).canonicalPath }.getOrNull()
    }

    /**
     * Returns the canonical file only when [path] resolves inside [importsDir] (and is not the
     * directory itself). Missing paths still resolve through their canonical parent; symlinks
     * escaping the directory are refused.
     */
    fun ownedImportFile(path: String, importsDir: File): File? {
        if (path.isBlank() || path.contains('\u0000')) return null
        val root = runCatching { importsDir.canonicalFile.toPath() }.getOrNull() ?: return null
        val candidate = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        val candidatePath = candidate.toPath()
        if (candidatePath == root || !candidatePath.startsWith(root)) return null
        return candidate
    }

    fun isConfinedToImports(path: String, importsDir: File): Boolean =
        ownedImportFile(path, importsDir) != null

    fun failure(
        tracks: Collection<Track>,
        reason: String,
        message: String = "",
    ) = LocalRemovalFailure(
        trackIds = tracks.map { it.id },
        titles = tracks.map { it.title },
        reason = reason,
        message = message,
    )

    fun skip(
        track: Track,
        reason: String,
        message: String = "",
    ) = LocalRemovalSkip(
        trackIds = listOf(track.id),
        titles = listOf(track.title),
        reason = reason,
        message = message,
    )
}
