package app.spotygram

class PodcastStore(
    private val db: SqlDatabase,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    fun shows(): List<PodcastShow> =
        db.rawQuery(
            "SELECT $SHOW_COLUMNS FROM podcast_shows WHERE subscribed=1 ORDER BY sort_order, title COLLATE NOCASE, title, id",
            null,
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.show()) }
        }

    fun show(id: String): PodcastShow? =
        db.rawQuery(
            "SELECT $SHOW_COLUMNS FROM podcast_shows WHERE id=?",
            arrayOf(id),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.show() else null
        }

    fun showByFeed(feedUrl: String): PodcastShow? {
        val normalized = podcastNormalizeFeedUrl(feedUrl) ?: feedUrl.trim()
        if (normalized.isEmpty()) return null
        return db.rawQuery(
            "SELECT $SHOW_COLUMNS FROM podcast_shows WHERE feed_url=?",
            arrayOf(normalized),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.show() else null
        }
    }

    fun episodes(showId: String, limit: Int = EPISODE_LIMIT): List<PodcastEpisode> =
        db.rawQuery(
            "SELECT $EPISODE_COLUMNS FROM podcast_episodes WHERE show_id=? ORDER BY published_at DESC, id LIMIT ?",
            arrayOf(showId, limit.coerceIn(0, EPISODE_LIMIT).toString()),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.episode()) }
        }

    fun episode(id: String): PodcastEpisode? =
        db.rawQuery(
            "SELECT $EPISODE_COLUMNS FROM podcast_episodes WHERE id=?",
            arrayOf(id),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.episode() else null
        }

    fun continueListening(limit: Int = 20): List<PodcastEpisode> =
        db.rawQuery(
            "SELECT $EPISODE_COLUMNS_E FROM podcast_episodes e JOIN podcast_shows s ON s.id=e.show_id " +
                "WHERE e.position_ms>0 AND e.played=0 AND s.subscribed=1 " +
                "ORDER BY e.updated_at DESC, e.id LIMIT ?",
            arrayOf(limit.coerceAtLeast(0).toString()),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.episode()) }
        }

    fun recentEpisodes(limit: Int = 50): List<PodcastEpisode> =
        db.rawQuery(
            "SELECT $EPISODE_COLUMNS_E FROM podcast_episodes e JOIN podcast_shows s ON s.id=e.show_id " +
                "WHERE s.subscribed=1 ORDER BY e.published_at DESC, e.id LIMIT ?",
            arrayOf(limit.coerceAtLeast(0).toString()),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.episode()) }
        }

    fun upsertFeed(feed: PodcastFeed, subscribed: Boolean = true): Boolean = db.transaction {
        val show = feed.show
        val now = nowMillis()
        val feedUrl = podcastNormalizeFeedUrl(show.feedUrl) ?: show.feedUrl.trim()
        val existing = show(show.id)
        val willSubscribe = if (existing == null) subscribed else subscribed || existing.subscribed
        if (willSubscribe && !(existing?.subscribed ?: false) && subscribedCount() >= SUBSCRIBED_LIMIT) {
            return@transaction false
        }
        // Only a brand-new show gets a fresh slot at the end of the custom order; refreshes
        // and renames must never move an existing subscription.
        val sortColumn = if (existing == null) ",sort_order" else ""
        val sortValue =
            if (existing == null) ",(SELECT COALESCE(MAX(sort_order), -1) + 1 FROM podcast_shows)"
            else ""
        db.execSQL(
            "INSERT OR IGNORE INTO podcast_shows(id,feed_url,title,author,description,image_url,language,explicit,subscribed,etag,last_modified,last_fetched_at,last_error,created_at,updated_at$sortColumn) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?$sortValue)",
            arrayOf<Any?>(
                show.id,
                feedUrl,
                show.title,
                show.author,
                show.description,
                show.imageUrl,
                show.language,
                show.explicit.asInt(),
                if (subscribed) 1 else 0,
                show.etag,
                show.lastModified,
                show.lastFetchedAt,
                show.lastError,
                now,
                now,
            ),
        )
        db.execSQL(
            "UPDATE podcast_shows SET feed_url=?,title=?,author=?,description=?,image_url=?,language=?,explicit=?,etag=?,last_modified=?,last_fetched_at=?,last_error=?,updated_at=? WHERE id=?",
            arrayOf<Any?>(
                feedUrl,
                show.title,
                show.author,
                show.description,
                show.imageUrl,
                show.language,
                show.explicit.asInt(),
                show.etag,
                show.lastModified,
                show.lastFetchedAt,
                show.lastError,
                now,
                show.id,
            ),
        )
        if (subscribed) {
            db.execSQL(
                "UPDATE podcast_shows SET subscribed=1 WHERE id=?",
                arrayOf<Any?>(show.id),
            )
        }
        val uniqueEpisodes = LinkedHashMap<String, PodcastEpisode>()
        for (episode in feed.episodes) uniqueEpisodes.putIfAbsent(episode.id, episode)
        for (episode in uniqueEpisodes.values) {
            db.execSQL(
                "INSERT OR IGNORE INTO podcast_episodes(id,show_id,guid,title,description,audio_url,mime_type,duration_ms,published_at,image_url,season,episode_number,explicit,played,position_ms,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any?>(
                    episode.id,
                    show.id,
                    episode.guid,
                    episode.title,
                    episode.description,
                    episode.audioUrl,
                    episode.mimeType,
                    episode.durationMs.coerceAtLeast(0),
                    episode.publishedAt.coerceAtLeast(0),
                    episode.imageUrl,
                    episode.season.coerceAtLeast(0),
                    episode.episodeNumber.coerceAtLeast(0),
                    episode.explicit.asInt(),
                    episode.played.asInt(),
                    episode.positionMs.coerceAtLeast(0),
                    now,
                    now,
                ),
            )
            db.execSQL(
                "UPDATE podcast_episodes SET show_id=?,title=?,description=?,audio_url=?,mime_type=?,duration_ms=?,published_at=?,image_url=?,season=?,episode_number=?,explicit=?,updated_at=? WHERE id=?",
                arrayOf<Any?>(
                    show.id,
                    episode.title,
                    episode.description,
                    episode.audioUrl,
                    episode.mimeType,
                    episode.durationMs.coerceAtLeast(0),
                    episode.publishedAt.coerceAtLeast(0),
                    episode.imageUrl,
                    episode.season.coerceAtLeast(0),
                    episode.episodeNumber.coerceAtLeast(0),
                    episode.explicit.asInt(),
                    now,
                    episode.id,
                ),
            )
        }
        db.rawQuery(
            "SELECT 1 FROM podcast_shows WHERE id=?",
            arrayOf(show.id),
        ).use { it.moveToFirst() }
    }

    fun updateFetch(
        showId: String,
        etag: String,
        lastModified: String,
        lastFetchedAt: Long,
        error: String,
    ) {
        db.transaction {
            db.execSQL(
                "UPDATE podcast_shows SET etag=?,last_modified=?,last_fetched_at=?,last_error=?,updated_at=? WHERE id=?",
                arrayOf<Any?>(etag, lastModified, lastFetchedAt, error, nowMillis(), showId),
            )
        }
    }

    fun updateProgress(episodeId: String, positionMs: Long, durationMs: Long) {
        db.transaction {
            val episode = episode(episodeId) ?: return@transaction
            val position = positionMs.coerceAtLeast(0)
            val duration = if (durationMs > 0) durationMs else episode.durationMs
            val played =
                when {
                    duration > 0L && position.toDouble() >= duration.toDouble() * 0.95 -> true
                    else -> episode.played
                }
            db.execSQL(
                "UPDATE podcast_episodes SET position_ms=?,played=?,updated_at=? WHERE id=?",
                arrayOf<Any?>(position, played.asInt(), nowMillis(), episodeId),
            )
        }
    }

    fun setPlayed(episodeId: String, played: Boolean) {
        db.transaction {
            db.execSQL(
                "UPDATE podcast_episodes SET played=?,updated_at=? WHERE id=?",
                arrayOf<Any?>(played.asInt(), nowMillis(), episodeId),
            )
        }
    }

    fun removeShow(showId: String) {
        db.transaction {
            db.delete("podcast_episodes", "show_id=?", arrayOf(showId))
            db.delete("podcast_shows", "id=?", arrayOf(showId))
        }
    }

    /**
     * Applies a custom order to the subscribed shows. Requested IDs that are unknown or not
     * subscribed are ignored, and any current show missing from [ids] keeps its relative
     * position at the end. Returns false for an empty/invalid request or when nothing changed.
     */
    fun reorderShows(ids: List<String>): Boolean = db.transaction {
        val current =
            db.rawQuery(
                "SELECT id FROM podcast_shows WHERE subscribed=1 ORDER BY sort_order, title COLLATE NOCASE, title, id",
                null,
            ).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
        if (ids.isEmpty() || current.isEmpty()) return@transaction false
        val currentSet = current.toHashSet()
        val requested = ids.filter { it in currentSet }.distinct()
        val requestedSet = requested.toHashSet()
        val merged = requested + current.filterNot { it in requestedSet }
        if (merged == current) return@transaction false
        db.compileStatement(
            "UPDATE podcast_shows SET sort_order=? WHERE id=? AND subscribed=1"
        ).use { statement ->
            merged.forEachIndexed { index, id ->
                statement.bindLong(1, index.toLong())
                statement.bindString(2, id)
                statement.executeUpdateDelete()
            }
        }
        true
    }

    fun subscribedCount(): Int =
        db.rawQuery(
            "SELECT COUNT(*) FROM podcast_shows WHERE subscribed=1",
            null,
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }

    private fun SqlCursor.show() = PodcastShow(
        id = getString(0),
        feedUrl = getString(1),
        title = getString(2),
        author = getString(3),
        description = getString(4),
        imageUrl = getString(5),
        language = getString(6),
        explicit = getInt(7) != 0,
        subscribed = getInt(8) != 0,
        etag = getString(9),
        lastModified = getString(10),
        lastFetchedAt = getLong(11),
        lastError = getString(12),
        createdAt = getLong(13),
        updatedAt = getLong(14),
    )

    private fun SqlCursor.episode() = PodcastEpisode(
        id = getString(0),
        showId = getString(1),
        guid = getString(2),
        title = getString(3),
        description = getString(4),
        audioUrl = getString(5),
        mimeType = getString(6),
        durationMs = getLong(7),
        publishedAt = getLong(8),
        imageUrl = getString(9),
        season = getInt(10),
        episodeNumber = getInt(11),
        explicit = getInt(12) != 0,
        played = getInt(13) != 0,
        positionMs = getLong(14),
        createdAt = getLong(15),
        updatedAt = getLong(16),
    )

    private fun Boolean.asInt(): Int = if (this) 1 else 0

    private companion object {
        const val SUBSCRIBED_LIMIT = 200
        const val EPISODE_LIMIT = 500

        const val SHOW_COLUMNS =
            "id,feed_url,title,author,description,image_url,language,explicit,subscribed,etag,last_modified,last_fetched_at,last_error,created_at,updated_at"

        const val EPISODE_COLUMNS =
            "id,show_id,guid,title,description,audio_url,mime_type,duration_ms,published_at,image_url,season,episode_number,explicit,played,position_ms,created_at,updated_at"

        const val EPISODE_COLUMNS_E =
            "e.id,e.show_id,e.guid,e.title,e.description,e.audio_url,e.mime_type,e.duration_ms,e.published_at,e.image_url,e.season,e.episode_number,e.explicit,e.played,e.position_ms,e.created_at,e.updated_at"
    }
}
