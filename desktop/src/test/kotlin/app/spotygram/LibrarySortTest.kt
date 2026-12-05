package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test

class LibrarySortTest {
    private fun track(
        id: String,
        title: String = "Track $id",
        artist: String = "",
        duration: Int = 100,
        source: String = "GinjMusic",
        date: Long = 0,
    ) = Track(
        id = id,
        chatId = 1,
        messageId = id.hashCode().toLong(),
        fileId = 0,
        title = title,
        artist = artist,
        duration = duration,
        size = 1_000,
        source = source,
        date = date,
    )

    private fun album(
        id: String,
        title: String = "Album $id",
        year: String = "",
        tracks: List<String> = emptyList(),
        createdAt: Long = 0,
    ) = Album(
        id = id,
        title = title,
        artist = "Artist $id",
        year = year,
        tracks = tracks,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    private fun playlist(
        id: Long,
        name: String,
        tracks: List<String> = emptyList(),
        createdAt: Long = 0L,
        updatedAt: Long = 0L,
    ) = Playlist(id = id, name = name, tracks = tracks, createdAt = createdAt, updatedAt = updatedAt)

    private fun artist(
        key: String,
        name: String = key,
        trackCount: Int = 0,
        albumCount: Int = 0,
        unknown: Boolean = false,
    ) = ArtistProfile(
        key = key,
        name = name,
        tracks = (1..trackCount).map { track("$key-$it", artist = name) },
        albums = (1..albumCount).map { album("$key-album-$it") },
        sources = emptyList(),
        unknown = unknown,
    )

    private fun source(id: Long, title: String) =
        Source(id = id, title = title, profile = true)

    private fun ids(items: List<Track>) = items.map { it.id }
    private fun albumIds(items: List<Album>) = items.map { it.id }
    private fun playlistIds(items: List<Playlist>) = items.map { it.id }
    private fun artistKeys(items: List<ArtistProfile>) = items.map { it.key }
    private fun sourceIds(items: List<Source>) = items.map { it.id }

    @Test
    fun sortSpecRoundTripsAndDecodesCaseInsensitively() {
        val spec = SortSpec(SortField.YEAR, SortDirection.DESC)
        assertEquals("YEAR:DESC", spec.encode())
        assertEquals(spec, SortSpec.decode(spec.encode()))

        assertEquals(
            SortSpec(SortField.TITLE, SortDirection.ASC),
            SortSpec.decode("title:asc"),
        )
        assertEquals(
            SortSpec(SortField.YEAR, SortDirection.DESC),
            SortSpec.decode("  year:desc  "),
        )
    }

    @Test
    fun sortSpecRejectsInvalidInput() {
        assertNull(SortSpec.decode(null))
        assertNull(SortSpec.decode(""))
        assertNull(SortSpec.decode("TITLE"))
        assertNull(SortSpec.decode("TITLE:SIDEWAYS"))
        assertNull(SortSpec.decode("X:ASC"))
    }

    @Test
    fun customKeepsInputOrderAndReturnsANewList() {
        val tracks = listOf(track("t1"), track("t2"), track("t3"))
        val sortedTracks = LibrarySort.tracks(tracks, SortSpec(SortField.CUSTOM))
        assertEquals(listOf("t1", "t2", "t3"), ids(sortedTracks))
        assertNotSame(tracks, sortedTracks)

        val albums = listOf(album("a1"), album("a2"), album("a3"))
        val sortedAlbums = LibrarySort.albums(albums, SortSpec(SortField.CUSTOM))
        assertEquals(listOf("a1", "a2", "a3"), albumIds(sortedAlbums))
        assertNotSame(albums, sortedAlbums)
    }

    @Test
    fun trackTitleSortsCaseInsensitivelyInBothDirections() {
        val items = listOf(track("b", title = "beta"), track("a", title = "Alpha"), track("g", title = "gamma"))

        assertEquals(
            listOf("a", "b", "g"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.TITLE, SortDirection.ASC))),
        )
        assertEquals(
            listOf("g", "b", "a"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.TITLE, SortDirection.DESC))),
        )
    }

    @Test
    fun trackArtistKeepsBlankArtistLastInBothDirections() {
        val items =
            listOf(
                track("z", artist = "Zeta"),
                track("blank", artist = ""),
                track("a", artist = "Alpha"),
            )

        assertEquals(
            listOf("a", "z", "blank"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.ARTIST, SortDirection.ASC))),
        )
        assertEquals(
            listOf("z", "a", "blank"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.ARTIST, SortDirection.DESC))),
        )
    }

    @Test
    fun trackDateAddedSortsByNumericDateDescending() {
        val items =
            listOf(
                track("d1", date = 1),
                track("d2", date = 3),
                track("d3", date = 2),
            )

        assertEquals(
            listOf("d2", "d3", "d1"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.DATE_ADDED, SortDirection.DESC))),
        )
    }

    @Test
    fun trackDurationSortsAscending() {
        val items =
            listOf(
                track("slow", duration = 300),
                track("fast", duration = 100),
                track("mid", duration = 200),
            )

        assertEquals(
            listOf("fast", "mid", "slow"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.DURATION, SortDirection.ASC))),
        )
    }

    @Test
    fun trackSourceSortsBySource() {
        val items =
            listOf(
                track("z", source = "Zed"),
                track("a", source = "Archive"),
                track("g", source = "GinjMusic"),
            )

        assertEquals(
            listOf("a", "g", "z"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.SOURCE, SortDirection.ASC))),
        )
    }

    @Test
    fun albumYearSortsNumericallyWithBlankAndUnparseableLast() {
        val items =
            listOf(
                album("thousand", title = "Thousand", year = "1000"),
                album("nine", title = "Nine", year = "999"),
                album("blank", title = "Blank", year = ""),
                album("bad", title = "Bad", year = "not-a-year"),
            )

        assertEquals(
            listOf("nine", "thousand", "bad", "blank"),
            albumIds(LibrarySort.albums(items, SortSpec(SortField.YEAR, SortDirection.ASC))),
        )
        assertEquals(
            listOf("thousand", "nine", "bad", "blank"),
            albumIds(LibrarySort.albums(items, SortSpec(SortField.YEAR, SortDirection.DESC))),
        )
    }

    @Test
    fun albumTrackCountUsesCountsMapAndFallsBackToTracks() {
        val items =
            listOf(
                album("a", title = "A", tracks = listOf("t1", "t2")),
                album("b", title = "B", tracks = listOf("t3")),
                album("c", title = "C", tracks = listOf("t4", "t5", "t6")),
            )
        val counts = mapOf("a" to 5, "b" to 0)

        assertEquals(
            listOf("b", "c", "a"),
            albumIds(LibrarySort.albums(items, SortSpec(SortField.TRACK_COUNT, SortDirection.ASC), counts)),
        )
        assertEquals(
            listOf("a", "c", "b"),
            albumIds(LibrarySort.albums(items, SortSpec(SortField.TRACK_COUNT, SortDirection.DESC), counts)),
        )
    }

    @Test
    fun playlistTitleAndTrackCountSort() {
        val items =
            listOf(
                playlist(1, "Beta", listOf("x")),
                playlist(2, "alpha", listOf("y", "z")),
            )
        val counts = mapOf(1L to 3, 2L to 1)

        assertEquals(
            listOf(2L, 1L),
            playlistIds(LibrarySort.playlists(items, SortSpec(SortField.TITLE, SortDirection.ASC))),
        )
        assertEquals(
            listOf(2L, 1L),
            playlistIds(
                LibrarySort.playlists(items, SortSpec(SortField.TRACK_COUNT, SortDirection.ASC), counts)
            ),
        )
        assertEquals(
            listOf(1L, 2L),
            playlistIds(
                LibrarySort.playlists(items, SortSpec(SortField.TRACK_COUNT, SortDirection.DESC), counts)
            ),
        )
    }

    @Test
    fun playlistsSortByCreationDateAscAndDesc() {
        val items =
            listOf(
                playlist(3000, "High", createdAt = 3000),
                playlist(1000, "Low", createdAt = 1000),
                playlist(2000, "Mid", createdAt = 2000),
            )

        assertEquals(
            listOf(1000L, 2000L, 3000L),
            playlistIds(LibrarySort.playlists(items, SortSpec(SortField.DATE_ADDED, SortDirection.ASC))),
        )
        assertEquals(
            listOf(3000L, 2000L, 1000L),
            playlistIds(LibrarySort.playlists(items, SortSpec(SortField.DATE_ADDED, SortDirection.DESC))),
        )
    }

    @Test
    fun playlistsSortByLastUpdateAscAndDesc() {
        val items =
            listOf(
                playlist(2000, "Mid", updatedAt = 2000),
                playlist(3000, "High", updatedAt = 3000),
                playlist(1000, "Low", updatedAt = 1000),
            )

        assertEquals(
            listOf(1000L, 2000L, 3000L),
            playlistIds(LibrarySort.playlists(items, SortSpec(SortField.DATE_UPDATED, SortDirection.ASC))),
        )
        assertEquals(
            listOf(3000L, 2000L, 1000L),
            playlistIds(LibrarySort.playlists(items, SortSpec(SortField.DATE_UPDATED, SortDirection.DESC))),
        )
    }

    @Test
    fun tracksSortByAlbumAndMissingAlbumLast() {
        val items = listOf(track("a"), track("b"), track("c"))
        val albums = mapOf("a" to "Beta", "b" to "Alpha", "c" to null)

        assertEquals(
            listOf("b", "a", "c"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.ALBUM, SortDirection.ASC)) { albums[it.id] }),
        )
        assertEquals(
            listOf("a", "b", "c"),
            ids(LibrarySort.tracks(items, SortSpec(SortField.ALBUM, SortDirection.DESC)) { albums[it.id] }),
        )
    }

    @Test
    fun artistTitleSortsNamesAndKeepsUnknownLast() {
        val items =
            listOf(
                artist("zeta", name = "Zeta"),
                artist("alpha", name = "Alpha"),
                artist("unknown", name = "Aaa", unknown = true),
            )

        assertEquals(
            listOf("alpha", "zeta", "unknown"),
            artistKeys(LibrarySort.artists(items, SortSpec(SortField.TITLE, SortDirection.ASC))),
        )
        assertEquals(
            listOf("zeta", "alpha", "unknown"),
            artistKeys(LibrarySort.artists(items, SortSpec(SortField.TITLE, SortDirection.DESC))),
        )
    }

    @Test
    fun artistAlbumAndTrackCountsSort() {
        val items =
            listOf(
                artist("alpha", name = "Alpha", trackCount = 2, albumCount = 1),
                artist("zeta", name = "Zeta", trackCount = 1, albumCount = 2),
                artist("unknown", name = "", trackCount = 3, albumCount = 3, unknown = true),
            )

        assertEquals(
            listOf("alpha", "zeta", "unknown"),
            artistKeys(LibrarySort.artists(items, SortSpec(SortField.ALBUM_COUNT, SortDirection.ASC))),
        )
        assertEquals(
            listOf("unknown", "zeta", "alpha"),
            artistKeys(LibrarySort.artists(items, SortSpec(SortField.ALBUM_COUNT, SortDirection.DESC))),
        )
        assertEquals(
            listOf("zeta", "alpha", "unknown"),
            artistKeys(LibrarySort.artists(items, SortSpec(SortField.TRACK_COUNT, SortDirection.ASC))),
        )
        assertEquals(
            listOf("unknown", "alpha", "zeta"),
            artistKeys(LibrarySort.artists(items, SortSpec(SortField.TRACK_COUNT, SortDirection.DESC))),
        )
    }

    @Test
    fun sourceTitleAndTrackCountSort() {
        val items =
            listOf(
                source(1, "Beta"),
                source(2, "alpha"),
            )
        val counts = mapOf(1L to 3, 2L to 1)

        assertEquals(
            listOf(2L, 1L),
            sourceIds(LibrarySort.sources(items, SortSpec(SortField.TITLE, SortDirection.ASC))),
        )
        assertEquals(
            listOf(2L, 1L),
            sourceIds(
                LibrarySort.sources(items, SortSpec(SortField.TRACK_COUNT, SortDirection.ASC), counts)
            ),
        )
        assertEquals(
            listOf(1L, 2L),
            sourceIds(
                LibrarySort.sources(items, SortSpec(SortField.TRACK_COUNT, SortDirection.DESC), counts)
            ),
        )
    }

    @Test
    fun sortPrefsWriteReadDefaultsAndKeys() {
        val prefs = FakePreferences()
        val albums = "albums"
        val spec = SortSpec(SortField.DATE_ADDED, SortDirection.DESC)
        val fallback = SortSpec(SortField.TITLE, SortDirection.ASC)

        assertEquals("sort:albums", SortPrefs.key(albums))
        assertEquals(fallback, SortPrefs.read(prefs, albums, fallback))

        SortPrefs.write(prefs, albums, spec)
        assertEquals(spec, SortPrefs.read(prefs, albums, fallback))

        prefs.edit().putString(SortPrefs.key(albums), "garbage").apply()
        assertEquals(fallback, SortPrefs.read(prefs, albums, fallback))
    }

    private class FakePreferences : Preferences {
        private val values = mutableMapOf<String, Any?>()

        override fun contains(key: String): Boolean = values.containsKey(key)

        override fun getString(key: String, default: String?): String? =
            values[key] as? String ?: default

        override fun getBoolean(key: String, default: Boolean): Boolean =
            values[key] as? Boolean ?: default

        override fun getInt(key: String, default: Int): Int = values[key] as? Int ?: default

        override fun getLong(key: String, default: Long): Long = values[key] as? Long ?: default

        override fun getFloat(key: String, default: Float): Float = values[key] as? Float ?: default

        override fun edit(): Preferences.Editor = Editor()

        private inner class Editor : Preferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String, value: String?): Preferences.Editor {
                pending[key] = value
                removed.remove(key)
                return this
            }

            override fun putBoolean(key: String, value: Boolean): Preferences.Editor {
                pending[key] = value
                removed.remove(key)
                return this
            }

            override fun putInt(key: String, value: Int): Preferences.Editor {
                pending[key] = value
                removed.remove(key)
                return this
            }

            override fun putLong(key: String, value: Long): Preferences.Editor {
                pending[key] = value
                removed.remove(key)
                return this
            }

            override fun putFloat(key: String, value: Float): Preferences.Editor {
                pending[key] = value
                removed.remove(key)
                return this
            }

            override fun remove(key: String): Preferences.Editor {
                pending.remove(key)
                removed.add(key)
                return this
            }

            override fun clear(): Preferences.Editor {
                clearAll = true
                pending.clear()
                removed.clear()
                return this
            }

            override fun commit(): Boolean {
                if (clearAll) {
                    values.clear()
                    clearAll = false
                }
                removed.forEach { values.remove(it) }
                removed.clear()
                values.putAll(pending)
                pending.clear()
                return true
            }

            override fun apply() {
                commit()
            }
        }
    }
}
