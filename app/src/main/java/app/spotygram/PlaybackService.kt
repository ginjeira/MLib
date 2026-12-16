package app.spotygram

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Process
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor

/**
 * Single playback engine exposed both to the MLib UI and to Android Auto.
 *
 * Android Auto browses the same SQLite catalogue and starts tracks through the
 * same PlaybackQueue used by the phone UI. It must never create a second player.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private lateinit var session: MediaLibrarySession
    private lateinit var sessionPlayer: RadioSessionPlayer
    private lateinit var queue: PlaybackQueue
    private var libraryObserver: Job? = null
    private var radioObserver: Job? = null
    private var podcastObserver: Job? = null
    private var nowPlayingObserver: Job? = null
    private var logoObserver: Job? = null
    private var radioBufferObserver: Job? = null
    private val radioBufferConfig = RadioBufferConfig()
    private val radioCompositeArtwork = RadioCompositeArtwork()
    private var compositeJob: Job? = null
    private var radioReconnectJob: Job? = null
    private var radioReconnectAttempt = 0
    private var radioReconnectUuid: String? = null
    private var radioFailoverJob: Job? = null
    private var radioFailoverInFlight = false
    private var radioFailoverUuid: String? = null
    private var radioFailoverGeneration = 0L
    private var lastRadioFailoverAttemptAtMs = 0L
    private var lastRadioLoadErrorDiagnosticAtMs = 0L
    private var lastRadioLoadErrorDiagnosticUrl: String? = null
    private var lastRadioPlayerErrorDiagnosticAtMs = 0L
    private var lastRadioPlayerErrorDiagnosticUrl: String? = null
    private lateinit var androidPlayer: AndroidPlayer
    private val browseContexts = AutoBrowseContexts()
    private val app get() = (application as AndroidApplication).model

    companion object {

        /**
         * The service must be exported for Android Auto and Automotive OS. These are the
         * system and projection controllers that are allowed to browse the private library.
         * Third-party apps can bind to an exported MediaLibraryService, so the default
         * accept-all Media3 connection behaviour is not sufficient.
         */
        private val TRUSTED_CONTROLLER_PACKAGES =
            CAR_HOST_PACKAGES +
                setOf(
                    "com.android.systemui",
                    "com.google.android.systemui",
                    "com.android.bluetooth",
                    "com.google.android.bluetooth",
                )

        /** Transport-only commands for trusted controllers outside the explicit allowlist. */
        private val LIMITED_PLAYER_COMMANDS =
            Player.Commands.Builder()
                .add(Player.COMMAND_PLAY_PAUSE)
                .add(Player.COMMAND_PREPARE)
                .add(Player.COMMAND_STOP)
                .add(Player.COMMAND_SEEK_TO_DEFAULT_POSITION)
                .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .build()
        private val LIMITED_SESSION_COMMANDS = SessionCommands.Builder().build()

        private const val MAX_PAGE = 10_000
        private const val MAX_PAGE_SIZE = 200
        private const val MAX_ITEM_ARTWORK_BYTES = AutoLibrary.ITEM_ARTWORK_LIMIT
        private const val MAX_ARTWORK_URI_CHARS = 4 * 1024
        private const val RADIO_FAILOVER_THROTTLE_MS = 2_000L
        private const val RADIO_LOAD_ERROR_DIAGNOSTIC_THROTTLE_MS = 3_000L
        private const val DIAGNOSTIC_FAILOVER_APPLIED = "failover_applied"
        private const val AUTO_READY_TIMEOUT_MS = 15_000L
    }

    override fun onCreate() {
        super.onCreate()
        setListener(
            object : MediaSessionService.Listener {
                override fun onForegroundServiceStartNotAllowedException() {
                    android.util.Log.w(
                        "PlaybackService",
                        "foreground service start not allowed",
                    )
                }
            }
        )
        AutoLibrary.allowedLocalRoots = listOf(app.filesDir, app.cacheDir)
        radioBufferConfig.radioBufferMs = app.radioBufferSeconds.value * 1000
        radioBufferObserver = app.scope.launch {
            app.radioBufferSeconds.collect { seconds ->
                radioBufferConfig.radioBufferMs = seconds * 1000
            }
        }
        val defaultNotificationProvider =
            DefaultMediaNotificationProvider(this).apply {
                setSmallIcon(R.drawable.ic_notification)
            }
        setMediaNotificationProvider(
            PlaybackNotificationProvider(this, defaultNotificationProvider)
        )

        // The true-crossfade composite owns both engines. Only the active engine (A for the
        // first track) handles audio focus; the preloaded engine never requests focus or ducks
        // the audible track. If composite initialization fails, playback falls back to a normal
        // single engine with no crossfade and no fade.
        val crossfade = buildCrossfadePlayer()
        var singleGainProcessor: GainAudioProcessor? = null
        val player: Player =
            if (crossfade != null) {
                crossfade
            } else {
                val single = buildEngine(handleAudioFocus = true)
                singleGainProcessor = single.gainProcessor
                single.player
            }
        sessionPlayer =
            RadioSessionPlayer(
                player = player,
                nowPlaying = { app.radio.nowPlaying.value },
                station = { uuid -> app.radio.station(uuid) },
                compositeArtwork = { now, station ->
                    radioCompositeArtwork.cached(now, station)
                },
            )
        observeRadioPlayer(player)
        (player as? CrossfadePlayer)?.setExternalItemListener { item ->
            onExternalRadioItemChanged(item)
        }
        androidPlayer =
            AndroidPlayer(
                player,
                listOf(app.filesDir, app.cacheDir),
                "$packageName.updates",
                gainProcessor = singleGainProcessor,
            )
        radioBufferConfig.onRadioLoadError = { errorCount, error ->
            app.scope.launch(Dispatchers.Main.immediate) {
                handleRadioLoadError(player, errorCount, error)
            }
        }

        val callback = object : MediaLibrarySession.Callback {
            override fun onConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): MediaSession.ConnectionResult =
                when (accessFor(controller)) {
                    ControllerAccess.FULL ->
                        MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
                    ControllerAccess.LIMITED ->
                        MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                            .setAvailableSessionCommands(LIMITED_SESSION_COMMANDS)
                            .setAvailablePlayerCommands(LIMITED_PLAYER_COMMANDS)
                            .build()
                    ControllerAccess.REJECT -> MediaSession.ConnectionResult.reject()
                }

            override fun onPostConnect(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ) {
                val wasCar = app.carSession.value
                val carActive =
                    session.connectedControllers.any { isCarHostPackage(it.packageName) }
                app.setCarSession(carActive)
                if (!carActive) return
                val legacyResume = {
                    if (app.androidAutoAutoplay.value) app.resumeLastForCar()
                }
                app.scope.launch {
                    try {
                        app.automationCoordinator.handleCarConnection(wasCar, legacyResume)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        legacyResume()
                    }
                }
            }

            override fun onDisconnected(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ) {
                app.setCarSession(
                    session.connectedControllers.any { isCarHostPackage(it.packageName) }
                )
            }

            override fun onGetLibraryRoot(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<androidx.media3.common.MediaItem>> {
                if (params?.isSuggested == true) {
                    // Android Auto's Official "For you" root. It is a browsable fallback folder;
                    // its children are filled by onGetChildren without touching the network.
                    val labels = labels()
                    val node =
                        AutoLibrary.item(AutoLibrary.SUGGESTED, app.library.state.value, labels)
                            ?: AutoNode(AutoLibrary.SUGGESTED, labels.suggested)
                    val suggestedParams = LibraryParams.Builder().setSuggested(true).build()
                    return Futures.immediateFuture(
                        LibraryResult.ofItem(toMediaItem(node), suggestedParams)
                    )
                }
                val root = toMediaItem(AutoNode(AutoLibrary.ROOT, "MLib"))
                return Futures.immediateFuture(LibraryResult.ofItem(root, params))
            }

            override fun onGetChildren(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                parentId: String,
                page: Int,
                pageSize: Int,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<ImmutableList<androidx.media3.common.MediaItem>>> {
                if (parentId == AutoLibrary.SUGGESTED) {
                    // Single flat list, no categories or sections. Hosts request the first page;
                    // the list is deliberately capped so it never depends on pagination.
                    if (page > 0) {
                        return Futures.immediateFuture(
                            LibraryResult.ofItemList(
                                ImmutableList.copyOf(
                                    emptyList<androidx.media3.common.MediaItem>()
                                ),
                                params,
                            )
                        )
                    }
                    val limit =
                        minOf(
                            AutoRecommendations.LIMIT,
                            if (pageSize > 0) pageSize else AutoRecommendations.LIMIT,
                        )
                    val artworkBudget = AutoLibrary.ArtworkBudget()
                    val suggested =
                        app.recommendations(limit)
                            .mapNotNull { recommendationMediaItem(it, artworkBudget) }
                    return Futures.immediateFuture(
                        LibraryResult.ofItemList(ImmutableList.copyOf(suggested), params)
                    )
                }
                when {
                    parentId == AutoLibrary.PODCASTS -> {
                        // Continue/Subscriptions/Recent folders; the podcast observer refreshes
                        // their contents and this branch never touches the network.
                        val children =
                            AutoLibrary.children(
                                parentId,
                                app.library.state.value,
                                labels(),
                            )
                        val pageItems = pageMediaItems(children, page, pageSize)
                        return Futures.immediateFuture(
                            LibraryResult.ofItemList(ImmutableList.copyOf(pageItems), params)
                        )
                    }
                    parentId == AutoPodcasts.PODCAST_CONTINUE -> {
                        val shows = app.podcasts.shows.value.associateBy { it.id }
                        val nodes =
                            AutoPodcasts.podcastEpisodeNodes(
                                app.podcasts.continueListening.value,
                                shows,
                            )
                        return podcastChildren(nodes, page, pageSize, params)
                    }
                    parentId == AutoPodcasts.PODCAST_SUBSCRIPTIONS -> {
                        val nodes =
                            app.podcasts.shows.value.map(AutoPodcasts::podcastShowNode)
                        return podcastChildren(nodes, page, pageSize, params)
                    }
                    parentId == AutoPodcasts.PODCAST_RECENT -> {
                        val shows = app.podcasts.shows.value.associateBy { it.id }
                        val nodes =
                            AutoPodcasts.podcastEpisodeNodes(app.podcasts.recent.value, shows)
                        return podcastChildren(nodes, page, pageSize, params)
                    }
                    parentId.startsWith(AutoPodcasts.PODCAST_SHOW_PREFIX) ->
                        return podcastShowChildren(parentId, page, pageSize, params)
                }
                val children =
                    AutoLibrary.children(
                        parentId,
                        app.library.state.value,
                        labels(),
                        app.radio.favorites.value,
                        app.radio.recents.value,
                    )
                rememberBrowse(parentId, children)
                val pageItems = pageMediaItems(children, page, pageSize)
                return Futures.immediateFuture(
                    LibraryResult.ofItemList(ImmutableList.copyOf(pageItems), params)
                )
            }

            override fun onGetItem(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                mediaId: String,
            ): ListenableFuture<LibraryResult<androidx.media3.common.MediaItem>> {
                when {
                    AutoPodcasts.isPodcastEpisode(mediaId) -> {
                        val episodeId = podcastEpisodeIdOf(mediaId)
                        val episode = episodeId?.let { app.podcasts.episode(it) }
                        val show = episode?.let { app.podcasts.show(it.showId) }
                        if (episode == null || show == null) {
                            return Futures.immediateFuture(
                                LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                            )
                        }
                        val node = AutoPodcasts.podcastEpisodeNode(episode, show)
                        return Futures.immediateFuture(
                            LibraryResult.ofItem(
                                toMediaItem(node, cappedArtwork(node)),
                                null,
                            )
                        )
                    }
                    AutoPodcasts.isPodcastShow(mediaId) -> {
                        val showId = AutoPodcasts.podcastShowIdOf(mediaId)
                        val show = showId?.let { app.podcasts.show(it) }
                        if (show == null) {
                            return Futures.immediateFuture(
                                LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                            )
                        }
                        val node = AutoPodcasts.podcastShowNode(show)
                        return Futures.immediateFuture(
                            LibraryResult.ofItem(
                                toMediaItem(node, cappedArtwork(node)),
                                null,
                            )
                        )
                    }
                }
                val node =
                    AutoRecommendations.playlistNode(mediaId, app.library.state.value)
                        ?: AutoLibrary.item(
                            mediaId,
                            app.library.state.value,
                            labels(),
                            app.radio.favorites.value,
                            app.radio.recents.value,
                        )
                return Futures.immediateFuture(
                    if (node != null)
                        LibraryResult.ofItem(toMediaItem(node, cappedArtwork(node)), null)
                    else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                )
            }

            override fun onSearch(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                query: String,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<Void>> {
                val count = AutoLibrary.search(query, app.library.state.value).size
                session.notifySearchResultChanged(browser, query, count, params)
                return Futures.immediateFuture(LibraryResult.ofVoid())
            }

            override fun onGetSearchResult(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                query: String,
                page: Int,
                pageSize: Int,
                params: LibraryParams?,
            ): ListenableFuture<LibraryResult<ImmutableList<androidx.media3.common.MediaItem>>> {
                val results = AutoLibrary.search(query, app.library.state.value)
                rememberBrowse("search:$query", results)
                val pageItems = pageMediaItems(results, page, pageSize)
                return Futures.immediateFuture(
                    LibraryResult.ofItemList(ImmutableList.copyOf(pageItems), params)
                )
            }
            override fun onPlaybackResumption(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                // The saved music queue is never installed when the last playback was radio or
                // a podcast. Neither snapshot can be resolved synchronously, so build the item
                // on IO. A missing podcast episode is reported as a failed future.
                val kind = app.lastMediaKind()
                if (kind == LastMediaKind.PODCAST) {
                    val episodeId = app.lastPodcastEpisodeId()
                        ?: return unavailableSetMediaItems()
                    val future =
                        SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                    app.scope.launch(Dispatchers.IO) {
                        try {
                            val episode = app.podcasts.episodeById(episodeId)
                            if (episode == null) {
                                if (!future.isCancelled) {
                                    future.setException(
                                        UnsupportedOperationException(
                                            "No last podcast episode"
                                        )
                                    )
                                }
                            } else {
                                val item =
                                    podcastNativeMediaItem(
                                        episode,
                                        app.podcasts.show(episode.showId),
                                    )
                                val position = if (episode.played) 0L else episode.positionMs
                                if (!future.isCancelled) {
                                    future.set(
                                        MediaSession.MediaItemsWithStartPosition(
                                            listOf(item), 0, position,
                                        )
                                    )
                                }
                            }
                        } catch (error: CancellationException) {
                            future.cancel(true)
                            throw error
                        } catch (error: Exception) {
                            if (!future.isCancelled) future.setException(error)
                        }
                    }
                    return future
                }
                if (kind != LastMediaKind.RADIO) {
                    // Only the music path is left here. Return the player's real queue so the
                    // controller can resume it; an empty list would be applied and stop
                    // playback, so report a failed future instead. On a cold start the queue
                    // may still be restoring: wait for restore/start before reading the window.
                    val currentPlayer = session.player
                    val items =
                        (0 until currentPlayer.mediaItemCount).map(currentPlayer::getMediaItemAt)
                    val settling =
                        queue.isRestoring() || queue.hasPendingStart() || !app.isLibraryReady()
                    if (!settling) {
                        if (items.isEmpty()) return unavailableSetMediaItems()
                        return Futures.immediateFuture(
                            MediaSession.MediaItemsWithStartPosition(
                                items,
                                currentPlayer.currentMediaItemIndex,
                                currentPlayer.currentPosition,
                            )
                        )
                    }
                    val future =
                        SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                    app.scope.launch {
                        try {
                            val ready =
                                withTimeoutOrNull(AUTO_READY_TIMEOUT_MS) {
                                    app.awaitLibrary()
                                    queue.awaitReady()
                                }
                            if (ready == null) {
                                if (!future.isCancelled) {
                                    future.setException(
                                        UnsupportedOperationException(
                                            "Playback restore timed out"
                                        )
                                    )
                                }
                                return@launch
                            }
                            withContext(Dispatchers.Main.immediate) {
                                if (future.isCancelled) return@withContext
                                val resumed =
                                    (0 until currentPlayer.mediaItemCount)
                                        .map(currentPlayer::getMediaItemAt)
                                if (resumed.isEmpty()) {
                                    future.setException(
                                        UnsupportedOperationException(
                                            "No playable media items for this request"
                                        )
                                    )
                                } else {
                                    future.set(
                                        MediaSession.MediaItemsWithStartPosition(
                                            resumed,
                                            currentPlayer.currentMediaItemIndex,
                                            currentPlayer.currentPosition,
                                        )
                                    )
                                }
                            }
                        } catch (error: CancellationException) {
                            future.cancel(true)
                            throw error
                        } catch (error: Exception) {
                            if (!future.isCancelled) future.setException(error)
                        }
                    }
                    return future
                }
                val uuid = app.lastRadioUuid() ?: return unavailableSetMediaItems()
                val queueItems = expandedRadioQueueItems(uuid)
                val queueStartIndex =
                    queueItems
                        .indexOfFirst { it.mediaId == "${AutoLibrary.RADIO_PREFIX}$uuid" }
                        .coerceAtLeast(0)
                val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                app.scope.launch(Dispatchers.IO) {
                    try {
                        val built =
                            buildRadioPlaybackWindow(queueItems, queueStartIndex, 0L)
                        if (built == null) {
                            if (!future.isCancelled) {
                                future.setException(
                                    UnsupportedOperationException(
                                        "No playable last radio station"
                                    )
                                )
                            }
                        } else if (!future.isCancelled) {
                            future.set(
                                MediaSession.MediaItemsWithStartPosition(
                                    built.items,
                                    built.startIndex,
                                    built.startPositionMs,
                                )
                            )
                        }
                    } catch (error: CancellationException) {
                        future.cancel(true)
                        throw error
                    } catch (error: Exception) {
                        if (!future.isCancelled) future.setException(error)
                    }
                }
                return future
            }

            override fun onSetMediaItems(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: List<androidx.media3.common.MediaItem>,
                startIndex: Int,
                startPositionMs: Long,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val selectedIndex = if (startIndex in mediaItems.indices) startIndex else 0
                val recommendedPlaylist =
                    mediaItems.getOrNull(selectedIndex)
                        ?.mediaId
                        ?.takeIf { AutoRecommendations.isPlaylist(it) }
                if (recommendedPlaylist != null) {
                    return recommendedPlaylistSetMediaItems(recommendedPlaylist, player)
                }
                val selectedMediaId = mediaItems.getOrNull(selectedIndex)?.mediaId
                if (selectedMediaId != null &&
                    AutoPodcasts.isPodcastMediaId(selectedMediaId)
                ) {
                    return podcastSetMediaItems(
                        mediaItems,
                        selectedIndex,
                        startPositionMs,
                        player,
                    )
                }
                if (mediaItems.any { isRadioMediaId(it.mediaId) }) {
                    // Checkpoint the music position before the stream takes the engine.
                    if (mediaItems.any { it.mediaId.startsWith(AutoLibrary.RADIO_PREFIX) }) {
                        app.playback?.savePosition()
                    }
                    return radioSetMediaItems(mediaItems, selectedIndex, startPositionMs)
                }
                if (mediaItems.getOrNull(selectedIndex)?.isExternalStreamItem() == true) {
                    val external = mediaItems.map { item ->
                        if (item.isExternalStreamItem()) item.asExternalStreamItem() else item
                    }
                    return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(
                            external, selectedIndex, startPositionMs,
                        )
                    )
                }
                return musicSetMediaItems(mediaItems, selectedIndex, player)
            }

            override fun onAddMediaItems(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: List<androidx.media3.common.MediaItem>,
            ): ListenableFuture<List<androidx.media3.common.MediaItem>> {
                // Controller add/replace must not mutate the engine timeline behind
                // PlaybackQueue (which owns ids, mix provenance and crossfade windows). Music
                // items are rejected so radio/podcast resolution keeps its existing path while
                // library music changes have to go through onSetMediaItems/PlaybackQueue.
                if (mediaItems.any(::isMusicQueueItem)) {
                    return Futures.immediateFailedFuture(
                        UnsupportedOperationException(
                            "Music additions are managed by the library playback queue"
                        )
                    )
                }
                // Radio placeholders must be resolved and probed before Media3 ever sees a
                // stream URI. Returning the callback immediately keeps the main thread free.
                val future = SettableFuture.create<List<androidx.media3.common.MediaItem>>()
                app.scope.launch(Dispatchers.IO) {
                    try {
                        val resolved = resolveAddedMediaItems(mediaItems)
                        if (!future.isCancelled) future.set(resolved)
                    } catch (error: CancellationException) {
                        future.cancel(true)
                        throw error
                    } catch (error: Exception) {
                        if (!future.isCancelled) future.setException(error)
                    }
                }
                return future
            }
        }

        session = MediaLibrarySession.Builder(this, sessionPlayer, callback)
            .setId("MLibMediaLibrary")
            .setShowPlayButtonIfPlaybackIsSuppressed(false)
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            )
            .build()
        queue = PlaybackQueue(app, androidPlayer)
        (player as? CrossfadePlayer)?.nextCommandHandler = {
            queue.attemptQuickMixNext()
        }

        libraryObserver = app.scope.launch {
            app.library.state.collect {
                val state = app.library.state.value
                listOf(
                    AutoLibrary.ROOT,
                    AutoLibrary.HOME,
                    AutoLibrary.SUGGESTED,
                    AutoLibrary.LIBRARY,
                    AutoLibrary.RADIO,
                    AutoLibrary.RADIO_FAVORITES,
                    AutoLibrary.RADIO_RECENTS,
                    AutoLibrary.ALL_TRACKS,
                    AutoLibrary.PLAYLISTS,
                    AutoLibrary.ALBUMS,
                    AutoLibrary.ARTISTS,
                    AutoLibrary.FAVORITES,
                    AutoLibrary.OFFLINE,
                    AutoLibrary.RECENT,
                ).forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
                state.playlists.forEach {
                    session.notifyChildrenChanged(
                        "${AutoLibrary.PLAYLIST_PREFIX}${it.id}", Int.MAX_VALUE, null,
                    )
                }
                state.albums.forEach {
                    session.notifyChildrenChanged(
                        "${AutoLibrary.ALBUM_PREFIX}${it.id}", Int.MAX_VALUE, null,
                    )
                }
                state.tracks
                    .asSequence()
                    .map { it.artist }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(400)
                    .forEach {
                        session.notifyChildrenChanged(
                            "${AutoLibrary.ARTIST_PREFIX}$it", Int.MAX_VALUE, null,
                        )
                    }
            }
        }

        radioObserver = app.scope.launch {
            combine(app.radio.favorites, app.radio.recents) { _, _ -> Unit }.collect {
                listOf(
                    AutoLibrary.SUGGESTED,
                    AutoLibrary.RADIO,
                    AutoLibrary.RADIO_FAVORITES,
                    AutoLibrary.RADIO_RECENTS,
                ).forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
            }
        }

        podcastObserver = app.scope.launch {
            combine(
                app.podcasts.shows,
                app.podcasts.continueListening,
                app.podcasts.recent,
            ) { _, _, _ -> Unit }.collect {
                listOf(
                    AutoPodcasts.PODCASTS,
                    AutoPodcasts.PODCAST_CONTINUE,
                    AutoPodcasts.PODCAST_SUBSCRIPTIONS,
                    AutoPodcasts.PODCAST_RECENT,
                ).forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
            }
        }

        nowPlayingObserver = app.scope.launch {
            app.radio.nowPlaying.collect { now ->
                sessionPlayer.refresh()
                scheduleCompositeArtwork(now)
            }
        }

        app.radio.requestLogos(
            (app.radio.favorites.value + app.radio.recents.value)
                .distinctBy { it.uuid }
                .take(30)
        )
        logoObserver = app.scope.launch {
            RadioLogoRegistry.logos.collect {
                sessionPlayer.refresh()
                scheduleCompositeArtwork(app.radio.nowPlaying.value)
            }
        }
    }

    /**
     * Renders the radio composite off the main thread and refreshes the session once the
     * cached bytes (or a null fallback) are ready. A newer now-playing/logo transition
     * cancels the previous render.
     */
    private fun scheduleCompositeArtwork(now: RadioNowPlaying) {
        if (now.stationUuid.isBlank()) return
        val station = app.radio.station(now.stationUuid)
        compositeJob?.cancel()
        compositeJob = app.scope.launch {
            radioCompositeArtwork.compose(now, station)
            withContext(Dispatchers.Main.immediate) { sessionPlayer.refresh() }
        }
    }

    /**
     * Tracks the external radio item on the real playback engine. The stream itself is owned
     * by CrossfadePlayer/ExoPlayer; this listener only mirrors ICY metadata and station
     * transitions into [RadioRepository.nowPlaying] for the phone UI and the session wrapper.
     */
    private fun observeRadioPlayer(player: Player) {
        player.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(
                    item: androidx.media3.common.MediaItem?,
                    reason: Int,
                ) {
                    val uuid = item?.radioStationUuid()
                    if (radioFailoverInFlight && radioFailoverUuid != uuid) {
                        cancelRadioFailover()
                    }
                    if (uuid == null || uuid != radioReconnectUuid) {
                        resetRadioReconnect()
                    }
                    radioBufferConfig.radioMode = uuid != null
                    beginRadioItem(item)
                    ensurePodcastProgressWatcher(player, item)
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) {
                        resetRadioReconnect()
                        resetRadioFailoverCooldown()
                        beginRadioItem(player.currentMediaItem)
                        ensurePodcastProgressWatcher(player, player.currentMediaItem)
                    }
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (playWhenReady) return
                    val item = player.currentMediaItem ?: return
                    if (item.isExternalStreamItem() && item.radioStationUuid() != null) {
                        cancelRadioFailover()
                        resetRadioReconnect()
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        resetRadioReconnect()
                        resetRadioFailoverCooldown()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val item = player.currentMediaItem ?: return
                    val uuid = item.radioStationUuid() ?: return
                    if (!item.isExternalStreamItem()) return
                    android.util.Log.w(
                        "PlaybackService",
                        "radio player error code=${error.errorCode} " +
                            "name=${error.errorCodeName} uuid=$uuid",
                        error,
                    )
                    val failedUrl = currentRadioStreamUrl(player) ?: ""
                    val now = System.currentTimeMillis()
                    if (failedUrl != lastRadioPlayerErrorDiagnosticUrl ||
                        now - lastRadioPlayerErrorDiagnosticAtMs >=
                            RADIO_LOAD_ERROR_DIAGNOSTIC_THROTTLE_MS
                    ) {
                        lastRadioPlayerErrorDiagnosticUrl = failedUrl
                        lastRadioPlayerErrorDiagnosticAtMs = now
                        val stationName =
                            app.radio.station(uuid)?.name
                                ?: item.mediaMetadata.title?.toString().orEmpty()
                        app.radio.recordDiagnostic(
                            stationUuid = uuid,
                            stationName = stationName,
                            url = failedUrl,
                            event = RadioDiagnosticEvent.PLAYER_ERROR,
                            detail =
                                "state=${player.playbackState} playing=${player.isPlaying}",
                            errorCode = error.errorCodeName,
                        )
                    }
                    if (player.playWhenReady) {
                        if (failedUrl.isNotBlank()) {
                            requestRadioFailover(
                                player = player,
                                uuid = uuid,
                                failedUrl = failedUrl,
                                fatal = true,
                                reason = error.errorCodeName,
                            )
                        } else {
                            scheduleRadioReconnect(player, uuid)
                        }
                    }
                }

                // HLS stations do not carry ICY; their timed ID3 arrives as
                // TextInformationFrame. ICY can also race the item transition, so the title
                // is applied even when the now-playing state is still empty.
                override fun onMetadata(metadata: Metadata) {
                    val item = player.currentMediaItem ?: return
                    val uuid = item.radioStationUuid() ?: return
                    if (!item.isExternalStreamItem()) return
                    if (app.radio.nowPlaying.value.stationUuid != uuid) {
                        beginRadioItem(item)
                    }
                    var txxxStreamTitle = ""
                    var icyTitle = ""
                    var id3Title = ""
                    var id3Artist = ""
                    var sawIcy = false
                    var sawSongFrame = false
                    for (index in 0 until metadata.length()) {
                        when (val entry = metadata.get(index)) {
                            is IcyInfo -> {
                                sawIcy = true
                                val text = icyText(entry)
                                if (text.isNotBlank()) icyTitle = text
                            }
                            is TextInformationFrame -> {
                                val value = entry.values.firstOrNull()?.trim().orEmpty()
                                when (entry.id) {
                                    "TXXX" ->
                                        when {
                                            entry.description.equals(
                                                "StreamTitle",
                                                ignoreCase = true,
                                            ) -> {
                                                sawSongFrame = true
                                                if (value.isNotBlank()) {
                                                    txxxStreamTitle = value
                                                }
                                            }
                                            entry.description.equals(
                                                "title",
                                                ignoreCase = true,
                                            ) ||
                                                entry.description.equals(
                                                    "songtitle",
                                                    ignoreCase = true,
                                                ) ||
                                                entry.description.equals(
                                                    "nowplaying",
                                                    ignoreCase = true,
                                                ) ||
                                                entry.description.equals(
                                                    "now_playing",
                                                    ignoreCase = true,
                                                ) -> {
                                                sawSongFrame = true
                                                if (value.isNotBlank()) id3Title = value
                                            }
                                            entry.description.equals(
                                                "artist",
                                                ignoreCase = true,
                                            ) -> {
                                                sawSongFrame = true
                                                if (value.isNotBlank()) id3Artist = value
                                            }
                                        }
                                    "TIT2", "TT2" -> {
                                        sawSongFrame = true
                                        if (value.isNotBlank()) id3Title = value
                                    }
                                    "TPE1", "TP1" -> {
                                        sawSongFrame = true
                                        if (value.isNotBlank()) id3Artist = value
                                    }
                                }
                            }
                        }
                    }
                    val title =
                        when {
                            txxxStreamTitle.isNotBlank() -> txxxStreamTitle
                            icyTitle.isNotBlank() -> icyTitle
                            id3Title.isNotBlank() && id3Artist.isNotBlank() ->
                                "$id3Artist - $id3Title"
                            id3Title.isNotBlank() -> id3Title
                            else -> ""
                        }
                    if (title.isBlank()) {
                        // A metadata event that carries ICY/song frames but no usable song
                        // (ad, slogan, empty StreamTitle) must drop the stale singer/song so
                        // the UI falls back to the station name. HLS timestamp-only events
                        // carry neither and leave the current song untouched.
                        if (sawIcy || sawSongFrame) app.radio.clearNowPlayingSong(uuid)
                        return
                    }
                    app.radio.updateNowPlayingTitle(title, uuid)
                }
            }
        )
    }

    /**
     * Reads an ICY entry as text. Media3's [IcyInfo.title] is null for nonstandard metadata,
     * so the raw block is decoded as UTF-8 and retried as ISO-8859-1 when it is invalid.
     */
    private fun icyText(entry: IcyInfo): String {
        entry.title?.trim()?.takeIf(String::isNotBlank)?.let { return it }
        var text = entry.rawMetadata.decodeToString(throwOnInvalidSequence = false)
            .trimEnd('\u0000')
        if (text.contains('\uFFFD')) {
            text = entry.rawMetadata.toString(Charsets.ISO_8859_1).trimEnd('\u0000')
        }
        return text.trim()
    }

    private fun ensurePodcastProgressWatcher(
        player: Player,
        item: androidx.media3.common.MediaItem?,
    ) {
        if (!player.isPlaying) return
        val mediaId = item?.mediaId ?: return
        val episodeId = podcastEpisodeIdOf(mediaId) ?: return
        app.ensurePodcastProgressWatcher(episodeId)
    }

    private fun beginRadioItem(item: androidx.media3.common.MediaItem?) {
        val uuid = item?.radioStationUuid()
        if (uuid == null || item.isExternalStreamItem().not()) {
            app.radio.clearNowPlaying()
            return
        }
        if (app.radio.nowPlaying.value.stationUuid == uuid) return
        val station = app.radio.station(uuid)
        station?.let { app.radio.requestLogo(it) }
        app.radio.beginNowPlaying(
            stationUuid = uuid,
            stationName = station?.name ?: item.mediaMetadata.title?.toString().orEmpty(),
        )
    }

    private fun resetRadioReconnect() {
        radioReconnectJob?.cancel()
        radioReconnectJob = null
        radioReconnectAttempt = 0
        radioReconnectUuid = null
    }

    private fun resetRadioFailoverCooldown() {
        lastRadioFailoverAttemptAtMs = 0L
        lastRadioLoadErrorDiagnosticUrl = null
        lastRadioLoadErrorDiagnosticAtMs = 0L
        lastRadioPlayerErrorDiagnosticUrl = null
        lastRadioPlayerErrorDiagnosticAtMs = 0L
    }

    private fun cancelRadioFailover() {
        radioFailoverGeneration += 1
        radioFailoverJob?.cancel()
        radioFailoverJob = null
        radioFailoverInFlight = false
        radioFailoverUuid = null
    }

    /** Current external stream URL; main thread only, matching Media3 access rules. */
    private fun currentRadioStreamUrl(player: Player): String? =
        player.currentMediaItem
            ?.localConfiguration
            ?.uri
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun isRadioPlaybackStalled(player: Player): Boolean =
        !player.isPlaying || player.playbackState != Player.STATE_READY

    private fun handleRadioLoadError(
        player: Player,
        errorCount: Int,
        error: Throwable?,
    ) {
        val item = player.currentMediaItem ?: return
        if (!item.isExternalStreamItem()) return
        val uuid = item.radioStationUuid() ?: return
        if (!player.playWhenReady) return
        val failedUrl = currentRadioStreamUrl(player) ?: return
        // A healthy stream playing from its buffer must never be replaced.
        if (!isRadioPlaybackStalled(player)) return
        val now = System.currentTimeMillis()
        if (failedUrl != lastRadioLoadErrorDiagnosticUrl ||
            now - lastRadioLoadErrorDiagnosticAtMs >=
                RADIO_LOAD_ERROR_DIAGNOSTIC_THROTTLE_MS
        ) {
            lastRadioLoadErrorDiagnosticUrl = failedUrl
            lastRadioLoadErrorDiagnosticAtMs = now
            val stationName =
                app.radio.station(uuid)?.name
                    ?: item.mediaMetadata.title?.toString().orEmpty()
            app.radio.recordDiagnostic(
                stationUuid = uuid,
                stationName = stationName,
                url = failedUrl,
                event = RadioDiagnosticEvent.LOAD_ERROR,
                detail = "stalled count=$errorCount",
                errorCode = error?.javaClass?.simpleName ?: error?.javaClass?.name,
            )
        }
        requestRadioFailover(
            player = player,
            uuid = uuid,
            failedUrl = failedUrl,
            fatal = false,
            reason = error?.javaClass?.simpleName ?: error?.javaClass?.name ?: "stalled",
        )
    }

    private fun requestRadioFailover(
        player: Player,
        uuid: String,
        failedUrl: String,
        fatal: Boolean,
        reason: String? = null,
    ) {
        val now = System.currentTimeMillis()
        if (radioFailoverInFlight) {
            if (!fatal) return
            scheduleRadioReconnect(player, uuid)
            return
        }
        if (now - lastRadioFailoverAttemptAtMs < RADIO_FAILOVER_THROTTLE_MS) {
            if (fatal) scheduleRadioReconnect(player, uuid)
            return
        }
        lastRadioFailoverAttemptAtMs = now
        radioFailoverInFlight = true
        radioFailoverUuid = uuid
        val generation = ++radioFailoverGeneration
        radioFailoverJob = app.scope.launch {
            val next =
                try {
                    withContext(Dispatchers.IO) {
                        app.radio.markRadioEndpointFailed(uuid, failedUrl, reason)
                        val station = app.radio.station(uuid) ?: return@withContext null
                        app.radio.nextPlaybackEndpoint(station, failedUrl)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
            withContext(Dispatchers.Main.immediate) {
                if (generation != radioFailoverGeneration) return@withContext
                radioFailoverInFlight = false
                radioFailoverJob = null
                radioFailoverUuid = null
                val item = player.currentMediaItem
                val sameStationAndUrl =
                    item != null &&
                        item.isExternalStreamItem() &&
                        item.radioStationUuid() == uuid &&
                        currentRadioStreamUrl(player) == failedUrl &&
                        player.playWhenReady
                if (!sameStationAndUrl) return@withContext
                val replaced =
                    if (next != null) {
                        androidPlayer.replaceExternalStream(
                            next.urlResolved,
                            if (next.hls) EXTERNAL_HLS_MIME_TYPE else null,
                            true,
                        )
                    } else {
                        false
                    }
                if (next != null && replaced) {
                    if (generation != radioFailoverGeneration) return@withContext
                    val stationName =
                        app.radio.station(uuid)?.name
                            ?: item?.mediaMetadata?.title?.toString().orEmpty()
                    app.radio.recordDiagnostic(
                        stationUuid = uuid,
                        stationName = stationName,
                        url = next.urlResolved,
                        event = DIAGNOSTIC_FAILOVER_APPLIED,
                        detail = "from=$failedUrl fatal=$fatal",
                    )
                    resetRadioReconnect()
                } else if (fatal) {
                    scheduleRadioReconnect(player, uuid)
                }
            }
        }
    }

    private fun isCurrentExternalRadioItem(player: Player, uuid: String): Boolean {
        val item = player.currentMediaItem ?: return false
        return item.isExternalStreamItem() && item.radioStationUuid() == uuid
    }

    private fun scheduleRadioReconnect(player: Player, uuid: String) {
        radioReconnectJob?.cancel()
        radioReconnectUuid = uuid
        radioReconnectAttempt += 1
        val attempt = radioReconnectAttempt
        val delayMs = radioReconnectDelayMs(attempt)
        android.util.Log.d(
            "PlaybackService",
            "radio reconnect scheduled attempt=$attempt uuid=$uuid delayMs=$delayMs",
        )
        radioReconnectJob = app.scope.launch {
            delay(delayMs)
            withContext(Dispatchers.Main.immediate) {
                if (!player.playWhenReady || !isCurrentExternalRadioItem(player, uuid)) {
                    radioReconnectJob = null
                    return@withContext
                }
                radioReconnectJob = null
                player.prepare()
                player.play()
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val item = sessionPlayer.currentMediaItem
        if (
            isPlaybackOngoing() &&
                item?.radioStationUuid() != null &&
                sessionPlayer.playWhenReady
        ) {
            android.util.Log.d(
                "PlaybackService",
                "keeping radio playback alive after task removal",
            )
            return
        }
        super.onTaskRemoved(rootIntent)
    }

    /** Builds the dual-engine composite, retrying transient failures once. */
    private fun buildCrossfadePlayer(): CrossfadePlayer? {
        repeat(2) { attempt ->
            val built = buildCrossfadePlayerOnce()
            if (built != null) return built
            android.util.Log.w(
                "PlaybackService",
                "crossfade composite build failed attempt=${attempt + 1}",
            )
        }
        android.util.Log.w(
            "PlaybackService",
            "crossfade composite unavailable; using single engine for this service",
        )
        return null
    }

    /** One ExoPlayer plus the GainAudioProcessor instance wired into its audio sink chain. */
    private data class BuiltEngine(
        val player: ExoPlayer,
        val gainProcessor: GainAudioProcessor,
    )

    /** Builds the dual-engine composite; returns null so the caller keeps normal playback. */
    private fun buildCrossfadePlayerOnce(): CrossfadePlayer? {
        val engineA = runCatching { buildEngine(handleAudioFocus = true) }.getOrNull() ?: return null
        val engineB =
            runCatching { buildEngine(handleAudioFocus = false) }.getOrElse {
                engineA.player.release()
                return null
            }
        return runCatching {
                CrossfadePlayer(
                    engineA.player,
                    engineB.player,
                    CrossfadeText(
                        label = { outgoing, incoming ->
                            val mode = crossfadeMetadataMode(active = true)
                            tr(checkNotNull(mode.labelRes()), outgoing, incoming)
                        },
                        badge = {
                            val mode = crossfadeMetadataMode(active = true)
                            tr(checkNotNull(mode.badgeRes()))
                        },
                        modeLabel = { mode, outgoing, incoming ->
                            tr(checkNotNull(mode.labelRes()), outgoing, incoming)
                        },
                        modeBadge = { mode -> tr(checkNotNull(mode.badgeRes())) },
                    ),
                    gainProcessorA = engineA.gainProcessor,
                    gainProcessorB = engineB.gainProcessor,
                ).also { composite ->
                    // The full player/mini-player and the notification/Auto metadata share this.
                    composite.setUiStateListener { state -> app.crossfadeState.value = state }
                }
            }
            .onFailure {
                android.util.Log.w("PlaybackService", "crossfade composite unavailable", it)
                runCatching { engineA.player.release() }
                runCatching { engineB.player.release() }
            }
            .getOrNull()
    }

    /** Shared engine builder so both true-crossfade engines use the same sources/buffering. */
    private fun buildEngine(handleAudioFocus: Boolean): BuiltEngine {
        val telegramSource = DataSource.Factory { TelegramDataSource(app) }
        val httpSource =
            DefaultHttpDataSource.Factory()
                .setUserAgent(RADIO_USER_AGENT)
                .setConnectTimeoutMs(8_000)
                .setReadTimeoutMs(15_000)
                .setAllowCrossProtocolRedirects(true)
                // ProgressiveMediaSource already requests this per DataSpec; setting it on the
                // HTTP factory keeps the ICY handshake explicit for routed radio streams.
                .setDefaultRequestProperties(mapOf("Icy-MetaData" to "1"))
        val gainProcessor = GainAudioProcessor()
        val player =
            ExoPlayer.Builder(this, GainRenderersFactory(this, gainProcessor))
                .setLoadControl(RadioAwareLoadControl(radioBufferConfig))
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(
                        RoutingDataSourceFactory(telegramSource, httpSource)
                    ).setLoadErrorHandlingPolicy(
                        RadioAwareLoadErrorHandlingPolicy(radioBufferConfig)
                    )
                )
                .setAudioAttributes(
                    androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                        .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    handleAudioFocus,
                )
                .setHandleAudioBecomingNoisy(handleAudioFocus)
                .setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
                .build()
        return BuiltEngine(player, gainProcessor)
    }

    /**
     * Returning an empty list here would be applied with Player.setMediaItems() and would stop
     * playback. A failed future instead surfaces SessionError.ERROR_NOT_SUPPORTED to the
     * controller (Media3 1.8.0 MediaSessionStub maps failures to a recoverable SessionResult)
     * and never touches the current player queue.
     */
    private fun unavailableSetMediaItems():
        ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        Futures.immediateFailedFuture<MediaSession.MediaItemsWithStartPosition>(
            UnsupportedOperationException("No playable media items for this request")
        )

    private fun forwardFuture(
        delegate: ListenableFuture<MediaSession.MediaItemsWithStartPosition>,
        target: SettableFuture<MediaSession.MediaItemsWithStartPosition>,
    ) {
        target.addListener(
            { if (target.isCancelled) delegate.cancel(true) },
            Executor { it.run() },
        )
        delegate.addListener(
            {
                if (target.isCancelled) return@addListener
                if (delegate.isCancelled) {
                    target.cancel(true)
                    return@addListener
                }
                try {
                    target.set(Futures.getDone(delegate))
                } catch (error: ExecutionException) {
                    target.setException(error.cause ?: error)
                } catch (error: Exception) {
                    target.setException(error)
                }
            },
            Executor { it.run() },
        )
    }

    /** Cancels coroutine work when the caller cancels the returned Media3 future. */
    private fun cancelCoroutineWhenFutureCancelled(
        future: ListenableFuture<*>,
        job: Job,
    ) {
        future.addListener(
            { if (future.isCancelled) job.cancel() },
            Executor { it.run() },
        )
    }

    private fun installedWindow(
        player: Player,
        expectedMediaId: String,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (player.currentMediaItem?.mediaId != expectedMediaId) {
            return unavailableSetMediaItems()
        }
        val window = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        return Futures.immediateFuture(
            MediaSession.MediaItemsWithStartPosition(
                window,
                player.currentMediaItemIndex,
                player.currentPosition,
            )
        )
    }

    /**
     * A cold Android Auto start can arrive while PlaybackQueue is still restoring or while a
     * deferred start is queued behind restore. Wait for that install before returning the
     * player's real window instead of failing early.
     */
    private fun queueWindowFuture(
        player: Player,
        expectedMediaId: String,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (!queue.isRestoring() && !queue.hasPendingStart()) {
            return installedWindow(player, expectedMediaId)
        }
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val job =
            app.scope.launch {
                try {
                    val ready = withTimeoutOrNull(AUTO_READY_TIMEOUT_MS) { queue.awaitReady() }
                    if (ready == null) {
                        if (!future.isCancelled) {
                            future.setException(
                                UnsupportedOperationException("Playback start timed out")
                            )
                        }
                        return@launch
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (future.isCancelled) return@withContext
                        if (player.currentMediaItem?.mediaId != expectedMediaId) {
                            future.setException(
                                UnsupportedOperationException(
                                    "No playable media items for this request"
                                )
                            )
                            return@withContext
                        }
                        val window = (0 until player.mediaItemCount).map(player::getMediaItemAt)
                        future.set(
                            MediaSession.MediaItemsWithStartPosition(
                                window,
                                player.currentMediaItemIndex,
                                player.currentPosition,
                            )
                        )
                    }
                } catch (error: CancellationException) {
                    future.cancel(true)
                    throw error
                } catch (error: Exception) {
                    if (!future.isCancelled) future.setException(error)
                }
            }
        cancelCoroutineWhenFutureCancelled(future, job)
        return future
    }

    private fun musicSetMediaItems(
        mediaItems: List<androidx.media3.common.MediaItem>,
        selectedIndex: Int,
        player: Player,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (!app.isLibraryReady()) {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            val job =
                app.scope.launch {
                    try {
                        val ready =
                            withTimeoutOrNull(AUTO_READY_TIMEOUT_MS) { app.awaitLibrary() }
                        if (ready == null) {
                            if (!future.isCancelled) {
                                future.setException(
                                    UnsupportedOperationException("Library load timed out")
                                )
                            }
                            return@launch
                        }
                        withContext(Dispatchers.Main.immediate) {
                            if (future.isCancelled) return@withContext
                            forwardFuture(
                                startMusicMediaItems(mediaItems, selectedIndex, player),
                                future,
                            )
                        }
                    } catch (error: CancellationException) {
                        future.cancel(true)
                        throw error
                    } catch (error: Exception) {
                        if (!future.isCancelled) future.setException(error)
                    }
                }
            cancelCoroutineWhenFutureCancelled(future, job)
            return future
        }
        return startMusicMediaItems(mediaItems, selectedIndex, player)
    }

    private fun startMusicMediaItems(
        mediaItems: List<androidx.media3.common.MediaItem>,
        selectedIndex: Int,
        player: Player,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val recommendedPlaylist =
            mediaItems.getOrNull(selectedIndex)
                ?.mediaId
                ?.takeIf { AutoRecommendations.isPlaylist(it) }
        if (recommendedPlaylist != null) {
            return recommendedPlaylistSetMediaItems(recommendedPlaylist, player)
        }
        val requested = playableTracks(mediaItems)
        val collection =
            if (requested.isEmpty() && mediaItems.size == 1) {
                collectionTracks(mediaItems[0])
            } else {
                emptyList()
            }
        if (requested.isEmpty() && collection.isEmpty()) return unavailableSetMediaItems()
        val state = app.library.state.value
        val libraryReady = app.isLibraryReady()
        val playbackItems =
            mediaItems.map { item ->
                AutoPlaybackItem(item.mediaId, item.sourcePlaylistIdExtra())
            }
        val selectedMediaId = mediaItems.getOrNull(selectedIndex)?.mediaId
        val tracks: List<Track>
        val selected: Track
        val index: Int
        val sourcePlaylistId: Long?
        if (collection.isNotEmpty()) {
            // Android Auto can ask to play a browsable collection as a whole.
            tracks = collection
            index = 0
            selected = tracks[0]
            sourcePlaylistId =
                AutoPlaybackProvenance.resolveSourcePlaylistId(
                    selectedMediaId = selectedMediaId,
                    items = playbackItems,
                    trackIds = collection.map { it.id },
                    state = state,
                    libraryReady = libraryReady,
                )
        } else {
            val requestedIndex = if (selectedIndex in requested.indices) selectedIndex else 0
            selected = requested[requestedIndex]
            val selectedContext =
                if (mediaItems.size == 1) browseContexts.latestContaining(selected.id)
                else null
            // Android Auto selects one track from the list it is showing. Rebuild the
            // queue from that visible list so the car gets previous/next and autoplay
            // instead of a one-item timeline. Multi-item requests are left untouched.
            val surrounding =
                if (mediaItems.size == 1) {
                    browseQueueContaining(selectedContext, selected.id)
                } else {
                    emptyList()
                }
            tracks = surrounding.ifEmpty { requested }
            index = tracks.indexOfFirst { it.id == selected.id }.coerceAtLeast(0)
            val requestedIds = requested.map { it.id }
            val context =
                when {
                    mediaItems.size == 1 -> selectedContext
                    mediaItems.size > 1 ->
                        browseContexts.latestContainingAll(requestedIds)
                    else -> null
                }
            sourcePlaylistId =
                AutoPlaybackProvenance.resolveSourcePlaylistId(
                    selectedMediaId = selectedMediaId,
                    items = playbackItems,
                    trackIds = requestedIds,
                    contextPlaylistId = context?.playlistId,
                    state = state,
                    libraryReady = libraryReady,
                )
        }
        // Every Android Auto music start is a transient ordered, repeat-off start so the
        // phone's persisted repeat-one/shuffle cannot suppress car transitions. PlaybackQueue
        // owns ordering, persistence, resume and listening history.
        val mode = autoMusicStartMode()
        val accepted =
            queue.startAndReport(
                tracks,
                index,
                order = mode.order,
                repeat = mode.repeat,
                persistMode = false,
                sourcePlaylistId = sourcePlaylistId,
            )
        if (!accepted) return unavailableSetMediaItems()
        // Media3 applies whatever this future returns with Player.setMediaItems(). An
        // empty list would clear the window PlaybackQueue just installed, which is why
        // "play" from Android Auto did nothing. Return that same window instead.
        return queueWindowFuture(player, selected.id)
    }

    private fun isMusicQueueItem(item: androidx.media3.common.MediaItem): Boolean =
        !AutoPodcasts.isPodcastMediaId(item.mediaId) &&
            !isRadioMediaId(item.mediaId) &&
            !AutoRecommendations.isRadio(item.mediaId) &&
            !item.isExternalStreamItem()

    private fun isRadioCollectionId(id: String): Boolean =
        id == AutoLibrary.RADIO_FAVORITES || id == AutoLibrary.RADIO_RECENTS

    private fun isRadioMediaId(id: String): Boolean =
        isRadioCollectionId(id) || id.startsWith(AutoLibrary.RADIO_PREFIX)

    private suspend fun radioMediaItemForId(
        mediaId: String,
    ): androidx.media3.common.MediaItem? {
        val station =
            app.radio.station(mediaId.removePrefix(AutoLibrary.RADIO_PREFIX))
                ?: return null
        val resolved = app.radio.resolvePlayable(station) ?: return null
        return radioMediaItem(resolved)
    }

    private fun radioMediaItem(station: RadioStation): androidx.media3.common.MediaItem? {
        // Never expose an OPML/Tune.ashx placeholder (or a plain HTTP URL) to ExoPlayer.
        if (!station.isHttpsPlayable || station.isTuneInPlaceholder) return null
        val artwork = station.logoUrl.takeIf(String::isNotBlank)
        return radioNativeMediaItem(
            uri = station.urlResolved,
            title = station.name,
            artist = station.tags.ifBlank { null },
            artworkUri = artwork,
            mimeType = if (station.hls) EXTERNAL_HLS_MIME_TYPE else null,
            isLive = true,
            mediaId = "${AutoLibrary.RADIO_PREFIX}${station.uuid}",
        )
    }

    /**
     * Builds the synthetic queue leaves for a single selected station. The surrounding order
     * is the persisted HTTPS-playable favourites order, falling back to recents when the
     * selected station is not a favourite.
     */
    private fun expandedRadioQueueItems(
        selectedUuid: String,
    ): List<androidx.media3.common.MediaItem> {
        val favoriteUuids =
            app.radio.favorites.value
                .filter { it.isHttpsPlayable }
                .map { it.uuid }
        val recentUuids =
            app.radio.recents.value
                .filter { it.isHttpsPlayable }
                .map { it.uuid }
        val queueUuids =
            radioQueueUuids(
                selectedUuid = selectedUuid,
                suppliedUuids = listOf(selectedUuid),
                favoriteUuids = favoriteUuids,
                recentUuids = recentUuids,
            )
        return queueUuids.map { uuid ->
            androidx.media3.common.MediaItem.Builder()
                .setMediaId("${AutoLibrary.RADIO_PREFIX}$uuid")
                .build()
        }
    }

    private fun onExternalRadioItemChanged(item: androidx.media3.common.MediaItem) {
        val uuid = item.radioStationUuid() ?: return
        if (!item.isExternalStreamItem()) return
        radioBufferConfig.radioMode = true
        val station = app.radio.station(uuid)
        if (station != null) {
            app.radio.beginNowPlaying(uuid, station.name)
            app.scope.launch(Dispatchers.IO) { app.radio.recordPlayed(station) }
        } else {
            app.radio.beginNowPlaying(
                uuid,
                item.mediaMetadata.title?.toString().orEmpty(),
            )
        }
    }

    /** Pages a synchronously built podcast list (continue, subscriptions, recent). */
    private fun podcastChildren(
        nodes: List<AutoNode>,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<androidx.media3.common.MediaItem>>> {
        val pageItems = pageMediaItems(nodes, page, pageSize)
        return Futures.immediateFuture(
            LibraryResult.ofItemList(ImmutableList.copyOf(pageItems), params)
        )
    }

    /**
     * Loads one show's episodes on IO. The show row supplies the artwork/artist for every
     * episode node; a removed show or an empty feed yields an empty item list, never a crash.
     */
    private fun podcastShowChildren(
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<androidx.media3.common.MediaItem>>> {
        val showId = AutoPodcasts.podcastShowIdOf(parentId)
        if (showId == null) {
            return Futures.immediateFuture(
                LibraryResult.ofItemList(
                    ImmutableList.copyOf(emptyList<androidx.media3.common.MediaItem>()),
                    params,
                )
            )
        }
        val future =
            SettableFuture.create<LibraryResult<ImmutableList<androidx.media3.common.MediaItem>>>()
        app.scope.launch(Dispatchers.IO) {
            try {
                val before = app.podcasts.episodes(showId).value
                val episodes = app.podcasts.loadEpisodes(showId)
                val show = app.podcasts.show(showId)
                val nodes =
                    if (show == null) {
                        emptyList()
                    } else {
                        AutoPodcasts.podcastEpisodeNodes(
                            episodes,
                            mapOf(show.id to show),
                        )
                    }
                // Only announce a real change so the host does not re-request the same list.
                if (before != episodes) {
                    withContext(Dispatchers.Main.immediate) {
                        session.notifyChildrenChanged(parentId, Int.MAX_VALUE, null)
                    }
                }
                if (!future.isCancelled) {
                    future.set(
                        LibraryResult.ofItemList(
                            ImmutableList.copyOf(pageMediaItems(nodes, page, pageSize)),
                            params,
                        )
                    )
                }
            } catch (error: CancellationException) {
                future.cancel(true)
                throw error
            } catch (error: Exception) {
                if (!future.isCancelled) future.setException(error)
            }
        }
        return future
    }

    private data class ResolvedPodcast(
        val show: PodcastShow,
        val episode: PodcastEpisode,
    )

    private suspend fun podcastEpisodeForId(mediaId: String): PodcastEpisode? {
        val episodeId = podcastEpisodeIdOf(mediaId) ?: return null
        return app.podcasts.episodeById(episodeId) ?: app.podcasts.episode(episodeId)
    }

    private fun podcastShowFor(episode: PodcastEpisode): PodcastShow =
        app.podcasts.show(episode.showId) ?: minimalPodcastShow(episode.showId)

    private fun minimalPodcastShow(showId: String): PodcastShow =
        PodcastShow(id = showId, feedUrl = "", title = "")

    /**
     * Resolves an episode leaf directly, or the first playable episode of a show folder. A show
     * with no playable episode resolves to null so the caller can report unavailable playback.
     */
    private suspend fun resolvePodcastSelection(mediaId: String): ResolvedPodcast? {
        val episodeId = podcastEpisodeIdOf(mediaId)
        if (episodeId != null) {
            val episode =
                app.podcasts.episodeById(episodeId)
                    ?: app.podcasts.episode(episodeId)
                    ?: return null
            return ResolvedPodcast(podcastShowFor(episode), episode)
        }
        val showId = AutoPodcasts.podcastShowIdOf(mediaId) ?: return null
        val episodes = app.podcasts.loadEpisodes(showId)
        val episode =
            episodes.firstOrNull(::podcastAudioPlayable)
                ?: episodes.firstOrNull()
                ?: return null
        if (!podcastAudioPlayable(episode)) return null
        val show = app.podcasts.show(showId) ?: minimalPodcastShow(showId)
        return ResolvedPodcast(show, episode)
    }

    /**
     * Starts a single podcast episode without installing the saved music queue. Resolution runs
     * on IO; [app.playPodcastEpisode] itself marshals the engine start to Main, rejects HTTP and
     * starts the progress watcher. On success the player's actual window is returned to the host.
     */
    private fun podcastSetMediaItems(
        mediaItems: List<androidx.media3.common.MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        player: Player,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val selected = mediaItems.getOrNull(startIndex) ?: return unavailableSetMediaItems()
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        app.scope.launch(Dispatchers.IO) {
            try {
                val resolved = resolvePodcastSelection(selected.mediaId)
                if (resolved == null) {
                    if (!future.isCancelled) {
                        future.setException(
                            UnsupportedOperationException("No playable podcast episode")
                        )
                    }
                    return@launch
                }
                val start =
                    if (startPositionMs >= 0) startPositionMs else resolved.episode.positionMs
                val started =
                    app.playPodcastEpisode(
                        resolved.show,
                        resolved.episode,
                        startPositionMs = start,
                    )
                if (!started) {
                    if (!future.isCancelled) {
                        future.setException(
                            UnsupportedOperationException("Podcast playback failed")
                        )
                    }
                    return@launch
                }
                val window =
                    withContext(Dispatchers.Main.immediate) {
                        MediaSession.MediaItemsWithStartPosition(
                            (0 until player.mediaItemCount).map(player::getMediaItemAt),
                            player.currentMediaItemIndex,
                            player.currentPosition,
                        )
                    }
                if (!future.isCancelled) future.set(window)
            } catch (error: CancellationException) {
                future.cancel(true)
                throw error
            } catch (error: Exception) {
                if (!future.isCancelled) future.setException(error)
            }
        }
        return future
    }

    /** Resolves every radio leaf in an add request, preserving order and skipping failures. */
    private suspend fun resolveAddedMediaItems(
        mediaItems: List<androidx.media3.common.MediaItem>,
    ): List<androidx.media3.common.MediaItem> =
        mediaItems.flatMap { item ->
            when {
                // A recommended playlist is a playable leaf that expands to its tracks in
                // stored order; it is never browsable in the car.
                AutoRecommendations.isPlaylist(item.mediaId) ->
                    AutoRecommendations.playlistTracks(
                        item.mediaId,
                        app.library.state.value,
                    ).map { track ->
                        trackMediaItem(
                            track,
                            AutoRecommendations.playlistId(item.mediaId),
                        )
                    }
                AutoPodcasts.isPodcastEpisode(item.mediaId) -> {
                    val episode =
                        podcastEpisodeForId(item.mediaId)
                            ?: throw UnsupportedOperationException(
                                "Unknown podcast episode"
                            )
                    listOf(podcastNativeMediaItem(episode, podcastShowFor(episode)))
                }
                AutoPodcasts.isPodcastShow(item.mediaId) -> {
                    val showId =
                        AutoPodcasts.podcastShowIdOf(item.mediaId)
                            ?: throw UnsupportedOperationException("Unknown podcast show")
                    val episodes = app.podcasts.loadEpisodes(showId)
                    val playable = episodes.filter(::podcastAudioPlayable)
                    if (playable.isEmpty()) {
                        throw UnsupportedOperationException("No playable podcast episode")
                    }
                    val show = app.podcasts.show(showId) ?: minimalPodcastShow(showId)
                    playable.map { podcastNativeMediaItem(it, show) }
                }
                // Collections are browsable folders; only station leaves resolve.
                isRadioCollectionId(item.mediaId) -> emptyList()
                item.mediaId.startsWith(AutoLibrary.RADIO_PREFIX) ->
                    listOfNotNull(radioMediaItemForId(item.mediaId))
                item.isExternalStreamItem() -> listOf(item.asExternalStreamItem())
                else -> {
                    // Play-all may add a playable collection node directly.
                    val collection = collectionTracks(item)
                    if (collection.isNotEmpty()) {
                        val sourcePlaylistId =
                            item.sourcePlaylistIdExtra()
                                ?: AutoPlaybackProvenance.playlistIdFromMediaId(item.mediaId)
                        collection.map { trackMediaItem(it, sourcePlaylistId) }
                    } else {
                        listOfNotNull(playableMediaItem(item))
                    }
                }
            }
        }

    /**
     * Builds a playable, non-browsable recommendation leaf. Playlists stay playable so the
     * car starts them; only their expansion in onSetMediaItems/onAddMediaItems exposes tracks.
     */
    private fun recommendationMediaItem(
        item: RecommendationItem,
        artworkBudget: AutoLibrary.ArtworkBudget,
    ): androidx.media3.common.MediaItem? {
        val node = AutoRecommendations.node(item) ?: return null
        val subtitle = node.artist.takeIf { it.isNotBlank() }
        val metadata =
            MediaMetadata.Builder()
                .setTitle(node.title)
                .setArtist(subtitle)
                .setSubtitle(subtitle)
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .setMediaType(
                    when (item.kind) {
                        RecommendationKind.PLAYLIST -> MediaMetadata.MEDIA_TYPE_PLAYLIST
                        RecommendationKind.RADIO -> MediaMetadata.MEDIA_TYPE_RADIO_STATION
                        else -> MediaMetadata.MEDIA_TYPE_MUSIC
                    }
                )
        val artworkUri = safeRecommendationArtworkUri(node.artworkUrl)
        when {
            artworkUri != null -> metadata.setArtworkUri(artworkUri)
            else -> artworkBudget.take(node.artworkData)?.let { data ->
                metadata.setArtworkData(data)
            }
        }
        return applySourcePlaylistId(
                androidx.media3.common.MediaItem.Builder()
                    .setMediaId(node.id)
                    .setMediaMetadata(metadata.build()),
                AutoRecommendations.playlistId(item.mediaId),
            )
            .build()
    }

    private fun trackMediaItem(
        track: Track,
        sourcePlaylistId: Long? = null,
    ): androidx.media3.common.MediaItem {
        val album = app.library.state.value.albumTitleByTrack[track.id]
        return applySourcePlaylistId(
                androidx.media3.common.MediaItem.Builder()
                    .setMediaId("${AutoLibrary.TRACK_PREFIX}${track.id}")
                    .setUri(Uri.parse("mlib://track/${Uri.encode(track.id)}"))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(track.title)
                            .setArtist(track.artist.takeIf { it.isNotBlank() })
                            .apply { album?.let { setAlbumTitle(it) } }
                            .setIsPlayable(true)
                            .setIsBrowsable(false)
                            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                            .build()
                    ),
                sourcePlaylistId,
            )
            .build()
    }

    /**
     * Starts a recommended playlist from its first track in stored order. PlaybackQueue
     * installs the real timeline with its own bare track ids, so the future must return that
     * exact window instead of rebuilding `track:<id>` items over it. Rebuilding would desync
     * gain/resume/window bookkeeping on the very first transition.
     */
    private fun recommendedPlaylistSetMediaItems(
        mediaId: String,
        player: Player,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        if (!app.isLibraryReady()) {
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            val job =
                app.scope.launch {
                    try {
                        val ready =
                            withTimeoutOrNull(AUTO_READY_TIMEOUT_MS) { app.awaitLibrary() }
                        if (ready == null) {
                            if (!future.isCancelled) {
                                future.setException(
                                    UnsupportedOperationException("Library load timed out")
                                )
                            }
                            return@launch
                        }
                        withContext(Dispatchers.Main.immediate) {
                            if (future.isCancelled) return@withContext
                            forwardFuture(startRecommendedPlaylist(mediaId, player), future)
                        }
                    } catch (error: CancellationException) {
                        future.cancel(true)
                        throw error
                    } catch (error: Exception) {
                        if (!future.isCancelled) future.setException(error)
                    }
                }
            cancelCoroutineWhenFutureCancelled(future, job)
            return future
        }
        return startRecommendedPlaylist(mediaId, player)
    }

    private fun startRecommendedPlaylist(
        mediaId: String,
        player: Player,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val playlistId =
            AutoRecommendations.playlistId(mediaId) ?: return unavailableSetMediaItems()
        val state = app.library.state.value
        val tracks = AutoRecommendations.playlistTracks(mediaId, state)
        // An empty expansion must not clear the current queue. A failed future is reported
        // to the controller as a recoverable SessionError and leaves playback untouched.
        if (tracks.isEmpty()) return unavailableSetMediaItems()
        val sourcePlaylistId =
            AutoPlaybackProvenance.resolveSourcePlaylistId(
                selectedMediaId = mediaId,
                items = listOf(AutoPlaybackItem(mediaId, playlistId)),
                trackIds = tracks.map { it.id },
                state = state,
                libraryReady = app.isLibraryReady(),
            ) ?: return unavailableSetMediaItems()
        // A recommendation is an explicit normal-order playlist start. The queue owns the
        // persisted mode, so this start is transient: it does not overwrite the user's saved
        // shuffle preference, and repeat is forced off so REPEAT_MODE_ONE cannot loop track 0.
        val mode = recommendationStartMode()
        val accepted =
            queue.startAndReport(
                tracks,
                0,
                order = mode.order,
                repeat = mode.repeat,
                persistMode = false,
                sourcePlaylistId = sourcePlaylistId,
            )
        if (!accepted) return unavailableSetMediaItems()
        return queueWindowFuture(player, tracks.first().id)
    }

    private data class RadioPlaybackWindow(
        val items: List<androidx.media3.common.MediaItem>,
        val startIndex: Int,
        val startPositionMs: Long,
        val selected: RadioStation,
    )

    private fun radioSetMediaItems(
        mediaItems: List<androidx.media3.common.MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        // A collection id is a folder, not a playable timeline. Only station leaves play.
        val selectedId = mediaItems.getOrNull(startIndex)?.mediaId
        if (selectedId == null ||
            isRadioCollectionId(selectedId) ||
            !selectedId.startsWith(AutoLibrary.RADIO_PREFIX)
        ) {
            return unavailableSetMediaItems()
        }
        // Capture the persisted favourite/recent order before leaving the callback thread.
        // A single station leaf expands to its surrounding navigable queue; multi-item
        // requests keep their supplied order untouched.
        val queueItems: List<androidx.media3.common.MediaItem>
        val queueStartIndex: Int
        if (mediaItems.size == 1) {
            val uuid = selectedId.removePrefix(AutoLibrary.RADIO_PREFIX)
            queueItems = expandedRadioQueueItems(uuid)
            queueStartIndex =
                queueItems.indexOfFirst { it.mediaId == selectedId }.coerceAtLeast(0)
        } else {
            queueItems = mediaItems
            queueStartIndex = startIndex.coerceIn(mediaItems.indices)
        }
        // Resolution (health probe, re-resolve, HTTPS check) and the TuneIn kill switch run
        // on IO. The callback thread only wires the future, so Android Auto never blocks.
        val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        app.scope.launch(Dispatchers.IO) {
            try {
                val built =
                    buildRadioPlaybackWindow(queueItems, queueStartIndex, startPositionMs)
                if (built == null) {
                    if (!future.isCancelled) {
                        future.setException(
                            UnsupportedOperationException("No playable radio station")
                        )
                    }
                } else if (!future.isCancelled) {
                    // Record only after a resolved, probed item exists; never pre-record.
                    app.radio.recordPlayed(built.selected)
                    future.set(
                        MediaSession.MediaItemsWithStartPosition(
                            built.items,
                            built.startIndex,
                            built.startPositionMs,
                        )
                    )
                }
            } catch (error: CancellationException) {
                future.cancel(true)
                throw error
            } catch (error: Exception) {
                if (!future.isCancelled) future.setException(error)
            }
        }
        return future
    }

    private suspend fun buildRadioPlaybackWindow(
        mediaItems: List<androidx.media3.common.MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): RadioPlaybackWindow? {
        val selectedId = mediaItems.getOrNull(startIndex)?.mediaId ?: return null
        if (!selectedId.startsWith(AutoLibrary.RADIO_PREFIX)) return null
        val selectedStation =
            app.radio.station(selectedId.removePrefix(AutoLibrary.RADIO_PREFIX))
                ?: return null
        val resolvedSelected = app.radio.resolvePlayable(selectedStation) ?: return null
        val selectedItem = radioMediaItem(resolvedSelected) ?: return null
        val resolved =
            LinkedHashMap<Int, Pair<androidx.media3.common.MediaItem, RadioStation>>().apply {
                put(startIndex, selectedItem to resolvedSelected)
            }
        // Resolve every other station concurrently. They only need a direct URL; the selected
        // station above carries the full health probe. Failed leaves are dropped.
        coroutineScope {
            val jobs =
                mediaItems.mapIndexedNotNull { index, item ->
                    if (index == startIndex ||
                        !item.mediaId.startsWith(AutoLibrary.RADIO_PREFIX)
                    ) {
                        return@mapIndexedNotNull null
                    }
                    index to
                        async {
                            val station =
                                app.radio.station(
                                    item.mediaId.removePrefix(AutoLibrary.RADIO_PREFIX)
                                ) ?: return@async null
                            val direct = app.radio.resolveForPlayback(station)
                                ?: return@async null
                            val mediaItem = radioMediaItem(direct) ?: return@async null
                            mediaItem to direct
                        }
                }
            for ((index, job) in jobs) {
                job.await()?.let { resolved[index] = it }
            }
        }
        val ordered = resolved.entries.sortedBy { it.key }
        val index = ordered.indexOfFirst { it.key == startIndex }
        if (index < 0) return null
        val position = if (startPositionMs >= 0) startPositionMs else 0L
        return RadioPlaybackWindow(
            items = ordered.map { it.value.first },
            startIndex = index,
            startPositionMs = position,
            selected = resolvedSelected,
        )
    }

    private fun playableTracks(
        items: List<androidx.media3.common.MediaItem>,
    ): List<Track> =
        items.mapNotNull { item ->
            app.library.state.value.byId[item.mediaId.removePrefix(AutoLibrary.TRACK_PREFIX)]
        }.filter { it.local || it.available }

    /** Expands a browsable collection (playlist, album, artist...) into its tracks. */
    private fun collectionTracks(
        item: androidx.media3.common.MediaItem,
    ): List<Track> {
        val state = app.library.state.value
        val node = AutoLibrary.item(item.mediaId, state, labels())
        if (node?.playableCollection != true) return emptyList()
        return AutoLibrary.children(item.mediaId, state, labels())
            .asSequence().filter { it.playable }
            .mapNotNull { state.byId[it.id.removePrefix(AutoLibrary.TRACK_PREFIX)] }
            .filter { it.local || it.available }
            .toList()
    }

    private fun playlistIdFromMediaId(mediaId: String): Long? =
        AutoPlaybackProvenance.playlistIdFromMediaId(mediaId)

    /** Remembers the ordered tracks of the list the car is browsing or searching. */
    private fun rememberBrowse(parentId: String, nodes: List<AutoNode>) {
        val ids =
            nodes.asSequence()
                .filter { it.playable && !it.id.startsWith(AutoLibrary.RADIO_PREFIX) }
                .map { it.id.removePrefix(AutoLibrary.TRACK_PREFIX) }
                .toList()
        browseContexts.remember(parentId, ids, playlistIdFromMediaId(parentId))
    }

    /** Returns the browsed list around [id], or empty when that list cannot be rebuilt. */
    private fun browseQueueContaining(
        context: AutoBrowseContext?,
        id: String,
    ): List<Track> {
        val ids = context?.takeIf { id in it.trackIds }?.trackIds ?: return emptyList()
        if (ids.size < 2) return emptyList()
        val byId = app.library.state.value.byId
        return ids.mapNotNull { byId[it] }.filter { it.local || it.available }
    }

    private fun playableMediaItem(
        item: androidx.media3.common.MediaItem,
    ): androidx.media3.common.MediaItem? {
        val id = item.mediaId.removePrefix(AutoLibrary.TRACK_PREFIX)
        val track = app.library.state.value.byId[id] ?: return null
        if (!track.local && !track.available) return null
        return item.buildUpon()
            .setUri(Uri.parse("spotygram://track/${Uri.encode(id)}"))
            .build()
    }

    private fun labels() =
        AutoLibrary.Labels(
            home = tr(R.string.auto_home),
            allTracks = tr(R.string.all_tracks),
            playlists = tr(R.string.playlists),
            albums = tr(R.string.albums),
            artists = tr(R.string.artists),
            favorites = tr(R.string.favorites),
            offline = tr(R.string.offline_tracks),
            recent = tr(R.string.recently_added),
            library = tr(R.string.library),
            music = tr(R.string.section_music),
            radio = tr(R.string.radio),
            podcasts = tr(R.string.section_podcasts),
            radioFavorites = tr(R.string.radio_favorites),
            radioRecents = tr(R.string.radio_recent),
            podcastContinue = tr(R.string.podcast_continue),
            podcastSubscriptions = tr(R.string.podcast_subscriptions),
            podcastRecent = tr(R.string.podcast_recent_episodes),
            suggested = tr(R.string.suggested),
        )

    private fun pageMediaItems(
        nodes: List<AutoNode>,
        page: Int,
        pageSize: Int,
    ): List<androidx.media3.common.MediaItem> {
        val safePage = page.coerceIn(0, MAX_PAGE)
        val safeSize = pageSize.coerceIn(1, MAX_PAGE_SIZE)
        val start = (safePage.toLong() * safeSize).coerceAtMost(nodes.size.toLong()).toInt()
        val end = (start.toLong() + safeSize).coerceAtMost(nodes.size.toLong()).toInt()
        val artworkBudget = AutoLibrary.ArtworkBudget()
        return nodes.subList(start, end).map { node ->
            toMediaItem(node, artworkBudget.take(node.artworkData))
        }
    }

    private fun cappedArtwork(node: AutoNode): ByteArray? =
        node.artworkData?.takeIf { it.size <= MAX_ITEM_ARTWORK_BYTES }

    private fun safeArtworkUri(url: String): Uri? =
        when {
            url.startsWith("https://") || url.startsWith("http://") ->
                url.takeIf { it.length <= MAX_ARTWORK_URI_CHARS }?.let(Uri::parse)
            else -> null
        }

    /** Recommendation artwork is stricter: HTTPS only (data URIs are handled separately). */
    private fun safeRecommendationArtworkUri(url: String): Uri? =
        when {
            url.startsWith("https://", ignoreCase = true) ->
                url.takeIf { it.length <= MAX_ARTWORK_URI_CHARS }?.let(Uri::parse)
            else -> null
        }

    private fun mediaKind(node: AutoNode): Int? =
        when (node.mediaKind()) {
            AutoMediaKind.TRACK -> MediaMetadata.MEDIA_TYPE_MUSIC
            AutoMediaKind.PLAYLIST -> MediaMetadata.MEDIA_TYPE_PLAYLIST
            AutoMediaKind.ALBUM -> MediaMetadata.MEDIA_TYPE_ALBUM
            AutoMediaKind.ARTIST -> MediaMetadata.MEDIA_TYPE_ARTIST
            AutoMediaKind.RADIO -> MediaMetadata.MEDIA_TYPE_RADIO_STATION
            AutoMediaKind.PODCAST_EPISODE -> MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE
            // Media3 has no dedicated show type; a playable collection is the safe fallback.
            AutoMediaKind.PODCAST_SHOW -> MediaMetadata.MEDIA_TYPE_PLAYLIST
            AutoMediaKind.FOLDER -> null
        }

    private fun toMediaItem(
        node: AutoNode,
        artworkData: ByteArray? = node.artworkData,
    ): androidx.media3.common.MediaItem {
        val metadata =
            MediaMetadata.Builder()
                .setTitle(node.title)
                .setArtist(node.artist.takeIf { it.isNotBlank() })
                .setAlbumTitle(node.album.takeIf { it.isNotBlank() })
                // Playable collection nodes stay browsable but also advertise playability so
                // the host can offer play-all. Plain folders remain browse-only.
                .setIsBrowsable(!node.playable)
                .setIsPlayable(node.isPlayableNode())
        mediaKind(node)?.let { type -> metadata.setMediaType(type) }
        val artworkUri = safeArtworkUri(node.artworkUrl)
        when {
            artworkUri != null -> metadata.setArtworkUri(artworkUri)
            artworkData != null && artworkData.size <= MAX_ITEM_ARTWORK_BYTES ->
                metadata.setArtworkData(artworkData)
        }
        val builder =
            applySourcePlaylistId(
                androidx.media3.common.MediaItem.Builder()
                    .setMediaId(node.id)
                    .setMediaMetadata(metadata.build()),
                node.sourcePlaylistId,
            )
        if (node.playable && node.id.startsWith(AutoLibrary.TRACK_PREFIX)) {
            val trackId = node.id.removePrefix(AutoLibrary.TRACK_PREFIX)
            builder.setUri(Uri.parse("mlib://track/${Uri.encode(trackId)}"))
        }
        return builder.build()
    }

    private fun applySourcePlaylistId(
        builder: androidx.media3.common.MediaItem.Builder,
        playlistId: Long?,
    ): androidx.media3.common.MediaItem.Builder {
        val normalized = AutoPlaybackProvenance.normalizePlaylistId(playlistId) ?: return builder
        val requestMetadata =
            androidx.media3.common.MediaItem.RequestMetadata.Builder()
                .setExtras(Bundle().apply { putLong(EXTRA_SOURCE_PLAYLIST_ID, normalized) })
                .build()
        return builder.setRequestMetadata(requestMetadata)
    }

    private fun androidx.media3.common.MediaItem.sourcePlaylistIdExtra(): Long? {
        val bundle = requestMetadata.extras ?: return null
        if (!bundle.containsKey(EXTRA_SOURCE_PLAYLIST_ID)) return null
        return AutoPlaybackProvenance.normalizePlaylistId(
            bundle.getLong(EXTRA_SOURCE_PLAYLIST_ID, 0L)
        )
    }

    private fun accessFor(controller: MediaSession.ControllerInfo): ControllerAccess =
        controllerAccess(
            packageName = controller.packageName,
            uid = controller.uid,
            isTrusted = controller.isTrusted,
            ownPackage = packageName,
            ownUid = Process.myUid(),
            systemUid = Process.SYSTEM_UID,
            trustedPackages = TRUSTED_CONTROLLER_PACKAGES,
        )

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        // Android Auto binds through the legacy MediaBrowserService action. Media3 asks here
        // first with a synthetic LEGACY_CONTROLLER_VERSION controller (unknown package, uid -1,
        // untrusted) and only supplies the real package/UID to onConnect. Rejecting this bind
        // makes onBind() return null and the car host spins forever.
        val legacyBind =
            controllerInfo.controllerVersion ==
                MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
        return if (mayBind(legacyBind, accessFor(controllerInfo))) session else null
    }

    override fun onDestroy() {
        radioBufferConfig.onRadioLoadError = null
        cancelRadioFailover()
        libraryObserver?.cancel()
        radioObserver?.cancel()
        podcastObserver?.cancel()
        nowPlayingObserver?.cancel()
        logoObserver?.cancel()
        radioBufferObserver?.cancel()
        compositeJob?.cancel()
        radioReconnectJob?.cancel()
        (androidPlayer.native as? CrossfadePlayer)?.nextCommandHandler = null
        session.release()
        queue.close()
        app.crossfadeState.value = CrossfadeUiState.IDLE
        AutoLibrary.clearArtworkCache()
        app.setCarSession(false)
        super.onDestroy()
    }
}
