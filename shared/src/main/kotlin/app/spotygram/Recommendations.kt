package app.spotygram

enum class RecommendationCategory {
    CONTINUE_LISTENING,
    RECENTLY_PLAYED,
    FAVORITES,
    MOST_PLAYED,
    DISCOVER,
    MY_PLAYLISTS,
    MY_ALBUMS,
    OFFLINE,
    FAVORITE_RADIOS,
}

enum class RecommendationKind {
    PLAYLIST,
    RADIO,
    TRACK,
    ALBUM,
}

data class RecommendationItem(
    val id: String,
    val category: RecommendationCategory,
    val kind: RecommendationKind,
    val mediaId: String,
    val title: String,
    val subtitle: String,
    val artworkUri: String?,
    val rank: Float = 0f,
)

interface RecommendationSource {
    val category: RecommendationCategory

    fun recommendations(limit: Int): List<RecommendationItem>
}

data class RecommendationSettings(
    val enabled: Set<RecommendationCategory> =
        setOf(RecommendationCategory.MY_PLAYLISTS, RecommendationCategory.FAVORITE_RADIOS),
    val priorities: List<RecommendationCategory> =
        listOf(RecommendationCategory.MY_PLAYLISTS, RecommendationCategory.FAVORITE_RADIOS),
    val limits: Map<RecommendationCategory, Int> = emptyMap(),
    val totalLimit: Int = 10,
    val interleave: Boolean = true,
)

class RecommendationEngine(
    sources: List<RecommendationSource>,
    val settings: RecommendationSettings = RecommendationSettings(),
) {
    private val sources = sources.toList()

    fun recommend(limit: Int = settings.totalLimit): List<RecommendationItem> {
        val cap = minOf(limit, settings.totalLimit)
        if (cap <= 0 || settings.enabled.isEmpty() || sources.isEmpty()) return emptyList()

        val byCategory =
            sources
                .filter { it.category in settings.enabled }
                .groupBy { it.category }
        if (byCategory.isEmpty()) return emptyList()

        val groups = LinkedHashMap<RecommendationCategory, List<RecommendationItem>>()
        for (category in orderCategories(byCategory.keys)) {
            val sourceLimit = (settings.limits[category] ?: limit).coerceAtLeast(0)
            if (sourceLimit == 0) continue
            val items =
                byCategory[category]
                    .orEmpty()
                    .flatMap { source ->
                        try {
                            source.recommendations(sourceLimit)
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                    .filter { it.mediaId.isNotBlank() }
                    .sortedWith(compareBy<RecommendationItem> { it.rank }.thenBy { it.mediaId })
                    .distinctBy { it.mediaId }
            if (items.isNotEmpty()) groups[category] = items
        }
        if (groups.isEmpty()) return emptyList()

        val ordered = orderCategories(groups.keys)
        return if (settings.interleave) interleave(ordered, groups, cap) else grouped(ordered, groups, cap)
    }

    private fun orderCategories(available: Set<RecommendationCategory>): List<RecommendationCategory> {
        val ordered = LinkedHashSet<RecommendationCategory>()
        for (category in settings.priorities) {
            if (category in available) ordered += category
        }
        for (category in RecommendationCategory.entries) {
            if (category in available) ordered += category
        }
        return ordered.toList()
    }

    private fun grouped(
        ordered: List<RecommendationCategory>,
        groups: Map<RecommendationCategory, List<RecommendationItem>>,
        cap: Int,
    ): List<RecommendationItem> {
        val result = ArrayList<RecommendationItem>(cap)
        val seen = HashSet<String>()
        for (category in ordered) {
            for (item in groups[category].orEmpty()) {
                if (result.size >= cap) return result
                if (seen.add(item.mediaId)) result += item
            }
        }
        return result
    }

    private fun interleave(
        ordered: List<RecommendationCategory>,
        groups: Map<RecommendationCategory, List<RecommendationItem>>,
        cap: Int,
    ): List<RecommendationItem> {
        val result = ArrayList<RecommendationItem>(cap)
        val seen = HashSet<String>()
        val positions = ordered.associateWith { 0 }.toMutableMap()
        while (result.size < cap) {
            var advanced = false
            for (category in ordered) {
                val items = groups[category].orEmpty()
                var position = positions[category] ?: 0
                while (position < items.size && !seen.add(items[position].mediaId)) position++
                if (position < items.size) {
                    result += items[position]
                    position++
                    advanced = true
                }
                positions[category] = position
                if (result.size >= cap) return result
            }
            if (!advanced) return result
        }
        return result
    }
}

class MyPlaylistsSource(
    private val provider: () -> List<Playlist>,
    private val trackProvider: (String) -> Track? = { null },
) : RecommendationSource {
    override val category: RecommendationCategory = RecommendationCategory.MY_PLAYLISTS

    override fun recommendations(limit: Int): List<RecommendationItem> {
        if (limit <= 0) return emptyList()
        val playlists = try {
            provider()
        } catch (_: Exception) {
            return emptyList()
        }
        return playlists
            .asSequence()
            .mapIndexedNotNull { index, playlist ->
                val playableTracks =
                    playlist.tracks
                        .mapNotNull(trackProvider)
                        .filter { it.local || it.available }
                if (playableTracks.isEmpty()) {
                    null
                } else {
                    val mediaId = AutoRecommendations.playlistMediaId(playlist.id)
                    RecommendationItem(
                        id = mediaId,
                        category = category,
                        kind = RecommendationKind.PLAYLIST,
                        mediaId = mediaId,
                        title = playlist.name,
                        subtitle = playlistTrackCount(playableTracks.size),
                        artworkUri =
                            recommendationArtwork(playlist.coverUrl)
                                ?: playableTracks.asSequence()
                                    .mapNotNull { recommendationArtwork(it.art) }
                                    .firstOrNull(),
                        rank = index.toFloat(),
                    )
                }
            }
            .take(limit)
            .toList()
    }
}

class FavoriteRadiosSource(
    private val provider: () -> List<RadioStation>,
) : RecommendationSource {
    override val category: RecommendationCategory = RecommendationCategory.FAVORITE_RADIOS

    override fun recommendations(limit: Int): List<RecommendationItem> {
        if (limit <= 0) return emptyList()
        val stations = try {
            provider()
        } catch (_: Exception) {
            return emptyList()
        }
        return stations
            .asSequence()
            .mapIndexedNotNull { index, station ->
                if (!station.isHttpsPlayable) {
                    null
                } else {
                    val mediaId = AutoRecommendations.radioMediaId(station.uuid)
                    RecommendationItem(
                        id = mediaId,
                        category = category,
                        kind = RecommendationKind.RADIO,
                        mediaId = mediaId,
                        title = station.name,
                        subtitle = radioRecommendationSubtitle(station),
                        artworkUri = recommendationArtwork(station.favicon),
                        rank = index.toFloat(),
                    )
                }
            }
            .take(limit)
            .toList()
    }
}

private const val MAX_RECOMMENDATION_ARTWORK_CHARS = 4 * 1024

private fun recommendationArtwork(value: String?): String? {
    val url = value?.trim().orEmpty()
    if (url.isEmpty() || url.length > MAX_RECOMMENDATION_ARTWORK_CHARS) return null
    return when {
        url.startsWith("https://", ignoreCase = true) -> url
        url.startsWith("data:image/", ignoreCase = true) -> url
        else -> null
    }
}

private fun playlistTrackCount(count: Int): String =
    if (count == 1) "1 track" else "$count tracks"

private fun radioRecommendationSubtitle(station: RadioStation): String =
    listOf(station.countryCode.trim(), station.tags.trim())
        .filter { it.isNotEmpty() }
        .joinToString(" · ")
