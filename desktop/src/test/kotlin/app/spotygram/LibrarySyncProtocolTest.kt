package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySyncProtocolTest {
    private val writerA = "00000000-0000-0000-0000-000000000001"
    private val writerB = "00000000-0000-0000-0000-000000000002"

    private fun row(key: String, clock: Long, writer: String, value: Any) =
        JSONArray().put(key).put(clock).put(writer).put(value)

    @Test
    fun decodeCanonicalizesObjectFieldOrder() {
        val first = LibrarySync.decode(
            JSONArray().put(
                row(
                    "source/123",
                    1,
                    writerA,
                    JSONObject().put("enabled", true).put("title", "GinjMusic"),
                )
            )
        ).single()
        val second = LibrarySync.decode(
            JSONArray().put(
                row(
                    "source/123",
                    1,
                    writerA,
                    JSONObject().put("title", "GinjMusic").put("enabled", true),
                )
            )
        ).single()

        assertEquals(first.value, second.value)
    }

    @Test
    fun languageValidationMatchesSupportedLocales() {
        val portuguese = JSONArray().put(row("setting/language", 1, writerA, "pt"))
        val english = JSONArray().put(row("setting/language", 2, writerB, "en"))
        val unsupported = JSONArray().put(row("setting/language", 3, writerA, "ru"))

        assertEquals("pt", JSONObject(LibrarySync.decode(portuguese).single().value).getString("v"))
        assertEquals("en", JSONObject(LibrarySync.decode(english).single().value).getString("v"))
        assertTrue(runCatching { LibrarySync.decode(unsupported) }.isFailure)
    }

    @Test
    fun sourceAndProfileMetadataAcceptSupportedDescriptors() {
        val packet = JSONArray()
            .put(row("source/-100123", 1, writerA, JSONObject().put("enabled", true).put("title", "Music")))
            .put(row("profile/12345", 2, writerB, JSONObject().put("enabled", false).put("title", "Archive").put("username", "archive")))

        assertEquals(2, LibrarySync.decode(packet).size)
    }

    private fun trackDescriptor(
        art: String? = null,
        year: Int? = null,
        genre: String? = null,
        id: String = "123:456",
        chat: Long = 123L,
        message: Long = 456L,
        originChat: Long? = null,
        originMessage: Long? = null,
    ) =
        JSONObject()
            .put("id", id)
            .put("chat", chat)
            .put("message", message)
            .put("title", "Song")
            .put("artist", "Artist")
            .put("duration", 200)
            .put("size", 1_000L)
            .put("source", "GinjMusic")
            .put("date", 0L)
            .put("document", false)
            .put("key", "")
            .put("remote", "")
            .put("profile", 0L)
            .put("username", "")
            .also {
                if (art != null) it.put("art", art)
                if (year != null) it.put("year", year)
                if (genre != null) it.put("genre", genre)
                if (originChat != null) it.put("origin_chat", originChat)
                if (originMessage != null) it.put("origin_message", originMessage)
            }

    @Test
    fun trackArtRoundTripsWithDataUrl() {
        val art = "data:image/jpeg;base64," + "A".repeat(2_000)
        val packet = JSONArray().put(row("track/123:456", 1, writerA, trackDescriptor(art)))
        assertEquals(1, LibrarySync.decode(packet).size)
    }

    @Test
    fun trackArtRejectsUnsupportedSchemesAndOversize() {
        val local = JSONArray().put(row("track/123:456", 1, writerA, trackDescriptor("file:///tmp/x.jpg")))
        assertTrue(runCatching { LibrarySync.decode(local) }.isFailure)
        val oversized =
            JSONArray().put(
                row("track/123:456", 1, writerA, trackDescriptor("https://example.invalid/" + "a".repeat(400_000)))
            )
        assertTrue(runCatching { LibrarySync.decode(oversized) }.isFailure)
    }

    @Test
    fun trackWithoutArtStillDecodesForOlderPeers() {
        val packet = JSONArray().put(row("track/123:456", 1, writerB, trackDescriptor()))
        assertEquals(1, LibrarySync.decode(packet).size)
    }

    @Test
    fun favoritesAndSecretsPolicy() {
        val favorite = JSONArray().put(row("favorite/123:456", 1, writerA, true))
        assertEquals(1, LibrarySync.decode(favorite).size)
        for (secret in listOf("api_hash", "api_id", "session", "totp_secret", "password")) {
            val packet = JSONArray().put(row("setting/$secret", 1, writerA, "x"))
            assertTrue("secret $secret", runCatching { LibrarySync.decode(packet) }.isFailure)
        }
    }

    @Test
    fun albumMetadataAcceptsCustomCoverDataUrl() {
        val cover = "data:image/jpeg;base64," + "A".repeat(120_000)
        val metadata =
            JSONObject()
                .put("title", "Discovery")
                .put("artist", "Daft Punk")
                .put("year", "2001")
                .put("cover", cover)
                .put("genre", "French house")
                .put("auto", false)
                .put("created", 1L)
                .put("updated", 2L)
        val packet = JSONArray().put(row("album/$writerA/metadata", 1, writerA, metadata))
        assertEquals(1, LibrarySync.decode(packet).size)
    }

    @Test
    fun albumMetadataRejectsOversizedCover() {
        val metadata =
            JSONObject()
                .put("title", "Discovery")
                .put("artist", "Daft Punk")
                .put("cover", "x".repeat(400_001))
                .put("auto", false)
                .put("created", 1L)
                .put("updated", 2L)
        val packet = JSONArray().put(row("album/$writerB/metadata", 1, writerB, metadata))
        assertTrue(runCatching { LibrarySync.decode(packet) }.isFailure)
    }

    @Test
    fun themeValidationAcceptsAmoledAndContrast() {
        val amoled = JSONArray().put(row("setting/theme", 1, writerA, "amoled"))
        val contrast = JSONArray().put(row("setting/theme", 2, writerB, "contrast"))
        assertEquals(1, LibrarySync.decode(amoled).size)
        assertEquals(1, LibrarySync.decode(contrast).size)
    }

    @Test
    fun decodeRejectsDuplicateKeys() {
        val packet = JSONArray()
            .put(row("setting/theme", 1, writerA, "dark"))
            .put(row("setting/theme", 2, writerB, "light"))

        assertTrue(runCatching { LibrarySync.decode(packet) }.isFailure)
    }

    @Test
    fun decodeRejectsUnsupportedNamespaces() {
        val packet = JSONArray().put(row("telegram/session", 1, writerA, "secret"))

        assertTrue(runCatching { LibrarySync.decode(packet) }.isFailure)
    }

    @Test
    fun decodeRejectsInvalidWriterIdentity() {
        val packet = JSONArray().put(row("setting/theme", 1, "not-a-device-id", "dark"))

        assertTrue(runCatching { LibrarySync.decode(packet) }.isFailure)
    }

    @Test
    fun legacyPlaybackStateIsIgnored() {
        val packet = JSONArray()
            .put(row("setting/speed", 1, writerA, 1.25))
            .put(row("queue", 2, writerA, JSONArray()))
            .put(row("progress/track", 3, writerA, JSONObject().put("position", 1200)))

        assertTrue(LibrarySync.decode(packet, legacy = true).isEmpty())
    }

    @Test
    fun lastWriterWinsUsesStableDeviceTieBreak() {
        val olderWriter = LibrarySync.Record(
            "setting/theme", 7, writerA, """{"v":"dark"}"""
        )
        val newerWriter = LibrarySync.Record(
            "setting/theme", 7, writerB, """{"v":"light"}"""
        )

        assertTrue(newerWriter.supersedes(olderWriter))
        assertFalse(olderWriter.supersedes(newerWriter))
    }

    @Test
    fun deletionTombstoneDominatesAnOlderOrNewerLiveValue() {
        val key = "playlist/00000000-0000-0000-0000-000000000099/deleted"
        val live = LibrarySync.Record(key, 900, writerB, """{"v":false}""")
        val deleted = LibrarySync.Record(key, 2, writerA, """{"v":true}""")

        assertTrue(deleted.removesIdentity())
        assertTrue(deleted.supersedes(live))
        assertFalse(live.supersedes(deleted))
    }

    @Test
    fun playlistMixValidationAcceptsOnlyBooleanAtExactPath() {
        val id = "00000000-0000-0000-0000-000000000099"
        val enabled = LibrarySync.decode(
            JSONArray().put(row("playlist/$id/mix", 1, writerA, true))
        ).single()
        val disabled = LibrarySync.decode(
            JSONArray().put(row("playlist/$id/mix", 2, writerB, false))
        ).single()
        assertEquals(true, JSONObject(enabled.value).get("v"))
        assertEquals(false, JSONObject(disabled.value).get("v"))

        for (invalid in listOf("true", 1, 0L, JSONObject(), JSONArray())) {
            val packet = JSONArray().put(row("playlist/$id/mix", 1, writerA, invalid))
            assertTrue("value=$invalid", runCatching { LibrarySync.decode(packet) }.isFailure)
        }
        val extra = JSONArray().put(row("playlist/$id/mix/extra", 1, writerA, true))
        assertTrue(runCatching { LibrarySync.decode(extra) }.isFailure)
        val missing = JSONArray().put(row("playlist/$id/mix", 1, writerA, JSONObject.NULL))
        assertTrue(runCatching { LibrarySync.decode(missing) }.isFailure)
    }

    @Test
    fun albumMetadataAndMembershipAreAcceptedBySyncProtocol() {
        val id = "00000000-0000-0000-0000-000000000099"
        val packet = JSONArray()
            .put(row("album/$id/metadata", 1, writerA, JSONObject()
                .put("title", "The Album")
                .put("artist", "The Artist")
                .put("year", "2024")
                .put("cover", "https://example.test/cover.jpg")
                .put("genre", "Rock")
                .put("auto", false)
                .put("created", 100L)
                .put("updated", 200L)))
            .put(row("album/$id/member/local:00000000-0000-0000-0000-000000000001", 2, writerA, true))
            .put(row("album/$id/order", 3, writerA, JSONArray().put("local:00000000-0000-0000-0000-000000000001")))
        assertEquals(3, LibrarySync.decode(packet).size)
    }

    @Test
    fun albumMetadataRejectsMissingIdentityFields() {
        val id = "00000000-0000-0000-0000-000000000099"
        val invalid = JSONObject()
            .put("title", "")
            .put("artist", "The Artist")
            .put("year", "")
            .put("cover", "")
            .put("genre", "")
            .put("auto", false)
            .put("created", 100L)
            .put("updated", 200L)
        assertTrue(runCatching {
            LibrarySync.decode(JSONArray().put(row("album/$id/metadata", 1, writerA, invalid)))
        }.isFailure)
    }

    @Test
    fun trackTombstoneIsRecognized() {
        val deleted = LibrarySync.Record(
            "track/local:00000000-0000-0000-0000-000000000099",
            1,
            writerA,
            """{"v":{"deleted":true}}""",
        )

        assertTrue(deleted.removesIdentity())
    }

    @Test
    fun descriptorIncludesTrackYearAndGenre() = runBlocking {
        val root = Files.createTempDirectory("mlib-protocol-descriptor").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val track =
                Track(
                    "1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1,
                    year = 1999,
                    genre = "Rock",
                )
            library.upsert(listOf(track))
            DesktopDatabase(File(root, "library.db")).use { db ->
                val descriptor = checkNotNull(library.sync.descriptor(db, track.id))
                assertEquals(1999, descriptor.getInt("year"))
                assertEquals("Rock", descriptor.getString("genre"))
            }
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun peerMaterializesTrackYearAndGenre() = runBlocking {
        val rootA = Files.createTempDirectory("mlib-protocol-facets-a").toFile()
        val rootB = Files.createTempDirectory("mlib-protocol-facets-b").toFile()
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            b.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            a.upsert(listOf(track))
            b.upsert(listOf(track))
            a.reload()
            b.reload()

            a.updateTrackMetadata(track.id, 1985, "Rock")
            b.sync.merge(a.sync.records())
            b.reload()

            val received = b.state.value.tracks.single { it.id == track.id }
            assertEquals(1985, received.year)
            assertEquals("Rock", received.genre)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun blankTrackMetadataDoesNotErasePeerValue() = runBlocking {
        val rootA = Files.createTempDirectory("mlib-protocol-blank-a").toFile()
        val rootB = Files.createTempDirectory("mlib-protocol-blank-b").toFile()
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            b.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            a.upsert(listOf(track))
            b.upsert(listOf(track))
            a.reload()
            b.reload()

            a.updateTrackMetadata(track.id, 1999, "Rock")
            b.sync.merge(a.sync.records())
            b.reload()
            b.updateTrackMetadata(track.id, 0, "")

            a.sync.merge(b.sync.records())
            a.reload()
            val kept = a.state.value.tracks.single { it.id == track.id }
            assertEquals(1999, kept.year)
            assertEquals("Rock", kept.genre)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun oldTrackPacketsWithoutFacetsDefaultToUnknown() = runBlocking {
        val root = Files.createTempDirectory("mlib-protocol-old-facets").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(123, "GinjMusic"), true)
            val decoded =
                LibrarySync.decode(
                    JSONArray().put(row("track/123:456", 1, writerA, trackDescriptor()))
                )
            library.sync.merge(decoded)
            library.reload()

            val track = library.state.value.tracks.single { it.id == "123:456" }
            assertEquals(0, track.year)
            assertEquals("", track.genre)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun trackFacetFieldsRejectOutOfRangeValues() {
        val badYear =
            JSONArray().put(row("track/123:456", 1, writerA, trackDescriptor(year = 3001)))
        assertTrue(runCatching { LibrarySync.decode(badYear) }.isFailure)
        val longGenre =
            JSONArray().put(row("track/123:456", 1, writerA, trackDescriptor(genre = "x".repeat(129))))
        assertTrue(runCatching { LibrarySync.decode(longGenre) }.isFailure)
    }

    @Test
    fun descriptorIncludesMetadataProvenanceAndLocks() = runBlocking {
        val root = Files.createTempDirectory("mlib-protocol-provenance").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            library.updateTrackMetadata(track.id, 1999, "Rock")
            DesktopDatabase(File(root, "library.db")).use { db ->
                val descriptor = checkNotNull(library.sync.descriptor(db, track.id))
                assertEquals("USER", descriptor.getString("year_source"))
                assertEquals("USER", descriptor.getString("genre_source"))
                assertTrue(descriptor.getBoolean("year_locked"))
                assertTrue(descriptor.getBoolean("genre_locked"))
            }
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun updateTrackMetadataMarksOnlyEditedFieldsAsUser() = runBlocking {
        val root = Files.createTempDirectory("mlib-manual-provenance").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()

            library.updateTrackMetadata(track.id, 1985, "Rock")
            val edited = library.state.value.tracks.single()
            assertEquals("USER", edited.yearSource)
            assertEquals("USER", edited.genreSource)
            assertTrue(edited.yearLocked)
            assertTrue(edited.genreLocked)

            library.updateTrackMetadata(track.id, 0, "")
            val cleared = library.state.value.tracks.single()
            assertEquals(0, cleared.year)
            assertEquals("", cleared.genre)
            assertEquals("", cleared.yearSource)
            assertEquals("", cleared.genreSource)
            // protect defaults to true even when a field is cleared.
            assertTrue(cleared.yearLocked)
            assertTrue(cleared.genreLocked)

            library.updateTrackMetadata(track.id, 2001, "Jazz", protect = false)
            val unprotected = library.state.value.tracks.single()
            assertEquals("USER", unprotected.yearSource)
            assertEquals("USER", unprotected.genreSource)
            assertFalse(unprotected.yearLocked)
            assertFalse(unprotected.genreLocked)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun untouchedFieldKeepsItsSourceWhenOnlyYearChanges() = runBlocking {
        val root = Files.createTempDirectory("mlib-untouched-source").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            library.updateTrackMetadata(track.id, 1985, "Rock")
            library.updateTrackMetadata(track.id, 1990, "Rock")
            val changed = library.state.value.tracks.single()
            assertEquals("USER", changed.yearSource)
            assertEquals("USER", changed.genreSource)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun peerMaterializesMetadataProvenanceAndLocks() = runBlocking {
        val rootA = Files.createTempDirectory("mlib-provenance-a").toFile()
        val rootB = Files.createTempDirectory("mlib-provenance-b").toFile()
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            b.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            a.upsert(listOf(track))
            b.upsert(listOf(track))
            a.reload()
            b.reload()

            a.updateTrackMetadata(track.id, 1985, "Rock")
            b.sync.merge(a.sync.records())
            b.reload()

            val received = b.state.value.tracks.single { it.id == track.id }
            assertEquals(1985, received.year)
            assertEquals("Rock", received.genre)
            assertEquals("USER", received.yearSource)
            assertEquals("USER", received.genreSource)
            assertTrue(received.yearLocked)
            assertTrue(received.genreLocked)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun oldPacketWithoutProvenanceKeepsLocalLocksAndSources() = runBlocking {
        val root = Files.createTempDirectory("mlib-old-provenance").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            library.updateTrackMetadata(track.id, 1985, "Rock")

            val clock = library.sync.records().maxOfOrNull { it.clock } ?: 0L
            val oldPackets = listOf(
                LibrarySync.Record(
                    "track/${track.id}",
                    clock + 1,
                    writerA,
                    JSONObject().put("v", trackDescriptor(id = track.id, chat = 1L, message = 10L)).toString(),
                )
            )
            library.sync.merge(oldPackets)
            library.reload()

            val kept = library.state.value.tracks.single { it.id == track.id }
            assertEquals(1985, kept.year)
            assertEquals("Rock", kept.genre)
            assertEquals("USER", kept.yearSource)
            assertEquals("USER", kept.genreSource)
            assertTrue(kept.yearLocked)
            assertTrue(kept.genreLocked)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun newerPacketCannotClearRemoteLock() = runBlocking {
        val root = Files.createTempDirectory("mlib-lock-monotonic").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            library.updateTrackMetadata(track.id, 1985, "Rock")

            val clock = library.sync.records().maxOfOrNull { it.clock } ?: 0L
            val unlock =
                trackDescriptor(id = track.id, chat = 1L, message = 10L)
                    .put("year", 1985)
                    .put("genre", "Rock")
                    .put("year_source", "USER")
                    .put("genre_source", "USER")
                    .put("year_locked", false)
                    .put("genre_locked", false)
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "track/${track.id}",
                        clock + 1,
                        writerA,
                        JSONObject().put("v", unlock).toString(),
                    )
                )
            )
            library.reload()

            val kept = library.state.value.tracks.single { it.id == track.id }
            assertTrue(kept.yearLocked)
            assertTrue(kept.genreLocked)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun blankRemoteSourceDoesNotEraseLocalProvenance() = runBlocking {
        val root = Files.createTempDirectory("mlib-blank-source").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            library.updateTrackMetadata(track.id, 1985, "Rock")

            val clock = library.sync.records().maxOfOrNull { it.clock } ?: 0L
            val blank =
                trackDescriptor(id = track.id, chat = 1L, message = 10L)
                    .put("year_source", "")
                    .put("genre_source", "")
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "track/${track.id}",
                        clock + 1,
                        writerA,
                        JSONObject().put("v", blank).toString(),
                    )
                )
            )
            library.reload()

            val kept = library.state.value.tracks.single { it.id == track.id }
            assertEquals(1985, kept.year)
            assertEquals("Rock", kept.genre)
            assertEquals("USER", kept.yearSource)
            assertEquals("USER", kept.genreSource)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun descriptorRoundTripsTelegramOriginAndPeerMaterializesIt() = runBlocking {
        val rootA = Files.createTempDirectory("mlib-origin-sync-a").toFile()
        val rootB = Files.createTempDirectory("mlib-origin-sync-b").toFile()
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            a.source(ChatChoice(1, "Destination"), true)
            b.source(ChatChoice(1, "Destination"), true)
            val originChat = -1_000_000_123_456L
            val track =
                Track(
                    "1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Destination", 1,
                    originChatId = originChat,
                    originMessageId = 88L,
                )
            a.upsert(listOf(track))
            a.reload()
            val stored = a.state.value.tracks.single()
            assertEquals(originChat, stored.originChatId)
            assertEquals(88L, stored.originMessageId)
            DesktopDatabase(File(rootA, "library.db")).use { db ->
                val descriptor = checkNotNull(a.sync.descriptor(db, track.id))
                assertEquals(originChat, descriptor.getLong("origin_chat"))
                assertEquals(88L, descriptor.getLong("origin_message"))
                a.sync.edit(db, mapOf("track/${track.id}" to descriptor))
            }

            b.sync.merge(a.sync.records())
            b.reload()
            val received = b.state.value.tracks.single()
            assertEquals(originChat, received.originChatId)
            assertEquals(88L, received.originMessageId)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun oldPeerPacketsWithoutOriginDefaultToZeroAndDoNotEraseExistingOrigin() = runBlocking {
        val root = Files.createTempDirectory("mlib-origin-sync-old").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(123, "GinjMusic"), true)
            val decoded =
                LibrarySync.decode(
                    JSONArray().put(row("track/123:456", 1, writerA, trackDescriptor()))
                )
            library.sync.merge(decoded)
            library.reload()
            val oldTrack = library.state.value.tracks.single { it.id == "123:456" }
            assertEquals(0L, oldTrack.originChatId)
            assertEquals(0L, oldTrack.originMessageId)

            val originChat = -1_000_000_999_999L
            val local = oldTrack.copy(originChatId = originChat, originMessageId = 321L)
            library.upsert(listOf(local))
            library.reload()
            val clock = library.sync.records().maxOfOrNull { it.clock } ?: 0L
            val oldPacket =
                trackDescriptor(id = "123:456", chat = 123L, message = 456L)
                    .put("origin_chat", 0L)
                    .put("origin_message", 0L)
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "track/123:456",
                        clock + 1,
                        writerB,
                        JSONObject().put("v", oldPacket).toString(),
                    )
                )
            )
            library.reload()
            val kept = library.state.value.tracks.single { it.id == "123:456" }
            assertEquals(originChat, kept.originChatId)
            assertEquals(321L, kept.originMessageId)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun trackOriginValidationAcceptsOptionalDefaultsAndRejectsInvalidRange() {
        val withOrigin =
            JSONArray().put(
                row(
                    "track/123:456",
                    1,
                    writerA,
                    trackDescriptor(originChat = -1_000_000_123L, originMessage = 9L),
                )
            )
        assertEquals(1, LibrarySync.decode(withOrigin).size)
        val zeroOrigin =
            JSONArray().put(
                row(
                    "track/123:456",
                    1,
                    writerA,
                    trackDescriptor(originChat = 0L, originMessage = 0L),
                )
            )
        assertEquals(1, LibrarySync.decode(zeroOrigin).size)
        val negativeMessage =
            JSONArray().put(
                row(
                    "track/123:456",
                    1,
                    writerA,
                    trackDescriptor(originChat = -1_000_000_123L, originMessage = -1L),
                )
            )
        assertTrue(runCatching { LibrarySync.decode(negativeMessage) }.isFailure)
        val badType =
            JSONArray().put(
                row(
                    "track/123:456",
                    1,
                    writerA,
                    trackDescriptor().put("origin_chat", "not-a-number"),
                )
            )
        assertTrue(runCatching { LibrarySync.decode(badType) }.isFailure)
    }

    @Test
    fun trackOriginSurvivesDatabaseRoundTripAndAdditiveUpsert() = runBlocking {
        val root = Files.createTempDirectory("mlib-origin-db").toFile()
        val library = library(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val original =
                Track(
                    "1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1,
                    originChatId = -1_000_000_123_456L,
                    originMessageId = 55L,
                )
            library.upsert(listOf(original))
            library.reload()
            assertEquals(original.originChatId, library.state.value.tracks.single().originChatId)
            assertEquals(original.originMessageId, library.state.value.tracks.single().originMessageId)

            // A legacy caller with default zero must not clear recorded provenance.
            library.upsert(
                listOf(
                    Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1),
                )
            )
            library.reload()
            val kept = library.state.value.tracks.single()
            assertEquals(original.originChatId, kept.originChatId)
            assertEquals(original.originMessageId, kept.originMessageId)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }
}

private class ProtocolTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "protocol-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("en-US")
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = object : TdClient {
        override fun createClientId() = 1
        override fun send(client: Int, request: String) = Unit
        override fun receive(timeout: Double): String? = null
        override fun execute(request: String): String? = null
    }
    private val preferences = mutableMapOf<String, ProtocolTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { ProtocolTestPreferences() }

    override fun string(id: Int, vararg arguments: Any?) = id.toString()
    override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = id.toString()

    override fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase {
        val db = DesktopDatabase(File(filesDir, name))
        try {
            val old = db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
            db.transaction {
                if (old == 0) create(this) else if (old < version) upgrade(this, old, version)
                execSQL("PRAGMA user_version=$version")
            }
            opened(db)
            return db
        } catch (error: Throwable) {
            db.close()
            throw error
        }
    }

    override fun databaseKey() = "unused"
    override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}
    override fun metadata(path: String, name: String) = AudioMetadata(0)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in protocol tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class ProtocolTestPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun remove(key: String) = apply { values.remove(key) }
        override fun clear() = apply { values.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }
}

private fun library(root: File): Library {
    val platform = ProtocolTestPlatform(root)
    AppText.initialize(platform)
    return Library(platform)
}
