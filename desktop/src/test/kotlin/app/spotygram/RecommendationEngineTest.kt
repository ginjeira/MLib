package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationEngineTest {
    private class RecordingSource(
        override val category: RecommendationCategory,
        private val items: List<RecommendationItem>,
        private val failure: Exception? = null,
    ) : RecommendationSource {
        val limits = mutableListOf<Int>()

        override fun recommendations(limit: Int): List<RecommendationItem> {
            limits += limit
            failure?.let { throw it }
            return items.take(limit)
        }
    }

    private fun item(
        category: RecommendationCategory,
        mediaId: String,
        rank: Float = 0f,
    ) = RecommendationItem(
        id = mediaId,
        category = category,
        kind = RecommendationKind.TRACK,
        mediaId = mediaId,
        title = mediaId,
        subtitle = "",
        artworkUri = null,
        rank = rank,
    )

    private fun playlist(id: Int, rank: Float = 0f) =
        item(RecommendationCategory.MY_PLAYLISTS, "rec:playlist:$id", rank)

    private fun radio(id: String, rank: Float = 0f) =
        item(RecommendationCategory.FAVORITE_RADIOS, "radio:$id", rank)

    private fun engine(
        sources: List<RecommendationSource>,
        settings: RecommendationSettings,
    ) = RecommendationEngine(sources, settings)

    @Test
    fun disabledCategoriesAreIgnoredAndTheirSourcesAreNotQueried() {
        val playlists = RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(playlist(1)))
        val radios = RecordingSource(RecommendationCategory.FAVORITE_RADIOS, listOf(radio("a")))
        val recommendationEngine =
            engine(
                listOf(playlists, radios),
                RecommendationSettings(enabled = setOf(RecommendationCategory.MY_PLAYLISTS)),
            )

        assertEquals(listOf("rec:playlist:1"), recommendationEngine.recommend().map { it.mediaId })
        assertEquals(listOf(10), playlists.limits)
        assertTrue(radios.limits.isEmpty())
    }

    @Test
    fun interleaveMixesCategoriesByPriority() {
        val recommendationEngine =
            engine(
                listOf(
                    RecordingSource(
                        RecommendationCategory.MY_PLAYLISTS,
                        listOf(playlist(1), playlist(2), playlist(3)),
                    ),
                    RecordingSource(
                        RecommendationCategory.FAVORITE_RADIOS,
                        listOf(radio("a"), radio("b"), radio("c")),
                    ),
                ),
                RecommendationSettings(),
            )

        assertEquals(
            listOf("rec:playlist:1", "radio:a", "rec:playlist:2", "radio:b", "rec:playlist:3", "radio:c"),
            recommendationEngine.recommend().map { it.mediaId },
        )
    }

    @Test
    fun groupedModeKeepsCategoryPriority() {
        val recommendationEngine =
            engine(
                listOf(
                    RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(playlist(1), playlist(2))),
                    RecordingSource(RecommendationCategory.FAVORITE_RADIOS, listOf(radio("a"), radio("b"))),
                ),
                RecommendationSettings(interleave = false),
            )

        assertEquals(
            listOf("rec:playlist:1", "rec:playlist:2", "radio:a", "radio:b"),
            recommendationEngine.recommend().map { it.mediaId },
        )
    }

    @Test
    fun prioritiesChangeCategoryOrder() {
        val recommendationEngine =
            engine(
                listOf(
                    RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(playlist(1))),
                    RecordingSource(RecommendationCategory.FAVORITE_RADIOS, listOf(radio("a"))),
                ),
                RecommendationSettings(
                    priorities =
                        listOf(RecommendationCategory.FAVORITE_RADIOS, RecommendationCategory.MY_PLAYLISTS),
                    interleave = false,
                ),
            )

        assertEquals(
            listOf("radio:a", "rec:playlist:1"),
            recommendationEngine.recommend().map { it.mediaId },
        )
    }

    @Test
    fun unprioritizedEnabledCategoriesAppendInDeclarationOrder() {
        val recommendationEngine =
            engine(
                listOf(
                    RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(playlist(1))),
                    RecordingSource(RecommendationCategory.FAVORITE_RADIOS, listOf(radio("a"))),
                ),
                RecommendationSettings(
                    priorities = listOf(RecommendationCategory.FAVORITE_RADIOS),
                    interleave = false,
                ),
            )

        assertEquals(
            listOf("radio:a", "rec:playlist:1"),
            recommendationEngine.recommend().map { it.mediaId },
        )
    }

    @Test
    fun duplicateMediaIdsAreRemovedAcrossCategories() {
        val shared = item(RecommendationCategory.MY_PLAYLISTS, "shared")
        val duplicate = item(RecommendationCategory.FAVORITE_RADIOS, "shared")
        val recommendationEngine =
            engine(
                listOf(
                    RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(shared)),
                    RecordingSource(RecommendationCategory.FAVORITE_RADIOS, listOf(duplicate, radio("b"))),
                ),
                RecommendationSettings(),
            )

        assertEquals(
            listOf("shared", "radio:b"),
            recommendationEngine.recommend().map { it.mediaId },
        )
    }

    @Test
    fun duplicateMediaIdsWithinACategoryKeepTheBestRank() {
        val recommendationEngine =
            engine(
                listOf(
                    RecordingSource(
                        RecommendationCategory.MY_PLAYLISTS,
                        listOf(playlist(1, 1f), playlist(1, 0f), playlist(2, 2f)),
                    )
                ),
                RecommendationSettings(),
            )

        assertEquals(
            listOf("rec:playlist:1", "rec:playlist:2"),
            recommendationEngine.recommend().map { it.mediaId },
        )
    }

    @Test
    fun perCategoryLimitsArePassedToSources() {
        val playlists =
            RecordingSource(
                RecommendationCategory.MY_PLAYLISTS,
                listOf(playlist(1), playlist(2), playlist(3)),
            )
        val radios =
            RecordingSource(
                RecommendationCategory.FAVORITE_RADIOS,
                listOf(radio("a"), radio("b"), radio("c")),
            )
        val recommendationEngine =
            engine(
                listOf(playlists, radios),
                RecommendationSettings(
                    limits =
                        mapOf(
                            RecommendationCategory.MY_PLAYLISTS to 1,
                            RecommendationCategory.FAVORITE_RADIOS to 2,
                        ),
                ),
            )

        assertEquals(
            listOf("rec:playlist:1", "radio:a", "radio:b"),
            recommendationEngine.recommend(5).map { it.mediaId },
        )
        assertEquals(listOf(1), playlists.limits)
        assertEquals(listOf(2), radios.limits)
    }

    @Test
    fun requestLimitAndTotalLimitCapTheResult() {
        fun source(category: RecommendationCategory, prefix: String) =
            RecordingSource(category, (1..5).map { item(category, "$prefix$it") })

        val playlists = source(RecommendationCategory.MY_PLAYLISTS, "rec:playlist:")
        val radios = source(RecommendationCategory.FAVORITE_RADIOS, "radio:")
        val recommendationEngine =
            engine(
                listOf(playlists, radios),
                RecommendationSettings(totalLimit = 3),
            )

        assertEquals(3, recommendationEngine.recommend(20).size)
        assertEquals(listOf(20), playlists.limits)
        assertEquals(listOf(20), radios.limits)

        assertEquals(listOf("rec:playlist:1"), recommendationEngine.recommend(1).map { it.mediaId })
        assertEquals(listOf(1), playlists.limits.takeLast(1))
        assertEquals(listOf(1), radios.limits.takeLast(1))
    }

    @Test
    fun emptyDisabledAndZeroLimitInputsReturnEmpty() {
        val source = RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(playlist(1)))

        assertTrue(RecommendationEngine(emptyList()).recommend().isEmpty())
        assertTrue(
            RecommendationEngine(
                listOf(source),
                RecommendationSettings(enabled = emptySet()),
            )
                .recommend()
                .isEmpty()
        )
        assertTrue(RecommendationEngine(listOf(source)).recommend(0).isEmpty())
        assertTrue(
            RecommendationEngine(
                listOf(source),
                RecommendationSettings(totalLimit = 0),
            )
                .recommend()
                .isEmpty()
        )
        assertTrue(source.limits.isEmpty())
    }

    @Test
    fun categoriesWithoutSourcesProduceNothing() {
        val recommendationEngine =
            engine(
                listOf(RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(playlist(1)))),
                RecommendationSettings(
                    enabled =
                        setOf(
                            RecommendationCategory.MY_PLAYLISTS,
                            RecommendationCategory.FAVORITE_RADIOS,
                        )
                ),
            )

        assertEquals(listOf("rec:playlist:1"), recommendationEngine.recommend().map { it.mediaId })
    }

    @Test
    fun rankOrdersItemsWithinACategory() {
        val recommendationEngine =
            engine(
                listOf(
                    RecordingSource(
                        RecommendationCategory.MY_PLAYLISTS,
                        listOf(playlist(3, 2f), playlist(1, 0f), playlist(2, 1f)),
                    )
                ),
                RecommendationSettings(interleave = false),
            )

        assertEquals(
            listOf("rec:playlist:1", "rec:playlist:2", "rec:playlist:3"),
            recommendationEngine.recommend().map { it.mediaId },
        )
    }

    @Test
    fun equalRanksAreDeterministic() {
        val recommendationEngine =
            engine(
                listOf(
                    RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(playlist(2))),
                    RecordingSource(RecommendationCategory.MY_PLAYLISTS, listOf(playlist(1))),
                ),
                RecommendationSettings(interleave = false),
            )

        val first = recommendationEngine.recommend().map { it.mediaId }
        val second = recommendationEngine.recommend().map { it.mediaId }

        assertEquals(listOf("rec:playlist:1", "rec:playlist:2"), first)
        assertEquals(first, second)
    }

    @Test
    fun sourceExceptionsAreIgnored() {
        val failing =
            RecordingSource(
                RecommendationCategory.MY_PLAYLISTS,
                emptyList(),
                failure = IllegalStateException("boom"),
            )
        val radios = RecordingSource(RecommendationCategory.FAVORITE_RADIOS, listOf(radio("a")))
        val recommendationEngine =
            engine(
                listOf(failing, radios),
                RecommendationSettings(interleave = false),
            )

        assertEquals(listOf("radio:a"), recommendationEngine.recommend().map { it.mediaId })
    }
}
