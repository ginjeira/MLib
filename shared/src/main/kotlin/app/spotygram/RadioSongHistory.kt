package app.spotygram

import java.text.Normalizer
import java.util.Locale

/** One song heard on a radio station. Local-only history row. */
data class RadioSongHistoryEntry(
    val id: Long = 0L,
    val stationUuid: String = "",
    val stationName: String = "",
    val artist: String = "",
    val title: String = "",
    val songKey: String = "",
    val firstSeenAt: Long = 0L,
    val lastSeenAt: Long = 0L,
    val seenCount: Int = 1,
)

/** One song saved to the local radio wishlist. */
data class RadioSongWish(
    val songKey: String = "",
    val artist: String = "",
    val title: String = "",
    val stationUuid: String = "",
    val stationName: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

enum class RadioSongMatchStatus {
    IN_LIBRARY,
    POSSIBLE,
    MISSING,
}

data class RadioSongMatch(
    val status: RadioSongMatchStatus,
    val trackIds: List<String> = emptyList(),
)

internal const val RADIO_SONG_HISTORY_MAX_ENTRIES = 500
internal const val RADIO_SONG_HISTORY_DEDUPE_WINDOW_MILLIS = 30L * 60L * 1000L
internal const val RADIO_SONG_HISTORY_MAX_STATION_UUID_CHARS = 100
internal const val RADIO_SONG_HISTORY_MAX_STATION_NAME_CHARS = 200
internal const val RADIO_SONG_HISTORY_MAX_ARTIST_CHARS = 400
internal const val RADIO_SONG_HISTORY_MAX_TITLE_CHARS = 400

private val radioHistoryPlaceholderArtists =
    setOf(
        "unknown",
        "unknown artist",
        "unknown title",
        "unknown unknown",
        "unknown artist unknown",
        "unknown artist unknown title",
        "unknown unknown title",
        "n a",
        "na",
        "null",
        "publicidade",
        "anuncio",
        "advertisement",
        "advertising",
        "commercial",
        "spot",
    )

private val radioHistoryAdTokens =
    listOf(
        "publicidade",
        "anuncio",
        "advertisement",
        "advertising",
        "commercial",
        "spot",
    )

internal fun sanitizeRadioSongText(raw: String, maxChars: Int): String =
    raw.trim()
        .trim('\uFEFF', '\u0000')
        .filterNot(Char::isISOControl)
        .trim()
        .take(maxChars)
        .trim()

private val radioSongCombiningMarks = Regex("\\p{M}+")
private val radioSongFeaturingBrackets =
    Regex(
        "\\((?:[^)]*\\b(?:feat|ft|featuring|prod|produced)\\b[^)]*)\\)",
        RegexOption.IGNORE_CASE,
    )
private val radioSongVariantTail =
    Regex(
        "\\b(?:feat|ft|featuring|prod|produced)\\b[\\s\\S]*$",
        RegexOption.IGNORE_CASE,
    )

/** Unicode-safe radio song/artist normalization shared by keys and library matching. */
internal fun radioSongNormalizeText(
    value: String,
    maxChars: Int = RADIO_SONG_HISTORY_MAX_ARTIST_CHARS,
): String {
    val capped = sanitizeRadioSongText(value, maxChars)
    if (capped.isEmpty()) return ""
    val stripped =
        Normalizer.normalize(capped, Normalizer.Form.NFD)
            .replace(radioSongCombiningMarks, "")
    val prepared =
        stripped.lowercase(Locale.ROOT)
            .replace('&', ' ')
            .replace(radioSongFeaturingBrackets, " ")
            .replace(radioSongVariantTail, " ")
    val normalized = StringBuilder(prepared.length)
    var pendingSpace = false
    for (ch in prepared) {
        if (Character.isLetterOrDigit(ch)) {
            if (pendingSpace && normalized.isNotEmpty()) normalized.append(' ')
            normalized.append(ch)
            pendingSpace = false
        } else {
            pendingSpace = true
        }
    }
    return normalized.toString()
}

/** Stable radio song identity using the Unicode-safe radio normalizer. */
internal fun radioSongKey(artist: String, title: String): String {
    val artistKey = radioSongNormalizeText(artist, RADIO_SONG_HISTORY_MAX_ARTIST_CHARS)
    val titleKey = radioSongNormalizeText(title, RADIO_SONG_HISTORY_MAX_TITLE_CHARS)
    if (titleKey.isEmpty()) return ""
    return "a:$artistKey|t:$titleKey"
}

/**
 * Narrow guard used only by the radio song history so ads and placeholder metadata
 * never enter the persisted history or trigger the discovery callback. It does not
 * change the now-playing parser output shown by the radio screen.
 */
internal fun isRadioHistoryAdOrPlaceholder(artist: String, title: String): Boolean {
    val artistKey = radioSongNormalizeText(artist, RADIO_SONG_HISTORY_MAX_ARTIST_CHARS)
    val titleKey = radioSongNormalizeText(title, RADIO_SONG_HISTORY_MAX_TITLE_CHARS)
    if (titleKey.isEmpty()) return true
    if (artistKey in radioHistoryPlaceholderArtists) return true
    return radioHistoryAdTokens.any { token ->
        titleKey == token || titleKey.startsWith("$token ")
    }
}

/**
 * Creates the local radio history/wishlist tables and indexes idempotently. These tables
 * are intentionally local-only: they are not part of [LibraryState], export or cloud sync.
 */
internal fun createRadioHistoryStorage(db: SqlDatabase) {
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS radio_song_history(id INTEGER PRIMARY KEY AUTOINCREMENT,station_uuid TEXT NOT NULL,station_name TEXT NOT NULL DEFAULT '',artist TEXT NOT NULL DEFAULT '',title TEXT NOT NULL,song_key TEXT NOT NULL,first_seen_at INTEGER NOT NULL,last_seen_at INTEGER NOT NULL,seen_count INTEGER NOT NULL DEFAULT 1,UNIQUE(station_uuid,song_key))"
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS radio_song_history_last_seen ON radio_song_history(last_seen_at DESC, id DESC)"
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS radio_song_history_song_key ON radio_song_history(song_key)"
    )
    db.execSQL(
        "CREATE TABLE IF NOT EXISTS radio_song_wishlist(song_key TEXT PRIMARY KEY,artist TEXT NOT NULL DEFAULT '',title TEXT NOT NULL,station_uuid TEXT NOT NULL DEFAULT '',station_name TEXT NOT NULL DEFAULT '',created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)"
    )
    db.execSQL(
        "CREATE INDEX IF NOT EXISTS radio_song_wishlist_updated ON radio_song_wishlist(updated_at DESC)"
    )
}

/**
 * Synchronous SQLite store for the local "Heard on the radio" history and wishlist.
 * Callers must run this off the UI thread. All methods are defensive and never throw
 * on malformed input or database failure.
 */
class RadioSongHistoryStore(
    private val db: SqlDatabase,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val MAX_ENTRIES = 500
        const val DEDUPE_WINDOW_MILLIS = 30L * 60L * 1000L
        const val MAX_STATION_UUID_CHARS = 100
        const val MAX_STATION_NAME_CHARS = 200
        const val MAX_ARTIST_CHARS = 400
        const val MAX_TITLE_CHARS = 400
        const val MAX_WISHLIST = MAX_ENTRIES
    }

    fun record(
        stationUuid: String,
        stationName: String,
        artist: String,
        title: String,
        timestamp: Long = nowMillis(),
    ): Boolean =
        safe(false) {
            val uuid =
                sanitizeRadioSongText(stationUuid, MAX_STATION_UUID_CHARS)
            val name =
                sanitizeRadioSongText(stationName, MAX_STATION_NAME_CHARS)
            val cleanArtist = sanitizeRadioSongText(artist, MAX_ARTIST_CHARS)
            val cleanTitle = sanitizeRadioSongText(title, MAX_TITLE_CHARS)
            if (uuid.isEmpty() || cleanTitle.isEmpty()) return@safe false
            val key = radioSongKey(cleanArtist, cleanTitle)
            if (key.isEmpty() || isRadioHistoryAdOrPlaceholder(cleanArtist, cleanTitle)) {
                return@safe false
            }
            db.transaction {
                val existing =
                    rawQuery(
                            "SELECT id,last_seen_at FROM radio_song_history WHERE station_uuid=? AND song_key=?",
                            arrayOf(uuid, key),
                        )
                        .use { cursor ->
                            if (cursor.moveToFirst()) {
                                cursor.getLong(0) to cursor.getLong(1)
                            } else {
                                null
                            }
                        }
                var changed = false
                if (existing != null) {
                    val (id, lastSeenAt) = existing
                    val elapsed = timestamp - lastSeenAt
                    if (
                        timestamp > lastSeenAt &&
                            elapsed >= 0 &&
                            elapsed >= DEDUPE_WINDOW_MILLIS
                    ) {
                        execSQL(
                            "UPDATE radio_song_history SET last_seen_at=?,station_name=?,artist=?,title=?,seen_count=seen_count+1 WHERE id=?",
                            arrayOf<Any?>(
                                timestamp,
                                name,
                                cleanArtist,
                                cleanTitle,
                                id,
                            ),
                        )
                        changed = true
                    }
                } else {
                    insertOrThrow(
                        "radio_song_history",
                        null,
                        Values().apply {
                            put("station_uuid", uuid)
                            put("station_name", name)
                            put("artist", cleanArtist)
                            put("title", cleanTitle)
                            put("song_key", key)
                            put("first_seen_at", timestamp)
                            put("last_seen_at", timestamp)
                            put("seen_count", 1)
                        },
                    )
                    changed = true
                }
                if (changed) pruneLocked()
                changed
            }
        }

    private fun pruneLocked() {
        val protected =
            db.rawQuery(
                    "SELECT COUNT(*) FROM radio_song_history WHERE song_key IN (SELECT song_key FROM radio_song_wishlist)",
                    null,
                )
                .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        val allowedNonWishlist = (MAX_ENTRIES - protected).coerceAtLeast(0)
        db.execSQL(
            "DELETE FROM radio_song_history WHERE song_key NOT IN (SELECT song_key FROM radio_song_wishlist) AND id NOT IN (SELECT id FROM radio_song_history WHERE song_key NOT IN (SELECT song_key FROM radio_song_wishlist) ORDER BY last_seen_at DESC, id DESC LIMIT $allowedNonWishlist)"
        )
    }

    fun history(limit: Int = MAX_ENTRIES): List<RadioSongHistoryEntry> =
        historyOrNull(limit) ?: emptyList()

    internal fun historyOrNull(limit: Int = MAX_ENTRIES): List<RadioSongHistoryEntry>? =
        try {
            val bounded = limit.coerceIn(0, MAX_ENTRIES)
            if (bounded == 0) {
                emptyList()
            } else {
                db.rawQuery(
                        "SELECT id,station_uuid,station_name,artist,title,song_key,first_seen_at,last_seen_at,seen_count FROM radio_song_history ORDER BY last_seen_at DESC, id DESC LIMIT $bounded",
                        null,
                    )
                    .use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) {
                                add(
                                    RadioSongHistoryEntry(
                                        id = cursor.getLong(0),
                                        stationUuid = cursor.getString(1),
                                        stationName = cursor.getString(2),
                                        artist = cursor.getString(3),
                                        title = cursor.getString(4),
                                        songKey = cursor.getString(5),
                                        firstSeenAt = cursor.getLong(6),
                                        lastSeenAt = cursor.getLong(7),
                                        seenCount = cursor.getInt(8),
                                    )
                                )
                            }
                        }
                    }
            }
        } catch (_: Exception) {
            null
        }

    fun count(): Int =
        safe(0) {
            db.rawQuery("SELECT COUNT(*) FROM radio_song_history", null).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
        }

    fun wishlistKeys(): Set<String> = wishlistKeysOrNull() ?: emptySet()

    internal fun wishlistKeysOrNull(): Set<String>? =
        try {
            db.rawQuery(
                    "SELECT song_key FROM radio_song_wishlist ORDER BY updated_at DESC",
                    null,
                )
                .use { cursor ->
                    buildSet {
                        while (cursor.moveToNext()) add(cursor.getString(0))
                    }
                }
        } catch (_: Exception) {
            null
        }

    fun wishlist(): List<RadioSongWish> =
        safe(emptyList()) {
            db.rawQuery(
                    "SELECT song_key,artist,title,station_uuid,station_name,created_at,updated_at FROM radio_song_wishlist ORDER BY updated_at DESC, song_key ASC",
                    null,
                )
                .use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) {
                            add(
                                RadioSongWish(
                                    songKey = cursor.getString(0),
                                    artist = cursor.getString(1),
                                    title = cursor.getString(2),
                                    stationUuid = cursor.getString(3),
                                    stationName = cursor.getString(4),
                                    createdAt = cursor.getLong(5),
                                    updatedAt = cursor.getLong(6),
                                )
                            )
                        }
                    }
                }
        }

    fun toggleWishlist(
        entry: RadioSongHistoryEntry,
        timestamp: Long = nowMillis(),
    ): Boolean =
        toggleWishlist(
            songKey = entry.songKey,
            artist = entry.artist,
            title = entry.title,
            stationUuid = entry.stationUuid,
            stationName = entry.stationName,
            timestamp = timestamp,
        )

    fun toggleWishlist(
        songKey: String,
        artist: String = "",
        title: String = "",
        stationUuid: String = "",
        stationName: String = "",
        timestamp: Long = nowMillis(),
    ): Boolean =
        toggleWishlistResult(
            songKey = songKey,
            artist = artist,
            title = title,
            stationUuid = stationUuid,
            stationName = stationName,
            timestamp = timestamp,
        ) ?: false

    internal fun toggleWishlistResult(
        songKey: String,
        artist: String = "",
        title: String = "",
        stationUuid: String = "",
        stationName: String = "",
        timestamp: Long = nowMillis(),
    ): Boolean? =
        try {
            val cleanArtist = sanitizeRadioSongText(artist, MAX_ARTIST_CHARS)
            val cleanTitle = sanitizeRadioSongText(title, MAX_TITLE_CHARS)
            val key =
                sanitizeRadioSongText(songKey, RADIO_SONG_HISTORY_MAX_ARTIST_CHARS * 3)
                    .ifEmpty { radioSongKey(cleanArtist, cleanTitle) }
            if (key.isEmpty()) {
                false
            } else {
                val uuid =
                    sanitizeRadioSongText(stationUuid, MAX_STATION_UUID_CHARS)
                val name =
                    sanitizeRadioSongText(stationName, MAX_STATION_NAME_CHARS)
                db.transaction {
                    val exists =
                        rawQuery(
                                "SELECT 1 FROM radio_song_wishlist WHERE song_key=?",
                                arrayOf(key),
                            )
                            .use { it.moveToFirst() }
                    if (exists) {
                        delete("radio_song_wishlist", "song_key=?", arrayOf(key))
                        false
                    } else {
                        val wishCount =
                            rawQuery("SELECT COUNT(*) FROM radio_song_wishlist", null)
                                .use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
                        if (wishCount >= MAX_WISHLIST) {
                            val excess = wishCount - MAX_WISHLIST + 1
                            execSQL(
                                "DELETE FROM radio_song_wishlist WHERE song_key IN (SELECT song_key FROM radio_song_wishlist ORDER BY updated_at ASC, song_key ASC LIMIT $excess)"
                            )
                        }
                        insertOrThrow(
                            "radio_song_wishlist",
                            null,
                            Values().apply {
                                put("song_key", key)
                                put("artist", cleanArtist)
                                put("title", cleanTitle)
                                put("station_uuid", uuid)
                                put("station_name", name)
                                put("created_at", timestamp)
                                put("updated_at", timestamp)
                            },
                        )
                        true
                    }
                }
            }
        } catch (_: Exception) {
            null
        }

    fun clearAll() {
        clearAllResult()
    }

    internal fun clearAllResult(): Boolean =
        try {
            db.transaction {
                execSQL("DELETE FROM radio_song_history")
                execSQL("DELETE FROM radio_song_wishlist")
            }
            true
        } catch (_: Exception) {
            false
        }

    private inline fun <T> safe(default: T, block: () -> T): T =
        try {
            block()
        } catch (_: Exception) {
            default
        }
}
