package app.spotygram

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

enum class AcquisitionContentType(val wireValue: String) {
    TRACK("track"),
    ALBUM("album"),
    PLAYLIST("playlist"),
    ARTIST("artist"),
}

enum class AcquisitionProvider(val wireValue: String) {
    DEEZER("deezer"),
    SOUNDCLOUD("soundcloud"),
}

data class AcquisitionOption(val number: Int, val title: String)

data class AcquisitionSearch(
    val id: String,
    val query: String,
    val contentType: AcquisitionContentType,
    val provider: AcquisitionProvider,
    val results: List<AcquisitionOption>,
    val expiresAt: Long,
    val cachedMessages: Map<Int, List<Long>> = emptyMap(),
    val fromHistory: Boolean = false,
)

data class AcquisitionOutcome(
    val imported: Int,
    val reused: Int,
    val failed: Int,
    val playlistId: Long? = null,
    val collectionTitle: String = "",
    val note: String = "",
)

enum class AcquisitionJobStatus(val wireValue: String) {
    QUEUED("queued"),
    RUNNING("running"),
    FORWARDING("forwarding"),
    COMPLETED("completed"),
    PARTIAL("partial"),
    FAILED("failed"),
    SKIPPED_DUPLICATE("skipped_duplicate"),
    CANCELLED("cancelled"),
}

data class AcquisitionJobItem(
    val optionNumber: Int,
    val title: String,
    val status: AcquisitionJobStatus = AcquisitionJobStatus.QUEUED,
    val trackIds: List<String> = emptyList(),
    val error: String = "",
)

data class AcquisitionJob(
    val id: String,
    val query: String,
    val contentType: AcquisitionContentType,
    val provider: AcquisitionProvider,
    val destinationChatId: Long,
    val destinationTitle: String,
    val status: AcquisitionJobStatus,
    val createdAt: Long,
    val updatedAt: Long,
    val items: List<AcquisitionJobItem>,
    val error: String = "",
)

data class PendingAcquisitionJob(
    val query: String,
    val contentType: AcquisitionContentType,
    val provider: AcquisitionProvider,
    val selectedTitles: List<String>,
    val destinationChatId: Long,
    val telegramUserId: Long,
    val targetAlbumId: String? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    val awaitingBotCompletion: Boolean = false,
    val botChatId: Long = 0,
    val botMessageCursor: Long = 0,
)

data class AcquisitionState(
    val searching: Boolean = false,
    val acquiring: Boolean = false,
    val progress: String = "",
    val error: String = "",
    val search: AcquisitionSearch? = null,
    val outcome: AcquisitionOutcome? = null,
    val pendingJob: PendingAcquisitionJob? = null,
    val jobs: List<AcquisitionJob> = emptyList(),
    val review: AcquisitionReview? = null,
)

data class AcquisitionReviewTrack(
    val id: String,
    val title: String,
    val artist: String,
    val optionNumber: Int,
    val optionTitle: String,
    val imported: Boolean,
)

data class AcquisitionReview(
    val id: String,
    val tracks: List<AcquisitionReviewTrack>,
    val destinationTitle: String,
    // ACQ-04: titles whose option failed or never completed. They are stored in
    // the review journal so retrying does not require re-typing the query.
    val failedTitles: List<String> = emptyList(),
)

internal data class PendingReview(
    val id: String,
    val session: SearchSession,
    val completed: List<AcquiredItem>,
    val destinationChoice: ChatChoice,
    val destinationTitle: String,
    val jobId: String,
    val pending: PendingAcquisitionJob,
    val botTurnFinished: Boolean,
    val failedTitles: List<String> = emptyList(),
)
internal data class SearchSession(
    val search: AcquisitionSearch,
    val botChatId: Long,
    val resultMessageId: Long,
    val targetAlbumId: String? = null,
)

internal data class AcquiredItem(
    val option: AcquisitionOption,
    val tracks: List<Track>,
    val importedIds: Set<String> = emptySet(),
    val error: String = "",
    val skippedDuplicate: Boolean = false,
    val partial: Boolean = false,
    val botFinished: Boolean = true,
    val botChatId: Long = 0,
    val botMessageCursor: Long = 0,
)

internal data class AudioCollection(
    val messages: List<JSONObject>,
    val completionReason: AcquisitionCompletionReason,
    val botFinished: Boolean,
    val lastObservedMessageId: Long,
) {
    val partial: Boolean
        get() = completionReason == AcquisitionCompletionReason.DEADLINE_PARTIAL
}

internal fun reusableAcquisitionTrack(track: Track): Boolean {
    if (track.chatId <= 0L || track.profileUserId != 0L) return false
    if (track.id != "${track.chatId}:${track.messageId}") return false
    if (track.local && validAudioCopy(track.path, track.size)) return true
    return track.available && track.messageId > 0L
}

/**
 * Reconcilies jobs interrupted by process death. QUEUED jobs were never started and stay
 * resumable; only RUNNING/FORWARDING had in-flight work that must surface as PARTIAL.
 */
internal fun reconcileStaleJobs(
    jobs: List<AcquisitionJob>,
    reviewJobId: String?,
    text: (Int) -> String,
): List<AcquisitionJob> {
    val now = System.currentTimeMillis()
    return jobs.map { job ->
        if (job.status == AcquisitionJobStatus.RUNNING ||
            job.status == AcquisitionJobStatus.FORWARDING
        ) {
            job.copy(
                // A review still owns its job; otherwise the job was interrupted.
                // Both cases stop showing a stale RUNNING/FORWARDING state.
                status = AcquisitionJobStatus.PARTIAL,
                error = if (job.id == reviewJobId) {
                    text(R.string.acq_review_pending)
                } else {
                    text(R.string.acq_partial)
                },
                updatedAt = now,
            )
        } else {
            job
        }
    }
}

/**
 * Native MLib implementation of the Telegram bot workflow used by MCat Player.
 *
 * It deliberately uses the already-authenticated TDLib client. No MCat HTTP API,
 * MCat server session, GramJS client, or second Telegram login is involved.
 */
class MusicAcquisition(private val app: SpotygramApp) {
    val state = MutableStateFlow(AcquisitionState())

    // A single lane is intentional: the bot conversation is stateful and its
    // messages/callbacks must not be interleaved by simultaneous MLib requests.
    private val botLane = Mutex()
    private val acquisitionCancellationRequested = java.util.concurrent.atomic.AtomicBoolean(false)
    private val resumeLane = Mutex()
    private val searches = linkedMapOf<String, SearchSession>()
    private var activeSearchId: String? = null
    private val searchCancellationRequested = AtomicBoolean(false)
    private val pendingJobKey = "mlib_pending_music_acquisition"
    private val jobsKey = "mlib_acquisition_jobs"
    private val reviewKey = "mlib_pending_music_acquisition_review"
    private var pendingReview: PendingReview? = null

    init {
        // ACQ-01: restore the review and its forwarded tracks before the UI opens.
        // Any job left RUNNING/FORWARDING by a previous process is reconciled here;
        // it cannot make progress until a persisted review/pending journal resumes.
        val restoredReview = readPendingReview()
        pendingReview = restoredReview
        val storedJobs = readJobs()
        val reconciledJobs = reconcileStaleJobs(storedJobs, restoredReview?.jobId) { id ->
            // MusicAcquisition is lazy and may be constructed before AppText is
            // initialized in tests; never fail startup just to localize this note.
            runCatching { tr(id) }.getOrDefault("")
        }
        state.value =
            AcquisitionState(
                pendingJob = readPendingJob(),
                jobs = reconciledJobs,
                review = restoredReview?.review(),
            )
        if (reconciledJobs != storedJobs) persistJobs(reconciledJobs)
    }

    suspend fun search(
        rawQuery: String,
        contentType: AcquisitionContentType,
        provider: AcquisitionProvider,
        targetAlbumId: String? = null,
        allowPendingJob: Boolean = false,
    ): AcquisitionSearch? = botLane.withLock {
        checkTelegramReady()
        waitForTelegramOnline()
        check(state.value.review == null) { tr(R.string.acq_review_pending) }
        check(activeSearchId == null) {
            tr(R.string.acq_previous_pending)
        }
        check(state.value.pendingJob == null || allowPendingJob) {
            tr(R.string.acq_interrupted)
        }
        val query = sanitizeSearchQuery(rawQuery)
        require(query.length >= 2) { tr(R.string.acq_query_short) }

        searchCancellationRequested.set(false)
        state.value = state.value.copy(searching = true, acquiring = false, progress = "", error = "", search = null, outcome = null)
        try {
            checkSearchNotCancelled()
            val bot = resolveBot()
            checkSearchNotCancelled()
            searchHistory(bot.getLong("id"), query, contentType, provider)?.let { historical ->
                state.value =
                    state.value.copy(
                        searching = false,
                        progress = "",
                        search = historical,
                        error = "",
                    )
                return@withLock historical
            }
            val sent = sendText(bot.getLong("id"), query)
            checkSearchNotCancelled()
            state.value = state.value.copy(progress = tr(R.string.acq_awaiting_bot))

            val botChatId = bot.getLong("id")
            // Match the MCat Player protocol: the bot first acknowledges the
            // query with "Searching for", then the same inline message is used
            // to select content type and provider. Do not invent a separate
            // Track -> Playlist -> resend-query sequence.
            var resultMessage = waitForBotMessage(botChatId, sent.getLong("id"), 8_000) {
                messageText(it).contains("Searching for")
            } ?: error(tr(R.string.acq_bot_timeout))

            val typeMarker = "in '${contentType.wireValue}'"
            checkSearchNotCancelled()
            if (!messageText(resultMessage).contains(typeMarker)) {
                state.value = state.value.copy(progress = tr(R.string.acq_select_kind))
                if (clickButton(resultMessage, contentType.wireValue)) {
                    resultMessage = waitForBotUpdate(
                        botChatId, resultMessage.getLong("id"), 4_800,
                    ) { messageText(it).contains(typeMarker) } ?: resultMessage
                }
            }

            val providerMarker = "from '${provider.wireValue}'"
            checkSearchNotCancelled()
            if (!messageText(resultMessage).contains(providerMarker)) {
                state.value = state.value.copy(progress = tr(R.string.acq_select_provider))
                if (clickButton(resultMessage, provider.wireValue)) {
                    resultMessage = waitForBotUpdate(
                        botChatId, resultMessage.getLong("id"), 4_800,
                    ) { messageText(it).contains(providerMarker) } ?: resultMessage
                }
            }

            checkSearchNotCancelled()
            var effectiveProvider = provider
            var options = parseResults(messageText(resultMessage))
            // The dedicated MCat album-download flow falls back to SoundCloud;
            // ordinary album searches do not.
            if (options.isEmpty() && targetAlbumId != null &&
                contentType == AcquisitionContentType.ALBUM &&
                provider == AcquisitionProvider.DEEZER
            ) {
                state.value = state.value.copy(progress = tr(R.string.acq_deezer_fallback))
                if (clickButton(resultMessage, AcquisitionProvider.SOUNDCLOUD.wireValue)) {
                    resultMessage = waitForBotUpdate(
                        botChatId, resultMessage.getLong("id"), 3_600,
                    ) { messageText(it).contains("from 'soundcloud'") } ?: resultMessage
                    if (messageText(resultMessage).contains("from 'soundcloud'")) {
                        effectiveProvider = AcquisitionProvider.SOUNDCLOUD
                        options = parseResults(messageText(resultMessage))
                    }
                }
            }
            checkSearchNotCancelled()
            val search = AcquisitionSearch(
                id = UUID.randomUUID().toString(),
                query = query,
                contentType = contentType,
                provider = effectiveProvider,
                results = options,
                expiresAt = System.currentTimeMillis() + 20 * 60 * 1000L,
            )
            searches[search.id] = SearchSession(
                search, bot.getLong("id"), resultMessage.getLong("id"), targetAlbumId,
            )
            if (options.isNotEmpty()) activeSearchId = search.id
            while (searches.size > 12) {
                val oldest = searches.keys.first()
                searches.remove(oldest)
                if (activeSearchId == oldest) activeSearchId = null
            }
            state.value = state.value.copy(
                searching = false,
                progress = "",
                search = search,
                error = if (options.isEmpty()) tr(R.string.acq_no_results) else "",
            )
            search
        } catch (error: SearchCancelledException) {
            state.value =
                state.value.copy(
                    searching = false,
                    progress = "",
                    error = "",
                    search = null,
                )
            return@withLock null
        } catch (error: CancellationException) {
            // Coroutine cancellation must not leave the sheet stuck as "searching".
            state.value = state.value.copy(searching = false, progress = "")
            throw error
        } catch (error: Throwable) {
            state.value = state.value.copy(
                searching = false,
                progress = "",
                error = friendly(error),
            )
            throw error
        } finally {
            searchCancellationRequested.set(false)
        }
    }

    fun cancelSearch() {
        if (state.value.searching) searchCancellationRequested.set(true)
    }

    fun cancelAcquisition() {
        if (state.value.acquiring) acquisitionCancellationRequested.set(true)
    }

    fun clearSearchResults() {
        if (state.value.searching || state.value.acquiring || state.value.pendingJob != null) return
        activeSearchId = null
        state.value = state.value.copy(search = null, progress = "", error = "", outcome = null)
    }

    private class SearchCancelledException : RuntimeException()

    private class AcquisitionCancelledException : RuntimeException()

    private fun checkAcquisitionNotCancelled() {
        if (acquisitionCancellationRequested.get()) throw AcquisitionCancelledException()
    }

    private fun checkSearchNotCancelled() {
        if (searchCancellationRequested.get()) throw SearchCancelledException()
    }

    suspend fun acquire(
        searchId: String,
        selectedNumbers: List<Int>,
        destinationChatId: Long,
    ): AcquisitionOutcome = botLane.withLock {
        checkTelegramReady()
        waitForTelegramOnline()
        check(state.value.review == null) { tr(R.string.acq_review_pending) }
        check(activeSearchId == null || activeSearchId == searchId) {
            tr(R.string.acq_bot_busy)
        }
        require(destinationChatId != 0L) { tr(R.string.acq_destination_invalid) }
        val session = searches[searchId] ?: error(tr(R.string.acq_search_expired))
        require(System.currentTimeMillis() < session.search.expiresAt) {
            searches.remove(searchId)
            tr(R.string.acq_search_expired)
        }
        val selected = selectedNumbers.distinct().map { number ->
            session.search.results.firstOrNull { it.number == number }
                ?: error(tr(R.string.acq_option_missing, number))
        }
        require(selected.isNotEmpty()) { tr(R.string.acq_select_one) }
        require(session.targetAlbumId == null || selected.size == 1) {
            tr(R.string.acq_one_edition)
        }
        val telegramUserId = request(json("getMe")).getLong("id")
        val currentPending = state.value.pendingJob
        require(currentPending == null ||
            (currentPending.query == session.search.query &&
                currentPending.contentType == session.search.contentType &&
                currentPending.provider == session.search.provider &&
                currentPending.selectedTitles.size == selected.size &&
                currentPending.selectedTitles.zip(selected).all { (saved, current) ->
                    MusicAcquisitionRules.cleanCollectionTitle(saved).equals(
                        MusicAcquisitionRules.cleanCollectionTitle(current.title),
                        ignoreCase = true,
                    )
                } &&
                currentPending.destinationChatId == destinationChatId &&
                currentPending.telegramUserId == telegramUserId &&
                currentPending.targetAlbumId == session.targetAlbumId)
        ) {
            tr(R.string.acq_other_interrupted)
        }
        val pending = PendingAcquisitionJob(
            query = session.search.query,
            contentType = session.search.contentType,
            provider = session.search.provider,
            selectedTitles = selected.map { it.title },
            destinationChatId = destinationChatId,
            telegramUserId = telegramUserId,
            targetAlbumId = session.targetAlbumId,
        )
        persistPendingJob(pending)

        acquisitionCancellationRequested.set(false)
        var cancelledJobId = ""
        state.value = state.value.copy(acquiring = true, searching = false, progress = "", error = "", outcome = null)
        try {
            val destination = request(json("getChat", "chat_id" to destinationChatId))
            val destinationTitle = destination.optString("title").ifBlank { "Telegram" }
            require(!destinationTitle.startsWith("mlib-", ignoreCase = true)) {
                tr(R.string.acquisition_destination_sync_channel)
            }
            val jobId = UUID.randomUUID().toString()
            cancelledJobId = jobId
            val now = System.currentTimeMillis()
            val job = AcquisitionJob(
                id = jobId,
                query = session.search.query,
                contentType = session.search.contentType,
                provider = session.search.provider,
                destinationChatId = destinationChatId,
                destinationTitle = destinationTitle,
                status = AcquisitionJobStatus.RUNNING,
                createdAt = now,
                updatedAt = now,
                items = selected.map { AcquisitionJobItem(it.number, it.title) },
            )
            state.value = state.value.copy(jobs = (listOf(job) + state.value.jobs).take(30))
            persistJobs(state.value.jobs)
            val destinationChoice = app.telegram.rememberChat(destination)
            // Index what dedup will compare before forwarding. The destination is always
            // refreshed; cross-source dedup also catches up complete chat sources. This
            // runs once for the whole job, not per track.
            val dedupDestinationOnly =
                app.prefs.getBoolean(
                    "dedup_destination_only",
                    MusicAcquisitionRules.DEFAULT_DEDUP_DESTINATION_ONLY,
                )
            app.refreshForDedup(destinationChoice, dedupDestinationOnly)

            val completed = mutableListOf<AcquiredItem>()
            val batchTracks = mutableListOf<Track>()
            val retryTitles = mutableListOf<String>()
            var botTurnFinished = true
            var resumeBotChatId = 0L
            var resumeBotCursor = 0L
            for ((index, option) in selected.withIndex()) {
                state.value = state.value.copy(
                    progress = tr(R.string.acq_option_progress, index + 1, selected.size, option.title),
                )
                updateJobItem(jobId, index) { it.copy(status = AcquisitionJobStatus.FORWARDING) }
                val item = try {
                    acquireOption(
                        session,
                        option,
                        destinationChatId,
                        destinationTitle,
                        batchTracks,
                        dedupDestinationOnly,
                    )
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    val cursor = state.value.pendingJob?.botMessageCursor
                        ?.takeIf { it > 0L }
                        ?: runCatching { latestMessageId(session.botChatId) }.getOrDefault(0L)
                    AcquiredItem(
                        option, emptyList(), error = friendly(error), botFinished = false,
                        botChatId = session.botChatId, botMessageCursor = cursor,
                    )
                }
                if (item.tracks.isNotEmpty()) {
                    fun enrichedCopy(existing: Track): Track {
                        if (
                            existing.originChatId != 0L ||
                                existing.originMessageId != 0L
                        )
                            return existing
                        return item.tracks.firstOrNull { candidate ->
                            candidate.id == existing.id &&
                                (candidate.originChatId != 0L ||
                                    candidate.originMessageId != 0L)
                        } ?: existing
                    }
                    for (i in batchTracks.indices) {
                        batchTracks[i] = enrichedCopy(batchTracks[i])
                    }
                    for (i in completed.indices) {
                        val previous = completed[i]
                        val updated = previous.tracks.map(::enrichedCopy)
                        if (updated != previous.tracks) {
                            completed[i] = previous.copy(tracks = updated)
                        }
                    }
                }
                completed += item
                batchTracks += item.tracks
                updateJobItem(jobId, index) {
                    it.copy(
                        status = when {
                            item.partial || !item.botFinished -> AcquisitionJobStatus.PARTIAL
                            item.skippedDuplicate -> AcquisitionJobStatus.SKIPPED_DUPLICATE
                            item.error.isNotBlank() -> AcquisitionJobStatus.FAILED
                            else -> AcquisitionJobStatus.COMPLETED
                        },
                        trackIds = item.tracks.map { track -> track.id },
                        error = item.error,
                    )
                }
                if (item.error.isNotBlank()) retryTitles += option.title
                if (!item.botFinished) {
                    botTurnFinished = false
                    resumeBotChatId = item.botChatId.takeIf { it != 0L } ?: session.botChatId
                    resumeBotCursor = item.botMessageCursor
                    retryTitles.clear()
                    retryTitles += selected.drop(index).map { it.title }
                    break
                }
            }

            val reviewTracks =
                completed.flatMap { item ->
                    item.tracks.map { track ->
                        AcquisitionReviewTrack(
                            id = track.id,
                            title = track.title,
                            artist = track.artist,
                            optionNumber = item.option.number,
                            optionTitle = item.option.title,
                            imported = track.id in item.importedIds,
                        )
                    }
                }
            if (reviewTracks.isNotEmpty()) {
                // ACQ-04: keep every title that did not finish successfully with
                // the review so the UI can retry it after the selected tracks are
                // committed. retryTitles already covers errors and not-attempted
                // options (e.g. after an unfinished bot turn).
                val failedTitles = retryTitles.distinct()
                val journal = PendingReview(
                    id = UUID.randomUUID().toString(),
                    session = session,
                    completed = completed.toList(),
                    destinationChoice = destinationChoice,
                    destinationTitle = destinationTitle,
                    jobId = jobId,
                    pending = pending,
                    botTurnFinished = botTurnFinished,
                    failedTitles = failedTitles,
                )
                // ACQ-01: write the review and drop the pending journal in one
                // atomic preference commit. A crash from here on restores the
                // review (and its forwarded messages) instead of orphaning audio.
                persistReview(journal)
                activeSearchId = null
                state.value =
                    state.value.copy(
                        acquiring = false,
                        progress = "",
                        review = journal.review(),
                        outcome = null,
                        error = completed.filter { it.error.isNotEmpty() }
                            .joinToString("\n") { "${it.option.title}: ${it.error}" },
                    )
                return@withLock AcquisitionOutcome(
                    imported = 0,
                    reused = 0,
                    failed = completed.count { it.error.isNotEmpty() },
                    note = tr(R.string.acq_review_note, reviewTracks.size),
                )
            }

            // Persist every newly received track in one transaction. Enabling the
            // destination source performs the single library reload.
            val newlyImportedTracks = completed.flatMap { item ->
                item.tracks.filter { it.id in item.importedIds }
            }.distinctBy { it.id }
            if (newlyImportedTracks.isNotEmpty()) app.library.upsert(newlyImportedTracks)

            // MCat adds the destination to the active sources and refreshes
            // its messages after processing the job, not before selecting bot results.
            app.library.source(destinationChoice, true)

            val allTrackIds = completed.flatMap { it.tracks }.map { it.id }.distinct()
            val importedIds = completed.flatMap { it.importedIds }.toSet()
            val importedCount = importedIds.size
            val reusedCount = (allTrackIds.size - importedIds.size).coerceAtLeast(0)
            val failedCount = completed.count { it.error.isNotEmpty() }
            var playlistId: Long? = null
            val acquiredAlbums = mutableListOf<String>()
            if (session.search.contentType == AcquisitionContentType.ALBUM) {
                for (item in completed.filter { it.tracks.isNotEmpty() && !it.skippedDuplicate }) {
                    val first = item.tracks.first()
                    val targetAlbum = session.targetAlbumId?.let { id ->
                        app.library.state.value.albums.firstOrNull { it.id == id }
                    }
                    val parsedName = MusicAcquisitionRules.parseArtistAndTitle(item.option.title)
                    val title = targetAlbum?.title
                        ?: parsedName.title.ifBlank { MusicAcquisitionRules.cleanCollectionTitle(item.option.title) }
                    val artist = targetAlbum?.artist?.takeIf { it.isNotBlank() }
                        ?: parsedName.artist.ifBlank { first.artist }
                    // MCat first checks the explicitly selected album, then its
                    // own areAlbumsDuplicate() rules before creating a new one.
                    val existingAlbum = targetAlbum ?: app.library.state.value.albums.firstOrNull {
                        MusicAcquisitionRules.areAlbumsDuplicate(it.title, it.artist, title, artist)
                    }
                    val existingCover = existingAlbum?.coverUrl.orEmpty()
                    val trackCover = first.art
                    val cover = when {
                        existingCover.isNotBlank() && !MusicAcquisitionRules.isMCatJobGenericAlbumCover(existingCover) -> existingCover
                        trackCover.isNotBlank() && !MusicAcquisitionRules.isMCatJobGenericAlbumCover(trackCover) -> trackCover
                        else -> ""
                    }
                    val albumId = app.library.createOrUpdateAlbum(
                        title = existingAlbum?.title ?: title,
                        artist = existingAlbum?.artist?.takeIf(String::isNotBlank) ?: artist,
                        tracks = item.tracks.map { it.id },
                        year = existingAlbum?.year ?: java.time.Year.now().value.toString(),
                        coverUrl = cover,
                        genre = existingAlbum?.genre.orEmpty(),
                        targetAlbumId = existingAlbum?.id,
                    )
                    acquiredAlbums += albumId
                }
            }
            if (session.search.contentType == AcquisitionContentType.PLAYLIST) {
                // A playlist is a collection in its own right: reuse existing tracks,
                // but never suppress the playlist merely because every track
                // was already present in the library.
                for (item in completed.filter { it.tracks.isNotEmpty() }) {
                    val ids = item.tracks.map { it.id }.distinct()
                    val playlistName = MusicAcquisitionRules.cleanCollectionTitle(item.option.title)
                    val existing = app.library.state.value.playlists.firstOrNull {
                        it.name.equals(playlistName, ignoreCase = true)
                    }
                    val description = tr(R.string.acq_playlist_description, session.search.provider.wireValue.uppercase(), destinationTitle)
                    val firstTrackCover = item.tracks.firstOrNull()?.art.orEmpty()
                    val cover = firstTrackCover.takeIf {
                        it.isNotBlank() && !MusicAcquisitionRules.isMCatJobGenericAlbumCover(it)
                    }.orEmpty()
                    playlistId =
                        if (existing != null) {
                            app.library.addToPlaylist(existing.id, ids)
                            if (existing.description.isBlank() || existing.coverUrl.isBlank()) {
                                app.library.updatePlaylistMetadata(
                                    existing.id,
                                    existing.description.ifBlank { description },
                                    existing.coverUrl.ifBlank { cover },
                                )
                            }
                            existing.id
                        } else {
                            app.library.createPlaylist(
                                name = playlistName,
                                tracks = ids,
                                description = description,
                                coverUrl = cover,
                            )
                        }
                }
            }

            val finalItems = state.value.jobs.firstOrNull { it.id == jobId }?.items.orEmpty()
            val jobSucceeded = finalItems.any {
                it.status == AcquisitionJobStatus.COMPLETED ||
                    it.status == AcquisitionJobStatus.PARTIAL ||
                    it.status == AcquisitionJobStatus.SKIPPED_DUPLICATE
            }
            val jobPartial = finalItems.any { it.status == AcquisitionJobStatus.PARTIAL } ||
                (jobSucceeded && finalItems.any { it.status == AcquisitionJobStatus.FAILED })
            updateJob(jobId) {
                it.copy(
                    status = when {
                        !jobSucceeded -> AcquisitionJobStatus.FAILED
                        jobPartial -> AcquisitionJobStatus.PARTIAL
                        else -> AcquisitionJobStatus.COMPLETED
                    },
                    error = when {
                        !jobSucceeded -> tr(R.string.acq_none_acquired)
                        jobPartial -> tr(R.string.acq_partial)
                        else -> ""
                    },
                )
            }

            // MCat refreshes the destination after setting the final job state.
            try {
                app.refresh()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
            }

            val outcome = AcquisitionOutcome(
                imported = importedCount,
                reused = reusedCount,
                failed = failedCount,
                playlistId = playlistId,
                collectionTitle = completed.filter { it.tracks.isNotEmpty() }
                    .joinToString(", ") { it.option.title },
                note = when (session.search.contentType) {
                    AcquisitionContentType.ALBUM ->
                        if (acquiredAlbums.isEmpty()) tr(R.string.acq_album_not_created)
                        else tr(R.string.acq_tracks_added, acquiredAlbums.size)
                    AcquisitionContentType.ARTIST ->
                        tr(R.string.acq_search_help)
                    AcquisitionContentType.PLAYLIST ->
                        ""
                    else -> ""
                },
            )
            val incompleteTitles = completed
                .filter { it.error.isNotEmpty() }
                .map { it.option.title }
            val remainingTitles = if (!botTurnFinished) retryTitles else incompleteTitles
            val remainingJob = pending.copy(
                selectedTitles = remainingTitles,
                awaitingBotCompletion = !botTurnFinished,
                botChatId = if (!botTurnFinished) resumeBotChatId else 0L,
                botMessageCursor = if (!botTurnFinished) resumeBotCursor else 0L,
            ).takeIf { remainingTitles.isNotEmpty() }
            if (remainingJob == null) clearPendingJob() else persistPendingJob(remainingJob)
            if (botTurnFinished) activeSearchId = null
            state.value = state.value.copy(
                acquiring = false,
                progress = "",
                outcome = outcome,
                pendingJob = remainingJob,
                error = completed.filter { it.error.isNotEmpty() }
                    .joinToString("\n") { "${it.option.title}: ${it.error}" },
            )
            outcome
        } catch (error: AcquisitionCancelledException) {
            if (cancelledJobId.isNotBlank()) {
                updateJob(cancelledJobId) { job ->
                    job.copy(
                        status = AcquisitionJobStatus.CANCELLED,
                        items = job.items.map { item ->
                            if (item.status == AcquisitionJobStatus.QUEUED ||
                                item.status == AcquisitionJobStatus.RUNNING ||
                                item.status == AcquisitionJobStatus.FORWARDING
                            ) {
                                item.copy(status = AcquisitionJobStatus.CANCELLED)
                            } else {
                                item
                            }
                        },
                    )
                }
            }
            // Ask the bot to stop its own download; cancelling locally alone
            // would let it keep fetching tracks in the bot chat.
            runCatching { sendText(session.botChatId, "/cancel") }
            clearPendingJob()
            activeSearchId = null
            state.value =
                state.value.copy(
                    acquiring = false,
                    progress = "",
                    error = "",
                    outcome = AcquisitionOutcome(imported = 0, reused = 0, failed = 0, note = tr(R.string.acq_cancelled)),
                )
            app.notices.emit(tr(R.string.acq_cancelled))
            AcquisitionOutcome(imported = 0, reused = 0, failed = 0, note = tr(R.string.acq_cancelled))
        } catch (error: CancellationException) {
            // Keep the pending journal so the acquisition can be resumed, but never
            // leave the UI or the state flow stuck in "acquiring".
            state.value = state.value.copy(acquiring = false, progress = "")
            throw error
        } catch (error: Throwable) {
            state.value = state.value.copy(acquiring = false, progress = "", error = friendly(error))
            throw error
        } finally {
            acquisitionCancellationRequested.set(false)
        }
    }

    suspend fun commitReview(selectedIds: Set<String>): AcquisitionOutcome = botLane.withLock {
        commitReviewLocked(selectedIds, retryFailed = false)
    }

    /**
     * ACQ-04: commit the selected tracks and queue the titles that failed with this
     * review. The pending journal is not cleared before the commit succeeds, so a
     * crash cannot lose the forwarded audio or the failed set.
     */
    suspend fun retryFailedReview(selectedIds: Set<String>): AcquisitionOutcome = botLane.withLock {
        commitReviewLocked(selectedIds, retryFailed = true)
    }

    private suspend fun commitReviewLocked(
        selectedIds: Set<String>,
        retryFailed: Boolean,
    ): AcquisitionOutcome {
        val review = pendingReview ?: error(tr(R.string.acq_review_pending))
        val selectedCompleted =
            review.completed
                .map { item ->
                    item.copy(
                        tracks = item.tracks.filter { it.id in selectedIds },
                        importedIds = item.importedIds.filter { it in selectedIds }.toSet(),
                    )
                }
                .filter { it.tracks.isNotEmpty() }
        if (selectedCompleted.isEmpty()) {
            return cancelReviewLocked()
        }
        state.value = state.value.copy(acquiring = true, progress = "", error = "")
        try {
            // ACQ-03: only unchecked forwarded tracks whose deletion Telegram
            // confirms are removed from the library index. Failed deletions stay
            // visible and are reported instead of being silently treated as gone.
            val rejected =
                review.completed.flatMap { item ->
                    item.tracks.filter { it.id in item.importedIds && it.id !in selectedIds }
                }
            val confirmedRejected = linkedMapOf<Long, MutableList<Long>>()
            val deletionFailures = mutableListOf<String>()
            rejected.groupBy { it.chatId }.forEach { (chatId, tracks) ->
                val result = deleteMessagesConfirmed(chatId, tracks.map { it.messageId })
                if (result.confirmed.isNotEmpty()) {
                    confirmedRejected.getOrPut(chatId) { mutableListOf() }.addAll(result.confirmed)
                }
                deletionFailures += result.failures
            }
            confirmedRejected.forEach { (chatId, messageIds) ->
                if (messageIds.isNotEmpty()) app.library.unavailable(chatId, messageIds)
            }
            val deletionFailureText = deletionFailures.distinct().joinToString(" ").take(240)

            val newlyImported =
                selectedCompleted.flatMap { item ->
                    item.tracks.filter { it.id in item.importedIds }
                }.distinctBy { it.id }
            if (newlyImported.isNotEmpty()) app.library.upsert(newlyImported)
            app.library.source(review.destinationChoice, true)

            val allTrackIds = selectedCompleted.flatMap { it.tracks }.map { it.id }.distinct()
            val importedIds = selectedCompleted.flatMap { it.importedIds }.toSet()
            var playlistId: Long? = null
            val acquiredAlbums = mutableListOf<String>()
            if (review.session.search.contentType == AcquisitionContentType.ALBUM) {
                for (item in selectedCompleted.filter { !it.skippedDuplicate }) {
                    val first = item.tracks.firstOrNull() ?: continue
                    val targetAlbum = review.session.targetAlbumId?.let { id ->
                        app.library.state.value.albums.firstOrNull { it.id == id }
                    }
                    val parsed = MusicAcquisitionRules.parseArtistAndTitle(item.option.title)
                    val title =
                        targetAlbum?.title
                            ?: parsed.title.ifBlank {
                                MusicAcquisitionRules.cleanCollectionTitle(item.option.title)
                            }
                    val artist =
                        targetAlbum?.artist?.takeIf { it.isNotBlank() }
                            ?: parsed.artist.ifBlank { first.artist }
                    val existing =
                        targetAlbum ?: app.library.state.value.albums.firstOrNull {
                            MusicAcquisitionRules.areAlbumsDuplicate(
                                it.title, it.artist, title, artist,
                            )
                        }
                    val cover =
                        existing?.coverUrl?.takeIf { it.isNotBlank() }
                            ?: first.art.takeIf { it.isNotBlank() }.orEmpty()
                    acquiredAlbums +=
                        app.library.createOrUpdateAlbum(
                            title = existing?.title ?: title,
                            artist = existing?.artist?.takeIf(String::isNotBlank) ?: artist,
                            tracks = item.tracks.map { it.id },
                            year = existing?.year ?: java.time.Year.now().value.toString(),
                            coverUrl = cover,
                            genre = existing?.genre.orEmpty(),
                            targetAlbumId = existing?.id,
                        )
                }
            }
            if (review.session.search.contentType == AcquisitionContentType.PLAYLIST) {
                for (item in selectedCompleted) {
                    val ids = item.tracks.map { it.id }.distinct()
                    val name = MusicAcquisitionRules.cleanCollectionTitle(item.option.title)
                    val existing = app.library.state.value.playlists.firstOrNull {
                        it.name.equals(name, ignoreCase = true)
                    }
                    val description =
                        tr(
                            R.string.acq_playlist_description,
                            review.session.search.provider.wireValue.uppercase(),
                            review.destinationTitle,
                        )
                    val cover =
                        item.tracks.firstOrNull()?.art?.takeIf { it.isNotBlank() }.orEmpty()
                    playlistId =
                        if (existing != null) {
                            app.library.addToPlaylist(existing.id, ids)
                            existing.id
                        } else {
                            app.library.createPlaylist(
                                name = name,
                                tracks = ids,
                                description = description,
                                coverUrl = cover,
                            )
                        }
                }
            }

            val failed = selectedCompleted.count { it.error.isNotEmpty() }
            val partial = selectedCompleted.any { it.partial || it.error.isNotEmpty() }
            val jobPartial = partial || deletionFailureText.isNotBlank()
            updateJob(review.jobId) {
                it.copy(
                    status =
                        if (jobPartial) AcquisitionJobStatus.PARTIAL
                        else AcquisitionJobStatus.COMPLETED,
                    error =
                        listOf(
                            if (partial) tr(R.string.acq_partial) else "",
                            deletionFailureText,
                        ).filter { value -> value.isNotBlank() }.joinToString(" "),
                    items =
                        it.items.map { item ->
                            if (item.status == AcquisitionJobStatus.FAILED) item
                            else item.copy(status = AcquisitionJobStatus.COMPLETED)
                        },
                )
            }
            try {
                app.refresh()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
            }
            val baseNote =
                when (review.session.search.contentType) {
                    AcquisitionContentType.ALBUM ->
                        if (acquiredAlbums.isEmpty()) tr(R.string.acq_album_not_created)
                        else tr(R.string.acq_tracks_added, acquiredAlbums.size)
                    AcquisitionContentType.ARTIST -> tr(R.string.acq_search_help)
                    else -> ""
                }
            val outcome =
                AcquisitionOutcome(
                    imported = importedIds.size,
                    reused = (allTrackIds.size - importedIds.size).coerceAtLeast(0),
                    failed = failed,
                    playlistId = playlistId,
                    collectionTitle =
                        selectedCompleted.joinToString(", ") { it.option.title },
                    note =
                        listOf(baseNote, deletionFailureText)
                            .filter { value -> value.isNotBlank() }
                            .joinToString(" "),
                )
            // ACQ-01/ACQ-04: settle the review and its optional retry job in one commit.
            val retry =
                if (retryFailed && review.failedTitles.isNotEmpty()) {
                    review.pending.copy(
                        selectedTitles = review.failedTitles.distinct(),
                        awaitingBotCompletion = false,
                        botChatId = 0L,
                        botMessageCursor = 0L,
                    )
                } else {
                    null
                }
            finishReviewJournal(retry)
            activeSearchId = null
            var finalOutcome = outcome
            if (retry != null) {
                finalOutcome =
                    outcome.copy(
                        note =
                            listOf(outcome.note, tr(R.string.acquisition_retry_job))
                                .filter { value -> value.isNotBlank() }
                                .joinToString(" "),
                    )
            }
            state.value =
                state.value.copy(
                    acquiring = false,
                    progress = "",
                    review = null,
                    outcome = finalOutcome,
                    pendingJob = state.value.pendingJob,
                    error = deletionFailureText,
                )
            return finalOutcome
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            state.value =
                state.value.copy(acquiring = false, progress = "", error = friendly(error))
            throw error
        }
    }

    suspend fun cancelReview(): AcquisitionOutcome = botLane.withLock {
        cancelReviewLocked()
    }

    private suspend fun cancelReviewLocked(): AcquisitionOutcome {
        val review = pendingReview ?: error(tr(R.string.acq_no_pending))
        state.value = state.value.copy(acquiring = true, progress = "", error = "")
        try {
            val forwarded =
                review.completed.flatMap { item ->
                    item.tracks.filter { it.id in item.importedIds }
                }.distinctBy { it.chatId to it.messageId }
            // ACQ-03: rejection is a destructive operation. Keep the review (and
            // the forwarded audio) if Telegram does not confirm every deletion.
            val confirmed = linkedMapOf<Long, MutableList<Long>>()
            val failures = mutableListOf<String>()
            forwarded.groupBy { it.chatId }.forEach { (chatId, tracks) ->
                val result = deleteMessagesConfirmed(chatId, tracks.map { it.messageId })
                if (result.confirmed.isNotEmpty()) {
                    confirmed.getOrPut(chatId) { mutableListOf() }.addAll(result.confirmed)
                }
                failures += result.failures
            }
            if (failures.isNotEmpty()) {
                val failureText = failures.distinct().joinToString("\n").take(240)
                updateJob(review.jobId) {
                    it.copy(status = AcquisitionJobStatus.PARTIAL, error = tr(R.string.acq_partial))
                }
                state.value =
                    state.value.copy(acquiring = false, progress = "", error = failureText)
                return AcquisitionOutcome(
                    imported = 0,
                    reused = 0,
                    failed = forwarded.size,
                    note = tr(R.string.acq_partial),
                )
            }
            confirmed.forEach { (chatId, messageIds) ->
                if (messageIds.isNotEmpty()) app.library.unavailable(chatId, messageIds)
            }
            updateJob(review.jobId) {
                it.copy(status = AcquisitionJobStatus.FAILED, error = tr(R.string.acq_review_rejected))
            }
            clearReviewJournal()
            activeSearchId = null
            val outcome =
                AcquisitionOutcome(
                    imported = 0,
                    reused = 0,
                    failed = 0,
                    note = tr(R.string.acq_review_rejected),
                )
            state.value =
                state.value.copy(
                    acquiring = false,
                    progress = "",
                    review = null,
                    pendingJob = null,
                    outcome = outcome,
                    error = "",
                )
            return outcome
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            state.value =
                state.value.copy(acquiring = false, progress = "", error = friendly(error))
            throw error
        }
    }

    private suspend fun deleteMessagesConfirmed(chatId: Long, messageIds: List<Long>): ChatDeletion {
        val confirmed = mutableListOf<Long>()
        val failures = mutableListOf<String>()
        messageIds.distinct().chunked(100).forEach { chunk ->
            try {
                val response =
                    request(
                        json(
                            "deleteMessages",
                            "chat_id" to chatId,
                            "message_ids" to JSONArray(chunk),
                            "revoke" to true,
                        )
                    )
                if (AcquisitionJournal.deletionConfirmed(response)) {
                    confirmed += chunk
                } else {
                    failures += response.optString("message").ifBlank { tr(R.string.acq_partial) }
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                failures += friendly(error)
            }
        }
        return ChatDeletion(chatId, confirmed, failures)
    }

    private data class ChatDeletion(
        val chatId: Long,
        val confirmed: List<Long>,
        val failures: List<String>,
    )
    /**
     * Rebuilds the bot search after process death and retries the selected results.
     * The destination is refreshed first, so audio forwarded just before a crash
     * is indexed and reused instead of being forwarded a second time.
     */
    suspend fun resumePending(): AcquisitionOutcome = resumeLane.withLock {
        var pending = state.value.pendingJob ?: readPendingJob()
            ?: error(tr(R.string.acq_no_pending))
        state.value = state.value.copy(error = "", progress = tr(R.string.acq_recovering))
        // Block all other entry points while the persisted bot turn is being reconciled.
        activeSearchId = "pending-resume"
        try {
            // MCat releases the acquisition turn on count, single-track, quiet
            // period, textual completion, or deadline. Older MLib builds stored
            // an explicit-finish wait; discard that obsolete gate on recovery.
            activeSearchId = null
            if (pending.awaitingBotCompletion || pending.botChatId != 0L || pending.botMessageCursor != 0L) {
                pending = pending.copy(
                    awaitingBotCompletion = false,
                    botChatId = 0L,
                    botMessageCursor = 0L,
                )
                persistPendingJob(pending)
            }
            val currentUserId = request(json("getMe")).getLong("id")
            check(currentUserId == pending.telegramUserId) {
                tr(R.string.acq_other_account)
            }
            val destination = request(json("getChat", "chat_id" to pending.destinationChatId))
            app.library.source(app.telegram.rememberChat(destination), true)

            val refreshedSearch =
                search(
                    pending.query,
                    pending.contentType,
                    pending.provider,
                    pending.targetAlbumId,
                    allowPendingJob = true,
                ) ?: return@withLock AcquisitionOutcome(
                    imported = 0,
                    reused = 0,
                    failed = 0,
                    note = tr(R.string.acq_cancelled),
                )
            val selectedNumbers = pending.selectedTitles.map { title ->
                val matches = refreshedSearch.results.filter {
                    MusicAcquisitionRules.cleanCollectionTitle(it.title).equals(
                        MusicAcquisitionRules.cleanCollectionTitle(title),
                        ignoreCase = true,
                    )
                }
                check(matches.size == 1) {
                    tr(R.string.acq_result_ambiguous, title)
                }
                matches.single().number
            }
            return acquire(refreshedSearch.id, selectedNumbers, pending.destinationChatId)
        } catch (error: CancellationException) {
            state.value = state.value.copy(
                acquiring = false,
                searching = false,
                progress = "",
                pendingJob = pending,
            )
            throw error
        } catch (error: Throwable) {
            state.value = state.value.copy(
                acquiring = false,
                searching = false,
                progress = "",
                pendingJob = pending,
                error = friendly(error),
            )
            throw error
        }
    }

    private fun persistJobs(jobs: List<AcquisitionJob>) {
        val array = JSONArray()
        jobs.take(30).forEach { job ->
            array.put(
                JSONObject()
                    .put("id", job.id)
                    .put("query", job.query)
                    .put("content_type", job.contentType.name)
                    .put("provider", job.provider.name)
                    .put("destination_chat_id", job.destinationChatId)
                    .put("destination_title", job.destinationTitle)
                    .put("status", job.status.name)
                    .put("created_at", job.createdAt)
                    .put("updated_at", job.updatedAt)
                    .put("error", job.error)
                    .put(
                        "items",
                        JSONArray().apply {
                            job.items.forEach { item ->
                                put(
                                    JSONObject()
                                        .put("option_number", item.optionNumber)
                                        .put("title", item.title)
                                        .put("status", item.status.name)
                                        .put("track_ids", JSONArray(item.trackIds))
                                        .put("error", item.error)
                                )
                            }
                        },
                    )
            )
        }
        app.prefs.edit().putString(jobsKey, array.toString()).apply()
    }

    private fun readJobs(): List<AcquisitionJob> =
        runCatching {
                val array = JSONArray(app.prefs.getString(jobsKey, null) ?: return emptyList())
                buildList {
                    for (index in 0 until array.length()) {
                        val value = array.optJSONObject(index) ?: continue
                        val contentType =
                            AcquisitionContentType.entries.firstOrNull {
                                it.name == value.optString("content_type")
                            } ?: continue
                        val provider =
                            AcquisitionProvider.entries.firstOrNull {
                                it.name == value.optString("provider")
                            } ?: continue
                        val status =
                            AcquisitionJobStatus.entries.firstOrNull {
                                it.name == value.optString("status")
                            } ?: AcquisitionJobStatus.QUEUED
                        val items = mutableListOf<AcquisitionJobItem>()
                        value.optJSONArray("items")?.let { itemArray ->
                            for (itemIndex in 0 until itemArray.length()) {
                                val item = itemArray.optJSONObject(itemIndex) ?: continue
                                val itemStatus =
                                    AcquisitionJobStatus.entries.firstOrNull {
                                        it.name == item.optString("status")
                                    } ?: AcquisitionJobStatus.QUEUED
                                val ids = mutableListOf<String>()
                                item.optJSONArray("track_ids")?.let { idArray ->
                                    for (idIndex in 0 until idArray.length())
                                        ids += idArray.optString(idIndex)
                                }
                                items +=
                                    AcquisitionJobItem(
                                        optionNumber = item.optInt("option_number"),
                                        title = item.optString("title"),
                                        status = itemStatus,
                                        trackIds = ids,
                                        error = item.optString("error"),
                                    )
                            }
                        }
                        add(
                            AcquisitionJob(
                                id = value.optString("id"),
                                query = value.optString("query"),
                                contentType = contentType,
                                provider = provider,
                                destinationChatId = value.optLong("destination_chat_id"),
                                destinationTitle = value.optString("destination_title"),
                                status = status,
                                createdAt = value.optLong("created_at"),
                                updatedAt = value.optLong("updated_at"),
                                items = items,
                                error = value.optString("error"),
                            )
                        )
                    }
                }
            }
            .getOrDefault(emptyList())
    private fun updateJob(jobId: String, transform: (AcquisitionJob) -> AcquisitionJob) {
        val now = System.currentTimeMillis()
        state.value = state.value.copy(
            jobs = state.value.jobs.map { job ->
                if (job.id == jobId) transform(job).copy(updatedAt = now) else job
            },
        )
        persistJobs(state.value.jobs)
    }

    private fun updateJobItem(
        jobId: String,
        index: Int,
        transform: (AcquisitionJobItem) -> AcquisitionJobItem,
    ) {
        updateJob(jobId) { job ->
            job.copy(items = job.items.mapIndexed { itemIndex, item ->
                if (itemIndex == index) transform(item) else item
            })
        }
    }

    private fun readPendingJob(): PendingAcquisitionJob? = runCatching {
        val raw = app.prefs.getString(pendingJobKey, null) ?: return null
        AcquisitionJournal.decodePendingJob(JSONObject(raw))
    }.getOrNull()

    private fun persistPendingJob(job: PendingAcquisitionJob) {
        val json = AcquisitionJournal.encodePendingJob(job)
        check(app.prefs.edit().putString(pendingJobKey, json.toString()).commit()) {
            tr(R.string.acq_pending_save_failed)
        }
        state.value = state.value.copy(pendingJob = job)
    }

    private fun readPendingReview(): PendingReview? = runCatching {
        val raw = app.prefs.getString(reviewKey, null) ?: return null
        AcquisitionJournal.decodeReview(raw)
    }.getOrNull()

    private fun persistReview(review: PendingReview) {
        // The review and the removal of the resume journal share one commit:
        // either the review is durable, or the pending job remains resumable.
        val json = AcquisitionJournal.encodeReview(review)
        check(
            app.prefs.edit()
                .putString(reviewKey, json.toString())
                .remove(pendingJobKey)
                .commit()
        ) {
            tr(R.string.acq_pending_save_failed)
        }
        pendingReview = review
        state.value = state.value.copy(pendingJob = null, review = review.review())
    }

    private fun clearReviewJournal() {
        check(app.prefs.edit().remove(reviewKey).remove(pendingJobKey).commit()) {
            tr(R.string.acq_pending_clear_failed)
        }
        pendingReview = null
        state.value = state.value.copy(review = null, pendingJob = null)
    }

    /** Retire the review and optionally persist its retry job in a single preferences commit. */
    private fun finishReviewJournal(retry: PendingAcquisitionJob?) {
        check(
            AcquisitionJournal.handoff(
                app.prefs.edit(),
                reviewKey,
                pendingJobKey,
                retry,
            )
        ) {
            tr(R.string.acq_pending_save_failed)
        }
        pendingReview = null
        state.value = state.value.copy(review = null, pendingJob = retry)
    }

    private fun PendingReview.review(): AcquisitionReview =
        AcquisitionReview(
            id = id,
            tracks =
                completed.flatMap { item ->
                    item.tracks.map { track ->
                        AcquisitionReviewTrack(
                            id = track.id,
                            title = track.title,
                            artist = track.artist,
                            optionNumber = item.option.number,
                            optionTitle = item.option.title,
                            imported = track.id in item.importedIds,
                        )
                    }
                },
            destinationTitle = destinationTitle,
            failedTitles = failedTitles,
        )

    fun discardPending() {
        // Pending jobs can be discarded after any MCat completion condition;
        // an explicit textual finish message is not a prerequisite.
        activeSearchId = null
        clearPendingJob()
    }

    private fun clearPendingJob() {
        check(app.prefs.edit().remove(pendingJobKey).commit()) {
            tr(R.string.acq_pending_clear_failed)
        }
        state.value = state.value.copy(pendingJob = null)
    }

    private suspend fun acquireOption(
        session: SearchSession,
        option: AcquisitionOption,
        destinationChatId: Long,
        destinationTitle: String,
        batchTracks: List<Track>,
        dedupDestinationOnly: Boolean,
    ): AcquiredItem {
        val botChatId = session.botChatId
        // Do not skip an entire collection because its first track already exists.
        // Partial retries must still fetch missing tracks and release the bot turn.
        val latestBeforeSelection = latestMessageId(botChatId)
        val searchMessage = request(
            json("getMessage", "chat_id" to botChatId, "message_id" to session.resultMessageId)
        )
        state.value.pendingJob?.let { pending ->
            persistPendingJob(pending.copy(
                awaitingBotCompletion = true,
                botChatId = botChatId,
                botMessageCursor = latestBeforeSelection,
            ))
        }
        val clicked = clickNumberButton(searchMessage, option.number)
        if (!clicked) sendText(botChatId, option.number.toString())

        val expectedCount = AcquisitionCompletionRules.expectedTrackCount(
            option.title, session.search.contentType,
        )
        val collection = collectAudioMessages(
            botChatId = botChatId,
            afterMessageId = latestBeforeSelection,
            expectedCount = expectedCount,
            contentType = session.search.contentType,
        )
        return deliverCollectedAudio(
            session = session,
            option = option,
            collection = collection,
            destinationChatId = destinationChatId,
            destinationTitle = destinationTitle,
            batchTracks = batchTracks,
            dedupDestinationOnly = dedupDestinationOnly,
        )
    }

    internal suspend fun deliverCollectedAudio(
        session: SearchSession,
        option: AcquisitionOption,
        collection: AudioCollection,
        destinationChatId: Long,
        destinationTitle: String,
        batchTracks: List<Track>,
        dedupDestinationOnly: Boolean,
    ): AcquiredItem {
        val botChatId = session.botChatId
        val audioMessages = collection.messages
        if (audioMessages.isEmpty()) {
            return AcquiredItem(
                option = option,
                tracks = emptyList(),
                error = if (collection.botFinished) {
                    tr(R.string.acq_bot_no_audio)
                } else {
                    tr(R.string.acq_bot_unfinished)
                },
                partial = !collection.botFinished,
                botFinished = collection.botFinished,
                botChatId = botChatId,
                botMessageCursor = collection.lastObservedMessageId,
            )
        }
        val allowedDedupChats =
            MusicAcquisitionRules.dedupChats(
                destinationOnly = dedupDestinationOnly,
                destinationChatId = destinationChatId,
                sourceIds = app.library.state.value.sources.map { it.id },
            )
        val partialWarning = if (collection.partial || !collection.botFinished) {
            val expectedCount = AcquisitionCompletionRules.expectedTrackCount(
                option.title, session.search.contentType,
            )
            if (expectedCount > 0) {
                if (collection.botFinished) {
                    tr(R.string.acq_partial_result, audioMessages.size, expectedCount)
                } else {
                    tr(R.string.acq_bot_unfinished_count, audioMessages.size, expectedCount)
                }
            } else {
                tr(R.string.acq_bot_unfinished_some, audioMessages.size)
            }
        } else ""
        val deliveryErrors = mutableListOf<String>()
        val orderedTracks = mutableListOf<Track>()
        val importedIds = mutableSetOf<String>()

        // Deduplicate each received recording independently. This is essential
        // when a partial collection is resumed: existing tracks stay reused,
        // while newly arrived tracks are still forwarded to the target.
        // Never reuse a track whose Telegram message is known to be gone, or a
        // stale/pending temporary row: doing so would put an unresolvable record
        // back into a new playlist. A single ordered accumulator preserves the
        // bot's track order even when newly forwarded and reused tracks mix.
        for ((position, sourceMessage) in audioMessages.withIndex()) {
            checkAcquisitionNotCancelled()
            state.value = state.value.copy(
                progress = tr(R.string.acq_forwarding, position + 1, audioMessages.size),
            )
            try {
                // Resolve origin before forwarding so the destination copy records where the
                // music originally lived, separate from the destination chat:message.
                val sourceOrigin = resolveSourceOrigin(sourceMessage, botChatId)
                val candidate = parseAcquiredTrack(sourceMessage, destinationTitle)
                if (candidate == null) {
                    deliveryErrors += tr(R.string.acq_message_parse)
                    continue
                }
                val libraryState = app.library.state.value
                val collectionMembers =
                    (libraryState.playlists.flatMap { it.tracks } +
                            libraryState.albums.flatMap { it.tracks })
                        .toSet()
                val existingTrack =
                    libraryState.tracks
                        .asSequence()
                        .filter { track ->
                            track.chatId in allowedDedupChats &&
                                reusableAcquisitionTrack(track) &&
                                MusicAcquisitionRules.areTracksDuplicate(
                                    candidate.title, candidate.artist, track.title, track.artist,
                                )
                        }
                        .sortedWith(
                            compareByDescending<Track> {
                                it.local && validAudioCopy(it.path, it.size)
                            }
                                .thenByDescending { it.id !in collectionMembers }
                                .thenByDescending { it.available && it.messageId > 0L }
                                .thenByDescending { it.date }
                                .thenByDescending { it.messageId }
                                .thenBy { it.id }
                        )
                        .firstOrNull()
                val batchDuplicates =
                    (batchTracks + orderedTracks).filter { track ->
                        reusableAcquisitionTrack(track) &&
                            MusicAcquisitionRules.areTracksDuplicate(
                                candidate.title, candidate.artist, track.title, track.artist,
                            )
                    }
                val batchDuplicate =
                    batchDuplicates.firstOrNull {
                        it.originChatId != 0L || it.originMessageId != 0L
                    } ?: batchDuplicates.firstOrNull()
                val duplicate = existingTrack ?: batchDuplicate
                if (duplicate != null) {
                    // Preserve an existing origin; only fill an unset (legacy) origin.
                    val enriched = duplicate.withOrigin(sourceOrigin)
                    if (enriched != duplicate) {
                        if (existingTrack != null) app.library.upsert(listOf(enriched))
                        val batchIndex = batchTracks.indexOfFirst { it.id == enriched.id }
                        if (batchIndex >= 0) {
                            (batchTracks as? MutableList<Track>)?.set(batchIndex, enriched)
                        }
                    }
                    val index = orderedTracks.indexOfFirst { it.id == enriched.id }
                    if (index >= 0) {
                        val current = orderedTracks[index]
                        if (
                            enriched.originChatId != 0L ||
                                enriched.originMessageId != 0L ||
                                (current.originChatId == 0L && current.originMessageId == 0L)
                        ) {
                            orderedTracks[index] = enriched
                        }
                    } else {
                        orderedTracks += enriched
                    }
                    continue
                }
                val confirmed =
                    withFloodWaitRetry {
                        app.telegram.forwardMessagesConfirmed(
                            chatId = destinationChatId,
                            fromChatId = botChatId,
                            messageIds = listOf(sourceMessage.getLong("id")),
                            timeoutMs = 120_000,
                        )
                    }
                val destinationMessage = confirmed.firstOrNull()
                val parsedDestination =
                    destinationMessage?.let { parseAcquiredTrack(it, destinationTitle) }
                if (
                    parsedDestination == null ||
                        parsedDestination.chatId != destinationChatId ||
                        parsedDestination.messageId <= 0L
                ) {
                    deliveryErrors += tr(R.string.acq_delivery_unconfirmed)
                    continue
                }
                // Source origin wins; only when the bot source had none inspect the confirmed
                // destination message. Bot/protected origins are filtered by resolveSourceOrigin.
                val destinationOrigin =
                    sourceOrigin
                        ?: destinationMessage?.let { resolveSourceOrigin(it, botChatId) }
                val track = parsedDestination.withOrigin(destinationOrigin)
                orderedTracks += track
                importedIds += track.id
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                deliveryErrors += friendly(error)
            }
        }

        val tracks = orderedTracks.distinctBy { it.id }
        if (tracks.isEmpty()) {
            error(tr(R.string.acq_new_delivery_unconfirmed))
        }
        val resultWarnings = (listOf(partialWarning) + deliveryErrors)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ")
        return AcquiredItem(
            option = option,
            tracks = tracks,
            importedIds = importedIds,
            error = resultWarnings,
            skippedDuplicate = importedIds.isEmpty(),
            partial = collection.partial || !collection.botFinished ||
                (tracks.isNotEmpty() && deliveryErrors.isNotEmpty()),
            botFinished = collection.botFinished,
            botChatId = botChatId,
            botMessageCursor = collection.lastObservedMessageId,
        )
    }

    private suspend fun resolveSourceOrigin(
        message: JSONObject,
        botChatId: Long,
    ): TelegramOriginLink? {
        val link = extractTelegramOrigin(message, botChatId) ?: return null
        val resolved =
            try {
                app.telegram.resolveOriginLink(
                    link,
                    botChatId = botChatId,
                    timeoutMs = 4_000,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
        return resolved?.takeIf {
            it.chatId != 0L && it.chatId != botChatId && it.messageId > 0L
        }
    }

    private fun Track.withOrigin(origin: TelegramOriginLink?): Track {
        if (origin == null || origin.chatId == 0L || origin.messageId <= 0L) return this
        if (originChatId != 0L || originMessageId != 0L) return this
        return copy(originChatId = origin.chatId, originMessageId = origin.messageId)
    }

    /**
     * GramJS reads DocumentAttributeAudio.title/performer/duration when the bot
     * sends audio as a document. TDLib exposes those fields in the document's
     * attributes array, so map them onto the native Track parsed by the app.
     */
    private fun parseAcquiredTrack(message: JSONObject, destinationTitle: String): Track? {
        val track = app.parseTrack(message, destinationTitle) ?: return null
        val content = message.optJSONObject("content") ?: return track
        val isDocument = content.kind() == "messageDocument"
        val media = content.optJSONObject(if (isDocument) "document" else "audio") ?: return track
        val audioAttribute = media.optJSONArray("attributes")?.let { attributes ->
            (0 until attributes.length())
                .mapNotNull { attributes.optJSONObject(it) }
                .firstOrNull { it.kind() == "documentAttributeAudio" }
        }
        val title = media.optString("title")
            .ifBlank { audioAttribute?.optString("title").orEmpty() }
            .ifBlank { track.title }
        val artist = media.optString("performer")
            .ifBlank { audioAttribute?.optString("performer").orEmpty() }
            .ifBlank { track.artist }
        val duration = media.optInt("duration")
            .takeIf { it > 0 }
            ?: audioAttribute?.optInt("duration")?.takeIf { it > 0 }
            ?: track.duration
        return track.copy(title = title, artist = artist, duration = duration)
    }

    private suspend fun collectAudioMessages(
        botChatId: Long,
        afterMessageId: Long,
        expectedCount: Int,
        contentType: AcquisitionContentType,
    ): AudioCollection {
        val collected = linkedMapOf<Long, JSONObject>()
        val started = System.currentTimeMillis()
        val maxWait = AcquisitionCompletionRules.maxWaitMillis(contentType, expectedCount)
        var lastObservedMessageId = afterMessageId
        var lastAudioReceivedAt = 0L
        var hasCompletionSignal = false
        var completionReason: AcquisitionCompletionReason? = null

        while (System.currentTimeMillis() - started < maxWait) {
            checkAcquisitionNotCancelled()
            delay(2_000)
            checkAcquisitionNotCancelled()
            val messages = historyAfter(botChatId, lastObservedMessageId)
            for (message in messages) {
                val id = message.optLong("id")
                if (id <= lastObservedMessageId) continue
                lastObservedMessageId = maxOf(lastObservedMessageId, id)
                val audio = isAudioMessage(message)
                if (audio && collected.putIfAbsent(id, message) == null) {
                    lastAudioReceivedAt = System.currentTimeMillis()
                    state.value = state.value.copy(
                        progress =
                            if (expectedCount > 0) {
                                tr(R.string.acq_receiving_count, collected.size, expectedCount)
                            } else {
                                tr(R.string.acq_receiving_some, collected.size)
                            },
                    )
                }
                if (!audio && isCompletionMessage(message)) hasCompletionSignal = true
            }

            val now = System.currentTimeMillis()
            completionReason = AcquisitionCompletionRules.completionReason(
                contentType = contentType,
                expectedCount = expectedCount,
                audioCount = collected.size,
                hasCompletionSignal = hasCompletionSignal,
                silenceMillis = if (lastAudioReceivedAt == 0L) 0L else now - lastAudioReceivedAt,
                elapsedMillis = now - started,
            )
            if (completionReason != null) break
        }

        if (completionReason == null) {
            completionReason = if (collected.isEmpty()) AcquisitionCompletionReason.DEADLINE_NO_AUDIO
            else AcquisitionCompletionReason.DEADLINE_PARTIAL
        }
        return AudioCollection(
            messages = collected.values.sortedBy { it.getLong("id") },
            completionReason = completionReason,
            // processMcatJob() leaves its polling loop on every terminal
            // condition, including count, one track, 9s silence and deadline.
            botFinished = true,
            lastObservedMessageId = lastObservedMessageId,
        )
    }

    private suspend fun searchHistory(
        botChatId: Long,
        query: String,
        contentType: AcquisitionContentType,
        provider: AcquisitionProvider,
    ): AcquisitionSearch? {
        val page = history(botChatId, 100)
        if (page.isEmpty()) return null
        val typeMarker = "in '${contentType.wireValue}'"
        val providerMarker = "from '${provider.wireValue}'"
        val echo =
            page.firstOrNull { message ->
                val text = messageText(message)
                text.contains("Searching for", ignoreCase = true) &&
                    text.contains(query, ignoreCase = true) &&
                    text.contains(typeMarker, ignoreCase = true) &&
                    text.contains(providerMarker, ignoreCase = true)
            } ?: return null
        val options = parseResults(messageText(echo))
        // Only reuse a batch when the result is unambiguous. Multiple options can
        // produce several audio batches and there is no reliable option marker.
        if (options.size != 1) return null
        val option = options.single()
        val expected =
            Regex("""\((\d+)\s*🎵\)""").find(option.title)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: return null
        val after = historyAfter(botChatId, echo.optLong("id"))
        val audio =
            after
                .takeWhile { !messageText(it).contains("Searching for", ignoreCase = true) }
                .filter(::isAudioMessage)
        if (audio.isEmpty() || (expected > 0 && audio.size != expected)) return null
        return AcquisitionSearch(
            id = UUID.randomUUID().toString(),
            query = query,
            contentType = contentType,
            provider = provider,
            results = options,
            expiresAt = System.currentTimeMillis() + 5 * 60_000L,
            cachedMessages = mapOf(option.number to audio.map { it.getLong("id") }),
            fromHistory = true,
        )
    }
    private suspend fun resolveBot(): JSONObject {
        val bot = request(json("searchPublicChat", "username" to "MusicsHuntersbot"))
        app.prefs.edit().putLong(MUSIC_BOT_CHAT_ID_KEY, bot.getLong("id")).apply()
        val account = request(json("getMe"))
        val startedKey = "music_bot_started_${account.getLong("id")}"
        if (!app.prefs.getBoolean(startedKey, false)) {
            val hasHistory = history(bot.getLong("id"), 1).isNotEmpty()
            if (!hasHistory) error(tr(R.string.music_bot_setup_required))
            app.prefs.edit().putBoolean(startedKey, true).apply()
        }
        return bot
    }

    /**
     * Explicit initial setup only. Never called from a search: once this account has
     * used the bot (or this method has sent /start), the flag prevents another /start.
     */
    suspend fun activateBot(): Boolean = botLane.withLock {
        val bot = request(json("searchPublicChat", "username" to "MusicsHuntersbot"))
        app.prefs.edit().putLong(MUSIC_BOT_CHAT_ID_KEY, bot.getLong("id")).apply()
        val account = request(json("getMe"))
        val startedKey = "music_bot_started_${account.getLong("id")}"
        if (app.prefs.getBoolean(startedKey, false)) return@withLock false
        if (history(bot.getLong("id"), 1).isNotEmpty()) {
            app.prefs.edit().putBoolean(startedKey, true).apply()
            return@withLock false
        }
        sendText(bot.getLong("id"), "/start")
        app.prefs.edit().putBoolean(startedKey, true).apply()
        true
    }

    private suspend fun sendText(chatId: Long, text: String): JSONObject =
        withFloodWaitRetry {
            app.telegram.sendConfirmed(
                json(
                    "sendMessage",
                    "chat_id" to chatId,
                    "input_message_content" to
                        json(
                            "inputMessageText",
                            "text" to json("formattedText", "text" to text, "entities" to JSONArray()),
                        ),
                ),
                timeout = 45_000,
            )
        }

    private suspend fun clickButton(message: JSONObject, keyword: String): Boolean {
        val markup = message.optJSONObject("reply_markup") ?: return false
        if (markup.kind() != "replyMarkupInlineKeyboard") return false
        val rows = markup.optJSONArray("rows") ?: return false
        for (rowIndex in 0 until rows.length()) {
            val buttons = rows.optJSONArray(rowIndex) ?: continue
            for (buttonIndex in 0 until buttons.length()) {
                val button = buttons.optJSONObject(buttonIndex) ?: continue
                val type = button.optJSONObject("type") ?: continue
                val buttonText = button.optString("text")
                val callbackData = type.optString("data")
                if (!buttonText.contains(keyword, ignoreCase = true) &&
                    !callbackData.contains(keyword, ignoreCase = true)
                ) continue
                if (type.kind() != "inlineKeyboardButtonTypeCallback") continue
                val data = type.optString("data")
                if (data.isEmpty()) continue
                request(
                    json(
                        "getCallbackQueryAnswer",
                        "chat_id" to message.getLong("chat_id"),
                        "message_id" to message.getLong("id"),
                        "payload" to json("callbackQueryPayloadData", "data" to data),
                    ),
                    timeout = 45_000,
                )
                return true
            }
        }
        return false
    }

    private suspend fun clickNumberButton(message: JSONObject, number: Int): Boolean {
        val markup = message.optJSONObject("reply_markup") ?: return false
        if (markup.kind() != "replyMarkupInlineKeyboard") return false
        val rows = markup.optJSONArray("rows") ?: return false
        for (rowIndex in 0 until rows.length()) {
            val buttons = rows.optJSONArray(rowIndex) ?: continue
            for (buttonIndex in 0 until buttons.length()) {
                val button = buttons.optJSONObject(buttonIndex) ?: continue
                val label = button.optString("text").trim()
                if (label != number.toString() && label.filter(Char::isDigit) != number.toString()) continue
                val type = button.optJSONObject("type") ?: continue
                if (type.kind() != "inlineKeyboardButtonTypeCallback") continue
                val data = type.optString("data")
                if (data.isEmpty()) continue
                request(
                    json(
                        "getCallbackQueryAnswer",
                        "chat_id" to message.getLong("chat_id"),
                        "message_id" to message.getLong("id"),
                        "payload" to json("callbackQueryPayloadData", "data" to data),
                    ),
                    timeout = 45_000,
                )
                return true
            }
        }
        return false
    }

    private suspend fun waitForBotMessage(
        chatId: Long,
        afterMessageId: Long,
        timeoutMs: Long,
        predicate: (JSONObject) -> Boolean,
    ): JSONObject? {
        repeat((timeoutMs / 1_000L).toInt().coerceAtLeast(1)) {
            checkSearchNotCancelled()
            val match = history(chatId, 5)
                .firstOrNull {
                    AcquisitionCompletionRules.isAfterMessageCursor(it.optLong("id"), afterMessageId) &&
                        predicate(it)
                }
            if (match != null) return match
            checkSearchNotCancelled()
            delay(1_000)
        }
        return null
    }

    private suspend fun waitForEditedMessage(
        chatId: Long,
        messageId: Long,
        timeoutMs: Long,
        predicate: (JSONObject) -> Boolean,
    ): JSONObject? {
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < timeoutMs) {
            val message = runCatching {
                request(json("getMessage", "chat_id" to chatId, "message_id" to messageId))
            }.getOrNull()
            if (message != null && predicate(message)) return message
            delay(400)
        }
        return null
    }

    /**
     * A Telegram bot may edit the message carrying its inline keyboard or send
     * a replacement message after a callback. Accept both forms; a replacement
     * must have an ID newer than the callback message to reject stale keyboards.
     */
    private suspend fun waitForBotUpdate(
        chatId: Long,
        previousMessageId: Long,
        timeoutMs: Long,
        predicate: (JSONObject) -> Boolean,
    ): JSONObject? {
        repeat((timeoutMs / 600L).toInt().coerceAtLeast(1)) {
            checkSearchNotCancelled()
            val edited = runCatching {
                request(json("getMessage", "chat_id" to chatId, "message_id" to previousMessageId))
            }.getOrNull()
            if (edited != null && predicate(edited)) return edited

            val replacement = historyAfter(chatId, previousMessageId).firstOrNull { message ->
                predicate(message)
            }
            if (replacement != null) return replacement
            checkSearchNotCancelled()
            delay(600)
        }
        return null
    }

    private suspend fun request(
        query: JSONObject,
        timeout: Long = 30_000,
    ): JSONObject = withFloodWaitRetry { app.telegram.request(query, timeout) }

    private suspend fun <T> withFloodWaitRetry(block: suspend () -> T): T {
        var retries = 0
        while (true) {
            try {
                return block()
            } catch (error: TelegramException) {
                if (error.code != 429) throw error
                val waitSeconds = Regex("(?:FLOOD_WAIT_|retry after )(\\d+)", RegexOption.IGNORE_CASE)
                    .find(error.message.orEmpty())
                    ?.groupValues
                    ?.get(1)
                    ?.toLongOrNull()
                    ?: 5L
                if (retries >= 3 || waitSeconds > 900L) throw error
                state.value = state.value.copy(
                    progress = tr(R.string.acq_flood_wait, waitSeconds),
                )
                delay(waitSeconds.coerceAtLeast(1L) * 1_000L)
                retries++
            }
        }
    }

    private suspend fun history(
        chatId: Long,
        limit: Int,
        fromMessageId: Long = 0L,
    ): List<JSONObject> {
        val response = request(
            json(
                "getChatHistory",
                "chat_id" to chatId,
                "from_message_id" to fromMessageId,
                "offset" to 0,
                "limit" to limit.coerceIn(1, 100),
                "only_local" to false,
            ),
            timeout = 15_000,
        )
        val messages = response.optJSONArray("messages") ?: return emptyList()
        return (0 until messages.length()).mapNotNull { messages.optJSONObject(it) }
    }

    /**
     * Telegram returns chat history in reverse chronological order and caps
     * each response at 100 messages. Page backwards to the cursor captured
     * immediately before selecting the bot result, otherwise large playlists
     * silently lose the oldest tracks once the bot emits more than 100 messages.
     */
    private suspend fun historyAfter(chatId: Long, afterMessageId: Long): List<JSONObject> {
        val collected = linkedMapOf<Long, JSONObject>()
        var fromMessageId = 0L
        var pages = 0
        while (pages < 20 && collected.size < 2_000) {
            val page = history(chatId, 100, fromMessageId)
            if (page.isEmpty()) break
            page.forEach { message ->
                val id = message.optLong("id")
                if (id > afterMessageId) collected[id] = message
            }
            val oldest = page.minOfOrNull { it.optLong("id") } ?: break
            if (oldest <= afterMessageId || page.size < 100 || oldest == fromMessageId) break
            fromMessageId = oldest
            pages++
        }
        return collected.values.sortedBy { it.optLong("id") }
    }

    private suspend fun latestMessageId(chatId: Long): Long =
        history(chatId, 20).maxOfOrNull { it.optLong("id") } ?: 0L

    private fun parseResults(text: String): List<AcquisitionOption> =
        MusicAcquisitionRules.parseResults(text)

    private fun messageText(message: JSONObject): String {
        val content = message.optJSONObject("content") ?: return ""
        val text = content.optJSONObject("text")?.optString("text")
        if (!text.isNullOrBlank()) return text
        return content.optJSONObject("caption")?.optString("text").orEmpty()
    }

    private fun hasInlineKeyboard(message: JSONObject): Boolean =
        message.optJSONObject("reply_markup")?.kind() == "replyMarkupInlineKeyboard"

    private fun isAudioMessage(message: JSONObject): Boolean {
        val content = message.optJSONObject("content") ?: return false
        return when (content.kind()) {
            "messageAudio" -> true
            "messageDocument" -> {
                val document = content.optJSONObject("document") ?: return false
                val audioAttribute = document.optJSONArray("attributes")?.let { attributes ->
                    (0 until attributes.length()).any { index ->
                        attributes.optJSONObject(index)?.kind() == "documentAttributeAudio"
                    }
                } == true
                document.optString("mime_type").startsWith("audio/") ||
                    audioAttribute ||
                    document.optString("file_name").substringAfterLast('.').lowercase() in
                    setOf("mp3", "m4a", "flac", "ogg", "opus", "aac", "wav", "aiff", "alac")
            }
            else -> false
        }
    }

    private fun isCompletionMessage(message: JSONObject): Boolean =
        AcquisitionCompletionRules.isCompletionSignal(messageText(message))

    private fun isSameRecording(candidate: Track, existing: Track): Boolean =
        MusicAcquisitionRules.isSameRecording(candidate, existing)

    private fun sanitizeSearchQuery(value: String): String =
        MusicAcquisitionRules.sanitizeSearchQuery(value)

    private suspend fun waitForTelegramOnline() {
        if (telegramOnline(app.telegram.connection.value)) return
        val online =
            withTimeoutOrNull(10_000L) {
                app.telegram.connection.first { telegramOnline(it) }
            }
        check(online != null) { tr(R.string.acq_no_connection) }
    }
    private fun checkTelegramReady() {
        check(app.telegram.auth.value.type == "authorizationStateReady") {
            tr(R.string.acq_auth_required)
        }
    }

    private fun friendly(error: Throwable): String =
        error.message?.takeIf { it.isNotBlank() }?.take(240) ?: tr(R.string.acq_failed)
}
/**
 * Durable JSON form of the acquisition review. It is stored before the pending
 * journal is removed so a process death cannot orphan forwarded audio (ACQ-01)
 * or lose the retry set for partial failures (ACQ-04).
 */
internal object AcquisitionJournal {
    private const val VERSION = 1

    fun deletionConfirmed(response: JSONObject): Boolean = response.kind() == "ok"

    /**
     * Atomically retires the review and optionally installs its retry job. A crash can
     * never observe "review gone, retry not written" because both changes share one commit.
     */
    fun handoff(
        editor: Preferences.Editor,
        reviewKey: String,
        pendingJobKey: String,
        retry: PendingAcquisitionJob?,
    ): Boolean {
        editor.remove(reviewKey)
        if (retry == null) {
            editor.remove(pendingJobKey)
        } else {
            editor.putString(pendingJobKey, encodePendingJob(retry).toString())
        }
        return editor.commit()
    }

    fun encodePendingJob(job: PendingAcquisitionJob): JSONObject =
        JSONObject()
            .put("query", job.query)
            .put("content_type", job.contentType.name)
            .put("provider", job.provider.name)
            .put("selected_titles", JSONArray(job.selectedTitles))
            .put("destination_chat_id", job.destinationChatId)
            .put("telegram_user_id", job.telegramUserId)
            .put("target_album_id", job.targetAlbumId ?: JSONObject.NULL)
            .put("awaiting_bot_completion", job.awaitingBotCompletion)
            .put("bot_chat_id", job.botChatId)
            .put("bot_message_cursor", job.botMessageCursor)
            .put("updated_at", job.updatedAt)

    fun decodePendingJob(json: JSONObject): PendingAcquisitionJob {
        val titles = json.optJSONArray("selected_titles") ?: JSONArray()
        return PendingAcquisitionJob(
            query = json.getString("query"),
            contentType = contentType(json.optString("content_type")),
            provider = provider(json.optString("provider")),
            selectedTitles = (0 until titles.length()).map { titles.getString(it) },
            destinationChatId = json.getLong("destination_chat_id"),
            telegramUserId = json.optLong("telegram_user_id"),
            targetAlbumId = json.opt("target_album_id")
                ?.takeUnless { it == JSONObject.NULL }
                ?.toString()
                ?.takeIf(String::isNotBlank),
            updatedAt = json.optLong("updated_at", System.currentTimeMillis()),
            awaitingBotCompletion = json.optBoolean("awaiting_bot_completion", false),
            botChatId = json.optLong("bot_chat_id", 0L),
            botMessageCursor = json.optLong("bot_message_cursor", 0L),
        )
    }

    fun encodeReview(review: PendingReview): JSONObject =
        JSONObject()
            .put("version", VERSION)
            .put("id", review.id)
            .put("session", encodeSession(review.session))
            .put("completed", JSONArray().apply { review.completed.forEach { put(encodeItem(it)) } })
            .put("destination", encodeChoice(review.destinationChoice))
            .put("destination_title", review.destinationTitle)
            .put("job_id", review.jobId)
            .put("pending", encodePendingJob(review.pending))
            .put("bot_turn_finished", review.botTurnFinished)
            .put("failed_titles", JSONArray(review.failedTitles))
            .put("updated_at", System.currentTimeMillis())

    fun decodeReview(raw: String): PendingReview? =
        runCatching { decodeReview(JSONObject(raw)) }.getOrNull()

    fun decodeReview(json: JSONObject): PendingReview {
        val completed = mutableListOf<AcquiredItem>()
        json.optJSONArray("completed")?.let { items ->
            for (index in 0 until items.length()) {
                items.optJSONObject(index)?.let { completed += decodeItem(it) }
            }
        }
        val storedFailed = mutableListOf<String>()
        json.optJSONArray("failed_titles")?.let { titles ->
            for (index in 0 until titles.length()) storedFailed += titles.optString(index)
        }
        val failedTitles =
            storedFailed.filter(String::isNotBlank).ifEmpty {
                completed.filter { it.error.isNotBlank() }.map { it.option.title }.distinct()
            }
        return PendingReview(
            id = json.getString("id"),
            session = decodeSession(json.getJSONObject("session")),
            completed = completed,
            destinationChoice = decodeChoice(json.getJSONObject("destination")),
            destinationTitle = json.optString("destination_title"),
            jobId = json.getString("job_id"),
            pending = decodePendingJob(json.getJSONObject("pending")),
            botTurnFinished = json.optBoolean("bot_turn_finished", true),
            failedTitles = failedTitles,
        )
    }

    private fun encodeSession(session: SearchSession): JSONObject {
        val search = session.search
        return JSONObject()
            .put(
                "search",
                JSONObject()
                    .put("id", search.id)
                    .put("query", search.query)
                    .put("content_type", search.contentType.name)
                    .put("provider", search.provider.name)
                    .put(
                        "results",
                        JSONArray().apply {
                            search.results.forEach { option ->
                                put(
                                    JSONObject()
                                        .put("number", option.number)
                                        .put("title", option.title)
                                )
                            }
                        },
                    )
                    .put("expires_at", search.expiresAt)
                    .put(
                        "cached_messages",
                        JSONObject().apply {
                            search.cachedMessages.forEach { (number, ids) ->
                                put(number.toString(), JSONArray(ids))
                            }
                        },
                    )
                    .put("from_history", search.fromHistory),
            )
            .put("bot_chat_id", session.botChatId)
            .put("result_message_id", session.resultMessageId)
            .put("target_album_id", session.targetAlbumId ?: JSONObject.NULL)
    }

    private fun decodeSession(json: JSONObject): SearchSession {
        val search = json.getJSONObject("search")
        val results = mutableListOf<AcquisitionOption>()
        search.optJSONArray("results")?.let { array ->
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { option ->
                    results += AcquisitionOption(option.optInt("number"), option.optString("title"))
                }
            }
        }
        val cached = linkedMapOf<Int, List<Long>>()
        search.optJSONObject("cached_messages")?.let { messages ->
            messages.keys().forEach { key ->
                val number = key.toIntOrNull() ?: return@forEach
                val array = messages.optJSONArray(key) ?: return@forEach
                cached[number] = (0 until array.length()).map { array.optLong(it) }
            }
        }
        return SearchSession(
            search =
                AcquisitionSearch(
                    id = search.optString("id"),
                    query = search.optString("query"),
                    contentType = contentType(search.optString("content_type")),
                    provider = provider(search.optString("provider")),
                    results = results,
                    expiresAt = search.optLong("expires_at"),
                    cachedMessages = cached,
                    fromHistory = search.optBoolean("from_history", false),
                ),
            botChatId = json.optLong("bot_chat_id"),
            resultMessageId = json.optLong("result_message_id"),
            targetAlbumId = json.opt("target_album_id")
                ?.takeUnless { it == JSONObject.NULL }
                ?.toString()
                ?.takeIf(String::isNotBlank),
        )
    }

    private fun encodeItem(item: AcquiredItem): JSONObject =
        JSONObject()
            .put("option", JSONObject().put("number", item.option.number).put("title", item.option.title))
            .put("tracks", JSONArray().apply { item.tracks.forEach { put(encodeTrack(it)) } })
            .put("imported_ids", JSONArray(item.importedIds.toList()))
            .put("error", item.error)
            .put("skipped_duplicate", item.skippedDuplicate)
            .put("partial", item.partial)
            .put("bot_finished", item.botFinished)
            .put("bot_chat_id", item.botChatId)
            .put("bot_message_cursor", item.botMessageCursor)

    private fun decodeItem(json: JSONObject): AcquiredItem {
        val option = json.optJSONObject("option")
        val tracks = mutableListOf<Track>()
        json.optJSONArray("tracks")?.let { array ->
            for (index in 0 until array.length()) {
                array.optJSONObject(index)?.let { track -> decodeTrack(track)?.let(tracks::add) }
            }
        }
        val imported = mutableSetOf<String>()
        json.optJSONArray("imported_ids")?.let { array ->
            for (index in 0 until array.length()) imported += array.optString(index)
        }
        return AcquiredItem(
            option =
                AcquisitionOption(
                    number = option?.optInt("number") ?: 0,
                    title = option?.optString("title").orEmpty(),
                ),
            tracks = tracks,
            importedIds = imported,
            error = json.optString("error"),
            skippedDuplicate = json.optBoolean("skipped_duplicate", false),
            partial = json.optBoolean("partial", false),
            botFinished = json.optBoolean("bot_finished", true),
            botChatId = json.optLong("bot_chat_id", 0L),
            botMessageCursor = json.optLong("bot_message_cursor", 0L),
        )
    }

    private fun encodeChoice(choice: ChatChoice): JSONObject =
        JSONObject()
            .put("id", choice.id)
            .put("title", choice.title)
            .put("can_post", choice.canPost)
            .put("group_or_channel", choice.groupOrChannel)
            .put("is_channel", choice.isChannel)

    private fun decodeChoice(json: JSONObject): ChatChoice =
        ChatChoice(
            id = json.optLong("id"),
            title = json.optString("title"),
            canPost = json.optBoolean("can_post", true),
            groupOrChannel = json.optBoolean("group_or_channel", false),
            isChannel = json.optBoolean("is_channel", false),
        )

    /**
     * File ids and TDLib client state die with the process. Keep the message
     * coordinates and metadata, but rebind the audio file lazily after restart.
     */
    private fun encodeTrack(track: Track): JSONObject =
        JSONObject()
            .put("id", track.id)
            .put("chat_id", track.chatId)
            .put("message_id", track.messageId)
            .put("title", track.title)
            .put("artist", track.artist)
            .put("duration", track.duration)
            .put("size", track.size)
            .put("source", track.source)
            .put("date", track.date)
            .put("art", track.art)
            .put("path", track.path)
            .put("liked", track.liked)
            .put("available", track.available)
            .put("document", track.document)
            .put("file_key", track.fileKey)
            .put("remote_id", track.remoteId)
            .put("saved", track.saved)
            .put("temporary", track.temporary)
            .put("profile_user_id", track.profileUserId)
            .put("profile_position", track.profilePosition)
            .put("in_library", track.inLibrary)

    private fun decodeTrack(json: JSONObject): Track? {
        val chatId = json.optLong("chat_id")
        val messageId = json.optLong("message_id")
        val id = json.optString("id").ifBlank { "$chatId:$messageId" }
        if (id.isBlank()) return null
        return Track(
            id = id,
            chatId = chatId,
            messageId = messageId,
            fileId = 0,
            title = json.optString("title"),
            artist = json.optString("artist"),
            duration = json.optInt("duration"),
            size = json.optLong("size"),
            source = json.optString("source"),
            date = json.optLong("date"),
            art = json.optString("art"),
            path = json.optString("path"),
            liked = json.optBoolean("liked", false),
            available = json.optBoolean("available", true),
            document = json.optBoolean("document", false),
            fileKey = json.optString("file_key"),
            remoteId = json.optString("remote_id"),
            saved = json.optBoolean("saved", chatId == 0L),
            temporary = json.optBoolean("temporary", false),
            profileUserId = json.optLong("profile_user_id"),
            profilePosition = json.optInt("profile_position", -1),
            inLibrary = json.optBoolean("in_library", true),
        )
    }

    private fun contentType(value: String): AcquisitionContentType =
        AcquisitionContentType.entries.firstOrNull {
            it.name == value || it.wireValue == value
        } ?: AcquisitionContentType.TRACK

    private fun provider(value: String): AcquisitionProvider =
        AcquisitionProvider.entries.firstOrNull {
            it.name == value || it.wireValue == value
        } ?: AcquisitionProvider.DEEZER
}
