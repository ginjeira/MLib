package app.spotygram

import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class LibraryRepairResult(
    val relinked: Int = 0,
    val removed: Int = 0,
    val unavailable: Int = 0,
    val errors: List<String> = emptyList(),
)

/** Identity rules shared by acquisition dedup and repair of legacy temporary message rows. */
internal object TrackIdentityRepair {
    private val spaces = Regex("\\s+")

    fun isTemporaryMessageId(messageId: Long): Boolean = messageId <= 0L

    fun isTemporaryCandidate(track: Track): Boolean =
        track.chatId > 0L &&
            track.profileUserId == 0L &&
            !track.imported &&
            isTemporaryMessageId(track.messageId)

    private fun normalized(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(spaces, " ")

    fun sameFile(first: Track, second: Track): Boolean =
        first.fileKey.isNotEmpty() && first.fileKey == second.fileKey ||
            first.remoteId.isNotEmpty() && first.remoteId == second.remoteId

    fun sameMetadata(first: Track, second: Track): Boolean {
        if (normalized(first.title).isEmpty() || normalized(first.title) != normalized(second.title))
            return false
        if (normalized(first.artist) != normalized(second.artist)) return false
        if (first.duration != second.duration || first.size != second.size) return false
        return first.duration > 0 || first.size > 0 || second.duration > 0 || second.size > 0
    }

    fun confirmedSibling(
        stale: Track,
        tracks: List<Track>,
        staleIds: Set<String>,
    ): Track? {
        if (stale.chatId <= 0L || stale.profileUserId != 0L || stale.imported) return null
        return tracks
            .asSequence()
            .filter { candidate ->
                candidate.id != stale.id &&
                    candidate.id !in staleIds &&
                    candidate.chatId == stale.chatId &&
                    candidate.profileUserId == 0L &&
                    !candidate.imported &&
                    !isTemporaryMessageId(candidate.messageId) &&
                    candidate.id == "${candidate.chatId}:${candidate.messageId}" &&
                    (candidate.available || validAudioCopy(candidate.path, candidate.size)) &&
                    (sameFile(stale, candidate) || sameMetadata(stale, candidate))
            }
            .sortedWith(
                compareByDescending<Track> { sameFile(stale, it) }
                    .thenByDescending { validAudioCopy(it.path, it.size) }
                    .thenByDescending { it.available }
                    .thenByDescending { it.date }
                    .thenBy { it.id }
            )
            .firstOrNull()
    }
}

class Library(private val platform: Platform) : AutoCloseable {
    val state = MutableStateFlow(LibraryState())
    val sync: LibrarySync = LibrarySync(platform, { writableDatabase }, { reload() })
    private val publishing = Mutex()
    private val storage = lazy {
        platform.openDatabase("library.db", 24, ::onCreate, ::onUpgrade, ::onOpen)
    }
    private val loudnessStorage = lazy { LoudnessStore(database) }
    internal val podcastStore by lazy { PodcastStore(writableDatabase) }
    internal val radioSongHistoryStore by lazy { RadioSongHistoryStore(writableDatabase) }
    internal val crossfadeEnvelopeStore by lazy { CrossfadeEnvelopeStore(writableDatabase) }
    internal val automationStore by lazy { AutomationStore(writableDatabase) }
    internal val mixAnalysisStore by lazy { MixAnalysisStore(writableDatabase) }
    private val database
        get() = storage.value

    private val readableDatabase
        get() = database

    private val writableDatabase
        get() = database

    override fun close() {
        if (storage.isInitialized()) database.close()
    }

    private fun onCreate(db: SqlDatabase) {
        db.execSQL(
            "CREATE TABLE tracks(id TEXT PRIMARY KEY,chat INTEGER,message INTEGER,file INTEGER,title TEXT,artist TEXT,duration INTEGER,size INTEGER,source TEXT,date INTEGER,art TEXT DEFAULT '',path TEXT DEFAULT '',liked INTEGER DEFAULT 0,available INTEGER DEFAULT 1,document INTEGER DEFAULT 0,file_key TEXT DEFAULT '',remote_id TEXT DEFAULT '',saved INTEGER DEFAULT 0,profile_user INTEGER NOT NULL DEFAULT 0,profile_position INTEGER NOT NULL DEFAULT -1,year INTEGER NOT NULL DEFAULT 0,genre TEXT NOT NULL DEFAULT '',year_source TEXT NOT NULL DEFAULT '',year_locked INTEGER NOT NULL DEFAULT 0,genre_source TEXT NOT NULL DEFAULT '',genre_locked INTEGER NOT NULL DEFAULT 0,origin_chat INTEGER DEFAULT 0,origin_message INTEGER DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX tracks_file ON tracks(file)")
        db.execSQL("CREATE INDEX tracks_chat ON tracks(chat)")
        db.execSQL("CREATE INDEX tracks_year ON tracks(year)")
        db.execSQL("CREATE INDEX tracks_genre ON tracks(genre)")
        createMetadataHistoryStorage(db)
        db.execSQL(
            "CREATE TABLE sources(id INTEGER PRIMARY KEY,title TEXT,cursor INTEGER DEFAULT 0,complete INTEGER DEFAULT 0,document_cursor INTEGER DEFAULT 0,documents_complete INTEGER DEFAULT 0,newest INTEGER DEFAULT 0,document_newest INTEGER DEFAULT 0)"
        )
        db.execSQL("CREATE TABLE playlists(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,description TEXT NOT NULL DEFAULT '',cover_url TEXT NOT NULL DEFAULT '',created_at INTEGER NOT NULL DEFAULT 0,updated_at INTEGER NOT NULL DEFAULT 0,position INTEGER NOT NULL DEFAULT 0,mix_enabled INTEGER NOT NULL DEFAULT 0)")
        db.execSQL(
            "CREATE TABLE playlist_tracks(playlist INTEGER,track TEXT,position INTEGER,PRIMARY KEY(playlist,track))"
        )
        db.execSQL("CREATE TABLE downloads(track TEXT PRIMARY KEY,position INTEGER)")
        createTemporaryStorage(db)
        createPlaybackProgress(db)
        createProfileStorage(db)
        createAlbumStorage(db)
        createLoudnessStorage(db)
        createPodcastStorage(db)
        createRadioHistoryStorage(db)
        createCrossfadeEnvelopeStorage(db)
        createAutomationStorage(db)
        createMixAnalysisStorage(db)
        sync.install(db)
    }

    private fun onUpgrade(db: SqlDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 14) addTrackFacetStorage(db)
        if (oldVersion < 5) createPlaybackProgress(db)
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE tracks ADD COLUMN file_key TEXT DEFAULT ''")
            db.execSQL("ALTER TABLE tracks ADD COLUMN remote_id TEXT DEFAULT ''")
            db.execSQL("ALTER TABLE tracks ADD COLUMN saved INTEGER DEFAULT 0")
            db.execSQL(
                "UPDATE tracks SET saved=1 WHERE chat=0 OR path!='' OR id IN (SELECT track FROM downloads)"
            )
            createTemporaryStorage(db)
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE sources ADD COLUMN newest INTEGER DEFAULT 0")
            db.execSQL("ALTER TABLE sources ADD COLUMN document_newest INTEGER DEFAULT 0")
        }
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE tracks ADD COLUMN document INTEGER DEFAULT 0")
            db.execSQL("ALTER TABLE sources ADD COLUMN document_cursor INTEGER DEFAULT 0")
            db.execSQL("ALTER TABLE sources ADD COLUMN documents_complete INTEGER DEFAULT 0")
        }
        if (oldVersion < 8) {
            db.execSQL("ALTER TABLE tracks ADD COLUMN profile_user INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE tracks ADD COLUMN profile_position INTEGER NOT NULL DEFAULT -1")
            createProfileStorage(db)
        }
        if (oldVersion < 10) createAlbumStorage(db)
        if (oldVersion < 11) {
            fun hasPlaylistColumn(name: String): Boolean =
                db.rawQuery("PRAGMA table_info(playlists)", null).use { cursor ->
                    var found = false
                    while (cursor.moveToNext()) if (cursor.getString(1) == name) found = true
                    found
                }
            if (!hasPlaylistColumn("description"))
                db.execSQL("ALTER TABLE playlists ADD COLUMN description TEXT NOT NULL DEFAULT ''")
            if (!hasPlaylistColumn("cover_url"))
                db.execSQL("ALTER TABLE playlists ADD COLUMN cover_url TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 23) ensurePlaylistMixStorage(db)
        if (oldVersion < 24) ensureTrackOriginStorage(db)
        if (oldVersion < 6) sync.install(db)
        if (oldVersion < 7) sync.migrate(db)
        if (oldVersion < 11) sync.migratePlaylistMetadata(db)
        if (oldVersion < 12) {
            fun hasPlaylistColumn(name: String): Boolean =
                db.rawQuery("PRAGMA table_info(playlists)", null).use { cursor ->
                    var found = false
                    while (cursor.moveToNext()) if (cursor.getString(1) == name) found = true
                    found
                }
            if (!hasPlaylistColumn("created_at"))
                db.execSQL("ALTER TABLE playlists ADD COLUMN created_at INTEGER NOT NULL DEFAULT 0")
            if (!hasPlaylistColumn("updated_at"))
                db.execSQL("ALTER TABLE playlists ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0")
            val now = System.currentTimeMillis()
            db.execSQL(
                "UPDATE playlists SET created_at=?, updated_at=? WHERE created_at=0",
                arrayOf<Any>(now, now),
            )
        }
        if (oldVersion < 13) {
            fun hasPlaylistColumn(name: String): Boolean =
                db.rawQuery("PRAGMA table_info(playlists)", null).use { cursor ->
                    var found = false
                    while (cursor.moveToNext()) if (cursor.getString(1) == name) found = true
                    found
                }
            if (!hasPlaylistColumn("position"))
                db.execSQL("ALTER TABLE playlists ADD COLUMN position INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 14) backfillTrackFacets(db)
        if (oldVersion < 15) {
            // Must run after the schema 14 facet backfill so values it inherits from an
            // album are also stamped as legacy provenance.
            addTrackMetadataStorage(db)
            createMetadataHistoryStorage(db)
            backfillTrackMetadataSources(db)
        }
        if (oldVersion < 16) createLoudnessStorage(db)
        if (oldVersion < 17) createPodcastStorage(db)
        if (oldVersion < 18) addPodcastShowOrder(db)
        if (oldVersion < 19) createRadioHistoryStorage(db)
        if (oldVersion < 20) createCrossfadeEnvelopeStorage(db)
        if (oldVersion < 21) createAutomationStorage(db)
        if (oldVersion < 22) createMixAnalysisStorage(db)
    }

    private fun ensureTrackOriginStorage(db: SqlDatabase) {
        fun hasTrackColumn(name: String): Boolean =
            db.rawQuery("PRAGMA table_info(tracks)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == name) found = true
                found
            }
        if (!hasTrackColumn("origin_chat"))
            db.execSQL("ALTER TABLE tracks ADD COLUMN origin_chat INTEGER DEFAULT 0")
        if (!hasTrackColumn("origin_message"))
            db.execSQL("ALTER TABLE tracks ADD COLUMN origin_message INTEGER DEFAULT 0")
    }

    private fun ensurePlaylistMixStorage(db: SqlDatabase) {
        val hasMixEnabled =
            db.rawQuery("PRAGMA table_info(playlists)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == "mix_enabled") found = true
                found
            }
        if (!hasMixEnabled)
            db.execSQL("ALTER TABLE playlists ADD COLUMN mix_enabled INTEGER NOT NULL DEFAULT 0")
    }

    private fun addTrackFacetStorage(db: SqlDatabase) {
        fun hasTrackColumn(name: String): Boolean =
            db.rawQuery("PRAGMA table_info(tracks)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == name) found = true
                found
            }
        if (!hasTrackColumn("year"))
            db.execSQL("ALTER TABLE tracks ADD COLUMN year INTEGER NOT NULL DEFAULT 0")
        if (!hasTrackColumn("genre"))
            db.execSQL("ALTER TABLE tracks ADD COLUMN genre TEXT NOT NULL DEFAULT ''")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_year ON tracks(year)")
        db.execSQL("CREATE INDEX IF NOT EXISTS tracks_genre ON tracks(genre)")
    }

    private fun backfillTrackFacets(db: SqlDatabase) {
        db.execSQL(
            "UPDATE tracks SET year=(SELECT CAST(a.year AS INTEGER) FROM album_tracks at JOIN albums a ON a.id=at.album_id WHERE at.track=tracks.id AND CAST(a.year AS INTEGER) BETWEEN 1000 AND 2100 ORDER BY at.position,at.album_id LIMIT 1) WHERE year=0 AND EXISTS(SELECT 1 FROM album_tracks at JOIN albums a ON a.id=at.album_id WHERE at.track=tracks.id AND CAST(a.year AS INTEGER) BETWEEN 1000 AND 2100)"
        )
        db.execSQL(
            "UPDATE tracks SET genre=(SELECT a.genre FROM album_tracks at JOIN albums a ON a.id=at.album_id WHERE at.track=tracks.id AND TRIM(a.genre)<>'' ORDER BY at.position,at.album_id LIMIT 1) WHERE TRIM(COALESCE(genre,''))='' AND EXISTS(SELECT 1 FROM album_tracks at JOIN albums a ON a.id=at.album_id WHERE at.track=tracks.id AND TRIM(a.genre)<>'')"
        )
    }

    /**
     * Adds per-field provenance/lock columns idempotently. A database stamped with a
     * previous version can be missing any subset of them and still be repaired.
     */
    private fun addTrackMetadataStorage(db: SqlDatabase) {
        fun hasTrackColumn(name: String): Boolean =
            db.rawQuery("PRAGMA table_info(tracks)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == name) found = true
                found
            }
        if (!hasTrackColumn("year_source"))
            db.execSQL("ALTER TABLE tracks ADD COLUMN year_source TEXT NOT NULL DEFAULT ''")
        if (!hasTrackColumn("year_locked"))
            db.execSQL("ALTER TABLE tracks ADD COLUMN year_locked INTEGER NOT NULL DEFAULT 0")
        if (!hasTrackColumn("genre_source"))
            db.execSQL("ALTER TABLE tracks ADD COLUMN genre_source TEXT NOT NULL DEFAULT ''")
        if (!hasTrackColumn("genre_locked"))
            db.execSQL("ALTER TABLE tracks ADD COLUMN genre_locked INTEGER NOT NULL DEFAULT 0")
    }

    /**
     * Stamps values that already existed before schema 15 as LEGACY. Idempotent: a source
     * that is already known (LEGACY, USER, TAG, ALBUM, ...) is never rewritten, and locks
     * are left untouched.
     */
    private fun backfillTrackMetadataSources(db: SqlDatabase) {
        db.execSQL(
            "UPDATE tracks SET year_source='LEGACY' WHERE year<>0 AND TRIM(COALESCE(year_source,''))=''"
        )
        db.execSQL(
            "UPDATE tracks SET genre_source='LEGACY' WHERE TRIM(COALESCE(genre,''))<>'' AND TRIM(COALESCE(genre_source,''))=''"
        )
    }

    private fun createMetadataHistoryStorage(db: SqlDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS metadata_jobs(id INTEGER PRIMARY KEY AUTOINCREMENT,kind TEXT NOT NULL DEFAULT '',started_at INTEGER NOT NULL DEFAULT 0,finished_at INTEGER NOT NULL DEFAULT 0,status TEXT NOT NULL DEFAULT '',applied_count INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS metadata_changes(job_id INTEGER NOT NULL,track TEXT NOT NULL,field TEXT NOT NULL,old_value TEXT NOT NULL DEFAULT '',new_value TEXT NOT NULL DEFAULT '',old_source TEXT NOT NULL DEFAULT '',new_source TEXT NOT NULL DEFAULT '',old_locked INTEGER NOT NULL DEFAULT 0,new_locked INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(job_id,track,field))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS metadata_changes_track ON metadata_changes(track)"
        )
    }

    private fun createAlbumStorage(db: SqlDatabase) {
        val hasAlbums = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='albums'",
            null,
        ).use { it.moveToFirst() }
        if (!hasAlbums) {
            db.execSQL("CREATE TABLE albums(id TEXT PRIMARY KEY,title TEXT NOT NULL,artist TEXT NOT NULL,year TEXT NOT NULL DEFAULT '',cover_url TEXT NOT NULL DEFAULT '',genre TEXT NOT NULL DEFAULT '',auto_detected INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,account INTEGER NOT NULL DEFAULT 0)")
        } else {
            // MIG-01: an early schema could already contain `albums` before the
            // account column existed. Add it (and backfill the current account
            // recorded in sync_meta) instead of failing every album query.
            val hasAccount = db.rawQuery("PRAGMA table_info(albums)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == "account") found = true
                found
            }
            if (!hasAccount) {
                db.execSQL("ALTER TABLE albums ADD COLUMN account INTEGER NOT NULL DEFAULT 0")
                val migrationAccount = runCatching {
                    db.rawQuery("SELECT value FROM sync_meta WHERE key='account'", null).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0).toLongOrNull() ?: 0L else 0L
                    }
                }.getOrDefault(0L)
                if (migrationAccount != 0L) {
                    db.execSQL("UPDATE albums SET account=?", arrayOf<Any>(migrationAccount))
                }
            }
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS albums_title_artist ON albums(title,artist)")

        val hasAlbumTracks = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='album_tracks'",
            null,
        ).use { it.moveToFirst() }
        if (!hasAlbumTracks) {
            db.execSQL("CREATE TABLE album_tracks(album_id TEXT NOT NULL REFERENCES albums(id) ON DELETE CASCADE,track TEXT NOT NULL,position INTEGER NOT NULL,PRIMARY KEY(album_id,track))")
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS album_tracks_track ON album_tracks(track)")
    }

    private fun createLoudnessStorage(db: SqlDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS loudness_tracks(content_key TEXT PRIMARY KEY,file_key TEXT NOT NULL DEFAULT '',content_hash TEXT NOT NULL DEFAULT '',source_size INTEGER NOT NULL DEFAULT 0,source_mtime INTEGER NOT NULL DEFAULT 0,lufs REAL,true_peak_dbtp REAL,sample_peak_dbfs REAL,analysis_version INTEGER NOT NULL DEFAULT 0,analyzed_at INTEGER NOT NULL DEFAULT 0,status TEXT NOT NULL DEFAULT '',error TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS loudness_albums(album_id TEXT PRIMARY KEY,account INTEGER NOT NULL DEFAULT 0,lufs REAL,true_peak_dbtp REAL,track_count INTEGER NOT NULL DEFAULT 0,member_fingerprint TEXT NOT NULL DEFAULT '',analysis_version INTEGER NOT NULL DEFAULT 0,analyzed_at INTEGER NOT NULL DEFAULT 0,status TEXT NOT NULL DEFAULT '',error TEXT NOT NULL DEFAULT '')"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS loudness_links(track_id TEXT PRIMARY KEY,content_key TEXT NOT NULL,updated_at INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS loudness_tracks_status ON loudness_tracks(status)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS loudness_links_content_key ON loudness_links(content_key)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS loudness_tracks_version ON loudness_tracks(analysis_version)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS loudness_albums_status ON loudness_albums(status)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS loudness_albums_version ON loudness_albums(analysis_version)"
        )
    }

    private fun createPodcastStorage(db: SqlDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS podcast_shows(id TEXT PRIMARY KEY,feed_url TEXT NOT NULL UNIQUE,title TEXT NOT NULL,author TEXT NOT NULL DEFAULT '',description TEXT NOT NULL DEFAULT '',image_url TEXT NOT NULL DEFAULT '',language TEXT NOT NULL DEFAULT '',explicit INTEGER NOT NULL DEFAULT 0,subscribed INTEGER NOT NULL DEFAULT 1,etag TEXT NOT NULL DEFAULT '',last_modified TEXT NOT NULL DEFAULT '',last_fetched_at INTEGER NOT NULL DEFAULT 0,last_error TEXT NOT NULL DEFAULT '',created_at INTEGER NOT NULL DEFAULT 0,updated_at INTEGER NOT NULL DEFAULT 0,sort_order INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS podcast_episodes(id TEXT PRIMARY KEY,show_id TEXT NOT NULL,guid TEXT NOT NULL DEFAULT '',title TEXT NOT NULL,description TEXT NOT NULL DEFAULT '',audio_url TEXT NOT NULL,mime_type TEXT NOT NULL DEFAULT '',duration_ms INTEGER NOT NULL DEFAULT 0,published_at INTEGER NOT NULL DEFAULT 0,image_url TEXT NOT NULL DEFAULT '',season INTEGER NOT NULL DEFAULT 0,episode_number INTEGER NOT NULL DEFAULT 0,explicit INTEGER NOT NULL DEFAULT 0,played INTEGER NOT NULL DEFAULT 0,position_ms INTEGER NOT NULL DEFAULT 0,created_at INTEGER NOT NULL DEFAULT 0,updated_at INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS podcast_shows_feed_url ON podcast_shows(feed_url)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS podcast_episodes_show ON podcast_episodes(show_id, published_at)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS podcast_shows_subscribed ON podcast_shows(subscribed)"
        )
    }

    /**
     * Adds the custom podcast ordering column idempotently: a database stamped with schema
     * 17 may already have been repaired, so only alter when the column is actually missing.
     */
    private fun addPodcastShowOrder(db: SqlDatabase) {
        val hasSortOrder =
            db.rawQuery("PRAGMA table_info(podcast_shows)", null).use { cursor ->
                var found = false
                while (cursor.moveToNext()) if (cursor.getString(1) == "sort_order") found = true
                found
            }
        if (!hasSortOrder)
            db.execSQL(
                "ALTER TABLE podcast_shows ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0"
            )
    }

    private fun createProfileStorage(db: SqlDatabase) {
        db.execSQL(
            "CREATE TABLE profiles(id INTEGER PRIMARY KEY,title TEXT NOT NULL,username TEXT NOT NULL DEFAULT '',photo TEXT NOT NULL DEFAULT '',selected INTEGER NOT NULL DEFAULT 0,audio_count INTEGER NOT NULL DEFAULT 0,loaded_at INTEGER NOT NULL DEFAULT 0,opened_at INTEGER NOT NULL DEFAULT 0)"
        )
        db.execSQL("CREATE INDEX tracks_profile ON tracks(profile_user,profile_position)")
    }

    private fun createPlaybackProgress(db: SqlDatabase) {
        db.execSQL(
            "CREATE TABLE playback_progress(track TEXT PRIMARY KEY REFERENCES tracks(id) ON DELETE CASCADE,position INTEGER NOT NULL,duration INTEGER NOT NULL,file_key TEXT NOT NULL,size INTEGER NOT NULL)"
        )
    }

    suspend fun playbackProgress(): Map<String, PlaybackProgress> =
        withContext(Dispatchers.IO) {
            buildMap {
                readableDatabase
                    .rawQuery(
                        "SELECT track,position,duration,file_key,size FROM playback_progress",
                        null,
                    )
                    .use { c ->
                        while (c.moveToNext()) put(
                            c.getString(0),
                            PlaybackProgress(
                                c.getLong(1),
                                c.getLong(2),
                                c.getString(3),
                                c.getLong(4),
                            ),
                        )
                    }
            }
        }

    suspend fun savePlaybackProgress(updates: Map<String, PlaybackProgress?>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                for ((id, progress) in updates) {
                    if (progress == null) delete("playback_progress", "track=?", arrayOf(id))
                    else
                        execSQL(
                            "INSERT OR REPLACE INTO playback_progress(track,position,duration,file_key,size) SELECT id,?,?,?,? FROM tracks WHERE id=?",
                            arrayOf<Any>(
                                progress.position,
                                progress.duration,
                                progress.fileKey,
                                progress.size,
                                id,
                            ),
                        )
                }
            }
        }

    /**
     * Loudness cache access. The store performs synchronous SQLite I/O on the calling
     * thread; use an IO dispatcher off the UI thread. This is intentionally not part of
     * [LibrarySync] or portability records.
     */
    fun loudnessStore(): LoudnessStore = loudnessStorage.value

    fun loudnessRecord(contentKey: String): LoudnessTrackRecord? =
        loudnessStore().track(contentKey)

    /**
     * Measured record linked to [trackId], or null when the track has no link. The record
     * itself may still be missing; callers must check its status and source freshness.
     * Synchronous like the other loudness accessors.
     */
    fun loudnessForTrack(trackId: String): LoudnessTrackRecord? =
        loudnessStore().analysisForTrack(trackId)

    /**
     * Measured record keyed directly by [fileKey] (`fk:<fileKey>`), independent of any track
     * link. Read-only; returns null for a blank key. Synchronous like the other accessors.
     */
    fun loudnessForFileKey(fileKey: String): LoudnessTrackRecord? =
        if (fileKey.isBlank()) null else loudnessStore().track("fk:$fileKey")

    fun saveLoudness(record: LoudnessTrackRecord) =
        loudnessStore().upsertTrack(record)

    /** Cached album measurement for [albumId], or null before the first aggregation. */
    fun loudnessAlbum(albumId: String): LoudnessAlbumRecord? =
        loudnessStore().album(albumId)

    fun saveLoudnessAlbum(record: LoudnessAlbumRecord) =
        loudnessStore().upsertAlbum(record)

    fun loudnessCounts(): Map<LoudnessStatus, Int> =
        loudnessStore().countByStatus()

    private fun createTemporaryStorage(db: SqlDatabase) {
        db.execSQL("CREATE INDEX tracks_key ON tracks(file_key)")
        db.execSQL("CREATE INDEX tracks_path ON tracks(path)")
        db.execSQL(
            "CREATE TABLE temporary_audio(file_key TEXT PRIMARY KEY,remote_id TEXT NOT NULL,path TEXT NOT NULL)"
        )
    }

    private fun onOpen(db: SqlDatabase) {
        // MIG-01 safety net: even a database already stamped with the current
        // user_version is repaired if an earlier albums table lacks `account`.
        createAlbumStorage(db)
        ensurePlaylistMixStorage(db)
        ensureTrackOriginStorage(db)
        createLoudnessStorage(db)
        LoudnessStore(db).deleteStale()
        createRadioHistoryStorage(db)
        createCrossfadeEnvelopeStorage(db)
        createAutomationStorage(db)
        createMixAnalysisStorage(db)
        sync.opened(db)
        // TDLib file IDs belong to one client lifetime, not to the persisted catalog.
        // Clear old bindings before any new audio/thumbnail completion can match them.
        db.execSQL("UPDATE tracks SET file=0 WHERE (chat!=0 OR profile_user!=0) AND file!=0")
    }

    suspend fun clearFileBindings() =
        withContext(Dispatchers.IO) {
            onOpen(writableDatabase)
            reload()
        }

    suspend fun reload() = publishing.withLock {
        withContext(Dispatchers.IO) {
            val db = readableDatabase
            val sources = mutableListOf<Source>()
            db.rawQuery(
                    "SELECT id,title,cursor,complete,document_cursor,documents_complete,newest,document_newest FROM sources ORDER BY title",
                    null,
                )
                .use { c ->
                    while (c.moveToNext()) sources +=
                        Source(
                            c.getLong(0),
                            c.getString(1),
                            c.getLong(2),
                            c.getInt(3) == 1,
                            c.getLong(4),
                            c.getInt(5) == 1,
                            c.getLong(6),
                            c.getLong(7),
                        )
                }
            val tracks = mutableListOf<Track>()
            val sourceTitles = sources.associate { it.id to it.title }
            val profiles = mutableListOf<UserProfile>()
            db.rawQuery(
                    "SELECT id,title,username,photo,selected,audio_count,loaded_at,opened_at FROM profiles ORDER BY title",
                    null,
                )
                .use { c ->
                    while (c.moveToNext()) profiles +=
                        UserProfile(
                            c.getLong(0),
                            c.getString(1),
                            c.getString(2),
                            c.getString(3),
                            c.getInt(4) == 1,
                            c.getInt(5),
                            c.getLong(6),
                            c.getLong(7),
                        )
                }
            val profileTitles = profiles.associate { it.id to it.title }
            db.rawQuery(
                    "SELECT tracks.id,chat,message,file,tracks.title,artist,duration,size,source,date,art,tracks.path,liked,available,document,tracks.file_key,tracks.remote_id,saved,profile_user,profile_position,CASE WHEN temporary_audio.file_key IS NULL THEN 0 ELSE 1 END,CASE WHEN profile_user=0 OR liked=1 OR tracks.id IN(SELECT track FROM playlist_tracks) OR (profile_position>=0 AND profile_user IN(SELECT id FROM profiles WHERE selected=1)) THEN 1 ELSE 0 END,year,genre,year_source,year_locked,genre_source,genre_locked,origin_chat,origin_message FROM tracks LEFT JOIN temporary_audio ON tracks.file_key=temporary_audio.file_key WHERE profile_user!=0 OR chat=0 OR tracks.path!='' OR liked=1 OR tracks.id IN (SELECT track FROM playlist_tracks) OR tracks.id IN (SELECT track FROM album_tracks) OR chat IN (SELECT id FROM sources) ORDER BY date DESC,tracks.id DESC",
                    null,
                )
                .use { c ->
                    while (c.moveToNext()) tracks +=
                        Track(
                            id = c.getString(0),
                            chatId = c.getLong(1),
                            messageId = c.getLong(2),
                            fileId = c.getInt(3),
                            title = c.getString(4),
                            artist = c.getString(5),
                            duration = c.getInt(6),
                            size = c.getLong(7),
                            source =
                                (if (c.getLong(18) != 0L) profileTitles[c.getLong(18)]
                                else sourceTitles[c.getLong(1)]) ?: c.getString(8),
                            date = c.getLong(9),
                            art = c.getString(10),
                            path = c.getString(11),
                            liked = c.getInt(12) == 1,
                            available = c.getInt(13) == 1,
                            document = c.getInt(14) == 1,
                            fileKey = c.getString(15),
                            remoteId = c.getString(16),
                            saved = c.getInt(17) == 1,
                            temporary = c.getInt(20) == 1,
                            profileUserId = c.getLong(18),
                            profilePosition = c.getInt(19),
                            inLibrary = c.getInt(21) == 1,
                            year = c.getInt(22),
                            genre = c.getString(23),
                            yearSource = c.getString(24),
                            yearLocked = c.getInt(25) == 1,
                            genreSource = c.getString(26),
                            genreLocked = c.getInt(27) == 1,
                            originChatId = c.getLong(28),
                            originMessageId = c.getLong(29),
                        )
                }
            val lists = mutableListOf<Playlist>()
            val members = mutableMapOf<Long, MutableList<String>>()
            db.rawQuery(
                    "SELECT playlist,track FROM playlist_tracks ORDER BY playlist,position",
                    null,
                )
                .use { c ->
                    while (c.moveToNext()) members
                        .getOrPut(c.getLong(0)) { mutableListOf() }
                        .add(c.getString(1))
                }
            db.rawQuery(
                    "SELECT id,name,description,cover_url,created_at,updated_at,mix_enabled FROM playlists WHERE account=? ORDER BY position, name",
                    arrayOf(sync.account.toString()),
                )
                .use { c ->
                    while (c.moveToNext()) {
                        lists +=
                            Playlist(
                                c.getLong(0),
                                c.getString(1),
                                members[c.getLong(0)].orEmpty(),
                                c.getString(2),
                                c.getString(3),
                                c.getLong(4),
                                c.getLong(5),
                                c.getInt(6) == 1,
                            )
                    }
                }
            val albums = mutableListOf<Album>()
            val albumMembers = mutableMapOf<String, MutableList<String>>()
            db.rawQuery("SELECT album_id,track FROM album_tracks ORDER BY album_id,position", null).use { c ->
                while (c.moveToNext()) albumMembers.getOrPut(c.getString(0)) { mutableListOf() }.add(c.getString(1))
            }
            db.rawQuery("SELECT id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at FROM albums WHERE account=? ORDER BY artist,title", arrayOf(sync.account.toString())).use { c ->
                while (c.moveToNext()) albums += Album(
                    c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                    c.getString(4), c.getString(5), c.getInt(6) == 1,
                    c.getLong(7), c.getLong(8), albumMembers[c.getString(0)].orEmpty()
                )
            }
            val snapshot = LibraryState(tracks, sources, lists, profiles, albums)
            if (snapshot != state.value) {
                snapshot.byId
                snapshot.localGroups
                snapshot.localSize
                snapshot.sourceCounts
                snapshot.playlistCounts
                if (platform.preferences("settings").getBoolean("hide_duplicates", true)) {
                    snapshot.duplicates
                    snapshot.localRecordingCount
                }
                state.value = snapshot
            }
        }
    }

    suspend fun newest(id: Long, newest: Long, document: Boolean) =
        withContext(Dispatchers.IO) {
            writableDatabase.update(
                "sources",
                Values().apply {
                    put(if (document) "document_newest" else "newest", newest)
                },
                "id=?",
                arrayOf(id.toString()),
            )
        }

    suspend fun upsert(tracks: List<Track>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction { upsertRows(this, tracks) }
        }

    private fun upsertRows(db: SqlDatabase, tracks: List<Track>) {
        // Permanent tombstones must win over local re-indexing: a scan seeing the Telegram
        // message again, or a profile refresh seeing a removed profile audio again, must not
        // resurrect a removed track.
        val deleted = sync.deletedTrackIds(db, tracks.map { it.id })
        tracks.forEach { t ->
            if (t.id in deleted) return@forEach
            if (t.fileKey.isNotEmpty())
                db.execSQL(
                    "UPDATE tracks SET path='' WHERE id=? AND file_key!='' AND file_key!=?",
                    arrayOf(t.id, t.fileKey),
                )
            val v =
                Values().apply {
                    put("chat", t.chatId)
                    put("message", t.messageId)
                    put("file", t.fileId)
                    put("title", t.title)
                    put("artist", t.artist)
                    put("duration", t.duration)
                    put("size", t.size)
                    put("source", t.source)
                    put("date", t.date)
                    put("available", if (t.available) 1 else 0)
                    put("document", if (t.document) 1 else 0)
                    put("profile_user", t.profileUserId)
                    put("profile_position", t.profilePosition)
                    if (t.fileKey.isNotEmpty()) put("file_key", t.fileKey)
                    if (t.remoteId.isNotEmpty()) put("remote_id", t.remoteId)
                    if (t.art.isNotEmpty()) put("art", t.art)
                    if (t.year != 0) put("year", t.year)
                    if (t.genre.isNotEmpty()) put("genre", t.genre)
                    // Provenance/locks are additive: a plain upsert (legacy callers keep the
                    // defaults) must never erase a source or clear a lock.
                    if (t.yearSource.isNotEmpty()) put("year_source", t.yearSource)
                    if (t.yearLocked) put("year_locked", 1)
                    if (t.genreSource.isNotEmpty()) put("genre_source", t.genreSource)
                    if (t.genreLocked) put("genre_locked", 1)
                    // Origin is additive provenance: a default 0 from legacy callers never
                    // erases an already recorded source chat/message.
                    if (t.originChatId != 0L) put("origin_chat", t.originChatId)
                    if (t.originMessageId != 0L) put("origin_message", t.originMessageId)
                    if (t.path.isNotEmpty())
                        put("path", t.path.takeIf { validAudioCopy(it, t.size) }.orEmpty())
                }
            if (db.update("tracks", v, "id=?", arrayOf(t.id)) == 0) {
                v.put("id", t.id)
                v.put("saved", if (t.saved) 1 else 0)
                db.insertOrThrow("tracks", null, v)
            }
        }
        val imports = tracks.filter { it.imported && it.id !in deleted }.map { it.id }
        if (imports.isNotEmpty()) {
            val values = linkedMapOf<String, Any?>()
            sync.references(db, imports, values)
            sync.edit(db, values)
        }
    }

    suspend fun source(choice: ChatChoice, enabled: Boolean) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                if (enabled)
                    insertWithOnConflict(
                        "sources",
                        null,
                        Values().apply {
                            put("id", choice.id)
                            put("title", choice.title)
                        },
                        SqlDatabase.CONFLICT_IGNORE,
                    )
                else delete("sources", "id=?", arrayOf(choice.id.toString()))
                sync.edit(
                    this,
                    mapOf(
                        "source/${choice.id}" to
                            JSONObject().put("enabled", enabled).put("title", choice.title)
                    ),
                )
            }
            reload()
        }

    suspend fun sourceTitle(id: Long, title: String) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                update(
                    "sources",
                    Values().apply { put("title", title) },
                    "id=?",
                    arrayOf(id.toString()),
                )
                update(
                    "tracks",
                    Values().apply { put("source", title) },
                    "chat=?",
                    arrayOf(id.toString()),
                )
                sync.edit(
                    this,
                    mapOf("source/$id" to JSONObject().put("enabled", true).put("title", title.take(256))),
                )
            }
            reload()
        }

    suspend fun profileIdentity(profile: UserProfile, opened: Boolean = false) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                insertWithOnConflict(
                    "profiles",
                    null,
                    Values().apply {
                        put("id", profile.id)
                        put("title", profile.title)
                    },
                    SqlDatabase.CONFLICT_IGNORE,
                )
                update(
                    "profiles",
                    Values().apply {
                        put("title", profile.title)
                        put("username", profile.username)
                        put("photo", profile.photo)
                        if (opened) put("opened_at", System.currentTimeMillis())
                    },
                    "id=?",
                    arrayOf(profile.id.toString()),
                )
                val selected = rawQuery(
                    "SELECT selected FROM profiles WHERE id=?",
                    arrayOf(profile.id.toString()),
                ).use { it.moveToFirst() && it.getInt(0) == 1 }
                sync.edit(
                    this,
                    mapOf(
                        "profile/${profile.id}" to JSONObject()
                            .put("enabled", selected)
                            .put("title", profile.title.take(256))
                            .put("username", profile.username.take(64)),
                    ),
                )
            }
            reload()
        }

    suspend fun profilePhoto(id: Long, photo: String) =
        withContext(Dispatchers.IO) {
            writableDatabase.update(
                "profiles",
                Values().apply { put("photo", photo) },
                "id=?",
                arrayOf(id.toString()),
            )
            reload()
        }

    suspend fun selectProfile(profile: UserProfile, enabled: Boolean) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                insertWithOnConflict(
                    "profiles",
                    null,
                    Values().apply {
                        put("id", profile.id)
                        put("title", profile.title)
                        put("username", profile.username)
                    },
                    SqlDatabase.CONFLICT_IGNORE,
                )
                update(
                    "profiles",
                    Values().apply { put("selected", if (enabled) 1 else 0) },
                    "id=?",
                    arrayOf(profile.id.toString()),
                )
                sync.edit(
                    this,
                    mapOf(
                        "profile/${profile.id}" to
                            JSONObject()
                                .put("enabled", enabled)
                                .put("title", profile.title.take(256))
                                .put("username", profile.username)
                    ),
                )
            }
            reload()
        }

    suspend fun profileAudios(id: Long, tracks: List<Track>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                val unique = tracks.distinctBy { it.id }
                val deleted = sync.deletedTrackIds(this, unique.map { it.id })
                val active = unique.filter { it.id !in deleted }
                // Replace membership only after every page has arrived successfully.
                execSQL(
                    "UPDATE tracks SET profile_position=-1,available=0 WHERE profile_user=?",
                    arrayOf(id),
                )
                upsertRows(this, active)
                update(
                    "profiles",
                    Values().apply {
                        put("audio_count", active.size)
                        put("loaded_at", System.currentTimeMillis())
                    },
                    "id=?",
                    arrayOf(id.toString()),
                )
            }
            reload()
        }

    internal suspend fun tombstonedTrackIds(ids: Collection<String>): Set<String> =
        withContext(Dispatchers.IO) {
            sync.deletedTrackIds(writableDatabase, ids)
        }

    /**
     * True when any track outside [excludeIds] still references the same physical/cache
     * identity (file key, remote id, stored path or canonical path). [excludeIds] must only
     * contain rows that are actually being removed/cleaned; selected-but-failed rows must stay
     * visible so their shared file/cache and local binding are preserved.
     */
    internal suspend fun hasRetainedLocalAlias(
        track: Track,
        excludeIds: Set<String>,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val predicates = mutableListOf<String>()
            val args = mutableListOf<String>()
            if (track.path.isNotEmpty()) {
                predicates += "(path!='' AND path=?)"
                args += track.path
            }
            if (track.fileKey.isNotEmpty()) {
                predicates += "(file_key!='' AND file_key=?)"
                args += track.fileKey
            }
            if (track.remoteId.isNotEmpty()) {
                predicates += "(remote_id!='' AND remote_id=?)"
                args += track.remoteId
            }
            if (predicates.isEmpty()) return@withContext false
            val ignoredIds = excludeIds + track.id
            readableDatabase
                .rawQuery(
                    "SELECT id FROM tracks WHERE ${predicates.joinToString(" OR ")}",
                    args.toTypedArray(),
                )
                .use { c ->
                    while (c.moveToNext()) {
                        if (c.getString(0) !in ignoredIds) return@withContext true
                    }
                }
            if (track.path.isNotEmpty()) {
                val canonical = TrackDeletion.canonicalPath(track.path) ?: track.path
                readableDatabase.rawQuery("SELECT id,path FROM tracks WHERE path!=''", null).use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        if (id in ignoredIds) continue
                        val path = c.getString(1)
                        if (path == track.path) return@withContext true
                        if ((TrackDeletion.canonicalPath(path) ?: path) == canonical)
                            return@withContext true
                    }
                }
            }
            false
        }

    suspend fun importedAudioReference(id: String, key: String, remote: String) =
        withContext(Dispatchers.IO) {
            require(key.isNotEmpty() && remote.isNotEmpty())
            writableDatabase.update(
                "tracks",
                Values().apply {
                    put("file_key", key)
                    put("remote_id", remote)
                },
                "id=? AND chat=0 AND profile_user=0",
                arrayOf(id),
            )
            reload()
        }

    suspend fun pruneProfilePreviews(protectedUsers: Set<Long>): Set<String> =
        withContext(Dispatchers.IO) {
            val removed = mutableSetOf<String>()
            writableDatabase.transaction {
                val old =
                    rawQuery(
                            "SELECT id FROM profiles WHERE selected=0 AND loaded_at!=0 AND id NOT IN(SELECT id FROM profiles ORDER BY opened_at DESC LIMIT 12)",
                            null,
                        )
                        .use { c ->
                            buildList {
                                while (c.moveToNext()) if (c.getLong(0) !in protectedUsers)
                                    add(c.getLong(0))
                            }
                        }
                val metadataOnly =
                    "profile_user=? AND liked=0 AND path='' AND id NOT IN(SELECT track FROM playlist_tracks) AND id NOT IN(SELECT track FROM album_tracks) AND id NOT IN(SELECT track FROM downloads) AND id NOT IN(SELECT track FROM playback_progress)"
                val values = linkedMapOf<String, Any?>()
                val affectedAlbums = linkedSetOf<String>()
                for (id in old) {
                    val gone = mutableListOf<String>()
                    rawQuery("SELECT id FROM tracks WHERE $metadataOnly", arrayOf(id.toString()))
                        .use { c ->
                            while (c.moveToNext()) gone += c.getString(0)
                        }
                    for (track in gone) {
                        rawQuery(
                                "SELECT album_id FROM album_tracks WHERE track=?",
                                arrayOf(track),
                            )
                            .use { c ->
                                while (c.moveToNext()) {
                                    val albumId = c.getString(0)
                                    affectedAlbums += albumId
                                    values["album/$albumId/member/$track"] = false
                                }
                            }
                        delete("album_tracks", "track=?", arrayOf(track))
                        sync.descriptor(this, track)?.let {
                            values["track/$track"] = it.put("deleted", true)
                        }
                        values["favorite/$track"] = false
                    }
                    removed += gone
                    delete("tracks", metadataOnly, arrayOf(id.toString()))
                    execSQL("UPDATE profiles SET loaded_at=0 WHERE id=?", arrayOf(id))
                }
                for (albumId in affectedAlbums) ensureAlbumMetadataSynced(this, albumId, values)
                if (values.isNotEmpty()) sync.edit(this, values)
            }
            if (removed.isNotEmpty()) reload()
            removed
        }

    suspend fun cursor(id: Long, cursor: Long, complete: Boolean, document: Boolean = false) =
        withContext(Dispatchers.IO) {
            writableDatabase.update(
                "sources",
                Values().apply {
                    put(if (document) "document_cursor" else "cursor", cursor)
                    put(if (document) "documents_complete" else "complete", if (complete) 1 else 0)
                },
                "id=?",
                arrayOf(id.toString()),
            )
        }

    suspend fun like(
        track: Track,
        sameFile: Boolean = false,
        aliases: List<String> = emptyList(),
    ): Pair<Boolean, List<String>> =
        withContext(Dispatchers.IO) {
            val ids =
                when {
                        aliases.isNotEmpty() -> aliases
                        sameFile && track.local ->
                            state.value.localGroups[track.path].orEmpty().map { it.id }
                        else -> listOf(track.id)
                    }
                    .ifEmpty { listOf(track.id) }
                    .distinct()
            val change = writableDatabase.transaction {
                val previous = mutableListOf<String>()
                for (chunk in ids.chunked(400)) {
                    val placeholders = chunk.joinToString(",") { "?" }
                    rawQuery(
                            "SELECT id FROM tracks WHERE id IN ($placeholders) AND liked=1",
                            chunk.toTypedArray(),
                        )
                        .use { c ->
                            while (c.moveToNext()) previous += c.getString(0)
                        }
                }
                val value = previous.isEmpty()
                compileStatement("UPDATE tracks SET liked=? WHERE id=?").use { statement ->
                    for (id in if (value) listOf(track.id) else previous) {
                        statement.bindLong(1, if (value) 1L else 0L)
                        statement.bindString(2, id)
                        statement.executeUpdateDelete()
                    }
                }
                val changed = if (value) listOf(track.id) else previous
                val values = changed.associate { "favorite/$it" to value as Any? }.toMutableMap()
                sync.references(this, changed, values)
                sync.edit(this, values)
                value to previous
            }
            reload()
            change
        }

    suspend fun restoreLikes(ids: List<String>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                compileStatement("UPDATE tracks SET liked=1 WHERE id=?").use { statement ->
                    for (id in ids) {
                        statement.bindString(1, id)
                        statement.executeUpdateDelete()
                    }
                }
                val values = ids.associate { "favorite/$it" to true as Any? }.toMutableMap()
                sync.references(this, ids, values)
                sync.edit(this, values)
            }
            reload()
        }

    suspend fun file(fileId: Int, path: String) =
        withContext(Dispatchers.IO) {
            if (fileId <= 0) return@withContext false
            val copy = File(path)
            val size = copy.length()
            if (!copy.isFile || size <= 0) return@withContext false
            // Bind by TDLib file id alone: catalog metadata size can legitimately differ from
            // the completed bytes (for example a stale/rounded document size), and refusing
            // the path would leave streaming analysis and playback permanently pathless.
            val changed =
                writableDatabase.update(
                    "tracks",
                    Values().apply { put("path", path) },
                    "file=?",
                    arrayOf(fileId.toString()),
                )
            if (changed > 0) reload()
            changed > 0
        }

    // Thumbnail bursts are published together by SpotygramApp, after the writes settle.
    suspend fun art(ids: Collection<String>, path: String) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                compileStatement("UPDATE tracks SET art=? WHERE id=?").use { statement ->
                    for (id in ids) {
                        statement.bindString(1, path)
                        statement.bindString(2, id)
                        statement.executeUpdateDelete()
                    }
                }
            }
        }

    suspend fun unavailable(chat: Long, messages: List<Long>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                compileStatement("UPDATE tracks SET available=0 WHERE id=?").use { statement ->
                    for (message in messages) {
                        statement.bindString(1, "$chat:$message")
                        statement.executeUpdateDelete()
                    }
                }
            }
            reload()
        }

    suspend fun createPlaylist(
        name: String,
        tracks: List<String> = emptyList(),
        description: String = "",
        coverUrl: String = "",
        mixEnabled: Boolean = false,
    ): Long =
        withContext(Dispatchers.IO) {
            require(name.isNotBlank()) { tr(R.string.playlist_name_required) }
            val now = System.currentTimeMillis()
            val id = writableDatabase.transaction {
                val position =
                    rawQuery(
                        "SELECT COALESCE(MAX(position),-1)+1 FROM playlists WHERE account=?",
                        arrayOf(sync.account.toString()),
                    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                val created =
                    insertOrThrow(
                        "playlists",
                        null,
                        Values().apply {
                            put("name", name.trim().take(80))
                            put("description", description.trim().take(512))
                            put("cover_url", coverUrl.trim().take(400_000))
                            put("created_at", now)
                            put("updated_at", now)
                            put("position", position)
                            put("mix_enabled", if (mixEnabled) 1 else 0)
                            put("account", sync.account)
                        },
                    )
                addTracks(this, created, tracks)
                val uid = UUID.randomUUID().toString()
                execSQL(
                    "UPDATE playlists SET sync_id=?,account=? WHERE id=?",
                    arrayOf<Any>(uid, sync.account, created),
                )
                val ids = sync.playlistTracks(this, created)
                val values =
                    linkedMapOf<String, Any?>(
                        "playlist/$uid/name" to name.trim().take(80),
                        "playlist/$uid/metadata" to JSONObject()
                            .put("description", description.trim().take(512))
                            .put("cover", coverUrl.trim().take(400_000))
                            .put("created", now)
                            .put("updated", now),
                        "playlist/$uid/mix" to mixEnabled,
                        "playlist/$uid/order" to JSONArray(ids),
                    )
                for (track in ids) values["playlist/$uid/member/$track"] = true
                sync.references(this, ids, values)
                sync.edit(this, values)
                created
            }
            reload()
            id
        }

    private fun albumMetadata(db: SqlDatabase, id: String): JSONObject? =
        db.rawQuery(
                "SELECT title,artist,year,cover_url,genre,auto_detected,created_at,updated_at FROM albums WHERE id=?",
                arrayOf(id),
            )
            .use { c ->
                if (!c.moveToFirst()) null
                else {
                    val now = System.currentTimeMillis()
                    val created = c.getLong(6).takeIf { it > 0L } ?: now
                    JSONObject()
                        .put("title", c.getString(0))
                        .put("artist", c.getString(1))
                        .put("year", c.getString(2))
                        .put("cover", c.getString(3))
                        .put("genre", c.getString(4))
                        .put("auto", c.getInt(5) == 1)
                        .put("created", created)
                        .put("updated", c.getLong(7).takeIf { it > 0L } ?: created)
                }
            }

    private fun syncRecordExists(db: SqlDatabase, key: String): Boolean =
        db.rawQuery(
                "SELECT 1 FROM sync_values WHERE account=? AND key=?",
                arrayOf(sync.account.toString(), key),
            )
            .use { it.moveToFirst() }

    private fun syncRecordTombstoned(db: SqlDatabase, key: String): Boolean =
        db.rawQuery(
                "SELECT value FROM sync_values WHERE account=? AND key=?",
                arrayOf(sync.account.toString(), key),
            )
            .use { c ->
                if (!c.moveToFirst()) false
                else
                    runCatching { JSONObject(c.getString(0)).optBoolean("v") }
                        .getOrDefault(false)
            }

    private fun ensureAlbumMetadataSynced(
        db: SqlDatabase,
        id: String,
        values: MutableMap<String, Any?>,
    ) {
        val key = "album/$id/metadata"
        if (key in values || syncRecordExists(db, key)) return
        if (syncRecordTombstoned(db, "album/$id/deleted")) return
        val metadata = albumMetadata(db, id) ?: return
        values[key] = metadata
    }

    private fun ensurePlaylistMixSynced(
        db: SqlDatabase,
        playlistId: Long,
        uid: String,
        values: MutableMap<String, Any?>,
    ) {
        val key = "playlist/$uid/mix"
        if (key in values || syncRecordExists(db, key)) return
        if (syncRecordTombstoned(db, "playlist/$uid/deleted")) return
        val enabled =
            db.rawQuery(
                    "SELECT mix_enabled FROM playlists WHERE id=? AND account=?",
                    arrayOf(playlistId.toString(), sync.account.toString()),
                )
                .use { c -> if (c.moveToFirst()) c.getInt(0) == 1 else null } ?: return
        values[key] = enabled
    }

    suspend fun createOrUpdateAlbum(
        title: String,
        artist: String,
        tracks: List<String>,
        year: String = "",
        coverUrl: String = "",
        genre: String = "",
        isAutoDetected: Boolean = false,
        targetAlbumId: String? = null,
    ): String = withContext(Dispatchers.IO) {
        require(title.isNotBlank()) { tr(R.string.album_title_required) }
        val now = System.currentTimeMillis()
        val normalizedTitle = normalizeAlbumText(title)
        val normalizedArtist = normalizeAlbumText(artist)
        val id = writableDatabase.transaction {
            val targetExists = targetAlbumId?.let { target ->
                rawQuery(
                    "SELECT id FROM albums WHERE id=? AND account=?",
                    arrayOf(target, sync.account.toString()),
                ).use { it.moveToFirst() }
            } == true
            check(targetAlbumId == null || targetExists) {
                tr(R.string.album_target_missing)
            }
            val existing = if (targetAlbumId != null) targetAlbumId else
                rawQuery("SELECT id,title,artist,year FROM albums WHERE account=?", arrayOf(sync.account.toString())).use { c ->
                    var match: String? = null
                    while (c.moveToNext() && match == null) {
                        val existingYear = c.getString(3).orEmpty()
                        val yearCompatible = year.isBlank() || existingYear.isBlank() || year == existingYear
                        if (yearCompatible &&
                            normalizeAlbumText(c.getString(1)) == normalizedTitle &&
                            normalizeAlbumText(c.getString(2)) == normalizedArtist
                        ) match = c.getString(0)
                    }
                    match
                }
            val albumId = existing ?: UUID.randomUUID().toString()
            if (existing == null) {
                execSQL(
                    "INSERT INTO albums(id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at,account) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    arrayOf<Any>(albumId,title.trim(),artist.trim(),year,coverUrl,genre,if (isAutoDetected) 1 else 0,now,now,sync.account),
                )
            } else {
                execSQL(
                    "UPDATE albums SET title=?,artist=?,year=CASE WHEN ?='' THEN year ELSE ? END,cover_url=CASE WHEN ?='' THEN cover_url ELSE ? END,genre=CASE WHEN ?='' THEN genre ELSE ? END,auto_detected=MAX(auto_detected,?),updated_at=? WHERE id=?",
                    arrayOf<Any>(title.trim(),artist.trim(),year,year,coverUrl,coverUrl,genre,genre,if (isAutoDetected) 1 else 0,now,albumId),
                )
            }
            var position = rawQuery("SELECT COALESCE(MAX(position),-1)+1 FROM album_tracks WHERE album_id=?", arrayOf(albumId)).use { it.moveToFirst(); it.getInt(0) }
            compileStatement("INSERT OR IGNORE INTO album_tracks(album_id,track,position) SELECT ?,id,? FROM tracks WHERE id=?").use { statement ->
                tracks.distinct().forEach { trackId ->
                    statement.bindString(1,albumId)
                    statement.bindLong(2,position.toLong())
                    position++
                    statement.bindString(3,trackId)
                    statement.executeInsert()
                }
            }
            val ids = rawQuery("SELECT track FROM album_tracks WHERE album_id=? ORDER BY position", arrayOf(albumId)).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
            val metadata = checkNotNull(albumMetadata(this, albumId))
            val values = linkedMapOf<String,Any?>("album/$albumId/metadata" to metadata,"album/$albumId/order" to JSONArray(ids))
            ids.forEach { values["album/$albumId/member/$it"] = true }
            sync.references(this, ids, values)
            sync.edit(this, values)
            albumId
        }
        reload()
        id
    }

    suspend fun updateAlbumMetadata(
        id: String,
        title: String,
        artist: String,
        year: String = "",
        coverUrl: String = "",
        genre: String = "",
    ) = withContext(Dispatchers.IO) {
        require(title.isNotBlank() && artist.isNotBlank())
        writableDatabase.transaction {
            rawQuery("SELECT id FROM albums WHERE id=? AND account=?", arrayOf(id,sync.account.toString())).use { c ->
                check(c.moveToFirst())
            }
            val updated = System.currentTimeMillis()
            execSQL(
                "UPDATE albums SET title=?,artist=?,year=CASE WHEN ?='' THEN year ELSE ? END,cover_url=CASE WHEN ?='' THEN cover_url ELSE ? END,genre=CASE WHEN ?='' THEN genre ELSE ? END,updated_at=? WHERE id=? AND account=?",
                arrayOf<Any>(title.trim(),artist.trim(),year.trim(),year.trim(),coverUrl.trim(),coverUrl.trim(),genre.trim(),genre.trim(),updated,id,sync.account),
            )
            val metadata = checkNotNull(albumMetadata(this, id))
            sync.edit(this,mapOf("album/$id/metadata" to metadata))
        }
        reload()
    }

    /**
     * Applies a manual year/genre correction. Only fields whose value actually changes are
     * marked with `USER` provenance (or `''` when cleared) and receive [protect] as their
     * lock; untouched fields keep their previous source and lock untouched.
     */
    suspend fun updateTrackMetadata(id: String, year: Int, genre: String, protect: Boolean = true) =
        withContext(Dispatchers.IO) {
            require(year == 0 || year in 1000..2100) { "Invalid track year" }
            val value = genre.trim()
            require(value.length <= 128) { "Track genre is too long" }
            writableDatabase.transaction {
                var currentYear = 0
                var currentGenre = ""
                var currentYearSource = ""
                var currentGenreSource = ""
                var currentYearLocked = false
                var currentGenreLocked = false
                val exists =
                    rawQuery(
                            "SELECT year,genre,year_source,genre_source,year_locked,genre_locked FROM tracks WHERE id=?",
                            arrayOf(id),
                        )
                        .use { c ->
                            if (!c.moveToFirst()) false
                            else {
                                currentYear = c.getInt(0)
                                currentGenre = c.getString(1).trim()
                                currentYearSource = c.getString(2)
                                currentGenreSource = c.getString(3)
                                currentYearLocked = c.getInt(4) == 1
                                currentGenreLocked = c.getInt(5) == 1
                                true
                            }
                        }
                check(exists) { "Track not found" }
                val yearEdited = year != currentYear
                val genreEdited = value != currentGenre
                val yearSource =
                    if (yearEdited) (if (year != 0) "USER" else "") else currentYearSource
                val genreSource =
                    if (genreEdited) (if (value.isNotEmpty()) "USER" else "") else currentGenreSource
                val yearLocked = if (yearEdited) protect else currentYearLocked
                val genreLocked = if (genreEdited) protect else currentGenreLocked
                execSQL(
                    "UPDATE tracks SET year=?,genre=?,year_source=?,genre_source=?,year_locked=?,genre_locked=? WHERE id=?",
                    arrayOf<Any>(
                        year,
                        value,
                        yearSource,
                        genreSource,
                        if (yearLocked) 1 else 0,
                        if (genreLocked) 1 else 0,
                        id,
                    ),
                )
                sync.descriptor(this, id)?.let { descriptor ->
                    sync.edit(this, mapOf("track/$id" to descriptor))
                }
            }
            reload()
        }

    /**
     * Read-only preview of the safe "fill missing" batch. Only tracks whose stored year is
     * 0 and/or genre is blank are considered. Locked fields are skipped. For each still-missing
     * field [Platform.metadata] is tried first (covers MP4/M4A), then [MetadataTags], then the
     * linked album. Nothing is written.
     */
    suspend fun previewMissingMetadata(): MetadataFillPreview =
        withContext(Dispatchers.IO) {
            val db = readableDatabase
            val albumYear = mutableMapOf<String, Int>()
            val albumGenre = mutableMapOf<String, String>()
            db.rawQuery(
                    "SELECT at.track,a.year,a.genre FROM album_tracks at JOIN albums a ON a.id=at.album_id WHERE a.account=? ORDER BY at.position,at.album_id",
                    arrayOf(sync.account.toString()),
                )
                .use { c ->
                    while (c.moveToNext()) {
                        val track = c.getString(0)
                        val year = albumYearValue(c.getString(1))
                        if (year != 0) albumYear.putIfAbsent(track, year)
                        val genre = c.getString(2).trim().take(128)
                        if (genre.isNotEmpty()) albumGenre.putIfAbsent(track, genre)
                    }
                }
            val candidates = mutableListOf<MetadataCandidate>()
            var yearCount = 0
            var genreCount = 0
            var lockedSkipped = 0
            db.rawQuery(
                    "SELECT id,path,year,genre,year_locked,genre_locked FROM tracks ORDER BY id",
                    null,
                )
                .use { c ->
                    while (c.moveToNext()) {
                        currentCoroutineContext().ensureActive()
                        val id = c.getString(0)
                        val path = c.getString(1)
                        val storedYear = c.getInt(2)
                        val storedGenre = c.getString(3).trim()
                        val yearLocked = c.getInt(4) == 1
                        val genreLocked = c.getInt(5) == 1
                        val yearMissing = storedYear == 0
                        val genreMissing = storedGenre.isEmpty()
                        if (!yearMissing && !genreMissing) continue
                        val file = if (path.isNotEmpty()) File(path) else null
                        val hasLocalFile = file?.isFile == true
                        val local =
                            if (
                                hasLocalFile &&
                                    (yearMissing && !yearLocked || genreMissing && !genreLocked)
                            ) {
                                runCatching { platform.metadata(path) }.getOrNull()
                            } else null
                        val localYear = localMetadataYear(local?.year)
                        val localGenre = local?.genre?.trim()?.take(128).orEmpty()
                        val needsTagFallback =
                            hasLocalFile &&
                                ((yearMissing && !yearLocked && localYear == 0) ||
                                    (genreMissing && !genreLocked && localGenre.isEmpty()))
                        val tag = file?.takeIf { needsTagFallback }?.let(MetadataTags::read)
                        var year = 0
                        var yearSource = ""
                        if (yearMissing) {
                            if (yearLocked) lockedSkipped++
                            else {
                                val tagYear =
                                    if (localYear != 0) localYear else tag?.year ?: 0
                                if (tagYear != 0) {
                                    year = tagYear
                                    yearSource = METADATA_SOURCE_TAG
                                } else {
                                    val album = albumYear[id] ?: 0
                                    if (album != 0) {
                                        year = album
                                        yearSource = METADATA_SOURCE_ALBUM
                                    }
                                }
                            }
                        }
                        var genre = ""
                        var genreSource = ""
                        if (genreMissing) {
                            if (genreLocked) lockedSkipped++
                            else {
                                val tagGenre =
                                    localGenre.ifEmpty { tag?.genre?.trim().orEmpty() }
                                if (tagGenre.isNotEmpty()) {
                                    genre = tagGenre.take(128)
                                    genreSource = METADATA_SOURCE_TAG
                                } else {
                                    val album = albumGenre[id].orEmpty()
                                    if (album.isNotEmpty()) {
                                        genre = album
                                        genreSource = METADATA_SOURCE_ALBUM
                                    }
                                }
                            }
                        }
                        if (year != 0 || genre.isNotEmpty()) {
                            if (year != 0) yearCount++
                            if (genre.isNotEmpty()) genreCount++
                            candidates += MetadataCandidate(id, year, yearSource, genre, genreSource)
                        }
                    }
                }
            MetadataFillPreview(candidates, yearCount, genreCount, lockedSkipped, candidates.take(5))
        }

    /**
     * Applies only the fields that are still empty and unlocked at write time. The whole
     * batch, its history rows and the sync descriptors share one transaction. Returns the
     * number of applied fields (a track filling both year and genre counts twice).
     */
    suspend fun applyMissingMetadata(preview: MetadataFillPreview): Int =
        withContext(Dispatchers.IO) {
            if (preview.candidates.isEmpty()) return@withContext 0
            val changed = linkedSetOf<String>()
            var applied = 0
            writableDatabase.transaction {
                val now = System.currentTimeMillis()
                val jobId =
                    insertOrThrow(
                        "metadata_jobs",
                        null,
                        Values().apply {
                            put("kind", "fill_missing")
                            put("started_at", now)
                            put("finished_at", 0L)
                            put("status", "RUNNING")
                            put("applied_count", 0)
                        },
                    )
                for (candidate in preview.candidates) {
                    var year = 0
                    var genre = ""
                    var yearSource = ""
                    var genreSource = ""
                    var yearLocked = false
                    var genreLocked = false
                    val exists =
                        rawQuery(
                                "SELECT year,genre,year_source,genre_source,year_locked,genre_locked FROM tracks WHERE id=?",
                                arrayOf(candidate.trackId),
                            )
                            .use { c ->
                                if (!c.moveToFirst()) false
                                else {
                                    year = c.getInt(0)
                                    genre = c.getString(1).trim()
                                    yearSource = c.getString(2)
                                    genreSource = c.getString(3)
                                    yearLocked = c.getInt(4) == 1
                                    genreLocked = c.getInt(5) == 1
                                    true
                                }
                            }
                    if (!exists) continue
                    val fillYear =
                        candidate.year != 0 &&
                            year == 0 &&
                            !yearLocked &&
                            candidate.yearSource in METADATA_FILL_SOURCES
                    val fillGenre =
                        candidate.genre.isNotEmpty() &&
                            genre.isEmpty() &&
                            !genreLocked &&
                            candidate.genreSource in METADATA_FILL_SOURCES
                    if (!fillYear && !fillGenre) continue
                    if (fillYear) {
                        execSQL(
                            "UPDATE tracks SET year=?,year_source=? WHERE id=?",
                            arrayOf<Any>(candidate.year, candidate.yearSource, candidate.trackId),
                        )
                        execSQL(
                            "INSERT OR REPLACE INTO metadata_changes(job_id,track,field,old_value,new_value,old_source,new_source,old_locked,new_locked) VALUES(?,?,?,?,?,?,?,?,?)",
                            arrayOf<Any?>(
                                jobId,
                                candidate.trackId,
                                "year",
                                year.toString(),
                                candidate.year.toString(),
                                yearSource,
                                candidate.yearSource,
                                if (yearLocked) 1 else 0,
                                if (yearLocked) 1 else 0,
                            ),
                        )
                        applied++
                    }
                    if (fillGenre) {
                        execSQL(
                            "UPDATE tracks SET genre=?,genre_source=? WHERE id=?",
                            arrayOf<Any>(candidate.genre, candidate.genreSource, candidate.trackId),
                        )
                        execSQL(
                            "INSERT OR REPLACE INTO metadata_changes(job_id,track,field,old_value,new_value,old_source,new_source,old_locked,new_locked) VALUES(?,?,?,?,?,?,?,?,?)",
                            arrayOf<Any?>(
                                jobId,
                                candidate.trackId,
                                "genre",
                                genre,
                                candidate.genre,
                                genreSource,
                                candidate.genreSource,
                                if (genreLocked) 1 else 0,
                                if (genreLocked) 1 else 0,
                            ),
                        )
                        applied++
                    }
                    changed += candidate.trackId
                }
                execSQL(
                    "UPDATE metadata_jobs SET finished_at=?,status=?,applied_count=? WHERE id=?",
                    arrayOf<Any?>(
                        System.currentTimeMillis(),
                        if (applied > 0) "DONE" else "EMPTY",
                        applied,
                        jobId,
                    ),
                )
                if (changed.isNotEmpty()) {
                    val values = linkedMapOf<String, Any?>()
                    sync.references(this, changed, values)
                    sync.edit(this, values)
                }
            }
            if (applied > 0) reload()
            applied
        }

    /**
     * Reverts the most recent non-undone fill job. A field is restored only when its current
     * value and source still equal what the job wrote, so later manual edits are never
     * clobbered. Returns the number of restored fields.
     */
    suspend fun undoLastMetadataJob(): Int =
        withContext(Dispatchers.IO) {
            val jobId =
                readableDatabase
                    .rawQuery(
                        "SELECT id FROM metadata_jobs WHERE status<>'UNDONE' AND applied_count>0 ORDER BY id DESC LIMIT 1",
                        null,
                    )
                    .use { if (it.moveToFirst()) it.getLong(0) else 0L }
            if (jobId == 0L) return@withContext 0
            val changed = linkedSetOf<String>()
            var restored = 0
            writableDatabase.transaction {
                val rows =
                    rawQuery(
                            "SELECT track,field,old_value,new_value,old_source,new_source,old_locked FROM metadata_changes WHERE job_id=? ORDER BY track,field",
                            arrayOf(jobId.toString()),
                        )
                        .use { c ->
                            buildList {
                                while (c.moveToNext())
                                    add(
                                        MetadataUndo(
                                            c.getString(0),
                                            c.getString(1),
                                            c.getString(2),
                                            c.getString(3),
                                            c.getString(4),
                                            c.getString(5),
                                            c.getInt(6),
                                        )
                                    )
                            }
                        }
                for (row in rows) {
                    val current =
                        rawQuery(
                                "SELECT year,genre,year_source,genre_source FROM tracks WHERE id=?",
                                arrayOf(row.track),
                            )
                            .use { c ->
                                if (!c.moveToFirst()) null
                                else
                                    when (row.field) {
                                        "year" -> c.getInt(0).toString() to c.getString(2)
                                        "genre" -> c.getString(1).trim() to c.getString(3)
                                        else -> null
                                    }
                            } ?: continue
                    if (current.first != row.newValue || current.second != row.newSource) continue
                    when (row.field) {
                        "year" ->
                            execSQL(
                                "UPDATE tracks SET year=?,year_source=?,year_locked=? WHERE id=?",
                                arrayOf<Any?>(
                                    row.oldValue.toIntOrNull() ?: 0,
                                    row.oldSource,
                                    row.oldLocked,
                                    row.track,
                                ),
                            )
                        "genre" ->
                            execSQL(
                                "UPDATE tracks SET genre=?,genre_source=?,genre_locked=? WHERE id=?",
                                arrayOf<Any?>(row.oldValue, row.oldSource, row.oldLocked, row.track),
                            )
                    }
                    restored++
                    changed += row.track
                }
                execSQL(
                    "UPDATE metadata_jobs SET status='UNDONE' WHERE id=?",
                    arrayOf<Any?>(jobId),
                )
                if (changed.isNotEmpty()) {
                    val values = linkedMapOf<String, Any?>()
                    sync.references(this, changed, values)
                    sync.edit(this, values)
                }
            }
            if (restored > 0) reload()
            restored
        }

    private data class MetadataUndo(
        val track: String,
        val field: String,
        val oldValue: String,
        val newValue: String,
        val oldSource: String,
        val newSource: String,
        val oldLocked: Int,
    )

    suspend fun reorderAlbum(id: String, order: List<String>) = withContext(Dispatchers.IO) {
        writableDatabase.transaction {
            val current = rawQuery("SELECT track FROM album_tracks WHERE album_id=? ORDER BY position", arrayOf(id)).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
            val members = current.toSet()
            val requested = order.distinct().filter { it in members }
            val merged = requested + current.filter { it !in requested.toSet() }
            delete("album_tracks", "album_id=?", arrayOf(id))
            compileStatement("INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,?)").use { statement ->
                merged.forEachIndexed { index, track ->
                    statement.bindString(1,id); statement.bindString(2,track); statement.bindLong(3,index.toLong()); statement.executeInsert()
                }
            }
            val values = linkedMapOf<String, Any?>("album/$id/order" to JSONArray(merged))
            ensureAlbumMetadataSynced(this, id, values)
            sync.edit(this, values)
        }
        reload()
    }

    suspend fun deduplicateAlbums(): Int = withContext(Dispatchers.IO) {
        var mergedCount = 0
        writableDatabase.transaction {
            val rows = rawQuery(
                "SELECT id,title,artist,year,cover_url,genre,auto_detected,created_at,updated_at FROM albums WHERE account=? ORDER BY created_at,id",
                arrayOf(sync.account.toString()),
            ).use { c ->
                buildList {
                    while (c.moveToNext()) add(
                        Album(c.getString(0),c.getString(1),c.getString(2),c.getString(3),c.getString(4),
                            c.getString(5),c.getInt(6)==1,c.getLong(7),c.getLong(8))
                    )
                }
            }
            fun albumTracks(id: String): List<String> =
                rawQuery("SELECT track FROM album_tracks WHERE album_id=? ORDER BY position", arrayOf(id))
                    .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            // Only merge records that describe the same album under the same matching rules used
            // when albums are created. Fuzzy title matching and track-overlap heuristics can
            // silently merge distinct editions ("Greatest Hits" and "Greatest Hits 2"), so they
            // are deliberately not used for destructive cleanup.
            // LIB-01: compatibility is pairwise and must hold for every cluster member. The year
            // is compared exactly, so a missing year forms its own group and can never bridge
            // distinct editions (for example 1998 -> blank -> 2024).
            fun compatible(candidate: Album, existing: Album): Boolean {
                val candidateTitle = normalizeAlbumText(candidate.title)
                val candidateArtist = normalizeAlbumText(candidate.artist)
                return candidateTitle.isNotBlank() &&
                    candidateArtist.isNotBlank() &&
                    candidateArtist == normalizeAlbumText(existing.artist) &&
                    candidateTitle == normalizeAlbumText(existing.title) &&
                    candidate.year == existing.year
            }
            val clusters = mutableListOf<MutableList<Album>>()
            val trackCache = rows.associate { it.id to albumTracks(it.id) }
            for (album in rows) {
                val candidate = clusters.firstOrNull { cluster ->
                    cluster.all { compatible(album, it) }
                }
                if (candidate == null) clusters += mutableListOf(album) else candidate += album
            }
            for (group in clusters.filter { it.size > 1 }) {
                val keep = group.first()
                val combined = group.flatMap { trackCache[it.id].orEmpty() }.distinct()
                val bestCover = group.firstOrNull {
                    it.coverUrl.startsWith("https://") ||
                        it.coverUrl.startsWith("http://") ||
                        it.coverUrl.startsWith("data:image/")
                }?.coverUrl
                    ?: keep.coverUrl
                val bestYear = keep.year.ifBlank { group.firstNotNullOfOrNull { it.year.takeIf(String::isNotBlank) }.orEmpty() }
                val bestGenre = keep.genre.ifBlank { group.firstNotNullOfOrNull { it.genre.takeIf(String::isNotBlank) }.orEmpty() }
                val bestArtist = if (normalizeAlbumText(keep.artist).isBlank()) group.firstNotNullOfOrNull { it.artist.takeIf(String::isNotBlank) } ?: keep.artist else keep.artist
                execSQL("UPDATE albums SET cover_url=?,year=?,genre=?,artist=?,updated_at=? WHERE id=?",
                    arrayOf<Any>(bestCover,bestYear,bestGenre,bestArtist,System.currentTimeMillis(),keep.id))
                delete("album_tracks","album_id=?",arrayOf(keep.id))
                compileStatement("INSERT INTO album_tracks(album_id,track,position) VALUES(?,?,?)").use { st ->
                    combined.forEachIndexed { index, track ->
                        st.bindString(1,keep.id); st.bindString(2,track); st.bindLong(3,index.toLong()); st.executeInsert()
                    }
                }
                for (duplicate in group.drop(1)) {
                    sync.edit(this,mapOf("album/${duplicate.id}/deleted" to true))
                    delete("album_tracks","album_id=?",arrayOf(duplicate.id))
                    delete("albums","id=? AND account=?",arrayOf(duplicate.id,sync.account.toString()))
                    mergedCount++
                }
                val metadata = JSONObject().put("title",keep.title).put("artist",bestArtist).put("year",bestYear)
                    .put("cover",bestCover).put("genre",bestGenre).put("auto",group.any { it.isAutoDetected })
                    .put("created",keep.createdAt).put("updated",System.currentTimeMillis())
                val values = linkedMapOf<String,Any?>("album/${keep.id}/metadata" to metadata,"album/${keep.id}/order" to JSONArray(combined))
                combined.forEach { values["album/${keep.id}/member/$it"] = true }
                sync.references(this,combined,values)
                sync.edit(this,values)
            }
        }
        reload()
        mergedCount
    }

    suspend fun deleteAlbum(id: String) = withContext(Dispatchers.IO) {
        writableDatabase.transaction {
            sync.edit(this, mapOf("album/$id/deleted" to true))
            delete("album_tracks","album_id=?",arrayOf(id))
            delete("albums","id=? AND account=?",arrayOf(id,sync.account.toString()))
        }
        reload()
    }

    suspend fun removeFromAlbum(id: String, trackIds: List<String>) = withContext(Dispatchers.IO) {
        writableDatabase.transaction {
            trackIds.distinct().forEach { track ->
                delete("album_tracks","album_id=? AND track=?",arrayOf(id,track))
                sync.edit(this,mapOf("album/$id/member/$track" to false))
            }
            val remaining = rawQuery("SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",arrayOf(id)).use { c -> buildList { while(c.moveToNext()) add(c.getString(0)) } }
            execSQL("UPDATE albums SET updated_at=? WHERE id=? AND account=?", arrayOf<Any>(System.currentTimeMillis(),id,sync.account))
            val metadata = rawQuery("SELECT title,artist,year,cover_url,genre,auto_detected,created_at,updated_at FROM albums WHERE id=?",arrayOf(id)).use { c ->
                check(c.moveToFirst())
                JSONObject().put("title",c.getString(0)).put("artist",c.getString(1)).put("year",c.getString(2)).put("cover",c.getString(3)).put("genre",c.getString(4)).put("auto",c.getInt(5)==1).put("created",c.getLong(6)).put("updated",System.currentTimeMillis())
            }
            sync.edit(this,mapOf("album/$id/metadata" to metadata,"album/$id/order" to JSONArray(remaining)))
        }
        reload()
    }

    private fun addTracks(db: SqlDatabase, playlist: Long, tracks: List<String>) {
        check(
            db.rawQuery(
                    "SELECT id FROM playlists WHERE id=? AND account=?",
                    arrayOf(playlist.toString(), sync.account.toString()),
                )
                .use {
                    it.moveToFirst()
                }
        ) {
            tr(R.string.playlist_deleted)
        }
        var position =
            db.rawQuery(
                    "SELECT COALESCE(MAX(position),-1)+1 FROM playlist_tracks WHERE playlist=?",
                    arrayOf(playlist.toString()),
                )
                .use {
                    it.moveToFirst()
                    it.getInt(0)
                }
        db.compileStatement(
                "INSERT OR IGNORE INTO playlist_tracks(playlist,track,position) SELECT ?,id,? FROM tracks WHERE id=?"
            )
            .use { statement ->
                tracks.distinct().forEach { id ->
                    statement.bindLong(1, playlist)
                    statement.bindLong(2, position++.toLong())
                    statement.bindString(3, id)
                    statement.executeInsert()
                }
            }
    }

    suspend fun addToPlaylist(playlist: Long, track: String) =
        addToPlaylist(playlist, listOf(track))

    suspend fun addToPlaylist(playlist: Long, tracks: List<String>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                addTracks(this, playlist, tracks)
                execSQL("UPDATE playlists SET updated_at=? WHERE id=?", arrayOf<Any>(System.currentTimeMillis(), playlist))
                val uid = sync.playlistId(this, playlist)
                val ids = sync.playlistTracks(this, playlist)
                val members = ids.toSet()
                val values = linkedMapOf<String, Any?>("playlist/$uid/order" to JSONArray(ids))
                for (track in tracks.filter { it in members }) values[
                    "playlist/$uid/member/$track"] = true
                ensurePlaylistMixSynced(this, playlist, uid, values)
                sync.references(this, tracks, values)
                sync.edit(this, values)
            }
            reload()
        }

    /**
     * Reconciles playlist/album memberships that still point at stale temporary Telegram
     * message rows. A confirmed sibling row in the same chat (same file key/remote id or
     * identical recording metadata) replaces the stale id while preserving positions.
     * Verified missing rows without a sibling are marked unavailable; unreferenced stale
     * rows are removed with a sync tombstone. Heuristic temporary rows only relink when a
     * sibling exists so ordinary reads never turn a valid track unavailable.
     */
    fun confirmedSiblingFor(track: Track, staleIds: Set<String> = emptySet()): Track? =
        TrackIdentityRepair.confirmedSibling(track, state.value.tracks, staleIds)

    suspend fun reconcileStaleTracks(
        staleIds: Set<String> = emptySet(),
        includeTemporaryIds: Boolean = true,
        scopeTrackIds: Set<String>? = null,
    ): LibraryRepairResult = withContext(Dispatchers.IO) {
        val snapshot = state.value
        val byId = snapshot.byId
        val verified = staleIds.filterTo(linkedSetOf()) { it in byId }
        val temporary =
            if (includeTemporaryIds)
                snapshot.tracks
                    .asSequence()
                    .filter { track ->
                        TrackIdentityRepair.isTemporaryCandidate(track) &&
                            (scopeTrackIds == null || track.id in scopeTrackIds)
                    }
                    .map { it.id }
                    .toSet()
            else emptySet()
        val targets = (verified + temporary).distinct()
        if (targets.isEmpty()) return@withContext LibraryRepairResult()
        val staleIdSet = targets.toSet()
        val siblings = linkedMapOf<String, Track>()
        for (id in targets) {
            val stale = byId[id] ?: continue
            TrackIdentityRepair.confirmedSibling(stale, snapshot.tracks, staleIdSet)?.let {
                siblings[id] = it
            }
        }
        if (siblings.isEmpty() && verified.isEmpty()) return@withContext LibraryRepairResult()
        var relinked = 0
        var removed = 0
        var unavailableCount = 0
        val errors = mutableListOf<String>()
        writableDatabase.transaction {
            val values = linkedMapOf<String, Any?>()
            val playlistMutations = linkedMapOf<Long, MutableList<Pair<String, String?>>>()
            val albumMutations = linkedMapOf<String, MutableList<Pair<String, String?>>>()
            val referencedTracks = linkedSetOf<String>()
            fun exists(sql: String, vararg args: String): Boolean =
                rawQuery(sql, arrayOf(*args)).use { it.moveToFirst() }
            fun count(sql: String, vararg args: String): Long =
                rawQuery(sql, arrayOf(*args)).use { if (it.moveToFirst()) it.getLong(0) else 0L }
            for ((oldId, sibling) in siblings) {
                val stale = byId[oldId] ?: continue
                val stalePathValid = validAudioCopy(stale.path, stale.size)
                val siblingPathValid = validAudioCopy(sibling.path, sibling.size)
                val pathCompatible =
                    stale.fileKey.isEmpty() ||
                        sibling.fileKey.isEmpty() ||
                        stale.fileKey == sibling.fileKey
                val transferredPath =
                    stalePathValid &&
                        !siblingPathValid &&
                        stale.size == sibling.size &&
                        pathCompatible
                if (transferredPath) {
                    execSQL(
                        "UPDATE tracks SET path=? WHERE id=? AND (path IS NULL OR path='' OR path=?)",
                        arrayOf<Any>(stale.path, sibling.id, sibling.path),
                    )
                    referencedTracks += sibling.id
                }
                if (stale.liked) {
                    execSQL(
                        "UPDATE tracks SET liked=1 WHERE id=? AND liked=0",
                        arrayOf<Any>(sibling.id),
                    )
                    values["favorite/$oldId"] = false
                    values["favorite/${sibling.id}"] = true
                }
                execSQL(
                    "INSERT OR IGNORE INTO downloads(track,position) SELECT ?,position FROM downloads WHERE track=?",
                    arrayOf<Any>(sibling.id, oldId),
                )
                delete("downloads", "track=?", arrayOf(oldId))
                execSQL(
                    "INSERT OR IGNORE INTO playback_progress(track,position,duration,file_key,size) SELECT ?,position,duration,file_key,size FROM playback_progress WHERE track=?",
                    arrayOf<Any>(sibling.id, oldId),
                )
                delete("playback_progress", "track=?", arrayOf(oldId))
                execSQL(
                    "UPDATE tracks SET saved=MAX(saved,(SELECT saved FROM tracks WHERE id=?)) WHERE id=?",
                    arrayOf<Any>(oldId, sibling.id),
                )
                var membershipChanged = false
                for (playlist in snapshot.playlists) {
                    if (
                        !exists(
                            "SELECT 1 FROM playlist_tracks WHERE playlist=? AND track=?",
                            playlist.id.toString(),
                            oldId,
                        )
                    )
                        continue
                    if (
                        exists(
                            "SELECT 1 FROM playlist_tracks WHERE playlist=? AND track=?",
                            playlist.id.toString(),
                            sibling.id,
                        )
                    ) {
                        delete(
                            "playlist_tracks",
                            "playlist=? AND track=?",
                            arrayOf(playlist.id.toString(), oldId),
                        )
                        playlistMutations
                            .getOrPut(playlist.id) { mutableListOf() }
                            .add(oldId to null)
                    } else {
                        execSQL(
                            "UPDATE playlist_tracks SET track=? WHERE playlist=? AND track=?",
                            arrayOf<Any>(sibling.id, playlist.id, oldId),
                        )
                        playlistMutations
                            .getOrPut(playlist.id) { mutableListOf() }
                            .add(oldId to sibling.id)
                    }
                    membershipChanged = true
                }
                for (album in snapshot.albums) {
                    if (
                        !exists(
                            "SELECT 1 FROM album_tracks WHERE album_id=? AND track=?",
                            album.id,
                            oldId,
                        )
                    )
                        continue
                    if (
                        exists(
                            "SELECT 1 FROM album_tracks WHERE album_id=? AND track=?",
                            album.id,
                            sibling.id,
                        )
                    ) {
                        delete(
                            "album_tracks",
                            "album_id=? AND track=?",
                            arrayOf(album.id, oldId),
                        )
                        albumMutations
                            .getOrPut(album.id) { mutableListOf() }
                            .add(oldId to null)
                    } else {
                        execSQL(
                            "UPDATE album_tracks SET track=? WHERE album_id=? AND track=?",
                            arrayOf<Any>(sibling.id, album.id, oldId),
                        )
                        albumMutations
                            .getOrPut(album.id) { mutableListOf() }
                            .add(oldId to sibling.id)
                    }
                    membershipChanged = true
                }
                if (membershipChanged) relinked++
                val remainingRefs =
                    count("SELECT COUNT(*) FROM playlist_tracks WHERE track=?", oldId) +
                        count("SELECT COUNT(*) FROM album_tracks WHERE track=?", oldId) +
                        count("SELECT COUNT(*) FROM downloads WHERE track=?", oldId) +
                        count("SELECT COUNT(*) FROM playback_progress WHERE track=?", oldId)
                val keepPath =
                    stalePathValid && !transferredPath
                if (remainingRefs == 0L && !keepPath) {
                    sync.descriptor(this, oldId)?.let { descriptor ->
                        values["track/$oldId"] = descriptor.put("deleted", true)
                    }
                    delete("tracks", "id=?", arrayOf(oldId))
                    removed++
                } else if (stale.available) {
                    execSQL("UPDATE tracks SET available=0 WHERE id=?", arrayOf<Any>(oldId))
                    unavailableCount++
                }
                referencedTracks += sibling.id
            }
            for (id in verified) {
                if (id in siblings) continue
                val stale = byId[id] ?: continue
                if (!stale.available) continue
                execSQL("UPDATE tracks SET available=0 WHERE id=?", arrayOf<Any>(id))
                unavailableCount++
            }
            for ((playlistId, mutations) in playlistMutations) {
                val uid = runCatching { sync.playlistId(this, playlistId) }.getOrNull()
                val ids = sync.playlistTracks(this, playlistId)
                if (uid != null) {
                    values["playlist/$uid/order"] = JSONArray(ids)
                    for ((oldId, newId) in mutations) {
                        values["playlist/$uid/member/$oldId"] = false
                        if (newId != null) values["playlist/$uid/member/$newId"] = true
                    }
                    ensurePlaylistMixSynced(this, playlistId, uid, values)
                }
                execSQL(
                    "UPDATE playlists SET updated_at=? WHERE id=?",
                    arrayOf<Any>(System.currentTimeMillis(), playlistId),
                )
            }
            for ((albumId, mutations) in albumMutations) {
                val ids =
                    rawQuery(
                            "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                            arrayOf(albumId),
                        )
                        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                values["album/$albumId/order"] = JSONArray(ids)
                for ((oldId, newId) in mutations) {
                    values["album/$albumId/member/$oldId"] = false
                    if (newId != null) values["album/$albumId/member/$newId"] = true
                }
                execSQL(
                    "UPDATE albums SET updated_at=? WHERE id=?",
                    arrayOf<Any>(System.currentTimeMillis(), albumId),
                )
                ensureAlbumMetadataSynced(this, albumId, values)
            }
            if (referencedTracks.isNotEmpty()) sync.references(this, referencedTracks, values)
            sync.edit(this, values)
        }
        if (relinked > 0 || removed > 0 || unavailableCount > 0) reload()
        LibraryRepairResult(relinked, removed, unavailableCount, errors)
    }

    /**
     * Re-point unavailable playlist entries to an existing, playable copy of the same
     * recording. Used after revalidating deleted messages: if Telegram really removed a
     * message but the library still has the recording elsewhere, the playlist keeps working
     * instead of showing "message deleted".
     */
    suspend fun repairPlaylistTracks(playlistId: Long): Int = withContext(Dispatchers.IO) {
        val membersBefore = state.value.playlists.firstOrNull { it.id == playlistId }?.tracks.orEmpty()
        val memberSet = membersBefore.toSet()
        val tracksById = state.value.byId
        val temporaryIds =
            membersBefore.mapNotNull { tracksById[it]?.takeIf(TrackIdentityRepair::isTemporaryCandidate)?.id }.toSet()
        val siblingIds =
            membersBefore
                .mapNotNull { tracksById[it] }
                .filter { track ->
                    track.available &&
                        !track.local &&
                        !track.imported &&
                        track.profileUserId == 0L &&
                        track.chatId > 0L &&
                        confirmedSiblingFor(track)?.let { sibling -> sibling.id !in memberSet } == true
                }
                .map { it.id }
                .toSet()
        var repaired =
            (if (temporaryIds.isNotEmpty())
                reconcileStaleTracks(includeTemporaryIds = true, scopeTrackIds = temporaryIds)
                    .relinked
            else 0) +
                (if (siblingIds.isNotEmpty()) reconcileStaleTracks(siblingIds).relinked else 0)
        writableDatabase.transaction {
            val uid = sync.playlistId(this, playlistId)
            val members =
                rawQuery(
                    "SELECT track FROM playlist_tracks WHERE playlist=? ORDER BY position",
                    arrayOf(playlistId.toString()),
                ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            val present = members.toMutableSet()
            val replacements = mutableListOf<Pair<String, String>>()
            for (id in members) {
                val track = state.value.byId[id] ?: continue
                if (track.available || track.local) continue
                val alias =
                    state.value.duplicates.aliases(id).firstOrNull { candidate ->
                        candidate.id != id && (candidate.available || candidate.local)
                    } ?: continue
                if (alias.id in present) {
                    delete(
                        "playlist_tracks",
                        "playlist=? AND track=?",
                        arrayOf(playlistId.toString(), id),
                    )
                } else {
                    execSQL(
                        "UPDATE playlist_tracks SET track=? WHERE playlist=? AND track=?",
                        arrayOf<Any>(alias.id, playlistId, id),
                    )
                    present.add(alias.id)
                }
                present.remove(id)
                replacements += id to alias.id
                repaired++
            }
            if (repaired > 0) {
                val ids =
                    rawQuery(
                        "SELECT track FROM playlist_tracks WHERE playlist=? ORDER BY position",
                        arrayOf(playlistId.toString()),
                    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                val values = linkedMapOf<String, Any?>("playlist/$uid/order" to JSONArray(ids))
                for ((old, new) in replacements) {
                    values["playlist/$uid/member/$old"] = false
                    values["playlist/$uid/member/$new"] = true
                }
                ensurePlaylistMixSynced(this, playlistId, uid, values)
                sync.references(this, replacements.map { it.second }, values)
                sync.edit(this, values)
            }
        }
        if (repaired > 0) reload()
        repaired
    }

    suspend fun repairAlbumTracks(albumId: String): Int = withContext(Dispatchers.IO) {
        val membersBefore = state.value.albums.firstOrNull { it.id == albumId }?.tracks.orEmpty()
        val memberSet = membersBefore.toSet()
        val tracksById = state.value.byId
        val temporaryIds =
            membersBefore.mapNotNull { tracksById[it]?.takeIf(TrackIdentityRepair::isTemporaryCandidate)?.id }.toSet()
        val siblingIds =
            membersBefore
                .mapNotNull { tracksById[it] }
                .filter { track ->
                    track.available &&
                        !track.local &&
                        !track.imported &&
                        track.profileUserId == 0L &&
                        track.chatId > 0L &&
                        confirmedSiblingFor(track)?.let { sibling -> sibling.id !in memberSet } == true
                }
                .map { it.id }
                .toSet()
        var repaired =
            (if (temporaryIds.isNotEmpty())
                reconcileStaleTracks(includeTemporaryIds = true, scopeTrackIds = temporaryIds)
                    .relinked
            else 0) +
                (if (siblingIds.isNotEmpty()) reconcileStaleTracks(siblingIds).relinked else 0)
        writableDatabase.transaction {
            val members =
                rawQuery(
                    "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                    arrayOf(albumId),
                ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            val present = members.toMutableSet()
            val replacements = mutableListOf<Pair<String, String>>()
            for (id in members) {
                val track = state.value.byId[id] ?: continue
                if (track.available || track.local) continue
                val alias =
                    state.value.duplicates.aliases(id).firstOrNull { candidate ->
                        candidate.id != id && (candidate.available || candidate.local)
                    } ?: continue
                if (alias.id in present) {
                    delete(
                        "album_tracks",
                        "album_id=? AND track=?",
                        arrayOf(albumId, id),
                    )
                } else {
                    execSQL(
                        "UPDATE album_tracks SET track=? WHERE album_id=? AND track=?",
                        arrayOf<Any>(alias.id, albumId, id),
                    )
                    present.add(alias.id)
                }
                present.remove(id)
                replacements += id to alias.id
                repaired++
            }
            if (repaired > 0) {
                val ids =
                    rawQuery(
                        "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                        arrayOf(albumId),
                    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                val values = linkedMapOf<String, Any?>("album/$albumId/order" to JSONArray(ids))
                for ((old, new) in replacements) {
                    values["album/$albumId/member/$old"] = false
                    values["album/$albumId/member/$new"] = true
                }
                ensureAlbumMetadataSynced(this, albumId, values)
                sync.references(this, replacements.map { it.second }, values)
                sync.edit(this, values)
            }
        }
        if (repaired > 0) reload()
        repaired
    }

    /**
     * Merge duplicate recordings into one keeper. Physical files are never deleted; the
     * keeper inherits a local path, favourite state, playlist and album memberships. The
     * removed records receive sync tombstones so every device converges.
     */
    suspend fun mergeTracks(keeperId: String, duplicateIds: List<String>): Int =
        mergeTrackGroups(listOf(keeperId to duplicateIds))

    /**
     * Merges several keeper/duplicate groups atomically. Plans that share a keeper are
     * coalesced before the transaction so every keeper is written once with the union of its
     * donors; [MetadataMerge] then ranks all donors together instead of letting input order
     * decide. Keeper ids are reserved and filtered out of donor lists, so a keeper can never
     * become a duplicate in another group and no caller can schedule a keeper for tombstoning.
     * An id already claimed as a duplicate is skipped. All groups share one snapshot, one
     * transaction and one sync edit, so a failure leaves neither local rows nor sync values
     * half-merged.
     */
    suspend fun mergeTrackGroups(groups: List<Pair<String, List<String>>>): Int =
        withContext(Dispatchers.IO) {
            val keepers = groups.map { it.first }.toSet()
            val claimed = mutableSetOf<String>()
            val coalesced = LinkedHashMap<String, MutableList<String>>()
            for ((keeperId, rawIds) in groups) {
                if (keeperId in claimed) continue
                val ids =
                    rawIds
                        .filter { it != keeperId && it !in claimed && it !in keepers }
                        .distinct()
                if (ids.isEmpty()) continue
                coalesced.getOrPut(keeperId) { mutableListOf() }.addAll(ids)
                claimed += ids
            }
            val snapshot = state.value
            val merged =
                writableDatabase.transaction {
                    val values = linkedMapOf<String, Any?>()
                    var removed = 0
                    for ((keeperId, ids) in coalesced) {
                        val keeper = snapshot.byId[keeperId] ?: continue
                        val duplicates = ids.mapNotNull { snapshot.byId[it] }
                        if (duplicates.isEmpty()) continue
                        removed += mergeGroup(this, keeper, duplicates, values)
                    }
                    if (removed > 0) sync.edit(this, values)
                    removed
                }
            if (merged > 0) reload()
            merged
        }

    private fun mergeGroup(
        db: SqlDatabase,
        keeper: Track,
        duplicates: List<Track>,
        values: MutableMap<String, Any?>,
    ): Int {
        val keeperId = keeper.id
        val ids = duplicates.map { it.id }
        if (keeper.path.isEmpty()) {
            duplicates
                .filter { it.path.isNotEmpty() && File(it.path).isFile }
                .sortedWith(
                    compareByDescending<Track> { it.available }
                        .thenByDescending { it.size }
                        .thenBy { it.id }
                )
                .firstOrNull()
                ?.let {
                    db.execSQL(
                        "UPDATE tracks SET path=? WHERE id=?",
                        arrayOf<Any>(it.path, keeperId),
                    )
                }
        }
        val meta = MetadataMerge.plan(keeper, duplicates)
        meta.year?.let {
            db.execSQL(
                "UPDATE tracks SET year=?,year_source=?,year_locked=? WHERE id=?",
                arrayOf<Any>(it.year, it.source, if (it.locked) 1 else 0, keeperId),
            )
        }
        meta.genre?.let {
            db.execSQL(
                "UPDATE tracks SET genre=?,genre_source=?,genre_locked=? WHERE id=?",
                arrayOf<Any>(it.genre, it.source, if (it.locked) 1 else 0, keeperId),
            )
        }
        meta.art?.let {
            db.execSQL("UPDATE tracks SET art=? WHERE id=?", arrayOf<Any>(it, keeperId))
        }
        val liked = keeper.liked || duplicates.any { it.liked }
        if (liked) {
            db.execSQL("UPDATE tracks SET liked=1 WHERE id=?", arrayOf<Any>(keeperId))
            values["favorite/$keeperId"] = true
        }
        db.rawQuery(
                "SELECT id,sync_id FROM playlists WHERE account=?",
                arrayOf(sync.account.toString()),
            ).use { playlists ->
                while (playlists.moveToNext()) {
                    val playlist = playlists.getLong(0)
                    val uid = playlists.getString(1)
                    val members =
                        db.rawQuery(
                                "SELECT track FROM playlist_tracks WHERE playlist=? ORDER BY position",
                                arrayOf(playlist.toString()),
                            ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                    if (members.none { it in ids }) continue
                    val present = members.toMutableSet()
                    for (id in ids) {
                        if (id !in present) continue
                        if (keeperId in present) {
                            db.delete(
                                "playlist_tracks",
                                "playlist=? AND track=?",
                                arrayOf(playlist.toString(), id),
                            )
                        } else {
                            db.execSQL(
                                "UPDATE playlist_tracks SET track=? WHERE playlist=? AND track=?",
                                arrayOf<Any>(keeperId, playlist, id),
                            )
                            present.add(keeperId)
                        }
                        present.remove(id)
                        values["playlist/$uid/member/$id"] = false
                    }
                    val order =
                        db.rawQuery(
                                "SELECT track FROM playlist_tracks WHERE playlist=? ORDER BY position",
                                arrayOf(playlist.toString()),
                            ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                    values["playlist/$uid/order"] = JSONArray(order)
                    if (keeperId in present) values["playlist/$uid/member/$keeperId"] = true
                    ensurePlaylistMixSynced(db, playlist, uid, values)
                }
            }
        db.rawQuery(
                "SELECT id FROM albums WHERE account=?",
                arrayOf(sync.account.toString()),
            ).use { albums ->
                while (albums.moveToNext()) {
                    val albumId = albums.getString(0)
                    val members =
                        db.rawQuery(
                                "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                                arrayOf(albumId),
                            ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                    if (members.none { it in ids }) continue
                    val present = members.toMutableSet()
                    for (id in ids) {
                        if (id !in present) continue
                        if (keeperId in present) {
                            db.delete(
                                "album_tracks",
                                "album_id=? AND track=?",
                                arrayOf(albumId, id),
                            )
                        } else {
                            db.execSQL(
                                "UPDATE album_tracks SET track=? WHERE album_id=? AND track=?",
                                arrayOf<Any>(keeperId, albumId, id),
                            )
                            present.add(keeperId)
                        }
                        present.remove(id)
                        values["album/$albumId/member/$id"] = false
                    }
                    val order =
                        db.rawQuery(
                                "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                                arrayOf(albumId),
                            ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                    values["album/$albumId/order"] = JSONArray(order)
                    if (keeperId in present) values["album/$albumId/member/$keeperId"] = true
                    ensureAlbumMetadataSynced(db, albumId, values)
                }
            }
        val placeholders = ids.joinToString(",") { "?" }
        db.execSQL(
            "INSERT OR IGNORE INTO downloads(track,position) SELECT ?,position FROM downloads WHERE track IN($placeholders) ORDER BY position LIMIT 1",
            (listOf<Any?>(keeperId) + ids).toTypedArray(),
        )
        db.execSQL(
            "DELETE FROM downloads WHERE track IN($placeholders)",
            ids.toTypedArray(),
        )
        db.execSQL(
            "INSERT OR IGNORE INTO playback_progress(track,position,duration,file_key,size) SELECT ?,position,duration,file_key,size FROM playback_progress WHERE track IN($placeholders) ORDER BY position DESC LIMIT 1",
            (listOf<Any?>(keeperId) + ids).toTypedArray(),
        )
        db.execSQL(
            "DELETE FROM playback_progress WHERE track IN($placeholders)",
            ids.toTypedArray(),
        )
        for (id in ids) {
            sync.descriptor(db, id)?.let { values["track/$id"] = it.put("deleted", true) }
            values["favorite/$id"] = false
        }
        for (chunk in ids.chunked(400)) {
            db.execSQL(
                "DELETE FROM tracks WHERE id IN(${chunk.joinToString(",") { "?" }})",
                chunk.toTypedArray(),
            )
        }
        sync.descriptor(db, keeperId)?.let { values["track/$keeperId"] = it }
        return duplicates.size
    }

    /**
     * Local library snapshot for backup/diagnostics. Paths, file keys and Telegram chat/message
     * references are omitted by default; [includeDiagnostics] is an explicit opt-in.
     */
    fun exportJson(includeDiagnostics: Boolean = false): String {
        val state = state.value
        val tracks =
            JSONArray().apply {
                state.tracks
                    .sortedWith(compareBy<Track> { it.artist.lowercase() }.thenBy { it.title.lowercase() })
                    .forEach { track ->
                        put(
                            JSONObject()
                                .put("id", track.id)
                                .put("title", track.title)
                                .put("artist", track.artist)
                                .put("duration", track.duration)
                                .put("size", track.size)
                                .put("source", track.source)
                                .put("liked", track.liked)
                                .put("local", track.local)
                                .put("available", track.available)
                                .put("temporary", track.temporary)
                                .put("imported", track.imported)
                                .apply {
                                    if (includeDiagnostics) {
                                        put("chat", track.chatId)
                                        put("message", track.messageId)
                                        put("origin_chat", track.originChatId)
                                        put("origin_message", track.originMessageId)
                                        put("file_key", track.fileKey)
                                        put("path", track.path)
                                    }
                                }
                        )
                    }
            }
        val albums =
            JSONArray().apply {
                state.albums.forEach { album ->
                    put(
                        JSONObject()
                            .put("id", album.id)
                            .put("title", album.title)
                            .put("artist", album.artist)
                            .put("year", album.year)
                            .put("genre", album.genre)
                            .apply {
                                if (includeDiagnostics) put("cover", album.coverUrl)
                            }
                            .put("tracks", JSONArray(album.tracks))
                    )
                }
            }
        val playlists =
            JSONArray().apply {
                state.playlists.forEach { playlist ->
                    put(
                        JSONObject()
                            .put("id", playlist.id)
                            .put("name", playlist.name)
                            .put("description", playlist.description)
                            .apply {
                                if (includeDiagnostics) put("cover", playlist.coverUrl)
                            }
                            .put("mix", playlist.mixEnabled)
                            .put("tracks", JSONArray(playlist.tracks))
                    )
                }
            }
        val sources =
            JSONArray().apply {
                state.sources.forEach { source ->
                    put(
                        JSONObject()
                            .put("id", source.id)
                            .put("title", source.title)
                            .put("profile", source.profile)
                    )
                }
            }
        return JSONObject()
            .put("schema", 1)
            .put("exported_at", System.currentTimeMillis())
            .put("tracks", tracks)
            .put("albums", albums)
            .put("playlists", playlists)
            .put("sources", sources)
            .toString(2)
    }

    /** Generates and writes the export on a background dispatcher, then returns the file. */
    suspend fun exportFile(): File =
        withContext(Dispatchers.IO) {
            val directory = File(platform.cacheDir, "exports").apply { mkdirs() }
            val file = File(directory, "mlib-library-${System.currentTimeMillis()}.json")
            file.writeText(exportJson())
            file
        }

    suspend fun removeFromPlaylist(playlist: Long, track: String) =
        removeFromPlaylist(playlist, listOf(track))

    suspend fun removeFromPlaylist(playlist: Long, tracks: List<String>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                val uid = sync.playlistId(this, playlist)
                tracks.forEach { track ->
                    delete(
                        "playlist_tracks",
                        "playlist=? AND track=?",
                        arrayOf(playlist.toString(), track),
                    )
                }
                execSQL("UPDATE playlists SET updated_at=? WHERE id=?", arrayOf<Any>(System.currentTimeMillis(), playlist))
                val remaining = sync.playlistTracks(this, playlist)
                val values = linkedMapOf<String, Any?>(
                    "playlist/$uid/order" to JSONArray(remaining)
                )
                for (track in tracks) values["playlist/$uid/member/$track"] = false
                ensurePlaylistMixSynced(this, playlist, uid, values)
                sync.edit(this, values)
            }
            reload()
        }

    suspend fun renamePlaylist(id: Long, name: String) =
        withContext(Dispatchers.IO) {
            require(name.isNotBlank()) { tr(R.string.playlist_name_required) }
            writableDatabase.transaction {
                val uid = sync.playlistId(this, id)
                update(
                    "playlists",
                    Values().apply { put("name", name.trim().take(80)); put("updated_at", System.currentTimeMillis()) },
                    "id=?",
                    arrayOf(id.toString()),
                )
                sync.edit(this, mapOf("playlist/$uid/name" to name.trim().take(80)))
            }
            reload()
        }

    suspend fun updatePlaylistMetadata(
        id: Long,
        description: String,
        coverUrl: String,
    ) = withContext(Dispatchers.IO) {
        require(description.length <= 512) { tr(R.string.playlist_description_too_long) }
        require(coverUrl.length <= 400_000) { tr(R.string.playlist_cover_too_long) }
        writableDatabase.transaction {
            val uid = sync.playlistId(this, id)
            val now = System.currentTimeMillis()
            val createdAt =
                rawQuery(
                        "SELECT created_at FROM playlists WHERE id=? AND account=?",
                        arrayOf(id.toString(), sync.account.toString()),
                    )
                    .use { c ->
                        if (c.moveToFirst() && c.getLong(0) > 0L) c.getLong(0) else now
                    }
            update(
                "playlists",
                Values().apply {
                    put("description", description.trim())
                    put("cover_url", coverUrl.trim())
                    put("updated_at", now)
                },
                "id=? AND account=?",
                arrayOf(id.toString(), sync.account.toString()),
            )
            sync.edit(
                this,
                mapOf(
                    "playlist/$uid/metadata" to JSONObject()
                        .put("description", description.trim())
                        .put("cover", coverUrl.trim())
                        .put("created", createdAt)
                        .put("updated", now),
                ),
            )
        }
        reload()
    }

    suspend fun setPlaylistMixEnabled(id: Long, enabled: Boolean) =
        withContext(Dispatchers.IO) {
            val changed =
                writableDatabase.transaction {
                    val row =
                        rawQuery(
                                "SELECT sync_id,mix_enabled FROM playlists WHERE id=? AND account=?",
                                arrayOf(id.toString(), sync.account.toString()),
                            )
                            .use { c ->
                                if (!c.moveToFirst()) null
                                else c.getString(0) to (c.getInt(1) == 1)
                            }
                    if (row == null || row.second == enabled) return@transaction false
                    val updated =
                        update(
                            "playlists",
                            Values().apply {
                                put("mix_enabled", if (enabled) 1 else 0)
                                put("updated_at", System.currentTimeMillis())
                            },
                            "id=? AND account=?",
                            arrayOf(id.toString(), sync.account.toString()),
                        )
                    if (updated > 0) {
                        sync.edit(this, mapOf("playlist/${row.first}/mix" to enabled))
                        true
                    } else false
                }
            if (changed) reload()
        }

    suspend fun reorderPlaylist(id: Long, order: List<String>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                val current = mutableListOf<String>()
                rawQuery(
                        "SELECT track FROM playlist_tracks WHERE playlist=? ORDER BY position",
                        arrayOf(id.toString()),
                    )
                    .use { c ->
                        while (c.moveToNext()) current += c.getString(0)
                    }
                val members = current.toSet()
                val requested = order.toSet()
                val merged =
                    order.distinct().filter { it in members } + current.filter { it !in requested }
                compileStatement(
                        "UPDATE playlist_tracks SET position=? WHERE playlist=? AND track=?"
                    )
                    .use { statement ->
                        merged.forEachIndexed { index, track ->
                            statement.bindLong(1, index.toLong())
                            statement.bindLong(2, id)
                            statement.bindString(3, track)
                            statement.executeUpdateDelete()
                        }
                    }
                execSQL("UPDATE playlists SET updated_at=? WHERE id=?", arrayOf<Any>(System.currentTimeMillis(), id))
                val uid = sync.playlistId(this, id)
                val values = linkedMapOf<String, Any?>("playlist/$uid/order" to JSONArray(merged))
                ensurePlaylistMixSynced(this, id, uid, values)
                sync.edit(this, values)
            }
            reload()
        }

    suspend fun reorderPlaylists(ids: List<Long>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                compileStatement("UPDATE playlists SET position=? WHERE id=? AND account=?")
                    .use { statement ->
                        ids.forEachIndexed { index, id ->
                            statement.bindLong(1, index.toLong())
                            statement.bindLong(2, id)
                            statement.bindLong(3, sync.account)
                            statement.executeUpdateDelete()
                        }
                    }
            }
            reload()
        }

    suspend fun deletePlaylist(id: Long) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                val uid = sync.playlistId(this, id)
                delete("playlist_tracks", "playlist=?", arrayOf(id.toString()))
                delete("playlists", "id=?", arrayOf(id.toString()))
                sync.edit(this, mapOf("playlist/$uid/deleted" to true))
            }
            reload()
        }

    suspend fun enqueue(ids: List<String>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                var position =
                    rawQuery("SELECT COALESCE(MAX(position),-1)+1 FROM downloads", null).use {
                        it.moveToFirst()
                        it.getLong(0)
                    }
                compileStatement("INSERT OR IGNORE INTO downloads(track,position) VALUES(?,?)")
                    .use { statement ->
                        ids.distinct().forEach { id ->
                            statement.bindString(1, id)
                            statement.bindLong(2, position++)
                            statement.executeInsert()
                        }
                    }
            }
        }

    suspend fun pending(): List<String> =
        withContext(Dispatchers.IO) {
            val result = mutableListOf<String>()
            readableDatabase.rawQuery("SELECT track FROM downloads ORDER BY position", null).use { c
                ->
                while (c.moveToNext()) result += c.getString(0)
            }
            result
        }

    suspend fun dequeue(id: String) =
        withContext(Dispatchers.IO) {
            writableDatabase.delete("downloads", "track=?", arrayOf(id))
            Unit
        }

    suspend fun clearDownloads() =
        withContext(Dispatchers.IO) {
            writableDatabase.delete("downloads", null, null)
            Unit
        }

    /**
     * Deletes imported tracks (including ghost/empty-path synced copies) and removes their
     * local rows/tombstones in one transaction. Audio paths are only deleted when they
     * canonically resolve inside the app-owned imports directory. Audio deletion failures
     * leave the row untouched; artwork deletion is best effort and never strands a row.
     */
    suspend fun removeImportedBatch(
        tracks: List<Track>,
        reloadAfter: Boolean = true,
    ): LocalRemovalSummary =
        withContext(Dispatchers.IO) {
            if (tracks.isEmpty()) return@withContext LocalRemovalSummary()
            val failures = mutableListOf<LocalRemovalFailure>()
            val skipped = mutableListOf<LocalRemovalSkip>()
            val unique = LinkedHashMap<String, Track>()
            for (track in tracks) {
                if (track.id.isBlank()) {
                    skipped += TrackDeletion.skip(track, LocalRemovalReason.INVALID_TRACK)
                    continue
                }
                if (!track.imported) {
                    skipped += TrackDeletion.skip(track, LocalRemovalReason.UNSUPPORTED)
                    continue
                }
                unique.putIfAbsent(track.id, track)
            }
            val successful = mutableListOf<Track>()
            for (track in unique.values) {
                val outcome = deleteImportedAudioFile(track)
                if (!outcome.removed) {
                    failures +=
                        TrackDeletion.failure(
                            listOf(track),
                            outcome.reason.ifBlank { LocalRemovalReason.AUDIO_DELETE_FAILED },
                            outcome.message,
                        )
                    continue
                }
                successful += track
            }
            if (successful.isNotEmpty()) {
                writableDatabase.transaction { removeLibraryRowsTransaction(this, successful) }
            }
            if (reloadAfter && successful.isNotEmpty()) reload()
            LocalRemovalSummary(
                importedDeleted = successful.size,
                copiesRemoved = 0,
                failed = failures,
                skipped = skipped,
            )
        }

    /**
     * Deletes the local audio copy of an imported track using the same containment and
     * best-effort artwork semantics as [removeImportedBatch]. Missing/empty paths are ghosts
     * and succeed; paths outside the app imports directory or audio deletion failures report
     * a stable failure so callers keep the row and do not write a tombstone.
     */
    internal fun deleteImportedAudioFile(track: Track): CopyRemovalOutcome {
        val path = track.path
        if (path.isNotBlank() && File(path).exists()) {
            val owned = TrackDeletion.ownedImportFile(path, platform.importsDir)
            if (owned == null) {
                return CopyRemovalOutcome(
                    removed = false,
                    reason = LocalRemovalReason.PATH_OUTSIDE_IMPORTS,
                    message = "Imported audio path is outside the app imports directory",
                )
            }
            if (!File(path).delete()) {
                return CopyRemovalOutcome(
                    removed = false,
                    reason = LocalRemovalReason.AUDIO_DELETE_FAILED,
                    message = tr(R.string.file_unavailable),
                )
            }
        }
        if (track.art.isNotBlank()) {
            val ownedArt = TrackDeletion.ownedImportFile(track.art, platform.importsDir)
            if (ownedArt != null) runCatching { File(track.art).delete() }
        }
        return CopyRemovalOutcome(removed = true)
    }

    /**
     * Hard-removes any library tracks (imported, local copy, stream-only or profile) and
     * writes their permanent sync tombstones plus membership/order cleanup in one transaction.
     * File deletion is the caller's responsibility before invoking this method. Chunked SQL
     * keeps large selections within SQLite variable limits and reload can be deferred so a
     * batch performs a single reload.
     */
    suspend fun removeLibraryBatch(
        tracks: List<Track>,
        reloadAfter: Boolean = true,
    ): LibraryRemovalSummary =
        withContext(Dispatchers.IO) {
            val skipped = mutableListOf<LibraryRemovalSkip>()
            val unique = LinkedHashMap<String, Track>()
            for (track in tracks) {
                if (track.id.isBlank()) {
                    skipped += LibraryRemoval.skip(track, LocalRemovalReason.INVALID_TRACK)
                    continue
                }
                if (unique.containsKey(track.id)) {
                    skipped += LibraryRemoval.skip(track, LocalRemovalReason.DUPLICATE)
                    continue
                }
                unique[track.id] = track
            }
            if (unique.isEmpty()) return@withContext LibraryRemovalSummary(skipped = skipped)
            val list = unique.values.toList()
            val ids = list.map { it.id }
            writableDatabase.transaction { removeLibraryRowsTransaction(this, list) }
            if (reloadAfter) reload()
            LibraryRemovalSummary(
                libraryRemoved = ids.size,
                importedDeleted = list.count { it.imported },
                copiesRemoved =
                    list.count { !it.imported && it.profileUserId == 0L && it.path.isNotBlank() },
                streamOnlyRemoved =
                    list.count { !it.imported && it.profileUserId == 0L && it.path.isBlank() },
                skipped = skipped,
                removedTrackIds = ids,
            )
        }

    private fun removeLibraryRowsTransaction(db: SqlDatabase, tracks: List<Track>) {
        val distinct = tracks.distinctBy { it.id }.filter { it.id.isNotBlank() }
        if (distinct.isEmpty()) return
        val ids = distinct.map { it.id }
        val values = linkedMapOf<String, Any?>()
        sync.references(db, ids, values)
        for (track in distinct) {
            val id = track.id
            val descriptor =
                (values["track/$id"] as? JSONObject) ?: fallbackTrackDescriptor(track).also {
                    values["track/$id"] = it
                }
            descriptor.put("deleted", true)
            values["favorite/$id"] = false
        }
        cleanupRemovedRows(db, distinct, ids, values)
        sync.edit(db, values)
    }

    private fun fallbackTrackDescriptor(track: Track): JSONObject =
        JSONObject()
            .put("id", track.id)
            .put("chat", track.chatId)
            .put("message", track.messageId)
            .put("title", track.title.take(8192))
            .put("artist", track.artist.take(8192))
            .put("duration", track.duration)
            .put("size", track.size)
            .put("source", track.source.take(8192))
            .put("date", track.date)
            .put("document", track.document)
            .put("key", track.fileKey.take(8192))
            .put("remote", track.remoteId.take(8192))
            .put("profile", track.profileUserId)
            .put("username", "")
            .put("art", "")
            .put("year", track.year.coerceIn(0, 3000))
            .put("genre", track.genre.take(128))
            .put("year_source", track.yearSource.take(32))
            .put("year_locked", track.yearLocked)
            .put("genre_source", track.genreSource.take(32))
            .put("genre_locked", track.genreLocked)
            .put("origin_chat", track.originChatId)
            .put("origin_message", track.originMessageId.coerceAtLeast(0L))

    private fun cleanupRemovedRows(
        db: SqlDatabase,
        tracks: List<Track>,
        ids: List<String>,
        values: MutableMap<String, Any?>,
    ) {
        val affectedPlaylists = LinkedHashMap<Long, String>()
        val removedPlaylistMembers = LinkedHashMap<Long, MutableSet<String>>()
        val affectedAlbums = LinkedHashMap<String, MutableSet<String>>()
        for (chunk in ids.chunked(400)) {
            val args = chunk.toTypedArray()
            val placeholders = chunk.joinToString(",") { "?" }
            db.rawQuery(
                    "SELECT DISTINCT p.id,p.sync_id FROM playlists p JOIN playlist_tracks pt ON p.id=pt.playlist WHERE pt.track IN($placeholders)",
                    args,
                )
                .use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        if (id !in affectedPlaylists) affectedPlaylists[id] = c.getString(1)
                    }
                }
            db.rawQuery(
                    "SELECT playlist,track FROM playlist_tracks WHERE track IN($placeholders)",
                    args,
                )
                .use { c ->
                    while (c.moveToNext())
                        removedPlaylistMembers.getOrPut(c.getLong(0)) { mutableSetOf() }
                            .add(c.getString(1))
                }
            db.rawQuery(
                    "SELECT album_id,track FROM album_tracks WHERE track IN($placeholders)",
                    args,
                )
                .use { c ->
                    while (c.moveToNext())
                        affectedAlbums.getOrPut(c.getString(0)) { mutableSetOf() }
                            .add(c.getString(1))
                }
        }
        for (chunk in ids.chunked(400)) {
            val args = chunk.toTypedArray()
            val placeholders = chunk.joinToString(",") { "?" }
            db.delete("playlist_tracks", "track IN($placeholders)", args)
            db.delete("album_tracks", "track IN($placeholders)", args)
        }
        for ((playlistId, syncId) in affectedPlaylists) {
            if (syncId.isBlank()) continue
            val remaining =
                db.rawQuery(
                        "SELECT track FROM playlist_tracks WHERE playlist=? ORDER BY position",
                        arrayOf(playlistId.toString()),
                    )
                    .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            values["playlist/$syncId/order"] = JSONArray(remaining)
            removedPlaylistMembers[playlistId].orEmpty().forEach {
                values["playlist/$syncId/member/$it"] = false
            }
            ensurePlaylistMixSynced(db, playlistId, syncId, values)
        }
        for ((albumId, removed) in affectedAlbums) {
            val remaining =
                db.rawQuery(
                        "SELECT track FROM album_tracks WHERE album_id=? ORDER BY position",
                        arrayOf(albumId),
                    )
                    .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            values["album/$albumId/order"] = JSONArray(remaining)
            removed.forEach { values["album/$albumId/member/$it"] = false }
            ensureAlbumMetadataSynced(db, albumId, values)
        }
        val contentKeys = mutableSetOf<String>()
        for (chunk in ids.chunked(400)) {
            val args = chunk.toTypedArray()
            val placeholders = chunk.joinToString(",") { "?" }
            db.rawQuery(
                    "SELECT DISTINCT content_key FROM loudness_links WHERE track_id IN($placeholders)",
                    args,
                )
                .use { c -> while (c.moveToNext()) contentKeys += c.getString(0) }
            db.delete("downloads", "track IN($placeholders)", args)
            db.delete("playback_progress", "track IN($placeholders)", args)
            db.delete("crossfade_envelopes", "track_id IN($placeholders)", args)
            db.delete("mix_analyses", "track_id IN($placeholders)", args)
            db.delete("metadata_changes", "track IN($placeholders)", args)
            db.delete("loudness_links", "track_id IN($placeholders)", args)
            db.delete("tracks", "id IN($placeholders)", args)
        }
        for (chunk in contentKeys.toList().chunked(400)) {
            val args = chunk.toTypedArray()
            val placeholders = chunk.joinToString(",") { "?" }
            db.execSQL(
                "DELETE FROM loudness_tracks WHERE content_key IN($placeholders) AND NOT EXISTS(SELECT 1 FROM loudness_links WHERE loudness_links.content_key=loudness_tracks.content_key)",
                args,
            )
        }
        val tempKeys = tracks.map { it.fileKey }.filter { it.isNotBlank() }.distinct()
        val tempPaths = tracks.map { it.path }.filter { it.isNotBlank() }.distinct()
        val tempKeySet = tempKeys.toSet()
        val tempPathSet = tempPaths.toSet()
        if (tempKeySet.isNotEmpty() || tempPathSet.isNotEmpty()) {
            val retainedKeys = mutableSetOf<String>()
            for (chunk in tempKeys.chunked(400)) {
                db.rawQuery(
                        "SELECT DISTINCT file_key FROM tracks WHERE file_key IN(${chunk.joinToString(",") { "?" }})",
                        chunk.toTypedArray(),
                    )
                    .use { c ->
                        while (c.moveToNext()) c.getString(0).takeIf { it.isNotEmpty() }?.let { retainedKeys += it }
                    }
            }
            val retainedPaths = mutableSetOf<String>()
            for (chunk in tempPaths.chunked(400)) {
                db.rawQuery(
                        "SELECT DISTINCT path FROM tracks WHERE path IN(${chunk.joinToString(",") { "?" }})",
                        chunk.toTypedArray(),
                    )
                    .use { c ->
                        while (c.moveToNext()) c.getString(0).takeIf { it.isNotEmpty() }?.let { retainedPaths += it }
                    }
            }
            val removeTemporaryKeys = mutableListOf<String>()
            db.rawQuery("SELECT file_key,path FROM temporary_audio", null).use { c ->
                while (c.moveToNext()) {
                    val key = c.getString(0)
                    val path = c.getString(1)
                    val matches = key in tempKeySet || path in tempPathSet
                    if (matches && key !in retainedKeys && path !in retainedPaths)
                        removeTemporaryKeys += key
                }
            }
            for (chunk in removeTemporaryKeys.distinct().chunked(400))
                db.delete(
                    "temporary_audio",
                    "file_key IN(${chunk.joinToString(",") { "?" }})",
                    chunk.toTypedArray(),
                )
        }
    }

    /**
     * Clears local path/saved/file bindings for every alias row sharing the same physical
     * copy (path or file key), and removes pending download/temporary queue rows. The
     * Telegram-backed track remains in the library without tombstones or membership edits.
     */
    internal suspend fun clearLocalCopy(track: Track) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                val parts = mutableListOf("id=?")
                val args = mutableListOf(track.id)
                if (track.path.isNotEmpty()) {
                    parts += "(path!='' AND path=?)"
                    args += track.path
                }
                if (track.fileKey.isNotEmpty()) {
                    parts += "(file_key!='' AND file_key=?)"
                    args += track.fileKey
                }
                val where = "(chat!=0 OR profile_user!=0) AND (${parts.joinToString(" OR ")})"
                val ids = linkedSetOf(track.id)
                val keys = linkedSetOf<String>()
                if (track.fileKey.isNotEmpty()) keys += track.fileKey
                val paths = linkedSetOf<String>()
                if (track.path.isNotEmpty()) paths += track.path
                rawQuery(
                        "SELECT id,file_key,path FROM tracks WHERE $where",
                        args.toTypedArray(),
                    )
                    .use { c ->
                        while (c.moveToNext()) {
                            ids += c.getString(0)
                            c.getString(1).takeIf { it.isNotEmpty() }?.let { keys += it }
                            c.getString(2).takeIf { it.isNotEmpty() }?.let { paths += it }
                        }
                    }
                update(
                    "tracks",
                    Values().apply {
                        put("path", "")
                        put("saved", 0)
                        put("file", 0)
                    },
                    where,
                    args.toTypedArray(),
                )
                for (chunk in ids.toList().chunked(400))
                    delete(
                        "downloads",
                        "track IN(${chunk.joinToString(",") { "?" }})",
                        chunk.toTypedArray(),
                    )
                for (chunk in keys.toList().chunked(400))
                    delete(
                        "temporary_audio",
                        "file_key IN(${chunk.joinToString(",") { "?" }})",
                        chunk.toTypedArray(),
                    )
                for (chunk in paths.toList().chunked(400))
                    delete(
                        "temporary_audio",
                        "path IN(${chunk.joinToString(",") { "?" }})",
                        chunk.toTypedArray(),
                    )
            }
        }

    suspend fun removeLocal(track: Track) {
        if (track.imported) {
            val summary = removeImportedBatch(listOf(track), reloadAfter = true)
            val failure = summary.failed.firstOrNull()
            if (failure != null)
                error(failure.message.ifBlank { tr(R.string.file_unavailable) })
        } else {
            clearLocalCopy(track)
            reload()
        }
    }

    suspend fun verifyFiles() =
        withContext(Dispatchers.IO) {
            val missing = mutableListOf<Triple<String, String, Long>>()
            val checked = mutableMapOf<Pair<String, Long>, Boolean>()
            readableDatabase.rawQuery("SELECT id,path,size FROM tracks WHERE path!=''", null).use {
                c ->
                while (c.moveToNext()) {
                    val path = c.getString(1)
                    if (
                        !checked.getOrPut(path to c.getLong(2)) {
                            validAudioCopy(path, c.getLong(2))
                        }
                    )
                        missing += Triple(c.getString(0), path, c.getLong(2))
                }
            }
            if (missing.isNotEmpty())
                writableDatabase.transaction {
                    compileStatement("UPDATE tracks SET path='' WHERE id=? AND path=? AND size=?")
                        .use { statement ->
                            for ((id, path, size) in missing) {
                                statement.bindString(1, id)
                                statement.bindString(2, path)
                                statement.bindLong(3, size)
                                statement.executeUpdateDelete()
                            }
                        }
                }
            reload()
        }

    suspend fun clearTelegram() =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                val albumChanges = linkedMapOf<String, Any?>()
                val affectedAlbums = linkedSetOf<String>()
                rawQuery(
                    "SELECT album_id,track FROM album_tracks WHERE track IN (SELECT id FROM tracks WHERE chat!=0 OR profile_user!=0)",
                    null,
                ).use { c ->
                    while (c.moveToNext()) {
                        val albumId = c.getString(0)
                        affectedAlbums += albumId
                        albumChanges["album/$albumId/member/${c.getString(1)}"] = false
                    }
                }
                for (albumId in affectedAlbums) ensureAlbumMetadataSynced(this, albumId, albumChanges)
                sync.edit(this, albumChanges)
                execSQL("DELETE FROM album_tracks WHERE track IN (SELECT id FROM tracks WHERE chat!=0 OR profile_user!=0)")
                execSQL(
                    "DELETE FROM playlist_tracks WHERE track IN (SELECT id FROM tracks WHERE chat!=0 OR profile_user!=0)"
                )
                execSQL("DELETE FROM tracks WHERE chat!=0 OR profile_user!=0")
                execSQL("DELETE FROM tracks WHERE cloud=1 AND path=''")
                delete("sources", null, null)
                delete("profiles", null, null)
                delete("downloads", null, null)
                delete("temporary_audio", null, null)
            }
            reload()
        }

    suspend fun temporaryFiles(): List<TemporaryAudio> =
        withContext(Dispatchers.IO) {
            val result = mutableListOf<TemporaryAudio>()
            readableDatabase
                .rawQuery("SELECT file_key,remote_id,path FROM temporary_audio", null)
                .use { c ->
                    while (c.moveToNext()) result +=
                        TemporaryAudio(c.getString(0), c.getString(1), c.getString(2))
                }
            result
        }

    suspend fun ownsTemporary(key: String): Boolean =
        withContext(Dispatchers.IO) {
            readableDatabase
                .rawQuery("SELECT 1 FROM temporary_audio WHERE file_key=?", arrayOf(key))
                .use { it.moveToFirst() }
        }

    suspend fun savedCopy(key: String, path: String): Boolean =
        withContext(Dispatchers.IO) {
            readableDatabase
                .rawQuery(
                    "SELECT 1 FROM tracks WHERE saved=1 AND ((file_key!='' AND file_key=?) OR (path!='' AND path=?)) LIMIT 1",
                    arrayOf(key, path),
                )
                .use { it.moveToFirst() }
        }

    suspend fun claimTemporary(file: TemporaryAudio) =
        withContext(Dispatchers.IO) {
            writableDatabase.insertWithOnConflict(
                "temporary_audio",
                null,
                Values().apply {
                    put("file_key", file.key)
                    put("remote_id", file.remote)
                    put("path", file.path)
                },
                SqlDatabase.CONFLICT_IGNORE,
            )
            Unit
        }

    suspend fun retainTracks(ids: List<String>) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                compileStatement(
                        "UPDATE tracks SET saved=1 WHERE id=? OR (file_key!='' AND file_key=(SELECT file_key FROM tracks WHERE id=?)) OR (path!='' AND path=(SELECT path FROM tracks WHERE id=?))"
                    )
                    .use { save ->
                        compileStatement(
                                "DELETE FROM temporary_audio WHERE EXISTS (SELECT 1 FROM tracks WHERE tracks.file_key=temporary_audio.file_key AND saved=1)"
                            )
                            .use { remove ->
                                for (id in ids.distinct()) {
                                    for (i in 1..3) save.bindString(i, id)
                                    save.executeUpdateDelete()
                                }
                                remove.executeUpdateDelete()
                            }
                    }
            }
        }

    suspend fun rememberTemporaryPath(key: String, path: String) =
        withContext(Dispatchers.IO) {
            if (path.isNotEmpty())
                writableDatabase.update(
                    "temporary_audio",
                    Values().apply { put("path", path) },
                    "file_key=?",
                    arrayOf(key),
                )
            Unit
        }

    suspend fun retainTemporaryFiles() =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                execSQL(
                    "UPDATE tracks SET saved=1 WHERE file_key IN (SELECT file_key FROM temporary_audio)"
                )
                delete("temporary_audio", null, null)
            }
        }

    suspend fun forgetTemporary(file: TemporaryAudio, path: String) =
        withContext(Dispatchers.IO) {
            writableDatabase.transaction {
                delete("temporary_audio", "file_key=?", arrayOf(file.key))
                update(
                    "tracks",
                    Values().apply { put("path", "") },
                    "file_key=? OR (path!='' AND path=?)",
                    arrayOf(file.key, path),
                )
            }
        }
}

internal fun normalizeAlbumText(value: String): String = value.lowercase().filter { it.isLetterOrDigit() }
