package app.spotygram

import java.util.Locale

/** Snapshot-only grouping. Never changes catalog records or deletes physical copies. */
class TrackDuplicates(tracks: List<Track>) {
    private data class Recording(
        val title: String,
        val artist: String,
        val duration: Int,
        val size: Long,
    )

    private val allTracks = tracks.toList()
    private val groups: Map<String, List<Track>>
    private val likedGroups: Set<String>

    init {
        val parents = IntArray(tracks.size) { it }
        fun root(index: Int): Int {
            var i = index
            while (parents[i] != i) {
                parents[i] = parents[parents[i]]
                i = parents[i]
            }
            return i
        }
        val owners = HashMap<Any, Int>()
        fun connect(key: Any, index: Int) {
            val other = owners.putIfAbsent(key, index) ?: return
            val a = root(index)
            val b = root(other)
            parents[maxOf(a, b)] = minOf(a, b)
        }
        val whitespace = Regex("\\s+")
        fun normalize(value: String) = value.trim().lowercase(Locale.ROOT).replace(whitespace, " ")
        tracks.forEachIndexed { index, track ->
            if (track.fileKey.isNotEmpty()) connect("file:${track.fileKey}", index)
            if (track.path.isNotEmpty()) connect("path:${track.path}", index)
            val title = normalize(track.title)
            if (title.isNotEmpty() && track.duration > 0 && track.size > 0)
                connect(
                    Recording(title, normalize(track.artist), track.duration, track.size),
                    index,
                )
        }
        val members =
            tracks.indices.groupBy(::root).values.map { indices -> indices.map { tracks[it] } }
        groups = buildMap { members.forEach { group -> group.forEach { put(it.id, group) } } }
        likedGroups =
            members
                .asSequence()
                .filter { group -> group.any { it.liked } }
                .map { it.first().id }
                .toSet()
    }

    // Possible groups are advisory and non-destructive. Hiding and playback keep
    // using the strong groups only, so these never change what is hidden or played.
    private val possible: List<List<Track>> by lazy { computePossibleGroups() }

    fun possibleGroups(): List<List<Track>> = possible

    fun possibleGroupCount(): Int = possible.size

    private fun computePossibleGroups(): List<List<Track>> {
        fun rank(track: Track) =
            if (track.local && !track.temporary) 3
            else if (track.local) 2 else if (track.available) 1 else 0
        fun better(candidate: Track, current: Track): Boolean {
            val byRank = rank(candidate).compareTo(rank(current))
            if (byRank != 0) return byRank > 0
            val bySize = candidate.size.compareTo(current.size)
            if (bySize != 0) return bySize > 0
            return candidate.id < current.id
        }
        val strongRoots = groups.values.distinctBy { it.first().id }.map { it.first().id }
        val representativeRoots = ArrayList<String>(strongRoots.size)
        val representatives = ArrayList<Track>(strongRoots.size)
        strongRoots.forEach { root ->
            val group = groups[root].orEmpty()
            val best = group.firstOrNull() ?: return@forEach
            var selected = best
            for (index in 1 until group.size) {
                if (better(group[index], selected)) selected = group[index]
            }
            representativeRoots += root
            representatives += selected
        }
        val buckets = LinkedHashMap<String, MutableList<Int>>()
        representatives.forEachIndexed { index, track ->
            buckets.getOrPut(MusicAcquisitionRules.normalizedText(track.title)) { mutableListOf() } += index
        }
        val parents = IntArray(representatives.size) { it }
        fun root(index: Int): Int {
            var i = index
            while (parents[i] != i) {
                parents[i] = parents[parents[i]]
                i = parents[i]
            }
            return i
        }
        buckets.values.forEach { bucket ->
            if (bucket.size > 200) return@forEach
            for (a in 0 until bucket.size) {
                for (b in a + 1 until bucket.size) {
                    val first = representatives[bucket[a]]
                    val second = representatives[bucket[b]]
                    if (MusicAcquisitionRules.areTracksDuplicate(
                            first.title,
                            first.artist,
                            second.title,
                            second.artist,
                        )
                    ) {
                        val firstRoot = root(bucket[a])
                        val secondRoot = root(bucket[b])
                        if (firstRoot != secondRoot) {
                            parents[maxOf(firstRoot, secondRoot)] = minOf(firstRoot, secondRoot)
                        }
                    }
                }
            }
        }
        val components = LinkedHashMap<Int, MutableSet<String>>()
        representatives.indices.forEach { index ->
            val component = root(index)
            components.getOrPut(component) { linkedSetOf() } += representativeRoots[index]
        }
        val comparator =
            compareBy<Track>(
                { it.title.lowercase(Locale.ROOT) },
                { it.artist.lowercase(Locale.ROOT) },
                { it.id },
            )
        val byStrongKey = allTracks.groupBy { key(it.id) }
        return components.values
            .filter { it.size >= 2 }
            .map { roots -> roots.flatMap { byStrongKey[it].orEmpty() }.sortedWith(comparator) }
            .sortedWith(
                compareBy(
                    { it.first().title.lowercase(Locale.ROOT) },
                    { it.first().artist.lowercase(Locale.ROOT) },
                    { it.first().id },
                )
            )
    }

    fun aliases(id: String): List<Track> = groups[id].orEmpty()

    fun duplicateGroups(): List<List<Track>> =
        groups.values
            .distinctBy { it.firstOrNull()?.id }
            .filter { it.size > 1 }
            .sortedWith(compareBy({ it.first().title.lowercase(Locale.ROOT) }, { it.first().artist.lowercase(Locale.ROOT) }))

    fun groupCount(): Int = duplicateGroups().size

    fun key(id: String): String = groups[id]?.firstOrNull()?.id ?: id

    fun display(track: Track): Track {
        val liked = key(track.id) in likedGroups || track.liked
        return if (liked == track.liked) track else track.copy(liked = liked)
    }

    /** Filter first: a representative must belong to the selected source/search results. */
    fun view(candidates: List<Track>): List<Track> {
        fun rank(track: Track) =
            if (track.local && !track.temporary) 3
            else if (track.local) 2 else if (track.available) 1 else 0
        val representatives = LinkedHashMap<String, Track>()
        for (track in candidates) {
            val key = key(track.id)
            val previous = representatives[key]
            if (previous == null || rank(track) > rank(previous)) representatives[key] = track
        }
        return representatives.values.map(::display)
    }
}
