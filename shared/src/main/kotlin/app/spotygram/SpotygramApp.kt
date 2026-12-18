package app.spotygram

import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_IMPORT_BYTES = 1L * 1024 * 1024 * 1024
private const val LAST_MEDIA_KIND_KEY = "last_media_kind"
private const val LAST_RADIO_UUID_KEY = "last_radio_uuid"
private const val LAST_PODCAST_EPISODE_KEY = "last_podcast_episode"
private const val PODCAST_PROGRESS_INTERVAL_MS = 5_000L
private const val PODCAST_TRANSITION_GRACE_STEPS = 4
private const val PODCAST_TRANSITION_GRACE_STEP_MS = 500L
private const val CROSSFADE_ENVELOPE_CACHE_LIMIT = 64
private const val CROSSFADE_ENVELOPE_REVALIDATE_MS = 10 * 60 * 1000L
private const val CROSSFADE_ENVELOPE_RETRY_STEP_MS = 25L
private const val CROSSFADE_ENVELOPE_RETRY_ATTEMPTS = 120
private const val MIX_ANALYSIS_CACHE_LIMIT = 64
private const val MIX_ANALYSIS_REVALIDATE_MS = 10 * 60 * 1000L
private const val LOUDNESS_RETRY_BASE_DELAY_MS = 50L
private const val LOUDNESS_RETRY_MAX_DELAY_MS = 2_000L
private const val LOUDNESS_RETRY_MAX_ATTEMPTS = 16
private const val LOUDNESS_RETRY_WINDOW_MS = 30_000L
private const val LOUDNESS_ERROR_RETRY_MAX_ATTEMPTS = 3
private const val LOUDNESS_ERROR_RETRY_COOLDOWN_MS = 60_000L
const val ARTWORK_TIMEOUT_MS = 15_000L
const val ARTWORK_NO_THUMBNAIL_TTL_MS = 5 * 60_000L

sealed interface ArtworkResult {
    data class Ready(val path: String) : ArtworkResult
    data object NoThumbnail : ArtworkResult
    data object Unavailable : ArtworkResult
}

private enum class LoudnessEnsureOutcome {
    MEASURED,
    UNSUPPORTED,
    REUSED,
    MISSING_FILE,
    RETRYABLE,
}

data class LibraryRepairReport(
    val restored: Int = 0,
    val relinked: Int = 0,
    val removed: Int = 0,
    val unavailable: Int = 0,
    val repaired: Int = 0,
    val errors: List<String> = emptyList(),
) {
    val total: Int
        get() = restored + relinked + removed + unavailable + repaired
}

internal fun isPermanentMessageNotFound(error: Throwable): Boolean {
    val failure = error as? TelegramException ?: return false
    if (failure.code != 400) return false
    val message = failure.message.orEmpty().lowercase()
    return message.contains("message not found") ||
        message.contains("message_id_invalid") ||
        message.contains("message can't be found") ||
        message.contains("message cannot be found") ||
        message.contains("message doesn't exist") ||
        message.contains("message is not found")
}

class SpotygramApp(val platform: Platform) {
    init {
        Knowledge.cache = KnowledgeCache(File(platform.filesDir, "knowledge-cache.json"))
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val filesDir
        get() = platform.filesDir

    val cacheDir
        get() = platform.cacheDir

    val backActions = BackActions()
    val language = MutableStateFlow(platform.locale.language)
    val languagePicker = MutableStateFlow(false)
    val updateRestartRequested = MutableStateFlow(false)
    val updateApplyRequested = MutableStateFlow(false)

    fun getSharedPreferences(name: String) = platform.preferences(name)

    lateinit var library: Library
    lateinit var telegram: Telegram
    val prefs by lazy { platform.preferences("settings") }
    private val metadataRemote by lazy {
        HttpMetadataRemote(File(filesDir, "metadata-lookup-cache.json"))
    }
    private val metadataEnrichment by lazy {
        MetadataEnrichment(
            metadataRemote,
            localMetadata = { track ->
                val file = track.path.takeIf(String::isNotBlank)?.let(::File)
                if (file?.isFile == true) {
                    runCatching { platform.metadata(track.path, track.title) }.getOrNull()
                } else null
            },
        )
    }
    val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /**
     * One-button metadata fill state. [MetadataJobState.Ready] is the only state that can be
     * applied, and it is restored from disk after a process restart so a background finish is
     * never lost. The preview itself never writes anything.
     */
    val metadataJob = MutableStateFlow<MetadataJobState>(MetadataJobState.Idle)
    private var metadataJobJob: Job? = null
    /** Explicit per-track loudness analysis. It only caches measurements; no gain is applied. */
    val loudnessJob = MutableStateFlow<LoudnessJobState>(LoudnessJobState.Idle)
    private var loudnessJobJob: Job? = null
    /** Tracks requested for on-demand analysis so concurrent triggers collapse into one run. */
    private val loudnessInFlight = ConcurrentHashMap.newKeySet<String>()
    /** Tracks with a bounded missing-file/retryable backoff loop already scheduled. */
    private val loudnessRetryScheduled = ConcurrentHashMap.newKeySet<String>()
    /** Cancellable retry jobs keyed by "$trackId|envelopeFlag". */
    private val loudnessRetryJobs = ConcurrentHashMap<String, Job>()
    /** Bounded per-payload ERROR/retryable attempt counts (reset on version/file change/restart). */
    private val loudnessErrorAttempts = ConcurrentHashMap<String, Int>()
    /** Last ERROR attempt time per payload, used for the transient-failure cooldown. */
    private val loudnessErrorLastAttempt = ConcurrentHashMap<String, Long>()
    /** In-memory availability revision per track so prefetch keys react to analysis changes. */
    private val loudnessAvailabilityRevisions = ConcurrentHashMap<String, Long>()
    /** Serializes on-demand measurements so the same payload is not analyzed twice concurrently. */
    private val loudnessAnalysis = Mutex()
    private data class CrossfadeEnvelopeValidation(
        val fileKey: String,
        val sourceSize: Long,
        val analysisVersion: Int,
        val validatedAt: Long,
    )

    private val crossfadeEnvelopeLock = Any()
    private val crossfadeEnvelopeCache =
        object : LinkedHashMap<String, CrossfadeEnvelopeRecord>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CrossfadeEnvelopeRecord>?
            ): Boolean {
                val evict = size > CROSSFADE_ENVELOPE_CACHE_LIMIT
                if (evict && eldest != null) crossfadeEnvelopeValidated.remove(eldest.key)
                return evict
            }
        }
    private val crossfadeEnvelopeValidated =
        object : LinkedHashMap<String, CrossfadeEnvelopeValidation>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CrossfadeEnvelopeValidation>?
            ): Boolean = size > CROSSFADE_ENVELOPE_CACHE_LIMIT * 2
        }
    private val crossfadeEnvelopeInFlight = ConcurrentHashMap.newKeySet<String>()
    private val crossfadeEnvelopeRetryScheduled = ConcurrentHashMap.newKeySet<String>()
    private data class MixAnalysisValidation(
        val fileKey: String,
        val sourceSize: Long,
        val analysisVersion: Int,
        val validatedAt: Long,
    )

    private data class MixAnalysisUnavailableMarker(
        val fileKey: String,
        val sourceSize: Long,
        val analysisVersion: Int,
    )

    private val mixAnalysisLock = Any()
    private val mixAnalysisCache =
        object : LinkedHashMap<String, MixAnalysisRecord>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MixAnalysisRecord>?
            ): Boolean {
                val evict = size > MIX_ANALYSIS_CACHE_LIMIT
                if (evict && eldest != null) mixAnalysisValidated.remove(eldest.key)
                return evict
            }
        }
    private val mixAnalysisValidated =
        object : LinkedHashMap<String, MixAnalysisValidation>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MixAnalysisValidation>?
            ): Boolean = size > MIX_ANALYSIS_CACHE_LIMIT * 2
        }
    private val mixAnalysisUnavailableMarkers =
        object : LinkedHashMap<String, MixAnalysisUnavailableMarker>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MixAnalysisUnavailableMarker>?
            ): Boolean = size > MIX_ANALYSIS_CACHE_LIMIT * 2
        }
    private val mixAnalysisInFlight = ConcurrentHashMap.newKeySet<String>()
    private val metadataPendingStore by lazy {
        MetadataPendingStore(File(filesDir, METADATA_PENDING_FILE))
    }

    init {
        metadataJob.value =
            metadataPendingStore.load()?.let { MetadataJobState.Ready(it.preview, it.createdAt) }
                ?: MetadataJobState.Idle
    }
    val playbackCheckpoints = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val busy = MutableStateFlow(false)
    val startupError = MutableStateFlow("")
    val downloading = MutableStateFlow(DownloadState())
    val theme = MutableStateFlow("system")
    val hideDuplicates by lazy { MutableStateFlow(prefs.getBoolean("hide_duplicates", true)) }
    val moodContinuationMode by lazy {
        MutableStateFlow(
            MoodContinuationMode.fromKey(
                prefs.getString(MoodContinuationMode.PREF_KEY, null)
            )
        )
    }
    val resumeLongAudio by lazy { MutableStateFlow(prefs.getBoolean("resume_long_audio", true)) }
    val resumeMinutes by lazy {
        MutableStateFlow(prefs.getInt("resume_minutes", 30).coerceAtLeast(1))
    }
    val equalizerPreset by lazy {
        MutableStateFlow(equalizerPreset(prefs.getString("equalizer_preset", "off") ?: "off").key)
    }
    val customEqualizer by lazy {
        MutableStateFlow(
            decodeCustomEqualizer(
                prefs.getString("equalizer_custom_gains", null),
                prefs.getFloat("equalizer_preamp_db", 0f),
            )
        )
    }
    val carEqualizerPreset by lazy {
        MutableStateFlow(
            carEqualizerPresetKey(
                prefs.getString("equalizer_preset", "off"),
                prefs.getString("equalizer_preset_car", null),
            )
        )
    }
    val carCustomEqualizer by lazy { MutableStateFlow(storedCarCustomEqualizer()) }
    val carSession = MutableStateFlow(false)
    val androidAutoAutoplay = MutableStateFlow(prefs.getBoolean("android_auto_autoplay", false))

    fun setCarSession(active: Boolean) {
        if (carSession.value != active) carSession.value = active
    }
    val normalizeVolume by lazy {
        MutableStateFlow(prefs.getBoolean("normalize_volume", false))
    }
    val normalizePreampDb by lazy {
        MutableStateFlow(prefs.getFloat("normalize_preamp_db", 0f).coerceIn(-12f, 12f))
    }
    val loudnessMode by lazy { MutableStateFlow(storedLoudnessMode()) }
    val loudnessTargetLufs by lazy {
        MutableStateFlow(
            loudnessTargetFrom(prefs.getFloat("loudness_target_lufs", DEFAULT_LOUDNESS_TARGET_LUFS))
        )
    }
    val loudnessCeilingDbtp by lazy {
        MutableStateFlow(loudnessCeilingFrom(prefs.getFloat("loudness_ceiling_dbtp", -1f)))
    }
    val crossfadeSeconds by lazy {
        MutableStateFlow(allowedCrossfadeSeconds(prefs.getInt("crossfade_seconds", 0)))
    }
    /** Local-only Automix switch; never stored in LibrarySync or CloudSync. */
    val automixEnabled by lazy {
        MutableStateFlow(prefs.getBoolean(AUTOMIX_ENABLED_PREF_KEY, false))
    }
    /** Local-only maximum tempo tolerance in percent, normalized to the allowed set. */
    val automixMaxTempoPercent by lazy {
        MutableStateFlow(
            allowedAutomixMaxTempoPercent(
                prefs.getInt(
                    AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY,
                    DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT,
                )
            )
        )
    }
    val radioBufferSeconds by lazy {
        MutableStateFlow(
            allowedRadioBufferSeconds(
                prefs.getInt("radio_buffer_seconds", DEFAULT_RADIO_BUFFER_SECONDS)
            )
        )
    }
    /**
     * In-process crossfade snapshot shared by every UI surface. The engine publishes it at the
     * existing ramp steps; Phase 2 notification/Auto metadata reads the same state.
     */
    val crossfadeState = MutableStateFlow(CrossfadeUiState.IDLE)
    /** Read-only next-track cue state (MIX-03 / D-063); updated by [PlaybackQueue]. */
    val cueState = MutableStateFlow(PlaybackCueState())
    private val playbackInteractionState =
        MutableStateFlow<PlaybackInteractionState>(PlaybackInteractionState.Idle)
    /** Observable pending/running/failed state of the user's Mix/quick-Next interaction. */
    val playbackInteraction: StateFlow<PlaybackInteractionState> =
        playbackInteractionState.asStateFlow()

    internal fun publishPlaybackInteractionState(state: PlaybackInteractionState) {
        if (playbackInteractionState.value == state) return
        playbackInteractionState.value = state
        queueRevision.value++
    }

    internal fun resetPlaybackInteractionState() {
        publishPlaybackInteractionState(PlaybackInteractionState.Idle)
    }

    private val scanning = Mutex()
    private val updating = Mutex()
    private val preferencesChanging = Mutex()
    private var preferencesSaving: Job? = null
    private var scanJob: Job? = null
    private var podcastProgressJob: Job? = null
    private var podcastProgressEpisodeId: String? = null
    private lateinit var libraryReady: Deferred<Unit>
    private val libraryLoadedState = MutableStateFlow(false)
    val libraryLoaded: StateFlow<Boolean> = libraryLoadedState.asStateFlow()
    private val artworkSlots = Semaphore(2)
    private val thumbnails = ConcurrentHashMap<String, Int>()
    private val resolvedFiles = ConcurrentHashMap<String, Int>()
    private val artworkInFlight = ConcurrentHashMap<String, CompletableDeferred<ArtworkResult>>()
    private val thumbnailInFlight = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
    private val artworkNoThumbnail = ConcurrentHashMap<String, Long>()
    private val pendingUnavailable = ConcurrentHashMap<Long, MutableSet<Long>>()
    private val unavailableSchedule = Any()
    private var unavailableFlush: Job? = null
    private val deletionMutex = Mutex()
    private val cancelledCompletions = ConcurrentHashMap<Int, String>()
    private val artworkFiles = ConcurrentHashMap<Int, MutableSet<String>>()
    private val artworkChanges = Channel<Unit>(Channel.CONFLATED)
    private val revalidating = ConcurrentHashMap.newKeySet<String>()
    var player: Player? = null
    var playback: PlaybackQueue? = null
    var downloadService: Downloads? = null
    val musicCache by lazy { MusicCache(this) }
    val listeningCache by lazy { ListeningCache(this) }
    val updates by lazy { AppUpdates(this) }
    val headerSticker by lazy { HeaderSticker(platform.preferences("header_sticker")) }
    val cloudSync by lazy { CloudSync(this) }
    val profiles by lazy { Profiles(this) }
    val sharing by lazy { Sharing(this) }
    val acquisition by lazy { MusicAcquisition(this) }
    val radioHistory by lazy { RadioHistoryRepository(this) }
    val radio by lazy { RadioRepository(this) }
    val podcasts by lazy {
        PodcastRepository(scope, library.podcastStore, PodcastFeedClient())
    }
    val automations by lazy { AutomationRepository(this) }
    val automationCoordinator by lazy { AutomationCoordinator(this) }
    val podcastSearch by lazy { PodcastSearchClient() }
    val recommendationEngine by lazy {
        RecommendationEngine(
            listOf(
                MyPlaylistsSource(
                    { library.state.value.playlists },
                    { id -> library.state.value.byId[id] },
                ),
                FavoriteRadiosSource { radio.favorites.value },
            )
        )
    }
    val radioNowPlaying: StateFlow<RadioNowPlaying>
        get() = radio.nowPlaying

    fun recommendations(limit: Int = recommendationEngine.settings.totalLimit): List<RecommendationItem> =
        recommendationEngine.recommend(limit)
    var suppressCloudWrites = false
    val playbackMode =
        MutableStateFlow(
            run {
                val local = getSharedPreferences("playback_mode")
                val queue = getSharedPreferences("playback_queue")
                val position = getSharedPreferences("playback_position")
                val previous =
                    if (!queue.contains("ids")) prefs
                    else if (position.getString("version", "") == queue.getString("version", "?"))
                        position
                    else queue
                val source = if (local.contains("order")) local else previous
                PlaybackMode(
                    runCatching { PlaybackOrder.valueOf(source.getString("order", "")!!) }
                        .getOrElse {
                            if (
                                source.getBoolean(
                                    if (source === prefs) "queue_shuffle" else "shuffle",
                                    false,
                                )
                            )
                                PlaybackOrder.SHUFFLE
                            else PlaybackOrder.ORDERED
                        },
                    source.getInt("repeat", Player.REPEAT_MODE_OFF).coerceIn(0, 2),
                )
            }
        )
    val queueRevision = MutableStateFlow(0L)

    fun start() {
        AppText.initialize(platform)
        library = Library(platform)
        telegram =
            Telegram(platform, scope) {
                scanJob?.cancelAndJoin()
                updating.withLock {
                    while (telegram.updates.tryReceive().isSuccess) {
                        /* Drop events from the closed client. */
                    }
                    telegram.fileCompletions.clear()
                    val bound = resolvedFiles.isNotEmpty()
                    resolvedFiles.clear()
                    thumbnails.clear()
                    artworkFiles.clear()
                    artworkNoThumbnail.clear()
                    thumbnailInFlight.clear()
                    if (bound) {
                        try {
                            awaitLibrary()
                            library.clearFileBindings()
                        } catch (e: Exception) {
                            notices.tryEmit(friendly(e))
                        }
                    }
                }
            }
        theme.value = prefs.getString("theme", "system") ?: "system"
        equalizerPreset.value =
            equalizerPreset(prefs.getString("equalizer_preset", "off") ?: "off").key
        customEqualizer.value =
            decodeCustomEqualizer(
                prefs.getString("equalizer_custom_gains", null),
                prefs.getFloat("equalizer_preamp_db", 0f),
            )
        carEqualizerPreset.value =
            carEqualizerPresetKey(
                prefs.getString("equalizer_preset", "off"),
                prefs.getString("equalizer_preset_car", null),
            )
        carCustomEqualizer.value = storedCarCustomEqualizer()
        androidAutoAutoplay.value = prefs.getBoolean("android_auto_autoplay", false)
        normalizeVolume.value = prefs.getBoolean("normalize_volume", false)
        normalizePreampDb.value =
            prefs.getFloat("normalize_preamp_db", 0f).coerceIn(-12f, 12f)
        loudnessMode.value = storedLoudnessMode()
        normalizeVolume.value = loudnessMode.value != LoudnessMode.OFF
        loudnessTargetLufs.value =
            loudnessTargetFrom(
                prefs.getFloat("loudness_target_lufs", DEFAULT_LOUDNESS_TARGET_LUFS)
            )
        loudnessCeilingDbtp.value =
            loudnessCeilingFrom(prefs.getFloat("loudness_ceiling_dbtp", -1f))
        crossfadeSeconds.value =
            allowedCrossfadeSeconds(prefs.getInt("crossfade_seconds", 0))
        automixEnabled.value = prefs.getBoolean(AUTOMIX_ENABLED_PREF_KEY, false)
        automixMaxTempoPercent.value =
            allowedAutomixMaxTempoPercent(
                prefs.getInt(
                    AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY,
                    DEFAULT_AUTOMIX_MAX_TEMPO_PERCENT,
                )
            )
        radioBufferSeconds.value =
            allowedRadioBufferSeconds(
                prefs.getInt("radio_buffer_seconds", DEFAULT_RADIO_BUFFER_SECONDS)
            )
        crossfadeState.value = CrossfadeUiState.IDLE
        cueState.value = PlaybackCueState()
        playbackInteractionState.value = PlaybackInteractionState.Idle
        libraryLoadedState.value = false
        libraryReady = scope.async {
            try {
                library.verifyFiles()
                applyCloudPreferences(library.sync.preferences())
                libraryLoadedState.value = true
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                startupError.value = tr(R.string.library_open_failed)
                throw e
            }
        }
        scope.launch {
            try {
                awaitLibrary()
                automations.refresh()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
        scope.launch {
            for (change in artworkChanges) {
                delay(250)
                while (artworkChanges.tryReceive().isSuccess) {
                    /* One snapshot for this burst. */
                }
                try {
                    awaitLibrary()
                    library.reload()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    notices.tryEmit(friendly(e))
                }
            }
        }
        scope.launch {
            for (update in telegram.updates) {
                try {
                    updating.withLock {
                        awaitLibrary()
                        handleUpdate(update)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
        }
        scope.launch {
            telegram.fileCompletions.state.collect { completions ->
                for ((id, path) in completions) {
                    if (!telegram.fileCompletions.take(id, path)) continue
                    try {
                        updating.withLock {
                            awaitLibrary()
                            handleFileComplete(id, path)
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                    }
                }
            }
        }
        scope.launch {
            combine(telegram.auth.map { it.type }, telegram.connection) { type, connection ->
                    type == "authorizationStateReady" && telegramOnline(connection)
                }
                .distinctUntilChanged()
                .collectLatest { connected ->
                    cloudSync.connection(connected)
                    listeningCache.signal()
                    if (!connected) scanJob?.cancelAndJoin()
                    else {
                        profiles.resume()
                        try {
                            refresh()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            notices.emit(friendly(e))
                        }
                    }
                }
        }
        if (prefs.getBoolean("telegram_connected", false)) telegram.start()
    }

    fun action(block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            notices.emit(friendly(e))
        }
    }

    /** True once the persisted library has been loaded, or when tests populated it directly. */
    fun isLibraryReady(): Boolean {
        if (!::library.isInitialized) return false
        return libraryLoadedState.value || library.state.value != LibraryState()
    }

    internal fun markLibraryLoaded() {
        libraryLoadedState.value = true
    }

    suspend fun awaitLibrary() {
        libraryReady.await()
        libraryLoadedState.value = true
    }

    suspend fun close() {
        podcastProgressJob?.cancel()
        scanJob?.cancelAndJoin()
        profiles.stop()
        sharing.stop()
        downloadService?.cancelForCacheCleanup()
        playback?.close()?.join()
        preferencesSaving?.join()
        cloudSync.close()
        telegram.close()
        scope.coroutineContext.job.cancelAndJoin()
        withContext(Dispatchers.IO) { library.close() }
    }

    fun changeTheme(value: String) {
        changeSetting("theme", value)
    }

    fun changeLanguage(value: String) {
        changeSetting("language", value)
    }

    fun changeHideDuplicates(value: Boolean) {
        changeSetting("hide_duplicates", value)
    }

    fun localMode() {
        prefs.edit().putBoolean("local_mode", true).apply()
    }

    fun changeResumeLongAudio(value: Boolean) {
        playback?.savePosition()
        changeSetting("resume_long_audio", value)
    }

    fun changeResumeMinutes(value: Int) {
        if (value < 1) return
        playback?.savePosition()
        changeSetting("resume_minutes", value)
    }

    fun changeAndroidAutoAutoplay(value: Boolean) {
        prefs.edit().putBoolean("android_auto_autoplay", value).apply()
        androidAutoAutoplay.value = value
    }

    /** Records that the current playback is the music queue (explicit user start). */
    fun recordLastMusic() {
        prefs.edit().putString(LAST_MEDIA_KIND_KEY, LastMediaKind.MUSIC.key).apply()
    }

    /** Records a successfully started radio station as the last playback. */
    fun recordLastRadio(uuid: String) {
        val id = uuid.trim()
        if (id.isEmpty()) return
        prefs
            .edit()
            .putString(LAST_MEDIA_KIND_KEY, LastMediaKind.RADIO.key)
            .putString(LAST_RADIO_UUID_KEY, id)
            .apply()
    }

    /** Records a successfully started podcast episode as the last playback. */
    fun recordLastPodcast(episodeId: String) {
        val id = episodeId.trim()
        if (id.isEmpty()) return
        prefs
            .edit()
            .putString(LAST_MEDIA_KIND_KEY, LastMediaKind.PODCAST.key)
            .putString(LAST_PODCAST_EPISODE_KEY, id)
            .apply()
    }

    fun lastMediaKind(): LastMediaKind =
        LastMediaKind.from(prefs.getString(LAST_MEDIA_KIND_KEY, null))

    fun lastRadioUuid(): String? =
        prefs.getString(LAST_RADIO_UUID_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun lastPodcastEpisodeId(): String? =
        prefs.getString(LAST_PODCAST_EPISODE_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Car auto-resume honours the last playback kind: a stored radio station restarts as a
     * stream, a stored podcast episode resumes as an external audio stream, and only a stored
     * music queue resumes through [PlaybackQueue.resumeForCar]. A missing station/episode or a
     * failed stream start does nothing; it never falls back to the restored music queue.
     * The setting stays off by default.
     */
    fun resumeLastForCar() {
        val enabled = androidAutoAutoplay.value
        if (!enabled) return
        val kind = LastMediaKind.from(prefs.getString(LAST_MEDIA_KIND_KEY, null))
        val isPlaying = player?.isPlaying == true
        when (kind) {
            LastMediaKind.PODCAST -> {
                val episodeId =
                    resumePodcastEpisodeForCar(
                        enabled = enabled,
                        isPlaying = isPlaying,
                        kind = kind,
                        episodeId = lastPodcastEpisodeId(),
                    ) ?: return
                // Resolve the show/episode off the main thread, then start via the marshaling
                // entry point. A missing episode or a rejected stream simply does nothing.
                scope.launch {
                    val resolved =
                        withContext(Dispatchers.IO) {
                            val episode = podcasts.episodeById(episodeId)
                            val show = episode?.let { podcasts.show(it.showId) }
                            if (episode != null && show != null) show to episode else null
                        }
                    if (resolved != null) playPodcastEpisode(resolved.first, resolved.second)
                }
            }
            LastMediaKind.RADIO -> {
                val station =
                    resumeStationForCar(
                        enabled = enabled,
                        isPlaying = isPlaying,
                        kind = kind,
                        station =
                            prefs.getString(LAST_RADIO_UUID_KEY, null)?.let { radio.station(it) },
                    ) ?: return
                // A failed stream start is not a music resumption: leave playback untouched.
                scope.launch { radio.playAndRecord(station) }
            }
            LastMediaKind.MUSIC -> playback?.resumeForCar()
        }
    }

    /**
     * Starts a Radio Browser station without replacing the saved Track queue. Radio playback
     * is Android-only; the whole start is marshaled to the player's main/application thread.
     */
    suspend fun playRadio(station: RadioStation): Boolean {
        if (platform.isDesktop) return false
        radio.requestLogo(station)
        return withContext(Dispatchers.Main.immediate) {
            val started =
                playExternal(
                    uri = station.urlResolved,
                    title = station.name,
                    artist = station.tags.ifBlank { null },
                    artworkUri = station.logoUrl.ifBlank { null },
                    mimeType = if (station.hls) EXTERNAL_HLS_MIME_TYPE else null,
                    isLive = true,
                    mediaId = "radio:${station.uuid}",
                )
            if (started) {
                radio.beginNowPlaying(station.uuid, station.name)
            } else {
                platform.logPlaybackError("radio-start:${station.uuid}")
            }
            started
        }
    }

    /**
     * Starts a podcast episode without replacing the saved Track queue. Podcast playback is
     * Android-only, and progress is persisted in the background while the episode owns the
     * external player.
     */
    suspend fun playPodcastEpisode(
        show: PodcastShow,
        episode: PodcastEpisode,
        startPositionMs: Long = if (episode.played) 0L else episode.positionMs,
    ): Boolean {
        if (platform.isDesktop) return false
        if (!podcastAudioPlayable(episode)) {
            platform.logPlaybackError("podcast-http:${episode.id}")
            return false
        }
        val artwork =
            podcastArtwork(episode.imageUrl.ifBlank { show.imageUrl }).ifBlank { null }
        return withContext(Dispatchers.Main.immediate) {
            val started =
                playExternal(
                    uri = episode.audioUrl,
                    title = episode.title,
                    artist = show.title,
                    artworkUri = artwork,
                    mimeType = episode.mimeType.ifBlank { null },
                    isLive = false,
                    mediaId = podcastMediaId(episode.id),
                )
            if (started) {
                if (startPositionMs > 0) player?.seekTo(startPositionMs)
                recordLastPodcast(episode.id)
                ensurePodcastProgressWatcher(episode.id)
                true
            } else {
                platform.logPlaybackError("podcast-start:${episode.id}")
                false
            }
        }
    }

    /**
     * Ensures the progress watcher runs for [episodeId] even when the episode was started outside
     * [playPodcastEpisode] (Android Auto resumption or a native podcast media item).
     */
    fun ensurePodcastProgressWatcher(episodeId: String) {
        val id = episodeId.trim()
        if (id.isBlank()) return
        if (podcastProgressJob?.isActive == true && podcastProgressEpisodeId == id) return
        val indexed = podcasts.episode(id)
        if (indexed != null) {
            scope.launch(Dispatchers.Main.immediate) { startPodcastProgressWatcher(indexed) }
            return
        }
        scope.launch(Dispatchers.IO) {
            val episode = runCatching { podcasts.episodeById(id) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main.immediate) { startPodcastProgressWatcher(episode) }
        }
    }

    private fun startPodcastProgressWatcher(episode: PodcastEpisode) {
        podcastProgressJob?.cancel()
        podcastProgressEpisodeId = episode.id
        val mediaId = podcastMediaId(episode.id)
        podcastProgressJob =
            scope.launch(Dispatchers.Main.immediate) {
                val self = coroutineContext[Job]
                var lastPosition = episode.positionMs.coerceAtLeast(0)
                var lastDuration = episode.durationMs.coerceAtLeast(0)
                var savedPosition = lastPosition
                var mismatches = 0
                try {
                    while (isActive) {
                        val current = player
                        if (current == null) {
                            delay(PODCAST_PROGRESS_INTERVAL_MS)
                            continue
                        }
                        if (current.currentMediaItem?.mediaId != mediaId) {
                            // The external transition can briefly leave the old item current, so
                            // give it a short grace period before treating this as a real switch.
                            if (mismatches < PODCAST_TRANSITION_GRACE_STEPS) {
                                mismatches++
                                delay(PODCAST_TRANSITION_GRACE_STEP_MS)
                                continue
                            }
                            return@launch
                        }
                        mismatches = 0
                        val position = current.currentPosition.coerceAtLeast(0)
                        val duration = current.duration.coerceAtLeast(0)
                        if (position != lastPosition) {
                            podcasts.updateProgress(episode.id, position, duration)
                            savedPosition = position
                        }
                        lastPosition = position
                        if (duration > 0) lastDuration = duration
                        delay(PODCAST_PROGRESS_INTERVAL_MS)
                    }
                } finally {
                    if (self != null && podcastProgressJob === self && podcastProgressEpisodeId == episode.id) {
                        podcastProgressEpisodeId = null
                    }
                    if (lastPosition != savedPosition) {
                        podcasts.updateProgress(episode.id, lastPosition, lastDuration)
                    }
                }
            }
    }

    /**
     * Entry point for external HTTP/HLS playback (future radio UI/Android Auto). The saved
     * music queue and its position are preserved before the stream takes the engine.
     *
     * Must be called on the main/application thread because the service-owned player's
     * Media3 engine is confined to it. [playRadio] is the marshaling entry point.
     */
    fun playExternal(
        uri: String,
        title: String,
        artist: String? = null,
        artworkUri: String? = null,
        mimeType: String? = null,
        isLive: Boolean = true,
        mediaId: String? = null,
    ): Boolean {
        if (!isExternalStreamUri(uri)) return false
        playback?.onExternalPlaybackEntered()
        playback?.savePosition()
        return player?.playExternal(uri, title, artist, artworkUri, mimeType, isLive, mediaId)
            ?: false
    }

    fun equalizerCurve(): EqualizerCurve =
        activeEqualizerCurve(
            carSession.value,
            equalizerPreset(equalizerPreset.value),
            customEqualizer.value,
            equalizerPreset(carEqualizerPreset.value),
            carCustomEqualizer.value,
        )

    fun changeEqualizerPreset(
        value: String,
        target: EqualizerTarget = EqualizerTarget.DEVICE,
    ) {
        val preset = equalizerPreset(value)
        when (target) {
            EqualizerTarget.DEVICE -> {
                prefs.edit().putString("equalizer_preset", preset.key).apply()
                equalizerPreset.value = preset.key
                // The car profile inherits the device preset until a car key is stored.
                if (prefs.getString("equalizer_preset_car", null) == null) {
                    carEqualizerPreset.value = preset.key
                }
            }
            EqualizerTarget.CAR -> {
                prefs.edit().putString("equalizer_preset_car", preset.key).apply()
                carEqualizerPreset.value = preset.key
            }
        }
    }

    fun changeCustomEqualizer(
        gains: List<Float>,
        preampDb: Float,
        target: EqualizerTarget = EqualizerTarget.DEVICE,
    ) {
        val normalized = CustomEqualizer(gains, preampDb).normalized()
        when (target) {
            EqualizerTarget.DEVICE -> {
                prefs
                    .edit()
                    .putString("equalizer_custom_gains", normalized.encodeGains())
                    .putFloat("equalizer_preamp_db", normalized.preampDb)
                    .putString("equalizer_preset", EqualizerPreset.CUSTOM.key)
                    .apply()
                customEqualizer.value = normalized
                equalizerPreset.value = EqualizerPreset.CUSTOM.key
                // Mirror the device curve into the inherited car profile until it is stored.
                if (prefs.getString("equalizer_custom_gains_car", null) == null) {
                    carCustomEqualizer.value = normalized
                }
                // The inherited car preset must switch to CUSTOM to use the mirrored gains.
                if (prefs.getString("equalizer_preset_car", null) == null) {
                    carEqualizerPreset.value = EqualizerPreset.CUSTOM.key
                }
            }
            EqualizerTarget.CAR -> {
                prefs
                    .edit()
                    .putString("equalizer_custom_gains_car", normalized.encodeGains())
                    .putFloat("equalizer_preamp_db_car", normalized.preampDb)
                    .putString("equalizer_preset_car", EqualizerPreset.CUSTOM.key)
                    .apply()
                carCustomEqualizer.value = normalized
                carEqualizerPreset.value = EqualizerPreset.CUSTOM.key
            }
        }
    }

    fun changeNormalizeVolume(value: Boolean) {
        prefs.edit().putBoolean("normalize_volume", value).apply()
        normalizeVolume.value = value
        val mode = when {
            !value -> LoudnessMode.OFF
            platform.supportsLoudnessAnalysis -> LoudnessMode.MEASURED
            else -> LoudnessMode.REPLAYGAIN
        }
        prefs.edit().putString("loudness_mode", mode.name).apply()
        loudnessMode.value = mode
        if (mode != LoudnessMode.MEASURED) cancelLoudnessRetries()
    }

    fun changeNormalizePreampDb(value: Float) {
        val preamp = value.coerceIn(-12f, 12f)
        prefs.edit().putFloat("normalize_preamp_db", preamp).apply()
        normalizePreampDb.value = preamp
    }

    fun changeLoudnessMode(mode: LoudnessMode) {
        val enabled = mode != LoudnessMode.OFF
        prefs.edit().putString("loudness_mode", mode.name).putBoolean("normalize_volume", enabled).apply()
        loudnessMode.value = mode
        normalizeVolume.value = enabled
        if (mode != LoudnessMode.MEASURED) cancelLoudnessRetries()
    }

    fun changeLoudnessTargetLufs(value: Float) {
        val target = loudnessTargetFrom(value)
        prefs.edit().putFloat("loudness_target_lufs", target).apply()
        loudnessTargetLufs.value = target
    }

    fun changeMoodContinuationMode(mode: MoodContinuationMode) {
        prefs.edit().putString(MoodContinuationMode.PREF_KEY, mode.key).apply()
        moodContinuationMode.value = mode
    }

    fun changeLoudnessCeilingDbtp(value: Float) {
        val ceiling = loudnessCeilingFrom(value)
        prefs.edit().putFloat("loudness_ceiling_dbtp", ceiling).apply()
        loudnessCeilingDbtp.value = ceiling
    }

    fun loudnessSettings(): LoudnessSettings {
        val mode = loudnessMode.value
        val ceiling = loudnessCeilingDbtp.value
        return LoudnessSettings(
            mode = mode,
            targetLufs = loudnessTargetLufs.value,
            preampDb = normalizePreampDb.value,
            albumMode = false,
            ceilingDbtp = ceiling,
            limiterHeadroomDb = limiterHeadroomFor(mode, ceiling),
        )
    }

    /**
     * Reads the car custom curve. Until the car profile is explicitly stored it mirrors the
     * device curve so switching surfaces never introduces an unexpected flat response.
     */
    private fun storedCarCustomEqualizer(): CustomEqualizer {
        val gains = prefs.getString("equalizer_custom_gains_car", null) ?: return customEqualizer.value
        return decodeCustomEqualizerOrNull(gains, prefs.getFloat("equalizer_preamp_db_car", 0f))
            ?: customEqualizer.value
    }

    /**
     * Reads the persisted mode and migrates it to the effective mode. ReplayGain-only is a
     * legacy/desktop mode; on a host with measured analysis it becomes MEASURED, which
     * prefers measured data and falls back to ReplayGain tags. When the mode was never
     * written, the legacy normalization flag decides so existing installs keep their state.
     */
    private fun storedLoudnessMode(): LoudnessMode {
        val modeKey = prefs.getString("loudness_mode", null)
        val stored =
            modeKey
                ?.takeUnless { it.isBlank() }
                ?.let { value ->
                    LoudnessMode.entries.firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
                }
        val hasStoredMode = !modeKey.isNullOrBlank()
        val hasLegacyChoice = prefs.contains("normalize_volume")
        val legacyEnabled = prefs.getBoolean("normalize_volume", false)
        val defaultOn = defaultLoudnessEnabled(hasStoredMode, hasLegacyChoice, platform.supportsLoudnessAnalysis)
        return migrateLoudnessMode(
            stored,
            legacyEnabled || defaultOn,
            platform.supportsLoudnessAnalysis,
        )
    }

    fun changeCrossfadeSeconds(value: Int) {
        val seconds = allowedCrossfadeSeconds(value)
        prefs.edit().putInt("crossfade_seconds", seconds).apply()
        crossfadeSeconds.value = seconds
        crossfadeState.value = CrossfadeUiState.IDLE
    }

    /** Local-only Automix toggle; never synced to LibrarySync or CloudSync. */
    fun changeAutomixEnabled(value: Boolean) {
        prefs.edit().putBoolean(AUTOMIX_ENABLED_PREF_KEY, value).apply()
        automixEnabled.value = value
    }

    /** Local-only Automix tempo tolerance; persisted normalized to the allowed values. */
    fun changeAutomixMaxTempoPercent(value: Int) {
        val percent = allowedAutomixMaxTempoPercent(value)
        prefs.edit().putInt(AUTOMIX_MAX_TEMPO_PERCENT_PREF_KEY, percent).apply()
        automixMaxTempoPercent.value = percent
    }

    fun changeRadioBufferSeconds(value: Int) {
        val seconds = allowedRadioBufferSeconds(value)
        prefs.edit().putInt("radio_buffer_seconds", seconds).apply()
        radioBufferSeconds.value = seconds
    }

    fun changeSetting(key: String, value: Any) = changeSettings(mapOf(key to value))

    fun changePlaybackOrder(order: PlaybackOrder) {
        val queue = playback
        if (queue != null) queue.setMode(order = order)
        else persistPlaybackMode(playbackMode.value.copy(order = order))
    }

    fun persistPlaybackMode(value: PlaybackMode) {
        val mode =
            if (value.random && value.repeat == Player.REPEAT_MODE_ALL)
                value.copy(repeat = Player.REPEAT_MODE_OFF)
            else value
        playbackMode.value = mode
        getSharedPreferences("playback_mode")
            .edit()
            .putString("order", mode.order.name)
            .putInt("repeat", mode.repeat)
            .apply()
    }

    fun changeSettings(values: Map<String, Any>) = action {
        preferencesChanging.withLock {
            awaitLibrary()
            if (!suppressCloudWrites) library.sync.settingsChanged(values)
            applyCloudPreferences(values)
        }
    }
        .also { preferencesSaving = it }

    suspend fun applyCloudPreferences(values: Map<String, Any>) {
        if (values["hide_duplicates"] == true)
            withContext(Dispatchers.Default) {
                val snapshot = library.state.value
                snapshot.duplicates
                snapshot.localRecordingCount
            }
        val edit = prefs.edit()
        for ((key, value) in values) {
            if (key !in LibrarySync.settings) continue
            when (value) {
                is Boolean -> edit.putBoolean(key, value)
                is Number -> edit.putInt(key, value.toInt())
                is String -> edit.putString(key, value)
            }
        }
        edit.apply()
        theme.value = prefs.getString("theme", "system") ?: "system"
        hideDuplicates.value = prefs.getBoolean("hide_duplicates", true)
        resumeLongAudio.value = prefs.getBoolean("resume_long_audio", true)
        resumeMinutes.value = prefs.getInt("resume_minutes", 30).coerceAtLeast(1)
        val locale = platform.locale.language
        if (language.value != locale) {
            language.value = locale
            AppText.languageChanged()
        }
        values["discard_listened"]?.let {
            listeningCache.setEnabled(it as Boolean, publish = false)
        }
    }

    fun cloudLibraryChanged(keys: Set<String>) {
        if (keys.any { it.startsWith("source/") || it.startsWith("profile/") }) action { refresh() }
    }

    fun track(id: String) = library.state.value.byId[id]

    internal fun forgetTrackBinding(id: String) {
        resolvedFiles.remove(id)
        thumbnails.remove(id)
    }

    suspend fun loadChats() {
        // Populate TDLib's own index. Typing in the picker must not cancel this job.
        for (list in listOf("chatListMain", "chatListArchive")) {
            while (true) {
                try {
                    telegram.request(json("loadChats", "chat_list" to json(list), "limit" to 100))
                } catch (e: TelegramException) {
                    if (e.code != 404) throw e
                    break
                }
                currentCoroutineContext().ensureActive()
            }
        }
        val me = telegram.request(json("getMe"))
        val saved =
            telegram.request(
                json("createPrivateChat", "user_id" to me.getLong("id"), "force" to false)
            )
        AppText.rememberSavedChat(saved.getLong("id"))
        telegram.chatRevision.update { it + 1 }
    }

    suspend fun searchChats(query: String, onServer: Boolean = false): List<ChatChoice> {
        val ids = linkedSetOf<Long>()
        val requests =
            if (query.isBlank())
                listOf("chatListMain", "chatListArchive").map {
                    json("getChats", "chat_list" to json(it), "limit" to Int.MAX_VALUE)
                }
            else
                listOf(
                    json(
                        if (onServer) "searchChatsOnServer" else "searchChats",
                        "query" to query,
                        "limit" to if (onServer) 100 else Int.MAX_VALUE,
                    )
                )
        for (request in requests) {
            val result = telegram.request(request, timeout = 8_000).getJSONArray("chat_ids")
            for (i in 0 until result.length()) ids += result.getLong(i)
        }
        val savedId = AppText.savedChatId
        if (
            !onServer &&
                savedId != 0L &&
                telegram.chats.containsKey(savedId) &&
                (query.isBlank() || tr(R.string.saved_messages).contains(query, ignoreCase = true))
        )
            ids += savedId
        val choices = mutableListOf<ChatChoice>()
        for (id in ids) {
            if (id in telegram.storageChats) continue
            currentCoroutineContext().ensureActive()
            val cached = telegram.chats[id]
            if (cached != null) {
                choices += cached
                continue
            }
            val chat = telegram.request(json("getChat", "chat_id" to id))
            if (chat.optJSONObject("type")?.kind() != "chatTypeSecret")
                choices += telegram.rememberChat(chat)
        }
        return choices
    }

    /**
     * Explicit initial setup only. Reuses an existing "MLib Archive" chat when possible;
     * otherwise creates a private channel and selects it as source and destination.
     */
    suspend fun createArchiveChannel(): ChatChoice {
        check(telegram.auth.value.type == "authorizationStateReady") {
            tr(R.string.telegram_required)
        }
        val existing =
            searchChats("MLib Archive").firstOrNull {
                it.title.equals("MLib Archive", ignoreCase = true) &&
                    !it.title.startsWith("mlib-", ignoreCase = true)
            }
        val choice =
            existing
                ?: telegram
                    .rememberChat(
                        telegram.request(
                            json(
                                "createNewSupergroupChat",
                                "title" to "MLib Archive",
                                "is_forum" to false,
                                "is_channel" to true,
                                "description" to "MLib music archive",
                                "message_auto_delete_time" to 0,
                                "for_import" to false,
                            )
                        )
                    )
        library.source(choice, true)
        prefs.edit()
            .putLong("acquisition_destination_${AppText.savedChatId}", choice.id)
            .apply()
        library.reload()
        return choice
    }

    suspend fun addPublicChat(value: String) {
        val name =
            value
                .trim()
                .removePrefix("https://t.me/")
                .removePrefix("http://t.me/")
                .removePrefix("@")
                .substringBefore('/')
        require(name.matches(Regex("[A-Za-z0-9_]{4,}"))) { tr(R.string.channel_name_required) }
        val chat = telegram.request(json("searchPublicChat", "username" to name))
        val choice = telegram.rememberChat(chat)
        library.source(choice, true)
    }

    suspend fun refresh() = scanning.withLock {
        awaitLibrary()
        if (telegram.auth.value.type != "authorizationStateReady") return@withLock
        scanJob = currentCoroutineContext().job
        busy.value = true
        try {
            profiles.currentUser()
            for (profile in library.state.value.profiles.filter { it.selected }) {
                try {
                    profiles.load(profile.id, force = true)
                } catch (e: Exception) {
                    if (e is CancellationException || (e as? TelegramException)?.code == 429)
                        throw e
                    notices.emit("${profile.title}: ${friendly(e)}")
                }
            }
            refreshSources(library.state.value.sources)
        } finally {
            busy.value = false
            scanJob = null
            withContext(NonCancellable) { library.reload() }
        }
    }

    /**
     * Register [destination] and refresh only what acquisition dedup needs before forwarding:
     * the destination always (full history if incomplete, catch-up otherwise), plus complete
     * chat sources when cross-source dedup is enabled. Incomplete non-destination sources are
     * left to their existing snapshot to avoid a surprise full-history scan.
     */
    suspend fun refreshForDedup(destination: ChatChoice, destinationOnly: Boolean) =
        scanning.withLock {
            awaitLibrary()
            if (telegram.auth.value.type != "authorizationStateReady") return@withLock
            scanJob = currentCoroutineContext().job
            busy.value = true
            try {
                // Register first: this also reloads so the new source is visible below.
                library.source(destination, true)
                val sources = library.state.value.sources
                if (sources.any { it.id == destination.id }) {
                    val ids =
                        AcquisitionDedup.dedupRefreshSourceIds(
                            destinationId = destination.id,
                            sourceIds = sources.map { it.id },
                            completeIds = sources.filter { it.complete }.map { it.id },
                            destinationOnly = destinationOnly,
                        )
                    refreshSources(sources.filter { it.id in ids }, documents = false)
                }
            } finally {
                busy.value = false
                scanJob = null
                withContext(NonCancellable) { library.reload() }
            }
        }

    private suspend fun refreshSources(
        sources: List<Source>,
        documents: Boolean = true,
        errors: MutableList<String>? = null,
    ) {
        for (source in sources) {
            for (document in if (documents) listOf(false, true) else listOf(false)) {
                val cursor = if (document) source.documentCursor else source.cursor
                val complete = if (document) source.documentsComplete else source.complete
                var newest = if (document) source.documentNewest else source.newest
                try {
                    if (!complete) {
                        // Upgrade/resume the old one-page library without resetting its cursor.
                        if (newest == 0L && cursor != 0L) {
                            newest =
                                library.state.value.tracks
                                    .asSequence()
                                    .filter { it.chatId == source.id && it.document == document }
                                    .maxOfOrNull { it.messageId } ?: 0L
                            library.newest(source.id, newest, document)
                        }
                        val first =
                            scanPages(source, document, fromMessage = cursor, history = true)
                        if (cursor == 0L) newest = first
                    }
                    // Advance the catch-up boundary only after every intervening page is saved.
                    val latest = scanPages(source, document, cutoff = newest)
                    library.newest(source.id, maxOf(newest, latest), document)
                } catch (e: Exception) {
                    if (e is CancellationException || (e as? TelegramException)?.code == 429)
                        throw e
                    val detail = "${source.title}: ${friendly(e)}"
                    errors?.add(detail)
                    notices.emit(detail)
                }
            }
        }
    }

    private suspend fun scanPages(
        source: Source,
        document: Boolean,
        fromMessage: Long = 0,
        cutoff: Long = 0,
        history: Boolean = false,
        query: String = "",
    ): Long {
        var from = fromMessage
        var newest = 0L
        var publishedAt = 0L
        do {
            currentCoroutineContext().ensureActive()
            if (library.state.value.sources.none { it.id == source.id }) break
            val response =
                telegram.request(
                    json(
                        "searchChatMessages",
                        "chat_id" to source.id,
                        "topic_id" to null,
                        "query" to query,
                        "sender_id" to null,
                        "from_message_id" to from,
                        "offset" to 0,
                        "limit" to 100,
                        "filter" to
                            json(
                                if (document) "searchMessagesFilterDocument"
                                else "searchMessagesFilterAudio"
                            ),
                    )
                )
            val messages = response.getJSONArray("messages")
            val pageNewest =
                (0 until messages.length()).maxOfOrNull {
                    messages.getJSONObject(it).getLong("id")
                } ?: 0L
            newest = maxOf(newest, pageNewest)
            val sourceTitle =
                library.state.value.sources.firstOrNull { it.id == source.id }?.title
                    ?: source.title
            val tracks =
                withContext(Dispatchers.Default) {
                    (0 until messages.length()).mapNotNull {
                        parseTrack(messages.getJSONObject(it), sourceTitle)
                    }
                }
            library.upsert(tracks)
            val next = response.getLong("next_from_message_id")
            check(next == 0L || next != from) {
                tr(R.string.history_stalled)
            }
            if (history) {
                if (from == 0L) library.newest(source.id, newest, document)
                library.cursor(source.id, next, next == 0L, document)
            }
            val now = System.nanoTime() / 1_000_000
            if (now - publishedAt >= 500 || next == 0L) {
                library.reload()
                publishedAt = now
            }
            if (next == 0L || cutoff > 0 && next <= cutoff) break
            from = next
        } while (true)
        library.reload()
        return newest
    }

    suspend fun searchMusic(query: String) = scanning.withLock {
        if (query.isBlank() || telegram.auth.value.type != "authorizationStateReady")
            return@withLock
        busy.value = true
        scanJob = currentCoroutineContext().job
        try {
            for (source in library.state.value.sources) for (document in listOf(false, true)) {
                scanPages(source, document, query = query)
            }
            notices.emit(tr(R.string.chat_search_complete))
        } finally {
            busy.value = false
            scanJob = null
            withContext(NonCancellable) { library.reload() }
        }
    }

    internal fun parseTrack(
        message: JSONObject,
        title: String,
        origin: TelegramOriginLink? = null,
    ): Track? {
        val content = message.optJSONObject("content") ?: return null
        val document = content.kind() == "messageDocument"
        val audio = content.optJSONObject(if (document) "document" else "audio") ?: return null
        if (
            document &&
                !audio.optString("mime_type").startsWith("audio/") &&
                audio.optString("file_name").substringAfterLast('.').lowercase() !in
                    setOf("mp3", "m4a", "flac", "ogg", "opus", "aac", "wav", "aiff", "alac")
        )
            return null
        val file = audio.getJSONObject(if (document) "document" else "audio")
        telegram.updateFile(file)
        val chat = message.getLong("chat_id")
        val msg = message.getLong("id")
        val id = "$chat:$msg"
        val previous = track(id)
        val thumbnail =
            audio
                .optJSONObject(if (document) "thumbnail" else "album_cover_thumbnail")
                ?.optJSONObject("file")
        var art = ""
        thumbnail?.let {
            telegram.updateFile(it)
            val local = it.optJSONObject("local")
            if (local?.optBoolean("is_downloading_completed") == true) art = local.optString("path")
        }
        thumbnails[id] = thumbnail?.getInt("id") ?: 0
        resolvedFiles[id] = file.getInt("id")
        val local = file.optJSONObject("local")
        return Track(
            id,
            chat,
            msg,
            file.getInt("id"),
            audio.optString("title").ifBlank {
                previous?.title
                    ?: audio.optString("file_name").substringBeforeLast('.').ifBlank {
                        tr(R.string.audio_recording)
                    }
            },
            audio.optString("performer").ifBlank { previous?.artist.orEmpty() },
            audio.optInt("duration").takeIf { it > 0 } ?: previous?.duration ?: 0,
            file.optLong("size"),
            title,
            message.optLong("date"),
            art,
            if (local?.optBoolean("is_downloading_completed") == true) local.optString("path")
            else "",
            document = document,
            fileKey = file.optJSONObject("remote")?.optString("unique_id").orEmpty(),
            remoteId = file.optJSONObject("remote")?.optString("id").orEmpty(),
            originChatId = origin?.chatId ?: 0L,
            originMessageId = origin?.messageId ?: 0L,
        )
    }

    internal fun parseProfileAudio(audio: JSONObject, profile: UserProfile, position: Int): Track {
        val file = audio.getJSONObject("audio")
        telegram.updateFile(file)
        val key = file.getJSONObject("remote").getString("unique_id")
        require(key.isNotEmpty()) { tr(R.string.profile_audio_unavailable) }
        val id = profileTrackId(profile.id, key)
        val previous = track(id)
        val thumbnail = audio.optJSONObject("album_cover_thumbnail")?.optJSONObject("file")
        thumbnail?.let(telegram::updateFile)
        thumbnails[id] = thumbnail?.getInt("id") ?: 0
        resolvedFiles[id] = file.getInt("id")
        val local = file.optJSONObject("local")
        val cover = thumbnail?.optJSONObject("local")
        return Track(
            id = id,
            chatId = 0,
            messageId = 0,
            fileId = file.getInt("id"),
            title =
                audio.optString("title").ifBlank {
                    audio.optString("file_name").substringBeforeLast('.').ifBlank {
                        tr(R.string.audio_recording)
                    }
                },
            artist = audio.optString("performer"),
            duration = audio.optInt("duration"),
            size = file.optLong("size"),
            source = profile.title,
            date = previous?.date ?: System.currentTimeMillis() / 1000,
            art =
                if (cover?.optBoolean("is_downloading_completed") == true) cover.optString("path")
                else "",
            path =
                if (local?.optBoolean("is_downloading_completed") == true) local.optString("path")
                else "",
            saved = false,
            fileKey = key,
            remoteId = file.getJSONObject("remote").getString("id"),
            profileUserId = profile.id,
            profilePosition = position,
        )
    }

    internal suspend fun handleFileComplete(id: Int, path: String) {
        val suppressed = cancelledCompletions[id]
        if (suppressed != null && (suppressed.isEmpty() || path.isEmpty() || suppressed == path)) {
            cancelledCompletions.remove(id, suppressed)
            return
        }
        val artwork = artworkFiles.remove(id)
        if (artwork != null) {
            library.art(artwork, path)
            artworkChanges.trySend(Unit)
        } else {
            val bound = library.file(id, path)
            if (bound) {
                listeningCache.signal()
                withContext(Dispatchers.IO) {
                    val tracks =
                        library.state.value.tracks.filter {
                            it.fileId == id && it.document && it.duration == 0
                        }
                    if (tracks.isNotEmpty()) {
                        val metadata = platform.metadata(path)
                        val updatedTracks = tracks.map {
                            it.copy(
                                duration = (metadata.duration / 1000).toInt(),
                                title = metadata.title.takeIf { s -> s.isNotBlank() } ?: it.title,
                                artist = metadata.artist.takeIf { s -> s.isNotBlank() } ?: it.artist,
                            )
                        }
                        library.upsert(updatedTracks)
                        if (metadata.album.isNotBlank()) {
                            val albumArtist = metadata.artist.ifBlank { updatedTracks.first().artist }
                            if (albumArtist.isNotBlank()) {
                                library.createOrUpdateAlbum(
                                    title = metadata.album,
                                    artist = albumArtist,
                                    tracks = updatedTracks.map { it.id },
                                    year = metadata.year,
                                    coverUrl = updatedTracks.firstOrNull { it.art.isNotBlank() }?.art.orEmpty(),
                                    genre = metadata.genre,
                                    isAutoDetected = true,
                                )
                            }
                        }
                    }
                    // The resolver must observe the completed download even when no metadata
                    // update was needed.
                    library.reload()
                }
                withContext(Dispatchers.Main.immediate) { playback?.onFileReady(id) }
            }
            // Main stream->complete trigger: measure while the cache still holds the file.
            // Always request even if the path was already bound or catalog size differed; a
            // late completion event must still upgrade a pending streaming measurement.
            val completedFile = File(path)
            val usablePath =
                path.isNotEmpty() && completedFile.isFile && completedFile.length() > 0L
            if (usablePath) {
                library.state.value.tracks.filter { it.fileId == id }.forEach {
                    bumpLoudnessAvailability(it.id)
                    invalidateCrossfadeEnvelope(it.id)
                    cancelLoudnessRetry(it.id)
                    requestTrackLoudness(it.id)
                    invalidateMixAnalysis(it.id)
                    if (playback?.isMixQueueActive() == true) {
                        requestMixAnalysis(it.id)
                    }
                }
            }
        }
    }

    private suspend fun handleUpdate(update: JSONObject) {
        when (update.kind()) {
            "updateChatTitle" -> {
                val id = update.getLong("chat_id")
                val title = update.getString("title")
                if (library.state.value.sources.any { it.id == id && it.title != title })
                    library.sourceTitle(id, title)
            }
            "spotygramFileComplete" -> {
                val id = update.getInt("id")
                val path = update.getString("path")
                if (telegram.fileCompletions.take(id, path)) handleFileComplete(id, path)
            }
            "updateNewMessage" -> {
                val message = update.getJSONObject("message")
                val source =
                    library.state.value.sources.firstOrNull { it.id == message.optLong("chat_id") }
                        ?: return
                parseTrack(message, source.title)?.let {
                    library.upsert(listOf(it))
                    library.reload()
                }
            }
            "updateMessageContent" -> {
                val existing =
                    track("${update.getLong("chat_id")}:${update.getLong("message_id")}") ?: return
                resolvedFiles.remove(existing.id)
                val message =
                    telegram.request(
                        json(
                            "getMessage",
                            "chat_id" to existing.chatId,
                            "message_id" to existing.messageId,
                        )
                    )
                parseTrack(message, existing.source)?.let {
                    library.upsert(listOf(it))
                    library.reload()
                }
            }
            "updateDeleteMessages" ->
                if (update.optBoolean("is_permanent")) {
                    val chatId = update.getLong("chat_id")
                    val ids = update.getJSONArray("message_ids")
                    val messageIds = (0 until ids.length()).map { ids.getLong(it) }
                    messageIds.forEach { resolvedFiles.remove("$chatId:$it") }
                    library.unavailable(chatId, messageIds)
                }
        }
    }

    /**
     * Telegram can deliver a permanent-delete update and later still return the message
     * (for example after a resync or a chat migration). A stale available=false record then
     * appears in playlists as "message deleted" even though the message exists.
     *
     * Re-check unavailable records when a playlist/album is opened and restore them if the
     * message can still be fetched. Also reconcile stale temporary-message rows locally
     * (and validate those with a possible confirmed sibling when online) without marking
     * healthy rows unavailable.
     */
    suspend fun revalidateUnavailable(candidates: List<Track>): Int {
        var changed = 0
        val temporaryIds =
            candidates
                .filter { TrackIdentityRepair.isTemporaryCandidate(it) }
                .map { it.id }
                .toSet()
        if (temporaryIds.isNotEmpty()) {
            val reconciled =
                library.reconcileStaleTracks(
                    includeTemporaryIds = true,
                    scopeTrackIds = temporaryIds,
                )
            changed += reconciled.relinked
            if (reconciled.relinked > 0 || reconciled.removed > 0) pruneResolvedFiles()
        }
        val online =
            telegram.auth.value.type == "authorizationStateReady" &&
                telegramOnline(telegram.connection.value)
        if (!online) return changed
        val current = library.state.value
        val suspicious =
            candidates
                .asSequence()
                .mapNotNull { current.byId[it.id] }
                .filter { track ->
                    track.available &&
                        !track.imported &&
                        track.profileUserId == 0L &&
                        track.chatId > 0L &&
                        !track.local &&
                        library.confirmedSiblingFor(track) != null
                }
                .distinctBy { it.id }
                .take(20)
                .toList()
        if (suspicious.isNotEmpty()) {
            val staleIds = linkedSetOf<String>()
            for (track in suspicious) {
                val key = "available:${track.id}"
                if (!revalidating.add(key)) continue
                try {
                    telegram.request(
                        json(
                            "getMessage",
                            "chat_id" to track.chatId,
                            "message_id" to track.messageId,
                        ),
                        15_000L,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TelegramException) {
                    if (isPermanentMessageNotFound(e)) staleIds += track.id
                } catch (_: Exception) {
                } finally {
                    revalidating.remove(key)
                }
            }
            if (staleIds.isNotEmpty()) {
                val reconciled = library.reconcileStaleTracks(staleIds)
                changed += reconciled.relinked + reconciled.removed + reconciled.unavailable
                pruneResolvedFiles()
            }
        }
        val unavailableCandidates =
            library.state.value.byId.values.filter { track ->
                !track.available &&
                    !track.local &&
                    !track.imported &&
                    track.profileUserId == 0L &&
                    candidates.any { it.id == track.id }
            }
        for (track in unavailableCandidates.take(50)) {
            if (!revalidating.add(track.id)) continue
            try {
                val message =
                    try {
                        telegram.request(
                            json(
                                "getMessage",
                                "chat_id" to track.chatId,
                                "message_id" to track.messageId,
                            ),
                            20_000L,
                        )
                    } catch (e: TelegramException) {
                        continue
                    }
                val parsed = parseTrack(message, track.source) ?: continue
                library.upsert(
                    listOf(
                        parsed.copy(
                            saved = track.saved,
                            liked = track.liked,
                            path = track.path,
                        )
                    )
                )
                changed++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A transient failure must not turn a stale record into another permanent state.
            } finally {
                revalidating.remove(track.id)
            }
        }
        if (changed > 0) library.reload()
        return changed
    }

    private fun pruneResolvedFiles() {
        val present = library.state.value.byId
        resolvedFiles.keys.forEach { id -> if (id !in present) resolvedFiles.remove(id) }
    }

    private fun enqueueUnavailable(chatId: Long, messageIds: Collection<Long>) {
        if (chatId <= 0L) return
        val ids = messageIds.filter { it != 0L }
        if (ids.isEmpty()) return
        val set = pendingUnavailable.computeIfAbsent(chatId) { ConcurrentHashMap.newKeySet() }
        for (id in ids) {
            set.add(id)
            resolvedFiles.remove("$chatId:$id")
        }
        scheduleUnavailableFlush()
    }

    private fun scheduleUnavailableFlush() {
        synchronized(unavailableSchedule) {
            if (unavailableFlush?.isActive == true) return
            unavailableFlush =
                scope.launch {
                    try {
                        while (true) {
                            delay(50)
                            val batch = linkedMapOf<Long, Set<Long>>()
                            for (chat in pendingUnavailable.keys.toList()) {
                                val set = pendingUnavailable[chat] ?: continue
                                val ids = set.filter { it != 0L }.toSet()
                                if (ids.isNotEmpty()) batch[chat] = ids
                            }
                            if (batch.isEmpty()) break
                            var failed = false
                            for ((chat, ids) in batch) {
                                try {
                                    library.unavailable(chat, ids.toList())
                                    val pending = pendingUnavailable[chat] ?: continue
                                    ids.forEach { pending.remove(it) }
                                    if (pending.isEmpty()) pendingUnavailable.remove(chat, pending)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    failed = true
                                    platform.logPlaybackError(
                                        "unavailable-mark:${e.message.orEmpty().take(120)}"
                                    )
                                }
                            }
                            if (failed || pendingUnavailable.isEmpty()) break
                        }
                    } finally {
                        synchronized(unavailableSchedule) {
                            unavailableFlush = null
                            if (pendingUnavailable.isNotEmpty()) scheduleUnavailableFlush()
                        }
                    }
                }
        }
    }

    private suspend fun refreshSourcesForRepair(
        chatIds: Set<Long>,
        errors: MutableList<String>,
    ) {
        if (
            chatIds.isEmpty() ||
                telegram.auth.value.type != "authorizationStateReady" ||
                !telegramOnline(telegram.connection.value)
        )
            return
        scanning.withLock {
            awaitLibrary()
            val sources = library.state.value.sources.filter { it.id in chatIds }
            if (sources.isEmpty()) return@withLock
            scanJob = currentCoroutineContext().job
            busy.value = true
            try {
                refreshSources(sources, documents = true, errors = errors)
            } catch (e: Exception) {
                if (e is CancellationException || (e as? TelegramException)?.code == 429) throw e
                errors += friendly(e)
            } finally {
                busy.value = false
                scanJob = null
                withContext(NonCancellable) { library.reload() }
            }
        }
    }

    /**
     * User-triggered repair for old libraries: refresh involved sources when online,
     * reconcile stale temporary message rows with confirmed siblings, validate remaining
     * unavailable/stale references, and re-point unavailable playlist/album entries.
     */
    suspend fun repairUnavailableLibraryReport(): LibraryRepairReport {
        awaitLibrary()
        val errors = mutableListOf<String>()
        var restored = 0
        var relinked = 0
        var removed = 0
        var unavailable = 0
        var repaired = 0
        val before = library.state.value
        val collectionIds =
            (before.playlists.flatMap { it.tracks } + before.albums.flatMap { it.tracks }).toSet()
        val involvedChats =
            collectionIds
                .mapNotNull { before.byId[it] }
                .filter { it.chatId > 0L && it.profileUserId == 0L && !it.imported }
                .map { it.chatId }
                .toSet()
        refreshSourcesForRepair(involvedChats, errors)
        val local = library.reconcileStaleTracks()
        relinked += local.relinked
        removed += local.removed
        unavailable += local.unavailable
        errors += local.errors

        val online =
            telegram.auth.value.type == "authorizationStateReady" &&
                telegramOnline(telegram.connection.value)
        if (online) {
            val current = library.state.value
            val afterIds =
                (current.playlists.flatMap { it.tracks } + current.albums.flatMap { it.tracks })
                    .toSet()
            val candidates =
                afterIds
                    .asSequence()
                    .mapNotNull { current.byId[it] }
                    .filter { track ->
                        track.available &&
                            track.chatId > 0L &&
                            track.profileUserId == 0L &&
                            !track.imported &&
                            !(track.local && validAudioCopy(track.path, track.size))
                    }
                    .distinctBy { it.id }
                    .take(200)
                    .toList()
            val missingIds = linkedSetOf<String>()
            for (track in candidates) {
                if (!revalidating.add(track.id)) continue
                try {
                    telegram.request(
                        json(
                            "getMessage",
                            "chat_id" to track.chatId,
                            "message_id" to track.messageId,
                        ),
                        15_000L,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: TelegramException) {
                    if (isPermanentMessageNotFound(e)) missingIds += track.id
                    else errors += "${track.title}: ${friendly(e)}"
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    errors += "${track.title}: ${friendly(e)}"
                } finally {
                    revalidating.remove(track.id)
                }
            }
            if (missingIds.isNotEmpty()) {
                val reconciled = library.reconcileStaleTracks(missingIds)
                relinked += reconciled.relinked
                removed += reconciled.removed
                unavailable += reconciled.unavailable
                errors += reconciled.errors
            }
        }
        restored +=
            revalidateUnavailable(
                library.state.value.tracks.filter {
                    !it.available && !it.local && !it.imported && it.profileUserId == 0L
                }
            )
        for (playlist in library.state.value.playlists) {
            repaired += library.repairPlaylistTracks(playlist.id)
        }
        for (album in library.state.value.albums) {
            repaired += library.repairAlbumTracks(album.id)
        }
        pruneResolvedFiles()
        return LibraryRepairReport(
            restored = restored,
            relinked = relinked,
            removed = removed,
            unavailable = unavailable,
            repaired = repaired,
            errors = errors.filter { it.isNotBlank() }.distinct(),
        )
    }

    suspend fun repairUnavailableLibrary(): Int = repairUnavailableLibraryReport().total

    suspend fun resolve(track: Track, publish: Boolean = true): Int {
        if (track.imported) return 0
        resolvedFiles[track.id]?.let {
            return it
        }
        return try {
            if (track.profileUserId != 0L) {
                profiles.resolve(track)
            } else {
                val response =
                    telegram.request(
                        json(
                            "getMessage",
                            "chat_id" to track.chatId,
                            "message_id" to track.messageId,
                        )
                    )
                val parsed =
                    parseTrack(response, track.source)
                        ?: error(tr(R.string.message_audio_missing))
                cancelledCompletions.remove(parsed.fileId)
                library.upsert(listOf(parsed))
                if (publish) library.reload() else artworkChanges.trySend(Unit)
                parsed.fileId
            }
        } catch (e: Throwable) {
            if (e is CancellationException && e !is TimeoutCancellationException) throw e
            resolvedFiles.remove(track.id)
            platform.logPlaybackError("resolve ${trackFailureLog(track, e)}")
            if (isPermanentMessageNotFound(e))
                enqueueUnavailable(track.chatId, listOf(track.messageId))
            throw e
        }
    }

    suspend fun loadArtwork(track: Track) {
        ensureArtwork(track)
    }

    /**
     * Resolves a track thumbnail on demand with bounded waiting, per-track coalescing and
     * explicit completion reconciliation. Existing callers keep [loadArtwork] semantics.
     */
    suspend fun ensureArtwork(
        track: Track,
        timeoutMs: Long = ARTWORK_TIMEOUT_MS,
    ): ArtworkResult {
        if (track.art.isNotBlank()) return ArtworkResult.Ready(track.art)
        if (
            track.imported ||
                !track.available ||
                telegram.auth.value.type != "authorizationStateReady"
        ) {
            return ArtworkResult.Unavailable
        }
        val key = track.id
        val now = System.currentTimeMillis()
        artworkNoThumbnail[key]?.let { until ->
            if (until > now) return ArtworkResult.NoThumbnail
            if (artworkNoThumbnail.remove(key, until)) {
                thumbnails.remove(key)
                resolvedFiles.remove(key)
            }
        }
        var leader = false
        val deferred =
            artworkInFlight.computeIfAbsent(key) {
                leader = true
                CompletableDeferred()
            }
        if (!leader) {
            return withTimeoutOrNull(timeoutMs.coerceAtLeast(1)) { deferred.await() }
                ?: ArtworkResult.Unavailable
        }
        var result: ArtworkResult = ArtworkResult.Unavailable
        try {
            result =
                withTimeoutOrNull(timeoutMs.coerceAtLeast(1)) {
                        artworkSlots.withPermit { resolveArtworkLeader(track, timeoutMs) }
                    } ?: ArtworkResult.Unavailable
            return result
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) throw e
            return ArtworkResult.Unavailable
        } catch (_: Throwable) {
            return ArtworkResult.Unavailable
        } finally {
            artworkInFlight.remove(key, deferred)
            deferred.complete(result)
        }
    }

    private suspend fun resolveArtworkLeader(
        track: Track,
        timeoutMs: Long,
    ): ArtworkResult {
        val startedAt = System.nanoTime()
        fun remainingMs(): Long =
            (timeoutMs - (System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)

        if (!thumbnails.containsKey(track.id)) {
            val remaining = remainingMs()
            if (remaining <= 0L) return ArtworkResult.Unavailable
            val resolved =
                withTimeoutOrNull(remaining) {
                    resolve(track, publish = false)
                    true
                } ?: return ArtworkResult.Unavailable
            if (!resolved) return ArtworkResult.Unavailable
        }
        val thumbId = thumbnails[track.id] ?: 0
        if (thumbId == 0) {
            artworkNoThumbnail[track.id] =
                System.currentTimeMillis() + ARTWORK_NO_THUMBNAIL_TTL_MS
            return ArtworkResult.NoThumbnail
        }
        val ready = telegram.files[thumbId]?.takeIf { it.complete && it.path.isNotBlank() }
        if (ready != null) {
            persistTrackArtwork(track.id, ready.path)
            return ArtworkResult.Ready(ready.path)
        }
        artworkFiles.getOrPut(thumbId) { ConcurrentHashMap.newKeySet() }.add(track.id)
        try {
            val remaining = remainingMs()
            if (remaining > 0L) {
                try {
                    withTimeoutOrNull(remaining) { awaitThumbnailDownload(thumbId) }
                } catch (e: CancellationException) {
                    if (e !is TimeoutCancellationException) throw e
                } catch (_: Throwable) {
                    // A transient download failure is retried on the next request.
                }
            }
            // Completion may land between the initial check and the revision wait, or just
            // after a timeout. Always reconcile against the current file state.
            val completed =
                telegram.files[thumbId]?.takeIf { it.complete && it.path.isNotBlank() }
                    ?: return ArtworkResult.Unavailable
            persistTrackArtwork(track.id, completed.path)
            return ArtworkResult.Ready(completed.path)
        } finally {
            artworkFiles[thumbId]?.let { pending ->
                pending.remove(track.id)
                if (pending.isEmpty()) artworkFiles.remove(thumbId, pending)
            }
        }
    }

    private suspend fun awaitThumbnailDownload(thumbId: Int) {
        if (telegram.files[thumbId]?.complete == true) return
        var leader = false
        val gate =
            thumbnailInFlight.computeIfAbsent(thumbId) {
                leader = true
                CompletableDeferred()
            }
        if (!leader) {
            gate.await()
            return
        }
        try {
            if (telegram.files[thumbId]?.complete == true) return
            telegram.download(thumbId, priority = 1)
            telegram.fileRevision.first { telegram.files[thumbId]?.complete == true }
        } finally {
            thumbnailInFlight.remove(thumbId, gate)
            gate.complete(Unit)
        }
    }

    private suspend fun persistTrackArtwork(trackId: String, path: String) {
        library.art(listOf(trackId), path)
        artworkChanges.trySend(Unit)
    }

    suspend fun download(ids: List<String>) {
        check(!musicCache.state.value.clearing) { tr(R.string.cache_clearing) }
        val wasTemporary = ids.any { track(it)?.temporary == true }
        listeningCache.retain(ids)
        val valid = ids.filter { track(it)?.let { t -> !t.local && t.available } == true }
        if (valid.isEmpty()) {
            if (wasTemporary) notices.emit(tr(R.string.saved_on_device))
            return
        }
        library.enqueue(valid)
        platform.startDownloads(this)
    }

    internal suspend fun cancelPendingDownloadsFor(ids: Collection<String>) {
        val targets = ids.filter { it.isNotBlank() }.toSet()
        if (targets.isEmpty()) return
        val active = downloading.value.trackId
        val pending = runCatching { library.pending() }.getOrDefault(emptyList())
        val needsStop = active in targets || pending.any { it in targets }
        val hadService = downloadService != null
        if (needsStop) {
            try {
                downloadService?.cancelForCacheCleanup()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        for (id in targets) library.dequeue(id)
        if (needsStop && hadService) {
            val remaining =
                runCatching { library.pending().any { it !in targets } }.getOrDefault(false)
            if (remaining) runCatching { platform.startDownloads(this) }
        }
    }

    internal fun noteLocalCopyRemoved(
        track: Track,
        fileId: Int?,
        paths: Collection<String>,
    ) {
        val ids = linkedSetOf(track.id)
        val fileIds = linkedSetOf<Int>()
        if (fileId != null && fileId > 0) fileIds += fileId
        if (track.fileId > 0) fileIds += track.fileId
        if (::library.isInitialized) {
            for (candidate in library.state.value.tracks) {
                if (candidate.imported) continue
                if (
                    (track.path.isNotEmpty() && candidate.path == track.path) ||
                        (track.fileKey.isNotEmpty() && candidate.fileKey == track.fileKey)
                ) {
                    ids += candidate.id
                    if (candidate.fileId > 0) fileIds += candidate.fileId
                }
            }
        }
        ids.forEach(::forgetTrackBinding)
        val path = paths.firstOrNull().orEmpty()
        for (id in fileIds) {
            cancelledCompletions[id] = path
            telegram.fileCompletions.take(id)
        }
    }

    suspend fun removeLocal(track: Track) {
        val summary = removeLocalTracks(listOf(track))
        val failure = summary.failed.firstOrNull()
        if (failure != null) {
            error(
                failure.message.ifBlank {
                    when (failure.reason) {
                        LocalRemovalReason.FILE_IN_USE -> tr(R.string.audio_in_use)
                        else -> tr(R.string.file_unavailable)
                    }
                }
            )
        }
    }

    suspend fun removeLocalTracks(tracks: List<Track>): LocalRemovalSummary =
        deletionMutex.withLock {
            if (tracks.isEmpty()) return@withLock LocalRemovalSummary()
            val plan = withContext(Dispatchers.IO) { TrackDeletion.plan(tracks) }
            val stateTracks = library.state.value.tracks
            val copyPaths = plan.copies.flatMap { it.paths }.toSet()
            val copyKeys = plan.copies.flatMap { it.fileKeys }.toSet()
            val aliasIds =
                if (copyPaths.isEmpty() && copyKeys.isEmpty()) emptyList()
                else
                    stateTracks
                        .asSequence()
                        .filter { candidate ->
                            !candidate.imported &&
                                ((candidate.path.isNotEmpty() && candidate.path in copyPaths) ||
                                    (candidate.fileKey.isNotEmpty() && candidate.fileKey in copyKeys))
                        }
                        .map { it.id }
                        .toList()
            val removedQueueIds =
                (plan.imported.map { it.track.id } +
                        plan.copies.flatMap { it.trackIds } +
                        aliasIds)
                    .filter { it.isNotBlank() }
                    .distinct()
            val pendingIds = (plan.copies.flatMap { it.trackIds } + aliasIds).distinct()
            if (pendingIds.isNotEmpty())
                withContext(Dispatchers.IO) { cancelPendingDownloadsFor(pendingIds) }
            val queue = playback
            if (queue != null && removedQueueIds.isNotEmpty()) {
                try {
                    withContext(Dispatchers.Main.immediate) {
                        queue.removeTracks(removedQueueIds, suppressMoodContinuation = true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    try {
                        queue.removeTracks(removedQueueIds, suppressMoodContinuation = true)
                    } catch (e2: CancellationException) {
                        throw e2
                    } catch (_: Exception) {
                    }
                }
            }
            val failed = mutableListOf<LocalRemovalFailure>()
            val skipped = plan.skipped.toMutableList()
            var importedDeleted = 0
            if (plan.imported.isNotEmpty()) {
                val summary =
                    try {
                        library.removeImportedBatch(
                            plan.imported.map { it.track },
                            reloadAfter = false,
                        )
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        LocalRemovalSummary(
                            importedDeleted = 0,
                            copiesRemoved = 0,
                            failed =
                                plan.imported.map {
                                    TrackDeletion.failure(
                                        listOf(it.track),
                                        LocalRemovalReason.DELETE_FAILED,
                                        friendly(e),
                                    )
                                },
                        )
                    }
                importedDeleted += summary.importedDeleted
                failed += summary.failed
                skipped += summary.skipped
                val failedIds = summary.failed.flatMap { it.trackIds }.toSet()
                val skippedIds = summary.skipped.flatMap { it.trackIds }.toSet()
                for (item in plan.imported) {
                    if (item.track.id !in failedIds && item.track.id !in skippedIds)
                        forgetTrackBinding(item.track.id)
                }
            }
            var copiesRemoved = 0
            withContext(Dispatchers.IO) {
                for (copy in plan.copies) {
                    val base = copy.representative
                    val representative =
                        if (base.fileKey.isBlank() && copy.fileKeys.isNotEmpty())
                            base.copy(fileKey = copy.fileKeys.first())
                        else base
                    val outcome =
                        try {
                            listeningCache.removeCopyOutcome(representative, reload = false)
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            CopyRemovalOutcome(
                                removed = false,
                                reason = LocalRemovalReason.DELETE_FAILED,
                                message = friendly(e),
                            )
                        }
                    if (outcome.removed) {
                        copiesRemoved++
                        copy.trackIds.forEach(::forgetTrackBinding)
                    } else {
                        failed +=
                            LocalRemovalFailure(
                                trackIds = copy.trackIds,
                                titles = copy.titles,
                                reason =
                                    outcome.reason.ifBlank { LocalRemovalReason.DELETE_FAILED },
                                message = outcome.message,
                            )
                    }
                }
                if (importedDeleted > 0 || copiesRemoved > 0) library.reload()
            }
            LocalRemovalSummary(
                importedDeleted = importedDeleted,
                copiesRemoved = copiesRemoved,
                failed = failed.toList(),
                skipped = skipped.toList(),
            )
        }

    /**
     * Full library removal optionally paired with Telegram deletion. Remote source/destination
     * messages and own-profile audio are removed first; only tracks whose remote and local
     * cleanup succeed are hard-deleted with permanent sync tombstones in one batch. A failed
     * local cleanup keeps that row without a tombstone, so retrying treats already-deleted
     * Telegram messages as success.
     */
    suspend fun removeLibraryTracks(
        tracks: List<Track>,
        deleteFromTelegram: Boolean = false,
    ): LibraryRemovalSummary =
        deletionMutex.withLock {
            if (tracks.isEmpty()) return@withLock LibraryRemovalSummary.EMPTY
            val storedBotChatId = prefs.getLong(MUSIC_BOT_CHAT_ID_KEY, 0L)
            val botChatId =
                if (storedBotChatId != 0L) storedBotChatId
                else if (deleteFromTelegram) telegram.resolveMusicBotChatId()
                else 0L
            val storageChatIds =
                buildSet {
                    addAll(telegram.storageChats)
                    telegram.chats.forEach { (id, chat) ->
                        if (
                            chat.title.startsWith("mlib-", ignoreCase = true) ||
                                (botChatId == 0L &&
                                    chat.title.equals("MusicsHuntersbot", ignoreCase = true))
                        )
                            add(id)
                    }
                }
            val plan =
                withContext(Dispatchers.IO) {
                    LibraryRemoval.plan(
                        tracks,
                        botChatId = botChatId,
                        storageChatIds = storageChatIds,
                    )
                }
            val inputIds = tracks.map { it.id }.filter { it.isNotBlank() }.distinct()
            val selectedIds = plan.items.map { it.track.id }.toSet()
            if (tracks.isNotEmpty()) {
                for (track in tracks) {
                    if (track.id.isNotBlank()) forgetTrackBinding(track.id)
                    if (track.fileId > 0) {
                        cancelledCompletions[track.fileId] = track.path
                        telegram.fileCompletions.take(track.fileId)
                    }
                }
                withContext(Dispatchers.IO) { cancelPendingDownloadsFor(inputIds) }
            }
            val queue = playback
            if (queue != null && selectedIds.isNotEmpty()) {
                val queueIds = selectedIds.toList()
                try {
                    withContext(Dispatchers.Main.immediate) {
                        queue.removeTracks(queueIds, suppressMoodContinuation = true)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    try {
                        queue.removeTracks(queueIds, suppressMoodContinuation = true)
                    } catch (e2: CancellationException) {
                        throw e2
                    } catch (_: Exception) {
                    }
                }
            }
            val failed = mutableListOf<LibraryRemovalFailure>()
            var telegramMessagesDeleted = 0
            var profileAudioRemoved = 0
            val eligible = mutableListOf<LibraryRemovalItem>()
            if (deleteFromTelegram) {
                val outcomes =
                    if (plan.targets.isNotEmpty()) {
                        withContext(Dispatchers.IO) {
                            telegram.deleteMessagesConfirmed(plan.targets)
                        }
                    } else emptyMap()
                telegramMessagesDeleted =
                    outcomes.values.count { it == TelegramDeleteOutcome.DELETED }
                for (item in plan.items) {
                    if (item.kind == LibraryRemovalKind.PROFILE) continue
                    if (item.targets.isEmpty()) {
                        eligible += item
                        continue
                    }
                    var failedOutcome: TelegramDeleteOutcome? = null
                    for (target in item.targets) {
                        val outcome =
                            outcomes[target.chatId to target.messageId]
                                ?: TelegramDeleteOutcome.FAILED_OTHER
                        if (!TelegramDeletionRules.isSuccess(outcome) && failedOutcome == null)
                            failedOutcome = outcome
                    }
                    if (failedOutcome != null) {
                        val reason = LibraryRemoval.outcomeReason(failedOutcome)
                        failed +=
                            LibraryRemoval.failure(item.track, reason, failedOutcome.name)
                    } else {
                        eligible += item
                    }
                }
                val profileItems = plan.profiles
                if (profileItems.isNotEmpty()) {
                    val ownId =
                        withContext(Dispatchers.IO) { profiles.resolveCurrentUserId() }
                    for (item in profileItems) {
                        val track = item.track
                        if (ownId != 0L && track.profileUserId != ownId) {
                            failed +=
                                LibraryRemoval.failure(
                                    track,
                                    LocalRemovalReason.PROFILE_NOT_OWNER,
                                    "Profile track belongs to another user",
                                )
                            continue
                        }
                        val outcome =
                            try {
                                withContext(Dispatchers.IO) {
                                    profiles.removeOwnProfileAudioFromLibrary(track)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                failed +=
                                    LibraryRemoval.failure(
                                        track,
                                        LocalRemovalReason.TELEGRAM_OTHER,
                                        "Profile removal failed",
                                    )
                                continue
                            }
                        if (TelegramDeletionRules.isSuccess(outcome)) {
                            if (outcome == TelegramDeleteOutcome.DELETED) profileAudioRemoved++
                            eligible += item
                        } else {
                            val reason =
                                if (outcome == TelegramDeleteOutcome.FAILED_PERMISSION) {
                                    if (ownId != 0L && ownId == track.profileUserId)
                                        LocalRemovalReason.TELEGRAM_PERMISSION
                                    else LocalRemovalReason.PROFILE_NOT_OWNER
                                } else {
                                    LibraryRemoval.outcomeReason(outcome)
                                }
                            failed += LibraryRemoval.failure(track, reason, outcome.name)
                        }
                    }
                }
            } else {
                eligible += plan.items
            }
            val cleaned = mutableListOf<LibraryRemovalItem>()
            val stateTracks = library.state.value.tracks
            withContext(Dispatchers.IO) {
                for (item in eligible) {
                    val track = item.track
                    when (item.kind) {
                        LibraryRemovalKind.IMPORTED,
                        LibraryRemovalKind.GHOST_IMPORTED -> {
                            val outcome = library.deleteImportedAudioFile(track)
                            if (outcome.removed) {
                                cleaned += item
                            } else {
                                val reason =
                                    outcome.reason.ifBlank {
                                        LocalRemovalReason.AUDIO_DELETE_FAILED
                                    }
                                failed +=
                                    LibraryRemoval.failure(
                                        track,
                                        reason,
                                        LibraryRemoval.detail(reason),
                                    )
                            }
                        }
                        LibraryRemovalKind.LOCAL_COPY,
                        LibraryRemovalKind.PROFILE -> {
                            if (track.path.isBlank()) {
                                cleaned += item
                            } else {
                                val removedIds =
                                    cleaned.map { it.track.id }.toSet() + track.id
                                val shared =
                                    library.hasRetainedLocalAlias(track, removedIds) ||
                                        sharesCanonicalCopyWithRetained(
                                            track,
                                            removedIds,
                                            stateTracks,
                                        )
                                if (shared) {
                                    cleaned += item
                                } else {
                                    val outcome =
                                        listeningCache.removeLibraryCopyOutcome(
                                            track,
                                            excludeIds = removedIds,
                                        )
                                    if (outcome.removed) {
                                        cleaned += item
                                    } else {
                                        val reason =
                                            outcome.reason.ifBlank {
                                                LocalRemovalReason.DELETE_FAILED
                                            }
                                        failed +=
                                            LibraryRemoval.failure(
                                                track,
                                                reason,
                                                LibraryRemoval.detail(reason),
                                            )
                                    }
                                }
                            }
                        }
                        LibraryRemovalKind.STREAM_ONLY -> cleaned += item
                        LibraryRemovalKind.INVALID -> Unit
                    }
                }
            }
            var removed = emptyList<LibraryRemovalItem>()
            if (cleaned.isNotEmpty()) {
                try {
                    library.removeLibraryBatch(cleaned.map { it.track }, reloadAfter = false)
                    removed = cleaned
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    for (item in cleaned) {
                        failed +=
                            LibraryRemoval.failure(
                                item.track,
                                LocalRemovalReason.LIBRARY_DELETE_FAILED,
                                "Library row could not be deleted",
                            )
                    }
                }
            }
            if (removed.isNotEmpty()) {
                removed.forEach { forgetTrackBinding(it.track.id) }
                library.reload()
            }
            var importedDeleted = 0
            var copiesRemoved = 0
            var streamOnlyRemoved = 0
            for (item in removed) {
                when (item.kind) {
                    LibraryRemovalKind.IMPORTED,
                    LibraryRemovalKind.GHOST_IMPORTED -> importedDeleted++
                    LibraryRemovalKind.LOCAL_COPY -> copiesRemoved++
                    LibraryRemovalKind.STREAM_ONLY -> streamOnlyRemoved++
                    LibraryRemovalKind.PROFILE,
                    LibraryRemovalKind.INVALID -> Unit
                }
            }
            LibraryRemovalSummary(
                libraryRemoved = removed.size,
                importedDeleted = importedDeleted,
                copiesRemoved = copiesRemoved,
                streamOnlyRemoved = streamOnlyRemoved,
                telegramMessagesDeleted = telegramMessagesDeleted,
                profileAudioRemoved = profileAudioRemoved,
                failed = failed.toList(),
                skipped = plan.skipped,
                removedTrackIds = removed.map { it.track.id },
            )
        }

    private fun sharesCanonicalCopyWithRetained(
        track: Track,
        excludeIds: Set<String>,
        stateTracks: List<Track>,
    ): Boolean {
        if (track.path.isBlank()) return false
        val canonical = TrackDeletion.canonicalPath(track.path) ?: track.path
        return stateTracks.any { other ->
            other.id !in excludeIds &&
                other.id != track.id &&
                other.path.isNotBlank() &&
                (other.path == track.path ||
                    (TrackDeletion.canonicalPath(other.path) ?: other.path) == canonical)
        }
    }

    suspend fun messageLink(track: Track): String {
        if (track.chatId > 0) {
            val serverId = track.messageId shr 20
            require(serverId in 1..Int.MAX_VALUE.toLong()) { tr(R.string.message_unavailable) }
            return platform.personalMessageLink(track.chatId, serverId, AppText.savedChatId)
        }
        return telegram
            .request(
                json(
                    "getMessageLink",
                    "chat_id" to track.chatId,
                    "message_id" to track.messageId,
                    "media_timestamp" to 0,
                    "for_album" to false,
                    "in_message_thread" to false,
                )
            )
            .getString("link")
    }

    suspend fun suggestAlbumCovers(title: String, artist: String): List<String> = withContext(Dispatchers.IO) {
        val term = listOf(artist, title).filter(String::isNotBlank).joinToString(" ")
        require(term.isNotBlank()) { tr(R.string.album_search_required) }
        val suggestions = linkedSetOf<String>()
        fun fetch(url: String, parse: (JSONObject) -> Unit) {
            val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            try {
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                connection.setRequestProperty("User-Agent", "MLib/1.0")
                if (connection.responseCode in 200..299) parse(JSONObject(connection.inputStream.bufferedReader().use { it.readText() }))
            } finally { connection.disconnect() }
        }
        val encoded = java.net.URLEncoder.encode(term, Charsets.UTF_8.name())
        runCatching {
            fetch("https://itunes.apple.com/search?term=$encoded&entity=album&limit=15") { json ->
                val results = json.optJSONArray("results") ?: JSONArray()
                for (i in 0 until results.length()) {
                    val artwork = results.optJSONObject(i)?.optString("artworkUrl100").orEmpty()
                    if (artwork.startsWith("https://")) suggestions += artwork.replace("100x100bb", "600x600bb")
                }
            }
        }
        runCatching {
            fetch("https://api.deezer.com/search/album?q=$encoded&limit=15") { json ->
                val results = json.optJSONArray("data") ?: JSONArray()
                for (i in 0 until results.length()) {
                    val cover = results.optJSONObject(i)?.optString("cover_xl").orEmpty()
                    if (cover.startsWith("https://")) suggestions += cover
                }
            }
        }
        suggestions.take(20)
    }

    suspend fun enrichAlbum(album: Album): AlbumEnrichment? = withContext(Dispatchers.IO) {
        val term =
            listOf(album.artist, album.title).filter(String::isNotBlank).joinToString(" ").trim()
        if (term.isBlank()) return@withContext null
        val encoded = java.net.URLEncoder.encode(term, Charsets.UTF_8.name())
        var result = AlbumEnrichment()
        fun fetch(url: String, parse: (JSONObject) -> Unit) {
            val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            try {
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                connection.setRequestProperty("User-Agent", "MLib/1.0")
                if (connection.responseCode in 200..299) {
                    val body = connection.inputStream.bufferedReader().use { it.readText() }
                    if (body.length <= 1_000_000) parse(JSONObject(body))
                }
            } finally {
                connection.disconnect()
            }
        }
        runCatching {
            fetch("https://itunes.apple.com/search?term=$encoded&entity=album&limit=1") { json ->
                val item = json.optJSONArray("results")?.optJSONObject(0) ?: return@fetch
                result =
                    result.copy(
                        title = item.optString("collectionName").ifBlank { result.title },
                        artist = item.optString("artistName").ifBlank { result.artist },
                        year =
                            item.optString("releaseDate").take(4)
                                .takeIf { it.length == 4 && it.all(Char::isDigit) }
                                .orEmpty()
                                .ifBlank { result.year },
                        genre = item.optString("primaryGenreName").ifBlank { result.genre },
                        coverUrl =
                            item.optString("artworkUrl100")
                                .replace("100x100bb", "600x600bb")
                                .ifBlank { result.coverUrl },
                    )
            }
        }
        if (result.coverUrl.isBlank() || result.year.isBlank()) {
            runCatching {
                fetch("https://api.deezer.com/search/album?q=$encoded&limit=1") { json ->
                    val item = json.optJSONArray("data")?.optJSONObject(0) ?: return@fetch
                    result =
                        result.copy(
                            title = item.optString("title").ifBlank { result.title },
                            artist =
                                item.optJSONObject("artist")?.optString("name").orEmpty()
                                    .ifBlank { result.artist },
                            year =
                                item.optString("release_date").take(4)
                                    .takeIf { it.length == 4 && it.all(Char::isDigit) }
                                    .orEmpty()
                                    .ifBlank { result.year },
                            coverUrl = item.optString("cover_xl").ifBlank { result.coverUrl },
                        )
                }
            }
        }
                result.takeUnless { it.isEmpty }
    }

    /**
     * One combined preview: M1 local tags/platform metadata/album first, then M2 providers only
     * for fields that are still empty. Nothing is written. [onStage] reports
     * [METADATA_STAGE_LOCAL] or [METADATA_STAGE_ONLINE]; [onProgress] is the online done/total.
     * With an empty [providers] set the online stage is skipped and the result is local-only.
     */
    suspend fun previewAllMetadata(
        providers: Set<MetadataProvider>,
        onStage: (stage: String) -> Unit = {},
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): CombinedMetadataPreview {
        onStage(METADATA_STAGE_LOCAL)
        val local = withContext(Dispatchers.IO) { library.previewMissingMetadata() }
        currentCoroutineContext().ensureActive()
        if (providers.isEmpty()) {
            return combineMetadataPreviews(local, null, emptySet())
        }
        onStage(METADATA_STAGE_ONLINE)
        val state = library.state.value
        val tracks = tracksWithLocalFills(state.tracks, local)
        val online =
            withContext(Dispatchers.IO) {
                metadataEnrichment.preview(tracks, state.albums, providers, onProgress)
            }
        currentCoroutineContext().ensureActive()
        return combineMetadataPreviews(local, online, providers)
    }

    /** Applies a combined preview through the single M1 job/undo/sync path. */
    suspend fun applyAllMetadata(preview: CombinedMetadataPreview): Int =
        library.applyMissingMetadata(preview.fill)

    /**
     * Explicitly starts the combined preview. A Running or Ready job is kept as-is so the
     * one-button action cannot start a second background run or discard a finished preview.
     */
    fun startMetadataJob(providers: Set<MetadataProvider>) {
        when (metadataJob.value) {
            is MetadataJobState.Running,
            is MetadataJobState.Ready -> return
            else -> Unit
        }
        platform.startMetadataJob(this, providers.map { it.name }.toSet())
    }

    /**
     * Runs the combined preview and publishes progress. The caller owns the coroutine: the
     * desktop platform launches it in [scope], while Android runs it inside the foreground
     * service. Cancellation leaves the state Idle and removes any half-written pending file.
     */
    suspend fun runMetadataJob(
        providers: Set<String>,
        onStage: (stage: String) -> Unit = {},
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val job = currentCoroutineContext()[Job]
        metadataJobJob?.takeIf { it !== job }?.cancel()
        metadataJobJob = job
        val selected = MetadataProvider.entries.filter { it.name in providers }.toSet()
        var stage = METADATA_STAGE_LOCAL
        var done = 0
        var total = 0
        fun publish() {
            metadataJob.value = MetadataJobState.Running(stage, done, total)
        }
        publish()
        try {
            val preview =
                previewAllMetadata(
                    selected,
                    onStage = { value ->
                        stage = value
                        done = 0
                        total = 0
                        publish()
                        onStage(value)
                    },
                    onProgress = { current, count ->
                        done = current
                        total = count
                        publish()
                        onProgress(current, count)
                    },
                )
            val createdAt = System.currentTimeMillis()
            val ready = MetadataJobState.Ready(preview, createdAt)
            runCatching {
                withContext(Dispatchers.IO) { metadataPendingStore.save(preview, createdAt) }
            }
            metadataJob.value = ready
        } catch (e: CancellationException) {
            metadataJob.value = MetadataJobState.Idle
            withContext(NonCancellable + Dispatchers.IO) { metadataPendingStore.delete() }
            throw e
        } catch (e: Exception) {
            metadataJob.value = MetadataJobState.Failed(friendly(e))
        } finally {
            if (metadataJobJob === job) metadataJobJob = null
        }
    }

    /** Cancels a running job, clears the state and removes the pending preview. */
    fun cancelMetadataJob() {
        metadataJobJob?.cancel()
        metadataJobJob = null
        metadataJob.value = MetadataJobState.Idle
        runCatching { metadataPendingStore.delete() }
    }

    /**
     * Applies the Ready preview exactly once, then clears it. Returns the number of changed
     * fields, matching [applyAllMetadata].
     */
    suspend fun applyMetadataJob(): Int {
        val ready = metadataJob.value as? MetadataJobState.Ready ?: return 0
        val applied = applyAllMetadata(ready.preview)
        metadataJob.value = MetadataJobState.Idle
        withContext(Dispatchers.IO) { runCatching { metadataPendingStore.delete() } }
        return applied
    }

    /** Reloads a persisted Ready preview when no live job state has been set. */
    fun reloadMetadataJob() {
        if (metadataJob.value !is MetadataJobState.Idle) return
        val stored = metadataPendingStore.load() ?: return
        metadataJob.value = MetadataJobState.Ready(stored.preview, stored.createdAt)
    }

    /** Drops a Ready or Failed preview without writing anything. */
    fun discardMetadataJob() {
        metadataJobJob?.cancel()
        metadataJobJob = null
        metadataJob.value = MetadataJobState.Idle
        runCatching { metadataPendingStore.delete() }
    }

    /**
     * Explicitly starts per-track loudness analysis. A running job is kept as-is so the
     * action cannot start two analyses or reset progress. Android runs the job inside a
     * foreground service; the desktop/server default runs it in [scope].
     */
    fun startLoudnessJob(trackIds: Set<String>? = null) {
        if (loudnessJob.value is LoudnessJobState.Running) return
        platform.startLoudnessJob(this, trackIds)
    }

    /**
     * Analyzes the selected local tracks and caches one complete record per payload.
     *
     * A PENDING row is written before each measurement so an interrupted run is retried, but
     * no partial result is ever stored. Success writes READY with the BS.1770 values; a null
     * result writes UNSUPPORTED and an exception writes ERROR. Albums whose aggregate actually
     * changed are refreshed once at the end, followed by a single playback notification; the
     * run itself never changes the playback mode or the Settings UI.
     */
    suspend fun runLoudnessJob(
        trackIds: Set<String>? = null,
        onProgress: (done: Int, total: Int, title: String) -> Unit = { _, _, _ -> },
    ) {
        val job = currentCoroutineContext()[Job]
        loudnessJobJob?.takeIf { it !== job }?.cancel()
        loudnessJobJob = job
        var analyzed = 0
        var failed = 0
        val analyzedTrackIds = ArrayList<String>()
        val unsupportedTrackIds = ArrayList<String>()
        val analyzedAlbumIds = LinkedHashSet<String>()
        try {
            val (candidates, store) =
                withContext(Dispatchers.IO) {
                    val state = library.state.value
                    val source =
                        if (trackIds == null) state.localTracks
                        else state.tracks.filter { it.id in trackIds }
                    val store = library.loudnessStore()
                    fun recordFor(track: Track): LoudnessTrackRecord? {
                        if (track.fileKey.isNotEmpty()) return store.track("fk:${track.fileKey}")
                        val hash = sha256File(File(track.path)) ?: return null
                        return store.track("sha256:$hash")
                    }
                    selectLoudnessCandidates(source, ::recordFor) to store
                }
            val total = candidates.size
            var done = 0
            fun publish(title: String) {
                loudnessJob.value = LoudnessJobState.Running(done, total, title)
            }
            publish("")
            for (track in candidates) {
                currentCoroutineContext().ensureActive()
                publish(track.title)
                val file = File(track.path)
                val fileKey = track.fileKey
                val contentHash =
                    if (fileKey.isEmpty()) withContext(Dispatchers.IO) { sha256File(file) }
                    else ""
                if (contentHash == null || (fileKey.isEmpty() && contentHash.isEmpty())) {
                    failed++
                } else {
                    val contentKey = loudnessContentKey(fileKey, contentHash)
                    val size = withContext(Dispatchers.IO) { file.length() }
                    val mtime = withContext(Dispatchers.IO) { file.lastModified() }
                    val base =
                        LoudnessTrackRecord(
                            contentKey = contentKey,
                            fileKey = fileKey,
                            contentHash = contentHash,
                            sourceSize = size,
                            sourceMtime = mtime,
                        )
                    withContext(Dispatchers.IO) {
                        store.linkTrack(track.id, contentKey)
                        store.upsertTrack(base.copy(status = LoudnessStatus.PENDING))
                    }
                    // Serialize the decode with on-demand analysis so two runs never read
                    // audio at the same time.
                    when (
                        loudnessAnalysis.withLock {
                            measureLoudness(store, base, file, track.id)
                        }
                    ) {
                        LoudnessStatus.READY -> {
                            analyzed++
                            analyzedTrackIds.add(track.id)
                            library.state.value.albumIdByTrack[track.id]?.let {
                                analyzedAlbumIds.add(it)
                            }
                        }
                        LoudnessStatus.UNSUPPORTED -> {
                            failed++
                            unsupportedTrackIds.add(track.id)
                        }
                        else -> failed++
                    }
                }
                done++
                publish(track.title)
                onProgress(done, total, track.title)
            }
            loudnessJob.value = LoudnessJobState.Done(analyzed, failed)
            // A completed album can now be aggregated from its freshly measured members. The
            // refresh is changed-only, so an unchanged aggregate writes nothing.
            var albumChanged = false
            if (analyzedAlbumIds.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    for (albumId in analyzedAlbumIds) {
                        if (refreshAlbumLoudnessIfPossible(albumId, notify = false)) {
                            albumChanged = true
                        }
                    }
                }
            }
            // A bulk run that wrote new measurements, terminal UNSUPPORTED records (so the
            // resolver drops its pending fallback) or changed an album invalidates the
            // memoized target and refreshes the audible/next gain exactly once (the queue
            // defers while a crossfade is active).
            val changedTrackIds = analyzedTrackIds + unsupportedTrackIds
            if (changedTrackIds.isNotEmpty() || albumChanged) {
                val changedTrackId =
                    changedTrackIds.singleOrNull().takeIf { it != null && !albumChanged }
                withContext(Dispatchers.Main.immediate) {
                    playback?.onGainDataChanged(changedTrackId)
                }
            }
        } catch (e: CancellationException) {
            loudnessJob.value = LoudnessJobState.Idle
            throw e
        } catch (e: Exception) {
            loudnessJob.value = LoudnessJobState.Failed(shortLoudnessError(e))
        } finally {
            if (loudnessJobJob === job) loudnessJobJob = null
        }
    }

    /** Cancels a running analysis, resets the state and asks the platform to stop its job. */
    fun cancelLoudnessJob() {
        loudnessJobJob?.cancel()
        loudnessJobJob = null
        loudnessJob.value = LoudnessJobState.Idle
        platform.cancelLoudnessJob(this)
    }

    /**
     * Measures [file] and persists the outcome for [base]. Success writes READY; a truly
     * unsupported format writes UNSUPPORTED; a thrown failure or a retryable platform outcome
     * writes ERROR and counts against the bounded retry gate for this payload fingerprint.
     * The caller must have written the PENDING row first.
     */
    private suspend fun measureLoudness(
        store: LoudnessStore,
        base: LoudnessTrackRecord,
        file: File,
        trackId: String? = null,
    ): LoudnessStatus {
        var outcome: LoudnessAnalyzeOutcome? = null
        var exception: Exception? = null
        try {
            outcome = withContext(Dispatchers.IO) { platform.analyzeLoudnessOutcome(file) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            exception = e
        }
        val failure = exception
        val result = outcome
        val retryKey = loudnessRetryKey(base.contentKey, base.sourceSize, base.sourceMtime)
        val status =
            when {
                failure != null -> {
                    withContext(Dispatchers.IO) {
                        store.upsertTrack(
                            base.copy(
                                status = LoudnessStatus.ERROR,
                                error = shortLoudnessError(failure),
                            )
                        )
                    }
                    LoudnessStatus.ERROR
                }
                result is LoudnessAnalyzeOutcome.Success -> {
                    val analysis = result.analysis
                    withContext(Dispatchers.IO) {
                        store.upsertTrack(
                            base.copy(
                                lufs = analysis.lufs.takeIf { it.isFinite() },
                                truePeakDbtp = analysis.truePeakDbtp.takeIf { it.isFinite() },
                                samplePeakDbfs = analysis.samplePeakDbfs.takeIf { it.isFinite() },
                                analysisVersion = analysis.analysisVersion,
                                analyzedAt = System.currentTimeMillis(),
                                status = LoudnessStatus.READY,
                            )
                        )
                        if (trackId != null && analysis.envelope != null) {
                            saveCrossfadeEnvelope(trackId, base, analysis.envelope)
                        }
                    }
                    LoudnessStatus.READY
                }
                result is LoudnessAnalyzeOutcome.Retryable -> {
                    val reason = result.reason.take(200).ifBlank { "retryable analysis failure" }
                    withContext(Dispatchers.IO) {
                        store.upsertTrack(
                            base.copy(status = LoudnessStatus.ERROR, error = reason)
                        )
                    }
                    LoudnessStatus.ERROR
                }
                else -> {
                    val reason =
                        (result as? LoudnessAnalyzeOutcome.Unsupported)?.reason.orEmpty().take(200)
                    withContext(Dispatchers.IO) {
                        store.upsertTrack(
                            base.copy(status = LoudnessStatus.UNSUPPORTED, error = reason)
                        )
                    }
                    LoudnessStatus.UNSUPPORTED
                }
            }
        when (status) {
            LoudnessStatus.READY,
            LoudnessStatus.UNSUPPORTED -> {
                loudnessErrorAttempts.remove(retryKey)
                loudnessErrorLastAttempt.remove(retryKey)
            }
            LoudnessStatus.ERROR -> {
                loudnessErrorAttempts.merge(retryKey, 1) { old, _ -> old + 1 }
                loudnessErrorLastAttempt[retryKey] = System.currentTimeMillis()
            }
            LoudnessStatus.PENDING -> Unit
        }
        if (trackId != null) bumpLoudnessAvailability(trackId)
        return status
    }

    /**
     * Requests a background measurement for one track when the host can decode audio.
     *
     * Only [LoudnessMode.MEASURED] needs a measured analysis; ReplayGain uses tags. The bulk
     * job excludes streams, so on-demand requests are never starved by a running bulk job;
     * the shared analysis mutex still prevents concurrent decodes. A duplicate request for
     * the same track in flight collapses into the first one. Playback never waits on it.
     */
    fun requestTrackLoudness(trackId: String) {
        if (!platform.supportsLoudnessAnalysis) return
        if (loudnessSettings().mode != LoudnessMode.MEASURED) return
        if (!loudnessInFlight.add(trackId)) return
        scope.launch(Dispatchers.IO) {
            try {
                ensureTrackLoudness(trackId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                loudnessInFlight.remove(trackId)
            }
        }
    }

    /**
     * Measures one track from its complete local/TDLib file unless a current record already
     * matches the source. Partial downloads are skipped, but a missing/partial source or a
     * retryable failure schedules a bounded backoff retry so streaming tracks recover when
     * their cache file completes. A current UNSUPPORTED record is terminal; a current ERROR
     * record is retried up to [LOUDNESS_ERROR_RETRY_MAX_ATTEMPTS] per payload fingerprint
     * before resolving as terminal fallback. Old [LOUDNESS_ANALYSIS_VERSION] records are
     * always reanalyzed.
     *
     * Returns true only when a new READY measurement was stored. A fresh measurement refreshes
     * the album aggregate and asks playback to re-resolve the current and next gain; a READY
     * reuse or link-only call never notifies.
     */
    suspend fun ensureTrackLoudness(
        trackId: String,
        requireEnvelope: Boolean = false,
    ): Boolean =
        ensureTrackLoudnessResult(trackId, requireEnvelope, scheduleRetry = true) ==
            LoudnessEnsureOutcome.MEASURED

    private suspend fun ensureTrackLoudnessResult(
        trackId: String,
        requireEnvelope: Boolean,
        scheduleRetry: Boolean,
    ): LoudnessEnsureOutcome {
        if (!platform.supportsLoudnessAnalysis) return LoudnessEnsureOutcome.REUSED
        if (loudnessSettings().mode != LoudnessMode.MEASURED) return LoudnessEnsureOutcome.REUSED
        val track = track(trackId) ?: return LoudnessEnsureOutcome.REUSED
        val outcome =
            withContext(Dispatchers.IO) {
                val files =
                    try {
                        telegram.files
                    } catch (_: Throwable) {
                        emptyMap<Int, FileState>()
                    }
                val file = loudnessSourceFile(track, files) ?: return@withContext LoudnessEnsureOutcome.MISSING_FILE
                val store = library.loudnessStore()
                val envelopeStore =
                    runCatching { library.crossfadeEnvelopeStore }.getOrNull()
                val fileKey = track.fileKey
                val contentHash =
                    if (fileKey.isEmpty()) sha256File(file) ?: return@withContext LoudnessEnsureOutcome.RETRYABLE
                    else ""
                val contentKey = loudnessContentKey(fileKey, contentHash)
                val size = file.length()
                val mtime = file.lastModified()
                if (size <= 0L) return@withContext LoudnessEnsureOutcome.MISSING_FILE
                val retryKey = loudnessRetryKey(contentKey, size, mtime)
                fun current(record: LoudnessTrackRecord?): Boolean =
                    record != null &&
                        record.analysisVersion == LOUDNESS_ANALYSIS_VERSION &&
                        record.sourceSize == size &&
                        (record.isPayloadKeyed() || record.sourceMtime == mtime)
                fun envelopeFresh(): Boolean {
                    if (!requireEnvelope) return true
                    val fresh =
                        envelopeStore?.getFresh(
                            trackId,
                            fileKey.trim(),
                            size,
                            mtime,
                            ENVELOPE_ANALYSIS_VERSION,
                        ) ?: return false
                    cacheCrossfadeEnvelope(fresh, track)
                    return true
                }
                fun reusable(record: LoudnessTrackRecord?): Boolean =
                    record != null &&
                        current(record) &&
                        when (record.status) {
                            LoudnessStatus.READY -> !requireEnvelope || envelopeFresh()
                            LoudnessStatus.UNSUPPORTED -> true
                            LoudnessStatus.ERROR -> !loudnessRetryAllowed(retryKey)
                            LoudnessStatus.PENDING -> false
                        }
                if (reusable(store.track(contentKey))) {
                    store.linkTrack(trackId, contentKey)
                    return@withContext LoudnessEnsureOutcome.REUSED
                }
                loudnessAnalysis.withLock {
                    // Another request may have finished this payload while waiting for the
                    // lock; never measure the same file twice. A running bulk job cannot
                    // cover a stream, so it must not block this path.
                    if (reusable(store.track(contentKey))) {
                        store.linkTrack(trackId, contentKey)
                        return@withLock LoudnessEnsureOutcome.REUSED
                    }
                    val base =
                        LoudnessTrackRecord(
                            contentKey = contentKey,
                            fileKey = fileKey,
                            contentHash = contentHash,
                            sourceSize = size,
                            sourceMtime = mtime,
                        )
                    store.linkTrack(trackId, contentKey)
                    store.upsertTrack(base.copy(status = LoudnessStatus.PENDING))
                    when (measureLoudness(store, base, file, trackId)) {
                        LoudnessStatus.READY -> LoudnessEnsureOutcome.MEASURED
                        LoudnessStatus.UNSUPPORTED -> LoudnessEnsureOutcome.UNSUPPORTED
                        else -> LoudnessEnsureOutcome.RETRYABLE
                    }
                }
            }
        if (outcome == LoudnessEnsureOutcome.MEASURED) {
            val albumId = library.state.value.albumIdByTrack[trackId]
            val albumChanged =
                if (albumId != null) {
                    withContext(Dispatchers.IO) {
                        refreshAlbumLoudnessIfPossible(albumId, notify = false)
                    }
                } else {
                    false
                }
            if (albumChanged) {
                withContext(Dispatchers.Main.immediate) {
                    playback?.onGainDataChanged()
                }
            } else {
                withContext(Dispatchers.Main.immediate) {
                    playback?.onGainDataChanged(trackId)
                }
            }
        } else if (outcome == LoudnessEnsureOutcome.UNSUPPORTED) {
            // The resolver must drop the pending fallback and learn that the current
            // UNSUPPORTED record is terminal, even though the fallback gain value is unchanged.
            withContext(Dispatchers.Main.immediate) {
                playback?.onGainDataChanged(trackId)
            }
        }
        if (
            scheduleRetry &&
                (outcome == LoudnessEnsureOutcome.MISSING_FILE ||
                    outcome == LoudnessEnsureOutcome.RETRYABLE)
        ) {
            scheduleLoudnessRetry(trackId, requireEnvelope)
        }
        return outcome
    }

    private fun cancelLoudnessRetry(trackId: String) {
        val keys = loudnessRetryScheduled.filter { it.startsWith("$trackId|") }
        for (key in keys) {
            loudnessRetryScheduled.remove(key)
            loudnessRetryJobs.remove(key)?.cancel()
        }
    }

    private fun cancelLoudnessRetries() {
        val jobs = loudnessRetryJobs.values.toList()
        loudnessRetryScheduled.clear()
        loudnessRetryJobs.clear()
        jobs.forEach { it.cancel() }
    }

    private fun scheduleLoudnessRetry(trackId: String, requireEnvelope: Boolean) {
        if (!platform.supportsLoudnessAnalysis) return
        if (loudnessSettings().mode != LoudnessMode.MEASURED) return
        val key = "$trackId|${if (requireEnvelope) 1 else 0}"
        if (!loudnessRetryScheduled.add(key)) return
        val job =
            scope.launch(Dispatchers.IO) {
                val self = coroutineContext[Job]
                val startedAt = System.nanoTime()
                try {
                    var attempt = 0
                    while (attempt < LOUDNESS_RETRY_MAX_ATTEMPTS) {
                        val elapsedMs =
                            (System.nanoTime() - startedAt) / 1_000_000L
                        if (elapsedMs >= LOUDNESS_RETRY_WINDOW_MS) break
                        val delayMs =
                            (LOUDNESS_RETRY_BASE_DELAY_MS shl attempt.coerceAtMost(10))
                                .coerceAtMost(LOUDNESS_RETRY_MAX_DELAY_MS)
                        attempt++
                        delay(delayMs)
                        if (!platform.supportsLoudnessAnalysis ||
                            loudnessSettings().mode != LoudnessMode.MEASURED
                        ) {
                            return@launch
                        }
                        if (track(trackId) == null) return@launch
                        if (!loudnessInFlight.add(trackId)) continue
                        val outcome =
                            try {
                                ensureTrackLoudnessResult(
                                    trackId,
                                    requireEnvelope,
                                    scheduleRetry = false,
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                LoudnessEnsureOutcome.RETRYABLE
                            } finally {
                                loudnessInFlight.remove(trackId)
                            }
                        if (
                            outcome != LoudnessEnsureOutcome.MISSING_FILE &&
                                outcome != LoudnessEnsureOutcome.RETRYABLE
                        ) {
                            return@launch
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    loudnessRetryScheduled.remove(key)
                    if (self != null) loudnessRetryJobs.remove(key, self)
                }
            }
        loudnessRetryJobs[key] = job
        if (!loudnessRetryScheduled.contains(key)) job.cancel()
    }

    /** Availability fingerprint included in playback prefetch keys to retry on changes. */
    internal fun loudnessAvailabilityKey(trackId: String): String {
        val track = runCatching { track(trackId) }.getOrNull()
        val state =
            try {
                track?.fileId?.takeIf { it > 0 }?.let { telegram.files[it] }
            } catch (_: Throwable) {
                null
            }
        val localLength =
            track?.path
                ?.takeIf { it.isNotEmpty() }
                ?.let { path ->
                    val file = File(path)
                    if (file.isFile) file.length() else -1L
                } ?: -1L
        val revision = loudnessAvailabilityRevisions[trackId] ?: 0L
        return buildString {
            append(track?.path.orEmpty())
            append('|')
            append(track?.size ?: 0)
            append('|')
            append(if (track?.available == true) 1 else 0)
            append('|')
            append(track?.fileKey.orEmpty())
            append('|')
            append(localLength)
            append('|')
            append(if (state?.complete == true) 1 else 0)
            append('|')
            append(state?.path.orEmpty())
            append('|')
            append(state?.size ?: 0)
            append('|')
            append(state?.downloaded ?: 0)
            append('|')
            append(if (loudnessRetryScheduled.any { it.startsWith("$trackId|") }) 1 else 0)
            append('|')
            append(revision)
        }
    }

    private fun bumpLoudnessAvailability(trackId: String) {
        loudnessAvailabilityRevisions.merge(trackId, 1L) { old, _ -> old + 1L }
    }

    private fun loudnessRetryKey(contentKey: String, size: Long, mtime: Long): String =
        "v$LOUDNESS_ANALYSIS_VERSION|$contentKey|$size|$mtime"

    private fun loudnessRetryAllowed(key: String): Boolean {
        if ((loudnessErrorAttempts[key] ?: 0) < LOUDNESS_ERROR_RETRY_MAX_ATTEMPTS) return true
        val last = loudnessErrorLastAttempt[key] ?: return false
        // A transient decoder/segment stall must not stay permanently stuck as terminal ERROR:
        // allow a slow retry after the cooldown with a fresh attempt budget.
        if (System.currentTimeMillis() - last < LOUDNESS_ERROR_RETRY_COOLDOWN_MS) return false
        loudnessErrorAttempts.remove(key)
        loudnessErrorLastAttempt.remove(key)
        return true
    }

    private fun envelopeRecordMatchesTrack(
        record: CrossfadeEnvelopeRecord,
        track: Track,
    ): Boolean =
        record.analysisVersion == ENVELOPE_ANALYSIS_VERSION &&
            record.fileKey.trim() == track.fileKey.trim() &&
            record.sourceSize == track.size

    private fun invalidateCrossfadeEnvelope(trackId: String) {
        synchronized(crossfadeEnvelopeLock) {
            crossfadeEnvelopeCache.remove(trackId)
            crossfadeEnvelopeValidated.remove(trackId)
        }
    }

    private fun cacheCrossfadeEnvelope(
        record: CrossfadeEnvelopeRecord,
        expectedTrack: Track? = null,
    ) {
        val id = record.trackId.trim()
        if (id.isEmpty() || record.analysisVersion != ENVELOPE_ANALYSIS_VERSION) return
        val current = expectedTrack ?: track(id) ?: return
        if (!envelopeRecordMatchesTrack(record, current)) return
        synchronized(crossfadeEnvelopeLock) {
            val latest = track(id) ?: return
            if (!envelopeRecordMatchesTrack(record, latest)) return
            crossfadeEnvelopeCache[id] = record
            crossfadeEnvelopeValidated[id] =
                CrossfadeEnvelopeValidation(
                    fileKey = latest.fileKey.trim(),
                    sourceSize = latest.size,
                    analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                    validatedAt = System.currentTimeMillis(),
                )
        }
    }

    private fun markCrossfadeEnvelopeChecked(trackId: String, track: Track) {
        synchronized(crossfadeEnvelopeLock) {
            crossfadeEnvelopeValidated[trackId] =
                CrossfadeEnvelopeValidation(
                    fileKey = track.fileKey.trim(),
                    sourceSize = track.size,
                    analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                    validatedAt = System.currentTimeMillis(),
                )
        }
    }

    private fun crossfadeEnvelopeNeedsValidation(
        trackId: String,
        track: Track,
        now: Long,
    ): Boolean {
        synchronized(crossfadeEnvelopeLock) {
            val cached = crossfadeEnvelopeCache[trackId]
            if (cached != null && !envelopeRecordMatchesTrack(cached, track)) {
                crossfadeEnvelopeCache.remove(trackId)
                crossfadeEnvelopeValidated.remove(trackId)
                return true
            }
            val validation = crossfadeEnvelopeValidated[trackId]
            if (validation != null) {
                val sameMetadata =
                    validation.analysisVersion == ENVELOPE_ANALYSIS_VERSION &&
                        validation.fileKey == track.fileKey.trim() &&
                        validation.sourceSize == track.size
                if (!sameMetadata) {
                    crossfadeEnvelopeValidated.remove(trackId)
                    return true
                }
                if (now - validation.validatedAt < CROSSFADE_ENVELOPE_REVALIDATE_MS) {
                    return false
                }
            }
            return true
        }
    }

    fun cachedCrossfadeEnvelope(trackId: String): TrackEnvelopeSummary? {
        val track = track(trackId) ?: return null
        val record =
            synchronized(crossfadeEnvelopeLock) {
                val cached = crossfadeEnvelopeCache[trackId] ?: return@synchronized null
                if (!envelopeRecordMatchesTrack(cached, track)) {
                    crossfadeEnvelopeCache.remove(trackId)
                    crossfadeEnvelopeValidated.remove(trackId)
                    return@synchronized null
                }
                cached
            } ?: return null
        return record.summary
    }

    fun requestCrossfadeEnvelope(trackId: String) {
        if (trackId.isBlank()) return
        if (loudnessSettings().mode == LoudnessMode.MEASURED && platform.supportsLoudnessAnalysis) {
            requestEnvelopeViaLoudness(trackId)
            return
        }
        if (!platform.supportsCrossfadeEnvelopeAnalysis) return
        requestSeparateCrossfadeEnvelope(trackId)
    }

    private fun requestEnvelopeViaLoudness(trackId: String) {
        val track = track(trackId) ?: return
        val now = System.currentTimeMillis()
        if (!crossfadeEnvelopeNeedsValidation(trackId, track, now)) return
        // The existing loudness request computes both values in one decode and persists the
        // envelope when it passes trackId to measureLoudness; let it handle this track.
        if (!loudnessInFlight.add(trackId)) {
            scheduleEnvelopeRetry(trackId)
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                ensureTrackLoudness(trackId, requireEnvelope = true)
                val current = runCatching { track(trackId) }.getOrNull()
                if (current != null) markCrossfadeEnvelopeChecked(trackId, current)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                loudnessInFlight.remove(trackId)
            }
        }
    }

    /**
     * A plain loudness request may already own [loudnessInFlight] without requiring the envelope
     * (for example reusing a READY record with no envelope). Wait briefly for it to clear so the
     * envelope request is not silently dropped, then claim the decode once with
     * requireEnvelope=true. Duplicate retries and cancellation are bounded and isolated per track.
     */
    private fun scheduleEnvelopeRetry(trackId: String) {
        if (!crossfadeEnvelopeRetryScheduled.add(trackId)) return
        scope.launch(Dispatchers.IO) {
            try {
                var attempts = 0
                while (attempts < CROSSFADE_ENVELOPE_RETRY_ATTEMPTS) {
                    delay(CROSSFADE_ENVELOPE_RETRY_STEP_MS)
                    attempts++
                    if (loudnessSettings().mode != LoudnessMode.MEASURED ||
                        !platform.supportsLoudnessAnalysis) return@launch
                    val track = runCatching { track(trackId) }.getOrNull() ?: return@launch
                    if (!crossfadeEnvelopeNeedsValidation(trackId, track, System.currentTimeMillis()))
                        return@launch
                    if (!loudnessInFlight.add(trackId)) continue
                    try {
                        ensureTrackLoudness(trackId, requireEnvelope = true)
                        val current = runCatching { track(trackId) }.getOrNull()
                        if (current != null) markCrossfadeEnvelopeChecked(trackId, current)
                    } finally {
                        loudnessInFlight.remove(trackId)
                    }
                    return@launch
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                crossfadeEnvelopeRetryScheduled.remove(trackId)
            }
        }
    }

    private fun requestSeparateCrossfadeEnvelope(trackId: String) {
        val track = track(trackId) ?: return
        val now = System.currentTimeMillis()
        if (!crossfadeEnvelopeNeedsValidation(trackId, track, now)) return
        if (!crossfadeEnvelopeInFlight.add(trackId)) return
        scope.launch(Dispatchers.IO) {
            try {
                loadCrossfadeEnvelope(trackId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                crossfadeEnvelopeInFlight.remove(trackId)
            }
        }
    }

    private suspend fun loadCrossfadeEnvelope(trackId: String) {
        val track = runCatching { track(trackId) }.getOrNull() ?: return
        val files = runCatching { telegram.files }.getOrNull() ?: return
        val store = runCatching { library.crossfadeEnvelopeStore }.getOrNull() ?: return
        val file = loudnessSourceFile(track, files)
        if (file == null) {
            markCrossfadeEnvelopeChecked(trackId, track)
            return
        }
        val fileKey = track.fileKey.trim()
        val size = file.length()
        val mtime = file.lastModified()
        val stored = store.getFresh(trackId, fileKey, size, mtime, ENVELOPE_ANALYSIS_VERSION)
        if (stored != null) {
            cacheCrossfadeEnvelope(stored, track)
            return
        }
        val existing = store.get(trackId)
        if (
            existing != null &&
                !existing.isFresh(fileKey, size, mtime, ENVELOPE_ANALYSIS_VERSION)
        ) {
            store.delete(trackId)
        }
        loudnessAnalysis.withLock {
            val lockedTrack = runCatching { track(trackId) }.getOrNull() ?: return@withLock
            val lockedFile = loudnessSourceFile(lockedTrack, files) ?: return@withLock
            if (
                lockedTrack.fileKey.trim() != fileKey ||
                    lockedTrack.size != track.size ||
                    lockedFile.length() != size ||
                    lockedFile.lastModified() != mtime
            ) {
                return@withLock
            }
            val cached =
                synchronized(crossfadeEnvelopeLock) { crossfadeEnvelopeCache[trackId] }
            if (
                cached != null &&
                    cached.isFresh(fileKey, size, mtime, ENVELOPE_ANALYSIS_VERSION) &&
                    envelopeRecordMatchesTrack(cached, lockedTrack)
            ) {
                markCrossfadeEnvelopeChecked(trackId, lockedTrack)
                return@withLock
            }
            val rechecked =
                store.getFresh(trackId, fileKey, size, mtime, ENVELOPE_ANALYSIS_VERSION)
            if (rechecked != null) {
                cacheCrossfadeEnvelope(rechecked, lockedTrack)
                return@withLock
            }
            val summary = platform.analyzeCrossfadeEnvelope(lockedFile)
            if (summary == null) {
                markCrossfadeEnvelopeChecked(trackId, lockedTrack)
                return@withLock
            }
            val analyzedTrack = runCatching { track(trackId) }.getOrNull()
            val analyzedFile =
                analyzedTrack?.let { loudnessSourceFile(it, files) }
                    ?: return@withLock
            if (
                analyzedTrack.fileKey.trim() != fileKey ||
                    analyzedTrack.size != track.size ||
                    analyzedFile.length() != size ||
                    analyzedFile.lastModified() != mtime
            ) {
                // The track or its source changed while decoding; discard the stale result
                // and let the next playback event re-request against the new metadata.
                return@withLock
            }
            val record =
                CrossfadeEnvelopeRecord(
                    trackId = trackId,
                    fileKey = fileKey,
                    sourceSize = size,
                    sourceMtime = mtime,
                    analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                    analyzedAt = System.currentTimeMillis(),
                    summary = summary,
                )
            if (store.put(record)) {
                cacheCrossfadeEnvelope(record, analyzedTrack)
            }
        }
    }

    private fun saveCrossfadeEnvelope(
        trackId: String,
        base: LoudnessTrackRecord,
        summary: TrackEnvelopeSummary,
    ) {
        val id = trackId.trim()
        if (id.isEmpty()) return
        val record =
            CrossfadeEnvelopeRecord(
                trackId = id,
                fileKey = base.fileKey.trim(),
                sourceSize = base.sourceSize,
                sourceMtime = base.sourceMtime,
                analysisVersion = ENVELOPE_ANALYSIS_VERSION,
                analyzedAt = System.currentTimeMillis(),
                summary = summary,
            )
        // A measurement can finish after the track changed; never let the late result
        // replace the current track's persisted cache entry.
        val currentTrack = runCatching { track(id) }.getOrNull() ?: return
        if (currentTrack.fileKey.trim() != record.fileKey) return
        val currentFile =
            runCatching { loudnessSourceFile(currentTrack, telegram.files) }.getOrNull()
                ?: return
        if (
            currentFile.length() != record.sourceSize ||
                currentFile.lastModified() != record.sourceMtime
        ) {
            return
        }
        val store = runCatching { library.crossfadeEnvelopeStore }.getOrNull()
        if (store?.put(record) == true) {
            cacheCrossfadeEnvelope(record, currentTrack)
        }
    }


    private fun mixAnalysisRecordMatchesTrack(
        record: MixAnalysisRecord,
        track: Track,
    ): Boolean {
        val id = record.trackId.trim()
        if (id.isEmpty() || id != track.id.trim()) return false
        if (record.analysisVersion != MIX_ANALYSIS_VERSION) return false
        val analysis = record.analysis
        if (analysis.analysisVersion != MIX_ANALYSIS_VERSION) return false
        if (!analysis.bpm.isFinite() || analysis.bpm <= 0.0) return false
        if (!analysis.beatPeriodMs.isFinite() || analysis.beatPeriodMs < 0.0) return false
        if (!analysis.confidence.isFinite() || analysis.confidence !in 0f..1f) return false
        if (!analysis.energy.isFinite() || analysis.energy !in 0f..1f) return false
        if (
            analysis.firstBeatMs < 0L ||
                analysis.firstDownbeatMs < 0L ||
                analysis.firstAudibleMs < 0L ||
                analysis.durationMs < 0L ||
                analysis.phraseBeats <= 0
        ) {
            return false
        }
        if (record.fileKey.trim() != track.fileKey.trim()) return false
        if (record.sourceSize != track.size) return false
        return true
    }

    fun invalidateMixAnalysis(trackId: String) {
        val id = trackId.trim()
        if (id.isEmpty()) return
        synchronized(mixAnalysisLock) {
            mixAnalysisCache.remove(id)
            mixAnalysisValidated.remove(id)
            mixAnalysisUnavailableMarkers.remove(id)
        }
    }

    private fun mixAnalysisUnavailableMatchesLocked(trackId: String, track: Track): Boolean {
        val marker = mixAnalysisUnavailableMarkers[trackId] ?: return false
        val matches =
            marker.analysisVersion == MIX_ANALYSIS_VERSION &&
                marker.fileKey == track.fileKey.trim() &&
                marker.sourceSize == track.size
        if (!matches) mixAnalysisUnavailableMarkers.remove(trackId)
        return matches
    }

    fun mixAnalysisUnavailable(trackId: String): Boolean {
        val id = trackId.trim()
        if (id.isEmpty()) return false
        val current = track(id) ?: return false
        synchronized(mixAnalysisLock) {
            return mixAnalysisUnavailableMatchesLocked(id, current)
        }
    }

    fun mixAnalysisSettled(trackId: String): Boolean {
        val id = trackId.trim()
        if (id.isEmpty()) return false
        val current = track(id) ?: return false
        synchronized(mixAnalysisLock) {
            val cached = mixAnalysisCache[id]
            if (cached != null) {
                if (mixAnalysisRecordMatchesTrack(cached, current)) return true
                mixAnalysisCache.remove(id)
                mixAnalysisValidated.remove(id)
            }
            return mixAnalysisUnavailableMatchesLocked(id, current)
        }
    }

    private fun markMixAnalysisUnavailable(trackId: String, track: Track) {
        val id = trackId.trim()
        if (id.isEmpty()) return
        synchronized(mixAnalysisLock) {
            mixAnalysisCache.remove(id)
            mixAnalysisValidated[id] =
                MixAnalysisValidation(
                    fileKey = track.fileKey.trim(),
                    sourceSize = track.size,
                    analysisVersion = MIX_ANALYSIS_VERSION,
                    validatedAt = System.currentTimeMillis(),
                )
            mixAnalysisUnavailableMarkers[id] =
                MixAnalysisUnavailableMarker(
                    fileKey = track.fileKey.trim(),
                    sourceSize = track.size,
                    analysisVersion = MIX_ANALYSIS_VERSION,
                )
        }
    }

    private fun cacheMixAnalysis(
        record: MixAnalysisRecord,
        expectedTrack: Track? = null,
    ) {
        val id = record.trackId.trim()
        if (id.isEmpty()) return
        val current = expectedTrack ?: track(id) ?: return
        if (!mixAnalysisRecordMatchesTrack(record, current)) return
        synchronized(mixAnalysisLock) {
            val latest = track(id) ?: return
            if (!mixAnalysisRecordMatchesTrack(record, latest)) return
            mixAnalysisCache[id] = record
            mixAnalysisUnavailableMarkers.remove(id)
            mixAnalysisValidated[id] =
                MixAnalysisValidation(
                    fileKey = latest.fileKey.trim(),
                    sourceSize = latest.size,
                    analysisVersion = MIX_ANALYSIS_VERSION,
                    validatedAt = System.currentTimeMillis(),
                )
        }
    }

    private fun markMixAnalysisChecked(trackId: String, track: Track) {
        synchronized(mixAnalysisLock) {
            mixAnalysisValidated[trackId] =
                MixAnalysisValidation(
                    fileKey = track.fileKey.trim(),
                    sourceSize = track.size,
                    analysisVersion = MIX_ANALYSIS_VERSION,
                    validatedAt = System.currentTimeMillis(),
                )
        }
    }

    private fun mixAnalysisNeedsValidation(
        trackId: String,
        track: Track,
        now: Long,
    ): Boolean {
        synchronized(mixAnalysisLock) {
            val cached = mixAnalysisCache[trackId]
            if (cached != null && !mixAnalysisRecordMatchesTrack(cached, track)) {
                mixAnalysisCache.remove(trackId)
                mixAnalysisValidated.remove(trackId)
                mixAnalysisUnavailableMarkers.remove(trackId)
                return true
            }
            val validation = mixAnalysisValidated[trackId]
            if (validation != null) {
                val sameMetadata =
                    validation.analysisVersion == MIX_ANALYSIS_VERSION &&
                        validation.fileKey == track.fileKey.trim() &&
                        validation.sourceSize == track.size
                if (!sameMetadata) {
                    mixAnalysisValidated.remove(trackId)
                    mixAnalysisUnavailableMarkers.remove(trackId)
                    return true
                }
                if (now - validation.validatedAt < MIX_ANALYSIS_REVALIDATE_MS) {
                    return false
                }
            }
            return true
        }
    }

    /**
     * Returns the cached beat/mix grid for [trackId] without DB or file IO. A record whose
     * version or track fileKey/size metadata no longer matches is rejected as stale.
     */
    fun cachedMixAnalysis(trackId: String): TrackMixAnalysis? {
        val id = trackId.trim()
        if (id.isEmpty()) return null
        val track = track(id) ?: return null
        val record =
            synchronized(mixAnalysisLock) {
                val cached = mixAnalysisCache[id] ?: return@synchronized null
                if (!mixAnalysisRecordMatchesTrack(cached, track)) {
                    mixAnalysisCache.remove(id)
                    mixAnalysisValidated.remove(id)
                    return@synchronized null
                }
                cached
            } ?: return null
        return record.analysis
    }

    /**
     * Requests local beat/mix analysis for [trackId] in the background. Callers gate requests
     * to active Mix queues; duplicate in-flight requests collapse, fresh cached/stored records
     * are reused, and playback is never blocked.
     */
    fun requestMixAnalysis(trackId: String) {
        val id = trackId.trim()
        if (id.isEmpty()) return
        if (!platform.supportsMixAnalysis) return
        val track = track(id) ?: return
        synchronized(mixAnalysisLock) {
            if (mixAnalysisUnavailableMatchesLocked(id, track)) return
        }
        val now = System.currentTimeMillis()
        if (!mixAnalysisNeedsValidation(id, track, now)) return
        if (!mixAnalysisInFlight.add(id)) return
        scope.launch(Dispatchers.IO) {
            try {
                loadMixAnalysis(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            } finally {
                mixAnalysisInFlight.remove(id)
            }
        }
    }

    private suspend fun loadMixAnalysis(trackId: String) {
        if (!platform.supportsMixAnalysis) return
        val track = runCatching { track(trackId) }.getOrNull() ?: return
        val files = runCatching { telegram.files }.getOrNull() ?: return
        val store = runCatching { library.mixAnalysisStore }.getOrNull() ?: return
        val file = loudnessSourceFile(track, files)
        if (file == null) {
            markMixAnalysisUnavailable(trackId, track)
            return
        }
        val fileKey = track.fileKey.trim()
        val size = file.length()
        val mtime = file.lastModified()
        val stored = store.getFresh(trackId, fileKey, size, mtime, MIX_ANALYSIS_VERSION)
        if (stored != null && mixAnalysisRecordMatchesTrack(stored, track)) {
            cacheMixAnalysis(stored, track)
            return
        }
        val existing = store.get(trackId)
        if (
            existing != null &&
                !existing.isFresh(fileKey, size, mtime, MIX_ANALYSIS_VERSION)
        ) {
            store.delete(trackId)
        }
        loudnessAnalysis.withLock {
            val lockedTrack = runCatching { track(trackId) }.getOrNull() ?: return@withLock
            val lockedFile = loudnessSourceFile(lockedTrack, files) ?: return@withLock
            if (
                lockedTrack.fileKey.trim() != fileKey ||
                    lockedTrack.size != track.size ||
                    lockedFile.length() != size ||
                    lockedFile.lastModified() != mtime
            ) {
                return@withLock
            }
            val cached = synchronized(mixAnalysisLock) { mixAnalysisCache[trackId] }
            if (
                cached != null &&
                    cached.isFresh(fileKey, size, mtime, MIX_ANALYSIS_VERSION) &&
                    mixAnalysisRecordMatchesTrack(cached, lockedTrack)
            ) {
                markMixAnalysisChecked(trackId, lockedTrack)
                return@withLock
            }
            val rechecked =
                store.getFresh(trackId, fileKey, size, mtime, MIX_ANALYSIS_VERSION)
            if (rechecked != null && mixAnalysisRecordMatchesTrack(rechecked, lockedTrack)) {
                cacheMixAnalysis(rechecked, lockedTrack)
                return@withLock
            }
            val analysis =
                try {
                    platform.analyzeMixAnalysis(lockedFile)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            if (analysis == null) {
                markMixAnalysisUnavailable(trackId, lockedTrack)
                return@withLock
            }
            val analyzedTrack = runCatching { track(trackId) }.getOrNull() ?: return@withLock
            val analyzedFile =
                loudnessSourceFile(analyzedTrack, files) ?: return@withLock
            if (
                analyzedTrack.fileKey.trim() != fileKey ||
                    analyzedTrack.size != track.size ||
                    analyzedFile.length() != size ||
                    analyzedFile.lastModified() != mtime
            ) {
                return@withLock
            }
            val record =
                MixAnalysisRecord(
                    trackId = trackId,
                    fileKey = fileKey,
                    sourceSize = size,
                    sourceMtime = mtime,
                    analysisVersion = MIX_ANALYSIS_VERSION,
                    analyzedAt = System.currentTimeMillis(),
                    analysis = analysis,
                )
            if (store.put(record)) {
                cacheMixAnalysis(record, analyzedTrack)
            }
        }
    }

    /**
     * Recomputes the cached loudness for [albumId] from its current READY track measurements.
     *
     * Does nothing until every member has a usable record, so a partially analyzed album is
     * never stored. A READY row whose fingerprint, LUFS, true peak and track count already
     * match the aggregate is left untouched and returns false. Only an actual change is
     * written, and only then does [notify] re-apply the audible/next target (the queue defers
     * that while a crossfade owns the engines).
     */
    suspend fun refreshAlbumLoudness(albumId: String): Boolean =
        refreshAlbumLoudnessIfPossible(albumId, notify = true)

    private suspend fun refreshAlbumLoudnessIfPossible(
        albumId: String,
        notify: Boolean,
    ): Boolean {
        val album = library.state.value.albums.firstOrNull { it.id == albumId } ?: return false
        val members =
            withContext(Dispatchers.IO) {
                val result = ArrayList<AlbumMember>(album.tracks.size)
                for (trackId in album.tracks) {
                    val track = track(trackId) ?: return@withContext null
                    val record =
                        library.loudnessForTrack(trackId)
                            ?: track.fileKey
                                .takeIf(String::isNotEmpty)
                                ?.let { library.loudnessForFileKey(it) }
                            ?: return@withContext null
                    result.add(AlbumMember(trackId, track.duration, record))
                }
                result
            } ?: return false
        val aggregate = aggregateAlbumLoudness(members) ?: return false
        val existing = withContext(Dispatchers.IO) { library.loudnessAlbum(albumId) }
        val unchanged =
            existing != null &&
                existing.status == LoudnessStatus.READY &&
                existing.memberFingerprint == aggregate.memberFingerprint &&
                existing.lufs == aggregate.lufs &&
                existing.truePeakDbtp == aggregate.truePeakDbtp &&
                existing.trackCount == aggregate.trackCount
        if (unchanged) return false
        withContext(Dispatchers.IO) {
            library.saveLoudnessAlbum(
                LoudnessAlbumRecord(
                    albumId = albumId,
                    account = 0,
                    lufs = aggregate.lufs,
                    truePeakDbtp = aggregate.truePeakDbtp,
                    trackCount = aggregate.trackCount,
                    memberFingerprint = aggregate.memberFingerprint,
                    analysisVersion = aggregate.analysisVersion,
                    analyzedAt = System.currentTimeMillis(),
                    status = LoudnessStatus.READY,
                )
            )
        }
        if (notify && playback != null) {
            withContext(Dispatchers.Main.immediate) { playback?.onGainDataChanged() }
        }
        return true
    }

    /** Previews external (iTunes/Deezer/MusicBrainz) fills without writing anything. */
    suspend fun previewExternalMetadata(
        providers: Set<MetadataProvider>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ExternalPreview {
        val state = library.state.value
        return withContext(Dispatchers.IO) {
            metadataEnrichment.preview(state.tracks, state.albums, providers, onProgress)
        }
    }

    /** Applies an external preview through the safe M1 job/undo/sync path. */
    suspend fun applyExternalMetadata(preview: ExternalPreview): Int =
        library.applyMissingMetadata(preview.fill)

    suspend fun prepareCover(bytes: ByteArray): String? = withContext(Dispatchers.IO) {
        if (bytes.isEmpty()) return@withContext null
        val prepared = platform.prepareCoverImage(bytes) ?: return@withContext null
        if (prepared.isEmpty() || prepared.size > 400_000) return@withContext null
        "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(prepared)
    }

    private val tracklistCache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    suspend fun albumTracklist(album: Album): List<String> {
        val key = "${album.artist.trim().lowercase()}|${album.title.trim().lowercase()}"
        tracklistCache[key]?.let { return it }
        val tracklist = withContext(Dispatchers.IO) { fetchAlbumTracklist(album) }
        if (tracklist.isNotEmpty()) tracklistCache[key] = tracklist
        return tracklist
    }

    fun knownTracklist(album: Album): List<String>? = tracklistCache["${album.artist.trim().lowercase()}|${album.title.trim().lowercase()}"]

    private fun fetchAlbumTracklist(album: Album): List<String> {
        val term =
            listOf(album.artist, album.title).filter(String::isNotBlank).joinToString(" ").trim()
        if (term.isBlank()) return emptyList()
        fun fetch(url: String): JSONObject? =
            try {
                val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                try {
                    connection.connectTimeout = 8_000
                    connection.readTimeout = 8_000
                    connection.setRequestProperty("User-Agent", "MLib/1.0")
                    if (connection.responseCode !in 200..299) {
                        null
                    } else {
                        val body = connection.inputStream.bufferedReader().use { it.readText() }
                        if (body.length > 1_000_000) null else JSONObject(body)
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) {
                null
            }
        val encoded = java.net.URLEncoder.encode(term, Charsets.UTF_8.name())
        val deezer =
            try {
                val albumId =
                    fetch("https://api.deezer.com/search/album?q=$encoded&limit=1")
                        ?.optJSONArray("data")?.optJSONObject(0)?.optString("id").orEmpty()
                val tracks =
                    if (albumId.isBlank()) {
                        JSONArray()
                    } else {
                        fetch("https://api.deezer.com/album/$albumId/tracks?limit=100")
                            ?.optJSONArray("data") ?: JSONArray()
                    }
                buildList {
                    for (i in 0 until tracks.length()) {
                        tracks.optJSONObject(i)?.optString("title")
                            ?.takeIf(String::isNotBlank)?.let(::add)
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        if (deezer.isNotEmpty()) return deezer
        return try {
            val collectionId =
                fetch("https://itunes.apple.com/search?term=$encoded&entity=album&limit=1")
                    ?.optJSONArray("results")?.optJSONObject(0)?.optString("collectionId").orEmpty()
            val results =
                if (collectionId.isBlank()) {
                    JSONArray()
                } else {
                    fetch("https://itunes.apple.com/lookup?id=$collectionId&entity=song&limit=200")
                        ?.optJSONArray("results") ?: JSONArray()
                }
            buildList {
                for (i in 0 until results.length()) {
                    val item = results.optJSONObject(i) ?: continue
                    if (item.optString("wrapperType") != "track") continue
                    item.optString("trackName").takeIf(String::isNotBlank)?.let(::add)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }


    suspend fun autoDetectAlbums(): Int = withContext(Dispatchers.IO) {
        awaitLibrary()
        val candidates = library.state.value.tracks.filter { it.path.isNotBlank() && File(it.path).isFile }
        val groups = linkedMapOf<Triple<String, String, String>, MutableList<Pair<Track, AudioMetadata>>>()
        for (track in candidates) {
            currentCoroutineContext().ensureActive()
            val metadata = runCatching { platform.metadata(track.path, track.title) }.getOrNull() ?: continue
            val album = metadata.album.trim()
            val artist = metadata.artist.ifBlank { track.artist }.trim()
            if (album.isBlank() || artist.isBlank()) continue
            groups.getOrPut(
                Triple(normalizeAlbumText(album), normalizeAlbumText(artist), metadata.year.trim()),
            ) { mutableListOf() }
                .add(track to metadata)
        }
        var detected = 0
        for ((_, entries) in groups) {
            val first = entries.first()
            library.createOrUpdateAlbum(
                title = first.second.album.trim(),
                artist = first.second.artist.ifBlank { first.first.artist }.trim(),
                tracks = entries.map { it.first.id },
                year = entries.firstNotNullOfOrNull { it.second.year.takeIf(String::isNotBlank) }.orEmpty(),
                coverUrl = entries.firstNotNullOfOrNull { it.first.art.takeIf(String::isNotBlank) }.orEmpty(),
                genre = entries.firstNotNullOfOrNull { it.second.genre.takeIf(String::isNotBlank) }.orEmpty(),
                isAutoDetected = true,
            )
            detected++
        }
        library.reload()
        detected
    }

    suspend fun importAudio(name: String, open: () -> InputStream) =
        withContext(Dispatchers.IO) {
            awaitLibrary()
            val dir = platform.importsDir.apply { mkdirs() }
            val id = UUID.randomUUID().toString()
            val file = File(dir, id)
            val artwork = File(dir, "$id.jpg")
            var stored = false
            try {
                open().use { input ->
                    file.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > MAX_IMPORT_BYTES) {
                                throw IllegalArgumentException(tr(R.string.import_too_large))
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                val metadata = platform.metadata(file.path, name)
                require(metadata.duration > 0) { tr(R.string.audio_read_failed) }
                val art =
                    metadata.artwork
                        ?.takeIf { it.size < 8 * 1024 * 1024 }
                        ?.let { data -> artwork.apply { writeBytes(data) }.path }
                        .orEmpty()
                currentCoroutineContext().ensureActive()
                // Once SQLite owns the entry, cancellation or a failed reload must keep its files.
                withContext(NonCancellable) {
                    library.upsert(
                        listOf(
                            Track(
                                "local:$id",
                                0,
                                0,
                                0,
                                metadata.title.takeIf { it.isNotBlank() }
                                    ?: name.substringBeforeLast('.').ifBlank {
                                        tr(R.string.audio_recording)
                                    },
                                metadata.artist,
                                (metadata.duration / 1000).toInt(),
                                file.length(),
                                tr(R.string.from_device),
                                System.currentTimeMillis() / 1000,
                                art,
                                file.path,
                            )
                        )
                    )
                    if (metadata.album.isNotBlank() && metadata.artist.isNotBlank()) {
                        library.createOrUpdateAlbum(
                            title = metadata.album,
                            artist = metadata.artist,
                            tracks = listOf("local:$id"),
                            year = metadata.year,
                            coverUrl = art,
                            genre = metadata.genre,
                            isAutoDetected = true,
                        )
                    }
                    stored = true
                }
                library.reload()
                notices.emit(tr(R.string.import_complete))
            } catch (e: Exception) {
                if (!stored) {
                    file.delete()
                    artwork.delete()
                }
                throw e
            }
        }

    suspend fun logout() {
        cloudSync.stop()
        suppressCloudWrites = true
        try {
            listeningCache.exclusive {
                scanJob?.cancelAndJoin()
                playback?.clear()
                playback?.forgetTelegramProgress()
                profiles.stop()
                sharing.stop()
                platform.stopDownloads(this)
                telegram.request(json("logOut"))
                prefs.edit().putBoolean("telegram_connected", false).apply()
                profiles.reset()
                library.clearTelegram()
                library.sync.detach()
                resolvedFiles.clear()
                thumbnails.clear()
                artworkFiles.clear()
                artworkNoThumbnail.clear()
                thumbnailInFlight.clear()
            }
        } finally {
            suppressCloudWrites = false
            if (prefs.getBoolean("telegram_connected", false)) profiles.resume()
        }
    }
}

/**
 * Bounded, latest-wins Android Auto browse contexts keyed by parent id. Concurrent or
 * out-of-order onGetChildren callbacks update their own key instead of clobbering a single
 * global list. Playlist contexts carry their playlist id; search and other folders carry null.
 */
internal data class AutoBrowseContext(
    val parentId: String,
    val trackIds: List<String>,
    val playlistId: Long?,
    val sequence: Long,
)

internal class AutoBrowseContexts(private val capacity: Int = 8) {
    private val entries = ArrayDeque<AutoBrowseContext>()
    private var sequence = 0L

    @Synchronized
    fun remember(parentId: String, trackIds: List<String>, playlistId: Long?) {
        entries.removeAll { it.parentId == parentId }
        entries.addLast(
            AutoBrowseContext(parentId, trackIds.toList(), playlistId, ++sequence)
        )
        val limit = capacity.coerceAtLeast(1)
        while (entries.size > limit) entries.removeFirst()
    }

    @Synchronized
    fun latestContaining(trackId: String): AutoBrowseContext? =
        entries.lastOrNull { trackId in it.trackIds }

    @Synchronized
    fun latestContainingAll(trackIds: Collection<String>): AutoBrowseContext? {
        if (trackIds.isEmpty()) return null
        return entries.lastOrNull { context -> trackIds.all { it in context.trackIds } }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        sequence = 0L
    }
}

/** Supported loudness targets; anything else falls back to the default target. */
internal fun loudnessTargetFrom(value: Float): Float =
    if (value in LOUDNESS_TARGET_OPTIONS) value else DEFAULT_LOUDNESS_TARGET_LUFS

/** True-peak ceiling clamped to the supported -6..0 dBTP range. */
internal fun loudnessCeilingFrom(value: Float): Float =
    if (value.isFinite()) value.coerceIn(-6f, 0f) else -1f
