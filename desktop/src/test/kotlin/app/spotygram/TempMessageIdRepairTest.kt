package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TempMessageIdRepairTest {
    private fun tempRoot(name: String) = Files.createTempDirectory("mlib-$name").toFile()

    private fun audioMessage(
        chatId: Long,
        messageId: Long,
        title: String,
        artist: String = "Artist",
        duration: Int = 180,
        size: Long = 1_000,
        fileKey: String = "fk-$title",
        fileId: Int = (100 + (messageId and 0xffff)).toInt(),
    ): JSONObject {
        val file =
            JSONObject()
                .put("id", fileId)
                .put("size", size)
                .put("remote", JSONObject().put("id", "remote-$fileKey").put("unique_id", fileKey))
                .put("local", JSONObject().put("is_downloading_completed", false))
        val audio =
            JSONObject()
                .put("duration", duration)
                .put("title", title)
                .put("performer", artist)
                .put("file_name", "$title.mp3")
                .put("mime_type", "audio/mpeg")
                .put("audio", file)
        return JSONObject()
            .put("@type", "message")
            .put("id", messageId)
            .put("chat_id", chatId)
            .put("date", 1_000L + messageId)
            .put("content", JSONObject().put("@type", "messageAudio").put("audio", audio))
    }

    private fun pendingMessage(chatId: Long, tempId: Long, source: JSONObject): JSONObject =
        JSONObject(source.toString())
            .put("id", tempId)
            .put("chat_id", chatId)
            .put("sending_state", JSONObject().put("@type", "messageSendingStatePending"))

    private fun forwardResponse(tempIds: List<Long>, chatId: Long, source: JSONObject): JSONObject =
        JSONObject().put(
            "messages",
            JSONArray().apply {
                for (temp in tempIds) put(pendingMessage(chatId, temp, source))
            },
        )

    private fun updateSucceeded(chatId: Long, oldId: Long, finalMessage: JSONObject): JSONObject =
        JSONObject()
            .put("@type", "updateMessageSendSucceeded")
            .put("old_message_id", oldId)
            .put("message", finalMessage)

    private fun updateFailed(chatId: Long, oldId: Long, code: Int, message: String): JSONObject =
        JSONObject()
            .put("@type", "updateMessageSendFailed")
            .put("old_message_id", oldId)
            .put("error", JSONObject().put("code", code).put("message", message))
            .put(
                "message",
                audioMessage(chatId, oldId, "Failed")
                    .put(
                        "sending_state",
                        JSONObject()
                            .put("@type", "messageSendingStateFailed")
                            .put("error", JSONObject().put("code", code).put("message", message)),
                    ),
            )

    private fun startTelegram(platform: TempFixPlatform, scope: CoroutineScope): Telegram {
        val telegram = Telegram(platform, scope) {}
        telegram.start()
        runBlocking {
            withTimeout(5_000) { telegram.auth.first { it.type != "starting" } }
        }
        return telegram
    }

    @Test
    fun forwardMessagesConfirmedWaitsForFinalMessageId() = runBlocking {
        val root = tempRoot("forward-confirm")
        val platform = TempFixPlatform(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val final = audioMessage(500, 7_001, "Confirmed")
            val temp = 9_001L
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(
                            query,
                            JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                        )
                    "forwardMessages" -> {
                        client.respond(
                            query,
                            forwardResponse(listOf(temp), 500, audioMessage(99, 42, "Source")),
                        )
                        client.emit(updateSucceeded(500, temp, final))
                    }
                    else -> client.respondOk(query)
                }
            }
            val telegram = startTelegram(platform, scope)
            val result =
                telegram.forwardMessagesConfirmed(
                    chatId = 500,
                    fromChatId = 99,
                    messageIds = listOf(42),
                    timeoutMs = 5_000,
                )
            assertEquals(1, result.size)
            assertEquals(7_001L, result.single().getLong("id"))
            assertEquals(500L, result.single().getLong("chat_id"))
            assertNull(result.single().optJSONObject("sending_state"))
            assertTrue(platform.td.requests.none { it.kind() == "deleteMessages" })
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun forwardMessagesConfirmedAcceptsAlreadyFinalResponse() = runBlocking {
        val root = tempRoot("forward-final")
        val platform = TempFixPlatform(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val final = audioMessage(500, 7_002, "Already Final")
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(
                            query,
                            JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                        )
                    "forwardMessages" ->
                        client.respond(query, JSONObject().put("messages", JSONArray().put(final)))
                    else -> client.respondOk(query)
                }
            }
            val telegram = startTelegram(platform, scope)
            val result = telegram.forwardMessagesConfirmed(500, 99, listOf(1), timeoutMs = 2_000)
            assertEquals(listOf(7_002L), result.map { it.getLong("id") })
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun forwardMessagesConfirmedFailsOnSendFailedUpdate() = runBlocking {
        val root = tempRoot("forward-failed")
        val platform = TempFixPlatform(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val temp = 9_002L
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(
                            query,
                            JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                        )
                    "forwardMessages" -> {
                        client.respond(
                            query,
                            forwardResponse(listOf(temp), 500, audioMessage(99, 43, "Source")),
                        )
                        client.emit(updateFailed(500, temp, 400, "CHAT_WRITE_FORBIDDEN"))
                    }
                    else -> client.respondOk(query)
                }
            }
            val telegram = startTelegram(platform, scope)
            try {
                telegram.forwardMessagesConfirmed(500, 99, listOf(43), timeoutMs = 5_000)
                fail("Expected TelegramException")
            } catch (e: TelegramException) {
                assertEquals(400, e.code)
                assertTrue(e.message.orEmpty().contains("CHAT_WRITE_FORBIDDEN"))
            }
            val delete =
                platform.td.requests.first { it.kind() == "deleteMessages" }
            val ids = delete.getJSONArray("message_ids")
            assertEquals(1, ids.length())
            assertEquals(temp, ids.getLong(0))
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun forwardMessagesConfirmedTimesOutAndCancelsPendingTemporaryMessage() = runBlocking {
        val root = tempRoot("forward-timeout")
        val platform = TempFixPlatform(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val temp = 9_003L
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(
                            query,
                            JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                        )
                    "forwardMessages" ->
                        client.respond(
                            query,
                            forwardResponse(listOf(temp), 500, audioMessage(99, 44, "Source")),
                        )
                    else -> client.respondOk(query)
                }
            }
            val telegram = startTelegram(platform, scope)
            try {
                telegram.forwardMessagesConfirmed(500, 99, listOf(44), timeoutMs = 250)
                fail("Expected timeout")
            } catch (e: TelegramException) {
                assertEquals(408, e.code)
            }
            val delete = platform.td.requests.first { it.kind() == "deleteMessages" }
            assertEquals(temp, delete.getJSONArray("message_ids").getLong(0))
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun forwardMessagesConfirmedDoesNotPruneAwaitedIdentity() = runBlocking {
        val root = tempRoot("forward-retain")
        val platform = TempFixPlatform(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val temp = 9_004L
            val final = audioMessage(500, 7_004, "Retained")
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(
                            query,
                            JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                        )
                    "forwardMessages" -> {
                        client.respond(
                            query,
                            forwardResponse(listOf(temp), 500, audioMessage(99, 45, "Source")),
                        )
                        for (index in 0 until 80) {
                            val old = 20_000L + index
                            client.emit(
                                updateSucceeded(
                                    (600 + index / 20).toLong(),
                                    old,
                                    audioMessage(
                                        (600 + index / 20).toLong(),
                                        30_000L + index,
                                        "Other $index",
                                    ),
                                )
                            )
                        }
                        client.emit(updateSucceeded(500, temp, final))
                    }
                    else -> client.respondOk(query)
                }
            }
            val telegram = startTelegram(platform, scope)
            val result = telegram.forwardMessagesConfirmed(500, 99, listOf(45), timeoutMs = 5_000)
            assertEquals(listOf(7_004L), result.map { it.getLong("id") })
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private fun withApp(
        root: File,
        platform: TempFixPlatform,
        block: suspend (SpotygramApp) -> Unit,
    ) = runBlocking {
        AppText.initialize(platform)
        val app = SpotygramApp(platform)
        app.start()
        app.awaitLibrary()
        try {
            app.telegram.start()
            withTimeout(5_000) { app.telegram.auth.first { it.type != "starting" } }
            app.telegram.auth.value = AuthState("authorizationStateReady")
            block(app)
        } finally {
            app.scope.cancel()
            app.library.close()
        }
    }

    private fun session(type: AcquisitionContentType = AcquisitionContentType.PLAYLIST) =
        SearchSession(
            search =
                AcquisitionSearch(
                    id = "search",
                    query = "Query",
                    contentType = type,
                    provider = AcquisitionProvider.DEEZER,
                    results = listOf(AcquisitionOption(1, "Option (2 tracks)")),
                    expiresAt = Long.MAX_VALUE,
                ),
            botChatId = 99,
            resultMessageId = 10,
        )

    private fun collection(messages: List<JSONObject>) =
        AudioCollection(
            messages = messages,
            completionReason = AcquisitionCompletionReason.EXPECTED_COUNT,
            botFinished = true,
            lastObservedMessageId = messages.maxOfOrNull { it.getLong("id") } ?: 0L,
        )

    private fun installForwarding(
        platform: TempFixPlatform,
        destinationChatId: Long,
        finalIds: MutableMap<Long, Long>,
        failSourceIds: Set<Long> = emptySet(),
    ) {
        platform.td.handler = { query, client ->
            when (query.kind()) {
                "getAuthorizationState" ->
                    client.respond(
                        query,
                        JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                    )
                "forwardMessages" -> {
                    val sourceId = query.getJSONArray("message_ids").getLong(0)
                    val tempId = 100_000L + sourceId
                    val source = audioMessage(99, sourceId, "Source $sourceId")
                    client.respond(
                        query,
                        forwardResponse(listOf(tempId), destinationChatId, source),
                    )
                    if (sourceId in failSourceIds) {
                        client.emit(updateFailed(destinationChatId, tempId, 400, "MESSAGE_SEND_FAILED"))
                    } else {
                        val finalId = finalIds[sourceId] ?: (5_000L + sourceId)
                        val final =
                            audioMessage(
                                destinationChatId,
                                finalId,
                                "Source $sourceId",
                            )
                        client.emit(updateSucceeded(destinationChatId, tempId, final))
                    }
                }
                "deleteMessages" -> client.respondOk(query)
                else -> client.respondOk(query)
            }
        }
    }

    @Test
    fun acquisitionStoresConfirmedFinalIdsAndPlaylistOrder() {
        val root = tempRoot("acq-confirmed")
        val platform = TempFixPlatform(root)
        try {
            withApp(root, platform) { app ->
                val destination = ChatChoice(500, "Dest")
                app.library.source(destination, true)
                app.library.reload()
                val finalIds = mutableMapOf(1L to 5_001L, 2L to 5_002L)
                installForwarding(platform, 500, finalIds)
                val result =
                    app.acquisition.deliverCollectedAudio(
                        session = session(),
                        option = AcquisitionOption(1, "Mix (2 tracks)"),
                        collection =
                            collection(
                                listOf(
                                    audioMessage(99, 1, "First"),
                                    audioMessage(99, 2, "Second"),
                                )
                            ),
                        destinationChatId = 500,
                        destinationTitle = "Dest",
                        batchTracks = emptyList(),
                        dedupDestinationOnly = true,
                    )
                assertEquals(listOf("500:5001", "500:5002"), result.tracks.map { it.id })
                assertEquals(setOf("500:5001", "500:5002"), result.importedIds)
                assertTrue(result.tracks.none { ":" in it.id && it.id.substringAfter(':').startsWith("100") })
                app.library.upsert(result.tracks.filter { it.id in result.importedIds })
                app.library.reload()
                val playlist =
                    app.library.createPlaylist("Mix", result.tracks.map { it.id })
                assertEquals(
                    listOf("500:5001", "500:5002"),
                    app.library.state.value.playlists.first { it.id == playlist }.tracks,
                )
                assertNull(app.library.state.value.byId["500:100001"])
                assertNull(app.library.state.value.byId["500:100002"])
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun acquisitionFailedForwardExcludesTrackAndKeepsPartialSuccess() {
        val root = tempRoot("acq-partial")
        val platform = TempFixPlatform(root)
        try {
            withApp(root, platform) { app ->
                app.library.source(ChatChoice(500, "Dest"), true)
                app.library.reload()
                installForwarding(
                    platform,
                    destinationChatId = 500,
                    finalIds = mutableMapOf(1L to 5_101L),
                    failSourceIds = setOf(2L),
                )
                val result =
                    app.acquisition.deliverCollectedAudio(
                        session = session(),
                        option = AcquisitionOption(1, "Mix (2 tracks)"),
                        collection =
                            collection(
                                listOf(
                                    audioMessage(99, 1, "Good"),
                                    audioMessage(99, 2, "Bad"),
                                )
                            ),
                        destinationChatId = 500,
                        destinationTitle = "Dest",
                        batchTracks = emptyList(),
                        dedupDestinationOnly = true,
                    )
                assertEquals(listOf("500:5101"), result.tracks.map { it.id })
                assertEquals(setOf("500:5101"), result.importedIds)
                assertTrue(result.error.isNotBlank())
                assertTrue(result.partial)
                assertTrue(app.library.state.value.tracks.none { it.messageId >= 100_000L })
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun acquisitionPreservesMixedNewAndReusedOrder() {
        val root = tempRoot("acq-order")
        val platform = TempFixPlatform(root)
        try {
            withApp(root, platform) { app ->
                app.library.source(ChatChoice(500, "Dest"), true)
                app.library.upsert(
                    listOf(
                        Track(
                            id = "500:4002",
                            chatId = 500,
                            messageId = 4_002,
                            fileId = 20,
                            title = "Second",
                            artist = "Artist",
                            duration = 180,
                            size = 1_000,
                            source = "Dest",
                            date = 10,
                            fileKey = "fk-Second",
                        )
                    )
                )
                app.library.reload()
                installForwarding(
                    platform,
                    500,
                    mutableMapOf(1L to 5_001L, 3L to 5_003L),
                )
                val forwardedBefore = platform.td.requests.count { it.kind() == "forwardMessages" }
                val result =
                    app.acquisition.deliverCollectedAudio(
                        session = session(),
                        option = AcquisitionOption(1, "Mix (3 tracks)"),
                        collection =
                            collection(
                                listOf(
                                    audioMessage(99, 1, "First"),
                                    audioMessage(99, 2, "Second"),
                                    audioMessage(99, 3, "Third"),
                                )
                            ),
                        destinationChatId = 500,
                        destinationTitle = "Dest",
                        batchTracks = emptyList(),
                        dedupDestinationOnly = true,
                    )
                assertEquals(
                    listOf("500:5001", "500:4002", "500:5003"),
                    result.tracks.map { it.id },
                )
                assertEquals(setOf("500:5001", "500:5003"), result.importedIds)
                assertFalse(result.partial && result.error.contains("Bad"))
                val forwarded =
                    platform.td.requests.count { it.kind() == "forwardMessages" } -
                        forwardedBefore
                assertEquals(2, forwarded)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun acquisitionDedupDoesNotReuseStaleTemporaryRow() {
        val root = tempRoot("acq-stale-dedup")
        val platform = TempFixPlatform(root)
        try {
            withApp(root, platform) { app ->
                app.library.source(ChatChoice(500, "Dest"), true)
                app.library.upsert(
                    listOf(
                        Track(
                            id = "500:-9001",
                            chatId = 500,
                            messageId = -9_001,
                            fileId = 30,
                            title = "Stale Song",
                            artist = "Artist",
                            duration = 180,
                            size = 1_000,
                            source = "Dest",
                            date = 11,
                            fileKey = "fk-Stale Song",
                            available = true,
                        )
                    )
                )
                app.library.reload()
                installForwarding(platform, 500, mutableMapOf(1L to 6_001L))
                val before = platform.td.requests.count { it.kind() == "forwardMessages" }
                val result =
                    app.acquisition.deliverCollectedAudio(
                        session = session(),
                        option = AcquisitionOption(1, "Mix"),
                        collection = collection(listOf(audioMessage(99, 1, "Stale Song"))),
                        destinationChatId = 500,
                        destinationTitle = "Dest",
                        batchTracks = emptyList(),
                        dedupDestinationOnly = true,
                    )
                assertEquals(listOf("500:6001"), result.tracks.map { it.id })
                assertEquals(setOf("500:6001"), result.importedIds)
                assertEquals(
                    1,
                    platform.td.requests.count { it.kind() == "forwardMessages" } - before,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun libraryReconcileRelinksPreservesOrderAndSyncAndIsIdempotent() = runBlocking {
        val root = tempRoot("lib-relink")
        val platform = TempFixPlatform(root)
        val library = Library(platform)
        try {
            library.sync.bind(1L)
            library.reload()
            library.source(ChatChoice(500, "Dest"), true)
            val stale =
                Track(
                    id = "500:-10",
                    chatId = 500,
                    messageId = -10,
                    fileId = 100,
                    title = "Song",
                    artist = "Artist",
                    duration = 180,
                    size = 1_000,
                    source = "Dest",
                    date = 1,
                    fileKey = "fk-song",
                    available = true,
                )
            val sibling =
                Track(
                    id = "500:100",
                    chatId = 500,
                    messageId = 100,
                    fileId = 101,
                    title = "Song",
                    artist = "Artist",
                    duration = 180,
                    size = 1_000,
                    source = "Dest",
                    date = 2,
                    fileKey = "fk-song",
                    available = true,
                )
            val other =
                Track(
                    id = "500:300",
                    chatId = 500,
                    messageId = 300,
                    fileId = 102,
                    title = "Other",
                    artist = "Artist",
                    duration = 200,
                    size = 2_000,
                    source = "Dest",
                    date = 3,
                    fileKey = "fk-other",
                    available = true,
                )
            library.upsert(listOf(stale, sibling, other))
            library.reload()
            val playlist = library.createPlaylist("List", listOf(stale.id, other.id))
            val album =
                library.createOrUpdateAlbum("Album", "Artist", listOf(stale.id, other.id))
            val first = library.reconcileStaleTracks()
            assertEquals(1, first.relinked)
            assertEquals(1, first.removed)
            assertEquals(
                listOf(sibling.id, other.id),
                library.state.value.playlists.first { it.id == playlist }.tracks,
            )
            assertEquals(
                listOf(sibling.id, other.id),
                library.state.value.albums.first { it.id == album }.tracks,
            )
            assertNull(library.state.value.byId[stale.id])
            val records = library.sync.records()
            val values = records.associate { it.key to JSONObject(it.value).get("v") }
            val playlistUid =
                records.single { it.key.startsWith("playlist/") && it.key.endsWith("/order") }
                    .key.split('/')[1]
            assertEquals(
                listOf(sibling.id, other.id),
                arrayStrings(values["playlist/$playlistUid/order"]),
            )
            assertEquals(false, values["playlist/$playlistUid/member/${stale.id}"])
            assertEquals(true, values["playlist/$playlistUid/member/${sibling.id}"])
            assertEquals(
                listOf(sibling.id, other.id),
                arrayStrings(values["album/$album/order"]),
            )
            assertEquals(false, values["album/$album/member/${stale.id}"])
            assertEquals(true, values["album/$album/member/${sibling.id}"])
            assertEquals(
                true,
                (values["track/${stale.id}"] as? JSONObject)?.optBoolean("deleted"),
            )
            val second = library.reconcileStaleTracks()
            assertEquals(0, second.relinked)
            assertEquals(0, second.removed)
            assertEquals(0, second.unavailable)
            assertEquals(
                listOf(sibling.id, other.id),
                library.state.value.playlists.first { it.id == playlist }.tracks,
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    private fun arrayStrings(value: Any?): List<String> {
        val array = value as JSONArray
        return (0 until array.length()).map { array.getString(it) }
    }

    @Test
    fun libraryReconcileRemovesDuplicateStaleMemberKeepingSiblingPosition() = runBlocking {
        val root = tempRoot("lib-duplicate")
        val platform = TempFixPlatform(root)
        val library = Library(platform)
        try {
            library.reload()
            library.source(ChatChoice(500, "Dest"), true)
            val stale =
                Track(
                    id = "500:-20",
                    chatId = 500,
                    messageId = -20,
                    fileId = 110,
                    title = "Song",
                    artist = "Artist",
                    duration = 180,
                    size = 1_000,
                    source = "Dest",
                    date = 1,
                    fileKey = "fk-song",
                    available = true,
                )
            val sibling =
                Track(
                    id = "500:200",
                    chatId = 500,
                    messageId = 200,
                    fileId = 111,
                    title = "Song",
                    artist = "Artist",
                    duration = 180,
                    size = 1_000,
                    source = "Dest",
                    date = 2,
                    fileKey = "fk-song",
                    available = true,
                )
            val before =
                Track("500:400", 500, 400, 112, "Before", "Artist", 100, 1_000, "Dest", 3)
            val after =
                Track("500:600", 500, 600, 113, "After", "Artist", 300, 1_000, "Dest", 4)
            library.upsert(listOf(stale, sibling, before, after))
            library.reload()
            val playlist =
                library.createPlaylist("List", listOf(before.id, stale.id, sibling.id, after.id))
            val result = library.reconcileStaleTracks()
            assertEquals(1, result.relinked)
            assertEquals(
                listOf(before.id, sibling.id, after.id),
                library.state.value.playlists.first { it.id == playlist }.tracks,
            )
            val records = library.sync.records()
            val playlistUid =
                records.single { it.key.startsWith("playlist/") && it.key.endsWith("/order") }
                    .key.split('/')[1]
            assertEquals(
                listOf(before.id, sibling.id, after.id),
                arrayStrings(
                    JSONObject(records.single { it.key == "playlist/$playlistUid/order" }.value)
                        .get("v")
                ),
            )
            assertEquals(
                false,
                JSONObject(
                        records.single {
                            it.key == "playlist/$playlistUid/member/${stale.id}"
                        }.value
                    )
                    .get("v"),
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun libraryReconcileTransfersValidPathOverNonEmptyInvalidSiblingPath() = runBlocking {
        val root = tempRoot("lib-path-transfer")
        val platform = TempFixPlatform(root)
        val library = Library(platform)
        try {
            val audio = File(root, "stale-valid.mp3").apply {
                writeBytes(ByteArray(128) { (it + 1).toByte() })
            }
            library.reload()
            library.source(ChatChoice(500, "Dest"), true)
            val stale =
                Track(
                    id = "500:-60",
                    chatId = 500,
                    messageId = -60,
                    fileId = 120,
                    title = "Song",
                    artist = "Artist",
                    duration = 180,
                    size = audio.length(),
                    source = "Dest",
                    date = 1,
                    fileKey = "fk-path",
                    path = audio.path,
                    available = true,
                )
            val sibling =
                Track(
                    id = "500:600",
                    chatId = 500,
                    messageId = 600,
                    fileId = 121,
                    title = "Song",
                    artist = "Artist",
                    duration = 180,
                    size = audio.length(),
                    source = "Dest",
                    date = 2,
                    fileKey = "fk-path",
                    available = true,
                )
            library.upsert(listOf(stale, sibling))
            library.reload()
            DesktopDatabase(File(root, "library.db")).use { db ->
                db.execSQL(
                    "UPDATE tracks SET path=? WHERE id=?",
                    arrayOf<Any>("/missing/invalid-sibling.mp3", sibling.id),
                )
            }
            library.reload()
            val playlist = library.createPlaylist("List", listOf(stale.id))

            val result = library.reconcileStaleTracks()
            assertEquals(1, result.relinked)
            assertEquals(1, result.removed)
            val kept = library.state.value.byId.getValue(sibling.id)
            assertEquals(audio.path, kept.path)
            assertTrue(validAudioCopy(kept.path, kept.size))
            assertNull(library.state.value.byId[stale.id])
            assertEquals(
                listOf(sibling.id),
                library.state.value.playlists.first { it.id == playlist }.tracks,
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun libraryRepairPlaylistRelinksAvailablePositiveTempIdToSiblingSiblingOutsideList() = runBlocking {
        val root = tempRoot("lib-positive-repair")
        val platform = TempFixPlatform(root)
        val library = Library(platform)
        try {
            library.reload()
            library.source(ChatChoice(500, "Dest"), true)
            val stale =
                Track(
                    id = "500:88",
                    chatId = 500,
                    messageId = 88,
                    fileId = 120,
                    title = "Song",
                    artist = "Artist",
                    duration = 180,
                    size = 1_000,
                    source = "Dest",
                    date = 1,
                    fileKey = "fk-song",
                    available = true,
                )
            val sibling =
                Track(
                    id = "500:188",
                    chatId = 500,
                    messageId = 188,
                    fileId = 121,
                    title = "Song",
                    artist = "Artist",
                    duration = 180,
                    size = 1_000,
                    source = "Dest",
                    date = 2,
                    fileKey = "fk-song",
                    available = true,
                )
            library.upsert(listOf(stale, sibling))
            library.reload()
            val playlist = library.createPlaylist("List", listOf(stale.id))
            assertEquals(1, library.repairPlaylistTracks(playlist))
            assertEquals(
                listOf(sibling.id),
                library.state.value.playlists.first { it.id == playlist }.tracks,
            )
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun libraryReconcileMarksVerifiedMissingUnavailableOnlyWithoutSibling() = runBlocking {
        val root = tempRoot("lib-unavailable")
        val platform = TempFixPlatform(root)
        val library = Library(platform)
        try {
            library.reload()
            library.source(ChatChoice(500, "Dest"), true)
            val stale =
                Track(
                    id = "500:77",
                    chatId = 500,
                    messageId = 77,
                    fileId = 120,
                    title = "Missing",
                    artist = "Artist",
                    duration = 180,
                    size = 1_000,
                    source = "Dest",
                    date = 1,
                    fileKey = "fk-missing",
                    available = true,
                )
            library.upsert(listOf(stale))
            library.reload()
            val playlist = library.createPlaylist("List", listOf(stale.id))
            val result = library.reconcileStaleTracks(staleIds = setOf(stale.id))
            assertEquals(0, result.relinked)
            assertEquals(1, result.unavailable)
            assertEquals(false, library.state.value.byId.getValue(stale.id).available)
            assertEquals(
                listOf(stale.id),
                library.state.value.playlists.first { it.id == playlist }.tracks,
            )
            val again = library.reconcileStaleTracks(staleIds = setOf(stale.id))
            assertEquals(0, again.unavailable)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun repairReconcilesPlaylistMemberUsingRefreshedConfirmedSibling() {
        val root = tempRoot("repair-refresh")
        val platform = TempFixPlatform(root)
        try {
            withApp(root, platform) { app ->
                app.library.sync.bind(1L)
                app.library.reload()
                app.library.source(ChatChoice(500, "Dest"), true)
                val stale =
                    Track(
                        id = "500:88",
                        chatId = 500,
                        messageId = 88,
                        fileId = 130,
                        title = "Song",
                        artist = "Artist",
                        duration = 180,
                        size = 1_000,
                        source = "Dest",
                        date = 1,
                        fileKey = "fk-song",
                        available = true,
                    )
                app.library.upsert(listOf(stale))
                app.library.reload()
                val playlist = app.library.createPlaylist("List", listOf(stale.id))
                val confirmed = audioMessage(500, 100, "Song")
                platform.td.handler = { query, client ->
                    when (query.kind()) {
                        "getAuthorizationState" ->
                            client.respond(
                                query,
                                JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                            )
                        "searchChatMessages" -> {
                            val filter = query.optJSONObject("filter")?.kind().orEmpty()
                            val messages = if (filter == "searchMessagesFilterAudio") JSONArray().put(confirmed) else JSONArray()
                            client.respond(
                                query,
                                JSONObject().put("messages", messages).put("next_from_message_id", 0),
                            )
                        }
                        "getMessage" -> {
                            val messageId = query.getLong("message_id")
                            if (messageId == 100L)
                                client.respond(query, confirmed)
                            else
                                client.respond(
                                    query,
                                    JSONObject()
                                        .put("@type", "error")
                                        .put("code", 400)
                                        .put("message", "Message not found"),
                                )
                        }
                        else -> client.respondOk(query)
                    }
                }
                val report = app.repairUnavailableLibraryReport()
                assertTrue(report.relinked >= 1)
                assertEquals(0, report.unavailable)
                assertTrue(report.errors.isEmpty())
                assertEquals(
                    listOf("500:100"),
                    app.library.state.value.playlists.first { it.id == playlist }.tracks,
                )
                assertNull(app.library.state.value.byId["500:88"])
                val records = app.library.sync.records()
                val values = records.associate { it.key to JSONObject(it.value).get("v") }
                val playlistUid =
                    records.single { it.key.startsWith("playlist/") && it.key.endsWith("/order") }
                        .key.split('/')[1]
                assertEquals(
                    listOf("500:100"),
                    arrayStrings(values["playlist/$playlistUid/order"]),
                )
                assertEquals(false, values["playlist/$playlistUid/member/500:88"])
                assertEquals(true, values["playlist/$playlistUid/member/500:100"])
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun repairMarksStaleAvailableRowUnavailableWhenNoSiblingAndIsIdempotent() {
        val root = tempRoot("repair-missing")
        val platform = TempFixPlatform(root)
        try {
            withApp(root, platform) { app ->
                app.library.reload()
                app.library.source(ChatChoice(500, "Dest"), true)
                val stale =
                    Track(
                        id = "500:77",
                        chatId = 500,
                        messageId = 77,
                        fileId = 131,
                        title = "Missing",
                        artist = "Artist",
                        duration = 180,
                        size = 1_000,
                        source = "Dest",
                        date = 1,
                        fileKey = "fk-missing",
                        available = true,
                    )
                app.library.upsert(listOf(stale))
                app.library.reload()
                val playlist = app.library.createPlaylist("List", listOf(stale.id))
                platform.td.handler = { query, client ->
                    when (query.kind()) {
                        "getAuthorizationState" ->
                            client.respond(
                                query,
                                JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                            )
                        "searchChatMessages" ->
                            client.respond(
                                query,
                                JSONObject()
                                    .put("messages", JSONArray())
                                    .put("next_from_message_id", 0),
                            )
                        "getMessage" ->
                            client.respond(
                                query,
                                JSONObject()
                                    .put("@type", "error")
                                    .put("code", 400)
                                    .put("message", "Message not found"),
                            )
                        else -> client.respondOk(query)
                    }
                }
                val report = app.repairUnavailableLibraryReport()
                assertEquals(1, report.unavailable)
                assertEquals(
                    false,
                    app.library.state.value.byId.getValue(stale.id).available,
                )
                assertEquals(
                    listOf(stale.id),
                    app.library.state.value.playlists.first { it.id == playlist }.tracks,
                )
                val again = app.repairUnavailableLibraryReport()
                assertEquals(0, again.unavailable)
                assertEquals(0, again.relinked)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun playlistOpenRevalidationRelinksTemporaryRowWithoutNetworkFailure() {
        val root = tempRoot("playlist-open-repair")
        val platform = TempFixPlatform(root)
        try {
            withApp(root, platform) { app ->
                app.library.reload()
                app.library.source(ChatChoice(500, "Dest"), true)
                val stale =
                    Track(
                        id = "500:-50",
                        chatId = 500,
                        messageId = -50,
                        fileId = 140,
                        title = "Song",
                        artist = "Artist",
                        duration = 180,
                        size = 1_000,
                        source = "Dest",
                        date = 1,
                        fileKey = "fk-song",
                        available = true,
                    )
                val sibling =
                    Track(
                        id = "500:500",
                        chatId = 500,
                        messageId = 500,
                        fileId = 141,
                        title = "Song",
                        artist = "Artist",
                        duration = 180,
                        size = 1_000,
                        source = "Dest",
                        date = 2,
                        fileKey = "fk-song",
                        available = true,
                    )
                app.library.upsert(listOf(stale, sibling))
                app.library.reload()
                val playlist = app.library.createPlaylist("List", listOf(stale.id))
                platform.td.handler = { query, client ->
                    when (query.kind()) {
                        "getAuthorizationState" ->
                            client.respond(
                                query,
                                JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                            )
                        else -> client.respondOk(query)
                    }
                }
                val changed = app.revalidateUnavailable(listOf(stale))
                assertTrue(changed >= 1)
                assertEquals(
                    listOf(sibling.id),
                    app.library.state.value.playlists.first { it.id == playlist }.tracks,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun resolveNotFoundLogsDetailsAndMarksTrackUnavailableAsynchronously() {
        val root = tempRoot("resolve-missing")
        val platform = TempFixPlatform(root)
        try {
            withApp(root, platform) { app ->
                app.library.reload()
                app.library.source(ChatChoice(500, "Dest"), true)
                val stale =
                    Track(
                        id = "500:66",
                        chatId = 500,
                        messageId = 66,
                        fileId = 150,
                        title = "Missing",
                        artist = "Artist",
                        duration = 180,
                        size = 1_000,
                        source = "Dest",
                        date = 1,
                        fileKey = "fk-missing",
                        available = true,
                    )
                app.library.upsert(listOf(stale))
                app.library.reload()
                platform.td.handler = { query, client ->
                    when (query.kind()) {
                        "getAuthorizationState" ->
                            client.respond(
                                query,
                                JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                            )
                        "getMessage" ->
                            client.respond(
                                query,
                                JSONObject()
                                    .put("@type", "error")
                                    .put("code", 400)
                                    .put("message", "Message not found"),
                            )
                        else -> client.respondOk(query)
                    }
                }
                try {
                    app.resolve(stale)
                    fail("Expected TelegramException")
                } catch (_: TelegramException) {
                    // Expected: playback still receives the generic user notice upstream.
                }
                withTimeout(5_000) {
                    while (app.library.state.value.byId[stale.id]?.available != false) delay(25)
                }
                assertTrue(
                    platform.playbackErrors.any {
                        it.contains("500:66") &&
                            it.contains("chat=500") &&
                            it.contains("message=66") &&
                            it.contains("Message not found")
                    }
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }
}

private class ProgrammableTdClient : TdClient {
    private val queue = LinkedBlockingQueue<String>()
    val requests = CopyOnWriteArrayList<JSONObject>()
    val executed = CopyOnWriteArrayList<JSONObject>()
    @Volatile var handler: (JSONObject, ProgrammableTdClient) -> Unit = { query, client ->
        client.respondOk(query)
    }

    override fun createClientId() = 1

    override fun send(client: Int, request: String) {
        val obj = JSONObject(request)
        requests += obj
        handler(obj, this)
        if (obj.kind() == "getAuthorizationState")
            emit(
                JSONObject()
                    .put("@type", "updateAuthorizationState")
                    .put(
                        "authorization_state",
                        JSONObject().put("@type", "authorizationStateWaitPhoneNumber"),
                    )
            )
    }

    override fun receive(timeout: Double): String? =
        try {
            queue.poll((timeout * 1_000).toLong().coerceAtLeast(1), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            null
        }

    override fun execute(request: String): String? {
        executed += JSONObject(request)
        return null
    }

    fun respond(query: JSONObject, payload: JSONObject) {
        val response = JSONObject(payload.toString())
        response.put("@client_id", 1)
        val extra = query.optString("@extra")
        if (extra.isNotEmpty()) response.put("@extra", extra)
        queue.offer(response.toString())
    }

    fun respondOk(query: JSONObject) {
        respond(query, JSONObject().put("@type", "ok"))
    }

    fun emit(update: JSONObject) {
        val response = JSONObject(update.toString())
        response.put("@client_id", 1)
        queue.offer(response.toString())
    }
}

private class TempFixPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "temp-fix-test"
    override val systemVersion = "test"
    override val locale = Locale.ENGLISH
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = ProgrammableTdClient()
    val td get() = tdlib
    val playbackErrors = CopyOnWriteArrayList<String>()
    private val prefs = mutableMapOf<String, FixPreferences>()

    override fun preferences(name: String): Preferences =
        prefs.getOrPut(name) { FixPreferences() }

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
    override fun logPlaybackError(code: String) {
        playbackErrors += code
    }
}

private class FixPreferences : Preferences {
    private val values = mutableMapOf<String, Any?>()
    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor =
        object : Preferences.Editor {
            private val ops = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            override fun putString(key: String, value: String?) = apply {
                if (value == null) removed += key else { removed -= key; ops[key] = value }
            }
            override fun putBoolean(key: String, value: Boolean) = apply {
                removed -= key; ops[key] = value
            }
            override fun putInt(key: String, value: Int) = apply {
                removed -= key; ops[key] = value
            }
            override fun putLong(key: String, value: Long) = apply {
                removed -= key; ops[key] = value
            }
            override fun putFloat(key: String, value: Float) = apply {
                removed -= key; ops[key] = value
            }
            override fun remove(key: String) = apply {
                ops.remove(key); removed += key
            }
            override fun clear() = apply {
                ops.clear(); removed += values.keys
            }
            override fun commit(): Boolean {
                for (key in removed) values.remove(key)
                values.putAll(ops)
                return true
            }
            override fun apply() {
                commit()
            }
        }
}

private fun JSONObject.kind(): String = optString("@type")
