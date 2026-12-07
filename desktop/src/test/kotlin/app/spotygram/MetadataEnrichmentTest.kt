package app.spotygram

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataEnrichmentTest {
    private class FakeRemote(
        private val albumLookup: suspend (String, String) -> RemoteMatch? = { _, _ -> null },
        private val trackLookup:
            suspend (String, String, String, Long) -> RemoteMatch? =
            { _, _, _, _ -> null },
    ) : MetadataRemote {
        val albumCalls = mutableListOf<Pair<String, String>>()
        val trackCalls = mutableListOf<Triple<String, String, String>>()

        override suspend fun lookupAlbum(
            artist: String,
            title: String,
            providers: Set<MetadataProvider>,
        ): RemoteMatch? {
            albumCalls += artist to title
            return albumLookup(artist, title)
        }

        override suspend fun lookupTrack(
            artist: String,
            title: String,
            album: String,
            durationMs: Long,
            providers: Set<MetadataProvider>,
        ): RemoteMatch? {
            trackCalls += Triple(artist, title, album)
            return trackLookup(artist, title, album, durationMs)
        }
    }

    private fun match(
        provider: MetadataProvider = MetadataProvider.ITUNES,
        year: Int = 2001,
        genre: String = "Electronic",
        confidence: Float = 0.95f,
        title: String = "One More Time",
        artist: String = "Daft Punk",
        album: String = "Discovery",
    ) = RemoteMatch(provider, year, genre, confidence, title, artist, album)

    private fun track(
        id: String,
        title: String = "One More Time",
        artist: String = "Daft Punk",
        year: Int = 0,
        genre: String = "",
        yearLocked: Boolean = false,
        genreLocked: Boolean = false,
        duration: Int = 320,
    ) = Track(
        id = id,
        chatId = 0,
        messageId = id.hashCode().toLong(),
        fileId = id.hashCode(),
        title = title,
        artist = artist,
        duration = duration,
        size = 0,
        source = "Source",
        date = 0,
        year = year,
        genre = genre,
        yearLocked = yearLocked,
        genreLocked = genreLocked,
    )

    private fun album(id: String, tracks: List<String>) =
        Album(
            id = id,
            title = "Discovery",
            artist = "Daft Punk",
            tracks = tracks,
            createdAt = 0,
            updatedAt = 0,
        )

    @Test
    fun albumLookupFillsAllEmptyTracksOnce() = runBlocking {
        val empty = track("a")
        val other = track("b", title = "Aerodynamic")
        val existing = track("c", year = 1980, genre = "Pop")
        val remote =
            FakeRemote(albumLookup = { _, _ -> match() })
        val progress = mutableListOf<Pair<Int, Int>>()
        val preview =
            MetadataEnrichment(remote)
                .preview(
                    listOf(empty, other, existing),
                    listOf(album("album", listOf("a", "b", "c"))),
                    setOf(MetadataProvider.ITUNES),
                ) { done, total -> progress += done to total }

        assertEquals(1, remote.albumCalls.size)
        assertTrue(remote.trackCalls.isEmpty())
        assertEquals(listOf("a", "b"), preview.fill.candidates.map { it.trackId })
        preview.fill.candidates.forEach { candidate ->
            assertEquals(2001, candidate.year)
            assertEquals(METADATA_SOURCE_ITUNES, candidate.yearSource)
            assertEquals("Electronic", candidate.genre)
            assertEquals(METADATA_SOURCE_ITUNES, candidate.genreSource)
        }
        assertEquals(4, preview.fill.yearCount + preview.fill.genreCount)
        assertEquals(mapOf(METADATA_SOURCE_ITUNES to 4), preview.providerCounts)
        assertEquals(0, preview.ambiguous)
        assertEquals(0, preview.noMatch)
        assertEquals(0, preview.errors)
        assertEquals(2, preview.examples.size)
        assertTrue(preview.examples.all { it.provider == METADATA_SOURCE_ITUNES })
        assertEquals(2, progress.last().second)
        assertEquals(2, progress.last().first)
    }

    @Test
    fun tracksWithoutAlbumUseTrackLookup() = runBlocking {
        val only = track("a")
        val remote =
            FakeRemote(
                trackLookup = { _, _, _, _ ->
                    match(provider = MetadataProvider.DEEZER, year = 1999, genre = "Rock")
                }
            )
        val preview =
            MetadataEnrichment(remote)
                .preview(
                    listOf(only),
                    emptyList(),
                    setOf(MetadataProvider.DEEZER),
                )

        assertTrue(remote.albumCalls.isEmpty())
        assertEquals(1, remote.trackCalls.size)
        val candidate = preview.fill.candidates.single()
        assertEquals(1999, candidate.year)
        assertEquals(METADATA_SOURCE_DEEZER, candidate.yearSource)
        assertEquals("Rock", candidate.genre)
        assertEquals(METADATA_SOURCE_DEEZER, candidate.genreSource)
        assertEquals(mapOf(METADATA_SOURCE_DEEZER to 2), preview.providerCounts)
        assertEquals(0, preview.ambiguous)
        assertEquals(0, preview.noMatch)
    }

    @Test
    fun onlyEmptyUnlockedFieldsAreFilled() = runBlocking {
        val untouched = track("a", year = 1980, genre = "Pop")
        val lockedYear = track("b", yearLocked = true)
        val lockedGenre = track("c", genre = "Jazz", genreLocked = true)
        val allLocked = track("d", yearLocked = true, genreLocked = true)
        val remote =
            FakeRemote(
                trackLookup = { _, _, _, _ ->
                    match(provider = MetadataProvider.MUSICBRAINZ, year = 2001, genre = "Rock")
                }
            )
        val preview =
            MetadataEnrichment(remote)
                .preview(
                    listOf(untouched, lockedYear, lockedGenre, allLocked),
                    emptyList(),
                    setOf(MetadataProvider.MUSICBRAINZ),
                )

        val byTrack = preview.fill.candidates.associateBy { it.trackId }
        assertNull(byTrack["a"])
        assertNull(byTrack["d"])
        assertEquals(0, byTrack.getValue("b").year)
        assertEquals("", byTrack.getValue("b").yearSource)
        assertEquals("Rock", byTrack.getValue("b").genre)
        assertEquals(METADATA_SOURCE_MUSICBRAINZ, byTrack.getValue("b").genreSource)
        assertEquals(2001, byTrack.getValue("c").year)
        assertEquals(METADATA_SOURCE_MUSICBRAINZ, byTrack.getValue("c").yearSource)
        assertEquals("", byTrack.getValue("c").genre)
        assertEquals("", byTrack.getValue("c").genreSource)
        assertEquals(3, preview.fill.lockedSkipped)
        assertEquals(2, remote.trackCalls.size)
    }

    @Test
    fun ambiguousAndMissingLookupsAreCountedButNotWritten() = runBlocking {
        val inAlbum = track("a")
        val withoutAlbum = track("b", title = "Aerodynamic")
        val remote =
            FakeRemote(
                albumLookup = { _, _ -> match(confidence = 0.6f) },
                trackLookup = { _, _, _, _ -> null },
            )
        val preview =
            MetadataEnrichment(remote)
                .preview(
                    listOf(inAlbum, withoutAlbum),
                    listOf(album("album", listOf("a"))),
                    setOf(MetadataProvider.ITUNES),
                )

        assertTrue(preview.fill.candidates.isEmpty())
        assertEquals(1, preview.ambiguous)
        assertEquals(1, preview.noMatch)
        assertEquals(0, preview.errors)
        assertEquals(1, remote.albumCalls.size)
        assertEquals(2, remote.trackCalls.size)
    }

    @Test
    fun albumYearAndTrackGenreCanComeFromDifferentProviders() = runBlocking {
        val only = track("a")
        val remote =
            FakeRemote(
                albumLookup = { _, _ ->
                    match(provider = MetadataProvider.ITUNES, year = 2001, genre = "")
                },
                trackLookup = { _, _, _, _ ->
                    match(provider = MetadataProvider.DEEZER, year = 1999, genre = "Rock")
                },
            )
        val preview =
            MetadataEnrichment(remote)
                .preview(
                    listOf(only),
                    listOf(album("album", listOf("a"))),
                    setOf(MetadataProvider.ITUNES, MetadataProvider.DEEZER),
                )

        val candidate = preview.fill.candidates.single()
        assertEquals(2001, candidate.year)
        assertEquals(METADATA_SOURCE_ITUNES, candidate.yearSource)
        assertEquals("Rock", candidate.genre)
        assertEquals(METADATA_SOURCE_DEEZER, candidate.genreSource)
        assertEquals(
            mapOf(METADATA_SOURCE_ITUNES to 1, METADATA_SOURCE_DEEZER to 1),
            preview.providerCounts,
        )
        assertEquals(METADATA_SOURCE_DEEZER, preview.examples.single().provider)
    }

    @Test
    fun lookupErrorsAreCountedAndDoNotAbort() = runBlocking {
        val inAlbum = track("a")
        val withoutAlbum = track("b", title = "Aerodynamic")
        val remote =
            FakeRemote(
                albumLookup = { _, _ -> error("album failed") },
                trackLookup = { _, _, _, _ -> error("track failed") },
            )
        val preview =
            MetadataEnrichment(remote)
                .preview(
                    listOf(inAlbum, withoutAlbum),
                    listOf(album("album", listOf("a"))),
                    setOf(MetadataProvider.ITUNES),
                )

        assertTrue(preview.fill.candidates.isEmpty())
        assertEquals(3, preview.errors)
        assertEquals(0, preview.ambiguous)
        assertEquals(0, preview.noMatch)
    }

    @Test
    fun progressIsBoundedAndFinishesAtTotal() = runBlocking {
        val first = track("a")
        val second = track("b", title = "Aerodynamic")
        val third = track("c", title = "Digital Love")
        val remote =
            FakeRemote(
                albumLookup = { _, _ -> match() },
                trackLookup = { _, _, _, _ -> match() },
            )
        val progress = mutableListOf<Pair<Int, Int>>()
        MetadataEnrichment(remote)
            .preview(
                listOf(first, second, third),
                listOf(album("album", listOf("a", "b"))),
                setOf(MetadataProvider.ITUNES),
            ) { done, total -> progress += done to total }

        assertEquals(3, progress.last().first)
        assertEquals(3, progress.last().second)
        assertTrue(progress.all { it.first <= it.second })
        assertTrue(progress.all { it.second == 3 })
    }

    @Test
    fun cancellationPropagatesFromRemote() {
        val only = track("a")
        val remote =
            FakeRemote(
                albumLookup = { _, _ -> throw CancellationException("cancelled") },
            )
        assertThrows(CancellationException::class.java) {
            runBlocking {
                MetadataEnrichment(remote)
                    .preview(
                        listOf(only),
                        listOf(album("album", listOf("a"))),
                        setOf(MetadataProvider.ITUNES),
                    )
            }
        }
    }

    @Test
    fun emptyProviderSelectionDoesNothing() = runBlocking {
        val remote = FakeRemote()
        val preview =
            MetadataEnrichment(remote)
                .preview(
                    listOf(track("a")),
                    listOf(album("album", listOf("a"))),
                    emptySet(),
                )

        assertTrue(preview.fill.candidates.isEmpty())
        assertTrue(remote.albumCalls.isEmpty())
        assertTrue(remote.trackCalls.isEmpty())
        assertEquals(0, preview.noMatch)
    }
}
