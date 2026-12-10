package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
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
