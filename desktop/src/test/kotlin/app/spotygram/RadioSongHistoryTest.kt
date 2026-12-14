package app.spotygram

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioSongHistoryTest {
    @Test
    fun radioSongKeyNormalizesSanitizesCapsAndRejectsBlankTitle() {
        assertEquals(
            "a:the artist|t:song",
            radioSongKey("  The  Artist ", "Song (feat. Guest)"),
        )
        assertEquals("a:beyonce|t:halo", radioSongKey("Beyoncé", "HALO"))
        assertEquals("a:|t:bare title", radioSongKey("", "Bare Title"))
        assertEquals("", radioSongKey("Artist", "   "))
        assertEquals("", radioSongKey("Artist", "---"))
        val longArtist = "a".repeat(1000)
        val longTitle = "t".repeat(1000)
        val key = radioSongKey(longArtist, longTitle)
        assertEquals("a:${"a".repeat(400)}|t:${"t".repeat(400)}", key)
        assertEquals(
            "a:clean|t:title",
            radioSongKey(" Cl\u0000ean\n ", "Ti\u0000tle\r\n"),
        )
        val unicodeArtist = "u".repeat(1000)
        val unicodeTitle = "t".repeat(1000)
        assertEquals(
            "a:${"u".repeat(400)}|t:${"t".repeat(400)}",
            radioSongKey(unicodeArtist, unicodeTitle),
        )
    }

    @Test
    fun radioSongKeyAndNormalizerSupportCyrillicCjkAndGreek() {
        assertEquals(
            "a:кино|t:звезда по имени солнце",
            radioSongKey("Кино", "Звезда по имени Солнце"),
        )
        assertEquals("a:周杰伦|t:晴天", radioSongKey("周杰伦", "晴天"))
        assertEquals("a:米津玄師|t:lemon", radioSongKey("米津玄師", "Lemon"))
        assertEquals("a:παπαριζου|t:ενα", radioSongKey("Παπαρίζου", "Ένα"))
        assertEquals(
            "a:the artist|t:song",
            radioSongKey("  The  Artist ", "Song (feat. Guest)"),
        )
        assertEquals("a:beyonce|t:halo", radioSongKey("Beyoncé", "HALO"))
        assertEquals("кино", radioSongNormalizeText("  КИНО  "))
        assertEquals("晴天", radioSongNormalizeText("晴天", maxChars = 400))
        assertEquals("ενα", radioSongNormalizeText("Ένα"))
    }

    @Test
    fun adAndPlaceholderGuardIsNarrowAndHistoryOnly() {
        assertTrue(isRadioHistoryAdOrPlaceholder("Unknown", "Song"))
        assertTrue(isRadioHistoryAdOrPlaceholder("Publicidade", "Song"))
        assertTrue(isRadioHistoryAdOrPlaceholder("Artist", "Publicidade - Break"))
        assertTrue(isRadioHistoryAdOrPlaceholder("Artist", "Anúncio: Café"))
        assertTrue(isRadioHistoryAdOrPlaceholder("Artist", "Advertisement break"))
        assertTrue(isRadioHistoryAdOrPlaceholder("Artist", "Commercial break"))
        assertTrue(isRadioHistoryAdOrPlaceholder("Artist", "Spot - Sale"))
        assertTrue(isRadioHistoryAdOrPlaceholder("Artist", "   "))
        assertFalse(isRadioHistoryAdOrPlaceholder("Artist", "Spotify Song"))
        assertFalse(isRadioHistoryAdOrPlaceholder("", "Normal Title"))
        assertFalse(isRadioHistoryAdOrPlaceholder("The Artist", "Song"))
    }

    @Test
    fun recordDedupesWindowAndUpdatesMetadataAfterThirtyMinutes() {
        val root = Files.createTempDirectory("mlib-radio-history").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            val start = 1_000_000L
            assertTrue(store.record("u1", "Station", "Artist", "Song", start))
            val first = store.history().single()
            assertEquals(1_000_000L, first.firstSeenAt)
            assertEquals(1_000_000L, first.lastSeenAt)
            assertEquals(1, first.seenCount)
            assertEquals("a:artist|t:song", first.songKey)

            // 29 minutes later: ignored and last_seen_at is not refreshed.
            assertFalse(
                store.record(
                    "u1",
                    "Renamed",
                    "ARTIST",
                    "song",
                    start + 29 * 60 * 1000L,
                )
            )
            val unchanged = store.history().single()
            assertEquals(start, unchanged.lastSeenAt)
            assertEquals(1, unchanged.seenCount)
            assertEquals("Station", unchanged.stationName)

            // A backwards timestamp never duplicates or rewinds last_seen_at.
            assertFalse(store.record("u1", "Station", "Artist", "Song", start - 10 * 60 * 1000L))
            val rewound = store.history().single()
            assertEquals(start, rewound.lastSeenAt)
            assertEquals(start, rewound.firstSeenAt)
            assertEquals(1, rewound.seenCount)
            assertEquals("Station", rewound.stationName)

            // Exactly 30 minutes later: refresh and increment seen_count.
            val second = start + 30 * 60 * 1000L
            assertTrue(store.record("u1", "Renamed", "ARTIST", "song", second))
            val updated = store.history().single()
            assertEquals(start, updated.firstSeenAt)
            assertEquals(second, updated.lastSeenAt)
            assertEquals(2, updated.seenCount)
            assertEquals("Renamed", updated.stationName)
            assertEquals("ARTIST", updated.artist)
            assertEquals("song", updated.title)

            // Same song on another station is a separate row.
            assertTrue(store.record("u2", "Other", "Artist", "Song", second))
            assertEquals(2, store.count())
            assertEquals(setOf("u1", "u2"), store.history().map { it.stationUuid }.toSet())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun recordPrunesBeyondCapAndPreservesWishlist() {
        val root = Files.createTempDirectory("mlib-radio-history-cap").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            assertTrue(store.record("u1", "Station", "Artist", "Song 0", 1_000L))
            val oldest = store.history().single()
            assertTrue(store.toggleWishlist(oldest, 2_000L))
            assertTrue(oldest.songKey in store.wishlistKeys())

            val total = RadioSongHistoryStore.MAX_ENTRIES + 5
            for (index in 1 until total) {
                assertTrue(
                    store.record(
                        "u1",
                        "Station",
                        "Artist",
                        "Song $index",
                        1_000L + index,
                    )
                )
            }
            assertEquals(RadioSongHistoryStore.MAX_ENTRIES, store.count())
            val history = store.history()
            assertEquals(RadioSongHistoryStore.MAX_ENTRIES, history.size)
            assertEquals("Song ${total - 1}", history.first().title)
            assertEquals("Song 0", history.last().title)
            assertTrue(history.any { it.songKey == oldest.songKey })
            assertEquals(10, store.history(limit = 10).size)
            assertEquals(total, store.history(limit = 10).first().id.toInt())
            assertTrue(store.history(limit = 0).isEmpty())
            assertTrue(store.history(limit = 10_000).size == RadioSongHistoryStore.MAX_ENTRIES)
            assertTrue(oldest.songKey in store.wishlistKeys())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun pruneKeepsOldWishlistedHistoryEntryAndCanToggleOffAndClear() {
        val root = Files.createTempDirectory("mlib-radio-history-prune-wish").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            assertTrue(store.record("u1", "Station", "Artist", "Old Saved Song", 1_000L))
            val saved = store.history().single()
            val savedKey = saved.songKey
            assertTrue(store.toggleWishlist(saved, 2_000L))

            val total = RadioSongHistoryStore.MAX_ENTRIES + 25
            for (index in 1 until total) {
                assertTrue(
                    store.record(
                        "u1",
                        "Station",
                        "Artist",
                        "Filler $index",
                        1_000L + index,
                    )
                )
            }
            assertEquals(RadioSongHistoryStore.MAX_ENTRIES, store.count())
            val history = store.history()
            val preserved = history.firstOrNull { it.songKey == savedKey }
            assertEquals("Old Saved Song", preserved?.title)
            assertEquals("Old Saved Song", history.last().title)
            assertTrue(savedKey in store.wishlistKeys())

            assertFalse(store.toggleWishlist(preserved!!, 10_000L))
            assertTrue(store.wishlistKeys().isEmpty())
            assertEquals("Old Saved Song", store.history().first { it.songKey == savedKey }.title)

            assertTrue(store.toggleWishlist(preserved, 11_000L))
            assertTrue(savedKey in store.wishlistKeys())
            store.clearAll()
            assertEquals(0, store.count())
            assertTrue(store.history().isEmpty())
            assertTrue(store.wishlistKeys().isEmpty())
            assertTrue(store.wishlist().isEmpty())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun recordAcceptsAndDedupesUnicodeTitlesAndArtists() {
        val root = Files.createTempDirectory("mlib-radio-history-unicode").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            assertTrue(
                store.record("u1", "Station", "Кино", "Звезда по имени Солнце", 1_000L)
            )
            assertTrue(store.record("u1", "Station", "周杰伦", "晴天", 2_000L))
            assertTrue(store.record("u1", "Station", "Παπαρίζου", "Ένα", 3_000L))
            assertFalse(store.record("u1", "Station", "КИНО", "ЗВЕЗДА ПО ИМЕНИ СОЛНЦЕ", 4_000L))
            assertEquals(3, store.count())
            val history = store.history()
            assertEquals(
                setOf("Звезда по имени Солнце", "晴天", "Ένα"),
                history.map { it.title }.toSet(),
            )
            assertEquals(
                setOf("Кино", "周杰伦", "Παπαρίζου"),
                history.map { it.artist }.toSet(),
            )
            assertTrue(history.all { it.songKey.isNotEmpty() })
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun wishlistTogglesPreservesMetadataAndClearAllDeletesBoth() {
        val root = Files.createTempDirectory("mlib-radio-wishlist").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            assertTrue(store.record("u1", "Station", "Artist", "Song", 1_000L))
            val entry = store.history().single()

            assertTrue(store.toggleWishlist(entry, 2_000L))
            assertEquals(setOf(entry.songKey), store.wishlistKeys())
            val wish = store.wishlist().single()
            assertEquals(entry.songKey, wish.songKey)
            assertEquals("Artist", wish.artist)
            assertEquals("Song", wish.title)
            assertEquals("u1", wish.stationUuid)
            assertEquals("Station", wish.stationName)
            assertEquals(2_000L, wish.createdAt)
            assertEquals(2_000L, wish.updatedAt)

            assertTrue(
                store.toggleWishlist(
                    songKey = "a:x|t:y",
                    artist = "X",
                    title = "Y",
                    stationUuid = "u2",
                    stationName = "Station 2",
                    timestamp = 3_000L,
                )
            )
            assertEquals(2, store.wishlistKeys().size)

            assertFalse(store.toggleWishlist(entry, 4_000L))
            assertEquals(setOf("a:x|t:y"), store.wishlistKeys())
            assertFalse(
                store.toggleWishlist(
                    songKey = "a:x|t:y",
                    artist = "X",
                    title = "Y",
                    timestamp = 5_000L,
                )
            )
            assertTrue(store.wishlistKeys().isEmpty())
            assertFalse(store.toggleWishlist("", "Artist", "   ", timestamp = 6_000L))

            assertTrue(store.record("u1", "Station", "Other", "Track", 7_000L))
            assertTrue(store.toggleWishlist(store.history().first(), 8_000L))
            store.clearAll()
            assertEquals(0, store.count())
            assertTrue(store.history().isEmpty())
            assertTrue(store.wishlistKeys().isEmpty())
            assertTrue(store.wishlist().isEmpty())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun recordCapsFieldsFiltersControlsAndNeverThrowsOnBadInput() {
        val root = Files.createTempDirectory("mlib-radio-history-input").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            assertFalse(store.record("", "Station", "Artist", "Song", 1_000L))
            assertFalse(store.record("u1", "Station", "Artist", "   ", 1_000L))
            assertFalse(store.record("u1", "Station", "Unknown", "Song", 1_000L))
            assertFalse(store.record("u1", "Station", "Artist", "Publicidade - Break", 1_000L))
            assertTrue(store.record(" u1\u0000 ", "Sta\ntion", "Art\u0000ist", "Ti\ntle", 1_000L))
            val sanitized = store.history().single()
            assertEquals("u1", sanitized.stationUuid)
            assertEquals("Station", sanitized.stationName)
            assertEquals("Artist", sanitized.artist)
            assertEquals("Title", sanitized.title)

            val longUuid = "u".repeat(500)
            val longName = "n".repeat(500)
            val longArtist = "a".repeat(500)
            val longTitle = "t".repeat(500)
            assertTrue(store.record(longUuid, longName, longArtist, longTitle, 2_000L))
            val capped = store.history().first()
            assertEquals(
                RadioSongHistoryStore.MAX_STATION_UUID_CHARS,
                capped.stationUuid.length,
            )
            assertEquals(
                RadioSongHistoryStore.MAX_STATION_NAME_CHARS,
                capped.stationName.length,
            )
            assertEquals(RadioSongHistoryStore.MAX_ARTIST_CHARS, capped.artist.length)
            assertEquals(RadioSongHistoryStore.MAX_TITLE_CHARS, capped.title.length)
        } finally {
            db.close()
            assertFalse(storeWithClosedDb(db).record("u1", "Station", "Artist", "Song", 3_000L))
            root.deleteRecursively()
        }
    }

    @Test
    fun historyAndWishlistPersistAcrossReopen() {
        val root = Files.createTempDirectory("mlib-radio-history-reopen").toFile()
        var key = ""
        try {
            val db = openHistoryDb(root)
            try {
                val store = RadioSongHistoryStore(db)
                assertTrue(store.record("u1", "Station", "Artist", "Song", 1_000L))
                val entry = store.history().single()
                key = entry.songKey
                assertTrue(store.toggleWishlist(entry, 2_000L))
            } finally {
                db.close()
            }
            val reopened = openHistoryDb(root)
            try {
                val store = RadioSongHistoryStore(reopened)
                assertEquals(1, store.count())
                assertEquals("Song", store.history().single().title)
                assertEquals(setOf(key), store.wishlistKeys())
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun libraryStateOnlyMatchesInLibraryTracks() {
        val hidden = track("hidden", "Hidden Song", "Hidden Artist").copy(inLibrary = false)
        val hiddenTitleOnly = track("hidden2", "Shared Title", "Hidden Artist").copy(inLibrary = false)
        val state =
            LibraryState(
                tracks = listOf(
                    hidden,
                    hiddenTitleOnly,
                    track("visible", "Shared Title", "Visible Artist"),
                )
            )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.MISSING, emptyList()),
            state.matchRadioSong("Hidden Artist", "Hidden Song"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.MISSING, emptyList()),
            state.matchRadioSong("Someone", "Hidden Song"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.POSSIBLE, listOf("visible")),
            state.matchRadioSong("Someone", "Shared Title"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("visible")),
            state.matchRadioSong("Visible Artist", "Shared Title"),
        )
    }

    @Test
    fun libraryStateMatchesUnicodeRadioSongs() {
        val state =
            LibraryState(
                tracks = listOf(
                    track("cy", "Звезда по имени Солнце", "Кино"),
                    track("cjk", "晴天", "周杰伦"),
                    track("gr", "Ένα", "Παπαρίζου"),
                )
            )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("cy")),
            state.matchRadioSong("Кино", "Звезда по имени Солнце"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("cjk")),
            state.matchRadioSong("周杰伦", "晴天"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("gr")),
            state.matchRadioSong("Παπαρίζου", "Ένα"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("gr")),
            state.matchRadioSong("παπαριζου", "ενα"),
        )
    }

    @Test
    fun libraryStateMatchesExactPossibleMissingAndInvalidatesCache() {
        val tracks =
            listOf(
                track("1", "Halo", "Beyoncé"),
                track("2", "Halo", "Other"),
                track("3", "Song (feat. Guest)", "The Artist"),
            )
        val state = LibraryState(tracks = tracks)
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("1")),
            state.matchRadioSong("Beyonce", "Halo"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("3")),
            state.matchRadioSong("the artist", "song"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("2")),
            state.matchRadioSong("OTHER", "HALO"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.POSSIBLE, listOf("1", "2")),
            state.matchRadioSong("Different Artist", "Halo"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.POSSIBLE, listOf("1", "2")),
            state.matchRadioSong("", "Halo"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.MISSING, emptyList()),
            state.matchRadioSong("Beyonce", "Missing"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.MISSING, emptyList()),
            state.matchRadioSong("Beyonce", "   "),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.MISSING, emptyList()),
            state.matchRadioSong("", ""),
        )

        val duplicate = LibraryState(
            tracks = listOf(track("same", "Same Title", "Artist"), track("same", "Same Title", "Artist"))
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("same")),
            duplicate.matchRadioSong("Artist", "Same Title"),
        )
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.POSSIBLE, listOf("same")),
            duplicate.matchRadioSong("Nobody", "Same Title"),
        )

        val before = LibraryState()
        assertEquals(
            RadioSongMatchStatus.MISSING,
            before.matchRadioSong("Artist", "New Song").status,
        )
        val after = before.copy(tracks = listOf(track("9", "New Song", "Artist")))
        assertEquals(
            RadioSongMatch(RadioSongMatchStatus.IN_LIBRARY, listOf("9")),
            after.matchRadioSong("Artist", "New Song"),
        )
        assertEquals(
            RadioSongMatchStatus.MISSING,
            before.matchRadioSong("Artist", "New Song").status,
        )
    }

    private fun openHistoryDb(root: File): DesktopDatabase {
        val db = DesktopDatabase(File(root, "history.db"))
        try {
            createRadioHistoryStorage(db)
        } catch (error: Throwable) {
            db.close()
            throw error
        }
        return db
    }

    private fun storeWithClosedDb(db: DesktopDatabase): RadioSongHistoryStore =
        RadioSongHistoryStore(db)

    private fun track(id: String, title: String, artist: String): Track =
        Track(
            id = id,
            chatId = 1,
            messageId = 1,
            fileId = 1,
            title = title,
            artist = artist,
            duration = 180,
            size = 1_000,
            source = "Source",
            date = 1,
        )
}
