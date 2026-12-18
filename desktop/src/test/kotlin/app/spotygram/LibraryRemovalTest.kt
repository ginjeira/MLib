package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRemovalTest {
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
        ownUserId: Long = 123L,
        block: suspend (SpotygramApp, RemovalPlatform) -> Unit,
    ) = runBlocking {
        val platform = RemovalPlatform(root, ownUserId)
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.start()
        app.awaitLibrary()
        try {
            app.telegram.start()
            withTimeout(5_000) { app.telegram.auth.first { it.type != "starting" } }
            app.telegram.auth.value = AuthState("authorizationStateReady")
            block(app, platform)
        } finally {
            app.scope.cancel()
            app.library.close()
        }
    }

    private suspend fun ensureSource(app: SpotygramApp, chatId: Long) {
        if (app.library.state.value.sources.none { it.id == chatId }) {
            app.library.source(ChatChoice(chatId, "Source $chatId"), true)
        }
    }

    private fun streamTrack(
        chatId: Long,
        messageId: Long,
        title: String = "Track $chatId:$messageId",
        available: Boolean = true,
        originChatId: Long = 0L,
        originMessageId: Long = 0L,
    ) = Track(
        id = "$chatId:$messageId",
        chatId = chatId,
        messageId = messageId,
        fileId = 0,
        title = title,
        artist = "Artist",
        duration = 120,
        size = 1_000,
        source = "Source $chatId",
        date = messageId,
        available = available,
        originChatId = originChatId,
        originMessageId = originMessageId,
    )

    private fun profileTrack(
        user: Long,
        key: String,
        title: String = "Profile Song",
        path: String = "",
    ) = Track(
        id = profileTrackId(user, key),
        chatId = 0,
        messageId = 0,
        fileId = 0,
        title = title,
        artist = "Artist",
        duration = 120,
        size = 1_000,
        source = "Profile $user",
        date = 1,
        path = path,
        available = false,
        fileKey = key,
        remoteId = "remote-$key",
        profileUserId = user,
        profilePosition = 0,
    )

    private fun syncValue(records: List<LibrarySync.Record>, key: String): Any? =
        JSONObject(records.single { it.key == key }.value).get("v")

    private fun syncObject(records: List<LibrarySync.Record>, key: String): JSONObject? =
        records.firstOrNull { it.key == key }?.let {
            JSONObject(it.value).optJSONObject("v")
        }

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

    private fun deleteRequests(platform: RemovalPlatform): List<JSONObject> =
        platform.td.requests.filter { it.kind() == "deleteMessages" }

    private fun deletedMessages(platform: RemovalPlatform): Pair<Map<Long, List<Long>>, List<JSONObject>> {
        val requests = deleteRequests(platform)
        val map = linkedMapOf<Long, MutableList<Long>>()
        for (request in requests) {
            val chat = request.getLong("chat_id")
            val ids = request.getJSONArray("message_ids")
            for (i in 0 until ids.length()) map.getOrPut(chat) { mutableListOf() } += ids.getLong(i)
        }
        return map.mapValues { it.value.toList() } to requests
    }

    @Test
    fun plannerClassifiesEveryKindAndBuildsProtectedTargets() {
        fun track(
            id: String,
            chat: Long = 1,
            msg: Long = 1,
            profile: Long = 0,
            path: String = "",
            key: String = "",
            originChat: Long = 0,
            originMsg: Long = 0,
            available: Boolean = true,
        ) = Track(
            id = id, chatId = chat, messageId = msg, fileId = 0,
            title = id, artist = "Artist", duration = 10, size = 10,
            source = "Source", date = 1, path = path, fileKey = key,
            profileUserId = profile, available = available,
            originChatId = originChat, originMessageId = originMsg,
        )
        val existing = setOf("/imports/a", "/cache/x")
        val profileId = profileTrackId(7L, "profile-key")
        val tracks = listOf(
            track("local:a", chat = 0, msg = 0, path = "/imports/a"),
            track("local:ghost", chat = 0, msg = 0, path = "/imports/missing"),
            track("local:empty", chat = 0, msg = 0),
            track("1:1", path = "/cache/x", key = "copy-key"),
            track("2:2", chat = 2, msg = 2),
            track("2:3", chat = 2, msg = 3, available = false),
            track(profileId, chat = 0, msg = 0, profile = 7, key = "profile-key"),
            track("", chat = 1),
            track("2:2", chat = 2, msg = 2),
            track("1:4", chat = 1, msg = 4, path = "/bad\u0000path"),
        )
        val plan = LibraryRemoval.plan(
            tracks,
            exists = { it in existing },
            botChatId = 99L,
            storageChatIds = setOf(900L),
        )
        assertEquals(
            listOf(
                LibraryRemovalKind.IMPORTED,
                LibraryRemovalKind.GHOST_IMPORTED,
                LibraryRemovalKind.GHOST_IMPORTED,
                LibraryRemovalKind.LOCAL_COPY,
                LibraryRemovalKind.STREAM_ONLY,
                LibraryRemovalKind.STREAM_ONLY,
                LibraryRemovalKind.PROFILE,
            ),
            plan.items.map { it.kind },
        )
        assertEquals(3, plan.imported.size)
        assertEquals(2, plan.imported.count { it.kind == LibraryRemovalKind.GHOST_IMPORTED })
        assertEquals(1, plan.copies.size)
        assertEquals(2, plan.streamOnly.size)
        assertEquals(1, plan.profiles.size)
        val reasons = plan.skipped.map { it.reason }.toSet()
        assertTrue(LocalRemovalReason.INVALID_TRACK in reasons)
        assertTrue(LocalRemovalReason.INVALID_PATH in reasons)
        assertTrue(LocalRemovalReason.DUPLICATE in reasons)
        assertFalse(plan.skipped.any { it.reason == LocalRemovalReason.STREAM_ONLY })
        assertTrue(plan.imported.all { it.targets.isEmpty() })
        assertTrue(plan.profiles.all { it.targets.isEmpty() })
        assertEquals(
            listOf(TelegramRemovalTarget(1L, 1L)),
            plan.items.single { it.track.id == "1:1" }.targets,
        )
        assertTrue(plan.targets[2L] == listOf(2L, 3L))

        // Provenance first, dedupe identical targets.
        val mcat =
            track(
                "500:10",
                chat = 500,
                msg = 10,
                originChat = -1_000_000_000_500L,
                originMsg = 42,
            )
        assertEquals(
            listOf(
                TelegramRemovalTarget(-1_000_000_000_500L, 42L),
                TelegramRemovalTarget(500L, 10L),
            ),
            LibraryRemoval.telegramTargets(mcat, botChatId = 99L),
        )
        val same =
            track(
                "500:42",
                chat = 500,
                msg = 42,
                originChat = 500,
                originMsg = 42,
            )
        assertEquals(
            listOf(TelegramRemovalTarget(500L, 42L)),
            LibraryRemoval.telegramTargets(same, botChatId = 99L),
        )
        val missingOrigin = track("500:11", chat = 500, msg = 11)
        assertEquals(
            listOf(TelegramRemovalTarget(500L, 11L)),
            LibraryRemoval.telegramTargets(missingOrigin, botChatId = 99L),
        )
        // Bot and CloudSync storage chats are never targeted, even as origin or destination.
        assertEquals(
            listOf(TelegramRemovalTarget(500L, 2L)),
            LibraryRemoval.telegramTargets(
                track("99:1", chat = 99, msg = 1, originChat = 500, originMsg = 2),
                botChatId = 99L,
            ),
        )
        assertEquals(
            listOf(TelegramRemovalTarget(500L, 1L)),
            LibraryRemoval.telegramTargets(
                track("500:1", chat = 500, msg = 1, originChat = 99, originMsg = 2),
                botChatId = 99L,
            ),
        )
        assertEquals(
            listOf(TelegramRemovalTarget(500L, 1L)),
            LibraryRemoval.telegramTargets(
                track("500:1", chat = 500, msg = 1, originChat = 900, originMsg = 2),
                botChatId = 99L,
                storageChatIds = setOf(900L),
            ),
        )
        assertTrue(
            LibraryRemoval.telegramTargets(
                track("99:1", chat = 99, msg = 1, originChat = 900, originMsg = 2),
                botChatId = 99L,
                storageChatIds = setOf(900L),
            ).isEmpty()
        )
        val global = LibraryRemoval.plan(
            listOf(
                track("500:10", chat = 500, msg = 10, originChat = 600, originMsg = 42),
                track("500:11", chat = 500, msg = 11, originChat = 600, originMsg = 42),
            ),
            botChatId = 99L,
        )
        assertEquals(listOf(42L), global.targets[600L])
        assertEquals(listOf(10L, 11L), global.targets[500L])
    }

    @Test
    fun streamOnlyRemovalCleansMembershipsSyncCachesAndNeighbors() {
        val root = tempRoot("lib-remove-stream")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                ensureSource(app, 500)
                val before = streamTrack(500, 5, "Before")
                val target =
                    streamTrack(500, 10, "Target").copy(
                        fileKey = "fk-target",
                        originChatId = -1_000_000_000_500L,
                        originMessageId = 77L,
                    )
                val after = streamTrack(500, 15, "After")
                val other = streamTrack(500, 20, "Other")
                app.library.upsert(listOf(before, target, after, other))
                app.library.reload()
                val stored = app.library.state.value.byId.getValue(target.id)
                val playlist =
                    app.library.createPlaylist("List", listOf(before.id, target.id, after.id))
                val album =
                    app.library.createOrUpdateAlbum(
                        "Album",
                        "Artist",
                        listOf(before.id, target.id, after.id),
                    )
                app.library.like(target)
                app.library.enqueue(listOf(target.id))
                app.library.savePlaybackProgress(
                    mapOf(target.id to PlaybackProgress(1000, 120_000, "fk-target", target.size)),
                )
                app.library.claimTemporary(TemporaryAudio("fk-target", "remote-1", "/tmp/temp-10"))
                val loudness = app.library.loudnessStore()
                loudness.upsertTrack(
                    LoudnessTrackRecord(
                        contentKey = "ck-target",
                        fileKey = "fk-target",
                        status = LoudnessStatus.READY,
                    )
                )
                loudness.linkTrack(target.id, "ck-target")
                val dbFile = File(root, "library.db")
                dbExec(dbFile, "INSERT OR REPLACE INTO crossfade_envelopes(track_id) VALUES(?)", target.id)
                dbExec(dbFile, "INSERT OR REPLACE INTO mix_analyses(track_id) VALUES(?)", target.id)
                dbExec(
                    dbFile,
                    "INSERT INTO metadata_changes(job_id,track,field) VALUES(?,?,?)",
                    1L,
                    target.id,
                    "year",
                )

                val summary = app.removeLibraryTracks(listOf(stored), deleteFromTelegram = true)
                assertEquals(1, summary.libraryRemoved)
                assertEquals(1, summary.streamOnlyRemoved)
                assertEquals(0, summary.importedDeleted)
                assertEquals(0, summary.copiesRemoved)
                assertEquals(0, summary.profileAudioRemoved)
                assertEquals(2, summary.telegramMessagesDeleted)
                assertTrue(summary.failed.isEmpty())
                assertTrue(summary.skipped.isEmpty())
                assertEquals(listOf(target.id), summary.removedTrackIds)
                assertEquals(listOf(target.id), summary.successIds)
                val (targets, requests) = deletedMessages(platform)
                assertEquals(listOf(10L), targets[500L])
                assertEquals(listOf(77L), targets[-1_000_000_000_500L])
                assertTrue(requests.all { it.optBoolean("revoke") })
                assertEquals(2, requests.size)

                assertNull(app.library.state.value.byId[target.id])
                assertNotNull(app.library.state.value.byId[other.id])
                assertEquals(
                    listOf(before.id, after.id),
                    app.library.state.value.playlists.single { it.id == playlist }.tracks,
                )
                assertEquals(
                    listOf(before.id, after.id),
                    app.library.state.value.albums.single { it.id == album }.tracks,
                )
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", target.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM downloads WHERE track=?", target.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM playback_progress WHERE track=?", target.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM temporary_audio WHERE file_key=?", "fk-target"))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM crossfade_envelopes WHERE track_id=?", target.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM mix_analyses WHERE track_id=?", target.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM metadata_changes WHERE track=?", target.id))
                assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM loudness_links WHERE track_id=?", target.id))
                assertNull(loudness.track("ck-target"))
                val records = app.library.sync.records()
                val tombstone = syncValue(records, "track/${target.id}") as JSONObject
                assertTrue(tombstone.optBoolean("deleted"))
                assertEquals(false, syncValue(records, "favorite/${target.id}"))
                val playlistUid =
                    records.single { it.key.startsWith("playlist/") && it.key.endsWith("/order") }
                        .key.split('/')[1]
                assertEquals(
                    listOf(before.id, after.id),
                    arrayStrings(syncValue(records, "playlist/$playlistUid/order")),
                )
                assertEquals(
                    false,
                    syncValue(records, "playlist/$playlistUid/member/${target.id}"),
                )
                assertEquals(
                    listOf(before.id, after.id),
                    arrayStrings(syncValue(records, "album/$album/order")),
                )
                assertEquals(false, syncValue(records, "album/$album/member/${target.id}"))

                // Local-only removal skips Telegram entirely but still tombstones the row.
                val offlineTarget = streamTrack(500, 11, "Offline")
                app.library.upsert(listOf(offlineTarget))
                app.library.reload()
                platform.td.requests.clear()
                val localOnly =
                    app.removeLibraryTracks(
                        listOf(app.library.state.value.byId.getValue(offlineTarget.id)),
                        deleteFromTelegram = false,
                    )
                assertEquals(1, localOnly.libraryRemoved)
                assertEquals(1, localOnly.streamOnlyRemoved)
                assertEquals(0, localOnly.telegramMessagesDeleted)
                assertTrue(localOnly.failed.isEmpty())
                assertTrue(platform.td.requests.isEmpty())
                assertNull(app.library.state.value.byId[offlineTarget.id])
                val offlineTombstone =
                    syncValue(app.library.sync.records(), "track/${offlineTarget.id}") as JSONObject
                assertTrue(offlineTombstone.optBoolean("deleted"))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mcatOriginsDeleteSourceAndDestinationButNeverProtectedChats() {
        val root = tempRoot("lib-remove-mcat")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                ensureSource(app, 500)
                ensureSource(app, 99)
                platform.preferences("settings").edit().putLong(MUSIC_BOT_CHAT_ID_KEY, 99L).apply()
                app.telegram.storageChats.add(900L)
                app.telegram.chats[901L] = ChatChoice(901L, "mlib-storage-room")
                val originChat = -1_000_000_000_500L
                val tracks = listOf(
                    streamTrack(500, 11, originChatId = originChat, originMessageId = 42),
                    streamTrack(500, 42, originChatId = 500, originMessageId = 42),
                    streamTrack(500, 12),
                    streamTrack(99, 5, originChatId = 500, originMessageId = 50),
                    streamTrack(500, 60, originChatId = 99, originMessageId = 6),
                    streamTrack(500, 70, originChatId = 900, originMessageId = 7),
                    streamTrack(901, 8),
                )
                app.library.upsert(tracks)
                app.library.reload()

                val summary = app.removeLibraryTracks(tracks, deleteFromTelegram = true)
                assertEquals(7, summary.libraryRemoved)
                assertEquals(7, summary.streamOnlyRemoved)
                assertTrue(summary.failed.isEmpty())
                val (targets, requests) = deletedMessages(platform)
                assertEquals(listOf(42L), targets[originChat])
                assertEquals(setOf(11L, 42L, 12L, 50L, 60L, 70L), targets[500L]!!.toSet())
                assertEquals(1, targets[500L]!!.count { it == 42L })
                assertTrue(99L !in targets)
                assertTrue(900L !in targets)
                assertTrue(901L !in targets)
                assertTrue(requests.none { it.getLong("chat_id") in setOf(99L, 900L, 901L) })
                assertEquals(7, summary.telegramMessagesDeleted)
                val dbFile = File(root, "library.db")
                for (track in tracks) {
                    assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", track.id))
                    assertTrue(
                        syncObject(app.library.sync.records(), "track/${track.id}")
                            ?.optBoolean("deleted") == true,
                    )
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun telegramOutcomeFailuresKeepRowsAndRetryIsIdempotent() {
        val root = tempRoot("lib-remove-outcomes")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                val preflightDenied = mutableSetOf(501L to 1L)
                val preflightErrors = mutableMapOf<Pair<Long, Long>, Pair<Int, String>>()
                val deleteErrors = mutableMapOf<Pair<Long, Long>, Pair<Int, String>>()
                deleteErrors[502L to 0L] = 429 to "FLOOD_WAIT_5"
                deleteErrors[503L to 0L] = 408 to "Request timed out"
                deleteErrors[504L to 0L] = 400 to "MESSAGE_ID_INVALID"
                platform.td.handler = handler@{ query, client ->
                    when (query.kind()) {
                        "getMessageProperties" -> {
                            val chat = query.getLong("chat_id")
                            val id = query.getLong("message_id")
                            val error = preflightErrors[chat to id]
                            when {
                                error != null ->
                                    client.respondError(query, error.first, error.second)
                                chat to id in preflightDenied ->
                                    client.respond(
                                        query,
                                        json("messageProperties", "can_be_deleted" to false),
                                    )
                                else ->
                                    client.respond(
                                        query,
                                        json("messageProperties", "can_be_deleted" to true),
                                    )
                            }
                        }
                        "deleteMessages" -> {
                            val chat = query.getLong("chat_id")
                            val ids = query.getJSONArray("message_ids")
                            val list = (0 until ids.length()).map { ids.getLong(it) }
                            val match =
                                deleteErrors.entries.firstOrNull { (key, _) ->
                                    key.first == chat && (key.second == 0L || key.second in list)
                                }
                            if (match != null) {
                                client.respondError(query, match.value.first, match.value.second)
                            } else {
                                client.respondOk(query)
                            }
                        }
                        else -> respondRemovalDefault(query, client, 123L)
                    }
                }
                val denied = streamTrack(501, 1, "Denied")
                val flooded = streamTrack(502, 1, "Flooded")
                val offline = streamTrack(503, 1, "Offline")
                val gone = streamTrack(504, 1, "Gone")
                val deleted = streamTrack(505, 1, "Deleted")
                val tracks = listOf(denied, flooded, offline, gone, deleted)
                app.library.upsert(tracks)
                app.library.reload()

                val first = app.removeLibraryTracks(tracks, deleteFromTelegram = true)
                assertEquals(2, first.libraryRemoved)
                assertEquals(2, first.streamOnlyRemoved)
                assertEquals(1, first.telegramMessagesDeleted)
                assertEquals(
                    mapOf(
                        denied.id to LocalRemovalReason.TELEGRAM_PERMISSION,
                        flooded.id to LocalRemovalReason.TELEGRAM_FLOOD,
                        offline.id to LocalRemovalReason.TELEGRAM_OFFLINE,
                    ),
                    first.failed.associate { it.trackId to it.reason },
                )
                assertEquals(setOf(denied.id, flooded.id, offline.id), first.failedIds.toSet())
                assertEquals(setOf(gone.id, deleted.id), first.successIds.toSet())
                val dbFile = File(root, "library.db")
                for (track in listOf(denied, flooded, offline)) {
                    assertEquals(1L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", track.id))
                    assertFalse(
                        syncObject(app.library.sync.records(), "track/${track.id}")
                            ?.optBoolean("deleted") == true,
                    )
                }
                for (track in listOf(gone, deleted)) {
                    assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", track.id))
                    assertTrue(
                        syncObject(app.library.sync.records(), "track/${track.id}")
                            ?.optBoolean("deleted") == true,
                    )
                }

                // Retry resolves the failures and treats an already-gone message as success.
                preflightDenied.clear()
                deleteErrors.clear()
                preflightErrors[505L to 1L] = 400 to "Message not found"
                val retry = app.removeLibraryTracks(listOf(denied, flooded, offline, deleted), deleteFromTelegram = true)
                assertEquals(4, retry.libraryRemoved)
                assertEquals(4, retry.streamOnlyRemoved)
                assertEquals(3, retry.telegramMessagesDeleted)
                assertTrue(retry.failed.isEmpty())
                for (track in listOf(denied, flooded, offline, deleted)) {
                    assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", track.id))
                    assertTrue(
                        syncObject(app.library.sync.records(), "track/${track.id}")
                            ?.optBoolean("deleted") == true,
                    )
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mixedBatchSummarizesImportedGhostCopyStreamAndOwnProfile() {
        val root = tempRoot("lib-remove-mixed")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                ensureSource(app, 500)
                val importedAudio = audioFile(root, "mixed-${UUID.randomUUID()}")
                val imported =
                    Track(
                        id = importedId(),
                        chatId = 0,
                        messageId = 0,
                        fileId = 0,
                        title = "Imported",
                        artist = "Artist",
                        duration = 120,
                        size = importedAudio.length(),
                        source = "Device",
                        date = 1,
                        path = importedAudio.path,
                        fileKey = "import-key",
                    )
                val ghost =
                    Track(
                        id = importedId(),
                        chatId = 0,
                        messageId = 0,
                        fileId = 0,
                        title = "Ghost",
                        artist = "Artist",
                        duration = 120,
                        size = 0,
                        source = "Device",
                        date = 2,
                    )
                val copyFile = localFile(root, "mixed-copy.bin")
                val copy =
                    streamTrack(500, 21, "Local Copy").copy(
                        size = copyFile.length(),
                        path = copyFile.path,
                        fileKey = "copy-key",
                    )
                val stream = streamTrack(500, 22, "Stream")
                val own = profileTrack(123L, "own-key", "Own Profile")
                app.library.upsert(listOf(imported, ghost, copy, stream, own))
                app.library.reload()

                val summary =
                    app.removeLibraryTracks(
                        listOf(
                            app.library.state.value.byId.getValue(imported.id),
                            app.library.state.value.byId.getValue(ghost.id),
                            app.library.state.value.byId.getValue(copy.id),
                            app.library.state.value.byId.getValue(stream.id),
                            app.library.state.value.byId.getValue(own.id),
                        ),
                        deleteFromTelegram = true,
                    )
                assertEquals(5, summary.libraryRemoved)
                assertEquals(2, summary.importedDeleted)
                assertEquals(1, summary.copiesRemoved)
                assertEquals(1, summary.streamOnlyRemoved)
                assertEquals(1, summary.profileAudioRemoved)
                assertEquals(2, summary.telegramMessagesDeleted)
                assertTrue(summary.failed.isEmpty())
                assertTrue(summary.skipped.isEmpty())
                assertFalse(importedAudio.exists())
                assertFalse(copyFile.exists())
                val (targets, _) = deletedMessages(platform)
                assertEquals(setOf(21L, 22L), targets[500L]!!.toSet())
                assertTrue(platform.td.requests.none { it.kind() == "removeProfileAudio" && it.getInt("file_id") != 555 })
                assertEquals(1, platform.td.requests.count { it.kind() == "removeProfileAudio" })
                val dbFile = File(root, "library.db")
                for (track in listOf(imported, ghost, copy, stream, own)) {
                    assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", track.id))
                    val tombstone =
                        syncObject(app.library.sync.records(), "track/${track.id}")!!
                    assertTrue(tombstone.optBoolean("deleted"))
                }
                assertEquals(false, syncValue(app.library.sync.records(), "favorite/${own.id}"))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun audioAndCopyFailuresKeepRowsWithoutTombstonesAndRetrySucceeds() {
        val root = tempRoot("lib-remove-local-failure")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                ensureSource(app, 500)
                val lockedAudio = audioFile(root, "locked-${UUID.randomUUID()}")
                val lockedId = importedId()
                val locked =
                    Track(
                        id = lockedId,
                        chatId = 0,
                        messageId = 0,
                        fileId = 0,
                        title = "Locked Import",
                        artist = "Artist",
                        duration = 120,
                        size = lockedAudio.length(),
                        source = "Device",
                        date = 1,
                        path = lockedAudio.path,
                    )
                val lockedCopy = localFile(root, "locked-copy.bin")
                val copy =
                    streamTrack(500, 31, "Locked Copy").copy(
                        size = lockedCopy.length(),
                        path = lockedCopy.path,
                        fileKey = "copy-locked",
                    )
                app.library.upsert(listOf(locked, copy))
                lockedAudio.delete()
                lockedAudio.mkdirs()
                File(lockedAudio, "child").writeText("locked")
                lockedCopy.delete()
                lockedCopy.mkdirs()
                File(lockedCopy, "child").writeText("locked")
                app.library.reload()
                val summary =
                    app.removeLibraryTracks(
                        listOf(app.library.state.value.byId.getValue(locked.id), app.library.state.value.byId.getValue(copy.id)),
                        deleteFromTelegram = true,
                    )
                assertEquals(0, summary.libraryRemoved)
                assertEquals(0, summary.importedDeleted)
                assertEquals(0, summary.copiesRemoved)
                // The remote target of the local copy was deleted before its local cleanup failed.
                assertEquals(1, summary.telegramMessagesDeleted)
                assertEquals(
                    mapOf(
                        locked.id to LocalRemovalReason.AUDIO_DELETE_FAILED,
                        copy.id to LocalRemovalReason.FILE_DELETE_FAILED,
                    ),
                    summary.failed.associate { it.trackId to it.reason },
                )
                val dbFile = File(root, "library.db")
                for (track in listOf(locked, copy)) {
                    assertEquals(1L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", track.id))
                    assertFalse(
                        syncObject(app.library.sync.records(), "track/${track.id}")
                            ?.optBoolean("deleted") == true,
                    )
                }

                // Retry treats already-gone Telegram messages as success.
                platform.td.handler = handler@{ query, client ->
                    when (query.kind()) {
                        "getMessageProperties" ->
                            client.respondError(query, 400, "Message not found")
                        else -> respondRemovalDefault(query, client, 123L)
                    }
                }
                File(lockedAudio, "child").delete()
                File(lockedCopy, "child").delete()
                val retry =
                    app.removeLibraryTracks(
                        listOf(app.library.state.value.byId.getValue(locked.id), app.library.state.value.byId.getValue(copy.id)),
                        deleteFromTelegram = true,
                    )
                assertEquals(2, retry.libraryRemoved)
                assertEquals(1, retry.importedDeleted)
                assertEquals(1, retry.copiesRemoved)
                assertEquals(0, retry.telegramMessagesDeleted)
                assertTrue(retry.failed.isEmpty())
                for (track in listOf(locked, copy)) {
                    assertEquals(0L, dbLong(dbFile, "SELECT COUNT(*) FROM tracks WHERE id=?", track.id))
                    assertTrue(
                        syncObject(app.library.sync.records(), "track/${track.id}")
                            ?.optBoolean("deleted") == true,
                    )
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun foreignProfileBlockedRemotelyButRemovableLocallyWithoutTelegram() {
        val root = tempRoot("lib-remove-foreign-profile")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                val foreign = profileTrack(999L, "foreign-key", "Foreign Song")
                app.library.upsert(listOf(foreign))
                app.library.reload()
                val stored = app.library.state.value.byId.getValue(foreign.id)
                platform.td.requests.clear()

                val blocked = app.removeLibraryTracks(listOf(stored), deleteFromTelegram = true)
                assertEquals(0, blocked.libraryRemoved)
                assertEquals(1, blocked.failed.size)
                assertEquals(LocalRemovalReason.PROFILE_NOT_OWNER, blocked.failed.single().reason)
                assertEquals(listOf(foreign.id), blocked.failedIds)
                assertNotNull(app.library.state.value.byId[foreign.id])
                assertFalse(
                    syncObject(app.library.sync.records(), "track/${foreign.id}")
                        ?.optBoolean("deleted") == true,
                )
                assertTrue(
                    platform.td.requests.none {
                        it.kind() == "removeProfileAudio" || it.kind() == "deleteMessages"
                    },
                )

                val localOnly =
                    app.removeLibraryTracks(
                        listOf(app.library.state.value.byId.getValue(foreign.id)),
                        deleteFromTelegram = false,
                    )
                assertEquals(1, localOnly.libraryRemoved)
                assertEquals(0, localOnly.profileAudioRemoved)
                assertTrue(localOnly.failed.isEmpty())
                assertNull(app.library.state.value.byId[foreign.id])
                assertTrue(
                    syncObject(app.library.sync.records(), "track/${foreign.id}")
                        ?.optBoolean("deleted") == true,
                )
                assertTrue(
                    platform.td.requests.none {
                        it.kind() == "removeProfileAudio" || it.kind() == "deleteMessages"
                    },
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun ownProfileRemovalAndTombstoneBlocksProfileRefreshResurrection() {
        val root = tempRoot("lib-remove-own-profile")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                val key = "own-refresh-key"
                val own = profileTrack(123L, key, "Own Refresh Song")
                app.library.upsert(listOf(own))
                app.library.reload()
                val audio =
                    JSONObject()
                        .put("id", 77)
                        .put("size", 1_000L)
                        .put(
                            "remote",
                            JSONObject().put("unique_id", key).put("id", "remote-$key"),
                        )
                        .put("local", JSONObject().put("is_downloading_completed", false))
                val profileAudio =
                    JSONObject()
                        .put("title", "Own Refresh Song")
                        .put("performer", "Artist")
                        .put("duration", 120)
                        .put("audio", audio)
                platform.td.handler = handler@{ query, client ->
                    when (query.kind()) {
                        "getUserProfileAudios" ->
                            client.respond(
                                query,
                                JSONObject()
                                    .put("audios", JSONArray().put(profileAudio))
                                    .put("total_count", 1),
                            )
                        else -> respondRemovalDefault(query, client, 123L)
                    }
                }

                val summary =
                    app.removeLibraryTracks(
                        listOf(app.library.state.value.byId.getValue(own.id)),
                        deleteFromTelegram = true,
                    )
                assertEquals(1, summary.libraryRemoved)
                assertEquals(1, summary.profileAudioRemoved)
                assertTrue(summary.failed.isEmpty())
                assertEquals(1, platform.td.requests.count { it.kind() == "removeProfileAudio" })
                assertNull(app.library.state.value.byId[own.id])
                assertTrue(
                    syncObject(app.library.sync.records(), "track/${own.id}")
                        ?.optBoolean("deleted") == true,
                )

                // A profile refresh (and a local re-upsert) cannot resurrect the tombstoned row.
                app.profiles.load(123L, force = true)
                app.library.reload()
                assertNull(app.library.state.value.byId[own.id])
                app.library.upsert(listOf(own))
                app.library.reload()
                assertNull(app.library.state.value.byId[own.id])
                assertEquals(
                    0L,
                    dbLong(File(root, "library.db"), "SELECT COUNT(*) FROM tracks WHERE id=?", own.id),
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sharedFileKeyAliasPreservesFileCacheAndRetainedBinding() {
        val root = tempRoot("lib-remove-shared-alias")
        try {
            withApp(root) { app, _ ->
                app.library.sync.bind(1L)
                app.library.reload()
                val file = localFile(root, "shared.bin")
                val selected =
                    streamTrack(500, 40, "Selected Alias").copy(
                        size = file.length(),
                        path = file.path,
                        fileKey = "shared-key",
                    )
                val retained =
                    streamTrack(500, 41, "Retained Alias").copy(
                        size = file.length(),
                        path = file.path,
                        fileKey = "shared-key",
                    )
                app.library.upsert(listOf(selected, retained))
                app.library.reload()
                app.library.claimTemporary(TemporaryAudio("shared-key", "remote-shared", file.path))

                val summary =
                    app.removeLibraryTracks(
                        listOf(app.library.state.value.byId.getValue(selected.id)),
                        deleteFromTelegram = false,
                    )
                assertEquals(1, summary.libraryRemoved)
                assertEquals(1, summary.copiesRemoved)
                assertTrue(summary.failed.isEmpty())
                assertTrue(file.exists())
                val remaining = app.library.state.value.byId.getValue(retained.id)
                assertEquals(file.path, remaining.path)
                assertEquals("shared-key", remaining.fileKey)
                assertNull(app.library.state.value.byId[selected.id])
                val dbFile = File(root, "library.db")
                assertEquals(
                    1L,
                    dbLong(
                        dbFile,
                        "SELECT COUNT(*) FROM temporary_audio WHERE file_key=?",
                        "shared-key",
                    ),
                )
                assertTrue(
                    syncObject(app.library.sync.records(), "track/${selected.id}")
                        ?.optBoolean("deleted") == true,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun sharedAliasPreservedWhenOtherAliasFailsTelegramDeletion() {
        val root = tempRoot("lib-remove-shared-failed-alias")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                ensureSource(app, 500)
                platform.td.handler = handler@{ query, client ->
                    if (query.kind() == "deleteMessages") {
                        val ids = query.getJSONArray("message_ids")
                        val list = (0 until ids.length()).map { ids.getLong(it) }
                        if (41L in list) {
                            client.respondError(query, 400, "CHAT_NOT_FOUND")
                            return@handler
                        }
                    }
                    respondRemovalDefault(query, client, 123L)
                }
                val file = localFile(root, "shared-telegram.bin")
                val failed =
                    streamTrack(500, 41, "Failed Alias").copy(
                        size = file.length(),
                        path = file.path,
                        fileKey = "shared-telegram-key",
                    )
                val selected =
                    streamTrack(500, 42, "Selected Alias").copy(
                        size = file.length(),
                        path = file.path,
                        fileKey = "shared-telegram-key",
                    )
                app.library.upsert(listOf(failed, selected))
                app.library.reload()
                app.library.claimTemporary(
                    TemporaryAudio("shared-telegram-key", "remote-shared", file.path)
                )

                val summary =
                    app.removeLibraryTracks(
                        listOf(
                            app.library.state.value.byId.getValue(failed.id),
                            app.library.state.value.byId.getValue(selected.id),
                        ),
                        deleteFromTelegram = true,
                    )
                assertEquals(1, summary.libraryRemoved)
                assertEquals(1, summary.copiesRemoved)
                assertEquals(1, summary.telegramMessagesDeleted)
                assertEquals(1, summary.failed.size)
                assertEquals(failed.id, summary.failed.single().trackId)
                assertEquals(LocalRemovalReason.TELEGRAM_OTHER, summary.failed.single().reason)

                assertTrue(file.exists())
                val remaining = app.library.state.value.byId.getValue(failed.id)
                assertEquals(file.path, remaining.path)
                assertEquals("shared-telegram-key", remaining.fileKey)
                assertNull(app.library.state.value.byId[selected.id])
                assertTrue(
                    platform.td.requests.none {
                        it.kind() == "deleteFile" || it.kind() == "cancelDownloadFile"
                    }
                )
                val dbFile = File(root, "library.db")
                assertEquals(
                    1L,
                    dbLong(
                        dbFile,
                        "SELECT COUNT(*) FROM temporary_audio WHERE file_key=?",
                        "shared-telegram-key",
                    ),
                )
                assertTrue(
                    syncObject(app.library.sync.records(), "track/${selected.id}")
                        ?.optBoolean("deleted") == true,
                )
                assertFalse(
                    syncObject(app.library.sync.records(), "track/${failed.id}")
                        ?.optBoolean("deleted") == true,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun removalResolvesBotChatWhenPreferenceMissing() {
        val root = tempRoot("lib-remove-bot-resolve")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                ensureSource(app, 500)
                ensureSource(app, 99)
                platform.td.handler = handler@{ query, client ->
                    when (query.kind()) {
                        "searchPublicChat" -> {
                            if (query.optString("username") == "MusicsHuntersbot") {
                                client.respond(
                                    query,
                                    json("chat", "id" to 99L, "title" to "Bot"),
                                )
                            } else {
                                client.respondError(query, 400, "USERNAME_NOT_OCCUPIED")
                            }
                        }
                        else -> respondRemovalDefault(query, client, 123L)
                    }
                }
                val normal = streamTrack(500, 1, "Normal")
                val botOrigin = streamTrack(500, 3, "Bot Origin", originChatId = 99L, originMessageId = 4L)
                val botDestination = streamTrack(99, 2, "Bot Destination")
                val tracks = listOf(normal, botOrigin, botDestination)
                app.library.upsert(tracks)
                app.library.reload()

                val summary = app.removeLibraryTracks(tracks, deleteFromTelegram = true)
                assertEquals(3, summary.libraryRemoved)
                assertEquals(2, summary.telegramMessagesDeleted)
                assertTrue(summary.failed.isEmpty())
                assertEquals(99L, platform.preferences("settings").getLong(MUSIC_BOT_CHAT_ID_KEY, 0L))
                val (targets, _) = deletedMessages(platform)
                assertEquals(setOf(1L, 3L), targets[500L]!!.toSet())
                assertTrue(99L !in targets)
                assertTrue(
                    deletedMessages(platform).second.none { it.getLong("chat_id") == 99L }
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun queueRemovesCurrentAndNextBeforeStreamDeletion() = runBlocking {
        val root = tempRoot("lib-remove-queue")
        try {
            val platform = RemovalPlatform(root, 123L)
            AppText.initialize(platform)
            val app = SpotygramApp(platform)
            app.start()
            app.awaitLibrary()
            try {
                app.telegram.start()
                withTimeout(5_000) { app.telegram.auth.first { it.type != "starting" } }
                app.telegram.auth.value = AuthState("authorizationStateReady")
                ensureSource(app, 500)
                val tracks = (0 until 3).map { streamTrack(500, 101L + it, "Q$it") }
                app.library.upsert(tracks)
                app.library.reload()
                val stored = tracks.map { app.library.state.value.byId.getValue(it.id) }
                val player = RemovalPlayer()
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
                    assertEquals(stored[1].id, queue.snapshot().ids[queue.snapshot().current])
                    val summary =
                        app.removeLibraryTracks(
                            listOf(stored[1], stored[2]),
                            deleteFromTelegram = false,
                        )
                    assertEquals(2, summary.libraryRemoved)
                    assertEquals(2, summary.streamOnlyRemoved)
                    assertTrue(summary.failed.isEmpty())
                    assertEquals(listOf(stored[0].id), queue.snapshot().ids)
                    assertEquals(stored[0].id, queue.snapshot().ids[queue.snapshot().current])
                    assertEquals(stored[0].id, player.currentMediaItem?.mediaId)
                } finally {
                    runBlocking { queue.close().join() }
                }
            } finally {
                app.scope.cancel()
                app.library.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun largeBatchChunksTelegramDeletesAndLibraryRows() {
        val root = tempRoot("lib-remove-chunk")
        try {
            withApp(root) { app, platform ->
                app.library.reload()
                ensureSource(app, 700)
                val tracks = (1..420).map { streamTrack(700, it.toLong(), "Chunk $it") }
                app.library.upsert(tracks)
                app.library.reload()
                val summary = app.removeLibraryTracks(tracks, deleteFromTelegram = true)
                assertEquals(420, summary.libraryRemoved)
                assertEquals(420, summary.streamOnlyRemoved)
                assertEquals(420, summary.telegramMessagesDeleted)
                assertTrue(summary.failed.isEmpty())
                assertTrue(summary.skipped.isEmpty())
                assertEquals(420, summary.removedTrackIds.size)
                val requests = deleteRequests(platform)
                assertEquals(5, requests.size)
                assertTrue(requests.all { it.getLong("chat_id") == 700L })
                assertTrue(requests.all { it.getJSONArray("message_ids").length() in 1..100 })
                assertEquals(
                    420,
                    requests.sumOf { it.getJSONArray("message_ids").length() },
                )
                assertEquals(
                    0L,
                    dbLong(
                        File(root, "library.db"),
                        "SELECT COUNT(*) FROM tracks WHERE chat=700",
                    ),
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun defaultRemovalKeepsTelegramMessagesWhenFlagIsOmitted() {
        val root = tempRoot("lib-remove-default-local")
        try {
            withApp(root) { app, platform ->
                app.library.sync.bind(1L)
                app.library.reload()
                ensureSource(app, 500)
                val target =
                    streamTrack(500, 30, "Default Local").copy(
                        fileKey = "fk-default-local",
                        originChatId = -1_000_000_000_500L,
                        originMessageId = 31L,
                    )
                app.library.upsert(listOf(target))
                app.library.reload()
                val stored = app.library.state.value.byId.getValue(target.id)
                platform.td.requests.clear()

                val summary = app.removeLibraryTracks(listOf(stored))
                assertEquals(1, summary.libraryRemoved)
                assertEquals(1, summary.streamOnlyRemoved)
                assertEquals(0, summary.telegramMessagesDeleted)
                assertTrue(summary.failed.isEmpty())
                assertTrue(deletedMessages(platform).first.isEmpty())
                assertNull(app.library.state.value.byId[target.id])
            }
        } finally {
            root.deleteRecursively()
        }
    }
}

private fun respondRemovalDefault(
    query: JSONObject,
    client: RemovalTdClient,
    ownUserId: Long,
) {
    when (query.kind()) {
        "getAuthorizationState" ->
            client.respond(query, json("authorizationStateWaitPhoneNumber"))
        "getMe" ->
            client.respond(
                query,
                json(
                    "user",
                    "id" to ownUserId,
                    "type" to json("userTypeRegular"),
                    "first_name" to "Own",
                ),
            )
        "getUser" ->
            client.respond(
                query,
                json(
                    "user",
                    "id" to query.optLong("user_id"),
                    "type" to json("userTypeRegular"),
                    "first_name" to "User",
                ),
            )
        "getMessageProperties" ->
            client.respond(query, json("messageProperties", "can_be_deleted" to true))
        "getRemoteFile" -> client.respond(query, json("file", "id" to 555))
        else -> client.respondOk(query)
    }
}

private class RemovalTdClient : TdClient {
    private val queue = LinkedBlockingQueue<String>()
    val requests = CopyOnWriteArrayList<JSONObject>()
    @Volatile var handler: (JSONObject, RemovalTdClient) -> Unit = { query, client ->
        respondRemovalDefault(query, client, 123L)
    }

    override fun createClientId() = 1

    override fun send(client: Int, request: String) {
        val obj = JSONObject(request)
        requests += obj
        handler(obj, this)
        if (obj.kind() == "getAuthorizationState")
            emit(
                json(
                    "updateAuthorizationState",
                    "authorization_state" to json("authorizationStateWaitPhoneNumber"),
                )
            )
    }

    override fun receive(timeout: Double): String? =
        try {
            queue.poll((timeout * 1_000).toLong().coerceAtLeast(1), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            null
        }

    override fun execute(request: String): String? = null

    fun respond(query: JSONObject, payload: JSONObject) {
        val response = JSONObject(payload.toString())
        response.put("@client_id", 1)
        val extra = query.optString("@extra")
        if (extra.isNotEmpty()) response.put("@extra", extra)
        queue.offer(response.toString())
    }

    fun respondOk(query: JSONObject) {
        respond(query, json("ok"))
    }

    fun respondError(query: JSONObject, code: Int, message: String) {
        respond(query, json("error", "code" to code, "message" to message))
    }

    fun emit(update: JSONObject) {
        val response = JSONObject(update.toString())
        response.put("@client_id", 1)
        queue.offer(response.toString())
    }
}

private class RemovalPlatform(override val filesDir: File, ownUserId: Long) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "removal-test"
    override val systemVersion = "test"
    override val locale = Locale.ENGLISH
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = RemovalTdClient().also { client ->
        client.handler = { query, td -> respondRemovalDefault(query, td, ownUserId) }
    }
    val td get() = tdlib
    private val prefs = mutableMapOf<String, RemovalPreferences>()

    override fun preferences(name: String): Preferences =
        prefs.getOrPut(name) { RemovalPreferences() }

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
            val old =
                db.rawQuery("PRAGMA user_version", null).use {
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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class RemovalPreferences : Preferences {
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

private class RemovalPlayer : Player {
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
