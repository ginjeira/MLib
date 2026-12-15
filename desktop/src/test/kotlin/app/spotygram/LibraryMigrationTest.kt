package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test
import kotlinx.coroutines.runBlocking

class LibraryMigrationTest {
    @Test
    fun upgradingSchemaNineAddsMissingAlbumTables() = runBlocking {
        val root = Files.createTempDirectory("mlib-schema-nine").toFile()
        val initial = library(root)
        try {
            initial.reload()
        } finally {
            initial.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL("DROP TABLE album_tracks")
            db.execSQL("DROP TABLE albums")
            db.execSQL("PRAGMA user_version=9")
        }

        val upgraded = library(root)
        try {
            upgraded.reload()
            val id = upgraded.createOrUpdateAlbum("Album", "Artist", emptyList(), year = "2025")
            assertEquals(id, upgraded.state.value.albums.single().id)
        } finally {
            upgraded.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun playlistDescriptionAndCoverPersistAndSynchronize() = runBlocking {
        val root = Files.createTempDirectory("mlib-playlist-metadata").toFile()
        val library = library(root)
        var createdAt = 0L
        var updatedAt = 0L
        try {
            library.reload()
            val id = library.createPlaylist(
                name = "Hair Metal Essentials",
                description = "Playlist obtida via MCat (DEEZER) para GinjMusic",
                coverUrl = "https://example.invalid/hair-metal.jpg",
            )
            val playlist = library.state.value.playlists.single()
            assertEquals(id, playlist.id)
            assertEquals("Playlist obtida via MCat (DEEZER) para GinjMusic", playlist.description)
            assertEquals("https://example.invalid/hair-metal.jpg", playlist.coverUrl)
            assertTrue(playlist.createdAt > 0L)
            assertTrue(playlist.updatedAt > 0L)
            createdAt = playlist.createdAt
            updatedAt = playlist.updatedAt
            assertTrue(library.sync.records().any { it.key.endsWith("/metadata") && it.value.contains("hair-metal.jpg") })
        } finally {
            library.close()
        }
        try {
            val reopened = library(root)
            try {
                reopened.reload()
                val playlist = reopened.state.value.playlists.single()
                assertEquals("Playlist obtida via MCat (DEEZER) para GinjMusic", playlist.description)
                assertEquals("https://example.invalid/hair-metal.jpg", playlist.coverUrl)
                assertEquals(createdAt, playlist.createdAt)
                assertEquals(updatedAt, playlist.updatedAt)
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun createPlaylistStampsDatesAndRenameKeepsCreation() = runBlocking {
        val root = Files.createTempDirectory("mlib-playlist-dates").toFile()
        val library = library(root)
        try {
            library.reload()
            val id = library.createPlaylist("Dates")
            val created = library.state.value.playlists.single()
            assertTrue(created.createdAt > 0L)
            assertTrue(created.updatedAt > 0L)
            Thread.sleep(10)
            library.renamePlaylist(id, "Dates renamed")
            val renamed = library.state.value.playlists.single()
            assertEquals(created.createdAt, renamed.createdAt)
            assertTrue(renamed.updatedAt >= created.updatedAt)
        } finally {
            library.close()
        }
        try {
            val reopened = library(root)
            try {
                reopened.reload()
                val persisted = reopened.state.value.playlists.single()
                assertTrue(persisted.createdAt > 0L)
                assertTrue(persisted.updatedAt > 0L)
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun completingDeletedTargetAlbumDoesNotCreateReplacement() = runBlocking {
        val root = Files.createTempDirectory("mlib-deleted-album").toFile()
        val library = library(root)
        try {
            library.reload()
            var rejected = false
            try {
                library.createOrUpdateAlbum(
                    "Album",
                    "Artist",
                    emptyList(),
                    targetAlbumId = "deleted-album-id",
                )
            } catch (_: IllegalStateException) {
                rejected = true
            }
            assertTrue(rejected)
            assertTrue(library.state.value.albums.isEmpty())
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun albumMatchingKeepsDifferentKnownReleaseYearsSeparate() = runBlocking {
        val root = Files.createTempDirectory("mlib-album-editions").toFile()
        val library = library(root)
        try {
            library.reload()
            val first = library.createOrUpdateAlbum("Greatest Hits", "Example Artist", emptyList(), year = "1998")
            val second = library.createOrUpdateAlbum("Greatest Hits", "Example Artist", emptyList(), year = "2024")

            assertTrue(first != second)
            assertEquals(2, library.state.value.albums.size)

            library.deduplicateAlbums()
            assertEquals(2, library.state.value.albums.size)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun albumDeduplicationDoesNotBridgeEditionsThroughBlankYear() = runBlocking {
        // LIB-01: 1998 -> blank -> 2024 must remain three groups. A missing year
        // is its own group and must never act as a bridge between known years.
        val root = Files.createTempDirectory("mlib-album-bridge").toFile()
        var account = 0L
        val library = library(root)
        try {
            library.reload()
            library.createOrUpdateAlbum("Greatest Hits", "Example Artist", emptyList(), year = "1998")
            library.createOrUpdateAlbum("Greatest Hits", "Example Artist", emptyList(), year = "2024")
            account = library.sync.account
        } finally {
            library.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL(
                "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(
                    "blank-year",
                    "Greatest Hits",
                    "Example Artist",
                    "",
                    "",
                    "",
                    0,
                    1L,
                    1L,
                    account,
                ),
            )
        }
        val reopened = library(root)
        try {
            reopened.reload()
            assertEquals(3, reopened.state.value.albums.size)
            reopened.deduplicateAlbums()
            assertEquals(3, reopened.state.value.albums.size)
            assertEquals(
                setOf("1998", "", "2024"),
                reopened.state.value.albums.map { it.year }.toSet(),
            )
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingExistingAlbumsTableAddsMissingAccountColumn() = runBlocking {
        // MIG-01: schema 9 could already have an albums table without `account`.
        // The upgrade must add and backfill it instead of failing every query.
        val root = Files.createTempDirectory("mlib-album-account").toFile()
        val initial = library(root)
        try {
            initial.reload()
        } finally {
            initial.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL("ALTER TABLE albums DROP COLUMN account")
            db.execSQL(
                "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?)",
                arrayOf<Any>("legacy-album", "Legacy", "Artist", "1998", "", "", 0, 1L, 1L),
            )
            db.execSQL("PRAGMA user_version=9")
        }

        val upgraded = library(root)
        try {
            upgraded.reload()
            val album = upgraded.state.value.albums.firstOrNull { it.id == "legacy-album" }
            assertEquals("Legacy", album?.title)
            assertEquals("1998", album?.year)
        } finally {
            upgraded.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun albumDeduplicationDoesNotMergeSimilarTitles() = runBlocking {
        val root = Files.createTempDirectory("mlib-album-dedup").toFile()
        val library = library(root)
        try {
            library.reload()
            library.createOrUpdateAlbum("Greatest Hits", "Example Artist", emptyList())
            library.createOrUpdateAlbum("Greatest Hits 2", "Example Artist", emptyList())

            library.deduplicateAlbums()

            assertEquals(
                setOf("Greatest Hits", "Greatest Hits 2"),
                library.state.value.albums.map { it.title }.toSet(),
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun repairsUnavailablePlaylistMemberWithPlayableDuplicate() = runBlocking {
        val root = Files.createTempDirectory("mlib-playlist-repair").toFile()
        val library = library(root)
        try {
            library.reload()
            val deleted =
                Track(
                    "1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1,
                    fileKey = "same-recording",
                )
            val available =
                Track(
                    "1:11", 1, 11, 101, "Song", "Artist", 180, 1_000, "Source", 2,
                    fileKey = "same-recording",
                )
            library.source(ChatChoice(1, "Source"), true)
            library.upsert(listOf(deleted, available))
            val playlist = library.createPlaylist("Test", listOf(deleted.id))
            library.unavailable(1, listOf(10))

            assertEquals(1, library.repairPlaylistTracks(playlist))

            assertEquals(
                listOf(available.id),
                library.state.value.playlists.first { it.id == playlist }.tracks,
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun repairsUnavailableAlbumMemberWithPlayableDuplicate() = runBlocking {
        val root = Files.createTempDirectory("mlib-album-repair").toFile()
        val library = library(root)
        try {
            library.reload()
            val deleted =
                Track(
                    "1:20", 1, 20, 200, "Song", "Artist", 180, 1_000, "Source", 1,
                    fileKey = "same-album-recording",
                )
            val available =
                Track(
                    "1:21", 1, 21, 201, "Song", "Artist", 180, 1_000, "Source", 2,
                    fileKey = "same-album-recording",
                )
            library.source(ChatChoice(1, "Source"), true)
            library.upsert(listOf(deleted, available))
            val album = library.createOrUpdateAlbum("Album", "Artist", listOf(deleted.id))
            library.unavailable(1, listOf(20))

            assertEquals(1, library.repairAlbumTracks(album))

            assertEquals(
                listOf(available.id),
                library.state.value.albums.first { it.id == album }.tracks,
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingVersionSevenPreservesLibraryAndSyncJournal() = runBlocking {
        val root = Files.createTempDirectory("mlib-migration").toFile()
        val databaseFile = File(root, "library.db")
        val writer = "00000000-0000-0000-0000-000000000001"

        DesktopDatabase(databaseFile).use { db ->
            db.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY,chat INTEGER,message INTEGER,file INTEGER,title TEXT,artist TEXT,duration INTEGER,size INTEGER,source TEXT,date INTEGER,art TEXT DEFAULT '',path TEXT DEFAULT '',liked INTEGER DEFAULT 0,available INTEGER DEFAULT 1,document INTEGER DEFAULT 0,file_key TEXT DEFAULT '',remote_id TEXT DEFAULT '',saved INTEGER DEFAULT 0,cloud INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE sources(id INTEGER PRIMARY KEY,title TEXT,cursor INTEGER DEFAULT 0,complete INTEGER DEFAULT 0,document_cursor INTEGER DEFAULT 0,documents_complete INTEGER DEFAULT 0,newest INTEGER DEFAULT 0,document_newest INTEGER DEFAULT 0)")
            db.execSQL("CREATE TABLE playlists(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,sync_id TEXT,account INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("CREATE TABLE playlist_tracks(playlist INTEGER,track TEXT,position INTEGER,PRIMARY KEY(playlist,track))")
            db.execSQL("CREATE TABLE downloads(track TEXT PRIMARY KEY,position INTEGER)")
            db.execSQL("CREATE TABLE temporary_audio(file_key TEXT PRIMARY KEY,remote_id TEXT NOT NULL,path TEXT NOT NULL)")
            db.execSQL("CREATE TABLE playback_progress(track TEXT PRIMARY KEY,position INTEGER NOT NULL,duration INTEGER NOT NULL,file_key TEXT NOT NULL,size INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE sync_meta(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
            db.execSQL("CREATE TABLE sync_values(account INTEGER NOT NULL,key TEXT NOT NULL,clock INTEGER NOT NULL,writer TEXT NOT NULL,value TEXT NOT NULL,pending INTEGER NOT NULL DEFAULT 1,PRIMARY KEY(account,key))")
            db.execSQL("INSERT INTO sync_meta(key,value) VALUES('device',?),('clock','4'),('account','123')", arrayOf(writer))
            db.execSQL("INSERT INTO sources(id,title) VALUES(123,'GinjMusic')")
            db.execSQL("INSERT INTO tracks(id,chat,message,file,title,artist,duration,size,source,date,liked,available,document,file_key,remote_id,saved,cloud) VALUES('123:456',123,456,0,'Test Track','Test Artist',180,4000000,'GinjMusic',1700000000,1,1,0,'','',1,1)")
            db.execSQL("INSERT INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)", arrayOf<Any?>(123L, "favorite/123:456", 4L, writer, """{"v":true}"""))
            db.execSQL("PRAGMA user_version=7")
        }

        val library = library(root)
        try {
            library.reload()

            assertEquals(123L, library.sync.account)
            assertEquals("Test Track", library.state.value.tracks.single().title)
            assertEquals("GinjMusic", library.state.value.sources.single().title)
            assertEquals("favorite/123:456", library.sync.records().single().key)
            library.createOrUpdateAlbum("Test Album", "Test Artist", listOf("123:456"), year = "2024")
            assertEquals("Test Album", library.state.value.albums.single().title)
            assertEquals(listOf("123:456"), library.state.value.albums.single().tracks)
        } finally {
            library.close()
        }

        try {
            val reopened = library(root)
            try {
                reopened.reload()
                assertEquals("Test Track", reopened.state.value.tracks.single().title)
                assertEquals(123L, reopened.sync.account)
                assertTrue(reopened.sync.records().isNotEmpty())
                assertEquals("Test Album", reopened.state.value.albums.single().title)
                assertEquals(listOf("123:456"), reopened.state.value.albums.single().tracks)
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun repairEmptyCollectionsRebuildsAlbumAndPlaylistFromSyncOrder() = runBlocking {
        val root = Files.createTempDirectory("mlib-repair-collections").toFile()
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(123)
            val track =
                Track(
                    "1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1,
                    fileKey = "same-recording",
                )
            library.source(ChatChoice(1, "Source"), true)
            library.upsert(listOf(track))
            library.createOrUpdateAlbum("Album", "Artist", listOf(track.id))
            library.createPlaylist("List", listOf(track.id))
        } finally {
            library.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL("DELETE FROM album_tracks")
            db.execSQL("DELETE FROM playlist_tracks")
        }
        val reopened = library(root)
        try {
            reopened.reload()
            assertEquals(123L, reopened.sync.account)
            assertEquals(0, reopened.state.value.albums.single().tracks.size)
            assertEquals(0, reopened.state.value.playlists.single().tracks.size)
            assertEquals(2, reopened.sync.repairEmptyCollections())
            reopened.reload()
            assertEquals(listOf("1:10"), reopened.state.value.albums.single().tracks)
            assertEquals(listOf("1:10"), reopened.state.value.playlists.single().tracks)
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun reorderPlaylistsPersistsCustomOrder() = runBlocking {
        val root = Files.createTempDirectory("mlib-playlist-order").toFile()
        var first = 0L
        var second = 0L
        var third = 0L
        val library = library(root)
        try {
            library.reload()
            first = library.createPlaylist("Alpha")
            second = library.createPlaylist("Bravo")
            third = library.createPlaylist("Charlie")
            library.reorderPlaylists(listOf(third, first, second))
            assertEquals(
                listOf(third, first, second),
                library.state.value.playlists.map { it.id },
            )
        } finally {
            library.close()
        }
        try {
            val reopened = library(root)
            try {
                reopened.reload()
                assertEquals(
                    listOf(third, first, second),
                    reopened.state.value.playlists.map { it.id },
                )
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingSchemaFourteenAddsMetadataProvenanceAndBackfillsLegacy(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-metadata-schema").toFile()
        val initial = library(root)
        try {
            initial.reload()
            initial.source(ChatChoice(1, "Source"), true)
            initial.upsert(
                listOf(
                    Track(
                        "1:10", 1, 10, 100, "Known", "Artist", 180, 1_000, "Source", 2,
                        year = 1999,
                        genre = "Rock",
                    ),
                    Track(
                        "1:11", 1, 11, 101, "Empty", "Artist", 180, 1_000, "Source", 1,
                    ),
                ),
            )
        } finally {
            initial.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL("DROP TABLE metadata_changes")
            db.execSQL("DROP TABLE metadata_jobs")
            db.execSQL("ALTER TABLE tracks DROP COLUMN year_source")
            db.execSQL("ALTER TABLE tracks DROP COLUMN year_locked")
            db.execSQL("ALTER TABLE tracks DROP COLUMN genre_source")
            db.execSQL("ALTER TABLE tracks DROP COLUMN genre_locked")
            db.execSQL("PRAGMA user_version=14")
        }

        val upgraded = library(root)
        try {
            upgraded.reload()
            val known = upgraded.state.value.tracks.single { it.id == "1:10" }
            val empty = upgraded.state.value.tracks.single { it.id == "1:11" }
            assertEquals(1999, known.year)
            assertEquals("Rock", known.genre)
            assertEquals("LEGACY", known.yearSource)
            assertEquals("LEGACY", known.genreSource)
            assertTrue(!known.yearLocked && !known.genreLocked)
            assertEquals("", empty.yearSource)
            assertEquals("", empty.genreSource)
        } finally {
            upgraded.close()
        }

        DesktopDatabase(File(root, "library.db")).use { db ->
            val columns =
                db.rawQuery("PRAGMA table_info(tracks)", null).use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(1)) }
                }
            assertTrue(columns.containsAll(listOf("year_source", "year_locked", "genre_source", "genre_locked")))
            val tables =
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(0)) }
                }
            assertTrue(tables.containsAll(listOf("metadata_jobs", "metadata_changes")))
            // A lock that already exists must survive a repeated upgrade pass.
            db.execSQL("UPDATE tracks SET year_locked=1 WHERE id='1:10'")
            db.execSQL("PRAGMA user_version=14")
        }

        val repeated = library(root)
        try {
            repeated.reload()
            val known = repeated.state.value.tracks.single { it.id == "1:10" }
            assertEquals("LEGACY", known.yearSource)
            assertEquals("LEGACY", known.genreSource)
            assertTrue(known.yearLocked)
            assertTrue(!known.genreLocked)
        } finally {
            repeated.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingSchemaThirteenAddsAndBackfillsTrackFacets(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-track-facets").toFile()
        val initial = library(root)
        try {
            initial.reload()
        } finally {
            initial.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL("DROP INDEX IF EXISTS tracks_year")
            db.execSQL("DROP INDEX IF EXISTS tracks_genre")
            db.execSQL("ALTER TABLE tracks DROP COLUMN year")
            db.execSQL("ALTER TABLE tracks DROP COLUMN genre")
            db.execSQL("PRAGMA user_version=13")
            db.execSQL("INSERT INTO sources(id,title) VALUES(1,'Source')")
            db.execSQL(
                "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>("album", "Album", "Artist", "1985", "", "Rock", 0, 1L, 1L, 0L),
            )
            for ((id, message) in listOf("1:10" to 10L, "1:11" to 11L)) {
                db.execSQL(
                    "INSERT INTO tracks(id,chat,message,file,title,artist,duration,size,source,date) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any?>(id, 1L, message, 0, "Song", "Artist", 180, 1000, "Source", 1L),
                )
            }
            db.execSQL(
                "INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,?)",
                arrayOf<Any?>("album", "1:10", 0),
            )
        }

        val upgraded = library(root)
        try {
            upgraded.reload()
            val linked = upgraded.state.value.tracks.single { it.id == "1:10" }
            val unlinked = upgraded.state.value.tracks.single { it.id == "1:11" }
            assertEquals(1985, linked.year)
            assertEquals("Rock", linked.genre)
            assertEquals(0, unlinked.year)
            assertEquals("", unlinked.genre)
        } finally {
            upgraded.close()
        }

        DesktopDatabase(File(root, "library.db")).use { db ->
            val columns =
                db.rawQuery("PRAGMA table_info(tracks)", null).use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(1)) }
                }
            assertTrue(columns.contains("year"))
            assertTrue(columns.contains("genre"))
            val indexes =
                db.rawQuery("PRAGMA index_list(tracks)", null).use { c ->
                    buildList { while (c.moveToNext()) add(c.getString(1)) }
                }
            assertTrue(indexes.contains("tracks_year"))
            assertTrue(indexes.contains("tracks_genre"))
        }
        root.deleteRecursively()
    }

    @Test
    fun trackFacetBackfillPreservesOverridesAcrossRepeatedUpgrades(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-track-facets-overrides").toFile()
        val initial = library(root)
        try {
            initial.reload()
            initial.source(ChatChoice(1, "Source"), true)
            val overridden =
                Track(
                    "1:10", 1, 10, 100, "Override", "Artist", 180, 1_000, "Source", 2,
                    year = 1999,
                    genre = "Jazz",
                )
            val inherited =
                Track("1:11", 1, 11, 101, "Inherited", "Artist", 180, 1_000, "Source", 1)
            initial.upsert(listOf(overridden, inherited))
            initial.createOrUpdateAlbum(
                "Album",
                "Artist",
                listOf(overridden.id, inherited.id),
                year = "1985",
                genre = "Rock",
            )
        } finally {
            initial.close()
        }

        repeat(2) {
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("PRAGMA user_version=13")
            }
            val upgraded = library(root)
            try {
                upgraded.reload()
                val overridden = upgraded.state.value.tracks.single { it.id == "1:10" }
                val inherited = upgraded.state.value.tracks.single { it.id == "1:11" }
                assertEquals(1999, overridden.year)
                assertEquals("Jazz", overridden.genre)
                assertEquals(1985, inherited.year)
                assertEquals("Rock", inherited.genre)
            } finally {
                upgraded.close()
            }
        }
        root.deleteRecursively()
    }

    @Test
    fun hidingSourceKeepsAlbumMembersLoadedAndCounted() = runBlocking {
        val root = Files.createTempDirectory("mlib-album-hidden-source").toFile()
        val library = library(root)
        try {
            library.reload()
            val source = ChatChoice(1, "Source")
            library.source(source, true)
            val track = Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)
            library.upsert(listOf(track))
            val albumId = library.createOrUpdateAlbum("Album", "Artist", listOf(track.id))
            library.reload()
            assertEquals(1, library.state.value.albumCounts[albumId] ?: 0)
            assertTrue(library.state.value.visibleAlbums.any { it.id == albumId })

            library.source(source, false)
            library.reload()
            val hidden = library.state.value
            assertTrue(hidden.tracks.any { it.id == track.id })
            assertEquals(1, hidden.albumCounts[albumId] ?: 0)
            assertTrue(hidden.visibleAlbums.any { it.id == albumId })

            library.source(source, true)
            library.reload()
            val restored = library.state.value
            assertTrue(restored.tracks.any { it.id == track.id })
            assertEquals(1, restored.albumCounts[albumId] ?: 0)
            assertTrue(restored.visibleAlbums.any { it.id == albumId })
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun repairEmptyCollectionsRebuildsAlbumWithOnlyOrphanMembers() = runBlocking {
        val root = Files.createTempDirectory("mlib-album-orphan-repair").toFile()
        val library = library(root)
        var albumId = ""
        val trackId = "1:10"
        try {
            library.reload()
            library.sync.bind(123)
            library.source(ChatChoice(1, "Source"), true)
            library.upsert(
                listOf(Track(trackId, 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1)),
            )
            albumId = library.createOrUpdateAlbum("Album", "Artist", listOf(trackId))
        } finally {
            library.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL("DELETE FROM album_tracks")
            db.execSQL(
                "INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,?)",
                arrayOf<Any?>(albumId, "1:99", 0),
            )
        }
        val reopened = library(root)
        try {
            reopened.reload()
            assertEquals(123L, reopened.sync.account)
            assertEquals(0, reopened.state.value.albumCounts[albumId] ?: 0)
            assertEquals(1, reopened.sync.repairEmptyCollections())
            reopened.reload()
            val album = reopened.state.value.albums.single { it.id == albumId }
            assertEquals(listOf(trackId), album.tracks)
            assertEquals(1, reopened.state.value.albumCounts[albumId] ?: 0)
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingSchemaEighteenAddsRadioHistoryStorageAndPreservesLibrary() = runBlocking {
        val root = Files.createTempDirectory("mlib-radio-schema-eighteen").toFile()
        val initial = library(root)
        try {
            initial.reload()
            initial.source(ChatChoice(1, "Source"), true)
            initial.upsert(
                listOf(
                    Track("1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1),
                ),
            )
        } finally {
            initial.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL("DROP TABLE IF EXISTS radio_song_history")
            db.execSQL("DROP TABLE IF EXISTS radio_song_wishlist")
            db.execSQL("PRAGMA user_version=18")
        }

        val upgraded = library(root)
        try {
            upgraded.reload()
            assertEquals("Song", upgraded.state.value.tracks.single().title)
            assertEquals(1L, upgraded.state.value.sources.single().id)
            assertTrue(
                upgraded.radioSongHistoryStore.record(
                    "u1",
                    "Station",
                    "Artist",
                    "Song",
                    1_000L,
                )
            )
            val entry = upgraded.radioSongHistoryStore.history().single()
            assertTrue(upgraded.radioSongHistoryStore.toggleWishlist(entry, 2_000L))
            assertEquals(setOf(entry.songKey), upgraded.radioSongHistoryStore.wishlistKeys())
        } finally {
            upgraded.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            val version =
                db.rawQuery("PRAGMA user_version", null).use {
                    it.moveToFirst()
                    it.getInt(0)
                }
            assertEquals(24, version)
            val tables =
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                    buildList {
                        while (c.moveToNext()) add(c.getString(0))
                    }
                }
            assertTrue(
                tables.containsAll(
                    listOf("radio_song_history", "radio_song_wishlist")
                )
            )
            val indexes =
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                    buildList {
                        while (c.moveToNext()) add(c.getString(0))
                    }
                }
            assertTrue(
                indexes.containsAll(
                    listOf(
                        "radio_song_history_last_seen",
                        "radio_song_history_song_key",
                        "radio_song_wishlist_updated",
                    )
                )
            )
        }
        val reopened = library(root)
        try {
            reopened.reload()
            assertEquals("Song", reopened.state.value.tracks.single().title)
            assertEquals(1, reopened.radioSongHistoryStore.count())
            assertEquals(setOf("a:artist|t:song"), reopened.radioSongHistoryStore.wishlistKeys())
        } finally {
            reopened.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun stampedSchemaNineteenRepairsRadioHistoryTablesPreservingExistingData(): Unit =
        runBlocking {
        val root = Files.createTempDirectory("mlib-radio-schema-nineteen-repair").toFile()
        var historyId = 0L
        val initial = library(root)
        try {
            initial.reload()
            initial.source(ChatChoice(1, "Source"), true)
            initial.upsert(
                listOf(
                    Track("1:11", 1, 11, 101, "Kept", "Artist", 180, 1_000, "Source", 1),
                ),
            )
            assertTrue(
                initial.radioSongHistoryStore.record(
                    "u1",
                    "Station",
                    "Artist",
                    "History Song",
                    1_000L,
                )
            )
            val entry = initial.radioSongHistoryStore.history().single()
            historyId = entry.id
            assertTrue(initial.radioSongHistoryStore.toggleWishlist(entry, 2_000L))
        } finally {
            initial.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            db.execSQL("DROP INDEX IF EXISTS radio_song_history_song_key")
            db.execSQL("DROP TABLE IF EXISTS radio_song_wishlist")
            val version =
                db.rawQuery("PRAGMA user_version", null).use {
                    it.moveToFirst()
                    it.getInt(0)
                }
            assertEquals(24, version)
        }

        val repaired = library(root)
        try {
            repaired.reload()
            assertEquals("Kept", repaired.state.value.tracks.single().title)
            val history = repaired.radioSongHistoryStore.history()
            assertEquals(1, history.size)
            assertEquals(historyId, history.single().id)
            assertEquals("History Song", history.single().title)
            assertTrue(repaired.radioSongHistoryStore.wishlistKeys().isEmpty())
            assertTrue(repaired.radioSongHistoryStore.toggleWishlist(history.single(), 3_000L))
            assertEquals(
                setOf(history.single().songKey),
                repaired.radioSongHistoryStore.wishlistKeys(),
            )
        } finally {
            repaired.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            val tables =
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                    buildList {
                        while (c.moveToNext()) add(c.getString(0))
                    }
                }
            assertTrue(
                tables.containsAll(
                    listOf("radio_song_history", "radio_song_wishlist")
                )
            )
            val indexes =
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                    buildList {
                        while (c.moveToNext()) add(c.getString(0))
                    }
                }
            assertTrue(indexes.contains("radio_song_history_song_key"))
            assertTrue(indexes.contains("radio_song_wishlist_updated"))
        }
        root.deleteRecursively()
    }

    @Test
    fun upgradingSchemaNineteenAddsCrossfadeEnvelopeStorageAndPreservesLibrary() = runBlocking {
        val root = Files.createTempDirectory("mlib-crossfade-schema-nineteen").toFile()
        val trackId = "1:10"
        try {
            val initial = library(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track(trackId, 1, 10, 100, "Kept", "Artist", 180, 1_000, "Source", 1),
                    ),
                )
                initial.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:kept",
                        fileKey = "kept",
                        lufs = -14.0,
                        status = LoudnessStatus.READY,
                    ),
                )
                assertTrue(
                    initial.radioSongHistoryStore.record(
                        "u1",
                        "Station",
                        "Artist",
                        "History Song",
                        1_000L,
                    ),
                )
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP INDEX IF EXISTS crossfade_envelopes_version")
                db.execSQL("DROP INDEX IF EXISTS crossfade_envelopes_file_key")
                db.execSQL("DROP TABLE IF EXISTS crossfade_envelopes")
                db.execSQL("PRAGMA user_version=19")
            }

            val upgraded = library(root)
            try {
                upgraded.reload()
                assertEquals("Kept", upgraded.state.value.tracks.single().title)
                assertEquals(LoudnessStatus.READY, upgraded.loudnessRecord("fk:kept")?.status)
                assertEquals(1, upgraded.radioSongHistoryStore.count())
                val record =
                    CrossfadeEnvelopeRecord(
                        trackId = trackId,
                        fileKey = "kept",
                        sourceSize = 1_000L,
                        sourceMtime = 2_000L,
                        analyzedAt = 3_000L,
                        summary =
                            TrackEnvelopeSummary(
                                headSilenceMs = 100L,
                                headAttackMs = 50L,
                                tailSilenceMs = 200L,
                                tailFadeMs = 300L,
                                bodyRmsDbfs = -15.5,
                                durationMs = 180_000L,
                            ),
                    )
                assertTrue(upgraded.crossfadeEnvelopeStore.put(record))
                assertEquals(record, upgraded.crossfadeEnvelopeStore.get(trackId))
            } finally {
                upgraded.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
                val columns =
                    db.rawQuery("PRAGMA table_info(crossfade_envelopes)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(
                    columns.containsAll(
                        listOf(
                            "track_id",
                            "file_key",
                            "source_size",
                            "source_mtime",
                            "analysis_version",
                            "analyzed_at",
                            "head_silence_ms",
                            "head_attack_ms",
                            "tail_silence_ms",
                            "tail_fade_ms",
                            "body_rms_dbfs",
                            "duration_ms",
                        ),
                    ),
                )
                val indexes =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(indexes.contains("crossfade_envelopes_version"))
                assertTrue(indexes.contains("crossfade_envelopes_file_key"))
            }
            val reopened = library(root)
            try {
                reopened.reload()
                assertEquals(
                    -15.5,
                    reopened.crossfadeEnvelopeStore.get(trackId)?.summary?.bodyRmsDbfs!!,
                    0.0,
                )
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stampedSchemaTwentyRepairsCrossfadeEnvelopeStoragePreservingData(): Unit =
        runBlocking {
        val root = Files.createTempDirectory("mlib-crossfade-schema-twenty-repair").toFile()
        val trackId = "1:11"
        try {
            val initial = library(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track(trackId, 1, 11, 101, "Kept", "Artist", 180, 1_000, "Source", 1),
                    ),
                )
                assertTrue(
                    initial.crossfadeEnvelopeStore.put(
                        CrossfadeEnvelopeRecord(
                            trackId = trackId,
                            fileKey = "fk-kept",
                            sourceSize = 1_000L,
                            sourceMtime = 2_000L,
                            analyzedAt = 3_000L,
                            summary =
                                TrackEnvelopeSummary(
                                    headSilenceMs = 150L,
                                    headAttackMs = 75L,
                                    tailSilenceMs = 250L,
                                    tailFadeMs = 900L,
                                    bodyRmsDbfs = -17.25,
                                    durationMs = 190_000L,
                                ),
                        ),
                    ),
                )
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
                db.execSQL("DROP INDEX IF EXISTS crossfade_envelopes_version")
                db.execSQL("DROP INDEX IF EXISTS crossfade_envelopes_file_key")
                db.execSQL("ALTER TABLE crossfade_envelopes DROP COLUMN tail_fade_ms")
            }

            val repaired = library(root)
            try {
                repaired.reload()
                assertEquals("Kept", repaired.state.value.tracks.single().title)
                val record = repaired.crossfadeEnvelopeStore.get(trackId)
                assertNotNull(record)
                val found = record!!
                assertEquals("fk-kept", found.fileKey)
                assertEquals(150L, found.summary.headSilenceMs)
                assertEquals(75L, found.summary.headAttackMs)
                assertEquals(250L, found.summary.tailSilenceMs)
                assertEquals(0L, found.summary.tailFadeMs)
                assertEquals(-17.25, found.summary.bodyRmsDbfs, 0.0)
                assertEquals(190_000L, found.summary.durationMs)
                assertTrue(
                    repaired.crossfadeEnvelopeStore.put(
                        CrossfadeEnvelopeRecord(
                            trackId = "track-new",
                            summary = TrackEnvelopeSummary(tailFadeMs = 800L),
                        ),
                    ),
                )
                assertEquals(800L, repaired.crossfadeEnvelopeStore.get("track-new")?.summary?.tailFadeMs)
            } finally {
                repaired.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val columns =
                    db.rawQuery("PRAGMA table_info(crossfade_envelopes)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(columns.contains("tail_fade_ms"))
                val indexes =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(indexes.contains("crossfade_envelopes_version"))
                assertTrue(indexes.contains("crossfade_envelopes_file_key"))
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP TABLE crossfade_envelopes")
            }
            val recreated = library(root)
            try {
                recreated.reload()
                assertEquals("Kept", recreated.state.value.tracks.single().title)
                assertNull(recreated.crossfadeEnvelopeStore.get(trackId))
                assertTrue(
                    recreated.crossfadeEnvelopeStore.put(
                        CrossfadeEnvelopeRecord(trackId = trackId, fileKey = "rebuilt"),
                    ),
                )
                assertEquals("rebuilt", recreated.crossfadeEnvelopeStore.get(trackId)?.fileKey)
            } finally {
                recreated.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingSchemaTwentyAddsAutomationStorageAndPreservesExistingData() = runBlocking {
        val root = Files.createTempDirectory("mlib-automation-schema-twenty").toFile()
        val trackId = "1:10"
        try {
            val initial = library(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track(trackId, 1, 10, 100, "Kept", "Artist", 180, 1_000, "Source", 1),
                    ),
                )
                initial.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:kept",
                        fileKey = "kept",
                        lufs = -14.0,
                        status = LoudnessStatus.READY,
                    ),
                )
                assertTrue(
                    initial.radioSongHistoryStore.record(
                        "u1",
                        "Station",
                        "Artist",
                        "History Song",
                        1_000L,
                    ),
                )
                assertTrue(
                    initial.crossfadeEnvelopeStore.put(
                        CrossfadeEnvelopeRecord(
                            trackId = trackId,
                            fileKey = "kept",
                            summary = TrackEnvelopeSummary(tailFadeMs = 700L),
                        ),
                    ),
                )
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP INDEX IF EXISTS automation_rules_position")
                db.execSQL("DROP TABLE IF EXISTS automation_rules")
                db.execSQL("DROP TABLE IF EXISTS automation_meta")
                db.execSQL("PRAGMA user_version=20")
            }

            val upgraded = library(root)
            try {
                upgraded.reload()
                assertEquals("Kept", upgraded.state.value.tracks.single().title)
                assertEquals(LoudnessStatus.READY, upgraded.loudnessRecord("fk:kept")?.status)
                assertEquals(1, upgraded.radioSongHistoryStore.count())
                assertEquals(
                    700L,
                    upgraded.crossfadeEnvelopeStore.get(trackId)?.summary?.tailFadeMs,
                )
                val storedRule =
                    AutomationRule(
                        id = "r1",
                        name = "Rule",
                        enabled = true,
                        trigger = AutomationTriggerKind.CAR_CONNECTED,
                        radioUuid = "u1",
                        action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                        createdAt = 1L,
                        updatedAt = 2L,
                    )
                assertTrue(upgraded.automationStore.putRule(storedRule))
                assertTrue(upgraded.automationStore.setTravelModeEnabled(true))
            } finally {
                upgraded.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
                val tables =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(tables.containsAll(listOf("automation_rules", "automation_meta")))
                val columns =
                    db.rawQuery("PRAGMA table_info(automation_rules)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(
                    columns.containsAll(
                        listOf(
                            "id",
                            "name",
                            "enabled",
                            "position",
                            "trigger_kind",
                            "trigger_params",
                            "action_kind",
                            "action_params",
                            "preset",
                            "created_at",
                            "updated_at",
                        )
                    ),
                )
                val indexes =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(indexes.contains("automation_rules_position"))
                val indexColumns =
                    db.rawQuery("PRAGMA index_info(automation_rules_position)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(2)) }
                    }
                assertEquals(listOf("position", "id"), indexColumns)
            }
            val reopened = library(root)
            try {
                reopened.reload()
                assertEquals("Kept", reopened.state.value.tracks.single().title)
                assertEquals(1, reopened.radioSongHistoryStore.count())
                assertEquals(
                    700L,
                    reopened.crossfadeEnvelopeStore.get(trackId)?.summary?.tailFadeMs,
                )
                assertEquals("r1", reopened.automationStore.loadRules().single().id)
                assertTrue(reopened.automationStore.travelModeEnabled())
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stampedSchemaTwentyOneRepairsAutomationStoragePreservingData(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-automation-schema-twenty-one-repair").toFile()
        try {
            val initial = library(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track("1:11", 1, 11, 101, "Kept", "Artist", 180, 1_000, "Source", 1),
                    ),
                )
                assertTrue(
                    initial.automationStore.putRule(
                        AutomationRule(
                            id = "keep",
                            name = "Kept Rule",
                            enabled = true,
                            trigger = AutomationTriggerKind.WIFI_CONNECTED,
                            action = AutomationActionKind.CONTINUE_PODCAST,
                            preset = "custom",
                            createdAt = 10L,
                            updatedAt = 20L,
                        ),
                    ),
                )
                assertTrue(initial.automationStore.setTravelModeEnabled(true))
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
                db.execSQL("DROP INDEX IF EXISTS automation_rules_position")
                db.execSQL("ALTER TABLE automation_rules DROP COLUMN preset")
                db.execSQL("ALTER TABLE automation_rules DROP COLUMN updated_at")
                db.execSQL("DROP TABLE automation_meta")
            }

            val repaired = library(root)
            try {
                repaired.reload()
                assertEquals("Kept", repaired.state.value.tracks.single().title)
                val rule = repaired.automationStore.loadRules().single()
                assertEquals("keep", rule.id)
                assertEquals("Kept Rule", rule.name)
                assertEquals("", rule.preset)
                assertEquals(0L, rule.updatedAt)
                assertFalse(repaired.automationStore.travelModeEnabled())
                assertTrue(
                    repaired.automationStore.putRule(
                        AutomationRule(
                            id = "new",
                            name = "New Rule",
                            trigger = AutomationTriggerKind.CAR_CONNECTED,
                            action = AutomationActionKind.CONTINUE_PODCAST,
                        ),
                    ),
                )
                assertTrue(repaired.automationStore.setTravelModeEnabled(true))
                assertEquals(2, repaired.automationStore.loadRules().size)
            } finally {
                repaired.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val columns =
                    db.rawQuery("PRAGMA table_info(automation_rules)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(columns.containsAll(listOf("preset", "updated_at")))
                val indexes =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(indexes.contains("automation_rules_position"))
                val tables =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(tables.contains("automation_meta"))
            }
            val reopened = library(root)
            try {
                reopened.reload()
                assertEquals(2, reopened.automationStore.loadRules().size)
                assertTrue(reopened.automationStore.travelModeEnabled())
                assertEquals("Kept", reopened.state.value.tracks.single().title)
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingSchemaTwentyOneAddsMixAnalysisStorageAndPreservesExistingData() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-schema-twenty-one").toFile()
        val trackId = "1:10"
        try {
            val initial = library(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track(trackId, 1, 10, 100, "Kept", "Artist", 180, 1_000, "Source", 1),
                    ),
                )
                initial.saveLoudness(
                    LoudnessTrackRecord(
                        contentKey = "fk:kept",
                        fileKey = "kept",
                        lufs = -14.0,
                        status = LoudnessStatus.READY,
                    ),
                )
                assertTrue(
                    initial.radioSongHistoryStore.record(
                        "u1",
                        "Station",
                        "Artist",
                        "History Song",
                        1_000L,
                    ),
                )
                assertTrue(
                    initial.crossfadeEnvelopeStore.put(
                        CrossfadeEnvelopeRecord(
                            trackId = trackId,
                            fileKey = "kept",
                            summary = TrackEnvelopeSummary(tailFadeMs = 650L),
                        ),
                    ),
                )
                assertTrue(
                    initial.automationStore.putRule(
                        AutomationRule(
                            id = "keep",
                            name = "Kept Rule",
                            trigger = AutomationTriggerKind.CAR_CONNECTED,
                            action = AutomationActionKind.CONTINUE_PODCAST,
                        ),
                    ),
                )
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("DROP INDEX IF EXISTS mix_analyses_version")
                db.execSQL("DROP INDEX IF EXISTS mix_analyses_file_key")
                db.execSQL("DROP INDEX IF EXISTS mix_analyses_track_id")
                db.execSQL("DROP TABLE IF EXISTS mix_analyses")
                db.execSQL("PRAGMA user_version=21")
            }

            val record =
                MixAnalysisRecord(
                    trackId = trackId,
                    fileKey = "kept",
                    sourceSize = 1_000L,
                    sourceMtime = 2_000L,
                    analyzedAt = 3_000L,
                    analysis =
                        TrackMixAnalysis(
                            bpm = 128.0,
                            beatPeriodMs = 468.75,
                            firstBeatMs = 120L,
                            firstDownbeatMs = 589L,
                            firstAudibleMs = 80L,
                            phraseBeats = 16,
                            confidence = 0.82f,
                            energy = 0.71f,
                            durationMs = 180_000L,
                        ),
                )
            val upgraded = library(root)
            try {
                upgraded.reload()
                assertEquals("Kept", upgraded.state.value.tracks.single().title)
                assertEquals(LoudnessStatus.READY, upgraded.loudnessRecord("fk:kept")?.status)
                assertEquals(1, upgraded.radioSongHistoryStore.count())
                assertEquals(
                    650L,
                    upgraded.crossfadeEnvelopeStore.get(trackId)?.summary?.tailFadeMs,
                )
                assertEquals("keep", upgraded.automationStore.loadRules().single().id)
                assertTrue(upgraded.mixAnalysisStore.put(record))
                assertEquals(record, upgraded.mixAnalysisStore.get(trackId))
            } finally {
                upgraded.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
                val tables =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(tables.contains("mix_analyses"))
                val columns =
                    db.rawQuery("PRAGMA table_info(mix_analyses)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(
                    columns.containsAll(
                        listOf(
                            "track_id",
                            "file_key",
                            "source_size",
                            "source_mtime",
                            "analysis_version",
                            "analyzed_at",
                            "bpm",
                            "beat_period_ms",
                            "first_beat_ms",
                            "first_downbeat_ms",
                            "first_audible_ms",
                            "phrase_beats",
                            "confidence",
                            "energy",
                            "duration_ms",
                        ),
                    ),
                )
                val indexes =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(indexes.contains("mix_analyses_track_id"))
                assertTrue(indexes.contains("mix_analyses_version"))
                assertTrue(indexes.contains("mix_analyses_file_key"))
            }
            val reopened = library(root)
            try {
                reopened.reload()
                assertEquals(record, reopened.mixAnalysisStore.get(trackId))
                assertEquals("Kept", reopened.state.value.tracks.single().title)
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stampedSchemaTwentyTwoRepairsMixAnalysisStoragePreservingData(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-schema-twenty-two-repair").toFile()
        val trackId = "1:11"
        try {
            val initial = library(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track(trackId, 1, 11, 101, "Kept", "Artist", 180, 1_000, "Source", 1),
                    ),
                )
                assertTrue(
                    initial.mixAnalysisStore.put(
                        MixAnalysisRecord(
                            trackId = trackId,
                            fileKey = "fk-kept",
                            sourceSize = 1_000L,
                            sourceMtime = 2_000L,
                            analyzedAt = 3_000L,
                            analysis =
                                TrackMixAnalysis(
                                    bpm = 140.0,
                                    beatPeriodMs = 428.57142857142856,
                                    firstBeatMs = 90L,
                                    firstDownbeatMs = 518L,
                                    firstAudibleMs = 70L,
                                    phraseBeats = 16,
                                    confidence = 0.75f,
                                    energy = 0.65f,
                                    durationMs = 190_000L,
                                ),
                        ),
                    ),
                )
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
                db.execSQL("DROP INDEX IF EXISTS mix_analyses_version")
                db.execSQL("DROP INDEX IF EXISTS mix_analyses_file_key")
                db.execSQL("ALTER TABLE mix_analyses DROP COLUMN energy")
                db.execSQL("ALTER TABLE mix_analyses DROP COLUMN phrase_beats")
            }

            val repaired = library(root)
            try {
                repaired.reload()
                assertEquals("Kept", repaired.state.value.tracks.single().title)
                val found = repaired.mixAnalysisStore.get(trackId)
                assertNotNull(found)
                assertEquals("fk-kept", found!!.fileKey)
                assertEquals(140.0, found.analysis.bpm, 0.0)
                assertEquals(428.57142857142856, found.analysis.beatPeriodMs, 1e-9)
                assertEquals(90L, found.analysis.firstBeatMs)
                assertEquals(518L, found.analysis.firstDownbeatMs)
                assertEquals(70L, found.analysis.firstAudibleMs)
                assertEquals(16, found.analysis.phraseBeats)
                assertEquals(0.75f, found.analysis.confidence, 0f)
                assertEquals(0f, found.analysis.energy, 0f)
                assertEquals(190_000L, found.analysis.durationMs)
                assertTrue(
                    repaired.mixAnalysisStore.put(
                        MixAnalysisRecord(
                            trackId = "track-new",
                            analysis =
                                TrackMixAnalysis(
                                    bpm = 100.0,
                                    beatPeriodMs = 600.0,
                                    firstBeatMs = 0L,
                                    firstDownbeatMs = 0L,
                                    confidence = 0.6f,
                                    energy = 0.5f,
                                    durationMs = 60_000L,
                                ),
                        ),
                    ),
                )
                assertEquals(0.5f, repaired.mixAnalysisStore.get("track-new")?.analysis?.energy)
            } finally {
                repaired.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val columns =
                    db.rawQuery("PRAGMA table_info(mix_analyses)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(columns.contains("energy"))
                assertTrue(columns.contains("phrase_beats"))
                val indexes =
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type='index'", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                assertTrue(indexes.contains("mix_analyses_version"))
                assertTrue(indexes.contains("mix_analyses_file_key"))
                db.execSQL("DROP TABLE mix_analyses")
            }
            val recreated = library(root)
            try {
                recreated.reload()
                assertEquals("Kept", recreated.state.value.tracks.single().title)
                assertNull(recreated.mixAnalysisStore.get(trackId))
                assertTrue(
                    recreated.mixAnalysisStore.put(
                        MixAnalysisRecord(
                            trackId = trackId,
                            fileKey = "rebuilt",
                            analysis =
                                TrackMixAnalysis(
                                    bpm = 120.0,
                                    beatPeriodMs = 500.0,
                                    firstBeatMs = 0L,
                                    firstDownbeatMs = 0L,
                                    confidence = 0.7f,
                                    durationMs = 60_000L,
                                ),
                        ),
                    ),
                )
                assertEquals("rebuilt", recreated.mixAnalysisStore.get(trackId)?.fileKey)
            } finally {
                recreated.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mixAnalysisTableIsExcludedFromExportAndSyncSettings(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-global-exclusion").toFile()
        try {
            val library = library(root)
            try {
                library.reload()
                library.sync.bind(123L)
                assertTrue(
                    library.mixAnalysisStore.put(
                        MixAnalysisRecord(
                            trackId = "MIX_MIGRATION_SECRET",
                            fileKey = "MIX_MIGRATION_KEY",
                            analysis =
                                TrackMixAnalysis(
                                    bpm = 128.0,
                                    beatPeriodMs = 468.75,
                                    firstBeatMs = 0L,
                                    firstDownbeatMs = 0L,
                                    confidence = 0.8f,
                                    durationMs = 60_000L,
                                ),
                        ),
                    ),
                )
                for (json in listOf(library.exportJson(), library.exportJson(includeDiagnostics = true))) {
                    assertFalse(json.contains("mix_analyses"))
                    assertFalse(json.contains("MIX_MIGRATION_SECRET"))
                    assertFalse(json.contains("MIX_MIGRATION_KEY"))
                }
                assertFalse(
                    library.sync.records().any {
                        it.key.contains("mix_analys") ||
                            it.value.contains("MIX_MIGRATION_SECRET")
                    },
                )
            } finally {
                library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingSchemaTwentyTwoAddsPlaylistMixColumnAndPreservesData() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-schema-twenty-two").toFile()
        val trackId = "1:10"
        try {
            val initial = library(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track(trackId, 1, 10, 100, "Kept", "Artist", 180, 1_000, "Source", 1),
                    ),
                )
                initial.reload()
                initial.createPlaylist(
                    "Legacy List",
                    listOf(trackId),
                    description = "Kept description",
                    coverUrl = "https://example.test/legacy.jpg",
                )
                assertTrue(
                    initial.mixAnalysisStore.put(
                        MixAnalysisRecord(
                            trackId = trackId,
                            fileKey = "fk-kept",
                            analysis =
                                TrackMixAnalysis(
                                    bpm = 128.0,
                                    beatPeriodMs = 468.75,
                                    firstBeatMs = 0L,
                                    firstDownbeatMs = 0L,
                                    confidence = 0.8f,
                                    durationMs = 60_000L,
                                ),
                        ),
                    ),
                )
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("ALTER TABLE playlists DROP COLUMN mix_enabled")
                db.execSQL("PRAGMA user_version=22")
            }

            val upgraded = library(root)
            try {
                upgraded.reload()
                val track = upgraded.state.value.tracks.single()
                assertEquals("Kept", track.title)
                val playlist = upgraded.state.value.playlists.single()
                assertEquals("Legacy List", playlist.name)
                assertEquals("Kept description", playlist.description)
                assertEquals("https://example.test/legacy.jpg", playlist.coverUrl)
                assertEquals(listOf(trackId), playlist.tracks)
                assertFalse(playlist.mixEnabled)
                assertEquals("fk-kept", upgraded.mixAnalysisStore.get(trackId)?.fileKey)

                upgraded.setPlaylistMixEnabled(playlist.id, true)
                assertTrue(upgraded.state.value.playlists.single().mixEnabled)
            } finally {
                upgraded.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
                val columns =
                    db.rawQuery("PRAGMA table_info(playlists)", null).use { c ->
                        buildMap {
                            while (c.moveToNext()) {
                                put(
                                    c.getString(1),
                                    Triple(c.getInt(3) == 1, c.getString(4), c.getString(2)),
                                )
                            }
                        }
                    }
                val mix = columns.getValue("mix_enabled")
                assertTrue(mix.first)
                assertEquals("0", mix.second)
                assertEquals("INTEGER", mix.third.uppercase())
                val stored =
                    db.rawQuery("SELECT mix_enabled FROM playlists WHERE name='Legacy List'", null)
                        .use { it.moveToFirst(); it.getInt(0) }
                assertEquals(1, stored)
                db.execSQL(
                    "INSERT INTO playlists(name,description,cover_url,created_at,updated_at,position,account) VALUES('Default', '', '', 1, 1, 1, 0)"
                )
                val defaultMix =
                    db.rawQuery("SELECT mix_enabled FROM playlists WHERE name='Default'", null)
                        .use { it.moveToFirst(); it.getInt(0) }
                assertEquals(0, defaultMix)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stampedSchemaTwentyThreeRepairsMissingMixColumnIdempotently() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-schema-twenty-three-repair").toFile()
        try {
            val initial = library(root)
            try {
                initial.reload()
                val id = initial.createPlaylist("Kept Mix", emptyList(), mixEnabled = true)
                assertTrue(initial.state.value.playlists.single { it.id == id }.mixEnabled)
            } finally {
                initial.close()
            }
            // Re-running the schema-22 upgrade with the column already present must be a no-op.
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("PRAGMA user_version=22")
            }
            val guarded = library(root)
            try {
                guarded.reload()
                assertTrue(guarded.state.value.playlists.single().mixEnabled)
            } finally {
                guarded.close()
            }
            // A database stamped 23 but missing the column is repaired on open.
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("ALTER TABLE playlists DROP COLUMN mix_enabled")
                db.execSQL("PRAGMA user_version=23")
            }
            val repaired = library(root)
            try {
                repaired.reload()
                assertEquals("Kept Mix", repaired.state.value.playlists.single().name)
                assertFalse(repaired.state.value.playlists.single().mixEnabled)
                repaired.setPlaylistMixEnabled(repaired.state.value.playlists.single().id, true)
                assertTrue(repaired.state.value.playlists.single().mixEnabled)
            } finally {
                repaired.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val columns =
                    db.rawQuery("PRAGMA table_info(playlists)", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(1)) }
                    }
                assertTrue(columns.contains("mix_enabled"))
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
            }
            // Opening again is idempotent and preserves the repaired value.
            val reopened = library(root)
            try {
                reopened.reload()
                assertTrue(reopened.state.value.playlists.single().mixEnabled)
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun upgradingSchemaFiveSeedsExistingPlaylistMixFalse() = runBlocking {
        val root = Files.createTempDirectory("mlib-mix-schema-five").toFile()
        val databaseFile = File(root, "library.db")
        try {
            DesktopDatabase(databaseFile).use { db ->
                db.execSQL("CREATE TABLE tracks(id TEXT PRIMARY KEY,chat INTEGER,message INTEGER,file INTEGER,title TEXT,artist TEXT,duration INTEGER,size INTEGER,source TEXT,date INTEGER,art TEXT DEFAULT '',path TEXT DEFAULT '',liked INTEGER DEFAULT 0,available INTEGER DEFAULT 1,document INTEGER DEFAULT 0,file_key TEXT DEFAULT '',remote_id TEXT DEFAULT '',saved INTEGER DEFAULT 0)")
                db.execSQL("CREATE TABLE sources(id INTEGER PRIMARY KEY,title TEXT,cursor INTEGER DEFAULT 0,complete INTEGER DEFAULT 0,document_cursor INTEGER DEFAULT 0,documents_complete INTEGER DEFAULT 0,newest INTEGER DEFAULT 0,document_newest INTEGER DEFAULT 0)")
                db.execSQL("CREATE TABLE playlists(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT)")
                db.execSQL("CREATE TABLE playlist_tracks(playlist INTEGER,track TEXT,position INTEGER,PRIMARY KEY(playlist,track))")
                db.execSQL("CREATE TABLE downloads(track TEXT PRIMARY KEY,position INTEGER)")
                db.execSQL("CREATE TABLE temporary_audio(file_key TEXT PRIMARY KEY,remote_id TEXT NOT NULL,path TEXT NOT NULL)")
                db.execSQL("CREATE TABLE playback_progress(track TEXT PRIMARY KEY,position INTEGER NOT NULL,duration INTEGER NOT NULL,file_key TEXT NOT NULL,size INTEGER NOT NULL)")
                db.execSQL("INSERT INTO playlists(id,name) VALUES(1,'Seeded Legacy')")
                db.execSQL("PRAGMA user_version=5")
            }

            val upgraded = library(root)
            try {
                upgraded.reload()
                val playlist = upgraded.state.value.playlists.single()
                assertEquals("Seeded Legacy", playlist.name)
                assertFalse(playlist.mixEnabled)
                val uid =
                    upgraded.sync.records()
                        .single { it.key.startsWith("playlist/") && it.key.endsWith("/name") }
                        .key.split('/')[1]
                val mixRecord = upgraded.sync.records().single { it.key == "playlist/$uid/mix" }
                assertEquals(false, JSONObject(mixRecord.value).get("v"))
            } finally {
                upgraded.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun playlistMixCrudReopenExportAndMetadataStayIndependent() = runBlocking {
        val root = Files.createTempDirectory("mlib-playlist-mix-crud").toFile()
        val library = library(root)
        var defaultId = 0L
        var mixId = 0L
        try {
            library.reload()
            defaultId = library.createPlaylist("Normal")
            mixId = library.createPlaylist("With Mix", mixEnabled = true)
            assertEquals(false, library.state.value.playlists.first { it.id == defaultId }.mixEnabled)
            assertEquals(true, library.state.value.playlists.first { it.id == mixId }.mixEnabled)
            val uid =
                library.sync.records()
                    .single {
                        it.key.endsWith("/name") &&
                            JSONObject(it.value).getString("v") == "Normal"
                    }
                    .key
                    .split('/')[1]
            assertTrue(
                library.sync.records()
                    .single { it.key == "playlist/$uid/mix" }
                    .value
                    .contains("false")
            )

            val beforeMix = library.sync.records().filter { it.key != "playlist/$uid/mix" }
            library.setPlaylistMixEnabled(defaultId, true)
            assertEquals(true, library.state.value.playlists.first { it.id == defaultId }.mixEnabled)
            assertEquals(
                beforeMix,
                library.sync.records().filter { it.key != "playlist/$uid/mix" },
            )
            assertTrue(
                library.sync.records()
                    .single { it.key == "playlist/$uid/mix" }
                    .value
                    .contains("true")
            )

            val mixRecord = library.sync.records().single { it.key == "playlist/$uid/mix" }
            val metadataBefore = library.sync.records().single { it.key == "playlist/$uid/metadata" }
            library.updatePlaylistMetadata(defaultId, "Updated", "https://example.test/cover.jpg")
            assertEquals(
                mixRecord.clock,
                library.sync.records().single { it.key == "playlist/$uid/mix" }.clock,
            )
            assertTrue(
                library.sync.records().single { it.key == "playlist/$uid/metadata" }.clock >
                    metadataBefore.clock
            )
            assertTrue(library.state.value.playlists.first { it.id == defaultId }.mixEnabled)

            val metadataAfter = library.sync.records().single { it.key == "playlist/$uid/metadata" }
            library.setPlaylistMixEnabled(defaultId, false)
            assertEquals(false, library.state.value.playlists.first { it.id == defaultId }.mixEnabled)
            assertEquals(
                metadataAfter,
                library.sync.records().single { it.key == "playlist/$uid/metadata" },
            )

            val recordsBeforeNoop = library.sync.records()
            val updatedBefore = library.state.value.playlists.first { it.id == defaultId }.updatedAt
            Thread.sleep(5)
            library.setPlaylistMixEnabled(defaultId, false)
            library.setPlaylistMixEnabled(999_999L, true)
            assertEquals(recordsBeforeNoop, library.sync.records())
            assertEquals(updatedBefore, library.state.value.playlists.first { it.id == defaultId }.updatedAt)
            assertEquals(false, library.state.value.playlists.first { it.id == defaultId }.mixEnabled)

            val export = JSONObject(library.exportJson())
            assertEquals(
                setOf("schema", "exported_at", "tracks", "albums", "playlists", "sources"),
                export.keys().asSequence().toSet(),
            )
            assertEquals(1, export.getInt("schema"))
            val exported = export.getJSONArray("playlists")
            val byName =
                (0 until exported.length()).map { exported.getJSONObject(it) }
                    .associateBy { it.getString("name") }
            assertEquals(false, byName.getValue("Normal").getBoolean("mix"))
            assertEquals(true, byName.getValue("With Mix").getBoolean("mix"))
            assertEquals("Updated", byName.getValue("Normal").getString("description"))
        } finally {
            library.close()
        }
        try {
            val reopened = library(root)
            try {
                reopened.reload()
                assertEquals(
                    false,
                    reopened.state.value.playlists.first { it.id == defaultId }.mixEnabled,
                )
                assertEquals(
                    true,
                    reopened.state.value.playlists.first { it.id == mixId }.mixEnabled,
                )
            } finally {
                reopened.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun playlistMixSurvivesRepairCloneAndDuplicateMerge() = runBlocking {
        val root = Files.createTempDirectory("mlib-playlist-mix-repair").toFile()
        val library = library(root)
        try {
            library.reload()
            library.sync.bind(1L)
            val deleted =
                Track(
                    "1:10", 1, 10, 100, "Song", "Artist", 180, 1_000, "Source", 1,
                    fileKey = "same-recording",
                )
            val available =
                Track(
                    "1:11", 1, 11, 101, "Song", "Artist", 180, 1_000, "Source", 2,
                    fileKey = "same-recording",
                )
            library.source(ChatChoice(1, "Source"), true)
            library.upsert(listOf(deleted, available))
            library.reload()
            val playlist = library.createPlaylist("Repair Mix", listOf(deleted.id), mixEnabled = true)
            val clone = library.createPlaylist("Repair Mix", listOf(deleted.id))
            library.unavailable(1, listOf(10))
            assertEquals(1, library.repairPlaylistTracks(playlist))
            assertEquals(1, library.repairPlaylistTracks(clone))
            assertEquals(
                listOf(available.id),
                library.state.value.playlists.first { it.id == playlist }.tracks,
            )
            assertTrue(library.state.value.playlists.first { it.id == playlist }.mixEnabled)
            assertFalse(library.state.value.playlists.first { it.id == clone }.mixEnabled)

            val source =
                Track(
                    "1:20", 1, 20, 200, "Other", "Artist", 180, 1_000, "Source", 3,
                )
            val duplicate =
                Track(
                    "1:21", 1, 21, 201, "Other", "Artist", 180, 1_000, "Source", 4,
                )
            library.upsert(listOf(source, duplicate))
            library.reload()
            val mergePlaylist =
                library.createPlaylist("Merge Mix", listOf(duplicate.id), mixEnabled = true)
            assertEquals(1, library.mergeTracks(source.id, listOf(duplicate.id)))
            assertEquals(
                listOf(source.id),
                library.state.value.playlists.first { it.id == mergePlaylist }.tracks,
            )
            assertTrue(library.state.value.playlists.first { it.id == mergePlaylist }.mixEnabled)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun visibleAlbumsRequiresAtLeastOneLoadedMember() {
        val loaded = Track("1:1", 1, 1, 1, "Song", "Artist", 180, 1_000, "Source", 1)
        val present = Album(
            id = "present",
            title = "Present",
            artist = "Artist",
            createdAt = 1L,
            updatedAt = 1L,
            tracks = listOf(loaded.id),
        )
        val missing = Album(
            id = "missing",
            title = "Missing",
            artist = "Artist",
            createdAt = 1L,
            updatedAt = 1L,
            tracks = listOf("9:9"),
        )
        val state = LibraryState(tracks = listOf(loaded), albums = listOf(present, missing))
        assertEquals(listOf("present"), state.visibleAlbums.map { it.id })
    }

    @Test
    fun upgradingSchemaTwentyThreeAddsTrackOriginColumnsAndRepairsOnOpen() = runBlocking {
        val root = Files.createTempDirectory("mlib-origin-schema-twenty-three").toFile()
        val trackId = "1:10"
        try {
            val initial = library(root)
            try {
                initial.reload()
                initial.source(ChatChoice(1, "Source"), true)
                initial.upsert(
                    listOf(
                        Track(trackId, 1, 10, 100, "Kept", "Artist", 180, 1_000, "Source", 1),
                    ),
                )
            } finally {
                initial.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("ALTER TABLE tracks DROP COLUMN origin_chat")
                db.execSQL("ALTER TABLE tracks DROP COLUMN origin_message")
                db.execSQL("PRAGMA user_version=23")
            }

            val upgraded = library(root)
            try {
                upgraded.reload()
                val existing = upgraded.state.value.tracks.single()
                assertEquals(0L, existing.originChatId)
                assertEquals(0L, existing.originMessageId)
                upgraded.upsert(
                    listOf(
                        existing.copy(
                            originChatId = -1_000_000_123_456L,
                            originMessageId = 77L,
                        ),
                    ),
                )
                upgraded.reload()
                val stored = upgraded.state.value.tracks.single()
                assertEquals(-1_000_000_123_456L, stored.originChatId)
                assertEquals(77L, stored.originMessageId)
            } finally {
                upgraded.close()
            }
            DesktopDatabase(File(root, "library.db")).use { db ->
                val version =
                    db.rawQuery("PRAGMA user_version", null).use {
                        it.moveToFirst()
                        it.getInt(0)
                    }
                assertEquals(24, version)
                val columns =
                    db.rawQuery("PRAGMA table_info(tracks)", null).use { c ->
                        buildMap {
                            while (c.moveToNext()) {
                                put(
                                    c.getString(1),
                                    Triple(c.getInt(3) == 1, c.getString(4), c.getString(2)),
                                )
                            }
                        }
                    }
                val originChat = columns.getValue("origin_chat")
                val originMessage = columns.getValue("origin_message")
                assertFalse(originChat.first)
                assertFalse(originMessage.first)
                assertEquals("0", originChat.second)
                assertEquals("0", originMessage.second)
                assertEquals("INTEGER", originChat.third.uppercase())
                assertEquals("INTEGER", originMessage.third.uppercase())
            }

            // A database stamped 24 but missing the columns is repaired on open.
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL("ALTER TABLE tracks DROP COLUMN origin_chat")
                db.execSQL("ALTER TABLE tracks DROP COLUMN origin_message")
                db.execSQL("PRAGMA user_version=24")
            }
            val repaired = library(root)
            try {
                repaired.reload()
                assertEquals(trackId, repaired.state.value.tracks.single().id)
                assertEquals(0L, repaired.state.value.tracks.single().originChatId)
                assertEquals(0L, repaired.state.value.tracks.single().originMessageId)
            } finally {
                repaired.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }
}

private class MigrationPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "migration-test"
    override val systemVersion = "test"
    override val locale = Locale.forLanguageTag("pt-PT")
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = object : TdClient {
        override fun createClientId() = 1
        override fun send(client: Int, request: String) = Unit
        override fun receive(timeout: Double): String? = null
        override fun execute(request: String): String? = null
    }
    private val preferences = mutableMapOf<String, MemoryPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { MemoryPreferences() }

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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in migration tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class MemoryPreferences : Preferences {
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
    val platform = MigrationPlatform(root)
    AppText.initialize(platform)
    return Library(platform)
}
