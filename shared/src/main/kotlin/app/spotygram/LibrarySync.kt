package app.spotygram

import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Read-only collection/sync summary without secrets or paths. */
data class SyncCollectionDiagnostics(
    val account: Long = 0,
    val localAlbums: Int = 0,
    val localPlaylists: Int = 0,
    val invalidAlbumIds: Int = 0,
    val invalidPlaylistIds: Int = 0,
    val blankAlbumTitles: Int = 0,
    val blankPlaylistNames: Int = 0,
    val nonActiveAlbums: Int = 0,
    val nonActivePlaylists: Int = 0,
    val invalidCollectionRecords: Int = 0,
    val pending: Int = 0,
    val pendingCollectionRecords: Int = 0,
    val storedRecords: Int = 0,
    val storedCollectionRecords: Int = 0,
)

/** Durable, account-scoped user data. Versions survive journal compaction and offline edits. */
class LibrarySync(
    private val platform: Platform,
    private val database: () -> SqlDatabase,
    private val reload: suspend () -> Unit,
) {
    val changes = Channel<Unit>(Channel.CONFLATED)
    @Volatile
    var account = 0L
        private set

    data class Record(val key: String, val clock: Long, val writer: String, val value: String) {
        fun json() = JSONArray().put(key).put(clock).put(writer).put(JSONObject(value).get("v"))

        fun removesIdentity(): Boolean {
            return when {
                key.endsWith("/deleted") -> JSONObject(value).optBoolean("v")
                key.startsWith("track/") ->
                    JSONObject(value).optJSONObject("v")?.optBoolean("deleted") == true
                else -> false
            }
        }

        /**
         * Tombstones (playlist/album deletion, track deleted=true) are permanent by design:
         * once an identity is removed, even a live value with a newer clock cannot resurrect
         * it. A future resurrection feature would need an explicit new protocol operation.
         */
        fun supersedes(old: Record?): Boolean =
            old == null ||
                if (removesIdentity() != old.removesIdentity()) removesIdentity()
                else clock > old.clock || clock == old.clock && writer > old.writer
    }

    companion object {
        /** Wire-format version written by this build. Historical formats 1..FORMAT stay readable. */
        const val FORMAT = SyncProtocol.FORMAT
        private const val MAX_ART = 400_000
        internal const val MAX_SYNC_DATA_URI = 40_000
        private const val MAX_TEXT = 8192
        private const val MAX_USERNAME = 64
        private const val MAX_ALBUM_TEXT = 256
        private const val MAX_YEAR = 16
        private const val MAX_GENRE = 128
        private const val MAX_SOURCE = 32
        private const val MAX_DESCRIPTION = 512
        private const val MAX_PLAYLIST_NAME = 80
        private val artSchemes = listOf("https://", "http://")
        private val dataImageUri = Regex("^data:image/[a-z0-9.+-]+;base64,.+$", RegexOption.IGNORE_CASE)
        private val localPlaybackSettings =
            setOf("setting/speed", "setting/order", "setting/repeat")
        val settings =
            setOf(
                "theme",
                "language",
                "hide_duplicates",
                "resume_long_audio",
                "resume_minutes",
                "wifi_only",
                "discard_listened",
            )
        private val uuid = Regex("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}")
        private val trackId =
            Regex(
                "(?:-?[0-9]{1,16}:[0-9]{1,16}|local:[a-f0-9-]{36}|profile:[0-9]{1,16}:[a-f0-9]{64})"
            )

        // Android preserves insertion order, while desktop JSON uses a hash map.
        // Portable equality must not depend on either implementation's field ordering.
        private fun encoded(value: Any?): String =
            when (value) {
                null,
                JSONObject.NULL -> "null"
                is JSONObject ->
                    value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
                        "${JSONObject.quote(it)}:${encoded(value.get(it))}"
                    }
                is JSONArray ->
                    (0 until value.length()).joinToString(",", "[", "]") { encoded(value.get(it)) }
                is String -> JSONObject.quote(value)
                is Boolean -> value.toString()
                is Number -> JSONObject.numberToString(value)
                else -> error("Unsupported sync value")
            }

        private fun wrapped(value: Any?) = "{\"v\":${encoded(value)}}"

        /**
         * Re-applies the outbound sanitizer to a stored record. Older builds wrote local
         * artwork and cover paths without sanitizing them, so a snapshot must not trust the
         * already-persisted value.
         */
        internal fun sanitizeRecord(record: Record): Record {
            val value = runCatching { JSONObject(record.value).opt("v") }.getOrNull() ?: return record
            return record.copy(value = wrapped(sanitize(record.key, value)))
        }

        internal fun sanitizeRecords(records: List<Record>): List<Record> =
            records.map(::sanitizeRecord)

        /**
         * Sanitizes artwork/cover references before they can leave the device. Data URIs are
         * capped at the server/Web cover limit (40k) and must be valid base64 URIs; an
         * oversized or malformed data URI is dropped as a whole rather than truncated into
         * invalid base64. https/http URLs keep the legacy 400k OOM bound.
         */
        internal fun sanitizeArt(value: String?): String {
            val art = value.orEmpty()
            if (art.isEmpty() || art.length > MAX_ART) return ""
            if (art.startsWith("data:image/", ignoreCase = true)) {
                return if (art.length <= MAX_SYNC_DATA_URI && dataImageUri.matches(art)) art else ""
            }
            return if (artSchemes.any { art.startsWith(it) }) art else ""
        }

        /** Legacy receive-side validation keeps accepting older <=400k artwork for migration. */
        private fun validWireArt(art: String): Boolean {
            if (art.isEmpty()) return true
            if (art.length > MAX_ART) return false
            if (art.startsWith("data:image/", ignoreCase = true)) return true
            return artSchemes.any { art.startsWith(it) }
        }

        private fun sanitizeTrack(value: JSONObject): JSONObject =
            JSONObject(value.toString()).apply {
                for (field in listOf("title", "artist", "source", "key", "remote"))
                    put(field, optString(field).take(MAX_TEXT))
                put("username", optString("username").take(MAX_USERNAME))
                put("art", sanitizeArt(optString("art")))
                put("year", optInt("year").coerceIn(0, 3000))
                put("genre", optString("genre").take(MAX_GENRE))
                // Provenance/locks are additive. An older stored record lacks these keys and
                // must not gain blank/false defaults that could erase a peer's values.
                if (has("year_source"))
                    put("year_source", optString("year_source").take(MAX_SOURCE))
                if (has("year_locked")) put("year_locked", optBoolean("year_locked"))
                if (has("genre_source"))
                    put("genre_source", optString("genre_source").take(MAX_SOURCE))
                if (has("genre_locked")) put("genre_locked", optBoolean("genre_locked"))
                if (has("origin_chat"))
                    put(
                        "origin_chat",
                        optLong("origin_chat")
                            .coerceIn(
                                -9_007_199_254_740_991L,
                                9_007_199_254_740_991L,
                            ),
                    )
                if (has("origin_message"))
                    put(
                        "origin_message",
                        optLong("origin_message").coerceIn(0L, 9_007_199_254_740_991L),
                    )
            }

        private fun sanitizeAlbumMetadata(value: JSONObject): JSONObject =
            JSONObject(value.toString()).apply {
                put("title", optString("title").take(MAX_ALBUM_TEXT))
                put("artist", optString("artist").take(MAX_ALBUM_TEXT))
                put("year", optString("year").take(MAX_YEAR))
                put("cover", sanitizeArt(optString("cover")))
                put("genre", optString("genre").take(MAX_GENRE))
            }

        private fun sanitizePlaylistMetadata(value: JSONObject): JSONObject =
            JSONObject(value.toString()).apply {
                put("description", optString("description").take(MAX_DESCRIPTION))
                put("cover", sanitizeArt(optString("cover")))
                for (field in listOf("created", "updated")) {
                    if (has(field)) {
                        val number = opt(field) as? Number
                        if (number != null && optLong(field) > 0L) put(field, optLong(field))
                        else remove(field)
                    }
                }
            }

        private fun sanitizeOrder(value: JSONArray): JSONArray =
            JSONArray().apply {
                for (i in 0 until minOf(value.length(), 100_000)) {
                    val id = value.optString(i)
                    if (trackId.matches(id)) put(id)
                }
            }

        /**
         * One outbound choke point: every synced key receives the same limits and artwork
         * scheme allowlist the receiver enforces. Invalid or oversized artwork is omitted
         * (empty) rather than poisoning a whole batch; text is truncated.
         */
        private fun sanitize(key: String, value: Any?): Any? {
            val parts = key.split('/')
            return when (parts.firstOrNull()) {
                "track" -> (value as? JSONObject)?.let(::sanitizeTrack) ?: value
                "album" ->
                    when (parts.getOrNull(2)) {
                        "metadata" ->
                            (value as? JSONObject)?.let(::sanitizeAlbumMetadata) ?: value
                        "order" -> (value as? JSONArray)?.let(::sanitizeOrder) ?: value
                        else -> value
                    }
                "playlist" ->
                    when (parts.getOrNull(2)) {
                        "metadata" ->
                            (value as? JSONObject)?.let(::sanitizePlaylistMetadata) ?: value
                        "name" ->
                            (value as? String)?.let {
                                if (it.isBlank()) it else it.take(MAX_PLAYLIST_NAME)
                            } ?: value
                        "order" -> (value as? JSONArray)?.let(::sanitizeOrder) ?: value
                        "mix" -> (value as? Boolean) ?: false
                        else -> value
                    }
                "source", "profile" ->
                    (value as? JSONObject)?.let { source ->
                        JSONObject(source.toString()).apply {
                            put("title", optString("title").take(MAX_ALBUM_TEXT))
                            put("username", optString("username").take(MAX_USERNAME))
                        }
                    } ?: value
                else -> value
            }
        }

        private fun decodeRow(
            row: JSONArray,
            legacy: Boolean,
            seen: MutableSet<String>,
        ): Record? {
            require(row.length() == 4)
            val key = row.getString(0)
            val clock = row.getLong(1)
            val writer = row.getString(2)
            val value = row.get(3)
            require(clock in 1..Long.MAX_VALUE / 4 && uuid.matches(writer) && key !in seen)
            if (
                key in localPlaybackSettings ||
                    legacy && (key == "queue" || key.startsWith("progress/"))
            ) {
                seen += key
                return null
            }
            validate(key, value)
            seen += key
            return Record(key, clock, writer, wrapped(value))
        }

        fun decode(array: JSONArray, legacy: Boolean = false): List<Record> {
            require(array.length() <= 300_000) { "Sync collection is too large" }
            val seen = HashSet<String>()
            return buildList {
                for (i in 0 until array.length())
                    decodeRow(array.getJSONArray(i), legacy, seen)?.let(::add)
            }
        }

        /**
         * Receiver-side leniency: a single malformed record is dropped while the rest of a
         * packet is still applied. Row-level validation is unchanged, so this does not weaken
         * the security checks; packet identity (format/account/through) stays fatal upstream.
         */
        fun decodeLenient(array: JSONArray, legacy: Boolean = false): List<Record> {
            require(array.length() <= 300_000) { "Sync collection is too large" }
            val seen = HashSet<String>()
            return buildList {
                for (i in 0 until array.length()) {
                    val record =
                        runCatching { decodeRow(array.getJSONArray(i), legacy, seen) }.getOrNull()
                    if (record != null) add(record)
                }
            }
        }

        private fun validate(key: String, value: Any) {
            require(key.length <= 160)
            val parts = key.split('/')
            when (parts.first()) {
                "track" -> {
                    require(parts.size == 2 && trackId.matches(parts[1]) && value is JSONObject)
                    require(value.getString("id") == parts[1])
                    require(
                        value.getLong("chat") in -9_007_199_254_740_991L..9_007_199_254_740_991L
                    )
                    require(value.getLong("message") in 0..9_007_199_254_740_991L)
                    require(
                        if (parts[1].startsWith("profile:"))
                            value.getLong("chat") == 0L &&
                                value.getLong("message") == 0L &&
                                value.getLong("profile") in 1..9_007_199_254_740_991L &&
                                value.getString("key").isNotEmpty() &&
                                parts[1] ==
                                    profileTrackId(value.getLong("profile"), value.getString("key"))
                        else if (parts[1].startsWith("local:"))
                            value.getLong("chat") == 0L && value.optLong("profile") == 0L
                        else
                            value.optLong("profile") == 0L &&
                                parts[1] == "${value.getLong("chat")}:${value.getLong("message")}"
                    )
                    for (field in listOf("title", "artist", "source", "key", "remote")) require(
                        value.optString(field).length <= 8192
                    )
                    require(value.optLong("size") >= 0 && value.optInt("duration") >= 0)
                    require(value.optString("username").length <= 64)
                    val art = value.optString("art")
                    require(validWireArt(art))
                    require(value.optInt("year") in 0..3000)
                    require(value.optString("genre").length <= MAX_GENRE)
                    if (value.has("year_source"))
                        require(value.optString("year_source").length <= MAX_SOURCE)
                    if (value.has("genre_source"))
                        require(value.optString("genre_source").length <= MAX_SOURCE)
                    if (value.has("year_locked")) require(value.opt("year_locked") is Boolean)
                    if (value.has("genre_locked")) require(value.opt("genre_locked") is Boolean)
                    if (value.has("origin_chat")) {
                        require(value.opt("origin_chat") is Number)
                        require(
                            value.optLong("origin_chat") in
                                -9_007_199_254_740_991L..9_007_199_254_740_991L
                        )
                    }
                    if (value.has("origin_message")) {
                        require(value.opt("origin_message") is Number)
                        require(value.optLong("origin_message") in 0..9_007_199_254_740_991L)
                    }
                }
                "favorite" ->
                    require(parts.size == 2 && trackId.matches(parts[1]) && value is Boolean)
                "source" -> {
                    require(
                        parts.size == 2 && parts[1].toLongOrNull() != null && value is JSONObject
                    )
                    require(
                        value.get("enabled") is Boolean && value.getString("title").length <= 256
                    )
                }
                "profile" -> {
                    require(
                        parts.size == 2 &&
                            (parts[1].toLongOrNull() ?: 0L) in 1..9_007_199_254_740_991L &&
                            value is JSONObject
                    )
                    require(
                        value.get("enabled") is Boolean && value.getString("title").length <= 256
                    )
                    require(value.optString("username").length <= 64)
                }
                "playlist" -> {
                    require(parts.size >= 3 && uuid.matches(parts[1]))
                    when (parts[2]) {
                        "name" ->
                            require(
                                parts.size == 3 &&
                                    value is String &&
                                    value.isNotBlank() &&
                                    value.length <= 80
                            )
                        "metadata" -> {
                            require(parts.size == 3 && value is JSONObject)
                            require(value.optString("description").length <= 512)
                            val cover = value.optString("cover")
                            require(validWireArt(cover))
                            if (value.has("created"))
                                require(
                                    value.opt("created") is Number &&
                                        value.optLong("created") > 0L
                                )
                            if (value.has("updated"))
                                require(
                                    value.opt("updated") is Number &&
                                        value.optLong("updated") > 0L
                                )
                        }
                        "deleted" -> require(parts.size == 3 && value is Boolean)
                        "mix" -> require(parts.size == 3 && value is Boolean)
                        "member" ->
                            require(
                                parts.size == 4 && trackId.matches(parts[3]) && value is Boolean
                            )
                        "order" -> {
                            require(parts.size == 3 && value is JSONArray)
                            validateIds(value)
                        }
                        else -> error("Unsupported sync field")
                    }
                }
                "album" -> {
                    require(parts.size >= 3 && uuid.matches(parts[1]))
                    when (parts[2]) {
                        "metadata" -> {
                            require(parts.size == 3 && value is JSONObject)
                            require(value.getString("title").isNotBlank() && value.getString("title").length <= 256)
                            require(value.getString("artist").length <= 256)
                            require(value.optString("year").length <= 16)
                            val cover = value.optString("cover")
                            require(validWireArt(cover))
                            require(value.optString("genre").length <= 128)
                            require(value.get("auto") is Boolean)
                            require(value.getLong("created") > 0 && value.getLong("updated") > 0)
                        }
                        "deleted" -> require(parts.size == 3 && value is Boolean)
                        "member" -> require(parts.size == 4 && trackId.matches(parts[3]) && value is Boolean)
                        "order" -> { require(parts.size == 3 && value is JSONArray); validateIds(value) }
                        else -> error("Unsupported sync field")
                    }
                }
                "setting" -> {
                    require(parts.size == 2 && parts[1] in settings)
                    when (parts[1]) {
                        "theme" -> require(value in listOf("system", "light", "dark", "amoled", "contrast"))
                        "language" -> require(value in listOf("system", "en", "pt"))
                        "resume_minutes" -> require(value is Number && value.toInt() > 0)
                        else -> require(value is Boolean)
                    }
                }
                else -> error("Unsupported sync field")
            }
        }

        private fun validateIds(ids: JSONArray) {
            require(ids.length() <= 100_000)
            for (i in 0 until ids.length()) require(trackId.matches(ids.getString(i)))
        }
    }

    fun migratePlaylistMetadata(db: SqlDatabase) {
        val values = linkedMapOf<String, Any?>()
        db.rawQuery("SELECT id,description,cover_url FROM playlists WHERE sync_id IS NOT NULL", null).use { c ->
            while (c.moveToNext()) {
                val uid = playlistId(db, c.getLong(0))
                values["playlist/$uid/metadata"] = JSONObject()
                    .put("description", c.getString(1))
                    .put("cover", c.getString(2))
            }
        }
        if (values.isNotEmpty()) edit(db, values)
    }

    private fun albumMetadataValue(
        title: String,
        artist: String,
        year: String,
        cover: String,
        genre: String,
        auto: Boolean,
        created: Long,
        updated: Long,
        now: Long,
    ): JSONObject {
        val createdAt = if (created > 0L) created else now
        val updatedAt = if (updated > 0L) updated else createdAt
        return JSONObject()
            .put("title", title)
            .put("artist", artist)
            .put("year", year)
            .put("cover", cover)
            .put("genre", genre)
            .put("auto", auto)
            .put("created", createdAt)
            .put("updated", updatedAt)
    }

    private fun playlistMetadataValue(
        description: String,
        cover: String,
        created: Long,
        updated: Long,
        now: Long,
    ): JSONObject {
        val createdAt = if (created > 0L) created else now
        val updatedAt = if (updated > 0L) updated else createdAt
        return JSONObject()
            .put("description", description)
            .put("cover", cover)
            .put("created", createdAt)
            .put("updated", updatedAt)
    }

    private data class CanonicalCollections(
        val values: LinkedHashMap<String, Any>,
        val trackIds: LinkedHashSet<String>,
    )

    private fun recordValue(record: Record?): Any? =
        record?.let { runCatching { JSONObject(it.value).opt("v") }.getOrNull() }

    private fun collectionRecords(db: SqlDatabase, user: Long): Map<String, Record> =
        db.rawQuery(
                "SELECT key,clock,writer,value FROM sync_values WHERE account=? AND (" +
                    "key LIKE 'album/%' OR key LIKE 'playlist/%')",
                arrayOf(user.toString()),
            )
            .use { c ->
                buildMap {
                    while (c.moveToNext()) {
                        val key = c.getString(0)
                        put(key, Record(key, c.getLong(1), c.getString(2), c.getString(3)))
                    }
                }
            }

    /**
     * Legacy rows could be created before collections were account-scoped (account=0) or
     * while the library was unbound. Re-home those rows and any unbound journal records to
     * the active account so local tables and sync keys stay consistent.
     */
    private fun normalizeLegacyCollectionOwnership(db: SqlDatabase, user: Long) {
        if (user == 0L) return
        val unbound = records(db, false, user = 0)
        if (unbound.isNotEmpty()) {
            val existing = records(db, false, user = user).associateBy { it.key }
            db.compileStatement(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,1)"
                )
                .use { s ->
                    for (r in unbound) {
                        if (!r.supersedes(existing[r.key])) continue
                        s.bindLong(1, user)
                        s.bindString(2, r.key)
                        s.bindLong(3, r.clock)
                        s.bindString(4, r.writer)
                        s.bindString(5, r.value)
                        s.executeInsert()
                    }
                }
            db.execSQL("DELETE FROM sync_values WHERE account=0")
        }
        db.execSQL("UPDATE albums SET account=? WHERE account=0", arrayOf<Any>(user))
        db.execSQL("UPDATE playlists SET account=? WHERE account=0", arrayOf<Any>(user))
    }

    private fun escapeLike(value: String): String =
        value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun validCollectionSuffix(namespace: String, suffix: String): Boolean {
        val parts = suffix.split('/')
        return when (namespace) {
            "album" ->
                when (parts.firstOrNull()) {
                    "metadata", "deleted", "order" -> parts.size == 1
                    "member" -> parts.size == 2 && trackId.matches(parts[1])
                    else -> false
                }
            "playlist" ->
                when (parts.firstOrNull()) {
                    "name", "metadata", "deleted", "mix", "order" -> parts.size == 1
                    "member" -> parts.size == 2 && trackId.matches(parts[1])
                    else -> false
                }
            else -> false
        }
    }

    private fun collectionTombstoned(
        db: SqlDatabase,
        user: Long,
        namespace: String,
        id: String,
    ): Boolean =
        db.rawQuery(
                "SELECT value FROM sync_values WHERE account=? AND key=?",
                arrayOf(user.toString(), "$namespace/$id/deleted"),
            )
            .use { c ->
                if (!c.moveToFirst()) false
                else
                    runCatching {
                            JSONObject(c.getString(0)).opt("v") == true
                        }
                        .getOrDefault(false)
            }

    /**
     * Moves valid records from an invalid legacy collection identity to its stable UUID.
     * Old invalid keys are always retired so they cannot remain pending forever or be
     * emitted in snapshots. Existing target records win by normal LWW/tombstone rules;
     * when the source collection is tombstoned only the tombstone is carried over and any
     * live target records are removed so a rename can never resurrect the collection.
     */
    private fun rewriteCollectionKeys(
        db: SqlDatabase,
        user: Long,
        namespace: String,
        oldId: String,
        newId: String,
    ) {
        if (oldId == newId) return
        val oldPrefix = "$namespace/$oldId/"
        val newPrefix = "$namespace/$newId/"
        val oldDeleted = collectionTombstoned(db, user, namespace, oldId)
        val newDeleted = collectionTombstoned(db, user, namespace, newId)
        val deleted = oldDeleted || newDeleted
        val rows =
            db.rawQuery(
                    "SELECT key,clock,writer,value FROM sync_values WHERE account=? AND key LIKE ? ESCAPE '\\'",
                    arrayOf(user.toString(), escapeLike(oldPrefix) + "%"),
                )
                .use { c ->
                    buildList {
                        while (c.moveToNext())
                            add(
                                Record(
                                    c.getString(0),
                                    c.getLong(1),
                                    c.getString(2),
                                    c.getString(3),
                                )
                            )
                    }
                }
        if (deleted) {
            db.execSQL(
                "DELETE FROM sync_values WHERE account=? AND key LIKE ? ESCAPE '\\' AND key<>?",
                arrayOf(
                    user.toString(),
                    escapeLike(newPrefix) + "%",
                    "$namespace/$newId/deleted",
                ),
            )
        }
        for (old in rows) {
            val suffix = old.key.removePrefix(oldPrefix)
            val valid = validCollectionSuffix(namespace, suffix)
            if (!valid || (deleted && suffix != "deleted")) {
                db.execSQL(
                    "DELETE FROM sync_values WHERE account=? AND key=?",
                    arrayOf<Any>(user, old.key),
                )
                continue
            }
            val newKey = newPrefix + suffix
            val existing =
                db.rawQuery(
                        "SELECT clock,writer,value FROM sync_values WHERE account=? AND key=?",
                        arrayOf(user.toString(), newKey),
                    )
                    .use { c ->
                        if (c.moveToFirst())
                            Record(newKey, c.getLong(0), c.getString(1), c.getString(2))
                        else null
                    }
            val migrated = Record(newKey, old.clock, old.writer, old.value)
            if (existing == null || migrated.supersedes(existing)) {
                db.execSQL(
                    "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,1)",
                    arrayOf<Any>(user, newKey, old.clock, old.writer, old.value),
                )
            }
            db.execSQL(
                "DELETE FROM sync_values WHERE account=? AND key=?",
                arrayOf<Any>(user, old.key),
            )
        }
    }

    /**
     * Playlists store their stable sync identity in playlists.sync_id; albums use the
     * existing UUID primary key directly. Missing/blank/non-UUID legacy playlist ids are
     * assigned once and persisted, and any legacy journal keys under an invalid old id are
     * rewritten to the new UUID.
     */
    private fun ensurePlaylistSyncIds(db: SqlDatabase, user: Long) {
        val query =
            if (user == 0L) "SELECT id,sync_id FROM playlists WHERE account=0 ORDER BY id"
            else "SELECT id,sync_id FROM playlists WHERE account=? OR account=0 ORDER BY id"
        val args = if (user == 0L) null else arrayOf(user.toString())
        val missing = mutableListOf<Pair<Long, String>>()
        db.rawQuery(query, args).use { c ->
            while (c.moveToNext()) {
                val raw = c.getString(1).trim()
                if (!uuid.matches(raw)) missing += c.getLong(0) to raw
            }
        }
        for ((id, raw) in missing) {
            var candidate: String
            do {
                candidate = UUID.randomUUID().toString()
            } while (
                db.rawQuery("SELECT 1 FROM playlists WHERE sync_id=?", arrayOf(candidate))
                    .use { it.moveToFirst() } ||
                    db.rawQuery(
                            "SELECT 1 FROM sync_values WHERE key LIKE ? ESCAPE '\\' LIMIT 1",
                            arrayOf(escapeLike("playlist/$candidate/") + "%"),
                        )
                        .use { it.moveToFirst() }
            )
            if (raw.isNotEmpty()) rewriteCollectionKeys(db, user, "playlist", raw, candidate)
            db.execSQL(
                "UPDATE playlists SET sync_id=? WHERE id=?",
                arrayOf<Any>(candidate, id),
            )
        }
    }

    private fun nextAlbumUuid(
        db: SqlDatabase,
        user: Long,
        oldId: String,
        allIds: Set<String>,
    ): String {
        fun free(candidate: String): Boolean =
            candidate !in allIds &&
                !db.rawQuery("SELECT 1 FROM album_tracks WHERE album_id=? LIMIT 1", arrayOf(candidate))
                    .use { it.moveToFirst() } &&
                !db.rawQuery("SELECT 1 FROM loudness_albums WHERE album_id=? LIMIT 1", arrayOf(candidate))
                    .use { it.moveToFirst() } &&
                !db.rawQuery(
                        "SELECT 1 FROM sync_values WHERE key LIKE ? ESCAPE '\\' LIMIT 1",
                        arrayOf(escapeLike("album/$candidate/") + "%"),
                    )
                    .use { it.moveToFirst() }

        var attempt = 0
        while (attempt < 10_000) {
            val seed =
                if (attempt == 0) "mlib-album:$oldId" else "mlib-album:$oldId#$attempt"
            val candidate =
                UUID.nameUUIDFromBytes(seed.toByteArray(Charsets.UTF_8)).toString()
            if (free(candidate)) return candidate
            attempt++
        }
        while (true) {
            val candidate = UUID.randomUUID().toString()
            if (free(candidate)) return candidate
        }
    }

    private fun migrateAlbumLocalRow(
        db: SqlDatabase,
        oldId: String,
        newId: String,
        tombstoned: Boolean,
    ) {
        val members =
            db.rawQuery(
                    "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                    arrayOf(oldId),
                )
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        if (!tombstoned) {
            db.execSQL(
                "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) SELECT ?,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account FROM albums WHERE id=?",
                arrayOf<Any>(newId, oldId),
            )
        }
        db.execSQL("DELETE FROM album_tracks WHERE album_id=?", arrayOf(oldId))
        if (!tombstoned && members.isNotEmpty()) {
            db.compileStatement(
                    "INSERT OR IGNORE INTO album_tracks(album_id,track,position) VALUES(?,?,?)"
                )
                .use { statement ->
                    members.forEachIndexed { index, track ->
                        statement.bindString(1, newId)
                        statement.bindString(2, track)
                        statement.bindLong(3, index.toLong())
                        statement.executeInsert()
                    }
                }
        }
        if (!tombstoned) {
            db.execSQL(
                "UPDATE OR IGNORE loudness_albums SET album_id=? WHERE album_id=?",
                arrayOf<Any>(newId, oldId),
            )
        }
        db.execSQL("DELETE FROM loudness_albums WHERE album_id=?", arrayOf(oldId))
        db.execSQL("DELETE FROM albums WHERE id=?", arrayOf(oldId))
    }

    /**
     * Album identities are UUID primary keys on the wire. Legacy databases may contain
     * human/non-UUID ids whose records are silently dropped by receivers, so migrate the
     * local row, membership, related cache rows, journal keys and tombstones atomically.
     */
    private fun ensureAlbumIds(db: SqlDatabase, user: Long) {
        if (user == 0L) return
        val allIds =
            db.rawQuery("SELECT id FROM albums", emptyArray<String>())
                .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
                .toMutableSet()
        val invalid =
            db.rawQuery(
                    "SELECT id FROM albums WHERE account=? ORDER BY id",
                    arrayOf(user.toString()),
                )
                .use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val id = c.getString(0)
                            if (!uuid.matches(id)) add(id)
                        }
                    }
                }
        for (oldId in invalid) {
            val tombstoned = collectionTombstoned(db, user, "album", oldId)
            val newId = nextAlbumUuid(db, user, oldId, allIds)
            allIds += newId
            rewriteCollectionKeys(db, user, "album", oldId, newId)
            migrateAlbumLocalRow(db, oldId, newId, tombstoned)
        }
    }

    /**
     * Drops invalid/orphan collection keys that cannot be emitted under the wire schema.
     * This is a one-way cleanup: valid UUID records (including remote tombstones) stay.
     */
    private fun retireInvalidCollectionKeys(db: SqlDatabase, user: Long) {
        if (user == 0L) return
        val invalid =
            db.rawQuery(
                    "SELECT key FROM sync_values WHERE account=? AND (key LIKE 'album/%' OR key LIKE 'playlist/%')",
                    arrayOf(user.toString()),
                )
                .use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val key = c.getString(0)
                            val parts = key.split('/')
                            val namespace = parts.firstOrNull()
                            val id = parts.getOrNull(1).orEmpty()
                            val suffix = parts.drop(2).joinToString("/")
                            if (
                                namespace !in listOf("album", "playlist") ||
                                    !uuid.matches(id) ||
                                    !validCollectionSuffix(namespace!!, suffix)
                            )
                                add(key)
                        }
                    }
                }
        for (key in invalid)
            db.execSQL(
                "DELETE FROM sync_values WHERE account=? AND key=?",
                arrayOf<Any>(user, key),
            )
    }

    /**
     * Blank-named local playlists cannot satisfy the wire contract. Keep the local row
     * untouched, but retire orphaned metadata/order/mix/member records left by older builds
     * so receivers never see collection parts without a valid name.
     */
    private fun cleanupBlankPlaylistRecords(db: SqlDatabase, user: Long) {
        val blank =
            db.rawQuery(
                    "SELECT sync_id FROM playlists WHERE account=?",
                    arrayOf(user.toString()),
                )
                .use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val uid = c.getString(0).trim()
                            if (uuid.matches(uid)) add(uid)
                        }
                    }
                }
        for (uid in blank) {
            val nameValid =
                db.rawQuery(
                        "SELECT value FROM sync_values WHERE account=? AND key=?",
                        arrayOf(user.toString(), "playlist/$uid/name"),
                    )
                    .use { c ->
                        if (!c.moveToFirst()) false
                        else
                            runCatching {
                                    JSONObject(c.getString(0)).opt("v") as? String
                                }
                                .getOrNull()
                                ?.isNotBlank() == true
                    }
            val localName =
                db.rawQuery(
                        "SELECT name FROM playlists WHERE account=? AND sync_id=?",
                        arrayOf(user.toString(), uid),
                    )
                    .use { c -> if (c.moveToFirst()) c.getString(0).trim() else "" }
            if (localName.isNotBlank()) continue
            if (nameValid) continue
            val tombstoneKey = "playlist/$uid/deleted"
            val liveKeys =
                db.rawQuery(
                        "SELECT key FROM sync_values WHERE account=? AND key LIKE ? ESCAPE '\\'",
                        arrayOf(user.toString(), escapeLike("playlist/$uid/") + "%"),
                    )
                    .use { c ->
                        buildList {
                            while (c.moveToNext()) {
                                val key = c.getString(0)
                                if (key != tombstoneKey) add(key)
                            }
                        }
                    }
            for (key in liveKeys)
                db.execSQL(
                    "DELETE FROM sync_values WHERE account=? AND key=?",
                    arrayOf<Any>(user, key),
                )
        }
    }

    private fun cleanupBlankAlbumRecords(db: SqlDatabase, user: Long) {
        val blank =
            db.rawQuery(
                    "SELECT id,title FROM albums WHERE account=?",
                    arrayOf(user.toString()),
                )
                .use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val id = c.getString(0)
                            if (uuid.matches(id) && c.getString(1).isBlank()) add(id)
                        }
                    }
                }
        for (uid in blank) {
            val metadataValid =
                db.rawQuery(
                        "SELECT value FROM sync_values WHERE account=? AND key=?",
                        arrayOf(user.toString(), "album/$uid/metadata"),
                    )
                    .use { c ->
                        if (!c.moveToFirst()) false
                        else
                            runCatching {
                                    JSONObject(c.getString(0))
                                        .optJSONObject("v")
                                        ?.optString("title")
                                        .isNullOrBlank()
                                        .not()
                                }
                                .getOrDefault(false)
                    }
            if (metadataValid) continue
            val tombstoneKey = "album/$uid/deleted"
            val liveKeys =
                db.rawQuery(
                        "SELECT key FROM sync_values WHERE account=? AND key LIKE ? ESCAPE '\\'",
                        arrayOf(user.toString(), escapeLike("album/$uid/") + "%"),
                    )
                    .use { c ->
                        buildList {
                            while (c.moveToNext()) {
                                val key = c.getString(0)
                                if (key != tombstoneKey) add(key)
                            }
                        }
                    }
            for (key in liveKeys)
                db.execSQL(
                    "DELETE FROM sync_values WHERE account=? AND key=?",
                    arrayOf<Any>(user, key),
                )
        }
    }

    private fun normalizeCollectionState(db: SqlDatabase, user: Long) {
        normalizeLegacyCollectionOwnership(db, user)
        ensurePlaylistSyncIds(db, user)
        ensureAlbumIds(db, user)
        retireInvalidCollectionKeys(db, user)
        cleanupBlankPlaylistRecords(db, user)
        cleanupBlankAlbumRecords(db, user)
    }

    private fun canonicalCollectionValues(
        db: SqlDatabase,
        user: Long,
        now: Long,
        existing: Map<String, Record>,
    ): CanonicalCollections {
        data class AlbumRow(
            val id: String,
            val title: String,
            val artist: String,
            val year: String,
            val cover: String,
            val genre: String,
            val auto: Boolean,
            val created: Long,
            val updated: Long,
        )
        data class PlaylistRow(
            val id: Long,
            val uid: String,
            val name: String,
            val description: String,
            val cover: String,
            val created: Long,
            val updated: Long,
            val mix: Boolean,
        )
        val albumRows =
            db.rawQuery(
                    "SELECT id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at FROM albums WHERE account=? ORDER BY id",
                    arrayOf(user.toString()),
                )
                .use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val id = c.getString(0)
                            if (!uuid.matches(id)) continue
                            if (c.getString(1).isBlank()) continue
                            add(
                                AlbumRow(
                                    id,
                                    c.getString(1),
                                    c.getString(2),
                                    c.getString(3),
                                    c.getString(4),
                                    c.getString(5),
                                    c.getInt(6) == 1,
                                    c.getLong(7),
                                    c.getLong(8),
                                )
                            )
                        }
                    }
                }
        val playlistRows =
            db.rawQuery(
                    "SELECT id,sync_id,name,description,cover_url,created_at,updated_at,mix_enabled FROM playlists WHERE account=? ORDER BY id",
                    arrayOf(user.toString()),
                )
                .use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val uid = c.getString(1).trim()
                            if (!uuid.matches(uid)) continue
                            val name = c.getString(2)
                            if (name.isNullOrBlank()) continue
                            add(
                                PlaylistRow(
                                    c.getLong(0),
                                    uid,
                                    name,
                                    c.getString(3),
                                    c.getString(4),
                                    c.getLong(5),
                                    c.getLong(6),
                                    c.getInt(7) == 1,
                                )
                            )
                        }
                    }
                }
        fun members(table: String, column: String, key: String): List<String> =
            db.rawQuery(
                    "SELECT track FROM $table WHERE $column=? ORDER BY position",
                    arrayOf(key),
                )
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        val albumMembers =
            albumRows.associate { it.id to members("album_tracks", "album_id", it.id) }
        val playlistMembers =
            playlistRows.associate { it.id to members("playlist_tracks", "playlist", it.id.toString()) }
        val allTrackIds = linkedSetOf<String>()
        albumMembers.values.forEach { allTrackIds += it }
        playlistMembers.values.forEach { allTrackIds += it }
        val deletedTracks = deletedTrackIds(db, allTrackIds)
        val localTracks =
            db.rawQuery("SELECT id FROM tracks", emptyArray<String>())
                .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        val values = LinkedHashMap<String, Any>()
        val referencedTracks = linkedSetOf<String>()
        fun memberRemoved(prefix: String, track: String): Boolean =
            existing["$prefix$track"]?.let { recordValue(it) as? Boolean } == false
        fun canonicalMemberIds(prefix: String, raw: List<String>): List<String> =
            raw.distinct().filter {
                trackId.matches(it) &&
                    it in localTracks &&
                    it !in deletedTracks &&
                    !memberRemoved(prefix, it)
            }
        fun storedOrderIds(orderKey: String): List<String> {
            val array = recordValue(existing[orderKey]) as? JSONArray ?: return emptyList()
            return List(array.length()) { array.optString(it) }
        }
        fun collectionMemberIds(prefix: String, orderKey: String, raw: List<String>): List<String> {
            val local = canonicalMemberIds(prefix, raw)
            if (local.isNotEmpty()) return local
            return canonicalMemberIds(prefix, storedOrderIds(orderKey))
        }
        for (row in albumRows) {
            val uid = row.id
            if (recordValue(existing["album/$uid/deleted"]) == true) continue
            val metadataKey = "album/$uid/metadata"
            val metadata =
                albumMetadataValue(
                    row.title,
                    row.artist,
                    row.year,
                    row.cover,
                    row.genre,
                    row.auto,
                    row.created,
                    row.updated,
                    now,
                )
            values[metadataKey] = sanitize(metadataKey, metadata) as? JSONObject ?: metadata
            val memberPrefix = "album/$uid/member/"
            val ids =
                collectionMemberIds(
                    memberPrefix,
                    "album/$uid/order",
                    albumMembers[uid].orEmpty(),
                )
            values["album/$uid/order"] = JSONArray(ids)
            for (track in ids) values["$memberPrefix$track"] = true
            referencedTracks += ids
        }
        for (row in playlistRows) {
            val uid = row.uid
            if (recordValue(existing["playlist/$uid/deleted"]) == true) continue
            val nameKey = "playlist/$uid/name"
            val canonicalName = sanitize(nameKey, row.name) as? String ?: row.name
            if (canonicalName.isNotBlank()) values[nameKey] = canonicalName
            val metadataKey = "playlist/$uid/metadata"
            val metadata =
                playlistMetadataValue(
                    row.description,
                    row.cover,
                    row.created,
                    row.updated,
                    now,
                )
            values[metadataKey] = sanitize(metadataKey, metadata) as? JSONObject ?: metadata
            values["playlist/$uid/mix"] = row.mix
            val memberPrefix = "playlist/$uid/member/"
            val ids =
                collectionMemberIds(
                    memberPrefix,
                    "playlist/$uid/order",
                    playlistMembers[row.id].orEmpty(),
                )
            values["playlist/$uid/order"] = JSONArray(ids)
            for (track in ids) values["$memberPrefix$track"] = true
            referencedTracks += ids
        }
        return CanonicalCollections(values, referencedTracks)
    }

    private fun sameCanonicalValue(key: String, old: Any?, canonical: Any): Boolean =
        encoded(sanitize(key, old)) == encoded(sanitize(key, canonical))

    /**
     * A stored/synced record is usable as-is only when it is complete and passes receiver
     * validation after sanitization. Older builds could persist partial metadata or local
     * artwork paths that receivers drop; those records must be repaired from local tables.
     */
    private fun isCompleteCollectionValue(key: String, value: Any?): Boolean {
        if (value == null) return false
        val parts = key.split('/')
        return when {
            parts.size == 3 && parts.first() == "album" && parts[2] == "metadata" -> {
                val o = value as? JSONObject ?: return false
                if (!o.has("title") ||
                    !o.has("artist") ||
                    !o.has("year") ||
                    !o.has("cover") ||
                    !o.has("genre") ||
                    !o.has("auto") ||
                    !o.has("created") ||
                    !o.has("updated")
                )
                    return false
                if (o.optString("title").isBlank()) return false
                if (encoded(sanitize(key, o)) != encoded(o)) return false
                runCatching { validate(key, o) }.isSuccess
            }
            parts.size == 3 && parts.first() == "playlist" && parts[2] == "metadata" -> {
                val o = value as? JSONObject ?: return false
                if (!o.has("description") || !o.has("cover")) return false
                if (encoded(sanitize(key, o)) != encoded(o)) return false
                runCatching { validate(key, o) }.isSuccess
            }
            parts.size == 3 && parts.first() == "playlist" && parts[2] == "name" -> {
                val name = value as? String ?: return false
                if (name.isBlank()) return false
                if (sanitize(key, name) != name) return false
                runCatching { validate(key, name) }.isSuccess
            }
            parts.size == 3 && parts.first() == "playlist" && parts[2] == "mix" ->
                value is Boolean
            else -> false
        }
    }

    private fun collectionBackfillValues(
        db: SqlDatabase,
        user: Long,
        now: Long,
    ): LinkedHashMap<String, Any?> {
        val existing = collectionRecords(db, user)
        val canonical = canonicalCollectionValues(db, user, now, existing)
        val pending = LinkedHashMap<String, Any?>()
        for ((key, value) in canonical.values) {
            val record = existing[key]
            val old = recordValue(record)
            val parts = key.split('/')
            when {
                parts.lastOrNull() == "order" -> {
                    if (record != null &&
                        old is JSONArray &&
                        sameCanonicalValue(key, old, value)
                    )
                        continue
                    pending[key] = value
                }
                parts.size == 4 && parts[2] == "member" -> {
                    if (old == false) continue
                    if (record != null &&
                        old is Boolean &&
                        sameCanonicalValue(key, old, value)
                    )
                        continue
                    pending[key] = value
                }
                key.endsWith("/metadata") ||
                    key.endsWith("/name") ||
                    key.endsWith("/mix") -> {
                    if (record != null && isCompleteCollectionValue(key, old)) continue
                    if (record != null && sameCanonicalValue(key, old, value)) continue
                    pending[key] = value
                }
                else -> {
                    if (record != null && sameCanonicalValue(key, old, value)) continue
                    pending[key] = value
                }
            }
        }
        val existingTrackKeys = HashSet<String>()
        for (chunk in canonical.trackIds.toList().chunked(400)) {
            val keys = chunk.map { "track/$it" }
            db.rawQuery(
                    "SELECT key FROM sync_values WHERE account=? AND key IN(${keys.joinToString(",") { "?" }})",
                    (listOf(user.toString()) + keys).toTypedArray(),
                )
                .use { c -> while (c.moveToNext()) existingTrackKeys += c.getString(0) }
        }
        val missingTracks = canonical.trackIds.filter { "track/$it" !in existingTrackKeys }
        if (missingTracks.isNotEmpty()) references(db, missingTracks, pending)
        return pending
    }

    private fun backfillCollections(db: SqlDatabase, user: Long) {
        normalizeCollectionState(db, user)
        val values = collectionBackfillValues(db, user, System.currentTimeMillis())
        if (values.isNotEmpty()) edit(db, values)
    }

    /**
     * Legacy databases can contain albums/playlists that were never written to sync_values,
     * account=0 rows, or stale/partial records. Reconcile every local non-tombstoned
     * collection (metadata/name/mix/order/member/track refs) without touching tombstones or
     * churning already-complete records.
     */
    fun backfillMissingCollectionMetadata(db: SqlDatabase) {
        backfillCollections(db, account)
    }

    fun install(db: SqlDatabase) {
        db.execSQL("CREATE TABLE sync_meta(key TEXT PRIMARY KEY,value TEXT NOT NULL)")
        db.execSQL(
            "CREATE TABLE sync_values(account INTEGER NOT NULL,key TEXT NOT NULL,clock INTEGER NOT NULL,writer TEXT NOT NULL,value TEXT NOT NULL,pending INTEGER NOT NULL DEFAULT 1,PRIMARY KEY(account,key))"
        )
        db.execSQL("CREATE INDEX sync_pending ON sync_values(account,pending)")
        db.execSQL("ALTER TABLE playlists ADD COLUMN sync_id TEXT")
        db.execSQL("ALTER TABLE playlists ADD COLUMN account INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE UNIQUE INDEX playlists_sync ON playlists(sync_id)")
        db.execSQL("ALTER TABLE tracks ADD COLUMN cloud INTEGER NOT NULL DEFAULT 0")
        putMeta(db, "device", UUID.randomUUID().toString())
        putMeta(db, "clock", "0")
        putMeta(db, "account", "0")
        val seed = linkedMapOf<String, Any?>()
        db.rawQuery("SELECT id,title FROM sources", null).use { c ->
            while (c.moveToNext()) seed["source/${c.getLong(0)}"] =
                JSONObject().put("enabled", true).put("title", c.getString(1))
        }
        db.rawQuery(
                "SELECT id,liked FROM tracks WHERE liked=1 OR chat=0 OR id IN(SELECT track FROM playlist_tracks)",
                null,
            )
            .use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    seed["track/$id"] = descriptor(db, id)
                    if (c.getInt(1) == 1) seed["favorite/$id"] = true
                }
            }
        val seededTracks = linkedSetOf<String>()
        db.rawQuery(
                "SELECT id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at FROM albums",
                null,
            )
            .use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    seed["album/$id/metadata"] =
                        albumMetadataValue(
                            c.getString(1),
                            c.getString(2),
                            c.getString(3),
                            c.getString(4),
                            c.getString(5),
                            c.getInt(6) == 1,
                            c.getLong(7),
                            c.getLong(8),
                            System.currentTimeMillis(),
                        )
                    val ids =
                        db.rawQuery(
                                "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                                arrayOf(id),
                            )
                            .use { t -> buildList { while (t.moveToNext()) add(t.getString(0)) } }
                    seed["album/$id/order"] = JSONArray(ids)
                    for (track in ids) seed["album/$id/member/$track"] = true
                    seededTracks += ids
                }
            }
        val hasPlaylistDates =
            db.rawQuery("PRAGMA table_info(playlists)", null).use { c ->
                var found = false
                while (c.moveToNext()) if (c.getString(1) == "created_at") found = true
                found
            }
        val playlistDateColumns = if (hasPlaylistDates) ",created_at,updated_at" else ""
        db.rawQuery(
                "SELECT id,name,description,cover_url,mix_enabled$playlistDateColumns FROM playlists",
                null,
            )
            .use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val uid = UUID.randomUUID().toString()
                    val now = System.currentTimeMillis()
                    db.execSQL("UPDATE playlists SET sync_id=? WHERE id=?", arrayOf<Any>(uid, id))
                    seed["playlist/$uid/name"] = c.getString(1)
                    seed["playlist/$uid/metadata"] =
                        playlistMetadataValue(
                            c.getString(2),
                            c.getString(3),
                            if (hasPlaylistDates) c.getLong(5) else 0L,
                            if (hasPlaylistDates) c.getLong(6) else 0L,
                            now,
                        )
                    seed["playlist/$uid/mix"] = c.getInt(4) == 1
                    val ids = playlistTracks(db, id)
                    seed["playlist/$uid/order"] = JSONArray(ids)
                    for (track in ids) seed["playlist/$uid/member/$track"] = true
                    seededTracks += ids
                }
            }
        if (seededTracks.isNotEmpty()) references(db, seededTracks.toList(), seed)
        val prefs = platform.preferences("settings")
        for (key in settings) if (prefs.contains(key))
            seed["setting/$key"] =
                when (key) {
                    "theme",
                    "language" -> prefs.getString(key, "system")
                    "resume_minutes" -> prefs.getInt(key, 30)
                    else -> prefs.getBoolean(key, false)
                }
        edit(db, seed)
    }

    fun opened(db: SqlDatabase) {
        // Old clients may still send these fields. They never control this device's playback.
        db.execSQL(
            "DELETE FROM sync_values WHERE key IN('setting/speed','setting/order','setting/repeat')"
        )
        account = meta(db, "account").toLongOrNull() ?: 0L
        backfillMissingCollectionMetadata(db)
    }

    private fun meta(db: SqlDatabase, key: String): String =
        db.rawQuery("SELECT value FROM sync_meta WHERE key=?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0) else ""
        }

    private fun putMeta(db: SqlDatabase, key: String, value: String) =
        db.execSQL("INSERT OR REPLACE INTO sync_meta(key,value) VALUES(?,?)", arrayOf(key, value))

    suspend fun meta(key: String): String = withContext(Dispatchers.IO) { meta(database(), key) }

    suspend fun meta(key: String, value: String) =
        withContext(Dispatchers.IO) { putMeta(database(), key, value) }

    suspend fun removeMeta(key: String) =
        withContext(Dispatchers.IO) { database().delete("sync_meta", "key=?", arrayOf(key)) }

    suspend fun meta(values: Map<String, String>) =
        withContext(Dispatchers.IO) {
            database().transaction { for ((key, value) in values) putMeta(this, key, value) }
        }

    /** Retire cloud playback without touching this device's queue or bookmarks. */
    fun migrate(db: SqlDatabase) {
        db.execSQL("DELETE FROM sync_values WHERE key='queue' OR key LIKE 'progress/%'")
        val accounts =
            db.rawQuery("SELECT DISTINCT account FROM sync_values", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0)) }
            }
        for (user in accounts) {
            val all = records(db, false, user = user)
            for (r in all) {
                val canonical = wrapped(JSONObject(r.value).get("v"))
                if (canonical != r.value)
                    db.execSQL(
                        "UPDATE sync_values SET value=? WHERE account=? AND key=?",
                        arrayOf<Any>(canonical, user, r.key),
                    )
            }
            portable(db, records(db, false, user = user), user)
        }
    }

    private fun valueIsNotDeletedAlbum(all: List<Record>, id: String): Boolean {
        val deleted = all.firstOrNull { it.key == "album/$id/deleted" }
        return deleted == null || JSONObject(deleted.value).optBoolean("v").not()
    }

    private fun portable(db: SqlDatabase, all: List<Record>, user: Long): List<Record> {
        val deleted =
            all.filter { it.key.startsWith("playlist/") && it.removesIdentity() }
                .map { it.key.split('/')[1] }
                .toSet()
        fun ordered(value: Any?): List<String> {
            val array = value as? JSONArray ?: return emptyList()
            return List(array.length()) { array.optString(it) }.filter { trackId.matches(it) }
        }
        val referenced = mutableSetOf<String>()
        for (r in all) {
            val parts = r.key.split('/')
            when {
                r.key.startsWith("favorite/") && JSONObject(r.value).get("v") == true ->
                    referenced += r.key.removePrefix("favorite/")
                parts.size == 4 &&
                    parts.first() == "playlist" &&
                    parts[2] == "member" &&
                    parts[1] !in deleted &&
                    JSONObject(r.value).get("v") == true ->
                    referenced += parts[3]
                parts.size == 4 &&
                    parts.first() == "album" &&
                    parts[2] == "member" &&
                    valueIsNotDeletedAlbum(all, parts[1]) &&
                    JSONObject(r.value).get("v") == true ->
                    referenced += parts[3]
                // An order array is an authoritative reference even when member rows are
                // missing from an older packet; retain its track descriptors.
                parts.size == 3 &&
                    parts.first() == "playlist" &&
                    parts[2] == "order" &&
                    parts[1] !in deleted ->
                    referenced += ordered(JSONObject(r.value).get("v"))
                parts.size == 3 &&
                    parts.first() == "album" &&
                    parts[2] == "order" &&
                    valueIsNotDeletedAlbum(all, parts[1]) ->
                    referenced += ordered(JSONObject(r.value).get("v"))
            }
        }
        return all.filter { r ->
            val keep =
                !r.key.startsWith("track/") ||
                    r.removesIdentity() ||
                    r.key.removePrefix("track/") in referenced ||
                    JSONObject(r.value).getJSONObject("v").let {
                        it.getLong("chat") == 0L && it.optLong("profile") == 0L
                    }
            if (!keep)
                db.execSQL(
                    "DELETE FROM sync_values WHERE account=? AND key=?",
                    arrayOf<Any>(user, r.key),
                )
            keep
        }
    }

    suspend fun snapshotRecords(): List<Record> =
        withContext(Dispatchers.IO) {
            database().transaction {
                val user = account
                normalizeCollectionState(this, user)
                val existing = collectionRecords(this, user)
                var stored = records(this, false, user = user)
                fun combine(): LinkedHashMap<String, Record> {
                    val combined = LinkedHashMap<String, Record>()
                    for (record in stored) {
                        val parts = record.key.split('/')
                        if (
                            parts.size >= 3 &&
                                (parts[0] == "album" || parts[0] == "playlist") &&
                                parts[2] != "deleted" &&
                                recordValue(existing["${parts[0]}/${parts[1]}/deleted"]) == true
                        ) {
                            continue
                        }
                        combined[record.key] = record
                    }
                    return combined
                }
                var combined = combine()
                val now = System.currentTimeMillis()
                val canonical = canonicalCollectionValues(this, user, now, existing)
                val repairs = LinkedHashMap<String, Any?>()
                for ((key, value) in canonical.values) {
                    val sanitized = sanitize(key, value) ?: value
                    val current = combined[key]
                    val old = recordValue(current)
                    if (current != null && sameCanonicalValue(key, old, sanitized)) continue
                    repairs[key] = sanitized
                }
                val missingTracks =
                    canonical.trackIds.filter { "track/$it" !in combined }.toList()
                if (missingTracks.isNotEmpty()) {
                    val refs = linkedMapOf<String, Any?>()
                    references(this, missingTracks, refs)
                    for ((key, value) in refs) {
                        if (key in repairs) continue
                        repairs[key] = sanitize(key, value) ?: value
                    }
                }
                if (repairs.isNotEmpty()) {
                    // Canonical repairs must be durable and carry a fresh clock above the
                    // currently observed maximum, otherwise peers with a larger writer id
                    // can reject a same-clock snapshot repair or a lost snapshot/ack loses it.
                    edit(this, repairs)
                    stored = records(this, false, user = user)
                    combined = combine()
                }
                val kept = portable(this, combined.values.toList(), user)
                sanitizeRecords(kept)
            }
        }

    /** Must share the caller's transaction with the local user action. */
    fun edit(db: SqlDatabase, values: Map<String, Any?>) {
        if (values.isEmpty()) return
        val encoded = values.mapValues { (key, value) -> wrapped(sanitize(key, value)) }.toMutableMap()
        for (chunk in encoded.keys.toList().chunked(400)) {
            db.rawQuery(
                    "SELECT key,value FROM sync_values WHERE account=? AND key IN(${chunk.joinToString(",") { "?" }})",
                    (listOf(account.toString()) + chunk).toTypedArray(),
                )
                .use { c ->
                    while (c.moveToNext()) {
                        val key = c.getString(0)
                        val old = c.getString(1)
                        // Permanent tombstones: a local live edit never overwrites one.
                        if (encoded[key] == old || Record(key, 0, "", old).removesIdentity())
                            encoded.remove(key)
                    }
                }
        }
        if (encoded.isEmpty()) return
        val storedMax =
            db.rawQuery(
                    "SELECT COALESCE(MAX(clock),0) FROM sync_values WHERE account=?",
                    arrayOf(account.toString()),
                )
                .use { if (it.moveToFirst()) it.getLong(0) else 0L }
        val clock = maxOf(meta(db, "clock").toLongOrNull() ?: 0L, storedMax) + 1
        val writer = meta(db, "device")
        putMeta(db, "clock", clock.toString())
        db.compileStatement(
                "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,1)"
            )
            .use { s ->
                for ((key, value) in encoded) {
                    s.bindLong(1, account)
                    s.bindString(2, key)
                    s.bindLong(3, clock)
                    s.bindString(4, writer)
                    s.bindString(5, value)
                    s.executeInsert()
                }
            }
        changes.trySend(Unit)
    }

    /**
     * Track ids carrying a permanent deleted=true tombstone for this account. Bulk form used by
     * local re-indexing so a scan cannot resurrect a merged/removed recording.
     */
    fun deletedTrackIds(db: SqlDatabase, ids: Collection<String>): Set<String> {
        val unique = ids.distinct()
        if (unique.isEmpty()) return emptySet()
        val deleted = HashSet<String>()
        for (chunk in unique.chunked(400)) {
            val keys = chunk.map { "track/$it" }
            db.rawQuery(
                    "SELECT key,value FROM sync_values WHERE account=? AND key IN(${keys.joinToString(",") { "?" }})",
                    (listOf(account.toString()) + keys).toTypedArray(),
                )
                .use { c ->
                    while (c.moveToNext()) {
                        val tombstoned =
                            runCatching {
                                JSONObject(c.getString(1))
                                    .optJSONObject("v")
                                    ?.optBoolean("deleted") == true
                            }.getOrDefault(false)
                        if (tombstoned) deleted += c.getString(0).removePrefix("track/")
                    }
                }
        }
        return deleted
    }

    fun isTrackDeleted(db: SqlDatabase, id: String): Boolean =
        deletedTrackIds(db, listOf(id)).isNotEmpty()

    fun descriptor(db: SqlDatabase, id: String): JSONObject? =
        db.rawQuery(
                "SELECT id,chat,message,title,artist,duration,size,source,date,document,file_key,remote_id,profile_user,COALESCE((SELECT username FROM profiles WHERE profiles.id=tracks.profile_user),''),art,year,genre,year_source,year_locked,genre_source,genre_locked,origin_chat,origin_message FROM tracks WHERE id=?",
                arrayOf(id),
            )
            .use { c ->
                if (!c.moveToFirst()) null else descriptor(c)
            }

    private fun descriptor(c: SqlCursor) =
        JSONObject()
            .put("id", c.getString(0))
            .put("chat", c.getLong(1))
            .put("message", c.getLong(2))
            .put("title", c.getString(3).take(8192))
            .put("artist", c.getString(4).take(8192))
            .put("duration", c.getInt(5))
            .put("size", c.getLong(6))
            .put("source", c.getString(7).take(8192))
            .put("date", c.getLong(8))
            .put("document", c.getInt(9) == 1)
            .put("key", c.getString(10))
            .put("remote", c.getString(11))
            .put("profile", c.getLong(12))
            .put("username", c.getString(13).take(MAX_USERNAME))
            .put("art", sanitizeArt(c.getString(14)))
            .put("year", c.getInt(15).coerceIn(0, 3000))
            .put("genre", c.getString(16).take(MAX_GENRE))
            .put("year_source", c.getString(17).take(MAX_SOURCE))
            .put("year_locked", c.getInt(18) == 1)
            .put("genre_source", c.getString(19).take(MAX_SOURCE))
            .put("genre_locked", c.getInt(20) == 1)
            .put("origin_chat", c.getLong(21))
            .put("origin_message", c.getLong(22))

    fun references(db: SqlDatabase, ids: Collection<String>, values: MutableMap<String, Any?>) {
        for (chunk in ids.distinct().chunked(400)) db.rawQuery(
                "SELECT id,chat,message,title,artist,duration,size,source,date,document,file_key,remote_id,profile_user,COALESCE((SELECT username FROM profiles WHERE profiles.id=tracks.profile_user),''),art,year,genre,year_source,year_locked,genre_source,genre_locked,origin_chat,origin_message FROM tracks WHERE id IN(${chunk.joinToString(",") { "?" }})",
                chunk.toTypedArray(),
            )
            .use { c -> while (c.moveToNext()) values["track/${c.getString(0)}"] = descriptor(c) }
    }

    fun playlistId(db: SqlDatabase, id: Long): String =
        db.rawQuery(
                "SELECT sync_id FROM playlists WHERE id=? AND account=?",
                arrayOf(id.toString(), account.toString()),
            )
            .use {
                check(it.moveToFirst())
                it.getString(0)
            }

    fun playlistTracks(db: SqlDatabase, id: Long): List<String> =
        db.rawQuery(
                "SELECT track FROM playlist_tracks WHERE playlist=? ORDER BY position",
                arrayOf(id.toString()),
            )
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    suspend fun bind(user: Long) =
        withContext(Dispatchers.IO) {
            val db = database()
            val previousAccount = account
            try {
                db.transaction {
                    if (account != user) {
                        val unbound = records(this, false, user = 0)
                        val existing = records(this, false, user = user).associateBy { it.key }
                        compileStatement(
                                "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,1)"
                            )
                            .use { s ->
                                for (r in unbound) {
                                    if (!r.supersedes(existing[r.key])) continue
                                    s.bindLong(1, user)
                                    s.bindString(2, r.key)
                                    s.bindLong(3, r.clock)
                                    s.bindString(4, r.writer)
                                    s.bindString(5, r.value)
                                    s.executeInsert()
                                }
                            }
                        execSQL("DELETE FROM sync_values WHERE account=0")
                        execSQL("UPDATE playlists SET account=? WHERE account=0", arrayOf(user))
                        execSQL("UPDATE albums SET account=? WHERE account=0", arrayOf(user))
                        putMeta(this, "account", user.toString())
                        account = user
                        execSQL("UPDATE tracks SET liked=0")
                    }
                    normalizeCollectionState(this, user)
                    backfillCollections(this, user)
                    materialize(this, records(this, false).map { it.key }.toSet())
                }
            } catch (error: Throwable) {
                account = previousAccount
                throw error
            }
            repairEmptyCollections()
            reload()
        }

    /**
     * Older metadata-only sync packets could clear album/playlist membership. Rebuild
     * the missing rows from the order records that are still present in sync_values.
     */
    suspend fun repairEmptyCollections(): Int =
        withContext(Dispatchers.IO) {
            val db = database()
            val user = account
            if (user == 0L) return@withContext 0
            var repaired = 0
            db.transaction {
                val tracks =
                    db.rawQuery("SELECT id FROM tracks", emptyArray<String>())
                        .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
                fun storedOrder(key: String): List<String>? {
                    val raw =
                        db.rawQuery(
                            "SELECT value FROM sync_values WHERE account=? AND key=?",
                            arrayOf(user.toString(), key),
                        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                            ?: return null
                    val array = JSONObject(raw).opt("v") as? JSONArray ?: return null
                    return List(array.length()) { array.getString(it) }
                }
                fun storedMemberStates(prefix: String): Map<String, Boolean> =
                    db.rawQuery(
                        "SELECT key,value FROM sync_values WHERE account=? AND key LIKE ?",
                        arrayOf(user.toString(), "$prefix%"),
                    ).use { c ->
                        buildMap {
                            while (c.moveToNext()) {
                                put(
                                    c.getString(0).removePrefix(prefix),
                                    JSONObject(c.getString(1)).optBoolean("v"),
                                )
                            }
                        }
                    }
                // A stale order array may still list members that a newer record removed.
                // Tombstoned tracks are removed identities and must never be rebuilt either.
                val tombstones =
                    db.rawQuery(
                        "SELECT key,value FROM sync_values WHERE account=? AND key LIKE 'track/%'",
                        arrayOf(user.toString()),
                    ).use { c ->
                        buildSet {
                            while (c.moveToNext()) {
                                val record =
                                    Record(c.getString(0), 0, "", c.getString(1))
                                if (record.removesIdentity())
                                    add(record.key.removePrefix("track/"))
                            }
                        }
                    }
                fun rebuildable(orderKey: String, memberPrefix: String): List<String> {
                    val states = storedMemberStates(memberPrefix)
                    val removed = states.filterValues { !it }.keys
                    val source = storedOrder(orderKey) ?: states.filterValues { it }.keys.toList()
                    return source.distinct().filter {
                        it in tracks && it !in removed && it !in tombstones
                    }
                }
                val albumIds =
                    db.rawQuery(
                        "SELECT a.id FROM albums a WHERE a.account=? AND NOT EXISTS(SELECT 1 FROM album_tracks t JOIN tracks tr ON tr.id=t.track WHERE t.album_id=a.id)",
                        arrayOf(user.toString()),
                    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                for (uid in albumIds) {
                    val ordered = rebuildable("album/$uid/order", "album/$uid/member/")
                    if (ordered.isEmpty()) continue
                    db.execSQL("DELETE FROM album_tracks WHERE album_id=?", arrayOf(uid))
                    db.compileStatement(
                            "INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,?)"
                        )
                        .use { s ->
                            ordered.forEachIndexed { index, track ->
                                s.bindString(1, uid)
                                s.bindString(2, track)
                                s.bindLong(3, index.toLong())
                                s.executeInsert()
                            }
                        }
                    repaired++
                }
                val playlistIds =
                    db.rawQuery(
                        "SELECT p.id,p.sync_id FROM playlists p WHERE p.account=? AND p.sync_id IS NOT NULL AND NOT EXISTS(SELECT 1 FROM playlist_tracks t WHERE t.playlist=p.id)",
                        arrayOf(user.toString()),
                    ).use { c ->
                        buildList { while (c.moveToNext()) add(c.getLong(0) to c.getString(1)) }
                    }
                for ((id, uid) in playlistIds) {
                    val ordered = rebuildable("playlist/$uid/order", "playlist/$uid/member/")
                    if (ordered.isEmpty()) continue
                    db.execSQL("DELETE FROM playlist_tracks WHERE playlist=?", arrayOf(id.toString()))
                    db.compileStatement(
                            "INSERT INTO playlist_tracks(playlist,track,position) VALUES(?,?,?)"
                        )
                        .use { s ->
                            ordered.forEachIndexed { index, track ->
                                s.bindLong(1, id)
                                s.bindString(2, track)
                                s.bindLong(3, index.toLong())
                                s.executeInsert()
                            }
                        }
                    repaired++
                }
            }
            repaired
        }

    suspend fun detach() =
        withContext(Dispatchers.IO) {
            val previousAccount = account
            try {
                database().transaction {
                    putMeta(this, "account", "0")
                    account = 0L
                    execSQL("UPDATE albums SET account=0 WHERE account=?", arrayOf(previousAccount))
                    execSQL("UPDATE playlists SET account=0 WHERE account=?", arrayOf(previousAccount))
                    execSQL("UPDATE tracks SET liked=0")
                    materialize(this, records(this, false).map { it.key }.toSet())
                }
            } catch (error: Throwable) {
                account = previousAccount
                throw error
            }
            reload()
        }

    private fun records(
        db: SqlDatabase,
        pending: Boolean,
        limit: Int = Int.MAX_VALUE,
        user: Long = account,
    ): List<Record> =
        db.rawQuery(
                "SELECT key,clock,writer,value FROM sync_values WHERE account=?${if (pending) " AND pending=1" else ""} ORDER BY key LIMIT ?",
                arrayOf(user.toString(), limit.toString()),
            )
            .use { c ->
                buildList {
                    while (c.moveToNext()) add(
                        Record(c.getString(0), c.getLong(1), c.getString(2), c.getString(3))
                    )
                }
            }

    suspend fun records(pending: Boolean = false, limit: Int = Int.MAX_VALUE) =
        withContext(Dispatchers.IO) { records(database(), pending, limit) }

    /** Read-only collection/sync counts for diagnostics; never exposes names, paths or keys. */
    fun collectionDiagnostics(db: SqlDatabase): SyncCollectionDiagnostics {
        val user = account
        var localAlbums = 0
        var invalidAlbumIds = 0
        var blankAlbumTitles = 0
        var nonActiveAlbums = 0
        db.rawQuery("SELECT id,title,account FROM albums", null).use { c ->
            while (c.moveToNext()) {
                if (c.getLong(2) != user) {
                    nonActiveAlbums++
                    continue
                }
                localAlbums++
                if (!uuid.matches(c.getString(0))) invalidAlbumIds++
                if (c.getString(1).isBlank()) blankAlbumTitles++
            }
        }
        var localPlaylists = 0
        var invalidPlaylistIds = 0
        var blankPlaylistNames = 0
        var nonActivePlaylists = 0
        db.rawQuery("SELECT sync_id,name,account FROM playlists", null).use { c ->
            while (c.moveToNext()) {
                if (c.getLong(2) != user) {
                    nonActivePlaylists++
                    continue
                }
                localPlaylists++
                val uid = c.getString(0).trim()
                if (!uuid.matches(uid)) invalidPlaylistIds++
                if (c.getString(1).isNullOrBlank()) blankPlaylistNames++
            }
        }
        var invalidCollectionRecords = 0
        var storedRecords = 0
        var storedCollectionRecords = 0
        var pending = 0
        var pendingCollectionRecords = 0
        val scope =
            if (user == 0L) "account=0" else "(account=? OR account=0)"
        val args = if (user == 0L) null else arrayOf(user.toString())
        db.rawQuery("SELECT key,pending FROM sync_values WHERE $scope", args).use { c ->
            while (c.moveToNext()) {
                storedRecords++
                val key = c.getString(0)
                val isCollection =
                    key.startsWith("album/") || key.startsWith("playlist/")
                if (isCollection) {
                    storedCollectionRecords++
                    val parts = key.split('/')
                    val namespace = parts.firstOrNull()
                    val id = parts.getOrNull(1).orEmpty()
                    val suffix = parts.drop(2).joinToString("/")
                    if (
                        namespace !in listOf("album", "playlist") ||
                            !uuid.matches(id) ||
                            !validCollectionSuffix(namespace!!, suffix)
                    )
                        invalidCollectionRecords++
                }
                if (c.getInt(1) == 1) {
                    pending++
                    if (isCollection) pendingCollectionRecords++
                }
            }
        }
        return SyncCollectionDiagnostics(
            account = user,
            localAlbums = localAlbums,
            localPlaylists = localPlaylists,
            invalidAlbumIds = invalidAlbumIds,
            invalidPlaylistIds = invalidPlaylistIds,
            blankAlbumTitles = blankAlbumTitles,
            blankPlaylistNames = blankPlaylistNames,
            nonActiveAlbums = nonActiveAlbums,
            nonActivePlaylists = nonActivePlaylists,
            invalidCollectionRecords = invalidCollectionRecords,
            pending = pending,
            pendingCollectionRecords = pendingCollectionRecords,
            storedRecords = storedRecords,
            storedCollectionRecords = storedCollectionRecords,
        )
    }

    suspend fun diagnostics(): SyncCollectionDiagnostics =
        withContext(Dispatchers.IO) { collectionDiagnostics(database()) }

    suspend fun pendingCount(): Int =
        withContext(Dispatchers.IO) {
            val bound = account
            val query =
                if (bound == 0L) {
                    database()
                        .rawQuery(
                            "SELECT COUNT(*) FROM sync_values WHERE pending=1 AND account=0",
                            null,
                        )
                } else {
                    database()
                        .rawQuery(
                            "SELECT COUNT(*) FROM sync_values WHERE pending=1 AND (account=? OR account=0)",
                            arrayOf(bound.toString()),
                        )
                }
            query.use {
                if (it.moveToFirst()) it.getInt(0) else 0
            }
        }

    suspend fun acknowledge(sent: List<Record>) =
        withContext(Dispatchers.IO) {
            database().transaction {
                compileStatement(
                        "UPDATE sync_values SET pending=0 WHERE account=? AND key=? AND clock=? AND writer=?"
                    )
                    .use { s ->
                        for (r in sent) {
                            s.bindLong(1, account)
                            s.bindString(2, r.key)
                            s.bindLong(3, r.clock)
                            s.bindString(4, r.writer)
                            s.executeUpdateDelete()
                        }
                    }
            }
        }

    suspend fun merge(incoming: List<Record>): Set<String> =
        withContext(Dispatchers.IO) {
            if (incoming.isEmpty()) return@withContext emptySet()
            val changed = linkedSetOf<String>()
            val db = database()
            db.transaction {
                val existing = records(this, false).associateBy { it.key }
                var clock = meta(this, "clock").toLong()
                compileStatement(
                        "INSERT OR REPLACE INTO sync_values(account,key,clock,writer,value,pending) VALUES(?,?,?,?,?,0)"
                    )
                    .use { s ->
                        for (r in incoming) {
                            clock = maxOf(clock, r.clock)
                            if (!r.supersedes(existing[r.key])) continue
                            s.bindLong(1, account)
                            s.bindString(2, r.key)
                            s.bindLong(3, r.clock)
                            s.bindString(4, r.writer)
                            s.bindString(5, r.value)
                            s.executeInsert()
                            changed += r.key
                        }
                    }
                putMeta(this, "clock", clock.toString())
                materialize(this, changed)
            }
            if (changed.isNotEmpty()) reload()
            changed
        }

    suspend fun setting(key: String, value: Any) = settingsChanged(mapOf(key to value))

    suspend fun settingsChanged(values: Map<String, Any>) =
        withContext(Dispatchers.IO) {
            require(values.keys.all { it in settings })
            database().transaction { edit(this, values.mapKeys { "setting/${it.key}" }) }
        }

    private fun materialize(db: SqlDatabase, changed: Set<String>) {
        if (changed.isEmpty()) return
        val rows = records(db, false).associateBy { it.key }
        val deletedTracks =
            rows.values
                .filter { it.key.startsWith("track/") && it.removesIdentity() }
                .mapTo(HashSet()) { it.key.removePrefix("track/") }
        fun value(key: String) = rows[key]?.let { JSONObject(it.value).get("v") }
        for (key in changed.filter { it.startsWith("track/") }) {
            val t = value(key) as? JSONObject ?: continue
            val id = t.getString("id")
            val chat = t.getLong("chat")
            if (t.optBoolean("deleted")) {
                db.execSQL("UPDATE tracks SET liked=0 WHERE id=?", arrayOf(id))
                db.execSQL(
                    "DELETE FROM playlist_tracks WHERE track=? AND playlist IN(SELECT id FROM playlists WHERE account=?)",
                    arrayOf<Any>(id, account),
                )
                // Remote local copies remain retained by policy, but profile tombstones always
                // remove the profile row so a later profile refresh cannot resurrect it.
                db.execSQL(
                    "DELETE FROM tracks WHERE id=? AND (path='' OR profile_user!=0)",
                    arrayOf(id),
                )
                continue
            }
            if (id in deletedTracks) continue
            if (t.optLong("profile") != 0L)
                db.execSQL(
                    "INSERT OR IGNORE INTO profiles(id,title,username) VALUES(?,?,?)",
                    arrayOf<Any>(
                        t.getLong("profile"),
                        t.optString("source").take(256),
                        t.optString("username"),
                    ),
                )
            db.execSQL(
                "INSERT OR IGNORE INTO tracks(id,chat,message,file,title,artist,duration,size,source,date,document,file_key,remote_id,art,available,saved,cloud,profile_user) VALUES(?,?,?,0,?,?,?,?,?,?,?,?,?,?,?,0,1,?)",
                arrayOf<Any>(
                    id,
                    chat,
                    t.getLong("message"),
                    t.optString("title"),
                    t.optString("artist"),
                    t.optInt("duration"),
                    t.optLong("size"),
                    t.optString("source"),
                    t.optLong("date"),
                    if (t.optBoolean("document")) 1 else 0,
                    t.optString("key"),
                    t.optString("remote"),
                    t.optString("art"),
                    if (chat == 0L && t.optLong("profile") == 0L) 0 else 1,
                    t.optLong("profile"),
                ),
            )
            db.execSQL(
                "UPDATE tracks SET liked=? WHERE id=?",
                arrayOf<Any>(if (value("favorite/$id") == true) 1 else 0, id),
            )
            if (t.has("art") && t.optString("art").isNotBlank()) {
                db.execSQL("UPDATE tracks SET art=? WHERE id=?", arrayOf(t.optString("art"), id))
            }
            val year = t.optInt("year")
            if (year != 0) db.execSQL("UPDATE tracks SET year=? WHERE id=?", arrayOf(year, id))
            val genre = t.optString("genre").trim()
            if (genre.isNotEmpty())
                db.execSQL("UPDATE tracks SET genre=? WHERE id=?", arrayOf(genre.take(MAX_GENRE), id))
            // Additive provenance: a missing or blank source never erases a local one. Locks
            // are monotonic across sync (true wins): a remote lock=true is never cleared by an
            // old or stale packet, so unlocking is a local decision until a future protocol
            // carries an explicit unlock tombstone. A packet without the field is ignored.
            if (t.has("year_source")) {
                val source = t.optString("year_source").trim().take(MAX_SOURCE)
                if (source.isNotEmpty())
                    db.execSQL("UPDATE tracks SET year_source=? WHERE id=?", arrayOf(source, id))
            }
            if (t.has("year_locked") && t.optBoolean("year_locked"))
                db.execSQL("UPDATE tracks SET year_locked=1 WHERE id=?", arrayOf(id))
            if (t.has("genre_source")) {
                val source = t.optString("genre_source").trim().take(MAX_SOURCE)
                if (source.isNotEmpty())
                    db.execSQL("UPDATE tracks SET genre_source=? WHERE id=?", arrayOf(source, id))
            }
            if (t.has("genre_locked") && t.optBoolean("genre_locked"))
                db.execSQL("UPDATE tracks SET genre_locked=1 WHERE id=?", arrayOf(id))
            // Origin is additive provenance: absent/zero fields from old peers never erase
            // a source chat/message already known locally.
            if (t.has("origin_chat") && t.optLong("origin_chat") != 0L)
                db.execSQL(
                    "UPDATE tracks SET origin_chat=? WHERE id=?",
                    arrayOf(t.optLong("origin_chat"), id),
                )
            if (t.has("origin_message") && t.optLong("origin_message") > 0L)
                db.execSQL(
                    "UPDATE tracks SET origin_message=? WHERE id=?",
                    arrayOf(t.optLong("origin_message"), id),
                )
        }
        for (key in changed.filter { it.startsWith("favorite/") }) db.execSQL(
            "UPDATE tracks SET liked=? WHERE id=?",
            arrayOf<Any>(
                if (value(key) == true && key.removePrefix("favorite/") !in deletedTracks) 1 else 0,
                key.removePrefix("favorite/"),
            ),
        )
        for (key in changed.filter { it.startsWith("source/") }) {
            val v = value(key) as? JSONObject ?: continue
            val id = key.removePrefix("source/").toLong()
            if (v.getBoolean("enabled"))
                db.execSQL(
                    "INSERT OR IGNORE INTO sources(id,title) VALUES(?,?)",
                    arrayOf<Any>(id, v.getString("title")),
                )
            else db.execSQL("DELETE FROM sources WHERE id=?", arrayOf(id))
        }
        for (key in changed.filter { it.startsWith("profile/") }) {
            val v = value(key) as? JSONObject ?: continue
            val id = key.removePrefix("profile/").toLong()
            db.execSQL(
                "INSERT OR IGNORE INTO profiles(id,title,username) VALUES(?,?,?)",
                arrayOf<Any>(id, v.getString("title"), v.optString("username")),
            )
            db.execSQL(
                "UPDATE profiles SET selected=?,title=?,username=? WHERE id=?",
                arrayOf<Any>(
                    if (v.getBoolean("enabled")) 1 else 0,
                    v.getString("title"),
                    v.optString("username"),
                    id,
                ),
            )
        }
        val existingTracks =
            db.rawQuery("SELECT id FROM tracks", emptyArray<String>())
                .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        val albums = changed.filter { it.startsWith("album/") }.map { it.split('/')[1] }.toSet()
        val albumRows = rows.values.filter { it.key.startsWith("album/") }.groupBy { it.key.split('/')[1] }
        for (uid in albums) {
            val id = db.rawQuery("SELECT id FROM albums WHERE id=? AND account=?", arrayOf(uid, account.toString())).use {
                if (it.moveToFirst()) it.getString(0) else ""
            }
            if (value("album/$uid/deleted") == true) {
                if (id.isNotEmpty()) {
                    db.execSQL("DELETE FROM album_tracks WHERE album_id=?", arrayOf(id))
                    db.execSQL("DELETE FROM albums WHERE id=? AND account=?", arrayOf<Any>(id, account))
                }
                continue
            }
            val metadata = value("album/$uid/metadata") as? JSONObject
            if (metadata == null && id.isEmpty()) continue
            if (metadata != null) {
                db.execSQL(
                    "INSERT OR IGNORE INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any>(uid, metadata.getString("title"), metadata.getString("artist"), metadata.optString("year"), metadata.optString("cover"), metadata.optString("genre"), if (metadata.optBoolean("auto")) 1 else 0, metadata.getLong("created"), metadata.getLong("updated"), account),
                )
                // Blank year/cover/genre must not erase a value another device already has.
                db.execSQL(
                    "UPDATE albums SET title=?,artist=?,year=CASE WHEN ?='' THEN year ELSE ? END,cover_url=CASE WHEN ?='' THEN cover_url ELSE ? END,genre=CASE WHEN ?='' THEN genre ELSE ? END,auto_detected=?,updated_at=? WHERE id=? AND account=?",
                    arrayOf<Any>(metadata.getString("title"), metadata.getString("artist"), metadata.optString("year"), metadata.optString("year"), metadata.optString("cover"), metadata.optString("cover"), metadata.optString("genre"), metadata.optString("genre"), if (metadata.optBoolean("auto")) 1 else 0, metadata.getLong("updated"), uid, account),
                )
            }
            val prefix = "album/$uid/member/"
            val memberRows = albumRows[uid].orEmpty().filter { it.key.startsWith(prefix) }
            val order = value("album/$uid/order") as? JSONArray
            if (order == null && memberRows.isEmpty()) continue
            val additions =
                memberRows.filter {
                    it.key.removePrefix(prefix) !in deletedTracks &&
                        it.key.removePrefix(prefix) in existingTracks &&
                        JSONObject(it.value).optBoolean("v")
                }.map { it.key.removePrefix(prefix) }
            val removals =
                memberRows.filter { !JSONObject(it.value).optBoolean("v") }
                    .map { it.key.removePrefix(prefix) }
            val existing =
                if (order == null) {
                    db.rawQuery(
                        "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                        arrayOf(uid),
                    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                } else {
                    emptyList()
                }
            val ordered =
                if (order != null) {
                    List(order.length()) { order.getString(it) }.distinct()
                        .filter {
                            it !in deletedTracks && it !in removals && it in existingTracks
                        }
                } else {
                    val current =
                        existing.filter {
                            it !in removals && it !in deletedTracks && it in existingTracks
                        }.toMutableList()
                    additions.forEach { if (it !in current) current += it }
                    current
                }
            db.execSQL("DELETE FROM album_tracks WHERE album_id=?", arrayOf(uid))
            db.compileStatement("INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,?)").use { statement ->
                ordered.forEachIndexed { index, track ->
                    statement.bindString(1, uid); statement.bindString(2, track); statement.bindLong(3, index.toLong()); statement.executeInsert()
                }
            }
        }
        val playlists =
            changed.filter { it.startsWith("playlist/") }.map { it.split('/')[1] }.toSet()
        val playlistRows =
            rows.values.filter { it.key.startsWith("playlist/") }.groupBy { it.key.split('/')[1] }
        for (uid in playlists) {
            val id =
                db.rawQuery("SELECT id FROM playlists WHERE sync_id=?", arrayOf(uid)).use {
                    if (it.moveToFirst()) it.getLong(0) else 0L
                }
            if (value("playlist/$uid/deleted") == true) {
                if (id != 0L) {
                    db.execSQL("DELETE FROM playlist_tracks WHERE playlist=?", arrayOf(id))
                    db.execSQL("DELETE FROM playlists WHERE id=?", arrayOf(id))
                }
                continue
            }
            val name = value("playlist/$uid/name") as? String
            if (name == null && id == 0L) continue
            val local =
                if (id != 0L) id
                else {
                    val playlistName = name ?: continue
                    val position =
                        db.rawQuery(
                            "SELECT COALESCE(MAX(position),-1)+1 FROM playlists WHERE account=?",
                            arrayOf(account.toString()),
                        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                    db.insertOrThrow(
                        "playlists",
                        null,
                        Values().apply {
                            put("name", playlistName)
                            put("sync_id", uid)
                            put("account", account)
                            put("created_at", System.currentTimeMillis())
                            put("updated_at", System.currentTimeMillis())
                            put("position", position)
                        },
                    )
                }
            if (name != null) {
                db.execSQL("UPDATE playlists SET name=?,updated_at=? WHERE id=?", arrayOf<Any>(name, System.currentTimeMillis(), local))
            }
            val mix = value("playlist/$uid/mix")
            if (mix != null) {
                db.execSQL(
                    "UPDATE playlists SET mix_enabled=?,updated_at=? WHERE id=?",
                    arrayOf<Any>(if (mix == true) 1 else 0, System.currentTimeMillis(), local),
                )
            }
            val metadata = value("playlist/$uid/metadata") as? JSONObject
            if (metadata != null) {
                val createdAt = metadata.optLong("created").takeIf { it > 0L }
                val updatedAt = metadata.optLong("updated").takeIf { it > 0L }
                db.execSQL(
                    "UPDATE playlists SET description=?,cover_url=CASE WHEN ?='' THEN cover_url ELSE ? END," +
                        "created_at=CASE WHEN ? IS NULL THEN created_at ELSE ? END,updated_at=? WHERE id=?",
                    arrayOf<Any?>(
                        metadata.optString("description"),
                        metadata.optString("cover"),
                        metadata.optString("cover"),
                        createdAt,
                        createdAt,
                        updatedAt ?: System.currentTimeMillis(),
                        local,
                    ),
                )
            }
            val prefix = "playlist/$uid/member/"
            val memberRows = playlistRows[uid].orEmpty().filter { it.key.startsWith(prefix) }
            val order = value("playlist/$uid/order") as? JSONArray
            if (order == null && memberRows.isEmpty()) continue
            val additions =
                memberRows.filter {
                    it.key.removePrefix(prefix) !in deletedTracks &&
                        it.key.removePrefix(prefix) in existingTracks &&
                        JSONObject(it.value).optBoolean("v")
                }.map { it.key.removePrefix(prefix) }
            val removals =
                memberRows.filter { !JSONObject(it.value).optBoolean("v") }
                    .map { it.key.removePrefix(prefix) }
            val existing =
                if (order == null) {
                    db.rawQuery(
                        "SELECT track FROM playlist_tracks WHERE playlist=? ORDER BY position",
                        arrayOf(local.toString()),
                    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                } else {
                    emptyList()
                }
            val ordered =
                if (order != null) {
                    List(order.length()) { order.getString(it) }.distinct()
                        .filter {
                            it !in deletedTracks && it !in removals && it in existingTracks
                        }
                } else {
                    val current =
                        existing.filter {
                            it !in removals && it !in deletedTracks && it in existingTracks
                        }.toMutableList()
                    additions.forEach { if (it !in current) current += it }
                    current
                }
            db.execSQL("DELETE FROM playlist_tracks WHERE playlist=?", arrayOf(local))
            db.compileStatement(
                    "INSERT INTO playlist_tracks(playlist,track,position) VALUES(?,?,?)"
                )
                .use { s ->
                    ordered.forEachIndexed { index, track ->
                        s.bindLong(1, local)
                        s.bindString(2, track)
                        s.bindLong(3, index.toLong())
                        s.executeInsert()
                    }
                }
        }
        // Older packets could leave membership rows pointing at tracks that no longer exist.
        db.execSQL("DELETE FROM album_tracks WHERE track NOT IN(SELECT id FROM tracks)")
        db.execSQL("DELETE FROM playlist_tracks WHERE track NOT IN(SELECT id FROM tracks)")
    }

    suspend fun preferences(): Map<String, Any> =
        withContext(Dispatchers.IO) {
            database()
                .rawQuery(
                    "SELECT key,value FROM sync_values WHERE account=? AND key GLOB 'setting/*'",
                    arrayOf(account.toString()),
                )
                .use { c ->
                    buildMap {
                        while (c.moveToNext()) put(
                            c.getString(0).removePrefix("setting/"),
                            JSONObject(c.getString(1)).get("v"),
                        )
                    }
                }
        }
}
