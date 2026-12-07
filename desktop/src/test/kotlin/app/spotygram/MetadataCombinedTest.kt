package app.spotygram

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataCombinedTest {
    private fun track(
        id: String,
        year: Int = 0,
        genre: String = "",
        yearLocked: Boolean = false,
        genreLocked: Boolean = false,
        path: String = "",
    ) = Track(
        id = id,
        chatId = 0,
        messageId = id.hashCode().toLong(),
        fileId = id.hashCode(),
        title = "Song $id",
        artist = "Artist",
        duration = 180,
        size = 1_000,
        source = "Source",
        date = 0,
        path = path,
        year = year,
        genre = genre,
        yearLocked = yearLocked,
        genreLocked = genreLocked,
    )

    private fun candidate(
        trackId: String,
        year: Int = 0,
        yearSource: String = "",
        genre: String = "",
        genreSource: String = "",
    ) = MetadataCandidate(trackId, year, yearSource, genre, genreSource)

    @Test
    fun mergeKeepsLocalFirstAndOnlyFillsEmptyOnlineFields() {
        val local =
            MetadataFillPreview(
                candidates =
                    listOf(
                        candidate("a", year = 2003, yearSource = METADATA_SOURCE_TAG),
                        candidate(
                            "b",
                            genre = "Pop",
                            genreSource = METADATA_SOURCE_ALBUM,
                        ),
                    ),
                yearCount = 1,
                genreCount = 1,
                lockedSkipped = 2,
            )
        val online =
            ExternalPreview(
                fill =
                    MetadataFillPreview(
                        candidates =
                            listOf(
                                candidate(
                                    "a",
                                    year = 1999,
                                    yearSource = METADATA_SOURCE_ITUNES,
                                    genre = "House",
                                    genreSource = METADATA_SOURCE_DEEZER,
                                ),
                                candidate(
                                    "b",
                                    year = 1980,
                                    yearSource = METADATA_SOURCE_ITUNES,
                                ),
                                candidate(
                                    "c",
                                    year = 2001,
                                    yearSource = METADATA_SOURCE_ITUNES,
                                    genre = "Rock",
                                    genreSource = METADATA_SOURCE_ITUNES,
                                ),
                            ),
                        yearCount = 3,
                        genreCount = 2,
                        lockedSkipped = 0,
                    ),
                providerCounts = mapOf(METADATA_SOURCE_ITUNES to 3),
                ambiguous = 1,
                noMatch = 1,
                errors = 0,
                examples = emptyList(),
            )

        val merged = mergeMetadataPreviews(local, online)
        val byTrack = merged.candidates.associateBy { it.trackId }

        assertEquals(2003, byTrack.getValue("a").year)
        assertEquals(METADATA_SOURCE_TAG, byTrack.getValue("a").yearSource)
        assertEquals("House", byTrack.getValue("a").genre)
        assertEquals(METADATA_SOURCE_DEEZER, byTrack.getValue("a").genreSource)

        assertEquals("Pop", byTrack.getValue("b").genre)
        assertEquals(METADATA_SOURCE_ALBUM, byTrack.getValue("b").genreSource)
        assertEquals(1980, byTrack.getValue("b").year)
        assertEquals(METADATA_SOURCE_ITUNES, byTrack.getValue("b").yearSource)

        assertEquals(METADATA_SOURCE_ITUNES, byTrack.getValue("c").yearSource)
        assertEquals(3, merged.yearCount)
        assertEquals(3, merged.genreCount)
        assertEquals(2, merged.lockedSkipped)
    }

    @Test
    fun localOnlyCombinationSkipsOnlineAndCountsEachSource() {
        val local =
            MetadataFillPreview(
                candidates =
                    listOf(
                        candidate(
                            "a",
                            year = 2003,
                            yearSource = METADATA_SOURCE_TAG,
                            genre = "House",
                            genreSource = METADATA_SOURCE_ALBUM,
                        ),
                        candidate(
                            "b",
                            year = 1985,
                            yearSource = METADATA_SOURCE_ALBUM,
                        ),
                    ),
                yearCount = 2,
                genreCount = 1,
                lockedSkipped = 1,
            )

        val combined = combineMetadataPreviews(local, null, emptySet())

        assertNull(combined.online)
        assertTrue(combined.providers.isEmpty())
        assertEquals(2, combined.fill.yearCount)
        assertEquals(1, combined.fill.genreCount)
        assertEquals(
            LocalMetadataCounts(
                tagYear = 1,
                tagGenre = 0,
                albumYear = 1,
                albumGenre = 1,
                lockedSkipped = 1,
            ),
            combined.localCounts,
        )
    }

    @Test
    fun temporaryTracksRespectLocksAndExistingValues() {
        val tracks =
            listOf(
                track("filled"),
                track("locked", yearLocked = true),
                track("existing", year = 1999, genre = "Jazz"),
            )
        val local =
            MetadataFillPreview(
                candidates =
                    listOf(
                        candidate(
                            "filled",
                            year = 2003,
                            yearSource = METADATA_SOURCE_TAG,
                            genre = "House",
                            genreSource = METADATA_SOURCE_TAG,
                        ),
                        candidate(
                            "locked",
                            year = 2003,
                            yearSource = METADATA_SOURCE_ALBUM,
                            genre = "Rock",
                            genreSource = METADATA_SOURCE_ALBUM,
                        ),
                        candidate(
                            "existing",
                            year = 1985,
                            yearSource = METADATA_SOURCE_ALBUM,
                            genre = "Pop",
                            genreSource = METADATA_SOURCE_ALBUM,
                        ),
                    ),
                yearCount = 3,
                genreCount = 3,
                lockedSkipped = 1,
            )

        val temporary = tracksWithLocalFills(tracks, local).associateBy { it.id }

        assertEquals(2003, temporary.getValue("filled").year)
        assertEquals("House", temporary.getValue("filled").genre)
        assertEquals(0, temporary.getValue("locked").year)
        assertEquals("", temporary.getValue("locked").yearSource)
        assertEquals("Rock", temporary.getValue("locked").genre)
        assertEquals(1999, temporary.getValue("existing").year)
        assertEquals("Jazz", temporary.getValue("existing").genre)
    }

    @Test
    fun locallyResolvedFieldsNeverReachTheRemote() = runBlocking {
        val localTrack = track("a", path = "a.m4a")
        val local =
            MetadataFillPreview(
                candidates =
                    listOf(
                        candidate(
                            "a",
                            year = 2003,
                            yearSource = METADATA_SOURCE_TAG,
                            genre = "House",
                            genreSource = METADATA_SOURCE_TAG,
                        )
                    ),
                yearCount = 1,
                genreCount = 1,
                lockedSkipped = 0,
            )
        val calls = AtomicInteger()
        val remote =
            object : MetadataRemote {
                override suspend fun lookupAlbum(
                    artist: String,
                    title: String,
                    providers: Set<MetadataProvider>,
                ): RemoteMatch? {
                    calls.incrementAndGet()
                    error("album lookup must not run for locally resolved fields")
                }

                override suspend fun lookupTrack(
                    artist: String,
                    title: String,
                    album: String,
                    durationMs: Long,
                    providers: Set<MetadataProvider>,
                ): RemoteMatch? {
                    calls.incrementAndGet()
                    error("track lookup must not run for locally resolved fields")
                }
            }

        val online =
            MetadataEnrichment(remote)
                .preview(
                    tracksWithLocalFills(listOf(localTrack), local),
                    emptyList(),
                    setOf(MetadataProvider.ITUNES),
                )

        assertEquals(0, calls.get())
        assertTrue(online.fill.candidates.isEmpty())
    }

    @Test
    fun bulkPlanSkipsLockedFieldsUnlessExplicitlyIncluded() {
        val tracks =
            listOf(
                track("a"),
                track("b", yearLocked = true),
                track("c", genreLocked = true, genre = "Jazz"),
                track("d", year = 2000, genre = "Rock"),
            )

        val plan = planBulkMetadata(tracks, 2000, "Rock", protect = true, includeLocked = false)
        val byTrack = plan.updates.associateBy { it.trackId }
        assertEquals(setOf("a", "b", "c"), byTrack.keys)
        assertEquals(2000, byTrack.getValue("a").year)
        assertEquals("Rock", byTrack.getValue("a").genre)
        assertEquals(0, byTrack.getValue("b").year)
        assertEquals("Rock", byTrack.getValue("b").genre)
        assertEquals("Jazz", byTrack.getValue("c").genre)
        assertEquals(2, plan.lockedSkipped)

        val forced = planBulkMetadata(tracks, 2000, "Rock", protect = false, includeLocked = true)
        assertEquals(setOf("a", "b", "c"), forced.updates.associateBy { it.trackId }.keys)
        assertEquals(0, forced.lockedSkipped)
        assertEquals(false, forced.updates.first { it.trackId == "b" }.protect)
    }

    @Test
    fun bulkPlanCanClearAFieldWithoutTouchingTheOther() {
        val only = track("a", year = 1999, genre = "Rock")
        val plan = planBulkMetadata(listOf(only), year = null, genre = "", protect = true, includeLocked = false)
        val update = plan.updates.single()
        assertEquals(1999, update.year)
        assertEquals("", update.genre)
    }
}
