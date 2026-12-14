package app.spotygram

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun stationMetadataFilterRejectsStationBrandsQualifiersFrequenciesAndDomains() {
        val m80 =
            RadioStation(
                uuid = "m80",
                name = "M80 Radio",
                urlResolved = "https://stream.example/m80",
                homepage = "",
                favicon = "",
                tags = "",
                countryCode = "",
                language = "",
                codec = "",
                bitrate = 128,
                hls = false,
                lastCheckOk = true,
                sslError = false,
                clickCount = 0,
                votes = 0,
            )
        assertTrue(isRadioHistoryStationMetadata("M80 Radio", "M80 Radio", m80))
        assertTrue(isRadioHistoryStationMetadata("M80", "M80 96.0 FM", m80))
        assertTrue(isRadioHistoryStationMetadata("M80 96.0 FM", "M80 Radio", m80))
        assertTrue(isRadioHistoryStationMetadata("Artist", "M80 Radio", m80))
        assertTrue(isRadioHistoryStationMetadata("M80", "m80.pt", m80))
        assertTrue(isRadioHistoryStationMetadata("Artist", "https://m80.pt/stream", m80))
        assertTrue(isRadioHistoryStationMetadata("Artist", "M80 Radio - O melhor", m80))

        assertTrue(isRadioHistoryStationMetadata("RFM", "RFM - 80s", null, "RFM"))
        assertTrue(isRadioHistoryStationMetadata("Artist", "RFM 93.2 FM", "RFM"))
        assertTrue(isRadioHistoryStationMetadata("Artist", "https://rfm.pt", "RFM"))
        assertTrue(isRadioHistoryStationMetadata("Rádio Comercial", "Song", "Rádio Comercial"))
        assertTrue(isRadioHistoryStationMetadata("Artist", "Rádio Comercial", "Rádio Comercial"))
        assertTrue(isRadioHistoryStationMetadata("Artist", "Comercial FM", "Rádio Comercial"))
        assertTrue(isRadioHistoryStationMetadata("Artist", "Radio Comercial 97.4", "Rádio Comercial"))
        assertTrue(isRadioHistoryStationMetadata("Artist", "radiocomercial.pt", "Rádio Comercial"))
        assertTrue(
            isRadioHistoryStationMetadata(
                "Artist",
                "https://radiocomercial.iol.pt/player",
                "Rádio Comercial",
            )
        )
        assertTrue(isRadioHistoryStationMetadata("Artist", "Rádio Renascença", "Rádio Renascença"))
        assertTrue(isRadioHistoryStationMetadata("Artist", "Renascença FM", "Rádio Renascença"))
        assertTrue(
            isRadioHistoryStationMetadata("Artist", "Radio Renascenca 101.1", "Rádio Renascença")
        )
        assertTrue(isRadioHistoryStationMetadata("Artist", "renascenca.pt", "Rádio Renascença"))

        assertTrue(isRadioHistoryStationMetadata("Artist", "Radio FM 97.4", null))
        assertTrue(isRadioHistoryStationMetadata("Artist", "Radio 97.4", ""))
        assertTrue(isRadioHistoryStationMetadata("Artist", "www.radio.com", null))
        assertTrue(isRadioHistoryStationMetadata("Artist", "https://example.com/stream", null))
        assertTrue(isRadioHistoryStationMetadata("Artist", "https://example.com:8080/stream", null))
        assertTrue(
            isRadioHistoryStationMetadata(
                "Artist",
                "https://www.www.example.com:8443/stream",
                null,
            )
        )
        assertTrue(isRadioHistoryStationMetadata("Artist", "Radio 101.1 MHz", null))
        assertTrue(isRadioHistoryStationMetadata("Artist", "Radio 101.1 kHz", null))
        assertTrue(isRadioHistoryStationMetadata("Artist", "Radio 101.1 megahertz", null))
        assertTrue(
            isRadioHistoryStationMetadata(
                "Artist",
                "Rádio Comercial 97.4 MHz",
                "Rádio Comercial",
            )
        )
        assertTrue(
            isRadioHistoryStationMetadata(
                "Artist",
                "Rádio Comercial 97.4 kHz",
                "Rádio Comercial",
            )
        )
        assertTrue(
            isRadioHistoryStationMetadata(
                "Artist",
                "Rádio Comercial 97.4 megahertz",
                "Rádio Comercial",
            )
        )
        assertTrue(isRadioHistoryStationMetadata("Artist", "M80 Radio", "M80 96.0 FM"))
        assertTrue(
            isRadioHistoryStationMetadata(
                "Artist",
                "Rádio Comercial",
                "Rádio Comercial, 97.4 FM",
            )
        )
    }

    @Test
    fun stationMetadataFilterKeepsLegitimateGenericTitlesAndNormalArtists() {
        val stations = listOf("M80 Radio", "Rádio Comercial", "Radio")
        for (stationName in stations) {
            for (title in listOf("Radio Radio", "AM Radio", "Radio FM", "On the Radio")) {
                assertFalse(
                    "$stationName / $title",
                    isRadioHistoryStationMetadata("Artist", title, stationName),
                )
            }
        }
        assertFalse(isRadioHistoryStationMetadata("Artist", "Radio Radio", null))
        assertFalse(isRadioHistoryStationMetadata("Artist", "AM Radio", null))
        assertFalse(isRadioHistoryStationMetadata("Artist", "Radio FM", null))
        assertFalse(isRadioHistoryStationMetadata("Radiohead", "Creep", null))
        assertFalse(isRadioHistoryStationMetadata("AM Radio", "Song", null))
        assertFalse(isRadioHistoryStationMetadata("Radio Radio", "Song", null))
        assertFalse(isRadioHistoryStationMetadata("The Radio", "Song", null))
        assertFalse(isRadioHistoryStationMetadata("AM Radio", "Song", "M80 Radio"))

        assertTrue(isRadioHistoryStationMetadata("Radio FM 97.4", "Song", null))
        assertTrue(isRadioHistoryStationMetadata("https://example.com:8080/stream", "Song", null))
        assertTrue(
            isRadioHistoryStationMetadata(
                "https://www.www.example.com:8443/stream",
                "Song",
                null,
            )
        )
        assertTrue(isRadioHistoryStationMetadata("m80.pt", "Song", null))
    }

    @Test
    fun stationMetadataFilterKeepsSongsAndIgnoresEmptyOrShortStations() {
        val stations = listOf("M80 Radio", "RFM", "Rádio Comercial", "Rádio Renascença")
        val songs =
            listOf(
                "Radio Ga Ga",
                "On the Radio",
                "Radio Radio",
                "AM Radio",
                "The Radio Song",
                "Video Killed the Radio Star",
                "1979",
                "Mr. Brightside",
            )
        for (stationName in stations) {
            for (song in songs) {
                assertFalse(
                    "$stationName / $song",
                    isRadioHistoryStationMetadata("Artist", song, stationName),
                )
            }
        }
        assertFalse(isRadioHistoryStationMetadata("Artist", "Radio Ga Ga", null))
        assertFalse(isRadioHistoryStationMetadata("Artist", "Radio Ga Ga", "", ""))
        assertFalse(isRadioHistoryStationMetadata("Artist", "Normal Song", "A"))
        assertTrue(isRadioHistoryStationMetadata("", "Radio", "Radio"))
        assertFalse(isRadioHistoryStationMetadata("Artist", "Radio", null))
    }

    @Test
    fun recordAndWishlistRejectStationSelfMetadataDefensively() {
        val root = Files.createTempDirectory("mlib-radio-history-self").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            assertFalse(store.record("u1", "M80 Radio", "M80 Radio", "M80 Radio", 1_000L))
            assertFalse(store.record("u1", "M80 Radio", "M80 96.0 FM", "M80 Radio", 1_000L))
            assertFalse(store.record("u1", "M80 Radio", "Artist", "M80 96.0 FM", 1_000L))
            assertFalse(
                store.record("u2", "Rádio Comercial", "Rádio Comercial", "Comercial FM", 1_000L)
            )
            assertFalse(store.record("u3", "RFM", "Artist", "RFM - 80s", 1_000L))
            assertFalse(store.record("u4", "", "Artist", "Radio FM 97.4", 1_000L))
            assertEquals(0, store.count())
            assertFalse(
                store.toggleWishlist(
                    songKey = "a:m80 radio|t:m80 radio",
                    artist = "M80 Radio",
                    title = "M80 Radio",
                    stationUuid = "u1",
                    stationName = "M80 Radio",
                    timestamp = 2_000L,
                )
            )
            assertTrue(store.wishlistKeys().isEmpty())

            assertTrue(store.record("u1", "M80 Radio", "Queen", "Radio Ga Ga", 3_000L))
            assertEquals("Radio Ga Ga", store.history().single().title)
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun pruneStationMetadataRemovesOldPollutedHistoryAndWishlistRowsOnly() {
        val root = Files.createTempDirectory("mlib-radio-history-prune-self").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            insertHistoryRow(
                db,
                stationUuid = "u1",
                stationName = "M80 Radio",
                artist = "M80 Radio",
                title = "M80 96.0 FM",
                firstSeenAt = 1_000L,
                lastSeenAt = 1_000L,
            )
            insertHistoryRow(
                db,
                stationUuid = "u2",
                stationName = "Rádio Comercial",
                artist = "Rádio Comercial",
                title = "Comercial FM",
                firstSeenAt = 1_100L,
                lastSeenAt = 1_100L,
            )
            insertHistoryRow(
                db,
                stationUuid = "u1",
                stationName = "M80 Radio",
                artist = "Artist",
                title = "Radio Ga Ga",
                firstSeenAt = 1_200L,
                lastSeenAt = 1_200L,
            )
            insertHistoryRow(
                db,
                stationUuid = "u3",
                stationName = "Other Station",
                artist = "Artist",
                title = "Comercial FM",
                firstSeenAt = 1_300L,
                lastSeenAt = 1_300L,
            )
            insertWishlistRow(
                db,
                songKey = "a:m80 radio|t:m80 radio",
                artist = "M80 Radio",
                title = "M80 Radio",
                stationUuid = "u1",
                stationName = "M80 Radio",
            )
            insertWishlistRow(
                db,
                songKey = "a:artist|t:radio ga ga",
                artist = "Artist",
                title = "Radio Ga Ga",
                stationUuid = "u1",
                stationName = "M80 Radio",
            )
            assertEquals(4, store.count())
            assertEquals(2, store.wishlist().size)

            assertEquals(3, store.pruneStationMetadata())
            val history = store.history()
            assertEquals(2, history.size)
            assertEquals(
                setOf("Radio Ga Ga", "Comercial FM"),
                history.map { it.title }.toSet(),
            )
            val keptOtherStation = history.first { it.stationUuid == "u3" }
            assertEquals("Other Station", keptOtherStation.stationName)
            val wish = store.wishlist().single()
            assertEquals("a:artist|t:radio ga ga", wish.songKey)
            assertEquals(0, store.pruneStationMetadata())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun pruneStationMetadataScansHistoryAndWishlistBeyondFiveHundredRows() {
        val root = Files.createTempDirectory("mlib-radio-history-prune-all").toFile()
        val db = openHistoryDb(root)
        try {
            val store = RadioSongHistoryStore(db)
            for (index in 1..RadioSongHistoryStore.MAX_ENTRIES) {
                insertHistoryRow(
                    db,
                    stationUuid = "u1",
                    stationName = "Station",
                    artist = "Artist",
                    title = "Track $index",
                    firstSeenAt = index.toLong(),
                    lastSeenAt = index.toLong(),
                )
                insertWishlistRow(
                    db,
                    songKey = "a:artist|t:saved $index",
                    artist = "Artist",
                    title = "Saved $index",
                    stationUuid = "u1",
                    stationName = "Station",
                )
            }
            insertHistoryRow(
                db,
                stationUuid = "u2",
                stationName = "M80 Radio",
                artist = "M80 Radio",
                title = "M80 96.0 FM",
                firstSeenAt = 10_000L,
                lastSeenAt = 10_000L,
            )
            insertWishlistRow(
                db,
                songKey = "a:m80 radio|t:m80 96 0 fm",
                artist = "M80 Radio",
                title = "M80 96.0 FM",
                stationUuid = "u2",
                stationName = "M80 Radio",
            )
            assertEquals(RadioSongHistoryStore.MAX_ENTRIES + 1, store.count())
            assertEquals(RadioSongHistoryStore.MAX_WISHLIST + 1, store.wishlist().size)

            assertEquals(2, store.pruneStationMetadata())
            assertEquals(RadioSongHistoryStore.MAX_ENTRIES, store.count())
            assertEquals(RadioSongHistoryStore.MAX_WISHLIST, store.wishlist().size)
            assertFalse(store.history().any { it.stationUuid == "u2" })
            assertTrue(store.wishlist().none { it.artist == "M80 Radio" })
            assertEquals(0, store.pruneStationMetadata())
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun stationFilterUsesFilteredOccurrenceMetadataAndDropsStaleSelection() {
        val group =
            groupRadioSongHistory(
                listOf(
                    RadioSongHistoryEntry(
                        id = 1,
                        stationUuid = "u1",
                        stationName = "Station One",
                        artist = "Artist",
                        title = "Song",
                        songKey = "a:artist|t:song",
                        firstSeenAt = 100L,
                        lastSeenAt = 300L,
                        seenCount = 1,
                    ),
                    RadioSongHistoryEntry(
                        id = 2,
                        stationUuid = "u2",
                        stationName = "Station Two",
                        artist = "Artist",
                        title = "Song",
                        songKey = "a:artist|t:song",
                        firstSeenAt = 200L,
                        lastSeenAt = 900L,
                        seenCount = 4,
                    ),
                )
            )
                .single()
        val keyOne = radioHistoryStationKey("u1", "Station One")
        val keyTwo = radioHistoryStationKey("u2", "Station Two")

        val filteredToOne = radioHistoryFilteredOccurrences(group, keyOne)
        assertEquals(listOf("u1"), filteredToOne.map { it.stationUuid })
        assertEquals(300L, radioHistoryOccurrencesLastSeen(filteredToOne))
        assertEquals(1, radioHistoryOccurrencesSeenCount(filteredToOne))

        val filteredToTwo = radioHistoryFilteredOccurrences(group, keyTwo)
        assertEquals(listOf("u2"), filteredToTwo.map { it.stationUuid })
        assertEquals(900L, radioHistoryOccurrencesLastSeen(filteredToTwo))
        assertEquals(4, radioHistoryOccurrencesSeenCount(filteredToTwo))

        assertEquals(900L, radioHistoryOccurrencesLastSeen(group.occurrences))
        assertEquals(5, radioHistoryOccurrencesSeenCount(group.occurrences))

        assertEquals(keyOne, radioHistoryResolvedStationFilter(keyOne, setOf(keyOne, keyTwo)))
        assertNull(radioHistoryResolvedStationFilter(keyOne, setOf(keyTwo)))
        assertNull(radioHistoryResolvedStationFilter(keyOne, emptySet()))
        assertNull(radioHistoryResolvedStationFilter(null, emptySet()))
    }

    @Test
    fun groupRadioSongHistoryAggregatesStationsOrdersAndMergesDuplicates() {
        assertTrue(groupRadioSongHistory(emptyList()).isEmpty())

        val entries =
            listOf(
                RadioSongHistoryEntry(
                    id = 1,
                    stationUuid = "u1",
                    stationName = "Station One",
                    artist = "Artist",
                    title = "Song",
                    songKey = "a:artist|t:song",
                    firstSeenAt = 100L,
                    lastSeenAt = 300L,
                    seenCount = 3,
                ),
                RadioSongHistoryEntry(
                    id = 2,
                    stationUuid = "u2",
                    stationName = "Station Two",
                    artist = "Artist",
                    title = "Song",
                    songKey = "a:artist|t:song",
                    firstSeenAt = 200L,
                    lastSeenAt = 500L,
                    seenCount = 2,
                ),
                RadioSongHistoryEntry(
                    id = 3,
                    stationUuid = "u1",
                    stationName = "Old Name",
                    artist = "Old Artist",
                    title = "Old Title",
                    songKey = "a:artist|t:song",
                    firstSeenAt = 50L,
                    lastSeenAt = 400L,
                    seenCount = 1,
                ),
                RadioSongHistoryEntry(
                    id = 4,
                    stationUuid = "u3",
                    stationName = "Station Three",
                    artist = "Other",
                    title = "Other Song",
                    songKey = "a:other|t:other song",
                    firstSeenAt = 400L,
                    lastSeenAt = 400L,
                    seenCount = 1,
                ),
            )
        val groups = groupRadioSongHistory(entries)
        assertEquals(2, groups.size)
        assertEquals("a:artist|t:song", groups[0].songKey)
        assertEquals("Artist", groups[0].artist)
        assertEquals("Song", groups[0].title)
        assertEquals(listOf("u2", "u1"), groups[0].occurrences.map { it.stationUuid })
        assertEquals(2, groups[0].stationCount())
        assertEquals(6, groups[0].totalSeenCount())
        val merged = groups[0].occurrences.first { it.stationUuid == "u1" }
        assertEquals("Old Name", merged.stationName)
        assertEquals(50L, merged.firstSeenAt)
        assertEquals(400L, merged.lastSeenAt)
        assertEquals(4, merged.seenCount)
        assertEquals("a:other|t:other song", groups[1].songKey)
        assertEquals(1, groups[1].occurrences.size)
        assertEquals(400L, groups[1].occurrences.single().lastSeenAt)

        val tie =
            groupRadioSongHistory(
                listOf(
                    RadioSongHistoryEntry(
                        stationUuid = "u1",
                        artist = "A",
                        title = "One",
                        songKey = "a:a|t:one",
                        lastSeenAt = 10L,
                    ),
                    RadioSongHistoryEntry(
                        stationUuid = "u1",
                        artist = "B",
                        title = "Two",
                        songKey = "a:b|t:two",
                        lastSeenAt = 10L,
                    ),
                )
            )
        assertEquals(listOf("a:a|t:one", "a:b|t:two"), tie.map { it.songKey })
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

    private fun insertHistoryRow(
        db: DesktopDatabase,
        stationUuid: String,
        stationName: String,
        artist: String,
        title: String,
        firstSeenAt: Long,
        lastSeenAt: Long,
    ) {
        val key = radioSongKey(artist, title)
        db.execSQL(
            "INSERT INTO radio_song_history(station_uuid,station_name,artist,title,song_key,first_seen_at,last_seen_at,seen_count) VALUES(?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(
                stationUuid,
                stationName,
                artist,
                title,
                key,
                firstSeenAt,
                lastSeenAt,
                1,
            ),
        )
    }

    private fun insertWishlistRow(
        db: DesktopDatabase,
        songKey: String,
        artist: String,
        title: String,
        stationUuid: String,
        stationName: String,
    ) {
        db.execSQL(
            "INSERT INTO radio_song_wishlist(song_key,artist,title,station_uuid,station_name,created_at,updated_at) VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any?>(
                songKey,
                artist,
                title,
                stationUuid,
                stationName,
                1_000L,
                1_000L,
            ),
        )
    }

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
