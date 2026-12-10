package app.spotygram

data class DuplicateGroupInfo(
    val key: String,
    val tracks: List<Track>,
    val strong: Boolean,
)

data class MergePlan(
    val key: String,
    val keeperId: String,
    val duplicateIds: List<String>,
    val strong: Boolean,
)

object DuplicateMergeSelection {
    fun groups(duplicates: TrackDuplicates): List<DuplicateGroupInfo> {
        val result = mutableListOf<DuplicateGroupInfo>()
        val seen = mutableSetOf<Set<String>>()
        // Profile-derived tracks re-materialize and are not permanently tombstoned, so they are
        // excluded from the merge dialog. Hide/play still use the full strong groups.
        duplicates.duplicateGroups().forEach { tracks ->
            val candidates = tracks.filter { it.profileUserId == 0L }
            if (candidates.size < 2) return@forEach
            seen += candidates.map { it.id }.toSet()
            // Key on a filtered member so the key always belongs to [candidates]; the full
            // strong group's first track may be an excluded profile track.
            result += DuplicateGroupInfo(candidates.first().id, candidates, true)
        }
        duplicates.possibleGroups().forEach { tracks ->
            val candidates = tracks.filter { it.profileUserId == 0L }
            if (candidates.size < 2) return@forEach
            if (seen.add(candidates.map { it.id }.toSet())) {
                result += DuplicateGroupInfo("possible:" + candidates.first().id, candidates, false)
            }
        }
        return result
    }

    fun keeper(tracks: List<Track>): Track {
        fun rank(track: Track) =
            if (track.local && !track.temporary) 3
            else if (track.local) 2 else if (track.available) 1 else 0
        return tracks.sortedWith(
            compareByDescending<Track> { rank(it) }
                .thenByDescending { it.size }
                .thenBy { it.id }
        ).first()
    }

    fun plan(
        groups: List<DuplicateGroupInfo>,
        selectedKeys: Set<String>,
        keeperOverrides: Map<String, String> = emptyMap(),
    ): List<MergePlan> {
        val ordered =
            groups.filter { it.key in selectedKeys }.sortedBy { if (it.strong) 0 else 1 }
        val removed = mutableSetOf<String>()
        val keepers = mutableSetOf<String>()
        val plans = mutableListOf<MergePlan>()
        for (group in ordered) {
            val candidates =
                group.tracks.filter { it.id !in removed && it.profileUserId == 0L }
            if (candidates.size < 2) continue
            val override = keeperOverrides[group.key]
            val chosen =
                candidates.firstOrNull { it.id == override }
                    ?: candidates.firstOrNull { it.id in keepers }
                    ?: keeper(candidates)
            val duplicateIds =
                candidates.filter { it.id != chosen.id && it.id !in keepers }.map { it.id }
            if (duplicateIds.isEmpty()) continue
            plans +=
                MergePlan(
                    key = group.key,
                    keeperId = chosen.id,
                    duplicateIds = duplicateIds,
                    strong = group.strong,
                )
            removed += duplicateIds
            keepers += chosen.id
        }
        return plans
    }

    fun removedCopies(plans: List<MergePlan>): Int = plans.sumOf { it.duplicateIds.size }
}
