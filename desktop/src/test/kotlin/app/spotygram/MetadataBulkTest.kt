package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataBulkTest {
    @Test
    fun previewsAndAppliesOnlyMissingFieldsFromAlbum(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-bulk-album").toFile()
        val library = bulkLibrary(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val empty = track("1:10", 10)
            val known = track("1:11", 11, year = 1999, genre = "Rock")
            library.upsert(listOf(empty, known))
            library.createOrUpdateAlbum("Album", "Artist", listOf(empty.id), year = "1985", genre = "Pop")
            library.reload()

            val preview = library.previewMissingMetadata()
            assertEquals(listOf(empty.id), preview.candidates.map { it.trackId })
            val candidate = preview.candidates.single()
            assertEquals(1985, candidate.year)
            assertEquals("ALBUM", candidate.yearSource)
            assertEquals("Pop", candidate.genre)
            assertEquals("ALBUM", candidate.genreSource)
            assertEquals(1, preview.yearCount)
            assertEquals(1, preview.genreCount)
            assertEquals(0, preview.lockedSkipped)
            assertEquals(empty.id, preview.examples.single().trackId)

            // The preview must be read-only.
            val untouched = library.state.value.tracks.single { it.id == empty.id }
            assertEquals(0, untouched.year)
            assertEquals("", untouched.genre)

            assertEquals(2, library.applyMissingMetadata(preview))
            val filled = library.state.value.tracks.single { it.id == empty.id }
            assertEquals(1985, filled.year)
            assertEquals("ALBUM", filled.yearSource)
            assertEquals("Pop", filled.genre)
            assertEquals("ALBUM", filled.genreSource)
            val preserved = library.state.value.tracks.single { it.id == known.id }
            assertEquals(1999, preserved.year)
            assertEquals("Rock", preserved.genre)

            val descriptor = library.sync.records().single { it.key == "track/${empty.id}" }
            val value = JSONObject(descriptor.value).getJSONObject("v")
            assertEquals("ALBUM", value.getString("year_source"))
            assertEquals("ALBUM", value.getString("genre_source"))
        } finally {
            library.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            val job =
                db.rawQuery("SELECT kind,status,applied_count FROM metadata_jobs", null).use { c ->
                    assertTrue(c.moveToFirst())
                    Triple(c.getString(0), c.getString(1), c.getInt(2))
                }
            assertEquals("fill_missing", job.first)
            assertEquals("DONE", job.second)
            assertEquals(2, job.third)
            val changes =
                db.rawQuery("SELECT field,new_source FROM metadata_changes ORDER BY field", null)
                    .use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
                    }
            assertEquals(listOf("genre" to "ALBUM", "year" to "ALBUM"), changes)
        }
        root.deleteRecursively()
    }

    @Test
    fun lockedFieldsAreSkippedButUnlockedPeerFieldStillFills(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-bulk-locked").toFile()
        val library = bulkLibrary(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val locked = track("1:10", 10, yearLocked = true)
            library.upsert(listOf(locked))
            library.createOrUpdateAlbum("Album", "Artist", listOf(locked.id), year = "1985", genre = "Pop")
            library.reload()

            val preview = library.previewMissingMetadata()
            assertEquals(1, preview.lockedSkipped)
            val candidate = preview.candidates.single()
            assertEquals(0, candidate.year)
            assertEquals("", candidate.yearSource)
            assertEquals("Pop", candidate.genre)
            assertEquals("ALBUM", candidate.genreSource)

            assertEquals(1, library.applyMissingMetadata(preview))
            val result = library.state.value.tracks.single { it.id == locked.id }
            assertEquals(0, result.year)
            assertEquals("", result.yearSource)
            assertTrue(result.yearLocked)
            assertEquals("Pop", result.genre)
            assertEquals("ALBUM", result.genreSource)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun localTagsTakePriorityOverAlbumFallback(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-bulk-tags").toFile()
        val library = bulkLibrary(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val audio = File(root, "tagged.mp3")
            audio.writeBytes(
                id3(3, textFrame("TYER", "1975", version = 3), textFrame("TCON", "Funk", version = 3))
            )
            val tagged =
                track("1:10", 10, size = audio.length(), path = audio.absolutePath)
            library.upsert(listOf(tagged))
            library.createOrUpdateAlbum("Album", "Artist", listOf(tagged.id), year = "1985", genre = "Pop")
            library.reload()

            val preview = library.previewMissingMetadata()
            val candidate = preview.candidates.single()
            assertEquals(1975, candidate.year)
            assertEquals("TAG", candidate.yearSource)
            assertEquals("Funk", candidate.genre)
            assertEquals("TAG", candidate.genreSource)

            assertEquals(2, library.applyMissingMetadata(preview))
            val filled = library.state.value.tracks.single { it.id == tagged.id }
            assertEquals(1975, filled.year)
            assertEquals("TAG", filled.yearSource)
            assertEquals("Funk", filled.genre)
            assertEquals("TAG", filled.genreSource)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun platformMetadataFillsMp4LikeLocalFileBeforeTagReaderAndAlbum(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-bulk-platform").toFile()
        val calls = mutableListOf<String>()
        val library =
            bulkLibrary(root) { path, _ ->
                calls += path
                if (path.endsWith(".m4a")) {
                    AudioMetadata(
                        180_000,
                        title = "Song",
                        artist = "Daft Punk",
                        album = "Discovery",
                        year = "2003-05-12",
                        genre = "House",
                    )
                } else AudioMetadata(0)
            }
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val audio = File(root, "local.m4a")
            // MP4/M4A container marker: the ID3/FLAC tag reader cannot parse this.
            audio.writeBytes(
                byteArrayOf(0, 0, 0, 0x18) +
                    "ftypM4A ".toByteArray(Charsets.ISO_8859_1)
            )
            val local =
                track("1:10", 10, size = audio.length(), path = audio.absolutePath)
            library.upsert(listOf(local))
            library.createOrUpdateAlbum(
                "Discovery",
                "Daft Punk",
                listOf(local.id),
                year = "1985",
                genre = "Pop",
            )
            library.reload()

            val preview = library.previewMissingMetadata()
            val candidate = preview.candidates.single()
            assertEquals(2003, candidate.year)
            assertEquals("TAG", candidate.yearSource)
            assertEquals("House", candidate.genre)
            assertEquals("TAG", candidate.genreSource)
            assertTrue(calls.any { it == audio.absolutePath })

            assertEquals(2, library.applyMissingMetadata(preview))
            val filled = library.state.value.tracks.single { it.id == local.id }
            assertEquals(2003, filled.year)
            assertEquals("TAG", filled.yearSource)
            assertEquals("House", filled.genre)
            assertEquals("TAG", filled.genreSource)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun undoRestoresUntouchedFieldsAndKeepsLaterEdits(): Unit = runBlocking {
        val root = Files.createTempDirectory("mlib-bulk-undo").toFile()
        val library = bulkLibrary(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val first = track("1:10", 10)
            val second = track("1:11", 11)
            library.upsert(listOf(first, second))
            library.createOrUpdateAlbum(
                "Album",
                "Artist",
                listOf(first.id, second.id),
                year = "1985",
                genre = "Pop",
            )
            library.reload()

            val preview = library.previewMissingMetadata()
            assertEquals(4, library.applyMissingMetadata(preview))

            // A later manual edit of the year must survive the undo; the genre was not edited.
            library.updateTrackMetadata(first.id, 2001, "Pop")
            val edited = library.state.value.tracks.single { it.id == first.id }
            assertEquals(2001, edited.year)
            assertEquals("USER", edited.yearSource)
            assertEquals("Pop", edited.genre)
            assertEquals("ALBUM", edited.genreSource)

            assertEquals(3, library.undoLastMetadataJob())
            val firstAfter = library.state.value.tracks.single { it.id == first.id }
            assertEquals(2001, firstAfter.year)
            assertEquals("USER", firstAfter.yearSource)
            assertTrue(firstAfter.yearLocked)
            assertEquals("", firstAfter.genre)
            assertEquals("", firstAfter.genreSource)
            assertFalse(firstAfter.genreLocked)

            val secondAfter = library.state.value.tracks.single { it.id == second.id }
            assertEquals(0, secondAfter.year)
            assertEquals("", secondAfter.yearSource)
            assertEquals("", secondAfter.genre)
            assertEquals("", secondAfter.genreSource)

            // The same job is never undone twice.
            assertEquals(0, library.undoLastMetadataJob())
        } finally {
            library.close()
        }
        DesktopDatabase(File(root, "library.db")).use { db ->
            val status =
                db.rawQuery("SELECT status FROM metadata_jobs ORDER BY id DESC LIMIT 1", null)
                    .use { c -> assertTrue(c.moveToFirst()); c.getString(0) }
            assertEquals("UNDONE", status)
        }
        root.deleteRecursively()
    }

    @Test
    fun appliesExternalSourcesThroughTheSafeJobPath() = runBlocking {
        val root = Files.createTempDirectory("mlib-bulk-external").toFile()
        val library = bulkLibrary(root)
        try {
            library.reload()
            library.source(ChatChoice(1, "Source"), true)
            val empty = track("1:10", 10)
            library.upsert(listOf(empty))
            library.reload()

            val preview =
                MetadataFillPreview(
                    candidates =
                        listOf(
                            MetadataCandidate(
                                empty.id,
                                2001,
                                METADATA_SOURCE_ITUNES,
                                "Electronic",
                                METADATA_SOURCE_MUSICBRAINZ,
                            )
                        ),
                    yearCount = 1,
                    genreCount = 1,
                    lockedSkipped = 0,
                )
            assertEquals(2, library.applyMissingMetadata(preview))
            val filled = library.state.value.tracks.single { it.id == empty.id }
            assertEquals(2001, filled.year)
            assertEquals(METADATA_SOURCE_ITUNES, filled.yearSource)
            assertEquals("Electronic", filled.genre)
            assertEquals(METADATA_SOURCE_MUSICBRAINZ, filled.genreSource)
            assertEquals(2, library.undoLastMetadataJob())
            val restored = library.state.value.tracks.single { it.id == empty.id }
            assertEquals(0, restored.year)
            assertEquals("", restored.yearSource)
            assertEquals("", restored.genre)
            assertEquals("", restored.genreSource)
        } finally {
            library.close()
            root.deleteRecursively()
        }
    }

    private fun track(
        id: String,
        message: Long,
        year: Int = 0,
        genre: String = "",
        size: Long = 1_000,
        path: String = "",
        yearLocked: Boolean = false,
        genreLocked: Boolean = false,
    ) = Track(
        id = id,
        chatId = 1,
        messageId = message,
        fileId = message.toInt(),
        title = "Song $id",
        artist = "Artist",
        duration = 180,
        size = size,
        source = "Source",
        date = message,
        path = path,
        year = year,
        genre = genre,
        yearLocked = yearLocked,
        genreLocked = genreLocked,
    )

    private fun id3(version: Int, vararg frames: ByteArray): ByteArray {
        val body = frames.fold(ByteArray(0)) { all, frame -> all + frame }
        return "ID3".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(version.toByte(), 0, 0) +
            syncSafe(body.size) +
            body
    }

    private fun textFrame(id: String, value: String, version: Int): ByteArray {
        val content = byteArrayOf(0) + value.toByteArray(Charsets.ISO_8859_1)
        val size = if (version == 4) syncSafe(content.size) else u32(content.size)
        return id.toByteArray(Charsets.ISO_8859_1) + size + byteArrayOf(0, 0) + content
    }

    private fun syncSafe(value: Int): ByteArray =
        byteArrayOf(
            ((value shr 21) and 0x7f).toByte(),
            ((value shr 14) and 0x7f).toByte(),
            ((value shr 7) and 0x7f).toByte(),
            (value and 0x7f).toByte(),
        )

    private fun u32(value: Int): ByteArray =
        byteArrayOf(
            ((value shr 24) and 0xff).toByte(),
            ((value shr 16) and 0xff).toByte(),
            ((value shr 8) and 0xff).toByte(),
            (value and 0xff).toByte(),
        )
}

private class BulkTestPlatform(
    override val filesDir: File,
    private val metadataSource: (String, String) -> AudioMetadata = { _, _ -> AudioMetadata(0) },
) : Platform {
    override val cacheDir = File(filesDir, "cache").apply { mkdirs() }
    override val fullOptics = true
    override val deviceModel = "bulk-test"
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
    private val preferences = mutableMapOf<String, BulkTestPreferences>()

    override fun preferences(name: String): Preferences =
        preferences.getOrPut(name) { BulkTestPreferences() }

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
    override fun metadata(path: String, name: String) = metadataSource(path, name)
    override fun openUrl(url: String) = Unit
    override fun personalMessageLink(user: Long, message: Long, account: Long) = ""
    override fun languageSettings(app: SpotygramApp) = Unit
    override fun startDownloads(app: SpotygramApp) = Unit
    override fun stopDownloads(app: SpotygramApp) = Unit
    override fun installer(app: SpotygramApp): UpdateInstallation = error("Not used in bulk tests")
    override fun assetName(version: String, abi: String) = ""
    override fun logPlaybackError(code: String) = Unit
}

private class BulkTestPreferences : Preferences {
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

private fun bulkLibrary(
    root: File,
    metadata: (String, String) -> AudioMetadata = { _, _ -> AudioMetadata(0) },
): Library {
    val platform = BulkTestPlatform(root, metadata)
    AppText.initialize(platform)
    return Library(platform)
}
