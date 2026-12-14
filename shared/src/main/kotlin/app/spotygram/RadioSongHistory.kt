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

data class RadioSongStationOccurrence(
    val stationUuid: String,
    val stationName: String,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val seenCount: Int,
)

data class RadioSongHistoryGroup(
    val songKey: String,
    val artist: String,
    val title: String,
    val occurrences: List<RadioSongStationOccurrence>,
)

fun RadioSongHistoryGroup.totalSeenCount(): Int = occurrences.sumOf { it.seenCount }

fun RadioSongHistoryGroup.stationCount(): Int = occurrences.size

fun groupRadioSongHistory(entries: List<RadioSongHistoryEntry>): List<RadioSongHistoryGroup> {
    if (entries.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, MutableList<RadioSongHistoryEntry>>()
    for (entry in entries) {
        val key = entry.songKey.ifBlank { radioSongKey(entry.artist, entry.title) }
        grouped.getOrPut(key) { mutableListOf() }.add(entry)
    }
    return grouped.map { (key, groupEntries) ->
            val ordered =
                groupEntries.sortedWith(
                    compareByDescending<RadioSongHistoryEntry> { it.lastSeenAt }
                        .thenByDescending { it.id }
                        .thenByDescending { it.firstSeenAt }
                )
            val artist =
                ordered.firstOrNull { it.artist.isNotBlank() }?.artist
                    ?: ordered.firstOrNull()?.artist.orEmpty()
            val title =
                ordered.firstOrNull { it.title.isNotBlank() }?.title
                    ?: ordered.firstOrNull()?.title.orEmpty()
            val perStation = LinkedHashMap<String, MutableList<RadioSongHistoryEntry>>()
            for (entry in ordered) {
                val stationKey =
                    if (entry.stationUuid.isNotBlank()) {
                        "uuid:${entry.stationUuid}"
                    } else {
                        val normalizedName =
                            radioSongNormalizeText(
                                entry.stationName,
                                RADIO_SONG_HISTORY_MAX_STATION_NAME_CHARS,
                            )
                        "name:$normalizedName:${entry.stationUuid}"
                    }
                perStation.getOrPut(stationKey) { mutableListOf() }.add(entry)
            }
            val occurrences =
                perStation.values
                    .map { stationEntries ->
                        val latest = stationEntries.first()
                        RadioSongStationOccurrence(
                            stationUuid =
                                stationEntries.firstOrNull { it.stationUuid.isNotBlank() }
                                    ?.stationUuid ?: latest.stationUuid,
                            stationName =
                                stationEntries.firstOrNull { it.stationName.isNotBlank() }
                                    ?.stationName.orEmpty(),
                            firstSeenAt = stationEntries.minOf { it.firstSeenAt },
                            lastSeenAt = stationEntries.maxOf { it.lastSeenAt },
                            seenCount = stationEntries.sumOf { it.seenCount },
                        )
                    }
                    .sortedWith(
                        compareByDescending<RadioSongStationOccurrence> { it.lastSeenAt }
                            .thenBy { it.stationUuid }
                            .thenBy { it.stationName }
                    )
            RadioSongHistoryGroup(
                songKey = key,
                artist = artist,
                title = title,
                occurrences = occurrences,
            )
        }
        .sortedWith(
            compareByDescending<RadioSongHistoryGroup> { group ->
                group.occurrences.maxOfOrNull { it.lastSeenAt } ?: Long.MIN_VALUE
            }.thenBy { it.songKey }
        )
}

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

private val radioHistoryStationGenericTokens =
    setOf(
        "radio",
        "fm",
        "am",
        "online",
        "live",
        "direto",
        "stream",
        "web",
        "oficial",
        "official",
        "portugal",
        "pt",
        "app",
        "mhz",
        "khz",
        "megahertz",
        "kilohertz",
    )

private val radioHistoryFrequencyUnitTokens =
    setOf(
        "mhz",
        "khz",
        "megahertz",
        "kilohertz",
    )

private val radioHistoryUrlTokens =
    setOf(
        "http",
        "https",
        "www",
        "com",
        "net",
        "org",
        "info",
        "html",
        "htm",
        "m3u",
        "m3u8",
        "aac",
        "mp3",
    )

private val radioHistoryDomainRegex =
    Regex(
        """(?i)(?:[a-z][a-z0-9+.-]*://)?(?:www\.)*((?:[\p{L}\p{N}-]+\.)+\p{L}{2,})(?::\d{1,5})?(?:[/?#]\S*)?"""
    )

private val radioHistoryUrlPattern =
    Regex(
        """(?i)^(?:[a-z][a-z0-9+.-]*://)?(?:www\.)*(?:[\p{L}\p{N}-]+\.)+\p{L}{2,}(?::\d{1,5})?(?:[/?#]\S*)?$"""
    )

private data class RadioHistoryStationBrand(
    val fullName: String,
    val brandName: String,
    val essentialTokens: List<String>,
    val joinedBrands: Set<String>,
    val essentialUsable: Boolean,
)

private fun radioHistoryTokens(value: String, maxChars: Int): List<String> =
    radioSongNormalizeText(value, maxChars).split(' ').filter { it.isNotEmpty() }

private fun isRadioHistoryNumericToken(token: String): Boolean =
    token.any(Char::isDigit)

private fun isRadioHistoryNumberOrFrequencyToken(token: String): Boolean {
    if (token.isEmpty()) return false
    if (token in radioHistoryFrequencyUnitTokens) return true
    if (token.all(Char::isDigit)) return true
    return token.length > 1 &&
        token.last() == 's' &&
        token.dropLast(1).all(Char::isDigit)
}

private fun isRadioHistoryStationNoiseToken(token: String): Boolean =
    token in radioHistoryStationGenericTokens ||
        token in radioHistoryUrlTokens ||
        isRadioHistoryNumberOrFrequencyToken(token)

private fun radioHistoryDomainHost(value: String): String? =
    radioHistoryDomainRegex.find(value.trim())?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }

private fun buildRadioHistoryStationBrand(rawName: String): RadioHistoryStationBrand? {
    val fullName =
        radioSongNormalizeText(rawName, RADIO_SONG_HISTORY_MAX_STATION_NAME_CHARS)
    if (fullName.length < 2) return null
    val brandName =
        radioSongNormalizeText(
                normalizedStationBrand(rawName),
                RADIO_SONG_HISTORY_MAX_STATION_NAME_CHARS,
            )
            .ifEmpty { fullName }
    if (brandName.length < 2) return null
    val fullTokens = fullName.split(' ').filter { it.isNotEmpty() }
    val brandTokens = brandName.split(' ').filter { it.isNotEmpty() }
    val essentialTokens =
        brandTokens.filterNot { isRadioHistoryStationNoiseToken(it) }
    val essentialWithoutGenericFull =
        fullTokens.filterNot { isRadioHistoryStationNoiseToken(it) }
    val joinedBrands =
        buildSet {
            add(brandTokens.joinToString(""))
            add(fullTokens.joinToString(""))
            if (essentialTokens.isNotEmpty()) add(essentialTokens.joinToString(""))
            if (essentialWithoutGenericFull.isNotEmpty()) {
                add(essentialWithoutGenericFull.joinToString(""))
            }
        }
    val essentialUsable =
        essentialTokens.isNotEmpty() && essentialTokens.joinToString("").length >= 2
    return RadioHistoryStationBrand(
        fullName = fullName,
        brandName = brandName,
        essentialTokens = essentialTokens,
        joinedBrands = joinedBrands,
        essentialUsable = essentialUsable,
    )
}

private fun radioHistoryStationTokensMatch(
    rawTokens: List<String>,
    station: RadioHistoryStationBrand,
): Boolean {
    if (!station.essentialUsable) return false
    val essential = station.essentialTokens
    val filtered = ArrayList<String>(rawTokens.size)
    for (token in rawTokens) {
        when {
            token in essential -> filtered.add(token)
            token in radioHistoryStationGenericTokens -> Unit
            token in radioHistoryUrlTokens -> Unit
            isRadioHistoryNumericToken(token) -> Unit
            token in radioHistoryFrequencyUnitTokens -> Unit
            else -> filtered.add(token)
        }
    }
    if (filtered == essential) return true
    if (filtered.size == 1 && filtered[0] in station.joinedBrands) return true
    return false
}

private fun matchesRadioHistoryStationValue(
    rawValue: String,
    maxChars: Int,
    station: RadioHistoryStationBrand,
): Boolean {
    val normalized = radioSongNormalizeText(rawValue, maxChars)
    if (normalized.isEmpty()) return false
    if (normalized == station.fullName || normalized == station.brandName) return true
    if (!station.essentialUsable) return false
    val candidates = ArrayList<List<String>>()
    val rawTokens = normalized.split(' ').filter { it.isNotEmpty() }
    if (rawTokens.isNotEmpty()) candidates.add(rawTokens)
    val brandCut =
        radioSongNormalizeText(normalizedStationBrand(rawValue), maxChars)
    if (brandCut.isNotEmpty() && brandCut != normalized) {
        val cutTokens = brandCut.split(' ').filter { it.isNotEmpty() }
        if (cutTokens.isNotEmpty()) candidates.add(cutTokens)
    }
    val host = radioHistoryDomainHost(rawValue)
    if (host != null) {
        val labels =
            host.split('.')
                .map { radioSongNormalizeText(it, maxChars) }
                .filter { it.isNotEmpty() }
        if (labels.isNotEmpty()) {
            candidates.add(labels.flatMap { it.split(' ') }.filter { it.isNotEmpty() })
            for (label in labels) {
                if (label in station.joinedBrands) return true
                if (station.essentialTokens.size == 1 && label == station.essentialTokens[0]) {
                    return true
                }
            }
        }
    }
    return candidates.any { radioHistoryStationTokensMatch(it, station) }
}

private fun isRadioHistoryGenericStationMetadata(value: String, maxChars: Int): Boolean {
    val raw = sanitizeRadioSongText(value, maxChars)
    if (raw.isEmpty()) return false
    if (radioHistoryUrlPattern.matches(raw)) return true
    val tokens = radioHistoryTokens(raw, maxChars)
    if (tokens.isEmpty()) return false
    var genericCount = 0
    var hasSignal = false
    for (token in tokens) {
        when {
            token in radioHistoryFrequencyUnitTokens -> {
                genericCount += 1
                hasSignal = true
            }
            token in radioHistoryStationGenericTokens -> genericCount += 1
            token in radioHistoryUrlTokens -> {
                genericCount += 1
                hasSignal = true
            }
            isRadioHistoryNumberOrFrequencyToken(token) -> hasSignal = true
            else -> return false
        }
    }
    if (genericCount == 0) return false
    return hasSignal
}

internal fun isRadioHistoryStationMetadata(
    artist: String,
    title: String,
    station: RadioStation?,
    fallbackStationName: String = "",
): Boolean =
    isRadioHistoryStationMetadata(
        artist,
        title,
        station?.name.orEmpty(),
        fallbackStationName,
    )

internal fun isRadioHistoryStationMetadata(
    artist: String,
    title: String,
    stationName: String,
    fallbackStationName: String = "",
): Boolean {
    if (isRadioHistoryGenericStationMetadata(title, RADIO_SONG_HISTORY_MAX_TITLE_CHARS)) {
        return true
    }
    if (isRadioHistoryGenericStationMetadata(artist, RADIO_SONG_HISTORY_MAX_ARTIST_CHARS)) {
        return true
    }
    val stations =
        listOf(stationName, fallbackStationName)
            .mapNotNull { buildRadioHistoryStationBrand(it) }
            .distinctBy { it.fullName to it.brandName }
    if (stations.isEmpty()) return false
    return stations.any { station ->
        matchesRadioHistoryStationValue(
            artist,
            RADIO_SONG_HISTORY_MAX_ARTIST_CHARS,
            station,
        ) ||
            matchesRadioHistoryStationValue(
                title,
                RADIO_SONG_HISTORY_MAX_TITLE_CHARS,
                station,
            )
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
            if (
                key.isEmpty() ||
                    isRadioHistoryAdOrPlaceholder(cleanArtist, cleanTitle) ||
                    isRadioHistoryStationMetadata(cleanArtist, cleanTitle, name)
            ) {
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

    fun pruneStationMetadata(): Int =
        safe(0) {
            db.transaction {
                val historyIds = mutableListOf<Long>()
                db.rawQuery(
                        "SELECT id,station_name,artist,title FROM radio_song_history ORDER BY id ASC",
                        null,
                    )
                    .use { cursor ->
                        while (cursor.moveToNext()) {
                            if (
                                isRadioHistoryStationMetadata(
                                    cursor.getString(2),
                                    cursor.getString(3),
                                    cursor.getString(1),
                                )
                            ) {
                                historyIds.add(cursor.getLong(0))
                            }
                        }
                    }
                val wishlistKeys = mutableListOf<String>()
                db.rawQuery(
                        "SELECT song_key,station_name,artist,title FROM radio_song_wishlist ORDER BY updated_at DESC, song_key ASC",
                        null,
                    )
                    .use { cursor ->
                        while (cursor.moveToNext()) {
                            if (
                                isRadioHistoryStationMetadata(
                                    cursor.getString(2),
                                    cursor.getString(3),
                                    cursor.getString(1),
                                )
                            ) {
                                wishlistKeys.add(cursor.getString(0))
                            }
                        }
                    }
                var removed = 0
                for (id in historyIds) {
                    execSQL("DELETE FROM radio_song_history WHERE id=?", arrayOf<Any?>(id))
                    removed += 1
                }
                for (key in wishlistKeys) {
                    execSQL(
                        "DELETE FROM radio_song_wishlist WHERE song_key=?",
                        arrayOf<Any?>(key),
                    )
                    removed += 1
                }
                removed
            }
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
                if (isRadioHistoryStationMetadata(cleanArtist, cleanTitle, name)) {
                    false
                } else {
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
                                    .use { cursor ->
                                        if (cursor.moveToFirst()) cursor.getInt(0) else 0
                                    }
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
