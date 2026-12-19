package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySyncConvergenceTest {
    private val writer = "00000000-0000-0000-0000-000000000001"

    private fun tempRoot(name: String) = Files.createTempDirectory(name).toFile()

    private fun descriptor(id: String, chat: Long, message: Long, art: String = "") =
        JSONObject()
            .put("id", id)
            .put("chat", chat)
            .put("message", message)
            .put("title", "Song")
            .put("artist", "Artist")
            .put("duration", 200)
            .put("size", 1_000L)
            .put("source", "Ginje")
            .put("date", 0L)
            .put("document", false)
            .put("key", "")
            .put("remote", "")
            .put("profile", 0L)
            .put("username", "")
            .put("art", art)

    private fun recordsValue(records: List<LibrarySync.Record>, key: String): Any? =
        JSONObject(records.single { it.key == key }.value).get("v")

    @Test
    fun outboundSanitizesLocalArtAndCoversWithoutDroppingTheRecord() = runBlocking {
        val root = tempRoot("mlib-outbound-sanitize")
        val library = library(root)
        try {
            library.reload()
            val album = UUID.randomUUID().toString()
            val playlist = UUID.randomUUID().toString()
            val longCover = "data:image/jpeg;base64," + "A".repeat(400_001)
            DesktopDatabase(File(root, "library.db")).use { db ->
                library.sync.edit(
                    db,
                    mapOf(
                        "track/1:10" to descriptor("1:10", 1, 10, "/tmp/local-art.jpg"),
                        "album/$album/metadata" to
                            JSONObject()
                                .put("title", "Album")
                                .put("artist", "Artist")
                                .put("year", "2020")
                                .put("cover", "file:///tmp/cover.jpg")
                                .put("genre", "Rock")
                                .put("auto", false)
                                .put("created", 1L)
                                .put("updated", 2L),
                        "playlist/$playlist/metadata" to
                            JSONObject()
                                .put("description", "List")
                                .put("cover", longCover),
                    ),
                )
            }
            val records = library.sync.records()
            val track = recordsValue(records, "track/1:10") as JSONObject
            val albumValue = recordsValue(records, "album/$album/metadata") as JSONObject
            val playlistValue =
                recordsValue(records, "playlist/$playlist/metadata") as JSONObject
            assertEquals("", track.getString("art"))
            assertEquals("", albumValue.getString("cover"))
            assertEquals("", playlistValue.getString("cover"))
            assertTrue(records.none { it.value.contains("/tmp/local-art") })
            assertTrue(records.none { it.value.contains("file:///tmp") })
            // The record itself stays valid and decodable; only the unsafe field is omitted.
            assertEquals(1, LibrarySync.decode(JSONArray().put(records.first { it.key == "track/1:10" }.json())).size)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun validDataArtRoundTripsAndLocalPathDoesNot() = runBlocking {
        val root = tempRoot("mlib-art-roundtrip")
        val library = library(root)
        try {
            library.reload()
            val art = "data:image/jpeg;base64," + "A".repeat(2_000)
            DesktopDatabase(File(root, "library.db")).use { db ->
                library.sync.edit(
                    db,
                    mapOf(
                        "track/1:10" to descriptor("1:10", 1, 10, art),
                        "track/1:11" to descriptor("1:11", 1, 11, "/home/user/art.jpg"),
                    ),
                )
            }
            val records = library.sync.records()
            val valid = records.first { it.key == "track/1:10" }
            val local = records.first { it.key == "track/1:11" }
            val decodedValid = LibrarySync.decode(JSONArray().put(valid.json())).single()
            val decodedLocal = LibrarySync.decode(JSONArray().put(local.json())).single()
            assertEquals(
                art,
                (JSONObject(decodedValid.value).get("v") as JSONObject).getString("art"),
            )
            assertEquals(
                "",
                (JSONObject(decodedLocal.value).get("v") as JSONObject).getString("art"),
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun invalidRecordIsDroppedInsteadOfAbortingThePacket() {
        val invalid =
            JSONArray()
                .put("track/1:10")
                .put(1L)
                .put(writer)
                .put(descriptor("1:10", 1, 10, "file:///tmp/art.jpg"))
        val valid = JSONArray().put("setting/theme").put(2L).put(writer).put("dark")
        val packet = JSONArray().put(invalid).put(valid)
        assertTrue(runCatching { LibrarySync.decode(packet) }.isFailure)
        val decoded = LibrarySync.decodeLenient(packet)
        assertEquals(listOf("setting/theme"), decoded.map { it.key })
    }

    @Test
    fun playlistRemovalConvergesAcrossTwoDevices() = runBlocking {
        val rootA = tempRoot("mlib-removal-a")
        val rootB = tempRoot("mlib-removal-b")
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            val first = Track("1:10", 1, 10, 100, "First", "Artist", 180, 1_000, "Source", 1)
            val second = Track("1:11", 1, 11, 101, "Second", "Artist", 180, 1_000, "Source", 2)
            a.upsert(listOf(first, second))
            a.reload()
            val playlist = a.createPlaylist("List", listOf(first.id, second.id))
            b.sync.merge(a.sync.records())
            b.reload()
            assertEquals(listOf(first.id, second.id), b.state.value.playlists.single().tracks)

            a.removeFromPlaylist(playlist, first.id)
            b.sync.merge(a.sync.records())
            b.reload()
            assertEquals(listOf(second.id), b.state.value.playlists.single().tracks)

            // A stale peer cannot resurrect the removed track when its records flow back.
            a.sync.merge(b.sync.records())
            a.reload()
            assertEquals(listOf(second.id), a.state.value.playlists.single().tracks)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun materializationAppliesRemovalEvenWithAnOldOrderRecord() = runBlocking {
        val root = tempRoot("mlib-removal-order")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            val playlist = library.createPlaylist("List", listOf(track.id))
            val uid =
                library.sync.records().single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
            val orderClock =
                library.sync.records().single { it.key == "playlist/$uid/order" }.clock
            val removal =
                LibrarySync.Record(
                    "playlist/$uid/member/${track.id}",
                    orderClock + 10,
                    writer,
                    """{"v":false}""",
                )
            library.sync.merge(listOf(removal))
            library.reload()
            assertTrue(library.state.value.playlists.single().tracks.isEmpty())
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun blankRemoteArtworkDoesNotErasePeerArtwork() = runBlocking {
        val rootA = tempRoot("mlib-blank-art-a")
        val rootB = tempRoot("mlib-blank-art-b")
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            val art = "https://example.test/art.jpg"
            val cover = "https://example.test/cover.jpg"
            val track =
                Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1, art = art)
            a.upsert(listOf(track))
            a.reload()
            a.createPlaylist("List", listOf(track.id), coverUrl = cover)
            a.reload()

            // B receives the valid values, then writes sanitized blanks (as if its local
            // artwork were a path the outbound sanitizer had to drop).
            b.sync.merge(a.sync.records())
            b.reload()
            val uid =
                b.sync.records()
                    .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
            DesktopDatabase(File(rootB, "library.db")).use { db ->
                b.sync.edit(
                    db,
                    mapOf(
                        "track/${track.id}" to descriptor(track.id, 1, 10, ""),
                        "playlist/$uid/metadata" to
                            JSONObject().put("description", "List").put("cover", ""),
                    ),
                )
            }

            // The blank records are newer, but they must not erase A's valid artwork.
            a.sync.merge(b.sync.records())
            a.reload()
            assertEquals(art, a.state.value.tracks.single { it.id == track.id }.art)
            assertEquals(cover, a.state.value.playlists.single().coverUrl)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun blankRemoteAlbumMetadataDoesNotErasePeerValues() = runBlocking {
        val rootA = tempRoot("mlib-blank-album-a")
        val rootB = tempRoot("mlib-blank-album-b")
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            val album =
                a.createOrUpdateAlbum(
                    "Album",
                    "Artist",
                    emptyList(),
                    year = "1999",
                    coverUrl = "https://example.test/cover.jpg",
                    genre = "Rock",
                )
            b.sync.merge(a.sync.records())
            b.reload()
            val blank =
                JSONObject()
                    .put("title", "Album")
                    .put("artist", "Artist")
                    .put("year", "")
                    .put("cover", "")
                    .put("genre", "")
                    .put("auto", false)
                    .put("created", 1L)
                    .put("updated", 2L)
            val clock = b.sync.records().maxOf { it.clock } + 1
            // SYNC-05 regression: inject the remote blank record directly.
            b.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "album/$album/metadata",
                        clock,
                        writer,
                        JSONObject().put("v", blank).toString(),
                    )
                )
            )
            a.sync.merge(b.sync.records())
            a.reload()
            val remote = a.state.value.albums.single()
            assertEquals("1999", remote.year)
            assertEquals("https://example.test/cover.jpg", remote.coverUrl)
            assertEquals("Rock", remote.genre)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun repairEmptyCollectionsIgnoresStaleOrdersAfterRemoval() = runBlocking {
        val root = tempRoot("mlib-repair-removal")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            val playlist = library.createPlaylist("List", listOf(track.id))
            library.reload()
            val uid =
                library.sync.records()
                    .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
            library.removeFromPlaylist(playlist, track.id)
            library.reload()
            assertTrue(library.state.value.playlists.single().tracks.isEmpty())

            // A stale peer re-sends the old order with a newer clock. Repair must not
            // rebuild a member whose false membership record is still current.
            val clock = library.sync.records().maxOf { it.clock } + 1
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "playlist/$uid/order",
                        clock,
                        writer,
                        """{"v":["${track.id}"]}""",
                    )
                )
            )
            library.reload()
            library.sync.repairEmptyCollections()
            library.reload()
            assertTrue(library.state.value.playlists.single().tracks.isEmpty())
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun snapshotSanitizesLegacyLocalArtwork() = runBlocking {
        val root = tempRoot("mlib-legacy-art")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val legacy = descriptor("1:10", 1, 10, "/tmp/legacy-art.jpg").toString()
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)",
                    arrayOf<Any>(
                        1L,
                        "track/1:10",
                        1L,
                        writer,
                        """{"v":$legacy}""",
                    ),
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)",
                    arrayOf<Any>(1L, "favorite/1:10", 1L, writer, """{"v":true}"""),
                )
            }
            val snapshot = library.sync.snapshotRecords()
            val track = recordsValue(snapshot, "track/1:10") as JSONObject
            assertEquals("", track.getString("art"))
            assertTrue(snapshot.none { it.value.contains("/tmp/legacy-art") })
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun albumMetadataWithBlankFieldsDoesNotEraseRemoteValues() = runBlocking {
        val rootA = tempRoot("mlib-album-meta-a")
        val rootB = tempRoot("mlib-album-meta-b")
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            val id =
                a.createOrUpdateAlbum(
                    "Album",
                    "Artist",
                    emptyList(),
                    year = "1999",
                    coverUrl = "https://example.test/cover.jpg",
                    genre = "Rock",
                )
            b.sync.merge(a.sync.records())
            b.reload()
            a.updateAlbumMetadata(id, "Album", "Artist", year = "", coverUrl = "", genre = "")
            a.reload()
            val local = a.state.value.albums.single()
            assertEquals("1999", local.year)
            assertEquals("https://example.test/cover.jpg", local.coverUrl)
            assertEquals("Rock", local.genre)

            b.sync.merge(a.sync.records())
            b.reload()
            val remote = b.state.value.albums.single()
            assertEquals("1999", remote.year)
            assertEquals("https://example.test/cover.jpg", remote.coverUrl)
            assertEquals("Rock", remote.genre)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun tombstonesArePermanentByDesign() {
        val key = "playlist/00000000-0000-0000-0000-000000000099/deleted"
        val tombstone = LibrarySync.Record(key, 1, writer, """{"v":true}""")
        val laterLive = LibrarySync.Record(key, Long.MAX_VALUE / 8, writer, """{"v":false}""")
        assertTrue(tombstone.supersedes(laterLive))
        assertFalse(laterLive.supersedes(tombstone))
    }

    @Test
    fun detachKeepsPlaylistsAcrossAccounts() = runBlocking {
        val root = tempRoot("mlib-detach")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(100L)
            library.createPlaylist("Keep me", emptyList())
            library.sync.detach()
            library.reload()
            assertEquals(0L, library.sync.account)
            assertEquals(listOf("Keep me"), library.state.value.playlists.map { it.name })

            library.sync.bind(200L)
            library.reload()
            assertEquals(200L, library.sync.account)
            assertEquals(listOf("Keep me"), library.state.value.playlists.map { it.name })
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun snapshotRetainsTracksReferencedOnlyByOrder() = runBlocking {
        val root = tempRoot("mlib-order-retention")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            val uid = UUID.randomUUID().toString()
            DesktopDatabase(File(root, "library.db")).use { db ->
                library.sync.edit(
                    db,
                    mapOf(
                        "track/${track.id}" to checkNotNull(library.sync.descriptor(db, track.id)),
                        "playlist/$uid/order" to JSONArray().put(track.id),
                    ),
                )
            }
            val snapshot = library.sync.snapshotRecords()
            assertTrue(snapshot.any { it.key == "track/${track.id}" })
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun materializationSkipsGhostMembersAndCleansOrphans() = runBlocking {
        val root = tempRoot("mlib-orphans")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            val album = library.createOrUpdateAlbum("Album", "Artist", listOf(track.id))
            val playlist = library.createPlaylist("List", listOf(track.id))
            val playlistUid =
                DesktopDatabase(File(root, "library.db")).use { db ->
                    db.rawQuery("SELECT sync_id FROM playlists WHERE id=?", arrayOf(playlist.toString()))
                        .use { it.moveToFirst(); it.getString(0) }
                }
            val settingsClock =
                library.sync.records().maxOf { it.clock }
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "album/$album/order",
                        settingsClock + 10,
                        writer,
                        """{"v":["${track.id}","2:20"]}""",
                    ),
                    LibrarySync.Record(
                        "playlist/$playlistUid/order",
                        settingsClock + 11,
                        writer,
                        """{"v":["${track.id}","2:20"]}""",
                    ),
                    LibrarySync.Record(
                        "setting/theme",
                        settingsClock + 12,
                        writer,
                        """{"v":"dark"}""",
                    ),
                )
            )
            library.reload()
            assertEquals(listOf(track.id), library.state.value.albums.single().tracks)
            assertEquals(listOf(track.id), library.state.value.playlists.single().tracks)

            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,2)",
                    arrayOf<Any>(album, "3:30"),
                )
                db.execSQL(
                    "INSERT INTO playlist_tracks(playlist,track,position) VALUES(?,?,2)",
                    arrayOf<Any>(playlist, "3:30"),
                )
            }
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "setting/theme",
                        settingsClock + 20,
                        writer,
                        """{"v":"light"}""",
                    )
                )
            )
            DesktopDatabase(File(root, "library.db")).use { db ->
                val albumGhost =
                    db.rawQuery("SELECT COUNT(*) FROM album_tracks WHERE track='3:30'", null)
                        .use { it.moveToFirst(); it.getInt(0) }
                val playlistGhost =
                    db.rawQuery("SELECT COUNT(*) FROM playlist_tracks WHERE track='3:30'", null)
                        .use { it.moveToFirst(); it.getInt(0) }
                assertEquals(0, albumGhost)
                assertEquals(0, playlistGhost)
            }
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTracksTransfersDownloadsAndPlaybackProgress() = runBlocking {
        val root = tempRoot("mlib-merge-downloads")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val keeper = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            val duplicate = Track("1:11", 1, 11, 101, "Song", "Artist", 180, 1_000, "Source", 2)
            library.upsert(listOf(keeper, duplicate))
            library.reload()
            library.enqueue(listOf(duplicate.id))
            library.savePlaybackProgress(
                mapOf(duplicate.id to PlaybackProgress(1_500, 5_000, "key", 1_000))
            )

            library.mergeTracks(keeper.id, listOf(duplicate.id))

            assertEquals(listOf(keeper.id), library.pending())
            val progress = library.playbackProgress()
            assertEquals(
                PlaybackProgress(1_500, 5_000, "key", 1_000),
                progress.getValue(keeper.id),
            )
            assertFalse(duplicate.id in progress)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTrackGroupsMergesAllGroupsInOneCall() = runBlocking {
        val root = tempRoot("mlib-merge-groups")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val keeper1 = Track("1:20", 1, 20, 120, "First", "Artist", 180, 1_000, "Source", 1)
            val duplicate1 =
                Track(
                    "1:21", 1, 21, 121, "First", "Artist", 180, 1_000, "Source", 2,
                    art = "https://example.test/first.jpg",
                    year = 1990,
                    genre = "Rock",
                    yearSource = "TAG",
                    genreSource = "TAG",
                )
            val keeper2 = Track("1:22", 1, 22, 122, "Second", "Artist", 180, 1_000, "Source", 3)
            val duplicate2 =
                Track(
                    "1:23", 1, 23, 123, "Second", "Artist", 180, 1_000, "Source", 4,
                    art = "https://example.test/second.jpg",
                    year = 2000,
                    genre = "Jazz",
                    yearSource = "USER",
                    genreSource = "USER",
                )
            library.upsert(listOf(keeper1, duplicate1, keeper2, duplicate2))
            library.reload()

            val merged =
                library.mergeTrackGroups(
                    listOf(
                        keeper1.id to listOf(duplicate1.id),
                        keeper2.id to listOf(duplicate2.id),
                    )
                )

            assertEquals(2, merged)
            library.reload()
            val byId = library.state.value.byId
            assertFalse(duplicate1.id in byId)
            assertFalse(duplicate2.id in byId)
            val first = byId.getValue(keeper1.id)
            assertEquals(1990, first.year)
            assertEquals("Rock", first.genre)
            assertEquals("https://example.test/first.jpg", first.art)
            val second = byId.getValue(keeper2.id)
            assertEquals(2000, second.year)
            assertEquals("Jazz", second.genre)
            assertEquals("https://example.test/second.jpg", second.art)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTrackGroupsCoalescesPlansSharingKeeper() = runBlocking {
        val root = tempRoot("mlib-merge-coalesce")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val audio = File(root, "donor.mp3").apply { writeBytes(ByteArray(16) { 2 }) }
            val keeper = Track("1:40", 1, 40, 140, "Song", "Artist", 180, 1_000, "Source", 1)
            val tagDonor =
                Track(
                    "1:41", 1, 41, 141, "Song", "Artist", 180, 1_000, "Source", 2,
                    year = 1999,
                    yearSource = "TAG",
                )
            val userDonor =
                Track(
                    "1:42", 1, 42, 142, "Song", "Artist", 180, audio.length(), "Source", 3,
                    art = "https://example.test/user.jpg",
                    path = audio.absolutePath,
                    year = 2000,
                    yearSource = "USER",
                )
            library.upsert(listOf(keeper, tagDonor, userDonor))
            library.reload()

            val merged =
                library.mergeTrackGroups(
                    listOf(
                        keeper.id to listOf(tagDonor.id),
                        keeper.id to listOf(userDonor.id),
                    )
                )

            assertEquals(2, merged)
            library.reload()
            val byId = library.state.value.byId
            assertFalse(tagDonor.id in byId)
            assertFalse(userDonor.id in byId)
            val coalesced = byId.getValue(keeper.id)
            assertEquals(2000, coalesced.year)
            assertEquals("USER", coalesced.yearSource)
            assertEquals(audio.absolutePath, coalesced.path)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTrackGroupsKeepsBestDonorRegardlessOfPlanOrder() = runBlocking {
        val root = tempRoot("mlib-merge-coalesce-order")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val keeper = Track("1:44", 1, 44, 144, "Song", "Artist", 180, 1_000, "Source", 1)
            val tagDonor =
                Track(
                    "1:45", 1, 45, 145, "Song", "Artist", 180, 1_000, "Source", 2,
                    year = 1999,
                    yearSource = "TAG",
                )
            val userDonor =
                Track(
                    "1:46", 1, 46, 146, "Song", "Artist", 180, 1_000, "Source", 3,
                    year = 2000,
                    yearSource = "USER",
                )
            library.upsert(listOf(keeper, tagDonor, userDonor))
            library.reload()

            // The higher-ranked USER donor is planned first; a stale per-plan snapshot would
            // let the later TAG plan overwrite it with 1999.
            val merged =
                library.mergeTrackGroups(
                    listOf(
                        keeper.id to listOf(userDonor.id),
                        keeper.id to listOf(tagDonor.id),
                    )
                )

            assertEquals(2, merged)
            library.reload()
            val coalesced = library.state.value.byId.getValue(keeper.id)
            assertEquals(2000, coalesced.year)
            assertEquals("USER", coalesced.yearSource)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTrackGroupsRemovesRepeatedDuplicateOnce() = runBlocking {
        val root = tempRoot("mlib-merge-claimed")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val keeper = Track("1:50", 1, 50, 150, "Song", "Artist", 180, 1_000, "Source", 1)
            val first = Track("1:51", 1, 51, 151, "Song", "Artist", 180, 1_000, "Source", 2)
            val second = Track("1:52", 1, 52, 152, "Song", "Artist", 180, 1_000, "Source", 3)
            library.upsert(listOf(keeper, first, second))
            library.reload()

            val merged =
                library.mergeTrackGroups(
                    listOf(
                        keeper.id to listOf(first.id, second.id),
                        keeper.id to listOf(first.id),
                    )
                )

            assertEquals(2, merged)
            library.reload()
            val byId = library.state.value.byId
            assertFalse(first.id in byId)
            assertFalse(second.id in byId)
            assertTrue(keeper.id in byId)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTrackGroupsAdoptsPathWithoutOverwritingKeeperArt() = runBlocking {
        val root = tempRoot("mlib-merge-path-art")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val firstAudio = File(root, "first.mp3").apply { writeBytes(ByteArray(12) { 1 }) }
            val secondAudio = File(root, "second.mp3").apply { writeBytes(ByteArray(14) { 2 }) }
            val keeperWithArt =
                Track(
                    "1:60", 1, 60, 160, "First", "Artist", 180, 1_000, "Source", 1,
                    art = "https://example.test/keep.jpg",
                )
            val pathDonor =
                Track(
                    "1:61", 1, 61, 161, "First", "Artist", 180, firstAudio.length(), "Source", 2,
                    art = "https://example.test/other.jpg",
                    path = firstAudio.absolutePath,
                )
            val keeperWithoutArt =
                Track("1:62", 1, 62, 162, "Second", "Artist", 180, 1_000, "Source", 3)
            val fillingDonor =
                Track(
                    "1:63", 1, 63, 163, "Second", "Artist", 180, secondAudio.length(), "Source", 4,
                    art = "https://example.test/filled.jpg",
                    path = secondAudio.absolutePath,
                )
            library.upsert(listOf(keeperWithArt, pathDonor, keeperWithoutArt, fillingDonor))
            library.reload()

            assertEquals(1, library.mergeTracks(keeperWithArt.id, listOf(pathDonor.id)))
            library.reload()
            val keptArt = library.state.value.byId.getValue(keeperWithArt.id)
            assertEquals(firstAudio.absolutePath, keptArt.path)
            assertEquals("https://example.test/keep.jpg", keptArt.art)

            assertEquals(1, library.mergeTracks(keeperWithoutArt.id, listOf(fillingDonor.id)))
            library.reload()
            val filledArt = library.state.value.byId.getValue(keeperWithoutArt.id)
            assertEquals(secondAudio.absolutePath, filledArt.path)
            assertEquals("https://example.test/filled.jpg", filledArt.art)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTrackGroupsNeverTombstonesAReservedKeeper() = runBlocking {
        val root = tempRoot("mlib-merge-reserved-keeper")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val keeper = Track("1:70", 1, 70, 170, "Song", "Artist", 180, 1_000, "Source", 1)
            val donor =
                Track(
                    "1:71", 1, 71, 171, "Song", "Artist", 180, 1_000, "Source", 2,
                    year = 1999,
                    yearSource = "TAG",
                )
            val otherKeeper = Track("1:72", 1, 72, 172, "Song", "Artist", 180, 1_000, "Source", 3)
            library.upsert(listOf(keeper, donor, otherKeeper))
            library.reload()

            // The second plan tries to use the first keeper as its donor. Keeper ids are
            // reserved, so it is filtered out and that plan has no donor.
            val merged =
                library.mergeTrackGroups(
                    listOf(
                        keeper.id to listOf(donor.id),
                        otherKeeper.id to listOf(keeper.id),
                    )
                )

            assertEquals(1, merged)
            library.reload()
            val byId = library.state.value.byId
            assertTrue(keeper.id in byId)
            assertFalse(donor.id in byId)
            assertTrue(otherKeeper.id in byId)
            val mergedKeeper = byId.getValue(keeper.id)
            assertEquals(1999, mergedKeeper.year)
            assertEquals("TAG", mergedKeeper.yearSource)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTrackGroupsRanksPathDonorAndArtIndependently() = runBlocking {
        val root = tempRoot("mlib-merge-ranked-path-art")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val smallAudio = File(root, "small.mp3").apply { writeBytes(ByteArray(10) { 1 }) }
            val largeAudio = File(root, "large.mp3").apply { writeBytes(ByteArray(20) { 2 }) }
            val keeper = Track("1:80", 1, 80, 180, "Song", "Artist", 180, 1_000, "Source", 1)
            // Best path donor: larger and already available. Marked temporary so its offline
            // copy does not also make it the best art donor.
            val pathDonor =
                Track(
                    "1:81", 1, 81, 181, "Song", "Artist", 180, largeAudio.length(), "Source", 2,
                    art = "B",
                    path = largeAudio.absolutePath,
                    fileKey = "path-donor-key",
                )
            // Better art rank because it is a non-temporary offline copy, even though it is
            // smaller and therefore not the chosen path donor.
            val artDonor =
                Track(
                    "1:82", 1, 82, 182, "Song", "Artist", 180, smallAudio.length(), "Source", 3,
                    art = "C",
                    path = smallAudio.absolutePath,
                )
            library.upsert(listOf(keeper, pathDonor, artDonor))
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT INTO temporary_audio(file_key,remote_id,path) VALUES('path-donor-key','r',?)",
                    arrayOf<Any>(largeAudio.absolutePath),
                )
            }
            library.reload()

            assertEquals(2, library.mergeTracks(keeper.id, listOf(pathDonor.id, artDonor.id)))
            library.reload()
            val merged = library.state.value.byId.getValue(keeper.id)
            assertEquals(largeAudio.absolutePath, merged.path)
            assertEquals("C", merged.art)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTrackGroupsKeepsKeeperArtWhenPresent() = runBlocking {
        val root = tempRoot("mlib-merge-keep-art")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val audio = File(root, "donor.mp3").apply { writeBytes(ByteArray(12) { 3 }) }
            val keeper =
                Track(
                    "1:90", 1, 90, 190, "Song", "Artist", 180, 1_000, "Source", 1,
                    art = "KEEP",
                )
            val donor =
                Track(
                    "1:91", 1, 91, 191, "Song", "Artist", 180, audio.length(), "Source", 2,
                    art = "DONOR",
                    path = audio.absolutePath,
                )
            library.upsert(listOf(keeper, donor))
            library.reload()

            assertEquals(1, library.mergeTracks(keeper.id, listOf(donor.id)))
            library.reload()
            val merged = library.state.value.byId.getValue(keeper.id)
            assertEquals(audio.absolutePath, merged.path)
            assertEquals("KEEP", merged.art)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergeTracksFillsMissingMetadataFromDonor() = runBlocking {
        val root = tempRoot("mlib-merge-metadata")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val keeper = Track("1:30", 1, 30, 130, "Song", "Artist", 180, 1_000, "Source", 1)
            val duplicate =
                Track(
                    "1:31", 1, 31, 131, "Song", "Artist", 180, 1_000, "Source", 2,
                    art = "https://example.test/donor.jpg",
                    year = 1999,
                    genre = "Rock",
                    yearSource = "USER",
                    genreSource = "TAG",
                )
            val lockedKeeper =
                Track(
                    "1:32", 1, 32, 132, "Locked", "Artist", 180, 1_000, "Source", 3,
                    art = "https://example.test/keep.jpg",
                    year = 2001,
                    yearLocked = true,
                    genre = "Jazz",
                    genreLocked = true,
                )
            val lockedDonor =
                Track(
                    "1:33", 1, 33, 133, "Locked", "Artist", 180, 1_000, "Source", 4,
                    art = "https://example.test/other.jpg",
                    year = 1980,
                    genre = "Pop",
                    yearSource = "USER",
                    genreSource = "USER",
                )
            library.upsert(listOf(keeper, duplicate, lockedKeeper, lockedDonor))
            library.reload()

            assertEquals(1, library.mergeTracks(keeper.id, listOf(duplicate.id)))
            library.reload()
            val filled = library.state.value.byId.getValue(keeper.id)
            assertEquals(1999, filled.year)
            assertEquals("USER", filled.yearSource)
            assertEquals("Rock", filled.genre)
            assertEquals("TAG", filled.genreSource)
            assertEquals("https://example.test/donor.jpg", filled.art)

            assertEquals(1, library.mergeTracks(lockedKeeper.id, listOf(lockedDonor.id)))
            library.reload()
            val locked = library.state.value.byId.getValue(lockedKeeper.id)
            assertEquals(2001, locked.year)
            assertEquals("Jazz", locked.genre)
            assertEquals("https://example.test/keep.jpg", locked.art)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun mergedTrackTombstoneWinsOverLocalReindex() = runBlocking {
        val root = tempRoot("mlib-merge-tombstone")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val keeper = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            val duplicate = Track("1:11", 1, 11, 101, "Song", "Artist", 180, 1_000, "Source", 2)
            val other = Track("1:12", 1, 12, 102, "Other", "Artist", 180, 1_000, "Source", 3)
            library.upsert(listOf(keeper, duplicate, other))
            library.reload()

            assertEquals(1, library.mergeTracks(keeper.id, listOf(duplicate.id)))
            library.reload()
            assertFalse(duplicate.id in library.state.value.byId)

            val fresh = Track("1:13", 1, 13, 103, "Fresh", "Artist", 180, 1_000, "Source", 4)
            library.upsert(listOf(duplicate, other.copy(title = "Other Updated"), fresh))
            library.reload()

            assertFalse(duplicate.id in library.state.value.byId)
            assertEquals("Other Updated", library.state.value.byId.getValue(other.id).title)
            assertTrue(fresh.id in library.state.value.byId)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun pruneProfilePreviewsRetainsAlbumMembers() = runBlocking {
        val root = tempRoot("mlib-prune-album")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val profileId = 1L
            val trackId = "profile:$profileId:" + "a".repeat(64)
            DesktopDatabase(File(root, "library.db")).use { db ->
                for (id in 1L..13L)
                    db.execSQL(
                        "INSERT INTO profiles(id,title,username,photo,selected,audio_count,loaded_at,opened_at) VALUES(?,?, '', '',0,0,?,?)",
                        arrayOf<Any>(id, "Profile $id", if (id == 1L) 1L else 0L, id),
                    )
                db.execSQL(
                    "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES('album-1','Album','Artist','','','',0,1,1,1)"
                )
                db.execSQL(
                    "INSERT INTO tracks(id,chat,message,file,title,artist,duration,size,source,date,path,liked,profile_user) VALUES(?,0,0,0,'Song','Artist',180,1000,'Profile',0,'',0,?)",
                    arrayOf<Any>(trackId, profileId),
                )
                db.execSQL(
                    "INSERT INTO album_tracks(album_id,track,position) VALUES('album-1',?,0)",
                    arrayOf<Any>(trackId),
                )
            }
            val removed = library.pruneProfilePreviews(emptySet())
            assertFalse(trackId in removed)
            DesktopDatabase(File(root, "library.db")).use { db ->
                val track =
                    db.rawQuery("SELECT COUNT(*) FROM tracks WHERE id=?", arrayOf(trackId))
                        .use { it.moveToFirst(); it.getInt(0) }
                val membership =
                    db.rawQuery(
                            "SELECT COUNT(*) FROM album_tracks WHERE track=?",
                            arrayOf(trackId),
                        )
                        .use { it.moveToFirst(); it.getInt(0) }
                assertEquals(1, track)
                assertEquals(1, membership)
            }
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun playlistMixConvergesAndMetadataEditsDoNotClobberEachOther() = runBlocking {
        val rootA = tempRoot("mlib-mix-a")
        val rootB = tempRoot("mlib-mix-b")
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            a.upsert(listOf(track))
            a.reload()
            val playlist = a.createPlaylist("Mix List", listOf(track.id))
            b.sync.merge(a.sync.records())
            b.reload()
            assertFalse(a.state.value.playlists.single().mixEnabled)
            assertFalse(b.state.value.playlists.single().mixEnabled)

            a.setPlaylistMixEnabled(playlist, true)
            assertEquals(
                true,
                recordsValue(
                    a.sync.records(),
                    "playlist/${a.sync.records().single { it.key.endsWith("/name") }.key.split('/')[1]}/mix",
                ),
            )
            b.sync.merge(a.sync.records())
            b.reload()
            assertTrue(b.state.value.playlists.single().mixEnabled)

            // Separate metadata key: description edits never clobber Mix and Mix never rewrites metadata.
            a.updatePlaylistMetadata(playlist, "Description A", "https://example.test/a.jpg")
            b.sync.merge(a.sync.records())
            b.reload()
            assertTrue(b.state.value.playlists.single().mixEnabled)
            assertEquals("Description A", b.state.value.playlists.single().description)

            val bUid =
                b.sync.records()
                    .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
            val mixRecord = b.sync.records().single { it.key == "playlist/$bUid/mix" }
            val metadataRecord = b.sync.records().single { it.key == "playlist/$bUid/metadata" }
            assertEquals("""{"v":true}""", mixRecord.value)

            b.updatePlaylistMetadata(playlist, "Description B", "")
            val metadataAfterEdit = b.sync.records().single { it.key == "playlist/$bUid/metadata" }
            assertTrue(metadataAfterEdit.clock > metadataRecord.clock)
            assertEquals(mixRecord.clock, b.sync.records().single { it.key == "playlist/$bUid/mix" }.clock)
            assertEquals("""{"v":true}""", b.sync.records().single { it.key == "playlist/$bUid/mix" }.value)
            a.sync.merge(b.sync.records())
            a.reload()
            assertTrue(a.state.value.playlists.single().mixEnabled)
            assertEquals("Description B", a.state.value.playlists.single().description)

            b.setPlaylistMixEnabled(playlist, false)
            val mixAfterToggle = b.sync.records().single { it.key == "playlist/$bUid/mix" }
            assertEquals("""{"v":false}""", mixAfterToggle.value)
            assertEquals(
                metadataAfterEdit.clock,
                b.sync.records().single { it.key == "playlist/$bUid/metadata" }.clock,
            )
            a.sync.merge(b.sync.records())
            a.reload()
            assertFalse(a.state.value.playlists.single().mixEnabled)
            assertEquals("Description B", a.state.value.playlists.single().description)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun playlistMixConflictUsesClockAndStableWriterTieBreak() = runBlocking {
        val root = tempRoot("mlib-mix-conflict")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val playlist = library.createPlaylist("Mix", emptyList(), mixEnabled = true)
            val uid =
                library.sync.records()
                    .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
            val writerA = "00000000-0000-0000-0000-000000000001"
            val writerB = "00000000-0000-0000-0000-000000000002"
            val older = LibrarySync.Record("playlist/$uid/mix", 10, writerB, """{"v":false}""")
            val newer = LibrarySync.Record("playlist/$uid/mix", 11, writerA, """{"v":true}""")
            val tieA = LibrarySync.Record("playlist/$uid/mix", 12, writerA, """{"v":true}""")
            val tieB = LibrarySync.Record("playlist/$uid/mix", 12, writerB, """{"v":false}""")
            assertTrue(newer.supersedes(older))
            assertFalse(older.supersedes(newer))
            assertTrue(tieB.supersedes(tieA))
            assertFalse(tieA.supersedes(tieB))

            val clock = library.sync.records().maxOf { it.clock } + 10
            library.sync.merge(
                listOf(
                    tieA.copy(clock = clock),
                    tieB.copy(clock = clock),
                )
            )
            library.reload()
            assertFalse(library.state.value.playlists.single { it.id == playlist }.mixEnabled)
            assertEquals("""{"v":false}""", library.sync.records().single { it.key == "playlist/$uid/mix" }.value)

            val newerClock = clock + 5
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "playlist/$uid/mix",
                        newerClock,
                        writerA,
                        """{"v":true}""",
                    )
                )
            )
            library.reload()
            assertTrue(library.state.value.playlists.single { it.id == playlist }.mixEnabled)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun oldPlaylistRecordsWithoutMixDefaultToFalse() = runBlocking {
        val root = tempRoot("mlib-old-playlist-mix")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val uid = UUID.randomUUID().toString()
            val clock = library.sync.records().maxOfOrNull { it.clock } ?: 0L
            library.sync.merge(
                listOf(
                    LibrarySync.Record("playlist/$uid/name", clock + 1, writer, """{"v":"Legacy"}"""),
                    LibrarySync.Record(
                        "playlist/$uid/metadata",
                        clock + 2,
                        writer,
                        JSONObject().put("v", JSONObject().put("description", "Old").put("cover", "")).toString(),
                    ),
                    LibrarySync.Record("playlist/$uid/order", clock + 3, writer, """{"v":[]}"""),
                )
            )
            library.reload()
            val playlist = library.state.value.playlists.single()
            assertEquals("Legacy", playlist.name)
            assertEquals("Old", playlist.description)
            assertFalse(playlist.mixEnabled)
            assertTrue(library.sync.records().none { it.key == "playlist/$uid/mix" })
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun detachAndTombstonePreservePlaylistMix() = runBlocking {
        val rootA = tempRoot("mlib-mix-detach-a")
        val rootB = tempRoot("mlib-mix-detach-b")
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(100L)
            b.sync.bind(100L)
            val playlist = a.createPlaylist("Mix List", emptyList(), mixEnabled = true)
            b.sync.merge(a.sync.records())
            b.reload()
            assertTrue(b.state.value.playlists.single().mixEnabled)

            val uid =
                a.sync.records()
                    .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
            a.deletePlaylist(playlist)
            a.reload()
            assertTrue(a.state.value.playlists.isEmpty())
            b.sync.merge(a.sync.records())
            b.reload()
            assertTrue(b.state.value.playlists.isEmpty())
            val tombstoneClock = b.sync.records().maxOf { it.clock } + 20
            b.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "playlist/$uid/mix",
                        tombstoneClock,
                        writer,
                        """{"v":true}""",
                    )
                )
            )
            b.reload()
            assertTrue(b.state.value.playlists.isEmpty())
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }

        val detachRoot = tempRoot("mlib-mix-detach-account")
        val detached = library(detachRoot)
        try {
            detached.reload()
            detached.sync.bind(100L)
            detached.createPlaylist("Detached Mix", emptyList(), mixEnabled = true)
            detached.sync.detach()
            detached.reload()
            assertEquals(0L, detached.sync.account)
            assertTrue(detached.state.value.playlists.single().mixEnabled)
            detached.sync.bind(200L)
            detached.reload()
            assertEquals(200L, detached.sync.account)
            assertTrue(detached.state.value.playlists.single().mixEnabled)
        } finally {
            detached.close()
            detachRoot.deleteRecursively()
        }
    }

    @Test
    fun exportOmitsLocalReferencesByDefault() = runBlocking {
        val root = tempRoot("mlib-export")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val audio = File(root, "private-audio.mp3").apply { writeBytes(ByteArray(16) { 1 }) }
            val track =
                Track(
                    "123:456",
                    123,
                    456,
                    100,
                    "Song",
                    "Artist",
                    180,
                    audio.length(),
                    "Source",
                    1,
                    art = "/tmp/private-art.jpg",
                    path = audio.absolutePath,
                    fileKey = "private-file-key",
                )
            library.upsert(listOf(track))
            library.createOrUpdateAlbum(
                "Album",
                "Artist",
                listOf(track.id),
                year = "2024",
                coverUrl = "/tmp/private-album-cover.jpg",
            )
            library.createPlaylist(
                "List",
                listOf(track.id),
                coverUrl = "/tmp/private-playlist-cover.jpg",
            )
            library.reload()

            val json = library.exportJson()
            assertFalse(json.contains("\"path\""))
            assertFalse(json.contains("\"file_key\""))
            assertFalse(json.contains("\"chat\""))
            assertFalse(json.contains("\"message\""))
            assertFalse(json.contains("\"cover\""))
            assertFalse(json.contains("private-file-key"))
            assertFalse(json.contains(audio.absolutePath))
            assertFalse(json.contains("/tmp/private-album-cover.jpg"))
            assertFalse(json.contains("/tmp/private-playlist-cover.jpg"))

            val diagnostic = library.exportJson(includeDiagnostics = true)
            assertTrue(diagnostic.contains("\"path\""))
            assertTrue(diagnostic.contains("private-file-key"))
            assertTrue(diagnostic.contains("/tmp/private-album-cover.jpg"))
            assertTrue(diagnostic.contains("/tmp/private-playlist-cover.jpg"))

            val file = library.exportFile()
            assertTrue(file.isFile)
            assertFalse(file.readText().contains(audio.absolutePath))
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun automationRulesAndMetaAreExcludedFromExportAndSyncSettings() = runBlocking {
        val root = tempRoot("mlib-automation-export")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(123L)
            assertTrue(
                library.automationStore.putRule(
                    AutomationRule(
                        id = "automation-secret-id",
                        name = "AUTOMATION_SECRET_NAME",
                        trigger = AutomationTriggerKind.CAR_CONNECTED,
                        action = AutomationActionKind.CONTINUE_PODCAST,
                    ),
                ),
            )
            assertTrue(library.automationStore.setTravelModeEnabled(true))

            val export = library.exportJson()
            val diagnostic = library.exportJson(includeDiagnostics = true)
            assertEquals(
                setOf("schema", "exported_at", "tracks", "albums", "playlists", "sources"),
                JSONObject(export).keys().asSequence().toSet(),
            )
            for (json in listOf(export, diagnostic)) {
                assertFalse(json.contains("automation"))
                assertFalse(json.contains("AUTOMATION_SECRET_NAME"))
                assertFalse(json.contains("automation-secret-id"))
                assertFalse(json.contains("travel_mode_enabled"))
            }

            assertEquals(
                setOf(
                    "theme",
                    "language",
                    "hide_duplicates",
                    "resume_long_audio",
                    "resume_minutes",
                    "wifi_only",
                    "discard_listened",
                ),
                LibrarySync.settings,
            )
            assertTrue(
                runCatching { library.sync.setting("travel_mode_enabled", true) }.isFailure
            )
            val records = library.sync.records()
            assertFalse(
                records.any {
                    it.key.contains("automation") ||
                        it.key.contains("travel") ||
                        it.value.contains("AUTOMATION_SECRET_NAME")
                },
            )
            library.reload()
            assertEquals(
                "automation-secret-id",
                library.automationStore.loadRules().single().id,
            )
            assertTrue(library.automationStore.travelModeEnabled())
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun legacyAlbumsAndPlaylistsBackfillMissingSyncMetadataPending() = runBlocking {
        val root = tempRoot("mlib-backfill-legacy")
        val library = library(root)
        var albumId = ""
        var playlistUid = ""
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            albumId =
                library.createOrUpdateAlbum(
                    "Legacy Album",
                    "Artist",
                    listOf(track.id),
                    year = "1999",
                    coverUrl = "https://example.test/album.jpg",
                    genre = "Rock",
                    isAutoDetected = true,
                )
            library.createPlaylist(
                "Legacy Mix",
                listOf(track.id),
                description = "Legacy description",
                coverUrl = "https://example.test/list.jpg",
                mixEnabled = true,
            )
            playlistUid =
                library.sync.records()
                    .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
        } finally {
            library.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL(
                "DELETE FROM sync_values WHERE key=?",
                arrayOf("album/$albumId/metadata"),
            )
            db.execSQL(
                "DELETE FROM sync_values WHERE key=?",
                arrayOf("playlist/$playlistUid/mix"),
            )
            db.execSQL("UPDATE sync_values SET pending=0")
        }
        val reopened = library(root)
        try {
            reopened.reload()
            assertEquals(2, reopened.sync.pendingCount())
            val pending = reopened.sync.records(pending = true).associateBy { it.key }
            val metadataKey = "album/$albumId/metadata"
            val mixKey = "playlist/$playlistUid/mix"
            assertTrue(metadataKey in pending)
            assertTrue(mixKey in pending)
            val metadata = JSONObject(pending.getValue(metadataKey).value).getJSONObject("v")
            assertEquals("Legacy Album", metadata.getString("title"))
            assertEquals("Artist", metadata.getString("artist"))
            assertEquals("1999", metadata.getString("year"))
            assertEquals("https://example.test/album.jpg", metadata.getString("cover"))
            assertEquals("Rock", metadata.getString("genre"))
            assertTrue(metadata.getBoolean("auto"))
            assertTrue(metadata.getLong("created") > 0)
            assertTrue(metadata.getLong("updated") > 0)
            assertEquals(true, JSONObject(pending.getValue(mixKey).value).get("v"))

            val snapshot = reopened.sync.snapshotRecords()
            assertEquals(1, snapshot.count { it.key == metadataKey })
            assertEquals(1, snapshot.count { it.key == mixKey })
            assertEquals(snapshot.size, snapshot.map { it.key }.toSet().size)
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun peerSyncMaterializesAlbumMetadataOrderAndMembers() = runBlocking {
        val rootA = tempRoot("mlib-album-peer-a")
        val rootB = tempRoot("mlib-album-peer-b")
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            val first = Track("1:10", 1, 10, 100, "First", "Artist", 180, 1_000, "Source", 1)
            val second = Track("1:11", 1, 11, 101, "Second", "Artist", 180, 1_000, "Source", 2)
            a.upsert(listOf(first, second))
            a.reload()
            val album =
                a.createOrUpdateAlbum(
                    "Peer Album",
                    "Artist",
                    listOf(second.id, first.id),
                    year = "2020",
                    genre = "Pop",
                )

            b.sync.merge(a.sync.records())
            b.reload()
            val materialized = b.state.value.albums.single()
            assertEquals(album, materialized.id)
            assertEquals("Peer Album", materialized.title)
            assertEquals(listOf(second.id, first.id), materialized.tracks)
            assertEquals(setOf(first.id, second.id), b.state.value.byId.keys)
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun metadataArrivalAfterOrderAndMembersMaterializesAlbumWithExactTracks() = runBlocking {
        val root = tempRoot("mlib-album-late-metadata")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val first = Track("1:10", 1, 10, 100, "First", "Artist", 180, 1_000, "Source", 1)
            val second = Track("1:11", 1, 11, 101, "Second", "Artist", 180, 1_000, "Source", 2)
            library.upsert(listOf(first, second))
            library.reload()
            val uid = UUID.randomUUID().toString()
            val clock = library.sync.records().maxOf { it.clock } + 10
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "album/$uid/order",
                        clock + 1,
                        writer,
                        JSONObject()
                            .put("v", JSONArray().put(second.id).put(first.id))
                            .toString(),
                    ),
                    LibrarySync.Record(
                        "album/$uid/member/${first.id}",
                        clock + 2,
                        writer,
                        """{"v":true}""",
                    ),
                    LibrarySync.Record(
                        "album/$uid/member/${second.id}",
                        clock + 3,
                        writer,
                        """{"v":true}""",
                    ),
                )
            )
            library.reload()
            assertTrue(library.state.value.albums.isEmpty())
            assertEquals(
                setOf("album/$uid/order", "album/$uid/member/${first.id}", "album/$uid/member/${second.id}"),
                library.sync.records().filter { it.key.startsWith("album/$uid/") }.map { it.key }.toSet(),
            )

            val metadata =
                JSONObject()
                    .put("title", "Arrived Later")
                    .put("artist", "Artist")
                    .put("year", "2024")
                    .put("cover", "")
                    .put("genre", "Pop")
                    .put("auto", false)
                    .put("created", 100L)
                    .put("updated", 200L)
            library.sync.merge(
                listOf(
                    LibrarySync.Record(
                        "album/$uid/metadata",
                        clock + 4,
                        writer,
                        JSONObject().put("v", metadata).toString(),
                    )
                )
            )
            library.reload()
            val album = library.state.value.albums.single()
            assertEquals(uid, album.id)
            assertEquals("Arrived Later", album.title)
            assertEquals(listOf(second.id, first.id), album.tracks)
            DesktopDatabase(File(root, "library.db")).use { db ->
                val rows =
                    db.rawQuery(
                            "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                            arrayOf(uid),
                        )
                        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                assertEquals(listOf(second.id, first.id), rows)
            }
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun backfillPreservesExistingCloudRecordsAndTombstones() = runBlocking {
        val root = tempRoot("mlib-backfill-preserve")
        val library = library(root)
        var albumId = ""
        var playlistUid = ""
        val tombstoneAlbum = "tombstoned-album"
        val tombstonePlaylist = "22222222-2222-2222-2222-222222222222"
        try {
            library.reload()
            library.sync.bind(1L)
            albumId = library.createOrUpdateAlbum("Local Album", "Artist", emptyList())
            library.createPlaylist("Local Mix", emptyList(), mixEnabled = true)
            playlistUid =
                library.sync.records()
                    .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
        } finally {
            library.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            val cloudMetadata =
                JSONObject()
                    .put("v", JSONObject()
                        .put("title", "Cloud Album")
                        .put("artist", "Artist")
                        .put("year", "2001")
                        .put("cover", "")
                        .put("genre", "")
                        .put("auto", false)
                        .put("created", 10L)
                        .put("updated", 20L))
                    .toString()
            db.execSQL(
                "UPDATE sync_values SET clock=50,value=?,pending=0 WHERE key=?",
                arrayOf<Any>(cloudMetadata, "album/$albumId/metadata"),
            )
            db.execSQL(
                "UPDATE sync_values SET clock=51,value=?,pending=0 WHERE key=?",
                arrayOf<Any>("""{"v":false}""", "playlist/$playlistUid/mix"),
            )
            db.execSQL(
                "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(
                    tombstoneAlbum,
                    "Tomb",
                    "Artist",
                    "",
                    "",
                    "",
                    0,
                    1L,
                    1L,
                    1L,
                ),
            )
            db.execSQL(
                "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)",
                arrayOf<Any>(1L, "album/$tombstoneAlbum/deleted", 60L, writer, """{"v":true}"""),
            )
            db.execSQL(
                "INSERT INTO playlists(name,sync_id,account,created_at,updated_at,position,mix_enabled) VALUES(?,?,?,?,?,?,?)",
                arrayOf<Any>("Tomb List", tombstonePlaylist, 1L, 1L, 1L, 99, 1),
            )
            db.execSQL(
                "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)",
                arrayOf<Any>(
                    1L,
                    "playlist/$tombstonePlaylist/deleted",
                    61L,
                    writer,
                    """{"v":true}""",
                ),
            )
            db.execSQL("UPDATE sync_values SET pending=0")
        }
        val reopened = library(root)
        try {
            reopened.reload()
            // Migrated legacy tombstones carry a fresh valid UUID and stay pending until ack.
            assertEquals(1, reopened.sync.pendingCount())
            val records = reopened.sync.records().associateBy { it.key }
            val preserved =
                JSONObject(records.getValue("album/$albumId/metadata").value).getJSONObject("v")
            assertEquals("Cloud Album", preserved.getString("title"))
            assertEquals(false, JSONObject(records.getValue("playlist/$playlistUid/mix").value).get("v"))
            val migratedTombstone =
                records.entries.single {
                    it.key.startsWith("album/") && it.key.endsWith("/deleted")
                }
            val migratedAlbumId = migratedTombstone.key.split('/')[1]
            assertTrue(migratedAlbumId != tombstoneAlbum)
            assertTrue(UUID.fromString(migratedAlbumId).toString() == migratedAlbumId)
            assertFalse("album/$tombstoneAlbum/metadata" in records)
            assertFalse("album/$tombstoneAlbum/deleted" in records)
            assertFalse("playlist/$tombstonePlaylist/mix" in records)
            assertEquals(
                """{"v":true}""",
                migratedTombstone.value.value,
            )
            assertEquals(
                """{"v":true}""",
                records.getValue("playlist/$tombstonePlaylist/deleted").value,
            )

            val snapshot = reopened.sync.snapshotRecords()
            assertTrue(snapshot.any { it.key == "album/$migratedAlbumId/deleted" })
            assertTrue(snapshot.any { it.key == "playlist/$tombstonePlaylist/deleted" })
            assertTrue(snapshot.none { it.key == "album/$tombstoneAlbum/deleted" })
            assertTrue(snapshot.none { it.key == "album/$migratedAlbumId/metadata" })
            assertTrue(snapshot.none { it.key == "playlist/$tombstonePlaylist/mix" })
            assertEquals(snapshot.size, snapshot.map { it.key }.toSet().size)
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun snapshotSynthesizesMissingCollectionRecordsWithoutDuplicates() = runBlocking {
        val root = tempRoot("mlib-snapshot-synthetic")
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val albumId = "synthetic-album"
            val playlistUid = "33333333-3333-3333-3333-333333333333"
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        albumId,
                        "Synth Album",
                        "Artist",
                        "1984",
                        "https://example.test/synth.jpg",
                        "Rock",
                        1,
                        11L,
                        22L,
                        1L,
                    ),
                )
                db.execSQL(
                    "INSERT INTO playlists(name,sync_id,account,created_at,updated_at,position,mix_enabled) VALUES(?,?,?,?,?,?,?)",
                    arrayOf<Any>("Synth Mix", playlistUid, 1L, 1L, 1L, 0, 1),
                )
            }
            val first = library.sync.snapshotRecords()
            val second = library.sync.snapshotRecords()
            val migratedAlbumId =
                DesktopDatabase(File(root, "library.db")).use { db ->
                    db.rawQuery("SELECT id FROM albums WHERE title='Synth Album'", null)
                        .use { it.moveToFirst(); it.getString(0) }
                }
            assertTrue(migratedAlbumId != albumId)
            assertTrue(UUID.fromString(migratedAlbumId).toString() == migratedAlbumId)
            assertEquals(1, first.count { it.key == "album/$migratedAlbumId/metadata" })
            assertTrue(first.none { it.key.startsWith("album/$albumId/") })
            assertEquals(1, first.count { it.key == "playlist/$playlistUid/mix" })
            assertEquals(first.size, first.map { it.key }.toSet().size)
            assertEquals(first.map { it.key }.toSet(), second.map { it.key }.toSet())
            val metadata =
                JSONObject(first.single { it.key == "album/$migratedAlbumId/metadata" }.value)
                    .getJSONObject("v")
            assertEquals("Synth Album", metadata.getString("title"))
            assertEquals("1984", metadata.getString("year"))
            assertEquals("https://example.test/synth.jpg", metadata.getString("cover"))
            assertTrue(metadata.getBoolean("auto"))
            assertEquals(
                true,
                JSONObject(first.single { it.key == "playlist/$playlistUid/mix" }.value).get("v"),
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun legacyAccountZeroCollectionsConvergeThroughBackfillSnapshotAndPeer() = runBlocking {
        val rootA = tempRoot("mlib-legacy-account-a")
        val rootB = tempRoot("mlib-legacy-account-b")
        val a = library(rootA)
        val b = library(rootB)
        var albumId = ""
        var playlistId = 0L
        try {
            a.reload()
            a.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            val first = Track("1:10", 1, 10, 100, "First", "Artist", 180, 1_000, "Source", 1)
            val second = Track("1:11", 1, 11, 101, "Second", "Artist", 180, 1_000, "Source", 2)
            a.upsert(listOf(first, second))
            a.reload()
            albumId =
                a.createOrUpdateAlbum(
                    "Legacy Album",
                    "Artist",
                    listOf(second.id, first.id),
                    year = "1999",
                    coverUrl = "https://example.test/album.jpg",
                    genre = "Rock",
                    isAutoDetected = true,
                )
            playlistId =
                a.createPlaylist(
                    "Legacy Mix",
                    listOf(first.id, second.id),
                    description = "Legacy description",
                    coverUrl = "https://example.test/list.jpg",
                    mixEnabled = true,
                )
        } finally {
            a.close()
        }
        DesktopDatabase(File(rootA, "library.db")).use { db ->
            db.execSQL("UPDATE albums SET account=0")
            db.execSQL("UPDATE playlists SET account=0,sync_id=NULL")
            db.execSQL(
                "DELETE FROM sync_values WHERE key LIKE 'album/%' OR key LIKE 'playlist/%' OR key LIKE 'track/%'"
            )
            val stale =
                JSONObject()
                    .put(
                        "v",
                        JSONObject()
                            .put("title", "Stale Album")
                            .put("artist", "")
                            .put("year", "")
                            .put("cover", "file:///tmp/stale-cover.jpg")
                            .put("genre", "")
                            .put("auto", false)
                            .put("created", 1L)
                            .put("updated", 2L),
                    )
                    .toString()
            db.execSQL(
                "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)",
                arrayOf<Any>(1L, "album/$albumId/metadata", 5L, writer, stale),
            )
        }
        val reopened = library(rootA)
        var playlistUid = ""
        try {
            reopened.reload()
            assertEquals(1L, reopened.sync.account)
            DesktopDatabase(File(rootA, "library.db")).use { db ->
                val albumAccount =
                    db.rawQuery("SELECT account FROM albums WHERE id=?", arrayOf(albumId))
                        .use { it.moveToFirst(); it.getInt(0) }
                assertEquals(1, albumAccount)
                val playlistRow =
                    db.rawQuery(
                            "SELECT account,sync_id FROM playlists WHERE id=?",
                            arrayOf(playlistId.toString()),
                        )
                        .use { it.moveToFirst(); it.getInt(0) to it.getString(1) }
                assertEquals(1, playlistRow.first)
                playlistUid = playlistRow.second
                UUID.fromString(playlistUid)
            }
            val pendingRecords = reopened.sync.records(pending = true).associateBy { it.key }
            val expectedKeys =
                setOf(
                    "album/$albumId/metadata",
                    "album/$albumId/order",
                    "album/$albumId/member/1:10",
                    "album/$albumId/member/1:11",
                    "playlist/$playlistUid/name",
                    "playlist/$playlistUid/metadata",
                    "playlist/$playlistUid/mix",
                    "playlist/$playlistUid/order",
                    "playlist/$playlistUid/member/1:10",
                    "playlist/$playlistUid/member/1:11",
                    "track/1:10",
                    "track/1:11",
                )
            assertTrue(expectedKeys.all { it in pendingRecords })
            val albumMetadata =
                JSONObject(pendingRecords.getValue("album/$albumId/metadata").value)
                    .getJSONObject("v")
            assertEquals("Legacy Album", albumMetadata.getString("title"))
            assertEquals("Artist", albumMetadata.getString("artist"))
            assertEquals("1999", albumMetadata.getString("year"))
            assertEquals("https://example.test/album.jpg", albumMetadata.getString("cover"))
            assertEquals("Rock", albumMetadata.getString("genre"))
            assertTrue(albumMetadata.getBoolean("auto"))
            assertTrue(albumMetadata.getLong("created") > 0)
            assertTrue(albumMetadata.getLong("updated") > 0)
            val playlistMetadata =
                JSONObject(pendingRecords.getValue("playlist/$playlistUid/metadata").value)
                    .getJSONObject("v")
            assertEquals("Legacy description", playlistMetadata.getString("description"))
            assertEquals("https://example.test/list.jpg", playlistMetadata.getString("cover"))
            assertTrue(playlistMetadata.getLong("created") > 0)
            assertTrue(playlistMetadata.getLong("updated") > 0)
            assertEquals(true, JSONObject(pendingRecords.getValue("playlist/$playlistUid/mix").value).get("v"))

            val sourceAlbum = reopened.state.value.albums.single()
            val sourcePlaylist = reopened.state.value.playlists.single()

            val snapshot = reopened.sync.snapshotRecords()
            assertEquals(snapshot.size, snapshot.map { it.key }.toSet().size)
            assertTrue(expectedKeys.all { key -> snapshot.any { it.key == key } })
            val snapshotAlbumMetadata =
                JSONObject(snapshot.single { it.key == "album/$albumId/metadata" }.value)
                    .getJSONObject("v")
            assertEquals("Legacy Album", snapshotAlbumMetadata.getString("title"))
            assertEquals("https://example.test/album.jpg", snapshotAlbumMetadata.getString("cover"))

            b.reload()
            b.sync.bind(1L)
            b.sync.merge(snapshot)
            b.reload()
            val materializedAlbum = b.state.value.albums.single()
            assertEquals(sourceAlbum.id, materializedAlbum.id)
            assertEquals(sourceAlbum.title, materializedAlbum.title)
            assertEquals(sourceAlbum.artist, materializedAlbum.artist)
            assertEquals(sourceAlbum.year, materializedAlbum.year)
            assertEquals(sourceAlbum.coverUrl, materializedAlbum.coverUrl)
            assertEquals(sourceAlbum.genre, materializedAlbum.genre)
            assertEquals(sourceAlbum.isAutoDetected, materializedAlbum.isAutoDetected)
            assertEquals(sourceAlbum.createdAt, materializedAlbum.createdAt)
            assertEquals(sourceAlbum.updatedAt, materializedAlbum.updatedAt)
            assertEquals(listOf("1:11", "1:10"), materializedAlbum.tracks)
            val materializedPlaylist = b.state.value.playlists.single()
            assertEquals(sourcePlaylist.name, materializedPlaylist.name)
            assertEquals(sourcePlaylist.description, materializedPlaylist.description)
            assertEquals(sourcePlaylist.coverUrl, materializedPlaylist.coverUrl)
            assertEquals(sourcePlaylist.mixEnabled, materializedPlaylist.mixEnabled)
            assertEquals(sourcePlaylist.createdAt, materializedPlaylist.createdAt)
            assertEquals(sourcePlaylist.updatedAt, materializedPlaylist.updatedAt)
            assertEquals(listOf("1:10", "1:11"), materializedPlaylist.tracks)
            assertEquals(setOf("1:10", "1:11"), b.state.value.byId.keys)
        } finally {
            reopened.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun canonicalBackfillIsIdempotentAndDoesNotChurnValidRecords() = runBlocking {
        val root = tempRoot("mlib-backfill-idempotent")
        val library = library(root)
        var clockBefore = ""
        var recordsBefore: List<LibrarySync.Record> = emptyList()
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            library.createOrUpdateAlbum(
                "Album",
                "Artist",
                listOf(track.id),
                year = "2024",
                coverUrl = "https://example.test/album.jpg",
                genre = "Pop",
            )
            library.createPlaylist(
                "List",
                listOf(track.id),
                description = "Description",
                coverUrl = "https://example.test/list.jpg",
                mixEnabled = true,
            )
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("UPDATE sync_values SET pending=0")
            }
            clockBefore = library.sync.meta("clock")
            recordsBefore = library.sync.records()
        } finally {
            library.close()
        }
        val reopened = library(root)
        try {
            reopened.reload()
            assertEquals(clockBefore, reopened.sync.meta("clock"))
            assertEquals(recordsBefore, reopened.sync.records())
            assertEquals(0, reopened.sync.pendingCount())

            reopened.sync.bind(1L)
            reopened.reload()
            assertEquals(clockBefore, reopened.sync.meta("clock"))
            assertEquals(recordsBefore, reopened.sync.records())
            assertEquals(0, reopened.sync.pendingCount())
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun stalePlaylistMetadataAndInvalidMixAreRepaired() = runBlocking {
        val root = tempRoot("mlib-stale-playlist")
        val library = library(root)
        var playlistId = 0L
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            playlistId =
                library.createPlaylist(
                    "List",
                    listOf(track.id),
                    description = "Current description",
                    coverUrl = "https://example.test/cover.jpg",
                    mixEnabled = true,
                )
        } finally {
            library.close()
        }
        var uid = ""
        DesktopDatabase(File(root, "library.db")).use { db ->
            uid =
                db.rawQuery("SELECT sync_id FROM playlists WHERE id=?", arrayOf(playlistId.toString()))
                    .use { it.moveToFirst(); it.getString(0) }
            val partial =
                JSONObject()
                    .put("v", JSONObject().put("description", "Old description"))
                    .toString()
            db.execSQL(
                "UPDATE sync_values SET value=?,pending=0 WHERE account=1 AND key=?",
                arrayOf<Any>(partial, "playlist/$uid/metadata"),
            )
            db.execSQL(
                "UPDATE sync_values SET value=?,pending=0 WHERE account=1 AND key=?",
                arrayOf<Any>("""{"v":"not-a-bool"}""", "playlist/$uid/mix"),
            )
            db.execSQL(
                "DELETE FROM sync_values WHERE account=1 AND (key=? OR key=?)",
                arrayOf<Any>("playlist/$uid/order", "playlist/$uid/member/1:10"),
            )
        }
        val reopened = library(root)
        try {
            reopened.reload()
            val pending = reopened.sync.records(pending = true).associateBy { it.key }
            val metadata =
                JSONObject(pending.getValue("playlist/$uid/metadata").value).getJSONObject("v")
            assertEquals("Current description", metadata.getString("description"))
            assertEquals("https://example.test/cover.jpg", metadata.getString("cover"))
            assertEquals(true, JSONObject(pending.getValue("playlist/$uid/mix").value).get("v"))
            assertEquals(
                listOf("1:10"),
                (JSONObject(pending.getValue("playlist/$uid/order").value).get("v") as JSONArray)
                    .let { array -> List(array.length()) { array.getString(it) } },
            )
            assertEquals(
                true,
                JSONObject(pending.getValue("playlist/$uid/member/1:10").value).get("v"),
            )
            val snapshot = reopened.sync.snapshotRecords()
            assertEquals(snapshot.size, snapshot.map { it.key }.toSet().size)
            assertTrue(snapshot.any { it.key == "playlist/$uid/order" })
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun legacyMemberTombstonesSurviveAccountRehomeAndSnapshot() = runBlocking {
        val rootA = tempRoot("mlib-member-tombstone-a")
        val rootB = tempRoot("mlib-member-tombstone-b")
        val a = library(rootA)
        val b = library(rootB)
        var albumId = ""
        var playlistUid = ""
        try {
            a.reload()
            a.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            val first = Track("1:10", 1, 10, 100, "First", "Artist", 180, 1_000, "Source", 1)
            val second = Track("1:11", 1, 11, 101, "Second", "Artist", 180, 1_000, "Source", 2)
            a.upsert(listOf(first, second))
            a.reload()
            albumId = a.createOrUpdateAlbum("Album", "Artist", listOf(first.id, second.id))
            val playlist = a.createPlaylist("List", listOf(first.id, second.id))
            playlistUid =
                a.sync.records()
                    .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                    .key.split('/')[1]
            a.removeFromAlbum(albumId, listOf(first.id))
            a.removeFromPlaylist(playlist, first.id)
        } finally {
            a.close()
        }
        DesktopDatabase(File(rootA, "library.db")).use { db ->
            db.execSQL("UPDATE albums SET account=0")
            db.execSQL("UPDATE playlists SET account=0")
            db.execSQL(
                "UPDATE sync_values SET pending=0 WHERE key IN(?,?,?,?)",
                arrayOf<Any>(
                    "album/$albumId/member/1:10",
                    "playlist/$playlistUid/member/1:10",
                    "album/$albumId/order",
                    "playlist/$playlistUid/order",
                ),
            )
        }
        val reopened = library(rootA)
        try {
            reopened.reload()
            val albumOrder = reopened.sync.records().single { it.key == "album/$albumId/order" }
            val playlistOrder =
                reopened.sync.records().single { it.key == "playlist/$playlistUid/order" }
            val albumRemoval =
                JSONObject(
                        reopened.sync.records()
                            .single { it.key == "album/$albumId/member/1:10" }
                            .value,
                    )
                    .get("v")
            val playlistRemoval =
                JSONObject(
                        reopened.sync.records()
                            .single { it.key == "playlist/$playlistUid/member/1:10" }
                            .value,
                    )
                    .get("v")
            assertEquals(false, albumRemoval)
            assertEquals(false, playlistRemoval)
            assertEquals(listOf("1:11"), JSONObject(albumOrder.value).getJSONArray("v").let { array ->
                List(array.length()) { array.getString(it) }
            })
            assertEquals(listOf("1:11"), JSONObject(playlistOrder.value).getJSONArray("v").let { array ->
                List(array.length()) { array.getString(it) }
            })
            val snapshot = reopened.sync.snapshotRecords()
            assertEquals(false, recordsValue(snapshot, "album/$albumId/member/1:10"))
            assertEquals(false, recordsValue(snapshot, "playlist/$playlistUid/member/1:10"))
            assertEquals(
                listOf("1:11"),
                (recordsValue(snapshot, "album/$albumId/order") as JSONArray).let { array ->
                    List(array.length()) { array.getString(it) }
                },
            )
            b.reload()
            b.sync.bind(1L)
            b.sync.merge(snapshot)
            b.reload()
            assertEquals(listOf("1:11"), b.state.value.albums.single().tracks)
            assertEquals(listOf("1:11"), b.state.value.playlists.single().tracks)
        } finally {
            reopened.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun legacyNonUuidAlbumMigratesAndSyncsExactOrderToPeer() = runBlocking {
        val rootA = tempRoot("mlib-legacy-album-a")
        val rootB = tempRoot("mlib-legacy-album-b")
        val legacyId = "legacy-album-id"
        val a = library(rootA)
        val b = library(rootB)
        var migratedId = ""
        try {
            a.reload()
            a.sync.bind(1L)
            a.source(ChatChoice(1, "Source"), true)
            val first = Track("1:10", 1, 10, 100, "First", "Artist", 180, 1_000, "Source", 1)
            val second = Track("1:11", 1, 11, 101, "Second", "Artist", 180, 1_000, "Source", 2)
            a.upsert(listOf(first, second))
            a.reload()
            DesktopDatabase(File(rootA, "library.db")).use { db ->
                db.execSQL(
                    "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        legacyId,
                        "Legacy Album",
                        "Artist",
                        "1999",
                        "https://example.test/legacy.jpg",
                        "Rock",
                        1,
                        11L,
                        22L,
                        1L,
                    ),
                )
                db.execSQL(
                    "INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,0)",
                    arrayOf<Any>(legacyId, second.id),
                )
                db.execSQL(
                    "INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,1)",
                    arrayOf<Any>(legacyId, first.id),
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)",
                    arrayOf<Any>(
                        1L,
                        "album/$legacyId/metadata",
                        5L,
                        writer,
                        JSONObject().put("v", JSONObject().put("title", "Stale")).toString(),
                    ),
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,1)",
                    arrayOf<Any>(
                        1L,
                        "album/$legacyId/bogus",
                        6L,
                        writer,
                        """{"v":true}""",
                    ),
                )
            }
            val before = a.sync.diagnostics()
            assertEquals(1, before.invalidAlbumIds)
            assertEquals(2, before.invalidCollectionRecords)
        } finally {
            a.close()
        }
        val reopened = library(rootA)
        try {
            reopened.reload()
            migratedId =
                DesktopDatabase(File(rootA, "library.db")).use { db ->
                    val id =
                        db.rawQuery("SELECT id FROM albums WHERE title='Legacy Album'", null)
                            .use { it.moveToFirst(); it.getString(0) }
                    val oldRow =
                        db.rawQuery("SELECT COUNT(*) FROM albums WHERE id=?", arrayOf(legacyId))
                            .use { it.moveToFirst(); it.getInt(0) }
                    val oldTracks =
                        db.rawQuery(
                                "SELECT COUNT(*) FROM album_tracks WHERE album_id=?",
                                arrayOf(legacyId),
                            )
                            .use { it.moveToFirst(); it.getInt(0) }
                    val ordered =
                        db.rawQuery(
                                "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                                arrayOf(id),
                            )
                            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                    assertEquals(0, oldRow)
                    assertEquals(0, oldTracks)
                    assertEquals(listOf("1:11", "1:10"), ordered)
                    id
                }
            assertTrue(migratedId != legacyId)
            assertTrue(UUID.fromString(migratedId).toString() == migratedId)
            val records = reopened.sync.records()
            assertTrue(records.none { it.key.contains(legacyId) })
            assertTrue(records.any { it.key == "album/$migratedId/metadata" })
            val after = reopened.sync.diagnostics()
            assertEquals(0, after.invalidAlbumIds)
            assertEquals(0, after.invalidCollectionRecords)
            assertEquals(1, after.localAlbums)

            val snapshot = reopened.sync.snapshotRecords()
            assertTrue(snapshot.none { it.key.contains(legacyId) })
            assertTrue(snapshot.any { it.key == "album/$migratedId/order" })
            val packet = encodeSyncPacket(1, "snapshot", 0, snapshot)
            val rows = JSONObject(packet.toString(Charsets.UTF_8)).getJSONArray("records")
            val decoded = LibrarySync.decodeLenient(rows)
            assertTrue(decoded.none { it.key.contains(legacyId) })
            assertTrue(decoded.any { it.key == "album/$migratedId/metadata" })

            b.reload()
            b.sync.bind(1L)
            b.sync.merge(decoded)
            b.reload()
            val album = b.state.value.albums.single()
            assertEquals(migratedId, album.id)
            assertEquals("Legacy Album", album.title)
            assertEquals("1999", album.year)
            assertEquals("https://example.test/legacy.jpg", album.coverUrl)
            assertEquals(listOf("1:11", "1:10"), album.tracks)
            assertEquals(setOf("1:10", "1:11"), b.state.value.byId.keys)
        } finally {
            reopened.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun legacyAlbumMigrationAvoidsUuidConflictsAndIsStable() = runBlocking {
        val root = tempRoot("mlib-legacy-album-conflict")
        val library = library(root)
        val legacyId = "legacy-conflict"
        val occupied = UUID.nameUUIDFromBytes("mlib-album:$legacyId".toByteArray(Charsets.UTF_8)).toString()
        var migrated = ""
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val first = Track("1:10", 1, 10, 100, "First", "Artist", 180, 1_000, "Source", 1)
            val second = Track("1:11", 1, 11, 101, "Second", "Artist", 180, 1_000, "Source", 2)
            library.upsert(listOf(first, second))
            library.reload()
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        occupied,
                        "Existing UUID Album",
                        "Artist",
                        "",
                        "",
                        "",
                        0,
                        1L,
                        2L,
                        1L,
                    ),
                )
                db.execSQL(
                    "INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,0)",
                    arrayOf<Any>(occupied, first.id),
                )
                db.execSQL(
                    "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        legacyId,
                        "Legacy Conflict Album",
                        "Artist",
                        "",
                        "",
                        "",
                        0,
                        1L,
                        2L,
                        1L,
                    ),
                )
                db.execSQL(
                    "INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,0)",
                    arrayOf<Any>(legacyId, second.id),
                )
            }
        } finally {
            library.close()
        }
        val reopened = library(root)
        try {
            reopened.reload()
            DesktopDatabase(File(root, "library.db")).use { db ->
                val rows =
                    db.rawQuery(
                            "SELECT id,title FROM albums WHERE account=1 ORDER BY title",
                            null,
                        )
                        .use { c ->
                            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
                        }
                val existing = rows.single { it.second == "Existing UUID Album" }
                val migratedRow = rows.single { it.second == "Legacy Conflict Album" }
                assertEquals(occupied, existing.first)
                migrated = migratedRow.first
                assertTrue(migrated != occupied)
                assertTrue(UUID.fromString(migrated).toString() == migrated)
                val existingTracks =
                    db.rawQuery(
                            "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                            arrayOf(occupied),
                        )
                        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                val migratedTracks =
                    db.rawQuery(
                            "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                            arrayOf(migrated),
                        )
                        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                assertEquals(listOf("1:10"), existingTracks)
                assertEquals(listOf("1:11"), migratedTracks)
            }
            val firstOpenRecords = reopened.sync.records()
            assertTrue(firstOpenRecords.any { it.key == "album/$migrated/metadata" })
            assertTrue(firstOpenRecords.any { it.key == "album/$occupied/metadata" })
            assertTrue(firstOpenRecords.none { it.key.contains(legacyId) })
        } finally {
            reopened.close()
        }
        val again = library(root)
        try {
            again.reload()
            DesktopDatabase(File(root, "library.db")).use { db ->
                val ids =
                    db.rawQuery("SELECT id FROM albums WHERE account=1", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertEquals(setOf(occupied, migrated), ids.toSet())
            }
        } finally {
            again.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun legacyAlbumTombstoneMigratesWithoutResurrectingMetadata() = runBlocking {
        val root = tempRoot("mlib-legacy-album-tombstone")
        val library = library(root)
        val legacyId = "legacy-tombstone-album"
        try {
            library.reload()
            library.sync.bind(1L)
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        legacyId,
                        "Deleted Legacy",
                        "Artist",
                        "",
                        "",
                        "",
                        0,
                        1L,
                        2L,
                        1L,
                    ),
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)",
                    arrayOf<Any>(1L, "album/$legacyId/deleted", 7L, writer, """{"v":true}"""),
                )
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)",
                    arrayOf<Any>(
                        1L,
                        "album/$legacyId/metadata",
                        5L,
                        writer,
                        JSONObject()
                            .put(
                                "v",
                                JSONObject()
                                    .put("title", "Deleted Legacy")
                                    .put("artist", "Artist")
                                    .put("year", "")
                                    .put("cover", "")
                                    .put("genre", "")
                                    .put("auto", false)
                                    .put("created", 1L)
                                    .put("updated", 2L),
                            )
                            .toString(),
                    ),
                )
            }
        } finally {
            library.close()
        }
        val reopened = library(root)
        try {
            reopened.reload()
            assertTrue(reopened.state.value.albums.isEmpty())
            val records = reopened.sync.records().associateBy { it.key }
            assertTrue(records.keys.none { it.contains(legacyId) })
            val tombstone =
                records.entries.single {
                    it.key.startsWith("album/") && it.key.endsWith("/deleted")
                }
            val migrated = tombstone.key.split('/')[1]
            assertTrue(UUID.fromString(migrated).toString() == migrated)
            assertEquals("""{"v":true}""", tombstone.value.value)
            assertFalse(records.containsKey("album/$migrated/metadata"))
            assertEquals(1, reopened.sync.pendingCount())
            val snapshot = reopened.sync.snapshotRecords()
            assertTrue(snapshot.any { it.key == "album/$migrated/deleted" })
            assertTrue(snapshot.none { it.key == "album/$migrated/metadata" })
            assertTrue(snapshot.none { it.key.contains(legacyId) })
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun existingUuidAlbumsAreUntouchedByIdentityMigration() = runBlocking {
        val root = tempRoot("mlib-uuid-album-untouched")
        val library = library(root)
        var albumId = ""
        var before: List<LibrarySync.Record> = emptyList()
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val first = Track("1:10", 1, 10, 100, "First", "Artist", 180, 1_000, "Source", 1)
            val second = Track("1:11", 1, 11, 101, "Second", "Artist", 180, 1_000, "Source", 2)
            library.upsert(listOf(first, second))
            library.reload()
            albumId =
                library.createOrUpdateAlbum(
                    "Stable Album",
                    "Artist",
                    listOf(second.id, first.id),
                    year = "2024",
                    coverUrl = "https://example.test/stable.jpg",
                    genre = "Pop",
                )
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("UPDATE sync_values SET pending=0")
            }
            before = library.sync.records().filter { it.key.startsWith("album/$albumId/") }
        } finally {
            library.close()
        }
        val reopened = library(root)
        try {
            reopened.reload()
            assertEquals(albumId, reopened.state.value.albums.single().id)
            assertEquals(listOf("1:11", "1:10"), reopened.state.value.albums.single().tracks)
            assertEquals(0, reopened.sync.pendingCount())
            val after =
                reopened.sync.records().filter { it.key.startsWith("album/$albumId/") }
            assertEquals(before, after)
            val diagnostics = reopened.sync.diagnostics()
            assertEquals(1, diagnostics.localAlbums)
            assertEquals(0, diagnostics.invalidAlbumIds)
            assertEquals(0, diagnostics.invalidCollectionRecords)
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun blankNamedPlaylistIsSkippedWithoutOrphanCollectionRecords() = runBlocking {
        val root = tempRoot("mlib-blank-playlist")
        val library = library(root)
        val uid = UUID.randomUUID().toString()
        var playlistId = 0L
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT INTO playlists(name,sync_id,account,created_at,updated_at,position,mix_enabled) VALUES(?,?,?,?,?,?,?)",
                    arrayOf<Any>("   ", uid, 1L, 1L, 1L, 0, 1),
                )
                playlistId =
                    db.rawQuery("SELECT id FROM playlists WHERE sync_id=?", arrayOf(uid))
                        .use { it.moveToFirst(); it.getLong(0) }
                db.execSQL(
                    "INSERT INTO playlist_tracks(playlist,track,position) VALUES(?,?,0)",
                    arrayOf<Any>(playlistId, track.id),
                )
                val orphans =
                    linkedMapOf(
                        "name" to JSONObject().put("v", "   ").toString(),
                        "metadata" to
                            JSONObject()
                                .put("v", JSONObject().put("description", "Orphan").put("cover", ""))
                                .toString(),
                        "mix" to """{"v":true}""",
                        "order" to JSONObject().put("v", JSONArray().put(track.id)).toString(),
                        "member/${track.id}" to """{"v":true}""",
                    )
                for ((suffix, value) in orphans)
                    db.execSQL(
                        "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,1)",
                        arrayOf<Any>(1L, "playlist/$uid/$suffix", 10L, writer, value),
                    )
            }
            val pendingBefore = library.sync.pendingCount()
            assertTrue(pendingBefore >= 5)
        } finally {
            library.close()
        }
        val reopened = library(root)
        try {
            reopened.reload()
            DesktopDatabase(File(root, "library.db")).use { db ->
                val name =
                    db.rawQuery("SELECT name FROM playlists WHERE id=?", arrayOf(playlistId.toString()))
                        .use { it.moveToFirst(); it.getString(0) }
                assertEquals("   ", name)
            }
            val records = reopened.sync.records()
            assertTrue(records.none { it.key.startsWith("playlist/$uid/") })
            val snapshot = reopened.sync.snapshotRecords()
            assertTrue(snapshot.none { it.key.startsWith("playlist/$uid/") })
            val diagnostics = reopened.sync.diagnostics()
            assertEquals(1, diagnostics.localPlaylists)
            assertEquals(1, diagnostics.blankPlaylistNames)
            assertEquals(0, diagnostics.invalidPlaylistIds)
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun diagnosticsCountActiveNonActiveAndPendingCollectionsWithoutSecrets() = runBlocking {
        val root = tempRoot("mlib-collection-diagnostics")
        val library = library(root)
        val nonActivePlaylist = UUID.randomUUID().toString()
        val nonActiveAlbum = UUID.randomUUID().toString()
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            library.createOrUpdateAlbum("Active Album", "Artist", listOf(track.id))
            library.createPlaylist("Active Playlist", listOf(track.id))
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(
                        nonActiveAlbum,
                        "Other Account Album",
                        "Artist",
                        "",
                        "",
                        "",
                        0,
                        1L,
                        2L,
                        2L,
                    ),
                )
                db.execSQL(
                    "INSERT INTO playlists(name,sync_id,account,created_at,updated_at,position,mix_enabled) VALUES(?,?,?,?,?,?,?)",
                    arrayOf<Any>("Other Account Playlist", nonActivePlaylist, 2L, 1L, 1L, 0, 0),
                )
            }
            val active = library.sync.diagnostics()
            assertEquals(1L, active.account)
            assertEquals(1, active.localAlbums)
            assertEquals(1, active.localPlaylists)
            assertEquals(1, active.nonActiveAlbums)
            assertEquals(1, active.nonActivePlaylists)
            assertEquals(0, active.invalidAlbumIds)
            assertEquals(0, active.invalidPlaylistIds)
            assertTrue(active.pending > 0)
            assertTrue(active.pendingCollectionRecords > 0)
            assertTrue(active.storedRecords >= active.storedCollectionRecords)
        } finally {
            library.close()
        }
        val reopened = library(root)
        try {
            reopened.reload()
            val records = reopened.sync.records()
            assertTrue(
                records.none {
                    it.key.startsWith("album/$nonActiveAlbum/") ||
                        it.key.startsWith("playlist/$nonActivePlaylist/")
                },
            )
            val snapshot = reopened.sync.snapshotRecords()
            assertTrue(
                snapshot.none {
                    it.key.startsWith("album/$nonActiveAlbum/") ||
                        it.key.startsWith("playlist/$nonActivePlaylist/")
                },
            )
            val diagnostics = reopened.sync.diagnostics()
            assertEquals(1, diagnostics.nonActiveAlbums)
            assertEquals(1, diagnostics.nonActivePlaylists)
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun snapshotRepairUsesFreshClockAndStaysPendingUntilAck() = runBlocking {
        val rootA = tempRoot("mlib-snapshot-clock-a")
        val rootB = tempRoot("mlib-snapshot-clock-b")
        val a = library(rootA)
        val b = library(rootB)
        val writerB = "ffffffff-ffff-ffff-ffff-ffffffffffff"
        try {
            a.reload()
            a.sync.bind(1L)
            val albumId =
                a.createOrUpdateAlbum(
                    "Local Title",
                    "Artist",
                    emptyList(),
                    year = "1999",
                    coverUrl = "https://example.test/local.jpg",
                    genre = "Rock",
                )
            DesktopDatabase(File(rootA, "library.db")).use { db ->
                db.execSQL("UPDATE sync_values SET pending=0")
            }
            val metadataKey = "album/$albumId/metadata"
            val localRecord = a.sync.records().single { it.key == metadataKey }
            val clock = localRecord.clock
            val remoteMetadata =
                JSONObject()
                    .put("title", "Local Title")
                    .put("artist", "Artist")
                    .put("year", "")
                    .put("cover", "")
                    .put("genre", "")
                    .put("auto", false)
                    .put("created", JSONObject(localRecord.value).getJSONObject("v").getLong("created"))
                    .put("updated", JSONObject(localRecord.value).getJSONObject("v").getLong("updated"))
            a.sync.merge(
                listOf(
                    LibrarySync.Record(
                        metadataKey,
                        clock,
                        writerB,
                        JSONObject().put("v", remoteMetadata).toString(),
                    )
                )
            )
            assertEquals(0, a.sync.pendingCount())
            val snapshot = a.sync.snapshotRecords()
            val repaired = snapshot.single { it.key == metadataKey }
            assertEquals(clock + 1, repaired.clock)
            val repairedValue = JSONObject(repaired.value).getJSONObject("v")
            assertEquals("Local Title", repairedValue.getString("title"))
            assertEquals("1999", repairedValue.getString("year"))
            assertEquals("https://example.test/local.jpg", repairedValue.getString("cover"))
            assertEquals("Rock", repairedValue.getString("genre"))
            val pending = a.sync.records(pending = true).single { it.key == metadataKey }
            assertEquals(repaired.clock, pending.clock)
            assertEquals(repaired.value, pending.value)

            b.reload()
            b.sync.bind(1L)
            b.sync.merge(listOf(repaired))
            val onB = b.sync.records().single { it.key == metadataKey }
            assertTrue(JSONObject(onB.value).getJSONObject("v").getString("year") == "1999")
            assertEquals(clock + 1, onB.clock)

            // Pending remains durable until the snapshot is acknowledged.
            assertTrue(a.sync.pendingCount() > 0)
            a.sync.acknowledge(snapshot)
            assertEquals(0, a.sync.pendingCount())
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun oversizedDataUriCoversAreSanitizedButLocalCoversStayUntouched() = runBlocking {
        val root = tempRoot("mlib-cover-cap")
        val library = library(root)
        val bigCover = "data:image/jpeg;base64," + "A".repeat(120_000)
        val prefix = "data:image/jpeg;base64,"
        val limitCover = prefix + "B".repeat(LibrarySync.MAX_SYNC_DATA_URI - prefix.length)
        var bigPlaylistUid = ""
        var limitPlaylistUid = ""
        var bigAlbumId = ""
        try {
            library.reload()
            library.sync.bind(1L)
            library.source(ChatChoice(1, "Source"), true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            library.reload()
            library.createPlaylist("Big Cover", listOf(track.id), coverUrl = bigCover)
            library.createPlaylist("Limit Cover", listOf(track.id), coverUrl = limitCover)
            bigAlbumId =
                library.createOrUpdateAlbum(
                    "Big Cover Album",
                    "Artist",
                    listOf(track.id),
                    coverUrl = bigCover,
                )
            library.reload()
            assertEquals(bigCover, library.state.value.playlists.single { it.name == "Big Cover" }.coverUrl)
            assertEquals(
                limitCover,
                library.state.value.playlists.single { it.name == "Limit Cover" }.coverUrl,
            )
            assertEquals(bigCover, library.state.value.albums.single { it.id == bigAlbumId }.coverUrl)
            DesktopDatabase(File(root, "library.db")).use { db ->
                bigPlaylistUid =
                    db.rawQuery("SELECT sync_id FROM playlists WHERE name='Big Cover'", null)
                        .use { it.moveToFirst(); it.getString(0) }
                limitPlaylistUid =
                    db.rawQuery("SELECT sync_id FROM playlists WHERE name='Limit Cover'", null)
                        .use { it.moveToFirst(); it.getString(0) }
            }
            val records = library.sync.records().associateBy { it.key }
            val bigPlaylistCover =
                JSONObject(records.getValue("playlist/$bigPlaylistUid/metadata").value)
                    .getJSONObject("v")
                    .getString("cover")
            val bigAlbumCover =
                JSONObject(records.getValue("album/$bigAlbumId/metadata").value)
                    .getJSONObject("v")
                    .getString("cover")
            assertEquals("", bigPlaylistCover)
            assertEquals("", bigAlbumCover)
            assertEquals(
                limitCover,
                JSONObject(records.getValue("playlist/$limitPlaylistUid/metadata").value)
                    .getJSONObject("v")
                    .getString("cover"),
            )
            val packet = encodeSyncPacket(1, "snapshot", 0, records.values.toList(), maxPlain = 500_000)
            val decoded =
                LibrarySync.decodeLenient(
                    JSONObject(packet.toString(Charsets.UTF_8)).getJSONArray("records")
                )
            assertTrue(decoded.any { it.key == "album/$bigAlbumId/metadata" })
            assertTrue(decoded.any { it.key == "playlist/$limitPlaylistUid/metadata" })

            val legacyRaw =
                LibrarySync.Record(
                    "playlist/$bigPlaylistUid/metadata",
                    1,
                    writer,
                    JSONObject()
                        .put("v", JSONObject().put("description", "Legacy").put("cover", bigCover))
                        .toString(),
                )
            val sanitized = LibrarySync.sanitizeRecords(listOf(legacyRaw)).single()
            assertEquals(
                "",
                JSONObject(sanitized.value).getJSONObject("v").getString("cover"),
            )

            val many =
                (0 until 24).map { index ->
                    val id = UUID.randomUUID().toString()
                    LibrarySync.Record(
                        "album/$id/metadata",
                        index + 1L,
                        writer,
                        JSONObject()
                            .put(
                                "v",
                                JSONObject()
                                    .put("title", "Album $index")
                                    .put("artist", "Artist")
                                    .put("year", "")
                                    .put("cover", bigCover)
                                    .put("genre", "")
                                    .put("auto", false)
                                    .put("created", 1L)
                                    .put("updated", 2L),
                            )
                            .toString(),
                    )
                }
            val sanitizedPacket = encodeSyncPacket(1, "delta", 0, many, maxPlain = 500_000)
            val sanitizedDecoded =
                LibrarySync.decodeLenient(
                    JSONObject(sanitizedPacket.toString(Charsets.UTF_8)).getJSONArray("records")
                )
            assertEquals(24, sanitizedDecoded.size)
            assertTrue(
                sanitizedDecoded.all {
                    JSONObject(it.value).getJSONObject("v").getString("cover").isEmpty()
                },
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun retryClearsPayloadTooLargeErrorAndBackoff() = runBlocking {
        val root = tempRoot("mlib-cloud-retry")
        val platform = SyncTestPlatform(root)
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.library = Library(platform).also { it.reload() }
        app.telegram = Telegram(platform, app.scope) {}
        val cloud = CloudSync(app)
        try {
            cloud.state.value = SyncState("error", 0, "sync_payload_too_large")
            val retryAt = CloudSync::class.java.getDeclaredField("retryAt").apply { isAccessible = true }
            val failures = CloudSync::class.java.getDeclaredField("failures").apply { isAccessible = true }
            retryAt.setLong(cloud, Long.MAX_VALUE)
            failures.setInt(cloud, 4)
            assertTrue(cloud.retry())
            assertEquals("", cloud.state.value.error)
            assertEquals("offline", cloud.state.value.phase)
            assertEquals(0L, retryAt.getLong(cloud))
            assertEquals(0, failures.getInt(cloud))
        } finally {
            cloud.close()
            app.library.close()
            app.scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun protocolConstantsStayCompatible() {
        assertEquals(6, LibrarySync.FORMAT)
        assertEquals(1, SyncProtocol.MIN_FORMAT)
        assertEquals(6, SyncProtocol.FORMAT)
        assertEquals("mlib-sync/6", "${SyncProtocol.CAPTION_PREFIX}/${SyncProtocol.FORMAT}")
        assertEquals(
            "mlib-sync/4|123|snapshot|7",
            SyncProtocol.associatedData(123, "snapshot", 7).toString(Charsets.UTF_8),
        )
        assertEquals("MLIB4", SyncProtocol.ENVELOPE_MAGIC)
    }
}

private class SyncTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "sync-test"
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
    private val preferences = mutableMapOf<String, SyncMemoryPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { SyncMemoryPreferences() }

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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in sync tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class SyncMemoryPreferences : Preferences {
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
    val platform = SyncTestPlatform(root)
    AppText.initialize(platform)
    return Library(platform)
}
