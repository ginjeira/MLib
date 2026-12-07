package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartLibraryTest {
    private fun track(
        id: String,
        title: String = "Song $id",
        artist: String = "Artist",
        year: Int = 0,
        genre: String = "",
        duration: Int = 180,
        available: Boolean = true,
        path: String = "",
        size: Long = 1_000,
    ) = Track(
        id = id,
        chatId = 1,
        messageId = id.hashCode().toLong(),
        fileId = 0,
        title = title,
        artist = artist,
        duration = duration,
        size = size,
        source = "Source",
        date = 1,
        path = path,
        available = available,
        year = year,
        genre = genre,
    )

    private fun album(
        id: String,
        title: String = "Album $id",
        year: String = "",
        genre: String = "",
        tracks: List<String>,
    ) = Album(
        id = id,
        title = title,
        artist = "Artist",
        year = year,
        genre = genre,
        createdAt = 1,
        updatedAt = 1,
        tracks = tracks,
    )

    @Test
    fun browseTracksKeepsOnlyPlayableTracks() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("remote"),
                        track("unavailable", available = false),
                        track("local", available = false, path = "/tmp/local.mp3"),
                    )
            )

        assertEquals(listOf("remote", "local"), state.browseTracks(false).map { it.id })
    }

    @Test
    fun browseTracksCollapsesDuplicatesWhenRequested() {
        val first = track("first", title = "Same", size = 5_000)
        val second = track("second", title = "Same", size = 5_000)
        val state = LibraryState(tracks = listOf(first, second))

        assertEquals(2, state.browseTracks(false).size)
        assertEquals(1, state.browseTracks(true).size)
    }

    @Test
    fun decadeOptionsCoverBoundariesAndUnknownLast() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("a", year = 1980),
                        track("b", year = 1989),
                        track("c", year = 1990),
                        track("d", year = 0),
                    )
            )

        val options = state.decades(false)
        assertEquals(listOf("1990", "1980", ""), options.map { it.value })
        assertEquals(listOf(1, 2, 1), options.map { it.count })
        assertEquals(
            listOf("a", "b"),
            state.tracksFor(FacetPath(listOf(FacetFilter.Decade(1980))), false).map { it.id },
        )
        assertEquals(
            listOf("d"),
            state.tracksFor(FacetPath(listOf(FacetFilter.Decade(0))), false).map { it.id },
        )
    }

    @Test
    fun decadeOptionsSumDuration() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("a", year = 1985, duration = 180),
                        track("b", year = 1987, duration = 200),
                    )
            )

        val option = state.decades(false).single()
        assertEquals(2, option.count)
        assertEquals(380_000L, option.durationMs)
    }

    @Test
    fun multiGenreTracksAppearUnderEveryToken() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("a", genre = "Rock; Pop", duration = 100),
                        track("b", genre = "Rock", duration = 200),
                        track("c", genre = ""),
                    )
            )

        val genres = state.genres(FacetPath(), false)
        assertEquals(listOf("Pop", "Rock", ""), genres.map { it.value })
        assertEquals(listOf(1, 2, 1), genres.map { it.count })
        assertEquals(300_000L, genres.first { it.value == "Rock" }.durationMs)
        assertEquals(
            listOf("a"),
            state.tracksFor(FacetPath(listOf(FacetFilter.Genre("Pop"))), false).map { it.id },
        )
        assertEquals(
            listOf("c"),
            state.tracksFor(FacetPath(listOf(FacetFilter.Genre(""))), false).map { it.id },
        )
    }

    @Test
    fun artistOptionsNormalizeNamesAndKeepADisplayLabel() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("a", artist = "Daft  Punk"),
                        track("b", artist = " daft punk "),
                        track("c", artist = "AIR"),
                        track("d", artist = ""),
                    )
            )

        val artists = state.artists(FacetPath(), false)
        val daft = artists.first { it.value == "daft punk" }
        assertEquals(2, daft.count)
        assertEquals("Daft  Punk", daft.label)
        assertEquals("", artists.last().value)
        assertEquals("", artists.last().label)
        assertEquals(
            listOf("a", "b"),
            state.tracksFor(FacetPath(listOf(FacetFilter.Artist("daft punk"))), false).map { it.id },
        )
    }

    @Test
    fun albumOptionsAndFiltersUseAlbumMembership() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("a", genre = "Rock"),
                        track("b", genre = "Pop"),
                        track("c", genre = "Rock"),
                    ),
                albums =
                    listOf(
                        album("one", title = "One", tracks = listOf("a", "b")),
                        album("two", title = "Two", tracks = listOf("c")),
                    ),
            )

        val albums = state.albums(FacetPath(), false)
        assertEquals(listOf("one", "two"), albums.map { it.value })
        assertEquals(listOf(2, 1), albums.map { it.count })
        assertEquals(
            listOf("a", "b"),
            state.tracksFor(FacetPath(listOf(FacetFilter.Album("one"))), false).map { it.id },
        )
        assertEquals(
            listOf("one", "two"),
            state
                .albums(FacetPath(listOf(FacetFilter.Genre("Rock"))), false)
                .map { it.value },
        )
        assertEquals(
            listOf("one"),
            state
                .albums(FacetPath(listOf(FacetFilter.Genre("Pop"))), false)
                .map { it.value },
        )
    }

    @Test
    fun blankAlbumFilterMatchesTracksOutsideEveryAlbum() {
        val state =
            LibraryState(
                tracks = listOf(track("a"), track("b")),
                albums = listOf(album("one", tracks = listOf("a"))),
            )

        assertEquals(
            listOf("b"),
            state.tracksFor(FacetPath(listOf(FacetFilter.Album(""))), false).map { it.id },
        )
    }

    @Test
    fun albumMetadataIsTheFallbackForDecadesGenresAndNeedsMetadata() {
        val needs = track("needs", title = "B", year = 0, genre = "")
        val covered = track("covered", title = "A", year = 0, genre = "")
        val state =
            LibraryState(
                tracks = listOf(needs, covered),
                albums = listOf(album("one", year = "1985", genre = "Rock", tracks = listOf("covered"))),
            )

        assertEquals(listOf("needs"), state.needsMetadata(false).map { it.id })
        assertEquals(
            listOf("covered"),
            state.tracksFor(FacetPath(listOf(FacetFilter.Decade(1980))), false).map { it.id },
        )
        assertTrue(state.genres(FacetPath(), false).any { it.value == "Rock" && it.count == 1 })
    }

    @Test
    fun needsMetadataRequiresBothFieldsToBeMissing() {
        val state =
            LibraryState(
                tracks =
                    listOf(
                        track("year", year = 1990),
                        track("genre", genre = "Rock"),
                        track("none"),
                    )
            )

        assertEquals(listOf("none"), state.needsMetadata(false).map { it.id })
    }

    @Test
    fun hideDuplicatesAlsoCollapsesOptionCounts() {
        val first = track("first", title = "Same", genre = "Rock", size = 5_000)
        val second = track("second", title = "Same", genre = "Rock", size = 5_000)
        val state = LibraryState(tracks = listOf(first, second))

        assertEquals(2, state.genres(FacetPath(), false).single().count)
        assertEquals(1, state.genres(FacetPath(), true).single().count)
        assertEquals(1, state.tracksFor(FacetPath(), true).size)
    }
}
