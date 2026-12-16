package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackDeletionTest {
    private fun tempRoot(name: String) = Files.createTempDirectory("mlib-$name").toFile()

    private fun importedId() = "local:${UUID.randomUUID()}"

    private fun audioFile(root: File, name: String, bytes: Int = 64): File {
        val directory = File(root, "imports").apply { mkdirs() }
        return File(directory, name).apply { writeBytes(ByteArray(bytes) { (it + 1).toByte() }) }
    }

    private fun localFile(root: File, name: String, bytes: Int = 64): File {
        val directory = File(root, "cache").apply { mkdirs() }
        return File(directory, name).apply { writeBytes(ByteArray(bytes) { (it + 3).toByte() }) }
    }

    private fun withApp(
        root: File,
        block: suspend (SpotygramApp, DeletionPlatform) -> Unit,
    ) = runBlocking {
        val platform = DeletionPlatform(root)
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.start()
        app.awaitLibrary()
        try {
            block(app, platform)
        } finally {
            app.scope.cancel()
            app.library.close()
        }
    }

    private fun syncValue(records: List<LibrarySync.Record>, key: String): Any? =
        JSONObject(records.single { it.key == key }.value).get("v")

    private fun arrayStrings(value: Any?): List<String> {
        val array = value as JSONArray
        return (0 until array.length()).map { array.getString(it) }
    }

    private fun dbLong(file: File, sql: String, vararg args: String): Long =
        DesktopDatabase(file).use { db ->
            db.rawQuery(sql, arrayOf(*args)).use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            }
        }

    private fun dbString(file: File, sql: String, vararg args: String): String =
        DesktopDatabase(file).use { db ->
            db.rawQuery(sql, arrayOf(*args)).use { c ->
                if (c.moveToFirst()) c.getString(0) else ""
            }
        }

    private fun dbExec(file: File, sql: String, vararg args: Any?) {
        DesktopDatabase(file).use { db -> db.execSQL(sql, arrayOf(*args)) }
    }

    @Test
    fun importedDeletionCleansFilesMembershipsSyncAndLocalCaches() {
        val root = tempRoot("delete-imported")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                val id = importedId()
                val audio = audioFile(root, id, 128)
                val art = File(platform.importsDir, "$id.jpg").apply { writeBytes(byteArrayOf(9, 8, 7)) }
                val track =
                    Track(
                        id = id,
                        chatId = 0,
                        messageId = 0,
                        fileId = 0,
                        title = "Imported Song",
                        artist = "Artist",
                        duration = 120,
                        size = audio.length(),
                        source = "Device",
                        date = 1,
                        art = art.path,
                        path = audio.path,
                        fileKey = "fkey-1",
                    )
                val other =
                    Track("1:20", 1, 20, 200, "Other", "Artist", 120, 100, "Chat", 2)
                app.library.upsert(listOf(track, other))
                app.library.reload()
                val playlist = app.library.createPlaylist("List", listOf(track.id, other.id))
                val album =
                    app.library.createOrUpdateAlbum("Album", "Artist", listOf(track.id, other.id))
                app.library.like(track)
                app.library.enqueue(listOf(track.id))
                app.library.savePlaybackProgress(
                    mapOf(
                        track.id to
                            PlaybackProgress(1000, 120_000, "fkey-1", track.size)
                    )
                )
                app.library.claimTemporary(TemporaryAudio("fkey-1", "remote-1", audio.path))
                val loudness = app.library.loudnessStore()
                loudness.upsertTrack(
                    LoudnessTrackRecord(
                        contentKey = "ck-1",
                        fileKey = "fkey-1",
                        status = LoudnessStatus.READY,
                    )
                )
                loudness.linkTrack(track.id, "ck-1")
                val dbFile = File(root, "library.db")
                dbExec(dbFile, "INSERT OR REPLACE INTO crossfade_envelopes(track_id) VALUES(?)", track.id)
                dbExec(dbFile, "INSERT OR REPLACE INTO mix_analyses(track_id) VALUES(?)", track.id)
                dbExec(
                    dbFile,
                    "INSERT INTO metadata_changes(job_id,track,field) VALUES(?,?,?)",
                    1L,
                    track.id,
                    "year",
                )

                val summary = app.removeLocalTracks(listOf(track))
                assertEquals(1, summary.importedDeleted)
                assertEquals(0, summary.copiesRemoved)
                assertTrue(summary.failed.isEmpty())
                assertTrue(summary.skipped.isEmpty())
                assertFalse(audio.exists())
                assertFalse(art.exists())
                assertNull(app.library.state.value.byId[track.id])
                assertEquals(listOf(other.id), app.library.state.value.playlists.single { it.id == playlist }.tracks)
                assertEquals(listOf(other.id), app.library.state.value.albums.single { it.id == album }.tracks)
                val records = app.library.sync.records()
                val tombstone = syncValue(records, "track/${track.id}") as JSONObject
                assertTrue(tombstone.optBoolean("deleted"))
                assertEquals(false, syncValue(records, "favorite/${track.id}"))
                val playlistUid =
                    records.single { it.key.startsWith("playlist/") && it.key.endsWith("/order") }
                        .key.split('/')[1]
                assertEquals(
                    listOf(other.id),
                    arrayStrings(syncValue(records, "playlist/$playlistUid/order")),
                )
                assertEquals(
                    false,
                    syncValue(records, "playlist/$playlistUid/member/${track.id}"),
                )
                assertEquals(
                    listOf(other.id),
                    arrayStrings(syncValue(records, "album/$album/order")),
                )
                assertEquals(false, syncValue(records, "album/$album/member/${track.id}"))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", track.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM downloads WHERE track=?", track.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM playback_progress WHERE track=?", track.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM temporary_audio WHERE file_key=?", "fkey-1"))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM crossfade_envelopes WHERE track_id=?", track.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM mix_analyses WHERE track_id=?", track.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM loudness_links WHERE track_id=?", track.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM metadata_changes WHERE track=?", track.id))
                assertNull(app.library.loudnessForTrack(track.id))
                assertNull(loudness.track("ck-1"))

                // Repeating the same deletion is a no-op and never throws.
                val repeated = app.removeLocalTracks(listOf(track))
                assertTrue(repeated.failed.isEmpty())
                assertNull(app.library.state.value.byId[track.id])
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun ghostImportedTracksDeleteWithoutAudioDeletion() {
        val root = tempRoot("delete-ghost")
        try {
            withApp(root) { app, platform ->
                app.library.reload()
                val empty = Track(
                    id = importedId(), chatId = 0, messageId = 0, fileId = 0,
                    title = "Empty Path", artist = "Artist", duration = 10, size = 0,
                    source = "Device", date = 1,
                )
                val missingId = importedId()
                val missingAudio = audioFile(root, missingId)
                val missing = Track(
                    id = missingId, chatId = 0, messageId = 0, fileId = 0,
                    title = "Missing File", artist = "Artist", duration = 10,
                    size = missingAudio.length(), source = "Device", date = 1,
                    path = missingAudio.path,
                )
                app.library.upsert(listOf(empty, missing))
                missingAudio.delete()
                app.library.reload()
                val summary = app.removeLocalTracks(listOf(empty, missing))
                assertEquals(2, summary.importedDeleted)
                assertTrue(summary.failed.isEmpty())
                assertNull(app.library.state.value.byId[empty.id])
                assertNull(app.library.state.value.byId[missing.id])
                val records = app.library.sync.records()
                assertTrue((syncValue(records, "track/${empty.id}") as JSONObject).optBoolean("deleted"))
                assertTrue((syncValue(records, "track/${missingId}") as JSONObject).optBoolean("deleted"))
                // Artwork paths in imports are removed best-effort; missing artwork must not fail.
                assertTrue(platform.importsDir.exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun importedDeletionSucceedsWhenArtworkDeletionFails() {
        val root = tempRoot("delete-art-fail")
        try {
            withApp(root) { app, platform ->
                app.library.reload()
                val id = importedId()
                val audio = audioFile(root, id)
                val artDirectory = File(platform.importsDir, "$id-art").apply { mkdirs() }
                val lockedArt = File(artDirectory, "keep").apply { writeText("x") }
                val track = Track(
                    id = id, chatId = 0, messageId = 0, fileId = 0,
                    title = "Art Fail", artist = "Artist", duration = 10,
                    size = audio.length(), source = "Device", date = 1,
                    art = artDirectory.path, path = audio.path,
                )
                app.library.upsert(listOf(track))
                val summary = app.removeLocalTracks(listOf(track))
                assertEquals(1, summary.importedDeleted)
                assertTrue(summary.failed.isEmpty())
                assertFalse(audio.exists())
                assertNull(app.library.state.value.byId[id])
                assertTrue(lockedArt.exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun lockedImportedAudioKeepsRowAndReportsFailure() {
        val root = tempRoot("delete-locked-audio")
        try {
            withApp(root) { app, platform ->
                app.library.reload()
                val id = importedId()
                val audio = audioFile(root, id)
                val track = Track(
                    id = id, chatId = 0, messageId = 0, fileId = 0,
                    title = "Locked", artist = "Artist", duration = 10,
                    size = audio.length(), source = "Device", date = 1,
                    path = audio.path,
                )
                app.library.upsert(listOf(track))
                audio.delete()
                audio.mkdirs()
                File(audio, "child").writeText("locked")
                app.library.reload()
                val summary = app.removeLocalTracks(listOf(track))
                assertEquals(0, summary.importedDeleted)
                assertEquals(1, summary.failed.size)
                assertEquals(LocalRemovalReason.AUDIO_DELETE_FAILED, summary.failed.single().reason)
                assertEquals(id, summary.failed.single().trackId)
                assertEquals("Locked", summary.failed.single().title)
                assertNotNull(app.library.state.value.byId[id])
                assertTrue(audio.isDirectory)
                val tombstone = app.library.sync.records().firstOrNull { it.key == "track/$id" }
                if (tombstone != null) {
                    assertFalse(
                        (JSONObject(tombstone.value).get("v") as JSONObject)
                            .optBoolean("deleted"),
                    )
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun importedDeletionRefusesPathsOutsideImportsDirectory() {
        val root = tempRoot("delete-outside")
        try {
            withApp(root) { app, platform ->
                app.library.reload()
                val outside = File(root, "outside.mp3").apply { writeBytes(ByteArray(32) { 5 }) }
                val id = importedId()
                val track = Track(
                    id = id, chatId = 0, messageId = 0, fileId = 0,
                    title = "Outside", artist = "Artist", duration = 10,
                    size = outside.length(), source = "Device", date = 1,
                    path = outside.path,
                )
                val target = File(root, "target.mp3").apply { writeBytes(ByteArray(32) { 6 }) }
                val linkId = importedId()
                platform.importsDir.mkdirs()
                val link = File(platform.importsDir, linkId)
                Files.createSymbolicLink(link.toPath(), target.toPath())
                val linked = Track(
                    id = linkId, chatId = 0, messageId = 0, fileId = 0,
                    title = "Linked", artist = "Artist", duration = 10,
                    size = target.length(), source = "Device", date = 1,
                    path = link.path,
                )
                app.library.upsert(listOf(track, linked))
                app.library.reload()
                val summary = app.removeLocalTracks(listOf(track, linked))
                assertEquals(0, summary.importedDeleted)
                assertEquals(2, summary.failed.size)
                assertTrue(summary.failed.all { it.reason == LocalRemovalReason.PATH_OUTSIDE_IMPORTS })
                assertNotNull(app.library.state.value.byId[id])
                assertNotNull(app.library.state.value.byId[linkId])
                assertTrue(outside.exists())
                assertTrue(target.exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun localCopyRemovalWorksOfflineClearsAliasesAndDoesNotTombstone() {
        val root = tempRoot("delete-local-copy")
        try {
            withApp(root) { app, platform ->
                app.library.reload()
                val file = localFile(root, "song.bin")
                val main = Track(
                    id = "1:10", chatId = 1, messageId = 10, fileId = 0,
                    title = "Local Song", artist = "Artist", duration = 120,
                    size = file.length(), source = "Chat", date = 1,
                    path = file.path, fileKey = "key-1",
                )
                val aliasSamePath = Track(
                    id = "1:11", chatId = 1, messageId = 11, fileId = 77,
                    title = "Alias Path", artist = "Artist", duration = 120,
                    size = file.length(), source = "Chat", date = 2,
                    path = file.path, fileKey = "key-1",
                )
                val aliasSameKey = Track(
                    id = "1:12", chatId = 1, messageId = 12, fileId = 0,
                    title = "Alias Key", artist = "Artist", duration = 120,
                    size = file.length(), source = "Chat", date = 3,
                    path = file.path, fileKey = "key-2",
                )
                val other = Track("1:20", 1, 20, 200, "Other", "Artist", 120, 100, "Chat", 4)
                app.library.upsert(listOf(main, aliasSamePath, aliasSameKey, other))
                app.library.reload()
                val playlist = app.library.createPlaylist("Keep", listOf(main.id, other.id))
                val album = app.library.createOrUpdateAlbum("Album", "Artist", listOf(main.id, other.id))
                app.library.like(main)
                app.library.enqueue(listOf(main.id, aliasSamePath.id, aliasSameKey.id))
                app.library.claimTemporary(TemporaryAudio("key-1", "remote-1", file.path))
                app.library.claimTemporary(TemporaryAudio("key-2", "remote-2", file.path))
                app.downloading.value = DownloadState(main.id, queued = 1)
                val stored = app.library.state.value.byId[main.id]!!

                val summary = app.removeLocalTracks(listOf(stored))
                assertEquals(0, summary.importedDeleted)
                assertEquals(1, summary.copiesRemoved)
                assertTrue(summary.failed.isEmpty())
                assertTrue(summary.skipped.isEmpty())
                assertFalse(file.exists())
                val dbFile = File(root, "library.db")
                for (id in listOf(main.id, aliasSamePath.id, aliasSameKey.id)) {
                    assertEquals("", dbString(dbFile, "SELECT path FROM tracks WHERE id=?", id))
                    assertEquals(0L, dbLong(dbFile, "SELECT saved FROM tracks WHERE id=?", id))
                    assertEquals(0L, dbLong(dbFile, "SELECT file FROM tracks WHERE id=?", id))
                }
                assertEquals(listOf(main.id, other.id), app.library.state.value.playlists.single { it.id == playlist }.tracks)
                assertEquals(listOf(main.id, other.id), app.library.state.value.albums.single { it.id == album }.tracks)
                assertTrue(app.library.state.value.byId[main.id]!!.liked)
                val records = app.library.sync.records()
                assertTrue(
                    records.none { record ->
                        record.key == "track/${main.id}" &&
                            (JSONObject(record.value).get("v") as JSONObject)
                                .optBoolean("deleted")
                    }
                )
                assertEquals(true, syncValue(records, "favorite/${main.id}"))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM downloads"))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM temporary_audio"))

                // Late completions must not re-attach a path to the cleared copy.
                file.writeBytes(ByteArray(64) { 7 })
                assertFalse(app.library.file(77, file.path))
                app.handleFileComplete(77, file.path)
                app.library.reload()
                assertTrue(app.library.state.value.byId[main.id]!!.path.isEmpty())
                assertEquals("", dbString(dbFile, "SELECT path FROM tracks WHERE id=?", aliasSamePath.id))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun localCopyWithMissingFileClearsPathWithoutFailure() {
        val root = tempRoot("delete-local-missing")
        try {
            withApp(root) { app, _ ->
                app.library.reload()
                val file = localFile(root, "gone.bin")
                val track = Track(
                    id = "1:30", chatId = 1, messageId = 30, fileId = 0,
                    title = "Gone", artist = "Artist", duration = 120,
                    size = file.length(), source = "Chat", date = 1,
                    path = file.path, fileKey = "gone-key",
                )
                app.library.upsert(listOf(track))
                file.delete()
                app.library.reload()
                val stored = app.library.state.value.byId[track.id]!!
                val summary = app.removeLocalTracks(listOf(stored))
                assertEquals(1, summary.copiesRemoved)
                assertTrue(summary.failed.isEmpty())
                val dbFile = File(root, "library.db")
                assertEquals("", dbString(dbFile, "SELECT path FROM tracks WHERE id=?", track.id))
                assertTrue(app.library.sync.records().none { it.key == "track/${track.id}" })
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun protectedLocalCopyIsRefusedUntilLeaseReleases() {
        val root = tempRoot("delete-protected")
        try {
            withApp(root) { app, _ ->
                app.library.reload()
                val file = localFile(root, "protected.bin")
                val track = Track(
                    id = "1:40", chatId = 1, messageId = 40, fileId = 0,
                    title = "Protected", artist = "Artist", duration = 120,
                    size = file.length(), source = "Chat", date = 1,
                    path = file.path, fileKey = "protect-key",
                )
                app.library.upsert(listOf(track))
                app.library.reload()
                val stored = app.library.state.value.byId[track.id]!!
                val lease = app.listeningCache.acquire(stored)
                val refused = app.removeLocalTracks(listOf(stored))
                assertEquals(0, refused.copiesRemoved)
                assertEquals(1, refused.failed.size)
                assertEquals(LocalRemovalReason.FILE_IN_USE, refused.failed.single().reason)
                assertTrue(file.exists())
                assertEquals(file.path, app.library.state.value.byId[track.id]!!.path)
                lease.release()
                val summary = app.removeLocalTracks(listOf(stored))
                assertEquals(1, summary.copiesRemoved)
                assertTrue(summary.failed.isEmpty())
                assertFalse(file.exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun plannerClassifiesDeduplicatesAndSkipsWithoutDisk() {
        fun track(
            id: String,
            chat: Long = 1,
            profile: Long = 0,
            path: String = "",
            key: String = "",
            title: String = id,
        ) = Track(
            id = id, chatId = chat, messageId = 1, fileId = 0,
            title = title, artist = "Artist", duration = 10, size = 10,
            source = "Source", date = 1, path = path,
            fileKey = key, profileUserId = profile,
        )
        val existing = setOf("/imports/a", "/cache/x", "/cache/y")
        val tracks = listOf(
            track("local:a", chat = 0, path = "/imports/a", title = "A"),
            track("local:ghost", chat = 0, path = "", title = "Ghost"),
            track("local:missing", chat = 0, path = "/imports/missing", title = "Missing"),
            track("1:1", path = "/cache/x", key = "k1", title = "One"),
            track("1:2", path = "/cache/x", key = "k2", title = "Two"),
            track("1:3", path = "/cache/y", key = "k1", title = "Three"),
            track("1:4", path = "", key = "", title = "Stream"),
            track("", path = "/cache/x", title = "Invalid"),
            track("1:1", path = "/cache/x", key = "k1", title = "Duplicate"),
        )
        val plan = TrackDeletion.plan(tracks) { it in existing }
        assertEquals(3, plan.imported.size)
        assertEquals(2, plan.imported.count { it.ghost })
        assertEquals(1, plan.imported.count { !it.ghost })
        assertEquals(1, plan.copies.size)
        assertEquals(listOf("1:1", "1:2", "1:3"), plan.copies.single().trackIds)
        assertEquals(setOf("/cache/x", "/cache/y"), plan.copies.single().paths.toSet())
        assertEquals(setOf("k1", "k2"), plan.copies.single().fileKeys.toSet())
        val reasons = plan.skipped.map { it.reason }.toSet()
        assertTrue(LocalRemovalReason.STREAM_ONLY in reasons)
        assertTrue(LocalRemovalReason.INVALID_TRACK in reasons)
        assertTrue(LocalRemovalReason.DUPLICATE in reasons)
        // Profile tracks with a local path are copies too.
        val profileTrack = Track(
            id = "profile:1:abc", chatId = 0, messageId = 0, fileId = 0,
            title = "Profile", artist = "Artist", duration = 10, size = 10,
            source = "Profile", date = 1, path = "/imports/a",
            profileUserId = 1,
        )
        val profilePlan = TrackDeletion.plan(listOf(profileTrack)) { it in existing }
        assertEquals(TrackDeletionKind.LOCAL_COPY, TrackDeletion.classify(profileTrack) { it in existing }.kind)
        assertEquals(1, profilePlan.copies.size)
        assertTrue(TrackDeletion.isConfinedToImports("/imports/a", File("/imports")))
        assertFalse(TrackDeletion.isConfinedToImports("/imports/../outside", File("/imports")))
    }

    @Test
    fun mixedBatchIsolatesFailuresAndReportsStructuredSummary() {
        val root = tempRoot("delete-mixed")
        try {
            withApp(root) { app, platform ->
                app.library.reload()
                app.library.source(ChatChoice(1, "Chat"), true)
                val goodAudio = audioFile(root, "good-${UUID.randomUUID()}")
                val goodId = importedId()
                val good = Track(
                    id = goodId, chatId = 0, messageId = 0, fileId = 0,
                    title = "Good Import", artist = "Artist", duration = 10,
                    size = goodAudio.length(), source = "Device", date = 1,
                    path = goodAudio.path,
                )
                val lockedAudio = audioFile(root, "locked-${UUID.randomUUID()}")
                val lockedId = importedId()
                val locked = Track(
                    id = lockedId, chatId = 0, messageId = 0, fileId = 0,
                    title = "Locked Import", artist = "Artist", duration = 10,
                    size = lockedAudio.length(), source = "Device", date = 2,
                    path = lockedAudio.path,
                )
                val ghostId = importedId()
                val ghost = Track(
                    id = ghostId, chatId = 0, messageId = 0, fileId = 0,
                    title = "Ghost Import", artist = "Artist", duration = 10,
                    size = 0, source = "Device", date = 3,
                )
                val copyFile = localFile(root, "copy.bin")
                val copy = Track(
                    id = "1:50", chatId = 1, messageId = 50, fileId = 0,
                    title = "Local Copy", artist = "Artist", duration = 10,
                    size = copyFile.length(), source = "Chat", date = 4,
                    path = copyFile.path, fileKey = "copy-key",
                )
                val stream = Track(
                    id = "1:51", chatId = 1, messageId = 51, fileId = 0,
                    title = "Stream Only", artist = "Artist", duration = 10,
                    size = 10, source = "Chat", date = 5,
                )
                app.library.upsert(listOf(good, locked, ghost, copy, stream))
                lockedAudio.delete()
                lockedAudio.mkdirs()
                File(lockedAudio, "child").writeText("locked")
                app.library.reload()
                val summary =
                    app.removeLocalTracks(listOf(good, locked, ghost, copy, stream, copy))
                assertEquals(2, summary.importedDeleted)
                assertEquals(1, summary.copiesRemoved)
                assertEquals(1, summary.failed.size)
                assertEquals(LocalRemovalReason.AUDIO_DELETE_FAILED, summary.failed.single().reason)
                assertEquals(lockedId, summary.failed.single().trackId)
                assertTrue(summary.skipped.any { it.reason == LocalRemovalReason.STREAM_ONLY && it.trackId == stream.id })
                assertTrue(summary.skipped.any { it.reason == LocalRemovalReason.DUPLICATE && it.trackId == copy.id })
                assertFalse(goodAudio.exists())
                assertFalse(copyFile.exists())
                assertTrue(lockedAudio.exists())
                assertNull(app.library.state.value.byId[goodId])
                assertNull(app.library.state.value.byId[ghostId])
                assertNotNull(app.library.state.value.byId[lockedId])
                assertNotNull(app.library.state.value.byId[copy.id])
                assertTrue(app.library.state.value.byId[copy.id]!!.path.isEmpty())
                assertNotNull(app.library.state.value.byId[stream.id])
                assertTrue(platform.importsDir.exists())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun importedBatchChunksLargeSelections() {
        val root = tempRoot("delete-chunked")
        try {
            withApp(root) { app, _ ->
                app.library.reload()
                val tracks = (0 until 420).map { index ->
                    Track(
                        id = importedId(), chatId = 0, messageId = 0, fileId = 0,
                        title = "Chunk $index", artist = "Artist", duration = 10,
                        size = 0, source = "Device", date = index.toLong(),
                    )
                }
                app.library.upsert(tracks)
                app.library.reload()
                val summary = app.removeLocalTracks(tracks)
                assertEquals(420, summary.importedDeleted)
                assertTrue(summary.failed.isEmpty())
                assertTrue(app.library.state.value.tracks.none { it.imported })
                assertEquals(
                    0L,
                    dbLong(File(root, "library.db"), "SELECT COUNT(*) FROM tracks WHERE chat=0 AND profile_user=0"),
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun importedDeletionConvergesThroughSyncAndTombstonesArePermanent() = runBlocking {
        val rootA = tempRoot("delete-sync-a")
        val rootB = tempRoot("delete-sync-b")
        val a = library(rootA)
        val b = library(rootB)
        try {
            a.reload()
            b.reload()
            a.sync.bind(1L)
            b.sync.bind(1L)
            val audio = audioFile(rootA, importedId())
            val id = "local:${UUID.randomUUID()}"
            val track = Track(
                id = id, chatId = 0, messageId = 0, fileId = 0,
                title = "Synced Import", artist = "Artist", duration = 10,
                size = audio.length(), source = "Device", date = 1,
                path = audio.path,
            )
            val other = Track(
                id = importedId(), chatId = 0, messageId = 0, fileId = 0,
                title = "Keep", artist = "Artist", duration = 10, size = 0,
                source = "Device", date = 2,
            )
            a.upsert(listOf(track, other))
            a.reload()
            a.createPlaylist("List", listOf(track.id, other.id))
            a.createOrUpdateAlbum("Album", "Artist", listOf(track.id, other.id))
            b.sync.merge(a.sync.records())
            b.reload()
            assertNotNull(b.state.value.byId[id])
            assertEquals(listOf(track.id, other.id), b.state.value.playlists.single().tracks)

            val summary = a.removeImportedBatch(listOf(track))
            assertEquals(1, summary.importedDeleted)
            b.sync.merge(a.sync.records())
            b.reload()
            assertNull(b.state.value.byId[id])
            assertEquals(listOf(other.id), b.state.value.playlists.single().tracks)
            assertEquals(listOf(other.id), b.state.value.albums.single().tracks)

            // Stale records from B cannot resurrect a permanently tombstoned identity.
            a.sync.merge(b.sync.records())
            a.reload()
            assertNull(a.state.value.byId[id])
        } finally {
            a.close()
            b.close()
            rootA.deleteRecursively()
            rootB.deleteRecursively()
        }
    }

    @Test
    fun batchQueueRemovalHandlesCurrentNextLastAndEmpty() = withQueueApp { app, _, _ ->
        val tracks = (0 until 4).map { index ->
            Track(
                id = "1:${100 + index}", chatId = 1, messageId = (100 + index).toLong(),
                fileId = 0, title = "T$index", artist = "Artist", duration = 120,
                size = 10, source = "Chat", date = index.toLong(), path = "/tmp/t$index",
            )
        }
        app.library.state.value = LibraryState(tracks = tracks)
        val player = QueueTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            delay(150)
            queue.start(
                tracks,
                1,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            assertEquals(tracks[1].id, queue.snapshot().let { it.ids.getOrNull(it.current) })
            val cancelsBefore = player.cancelCrossfadeCalls
            queue.removeTracks(listOf(tracks[1].id, tracks[2].id), suppressMoodContinuation = true)
            assertEquals(listOf(tracks[0].id, tracks[3].id), queue.snapshot().ids)
            assertEquals(tracks[3].id, queue.snapshot().let { it.ids.getOrNull(it.current) })
            assertEquals(tracks[3].id, player.currentMediaItem?.mediaId)
            assertTrue(player.cancelCrossfadeCalls > cancelsBefore)

            queue.removeTracks(listOf(tracks[3].id), suppressMoodContinuation = true)
            assertEquals(listOf(tracks[0].id), queue.snapshot().ids)
            assertEquals(tracks[0].id, queue.snapshot().let { it.ids.getOrNull(it.current) })
            assertEquals(tracks[0].id, player.currentMediaItem?.mediaId)

            queue.removeTracks(listOf(tracks[0].id), suppressMoodContinuation = true)
            assertTrue(queue.snapshot().ids.isEmpty())
            assertEquals(0, player.mediaItemCount)
            assertEquals(Player.STATE_IDLE, player.playbackState)
        } finally {
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun batchQueueRemovalPreservesCurrentAndRebuildsPreviousNext() = withQueueApp { app, _, _ ->
        val tracks = (0 until 3).map { index ->
            Track(
                id = "1:${200 + index}", chatId = 1, messageId = (200 + index).toLong(),
                fileId = 0, title = "T$index", artist = "Artist", duration = 120,
                size = 10, source = "Chat", date = index.toLong(), path = "/tmp/u$index",
            )
        }
        app.library.state.value = LibraryState(tracks = tracks)
        val player = QueueTestPlayer()
        val queue = PlaybackQueue(app, player)
        try {
            delay(150)
            queue.start(
                tracks,
                1,
                PlaybackOrder.ORDERED,
                Player.REPEAT_MODE_OFF,
                persistMode = false,
            )
            queue.removeTracks(listOf(tracks[0].id), suppressMoodContinuation = true)
            assertEquals(listOf(tracks[1].id, tracks[2].id), queue.snapshot().ids)
            assertEquals(tracks[1].id, queue.snapshot().let { it.ids.getOrNull(it.current) })
            assertEquals(tracks[1].id, player.currentMediaItem?.mediaId)
            assertEquals(listOf(tracks[1].id, tracks[2].id), player.items.map { it.mediaId })
        } finally {
            runBlocking { queue.close().join() }
        }
    }

    @Test
    fun deletionRemovesCurrentAndNextQueueTracksBeforeFileDeletion() {
        val root = tempRoot("delete-queue-current")
        try {
            withApp(root) { app, _ ->
                app.library.reload()
                val files = (0 until 3).map { localFile(root, "q$it.bin") }
                val tracks = files.mapIndexed { index, file ->
                    Track(
                        id = "1:${300 + index}", chatId = 1, messageId = (300 + index).toLong(),
                        fileId = 0, title = "Q$index", artist = "Artist", duration = 120,
                        size = file.length(), source = "Chat", date = index.toLong(),
                        path = file.path, fileKey = "qkey-$index",
                    )
                }
                app.library.upsert(tracks)
                app.library.reload()
                val stored = tracks.map { app.library.state.value.byId[it.id]!! }
                val player = QueueTestPlayer()
                val queue = PlaybackQueue(app, player)
                try {
                    delay(150)
                    queue.start(
                        stored,
                        1,
                        PlaybackOrder.ORDERED,
                        Player.REPEAT_MODE_OFF,
                        persistMode = false,
                    )
                    assertEquals(stored[1].id, queue.snapshot().let { it.ids.getOrNull(it.current) })
                    val summary = app.removeLocalTracks(listOf(stored[1], stored[2]))
                    assertEquals(2, summary.copiesRemoved)
                    assertTrue(summary.failed.isEmpty())
                    assertFalse(files[1].exists())
                    assertFalse(files[2].exists())
                    assertTrue(files[0].exists())
                    assertEquals(listOf(stored[0].id), queue.snapshot().ids)
                    assertEquals(stored[0].id, queue.snapshot().let { it.ids.getOrNull(it.current) })
                } finally {
                    runBlocking { queue.close().join() }
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun withQueueApp(
        block: suspend (SpotygramApp, DeletionPlatform, File) -> Unit,
    ) = runBlocking {
        val root = tempRoot("delete-queue")
        val platform = DeletionPlatform(root)
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.start()
        app.awaitLibrary()
        try {
            block(app, platform, root)
        } finally {
            app.scope.cancel()
            app.library.close()
            root.deleteRecursively()
        }
    }
}

private class QueueTestPlayer : Player {
    val items = mutableListOf<MediaItem>()
    private val listeners = CopyOnWriteArrayList<Player.Listener>()
    private var index = 0
    private var playing = false
    private var ready = false
    private var whenReady = false
    private var state = Player.STATE_IDLE
    private var position = 0L
    var cancelCrossfadeCalls = 0
    override val isPlaying: Boolean get() = playing && ready
    override val playWhenReady: Boolean get() = whenReady && ready
    override val currentMediaItem: MediaItem? get() = items.getOrNull(index)
    override val currentMediaItemIndex: Int get() = index
    override val mediaItemCount: Int get() = items.size
    override val currentPosition: Long get() = position
    override val duration: Long get() = 120_000L
    override val playbackState: Int get() = state
    override val playbackParameters = PlaybackParameters()
    override var repeatMode = Player.REPEAT_MODE_OFF
    override var volume = 1f

    override fun prepare() {
        ready = true
        if (state == Player.STATE_IDLE) state = Player.STATE_READY
    }

    override fun play() {
        ready = true
        playing = true
        whenReady = true
        state = Player.STATE_READY
    }

    override fun pause() {
        playing = false
        whenReady = false
    }

    override fun stop() {
        playing = false
        whenReady = false
        state = Player.STATE_IDLE
    }

    override fun seekTo(position: Long) {
        this.position = position
    }

    override fun seekToDefaultPosition() {
        position = 0
    }

    override fun seekToPreviousMediaItem() = Unit
    override fun seekToNextMediaItem() = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun isCommandAvailable(command: Int) = false

    override fun setMediaItems(items: List<MediaItem>, index: Int, position: Long) {
        this.items.clear()
        this.items.addAll(items)
        this.index = index.coerceIn(0, (this.items.size - 1).coerceAtLeast(0))
        this.position = position
    }

    override fun clearMediaItems() {
        items.clear()
        index = 0
    }

    override fun removeMediaItems(from: Int, to: Int) {
        if (from !in 0..items.size || to < from || to > items.size) return
        items.subList(from, to).clear()
        index = if (items.isEmpty()) 0 else index.coerceIn(0, items.lastIndex)
    }

    override fun addMediaItem(index: Int, item: MediaItem) {
        items.add(index.coerceIn(0, items.size), item)
    }

    override fun cancelCrossfade() {
        cancelCrossfadeCalls++
    }

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
    }

    override fun release() = Unit
}

private class DeletionPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "deletion-test"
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
    private val preferences = mutableMapOf<String, DeletionPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { DeletionPreferences() }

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
            val old = db.rawQuery("PRAGMA user_version", null).use {
                it.moveToFirst()
                it.getInt(0)
            }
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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in deletion tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class DeletionPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply {
            if (value == null) values.remove(key) else values[key] = value
        }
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
    val platform = DeletionPlatform(root)
    AppText.initialize(platform)
    return Library(platform)
}
