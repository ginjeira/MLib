package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingAdapterTest {
    private data class Fixture(
        val id: Long,
        val title: String,
        val type: JSONObject,
        val permissions: JSONObject? = null,
        val memberStatus: JSONObject? = null,
        val userBot: Boolean = false,
    )

    private class FakeTdClient : TdClient {
        val meId = 77L
        val fixtures = linkedMapOf<Long, Fixture>()
        val users = ConcurrentHashMap<Long, Boolean>()
        val requests = CopyOnWriteArrayList<String>()
        val memberLookups = ConcurrentHashMap<Long, Long>()
        val messages = ConcurrentHashMap<String, JSONObject>()
        @Volatile var requestHandler: ((JSONObject) -> JSONObject?)? = null
        @Volatile var deferDownload: ((JSONObject, FakeTdClient) -> Unit)? = null
        private val queue = ConcurrentLinkedQueue<String>()

        fun add(fixture: Fixture): Fixture {
            fixtures[fixture.id] = fixture
            return fixture
        }

        private fun chatJson(fixture: Fixture): JSONObject =
            JSONObject()
                .put("id", fixture.id)
                .put("title", fixture.title)
                .put("type", JSONObject(fixture.type.toString()))
                .apply {
                    fixture.permissions?.let { put("permissions", JSONObject(it.toString())) }
                }

        private fun error(code: Int, message: String): JSONObject =
            JSONObject().put("@type", "error").put("code", code).put("message", message)

        override fun createClientId(): Int {
            queue +=
                JSONObject()
                    .put("@type", "updateAuthorizationState")
                    .put("@client_id", 1)
                    .put(
                        "authorization_state",
                        JSONObject().put("@type", "authorizationStateReady"),
                    )
                    .toString()
            queue +=
                JSONObject()
                    .put("@type", "updateConnectionState")
                    .put("@client_id", 1)
                    .put("state", JSONObject().put("@type", "connectionStateReady"))
                    .toString()
            return 1
        }

        override fun send(client: Int, request: String) {
            val obj = JSONObject(request)
            val type = obj.optString("@type")
            requests += type
            if (type == "downloadFile") {
                val deferred = deferDownload
                if (deferred != null) {
                    deferred(obj, this)
                    return
                }
            }
            val response =
                requestHandler?.invoke(obj)
                    ?: when (type) {
                    "getMe" ->
                        JSONObject()
                            .put("@type", "user")
                            .put("id", meId)
                            .put("username", "owner")
                    "getAuthorizationState" ->
                        JSONObject().put("@type", "authorizationStateReady")
                    "getChat" -> {
                        val chatId = obj.optLong("chat_id")
                        fixtures[chatId]?.let(::chatJson)
                            ?: error(400, "CHAT_NOT_FOUND")
                    }
                    "getChatMember" -> {
                        val chatId = obj.optLong("chat_id")
                        val userId =
                            obj.optJSONObject("member_id")?.optLong("user_id") ?: 0L
                        if (userId != 0L) memberLookups[chatId] = userId
                        val status = fixtures[chatId]?.memberStatus
                        if (status == null) {
                            error(400, "CHAT_MEMBER_NOT_FOUND")
                        } else {
                            JSONObject().put("status", JSONObject(status.toString()))
                        }
                    }
                    "getUser" -> {
                        val userId = obj.optLong("user_id")
                        val bot = users[userId] == true
                        JSONObject()
                            .put("@type", "user")
                            .put("id", userId)
                            .put(
                                "type",
                                JSONObject()
                                    .put(
                                        "@type",
                                        if (bot) "userTypeBot" else "userTypeRegular",
                                    ),
                            )
                    }
                    "loadChats" -> error(404, "Not Found")
                    "getChats" ->
                        JSONObject().put(
                            "chat_ids",
                            JSONArray().apply { fixtures.keys.forEach { put(it) } },
                        )
                    "searchChatsOnServer" -> {
                        val query = obj.optString("query")
                        JSONObject().put(
                            "chat_ids",
                            JSONArray().apply {
                                fixtures.values
                                    .filter {
                                        query.isBlank() ||
                                            it.title.contains(query, ignoreCase = true)
                                    }
                                    .forEach { put(it.id) }
                            },
                        )
                    }
                    "searchPublicChat" -> error(400, "USERNAME_NOT_OCCUPIED")
                    "createPrivateChat" ->
                        JSONObject()
                            .put("id", 9999L)
                            .put("title", "Saved Messages")
                            .put(
                                "type",
                                JSONObject()
                                    .put("@type", "chatTypePrivate")
                                    .put("user_id", meId),
                            )
                    "getChatHistory" -> JSONObject().put("messages", JSONArray())
                    "getMessage" -> {
                        val key =
                            "${obj.optLong("chat_id")}:${obj.optLong("message_id")}"
                        messages[key] ?: error(400, "MESSAGE_NOT_FOUND")
                    }
                    "setOption" -> JSONObject().put("@type", "ok")
                    else -> JSONObject().put("@type", "ok")
                }
            val extra = obj.optString("@extra")
            if (extra.isNotEmpty()) response.put("@extra", extra)
            response.put("@client_id", 1)
            queue += response.toString()
            if (type == "close" || type == "logOut") {
                queue +=
                    JSONObject()
                        .put("@type", "updateAuthorizationState")
                        .put("@client_id", 1)
                        .put(
                            "authorization_state",
                            JSONObject().put("@type", "authorizationStateClosed"),
                        )
                        .toString()
            }
        }

        override fun receive(timeout: Double): String? {
            val item = queue.poll()
            if (item == null) {
                Thread.sleep(2)
                return null
            }
            return item
        }

        override fun execute(request: String): String? = null

        fun respondOk(query: JSONObject) {
            val response =
                JSONObject()
                    .put("@type", "ok")
                    .put("@client_id", 1)
            val extra = query.optString("@extra")
            if (extra.isNotEmpty()) response.put("@extra", extra)
            queue += response.toString()
        }

        fun emit(update: JSONObject) {
            val response = JSONObject(update.toString()).put("@client_id", 1)
            queue += response.toString()
        }
    }

    private class MemoryPrefs : Preferences {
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

    private class FakePlatform(override val filesDir: File, override val tdlib: TdClient) : Platform {
        override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
        override val fullOptics = false
        override val deviceModel = "test"
        override val systemVersion = "test"
        override val locale = Locale.ENGLISH
        override val releaseAbi = "test"
        override val wifi = true
        private val prefs = mutableMapOf<String, MemoryPrefs>()

        override fun preferences(name: String): Preferences = prefs.getOrPut(name) { MemoryPrefs() }
        override fun string(id: Int, vararg arguments: Any?) = "s$id"
        override fun plural(id: Int, quantity: Int, vararg arguments: Any?) = "s$id"
        override fun openDatabase(
            name: String,
            version: Int,
            create: (SqlDatabase) -> Unit,
            upgrade: (SqlDatabase, Int, Int) -> Unit,
            opened: (SqlDatabase) -> Unit,
        ): SqlDatabase {
            val db = ServerDatabase(File(filesDir, name))
            try {
                val old = db.rawQuery("PRAGMA user_version", null).use { it.moveToFirst(); it.getInt(0) }
                if (old < version) {
                    db.transaction {
                        if (old == 0) create(this) else upgrade(this, old, version)
                        execSQL("PRAGMA user_version=$version")
                    }
                }
                opened(db)
                return db
            } catch (error: Throwable) {
                db.close()
                throw error
            }
        }
        override fun databaseKey() = "test-db-key"
        override fun observeNetwork(onType: (String) -> Unit) = AutoCloseable {}
        override fun metadata(path: String, name: String) = AudioMetadata(0)
        override fun openUrl(url: String) = Unit
        override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
        override fun languageSettings(app: SpotygramApp) = Unit
        override fun startDownloads(app: SpotygramApp) = Unit
        override fun stopDownloads(app: SpotygramApp) = Unit
        override fun installer(app: SpotygramApp): UpdateInstallation = error("unused")
        override fun assetName(version: String, abi: String) = ""
        override fun logPlaybackError(code: String) = Unit
    }

    private val property = "mlib.server.data"
    private val previous = System.getProperty(property)

    @After
    fun restore() {
        if (previous == null) System.clearProperty(property)
        else System.setProperty(property, previous)
    }

    private fun typeSupergroup(id: Long, channel: Boolean): JSONObject =
        JSONObject()
            .put("@type", "chatTypeSupergroup")
            .put("supergroup_id", id)
            .put("is_channel", channel)

    private fun typeBasicGroup(id: Long): JSONObject =
        JSONObject().put("@type", "chatTypeBasicGroup").put("basic_group_id", id)

    private fun typePrivate(userId: Long): JSONObject =
        JSONObject().put("@type", "chatTypePrivate").put("user_id", userId)

    private fun statusCreator(): JSONObject =
        JSONObject().put("@type", "chatMemberStatusCreator")

    private fun statusAdmin(canPostMessages: Boolean? = null): JSONObject =
        JSONObject()
            .put("@type", "chatMemberStatusAdministrator")
            .apply {
                if (canPostMessages != null) {
                    put(
                        "rights",
                        JSONObject()
                            .put("@type", "chatAdministratorRights")
                            .put("can_post_messages", canPostMessages),
                    )
                }
            }

    private fun statusMember(): JSONObject =
        JSONObject().put("@type", "chatMemberStatusMember")

    private fun statusRestricted(isMember: Boolean): JSONObject =
        JSONObject()
            .put("@type", "chatMemberStatusRestricted")
            .put("is_member", isMember)
            .put(
                "permissions",
                JSONObject().put("can_send_basic_messages", true),
            )

    private fun statusLeft(): JSONObject =
        JSONObject().put("@type", "chatMemberStatusLeft")

    private fun permissions(canSendBasic: Boolean): JSONObject =
        JSONObject().put("can_send_basic_messages", canSendBasic)

    private fun withRuntime(
        configure: (FakeTdClient) -> Unit,
        block: suspend (RealOnboardingRuntime, FakeTdClient) -> Unit,
    ) {
        val directory = Files.createTempDirectory("mlib-onboarding-adapter").toFile()
        System.setProperty(property, directory.absolutePath)
        val tdlib = FakeTdClient()
        configure(tdlib)
        val platform = FakePlatform(directory, tdlib)
        val config = ServerConfig()
        val runtime = RealOnboardingRuntime(1L, platform, config)
        runBlocking {
            try {
                runtime.open()
                val started = runtime.startTelegram()
                assertNull(started.error)
                block(runtime, tdlib)
            } finally {
                runCatching { runtime.close() }
            }
        }
        directory.deleteRecursively()
    }

    private fun addStandardFixtures(tdlib: FakeTdClient) {
        tdlib.add(
            Fixture(
                1001L,
                "MLib Archive",
                typeSupergroup(2001L, channel = true),
                permissions = permissions(canSendBasic = false),
                memberStatus = statusCreator(),
            )
        )
        tdlib.add(
            Fixture(
                1002L,
                "Channel Admin Post",
                typeSupergroup(2002L, channel = true),
                permissions = permissions(canSendBasic = false),
                memberStatus = statusAdmin(canPostMessages = true),
            )
        )
        tdlib.add(
            Fixture(
                1003L,
                "Channel Admin Read",
                typeSupergroup(2003L, channel = true),
                memberStatus = statusAdmin(canPostMessages = false),
            )
        )
        tdlib.add(
            Fixture(
                1004L,
                "Channel Admin Missing Rights",
                typeSupergroup(2004L, channel = true),
                memberStatus = statusAdmin(canPostMessages = null),
            )
        )
        tdlib.add(
            Fixture(
                1005L,
                "Member Channel",
                typeSupergroup(2005L, channel = true),
                memberStatus = statusMember(),
            )
        )
        tdlib.add(
            Fixture(
                1006L,
                "Group Admin",
                typeSupergroup(2006L, channel = false),
                permissions = permissions(canSendBasic = false),
                memberStatus = statusAdmin(canPostMessages = null),
            )
        )
        tdlib.add(
            Fixture(
                1007L,
                "Basic Group Admin",
                typeBasicGroup(2007L),
                permissions = permissions(canSendBasic = false),
                memberStatus = statusAdmin(canPostMessages = false),
            )
        )
        tdlib.add(
            Fixture(
                1008L,
                "Group Member",
                typeSupergroup(2008L, channel = false),
                memberStatus = statusMember(),
            )
        )
        tdlib.add(
            Fixture(
                1009L,
                "Restricted Channel Not Member",
                typeSupergroup(2009L, channel = true),
                memberStatus = statusRestricted(isMember = false),
            )
        )
        tdlib.add(
            Fixture(
                1010L,
                "Restricted Group Member",
                typeSupergroup(2010L, channel = false),
                memberStatus = statusRestricted(isMember = true),
            )
        )
        tdlib.add(
            Fixture(
                1011L,
                "Membership Lookup Fails",
                typeSupergroup(2011L, channel = true),
                memberStatus = null,
            )
        )
        tdlib.add(
            Fixture(
                1012L,
                "Private Contact",
                typePrivate(3001L),
            )
        )
        tdlib.add(
            Fixture(
                1013L,
                "Private Bot",
                typePrivate(3002L),
                userBot = true,
            )
        )
        tdlib.users[3001L] = false
        tdlib.users[3002L] = true
        tdlib.add(
            Fixture(
                1014L,
                "mlib-syncxyz",
                typeSupergroup(2014L, channel = true),
                memberStatus = statusCreator(),
            )
        )
        tdlib.add(
            Fixture(
                1015L,
                "Left Channel",
                typeSupergroup(2015L, channel = true),
                memberStatus = statusLeft(),
            )
        )
    }

    @Test
    fun prepareTrackArtworkLimitsConcurrentTelegramFetchesToTwo() {
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val started = AtomicInteger()
        val tdlib = FakeTdClient()
        tdlib.deferDownload = { query, client ->
            started.incrementAndGet()
            val current = active.incrementAndGet()
            maxActive.updateAndGet { existing -> maxOf(existing, current) }
            entered.countDown()
            Thread {
                    release.await(5, TimeUnit.SECONDS)
                    active.decrementAndGet()
                    client.respondOk(query)
                }
                .apply {
                    isDaemon = true
                    start()
                }
        }
        val directory = Files.createTempDirectory("mlib-artwork-concurrency").toFile()
        System.setProperty(property, directory.absolutePath)
        val platform = FakePlatform(directory, tdlib)
        val config = ServerConfig()
        val runtime = RealOnboardingRuntime(1L, platform, config)
        runBlocking {
            try {
                runtime.open()
                runtime.startTelegram()
                val profileRoot = config.profileRoot(1)
                val image = File(profileRoot, "art/cover.png").apply {
                    parentFile.mkdirs()
                    writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
                }
                val tracks =
                    (1..3).map { index ->
                        val thumbId = 70 + index
                        val message =
                            JSONObject()
                                .put("@type", "message")
                                .put("id", index.toLong())
                                .put("chat_id", 1L)
                                .put("date", 0L)
                                .put(
                                    "content",
                                    JSONObject()
                                        .put("@type", "messageAudio")
                                        .put(
                                            "audio",
                                            JSONObject()
                                                .put(
                                                    "audio",
                                                    JSONObject()
                                                        .put("@type", "audio")
                                                        .put("id", 100 + index)
                                                        .put("title", "Track $index")
                                                        .put("performer", "Artist")
                                                        .put("duration", 10)
                                                        .put("size", 100)
                                                        .put(
                                                            "local",
                                                            JSONObject()
                                                                .put("@type", "localFile")
                                                                .put("path", "")
                                                                .put("is_downloading_completed", false),
                                                        ),
                                                )
                                                .put(
                                                    "album_cover_thumbnail",
                                                    JSONObject().put(
                                                        "file",
                                                        JSONObject()
                                                            .put("@type", "file")
                                                            .put("id", thumbId)
                                                            .put(
                                                                "local",
                                                                JSONObject()
                                                                    .put("@type", "localFile")
                                                                    .put("path", "")
                                                                    .put("is_downloading_completed", false),
                                                            ),
                                                    ),
                                                ),
                                        ),
                                )
                        runtime.app.parseTrack(message, "Source")!!
                    }
                runtime.app.library.state.value = LibraryState(tracks = tracks)
                val jobs =
                    tracks.map { track ->
                        async(Dispatchers.Default) { runtime.prepareTrackArtwork(track.id) }
                    }
                withTimeout(5_000) {
                    while (entered.count > 0L) delay(10)
                }
                delay(150)
                assertEquals(2, started.get())
                assertEquals(2, maxActive.get())
                release.countDown()
                for (index in 1..3) {
                    val thumbId = 70 + index
                    tdlib.emit(
                        JSONObject()
                            .put("@type", "updateFile")
                            .put(
                                "file",
                                JSONObject()
                                    .put("@type", "file")
                                    .put("id", thumbId)
                                    .put("size", image.length())
                                    .put(
                                        "local",
                                        JSONObject()
                                            .put("@type", "localFile")
                                            .put("path", image.path)
                                            .put("downloaded_size", image.length())
                                            .put("is_downloading_completed", true),
                                    ),
                            )
                    )
                }
                val results = withTimeout(5_000) { jobs.map { it.await() } }
                assertTrue(
                    results.all { it == ArtworkFetchResult.Ready(image.absolutePath) }
                )
                assertTrue(maxActive.get() <= 2)
            } finally {
                runCatching { runtime.close() }
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun prepareTrackArtworkCachesNoThumbnailWithoutRefetching() {
        withRuntime({ tdlib ->
            tdlib.messages["1:5"] =
                JSONObject()
                    .put("@type", "message")
                    .put("id", 5L)
                    .put("chat_id", 1L)
                    .put("date", 0L)
                    .put(
                        "content",
                        JSONObject()
                            .put("@type", "messageAudio")
                            .put(
                                "audio",
                                JSONObject().put(
                                    "audio",
                                    JSONObject()
                                        .put("@type", "audio")
                                        .put("id", 500)
                                        .put("title", "No Cover")
                                        .put("performer", "Artist")
                                        .put("duration", 10)
                                        .put("size", 100)
                                        .put(
                                            "local",
                                            JSONObject()
                                                .put("@type", "localFile")
                                                .put("path", "")
                                                .put("is_downloading_completed", false),
                                        ),
                                ),
                            ),
                    )
        }) { runtime, tdlib ->
            runtime.app.library.state.value =
                LibraryState(
                    tracks =
                        listOf(
                            Track(
                                id = "1:5",
                                chatId = 1L,
                                messageId = 5L,
                                fileId = 500,
                                title = "No Cover",
                                artist = "Artist",
                                duration = 10,
                                size = 100,
                                source = "Source",
                                date = 0L,
                            )
                        )
                )
            assertEquals(ArtworkFetchResult.NoThumbnail, runtime.prepareTrackArtwork("1:5"))
            assertEquals(ArtworkFetchResult.NoThumbnail, runtime.prepareTrackArtwork("1:5"))
            assertEquals(1, tdlib.requests.count { it == "getMessage" })
            assertEquals(
                ArtworkFetchResult.Unavailable,
                runtime.prepareTrackArtwork("missing"),
            )
        }
    }

    @Test
    fun prepareTrackArtworkDefaultsUnavailableForNonTelegramTracks() {
        withRuntime({}) { runtime, _ ->
            runtime.app.library.state.value =
                LibraryState(
                    tracks =
                        listOf(
                            Track(
                                id = "imported",
                                chatId = 0L,
                                messageId = 0L,
                                fileId = 0,
                                title = "Local",
                                artist = "Artist",
                                duration = 10,
                                size = 10,
                                source = "Device",
                                date = 0L,
                            )
                        )
                )
            assertEquals(
                ArtworkFetchResult.Unavailable,
                runtime.prepareTrackArtwork("imported"),
            )
        }
    }

    @Test
    fun inspectChatResolvesActualOwnershipAndPostingRights() {
        withRuntime(::addStandardFixtures) { runtime, tdlib ->
            val archive = runtime.inspectChat(1001L)
            assertNotNull(archive)
            assertEquals("MLib Archive", archive!!.title)
            assertEquals("channel", archive.type)
            assertTrue(archive.canPost == true)
            assertTrue(archive.isMember == true)
            assertTrue(archive.isOwnerOrAdmin == true)
            assertFalse(archive.isBot)
            assertFalse(archive.isSyncStorage)
            assertEquals(tdlib.meId, tdlib.memberLookups[1001L])

            val adminPost = runtime.inspectChat(1002L)!!
            assertEquals("channel", adminPost.type)
            assertTrue(adminPost.canPost == true)
            assertTrue(adminPost.isOwnerOrAdmin == true)

            val adminRead = runtime.inspectChat(1003L)!!
            assertFalse(adminRead.canPost == true)
            assertTrue(adminRead.isOwnerOrAdmin == true)
            assertTrue(adminRead.isMember == true)

            val adminMissingRights = runtime.inspectChat(1004L)!!
            assertFalse(adminMissingRights.canPost == true)
            assertTrue(adminMissingRights.isOwnerOrAdmin == true)

            val memberChannel = runtime.inspectChat(1005L)!!
            assertFalse(memberChannel.canPost == true)
            assertFalse(memberChannel.isOwnerOrAdmin == true)
            assertTrue(memberChannel.isMember == true)

            val groupAdmin = runtime.inspectChat(1006L)!!
            assertEquals("supergroup", groupAdmin.type)
            assertTrue(groupAdmin.canPost == true)
            assertTrue(groupAdmin.isOwnerOrAdmin == true)

            val basicGroupAdmin = runtime.inspectChat(1007L)!!
            assertEquals("group", basicGroupAdmin.type)
            assertTrue(basicGroupAdmin.canPost == true)
            assertTrue(basicGroupAdmin.isOwnerOrAdmin == true)

            val groupMember = runtime.inspectChat(1008L)!!
            assertFalse(groupMember.canPost == true)
            assertFalse(groupMember.isOwnerOrAdmin == true)
            assertTrue(groupMember.isMember == true)

            val restrictedNotMember = runtime.inspectChat(1009L)!!
            assertFalse(restrictedNotMember.isMember == true)
            assertFalse(restrictedNotMember.canPost == true)
            assertFalse(restrictedNotMember.isOwnerOrAdmin == true)

            val restrictedMember = runtime.inspectChat(1010L)!!
            assertTrue(restrictedMember.isMember == true)
            assertFalse(restrictedMember.canPost == true)
            assertFalse(restrictedMember.isOwnerOrAdmin == true)

            val lookupFailed = runtime.inspectChat(1011L)!!
            assertFalse(lookupFailed.isMember == true)
            assertFalse(lookupFailed.canPost == true)
            assertFalse(lookupFailed.isOwnerOrAdmin == true)

            val privateContact = runtime.inspectChat(1012L)!!
            assertEquals("private", privateContact.type)
            assertFalse(privateContact.isBot)
            assertTrue(privateContact.isOwnerOrAdmin == false)

            val privateBot = runtime.inspectChat(1013L)!!
            assertEquals("private", privateBot.type)
            assertTrue(privateBot.isBot)

            val sync = runtime.inspectChat(1014L)!!
            assertTrue(sync.isSyncStorage)

            val left = runtime.inspectChat(1015L)!!
            assertFalse(left.isMember == true)
            assertFalse(left.canPost == true)
        }
    }

    @Test
    fun listChatsExcludesContactsPrivateBotsMemberOnlyAndSyncStorage() {
        withRuntime(::addStandardFixtures) { runtime, _ ->
            val items = runtime.listChats("")
            val ids = items.map { it.id }.toSet()
            assertEquals(
                setOf(1001L, 1002L, 1003L, 1004L, 1006L, 1007L),
                ids,
            )
            val archive = items.first { it.id == 1001L }
            assertEquals("channel", archive.type)
            assertTrue(archive.canPost == true)
            assertTrue(archive.isMember == true)
            assertTrue(archive.isOwnerOrAdmin == true)
            assertFalse(archive.isBot)
            assertFalse(archive.isSyncStorage)
            assertFalse(items.any { it.isBot || it.isSyncStorage || it.type == "private" })
            assertFalse(items.any { it.isMember != true || it.isOwnerOrAdmin != true })
        }
    }

    @Test
    fun listChatsQueryReturnsOwnedArchiveChannel() {
        withRuntime(::addStandardFixtures) { runtime, _ ->
            val items = runtime.listChats("MLib Archive")
            assertEquals(listOf(1001L), items.map { it.id })
            assertEquals("MLib Archive", items.single().title)
            assertTrue(items.single().canPost == true)
            assertTrue(items.single().isOwnerOrAdmin == true)
        }
    }
}
