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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramOriginDeletionTest {
    private fun message(vararg fields: Pair<String, Any?>): JSONObject =
        json("message", "id" to 10L, "chat_id" to 99L, *fields)

    private fun channelOrigin(chatId: Long, messageId: Long): JSONObject =
        json(
            "messageOriginChannel",
            "chat_id" to chatId,
            "message_id" to messageId,
        )

    @Test
    fun extractsForwardOriginsFromTdlibAndLegacyFields() {
        val chatId = -1_000_000_123_456L
        assertEquals(
            TelegramOriginLink(chatId = chatId, messageId = 44L),
            extractTelegramOrigin(message("forward_origin" to channelOrigin(chatId, 44L))),
        )
        assertEquals(
            TelegramOriginLink(chatId = chatId, messageId = 45L),
            extractTelegramOrigin(
                message(
                    "forward_info" to
                        json("messageForwardInfo", "origin" to channelOrigin(chatId, 45L))
                )
            ),
        )
        assertEquals(
            TelegramOriginLink(chatId = -1_000_000_555L, messageId = 46L),
            extractTelegramOrigin(
                message(
                    "forward_origin" to
                        json(
                            "messageOriginChat",
                            "sender_chat_id" to -1_000_000_555L,
                            "message_id" to 46L,
                        )
                )
            ),
        )
        assertEquals(
            TelegramOriginLink(chatId = -1_000_000_777L, messageId = 47L),
            extractTelegramOrigin(
                message(
                    "forward_from_chat" to JSONObject().put("id", -1_000_000_777L),
                    "forward_from_message_id" to 47L,
                )
            ),
        )
    }

    @Test
    fun skipsUsersHiddenSendersAndMissingMessageIds() {
        assertNull(
            extractTelegramOrigin(
                message(
                    "forward_origin" to
                        json("messageOriginUser", "sender_user_id" to 123L)
                )
            )
        )
        assertNull(
            extractTelegramOrigin(
                message(
                    "forward_origin" to
                        json("messageOriginHiddenUser", "sender_name" to "Hidden")
                )
            )
        )
        assertNull(
            extractTelegramOrigin(
                message(
                    "forward_origin" to
                        json(
                            "messageOriginChannel",
                            "chat_id" to -1_000_000_123L,
                            "message_id" to 0L,
                        )
                )
            )
        )
        // A user forward origin still allows a caption source link fallback.
        val withLink =
            message(
                "forward_origin" to json("messageOriginUser", "sender_user_id" to 123L),
                "content" to
                    json(
                        "messagePhoto",
                        "caption" to
                            json(
                                "formattedText",
                                "text" to "Source: https://t.me/c/123456/789?single",
                                "entities" to JSONArray(),
                            ),
                    ),
            )
        assertEquals(
            TelegramOriginLink(chatId = -1_000_000_123_456L, messageId = 789L),
            extractTelegramOrigin(withLink),
        )
    }

    @Test
    fun parsesInternalLinksUsernameLinksAndTextUrlEntities() {
        val textMessage =
            message(
                "content" to
                    json(
                        "messageText",
                        "text" to
                            json(
                                "formattedText",
                                "text" to "open t.me/c/123456/789",
                                "entities" to JSONArray(),
                            ),
                    )
            )
        assertEquals(
            TelegramOriginLink(chatId = -1_000_000_123_456L, messageId = 789L),
            extractTelegramOrigin(textMessage),
        )

        val entityMessage =
            message(
                "content" to
                    json(
                        "messageAudio",
                        "caption" to
                            json(
                                "formattedText",
                                "text" to "Listen here",
                                "entities" to
                                    JSONArray().put(
                                        json(
                                            "textEntity",
                                            "offset" to 0,
                                            "length" to 11,
                                            "type" to
                                                json(
                                                    "textEntityTypeTextUrl",
                                                    "url" to "https://t.me/MusicChannel/42",
                                                ),
                                        )
                                    ),
                            ),
                    )
            )
        assertEquals(
            TelegramOriginLink(username = "MusicChannel", messageId = 42L),
            extractTelegramOrigin(entityMessage),
        )

        val newMessageText =
            message(
                "content" to
                    json(
                        "messageText",
                        "messageText" to "https://t.me/MusicChannel/43",
                    )
            )
        assertEquals(
            TelegramOriginLink(username = "MusicChannel", messageId = 43L),
            extractTelegramOrigin(newMessageText),
        )
    }

    @Test
    fun neverReturnsMcataBotChatAsOrigin() {
        val botChat = 99L
        assertNull(
            extractTelegramOrigin(
                message("forward_origin" to channelOrigin(botChat, 12L)),
                botChatId = botChat,
            )
        )
        val internalChat = -1_000_000_123_456L
        assertNull(
            extractTelegramOrigin(
                message(
                    "content" to
                        json(
                            "messageText",
                            "text" to
                                json(
                                    "formattedText",
                                    "text" to "https://t.me/c/123456/789",
                                    "entities" to JSONArray(),
                                ),
                        )
                ),
                botChatId = internalChat,
            )
        )
    }

    @Test
    fun resolvesUsernameOriginWithoutReturningBotChat() = runBlocking {
        val root = Files.createTempDirectory("mlib-origin-resolve").toFile()
        val platform = OriginTestPlatform(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(
                            query,
                            json("authorizationStateWaitPhoneNumber"),
                        )
                    "searchPublicChat" -> {
                        when (query.optString("username")) {
                            "MusicChannel" ->
                                client.respond(
                                    query,
                                    json("chat", "id" to -1_000_000_444_555L, "title" to "Music"),
                                )
                            "MusicsHuntersbot" ->
                                client.respond(
                                    query,
                                    json("chat", "id" to 99L, "title" to "Bot"),
                                )
                            else ->
                                client.respondError(query, 400, "USERNAME_NOT_OCCUPIED")
                        }
                    }
                    else -> client.respondOk(query)
                }
            }
            val telegram = Telegram(platform, scope) {}
            telegram.start()
            withTimeout(5_000) { telegram.auth.first { it.type != "starting" } }

            assertEquals(
                TelegramOriginLink(chatId = -1_000_000_444_555L, messageId = 42L),
                telegram.resolveOriginLink(
                    TelegramOriginLink(username = "MusicChannel", messageId = 42L),
                    botChatId = 99L,
                ),
            )
            assertNull(
                telegram.resolveOriginLink(
                    TelegramOriginLink(username = "MusicsHuntersbot", messageId = 42L),
                    botChatId = 99L,
                )
            )
            assertNull(
                telegram.resolveOriginLink(
                    TelegramOriginLink(username = "MissingChannel", messageId = 42L),
                    botChatId = 99L,
                )
            )
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun deletionGroupingChunksAndOutcomeClassification() {
        assertEquals(
            listOf(listOf(1L, 2L), listOf(3L)),
            TelegramDeletionRules.chunkMessageIds(listOf(1L, 2L, 1L, -4L, 0L, 3L), chunkSize = 2),
        )
        val targets =
            mapOf(
                10L to (1L..205L).toList(),
                20L to listOf(7L, 7L, 0L),
                0L to listOf(1L),
                30L to emptyList(),
            )
        val batches = TelegramDeletionRules.groupTargets(targets)
        assertTrue(batches.filter { it.first == 10L }.all { it.second.size <= 100 })
        assertEquals(3, batches.count { it.first == 10L })
        assertEquals(205L, batches.filter { it.first == 10L }.sumOf { it.second.size.toLong() })
        assertEquals(listOf(20L to listOf(7L)), batches.filter { it.first == 20L })
        assertTrue(batches.none { it.first == 0L || it.first == 30L })

        assertEquals(
            TelegramDeleteOutcome.ALREADY_GONE,
            TelegramDeletionRules.classifyError(400, "MESSAGE_ID_INVALID"),
        )
        assertEquals(
            TelegramDeleteOutcome.ALREADY_GONE,
            TelegramDeletionRules.classifyError(400, "Message not found"),
        )
        assertEquals(
            TelegramDeleteOutcome.ALREADY_GONE,
            TelegramDeletionRules.classifyError(400, "MESSAGE_NOT_FOUND"),
        )
        for (
            (code, message) in
                listOf(
                    400 to "CHAT_NOT_FOUND",
                    404 to "CHAT_NOT_FOUND",
                    400 to "PEER_ID_INVALID",
                    400 to "CHAT_INVALID",
                    400 to "FILE_ID_INVALID",
                    400 to "FILE_REFERENCE_EXPIRED",
                    401 to "AUTH_KEY_UNREGISTERED",
                )
        ) {
            assertEquals(
                "$code $message",
                TelegramDeleteOutcome.FAILED_OTHER,
                TelegramDeletionRules.classifyError(code, message),
            )
        }
        assertEquals(
            TelegramDeleteOutcome.FAILED_PERMISSION,
            TelegramDeletionRules.classifyError(403, "CHAT_ADMIN_REQUIRED"),
        )
        assertEquals(
            TelegramDeleteOutcome.FAILED_PERMISSION,
            TelegramDeletionRules.classifyError(400, "MESSAGE_DELETE_FORBIDDEN"),
        )
        assertEquals(
            TelegramDeleteOutcome.FAILED_PERMISSION,
            TelegramDeletionRules.classifyError(400, "Message can't be deleted"),
        )
        assertEquals(
            TelegramDeleteOutcome.FAILED_FLOOD,
            TelegramDeletionRules.classifyError(429, "FLOOD_WAIT_12"),
        )
        assertEquals(
            TelegramDeleteOutcome.FAILED_OFFLINE,
            TelegramDeletionRules.classifyError(408, "Request timed out"),
        )
        assertEquals(
            TelegramDeleteOutcome.FAILED_OTHER,
            TelegramDeletionRules.classifyError(500, "Internal error"),
        )
        assertTrue(TelegramDeletionRules.isProtectedChat(0L, emptySet(), 0L))
        assertTrue(TelegramDeletionRules.isProtectedChat(5L, setOf(5L), 99L))
        assertTrue(TelegramDeletionRules.isProtectedChat(99L, emptySet(), 99L))
        assertFalse(TelegramDeletionRules.isProtectedChat(5L, emptySet(), 99L))
    }

    @Test
    fun deleteMessagesResolvesBotChatWhenPreferenceMissing() = runBlocking {
        val root = Files.createTempDirectory("mlib-delete-bot-resolve").toFile()
        val platform = OriginTestPlatform(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(query, json("authorizationStateWaitPhoneNumber"))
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
                    "getMessageProperties" ->
                        client.respond(
                            query,
                            json("messageProperties", "can_be_deleted" to true),
                        )
                    else -> client.respondOk(query)
                }
            }
            val telegram = Telegram(platform, scope) {}
            telegram.start()
            withTimeout(5_000) { telegram.auth.first { it.type != "starting" } }
            telegram.storageChats.add(900L)
            assertEquals(0L, platform.preferences("settings").getLong(MUSIC_BOT_CHAT_ID_KEY, 0L))

            val outcomes =
                telegram.deleteMessagesConfirmed(
                    mapOf(
                        500L to listOf(1L),
                        99L to listOf(2L),
                        900L to listOf(3L),
                    )
                )
            assertEquals(TelegramDeleteOutcome.DELETED, outcomes[500L to 1L])
            assertEquals(TelegramDeleteOutcome.FAILED_PERMISSION, outcomes[99L to 2L])
            assertEquals(TelegramDeleteOutcome.FAILED_PERMISSION, outcomes[900L to 3L])
            assertEquals(99L, platform.preferences("settings").getLong(MUSIC_BOT_CHAT_ID_KEY, 0L))
            val deleteRequests = platform.td.requests.filter { it.kind() == "deleteMessages" }
            assertTrue(deleteRequests.none { it.getLong("chat_id") in setOf(99L, 900L) })
            assertEquals(1, deleteRequests.count { it.getLong("chat_id") == 500L })
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun deletionPreflightsResolvesBatchAndProtectsStorageAndBotChats() = runBlocking {
        val root = Files.createTempDirectory("mlib-delete-api").toFile()
        val platform = OriginTestPlatform(root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(query, json("authorizationStateWaitPhoneNumber"))
                    "getMessageProperties" -> {
                        val id = query.getLong("message_id")
                        when (id) {
                            3L -> client.respond(
                                query,
                                json("messageProperties", "can_be_deleted" to false),
                            )
                            4L -> client.respondError(query, 400, "Message not found")
                            else -> client.respond(
                                query,
                                json("messageProperties", "can_be_deleted" to true),
                            )
                        }
                    }
                    "deleteMessages" -> {
                        val chat = query.getLong("chat_id")
                        val ids = query.getJSONArray("message_ids")
                        val list = (0 until ids.length()).map { ids.getLong(it) }
                        if (chat == 500L && list.contains(2L)) {
                            client.respondError(query, 400, "MESSAGE_ID_INVALID")
                        } else if (chat == 600L) {
                            client.respondError(query, 429, "FLOOD_WAIT_5")
                        } else {
                            client.respondOk(query)
                        }
                    }
                    else -> client.respondOk(query)
                }
            }
            val telegram = Telegram(platform, scope) {}
            telegram.start()
            withTimeout(5_000) { telegram.auth.first { it.type != "starting" } }
            telegram.storageChats.add(900L)
            platform.preferences("settings").edit().putLong(MUSIC_BOT_CHAT_ID_KEY, 99L).apply()

            val outcomes =
                telegram.deleteMessagesConfirmed(
                    mapOf(
                        500L to listOf(1L, 2L, 3L, 4L),
                        600L to listOf(1L),
                        900L to listOf(1L),
                        99L to listOf(1L),
                    )
                )
            assertEquals(TelegramDeleteOutcome.DELETED, outcomes[500L to 1L])
            assertEquals(TelegramDeleteOutcome.ALREADY_GONE, outcomes[500L to 2L])
            assertEquals(TelegramDeleteOutcome.FAILED_PERMISSION, outcomes[500L to 3L])
            assertEquals(TelegramDeleteOutcome.ALREADY_GONE, outcomes[500L to 4L])
            assertEquals(TelegramDeleteOutcome.FAILED_FLOOD, outcomes[600L to 1L])
            assertEquals(TelegramDeleteOutcome.FAILED_PERMISSION, outcomes[900L to 1L])
            assertEquals(TelegramDeleteOutcome.FAILED_PERMISSION, outcomes[99L to 1L])

            val deleteRequests = platform.td.requests.filter { it.kind() == "deleteMessages" }
            assertTrue(deleteRequests.none { it.getLong("chat_id") == 900L })
            assertTrue(deleteRequests.none { it.getLong("chat_id") == 99L })
            assertEquals(1, deleteRequests.count { it.getLong("chat_id") == 600L })
            assertTrue(deleteRequests.filter { it.getLong("chat_id") == 500L }.all { it.optBoolean("revoke") })
            // Individual fallback retried ids 1 and 2 after the batch error.
            assertTrue(
                deleteRequests.any {
                    it.getLong("chat_id") == 500L &&
                        it.getJSONArray("message_ids").length() == 1 &&
                        it.getJSONArray("message_ids").getLong(0) == 1L
                }
            )
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun removeOwnProfileAudioHandlesOwnAbsentAndForeignProfiles() {
        val root = Files.createTempDirectory("mlib-profile-remove").toFile()
        val platform = OriginTestPlatform(root)
        try {
            var removeError: Pair<Int, String>? = null
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(query, json("authorizationStateWaitPhoneNumber"))
                    "getMe" ->
                        client.respond(
                            query,
                            json(
                                "user",
                                "id" to 123L,
                                "type" to json("userTypeRegular"),
                                "first_name" to "Own",
                            ),
                        )
                    "getRemoteFile" ->
                        client.respond(query, json("file", "id" to 555))
                    "removeProfileAudio" -> {
                        val error = removeError
                        if (error != null) client.respondError(query, error.first, error.second)
                        else client.respondOk(query)
                    }
                    else -> client.respondOk(query)
                }
            }
            withOriginApp(root, platform) { app ->
                val key = "unique-profile-key"
                val own =
                    Track(
                        id = profileTrackId(123L, key),
                        chatId = 0,
                        messageId = 0,
                        fileId = 0,
                        title = "Own Song",
                        artist = "Me",
                        duration = 120,
                        size = 1_000,
                        source = "Own",
                        date = 1,
                        available = false,
                        fileKey = key,
                        remoteId = "remote-key",
                        profileUserId = 123L,
                        profilePosition = 0,
                    )
                assertEquals(
                    TelegramDeleteOutcome.DELETED,
                    app.profiles.removeOwnProfileAudioFromLibrary(own),
                )
                val remove = platform.td.requests.first { it.kind() == "removeProfileAudio" }
                assertEquals(555, remove.getInt("file_id"))
                assertTrue(platform.td.requests.none { it.kind() == "deleteMessages" })

                removeError = 404 to "PROFILE_AUDIO_NOT_FOUND"
                assertEquals(
                    TelegramDeleteOutcome.ALREADY_GONE,
                    app.profiles.removeOwnProfileAudioFromLibrary(own),
                )

                for (
                    (code, message) in
                        listOf(
                            400 to "FILE_ID_INVALID",
                            400 to "CHAR_INVALID",
                            400 to "FILE_REFERENCE_EXPIRED",
                            404 to "CHAT_NOT_FOUND",
                        )
                ) {
                    removeError = code to message
                    assertEquals(
                        "$code $message",
                        TelegramDeleteOutcome.FAILED_OTHER,
                        app.profiles.removeOwnProfileAudioFromLibrary(own),
                    )
                }

                val before = platform.td.requests.size
                val foreign = own.copy(
                    id = profileTrackId(999L, key),
                    profileUserId = 999L,
                    remoteId = "foreign-remote",
                )
                assertEquals(
                    TelegramDeleteOutcome.FAILED_PERMISSION,
                    app.profiles.removeOwnProfileAudioFromLibrary(foreign),
                )
                assertTrue(
                    platform.td.requests.drop(before).none {
                        it.kind() == "getRemoteFile" || it.kind() == "removeProfileAudio"
                    }
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun acquisitionAttachesResolvedSourceOriginAndIgnoresBotOrigin() {
        val root = Files.createTempDirectory("mlib-origin-acquisition").toFile()
        val platform = OriginTestPlatform(root)
        try {
            fun audioMessage(
                chatId: Long,
                messageId: Long,
                title: String,
                origin: JSONObject? = null,
                captionUrl: String? = null,
            ): JSONObject {
                val file =
                    JSONObject()
                        .put("id", messageId.toInt() + 1_000)
                        .put("size", 1_000L)
                        .put("remote", JSONObject().put("id", "r-$title").put("unique_id", "fk-$title"))
                        .put("local", JSONObject().put("is_downloading_completed", false))
                val audio =
                    JSONObject()
                        .put("duration", 180)
                        .put("title", title)
                        .put("performer", "Artist")
                        .put("file_name", "$title.mp3")
                        .put("mime_type", "audio/mpeg")
                        .put("audio", file)
                val content =
                    JSONObject()
                        .put("@type", "messageAudio")
                        .put("audio", audio)
                if (captionUrl != null) {
                    content.put(
                        "caption",
                        json(
                            "formattedText",
                            "text" to "Source",
                            "entities" to
                                JSONArray().put(
                                    json(
                                        "textEntity",
                                        "offset" to 0,
                                        "length" to 6,
                                        "type" to
                                            json("textEntityTypeTextUrl", "url" to captionUrl),
                                    )
                                ),
                        ),
                    )
                }
                return JSONObject()
                    .put("@type", "message")
                    .put("id", messageId)
                    .put("chat_id", chatId)
                    .put("date", 1_000L + messageId)
                    .put("content", content)
                    .apply { if (origin != null) put("forward_origin", origin) }
            }

            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(query, json("authorizationStateWaitPhoneNumber"))
                    "searchPublicChat" -> {
                        if (query.optString("username") == "OriginChannel")
                            client.respond(
                                query,
                                json("chat", "id" to -1_000_000_444_555L, "title" to "Origin"),
                            )
                        else client.respondError(query, 400, "USERNAME_NOT_OCCUPIED")
                    }
                    "forwardMessages" -> {
                        val sourceId = query.getJSONArray("message_ids").getLong(0)
                        val tempId = 100_000L + sourceId
                        val pending = audioMessage(500, tempId, "Temp $sourceId")
                            .put("sending_state", json("messageSendingStatePending"))
                        client.respond(
                            query,
                            JSONObject().put("messages", JSONArray().put(pending)),
                        )
                        val final =
                            if (sourceId == 1L) {
                                audioMessage(500, 5_001L, "Resolved")
                            } else {
                                audioMessage(500, 5_002L, "BotOrigin")
                            }
                        client.emit(
                            json(
                                "updateMessageSendSucceeded",
                                "old_message_id" to tempId,
                                "message" to final,
                            )
                        )
                    }
                    else -> client.respondOk(query)
                }
            }
            withOriginApp(root, platform) { app ->
                app.library.source(ChatChoice(500, "Dest"), true)
                app.library.reload()
                val session =
                    SearchSession(
                        search =
                            AcquisitionSearch(
                                id = "search",
                                query = "Query",
                                contentType = AcquisitionContentType.PLAYLIST,
                                provider = AcquisitionProvider.DEEZER,
                                results = listOf(AcquisitionOption(1, "Option (2 tracks)")),
                                expiresAt = Long.MAX_VALUE,
                            ),
                        botChatId = 99L,
                        resultMessageId = 10L,
                    )
                val first =
                    audioMessage(
                        99,
                        1,
                        "Resolved",
                        captionUrl = "https://t.me/OriginChannel/42",
                    )
                val second =
                    audioMessage(
                        99,
                        2,
                        "BotOrigin",
                        origin = channelOrigin(99L, 7L),
                    )
                val collection =
                    AudioCollection(
                        messages = listOf(first, second),
                        completionReason = AcquisitionCompletionReason.EXPECTED_COUNT,
                        botFinished = true,
                        lastObservedMessageId = 2L,
                    )
                val result =
                    runBlocking {
                        app.acquisition.deliverCollectedAudio(
                            session = session,
                            option = AcquisitionOption(1, "Option (2 tracks)"),
                            collection = collection,
                            destinationChatId = 500L,
                            destinationTitle = "Dest",
                            batchTracks = emptyList(),
                            dedupDestinationOnly = true,
                        )
                    }
                val resolved = result.tracks.first { it.id == "500:5001" }
                assertEquals(-1_000_000_444_555L, resolved.originChatId)
                assertEquals(42L, resolved.originMessageId)
                val botOrigin = result.tracks.first { it.id == "500:5002" }
                assertEquals(0L, botOrigin.originChatId)
                assertEquals(0L, botOrigin.originMessageId)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun acquisitionEnrichesBatchDuplicateOriginWithoutDroppingFinalRow() {
        val root = Files.createTempDirectory("mlib-origin-batch").toFile()
        val platform = OriginTestPlatform(root)
        try {
            fun audioMessage(
                chatId: Long,
                messageId: Long,
                title: String,
                captionUrl: String? = null,
            ): JSONObject {
                val file =
                    JSONObject()
                        .put("id", messageId.toInt() + 1_000)
                        .put("size", 1_000L)
                        .put(
                            "remote",
                            JSONObject().put("id", "r-$messageId").put("unique_id", "fk-$title"),
                        )
                        .put("local", JSONObject().put("is_downloading_completed", false))
                val audio =
                    JSONObject()
                        .put("duration", 180)
                        .put("title", title)
                        .put("performer", "Artist")
                        .put("file_name", "$title.mp3")
                        .put("mime_type", "audio/mpeg")
                        .put("audio", file)
                val content =
                    JSONObject().put("@type", "messageAudio").put("audio", audio)
                if (captionUrl != null) {
                    content.put(
                        "caption",
                        json(
                            "formattedText",
                            "text" to "Source",
                            "entities" to
                                JSONArray().put(
                                    json(
                                        "textEntity",
                                        "offset" to 0,
                                        "length" to 6,
                                        "type" to
                                            json("textEntityTypeTextUrl", "url" to captionUrl),
                                    )
                                ),
                        ),
                    )
                }
                return JSONObject()
                    .put("@type", "message")
                    .put("id", messageId)
                    .put("chat_id", chatId)
                    .put("date", 1_000L + messageId)
                    .put("content", content)
            }

            val originChat = -1_000_000_444_555L
            platform.td.handler = { query, client ->
                when (query.kind()) {
                    "getAuthorizationState" ->
                        client.respond(query, json("authorizationStateWaitPhoneNumber"))
                    "searchPublicChat" -> {
                        if (query.optString("username") == "OriginChannel") {
                            client.respond(
                                query,
                                json("chat", "id" to originChat, "title" to "Origin"),
                            )
                        } else {
                            client.respondError(query, 400, "USERNAME_NOT_OCCUPIED")
                        }
                    }
                    "forwardMessages" -> {
                        val sourceId = query.getJSONArray("message_ids").getLong(0)
                        val tempId = 100_000L + sourceId
                        val pending =
                            audioMessage(500, tempId, "Song")
                                .put("sending_state", json("messageSendingStatePending"))
                        client.respond(
                            query,
                            JSONObject().put("messages", JSONArray().put(pending)),
                        )
                        val final = audioMessage(500, 5_001L, "Song")
                        client.emit(
                            json(
                                "updateMessageSendSucceeded",
                                "old_message_id" to tempId,
                                "message" to final,
                            )
                        )
                    }
                    else -> client.respondOk(query)
                }
            }
            withOriginApp(root, platform) { app ->
                app.library.source(ChatChoice(500, "Dest"), true)
                app.library.reload()
                val session =
                    SearchSession(
                        search =
                            AcquisitionSearch(
                                id = "search",
                                query = "Query",
                                contentType = AcquisitionContentType.PLAYLIST,
                                provider = AcquisitionProvider.DEEZER,
                                results = listOf(AcquisitionOption(1, "Option")),
                                expiresAt = Long.MAX_VALUE,
                            ),
                        botChatId = 99L,
                        resultMessageId = 10L,
                    )
                val first =
                    runBlocking {
                        app.acquisition.deliverCollectedAudio(
                            session = session,
                            option = AcquisitionOption(1, "Option"),
                            collection =
                                AudioCollection(
                                    messages = listOf(audioMessage(99, 1, "Song")),
                                    completionReason = AcquisitionCompletionReason.EXPECTED_COUNT,
                                    botFinished = true,
                                    lastObservedMessageId = 1L,
                                ),
                            destinationChatId = 500L,
                            destinationTitle = "Dest",
                            batchTracks = emptyList(),
                            dedupDestinationOnly = true,
                        )
                    }
                assertEquals(1, first.tracks.size)
                assertEquals(0L, first.tracks.single().originChatId)
                assertEquals(setOf(first.tracks.single().id), first.importedIds)

                val batch = first.tracks.toMutableList()
                val second =
                    runBlocking {
                        app.acquisition.deliverCollectedAudio(
                            session = session,
                            option = AcquisitionOption(2, "Option 2"),
                            collection =
                                AudioCollection(
                                    messages =
                                        listOf(
                                            audioMessage(
                                                99,
                                                2,
                                                "Song",
                                                captionUrl = "https://t.me/OriginChannel/42",
                                            )
                                        ),
                                    completionReason = AcquisitionCompletionReason.EXPECTED_COUNT,
                                    botFinished = true,
                                    lastObservedMessageId = 2L,
                                ),
                            destinationChatId = 500L,
                            destinationTitle = "Dest",
                            batchTracks = batch,
                            dedupDestinationOnly = true,
                        )
                    }
                assertEquals(listOf(first.tracks.single().id), second.tracks.map { it.id })
                assertEquals(originChat, second.tracks.single().originChatId)
                assertEquals(42L, second.tracks.single().originMessageId)
                assertEquals(originChat, batch.single().originChatId)
                assertEquals(42L, batch.single().originMessageId)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun withOriginApp(
        root: File,
        platform: OriginTestPlatform,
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
}

private class OriginTdClient : TdClient {
    private val queue = LinkedBlockingQueue<String>()
    val requests = CopyOnWriteArrayList<JSONObject>()
    @Volatile var handler: (JSONObject, OriginTdClient) -> Unit = { query, client ->
        client.respondOk(query)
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

private class OriginTestPlatform(override val filesDir: File) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "origin-test"
    override val systemVersion = "test"
    override val locale = Locale.ENGLISH
    override val releaseAbi = "x86_64"
    override val wifi = true
    override val tdlib = OriginTdClient()
    val td get() = tdlib
    private val prefs = mutableMapOf<String, OriginPreferences>()

    override fun preferences(name: String): Preferences =
        prefs.getOrPut(name) { OriginPreferences() }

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
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class OriginPreferences : Preferences {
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
