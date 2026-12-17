package app.spotygram

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

private const val SECTION_MUSIC = 0
private const val SECTION_RADIO = 1
private const val SECTION_PODCASTS = 2

private fun sectionIcon(section: Int): ImageVector =
    when (section) {
        SECTION_RADIO -> Icons.Rounded.Radio
        SECTION_PODCASTS -> Icons.Rounded.Headphones
        else -> Icons.Rounded.MusicNote
    }

private fun sectionLabel(section: Int): String =
    when (section) {
        SECTION_RADIO -> tr(R.string.section_radio)
        SECTION_PODCASTS -> tr(R.string.section_podcasts)
        else -> tr(R.string.section_music)
    }

@Composable
private fun SectionSwitcherMenu(
    expanded: Boolean,
    section: Int,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
    onSettings: () -> Unit,
) {
    if (!expanded) return
    Popup(
        popupPositionProvider = SectionSwitcherPositionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            tonalElevation = 3.dp,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.widthIn(min = 200.dp, max = 280.dp)) {
                DropdownMenuItem(
                    text = { Text(sectionLabel(SECTION_MUSIC)) },
                    leadingIcon = { Icon(Icons.Rounded.MusicNote, contentDescription = null) },
                    trailingIcon = {
                        if (section == SECTION_MUSIC)
                            Icon(Icons.Rounded.Check, contentDescription = null)
                    },
                    onClick = { onSelect(SECTION_MUSIC) },
                )
                DropdownMenuItem(
                    text = { Text(sectionLabel(SECTION_RADIO)) },
                    leadingIcon = { Icon(Icons.Rounded.Radio, contentDescription = null) },
                    trailingIcon = {
                        if (section == SECTION_RADIO)
                            Icon(Icons.Rounded.Check, contentDescription = null)
                    },
                    onClick = { onSelect(SECTION_RADIO) },
                )
                DropdownMenuItem(
                    text = { Text(sectionLabel(SECTION_PODCASTS)) },
                    leadingIcon = { Icon(Icons.Rounded.Headphones, contentDescription = null) },
                    trailingIcon = {
                        if (section == SECTION_PODCASTS)
                            Icon(Icons.Rounded.Check, contentDescription = null)
                    },
                    onClick = { onSelect(SECTION_PODCASTS) },
                )
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text(tr(R.string.settings)) },
                    leadingIcon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    onClick = onSettings,
                )
            }
        }
    }
}

private object SectionSwitcherPositionProvider : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x =
            (anchorBounds.right - popupContentSize.width)
                .coerceIn(0, maxOf(0, windowSize.width - popupContentSize.width))
        val y =
            (anchorBounds.top - popupContentSize.height)
                .coerceIn(0, maxOf(0, windowSize.height - popupContentSize.height))
        return IntOffset(x, y)
    }
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    dev.chrisbanes.haze.ExperimentalHazeApi::class,
)
@Composable
fun SpotygramUI(
    app: SpotygramApp,
    player: Player?,
    playerConnecting: Boolean,
    onStartPlayback: (List<Track>, Int, PlaybackOrder?, Long?, Boolean) -> Unit,
    onImport: () -> Unit,
    onDownload: (List<String>) -> Unit,
    onPickCover: ((ByteArray?) -> Unit) -> Unit = { callback -> callback(null) },
    onStartPlaybackTransient: ((List<Track>, Int, PlaybackOrder, Long?, Boolean) -> Unit)? = null,
    onStartMoodPlayback: ((List<Track>, Int) -> Unit)? = null,
) {
    val library by app.library.state.collectAsStateWithLifecycle()
    val auth by app.telegram.auth.collectAsStateWithLifecycle()
    val busy by app.busy.collectAsStateWithLifecycle()
    val connection by app.telegram.connection.collectAsStateWithLifecycle()
    val showConnectionBanner by
        produceState(false, connection) {
            if (connection.isBlank() || connection == "connectionStateUpdating") {
                value = false
            } else {
                delay(2_000)
                value = true
            }
        }
    val download by app.downloading.collectAsStateWithLifecycle()
    val mode by app.playbackMode.collectAsStateWithLifecycle()
    val hideDuplicates by app.hideDuplicates.collectAsStateWithLifecycle()
    val cache by app.musicCache.state.collectAsStateWithLifecycle()
    val startupError by app.startupError.collectAsStateWithLifecycle()
    val headerSticker by app.headerSticker.drawable.collectAsStateWithLifecycle()
    val playing = observePlayer(player).copy(order = mode.order, repeat = mode.repeat)
    val crossfade by app.crossfadeState.collectAsStateWithLifecycle()
    val crossfadeSeconds by app.crossfadeSeconds.collectAsStateWithLifecycle()
    val cueState by app.cueState.collectAsStateWithLifecycle()
    val queueRevision by app.queueRevision.collectAsStateWithLifecycle()
    val playbackInteraction by app.playbackInteraction.collectAsStateWithLifecycle()
    val canMixNext =
        remember(
            playing,
            player,
            crossfade,
            crossfadeSeconds,
            cueState,
            queueRevision,
            playbackInteraction,
        ) {
            app.playback?.canMixNow() == true
        }
    val moodPlayback = app.playback
    val moodContinuation =
        if (moodPlayback != null) moodPlayback.moodContinuation.collectAsStateWithLifecycle().value
        else MoodContinuationState()
    val radioFavorites by app.radio.favorites.collectAsStateWithLifecycle()
    val radioRecents by app.radio.recents.collectAsStateWithLifecycle()
    val radioNowPlaying by app.radio.nowPlaying.collectAsStateWithLifecycle()
    val podcastShows by app.podcasts.shows.collectAsStateWithLifecycle()
    val externalItem = player?.takeIf { it.isExternalMode() }?.currentMediaItem
    val externalStation =
        remember(externalItem, radioFavorites, radioRecents) {
            val uuid = radioStationId(externalItem)
            externalItem?.let { item ->
                radioFavorites.firstOrNull { it.uuid == uuid }
                    ?: radioRecents.firstOrNull { it.uuid == uuid }
                    ?: uuid?.let(app.radio::station)
            }
        }
    val externalPodcastEpisode =
        externalItem?.mediaId?.let(::podcastEpisodeIdOf)?.let(app.podcasts::episode)
    val externalPodcastShow =
        externalPodcastEpisode?.showId?.let { id -> podcastShows.firstOrNull { it.id == id } }
    var localMode by rememberSaveable { mutableStateOf(app.prefs.getBoolean("local_mode", false)) }
    var connect by rememberSaveable { mutableStateOf(false) }
    val destinationKeys = listOf("music", "favorites", "playlists", "albums", "chats", "artists")
    val lastDestination = app.prefs.getString("last_destination", "home")
    val savedSection = app.prefs.getString("last_section", null)
    var section by rememberSaveable {
        mutableIntStateOf(
            when {
                savedSection == "RADIO" ||
                    (savedSection == null && lastDestination == "radio") -> SECTION_RADIO
                savedSection == "PODCASTS" -> SECTION_PODCASTS
                else -> SECTION_MUSIC
            }
        )
    }
    var tab by rememberSaveable {
        mutableIntStateOf(
            when (lastDestination) {
                "home" -> -1
                "search" -> -2
                "radio" -> 0
                else -> destinationKeys.indexOf(lastDestination).coerceAtLeast(0)
            }
        )
    }
    var radioTab by rememberSaveable {
        mutableIntStateOf(app.prefs.getInt("last_radio_tab", 0).takeIf { it in 0..2 } ?: 0)
    }
    var lastRadioDestination by remember {
        mutableIntStateOf(app.prefs.getInt("last_radio_tab", 0).coerceIn(0, 2))
    }
    var podcastTab by rememberSaveable {
        mutableIntStateOf(app.prefs.getInt("last_podcast_tab", 0).takeIf { it in 0..2 } ?: 0)
    }
    var lastPodcastDestination by remember {
        mutableIntStateOf(app.prefs.getInt("last_podcast_tab", 0).coerceIn(0, 2))
    }
    var fullPlayer by rememberSaveable { mutableStateOf(false) }
    var radioHistoryOpen by rememberSaveable { mutableStateOf(false) }
    var smartMixOpen by rememberSaveable { mutableStateOf(false) }
    var browse by rememberSaveable { mutableStateOf(false) }
    var metadata by rememberSaveable { mutableStateOf(false) }
    var sectionMenuOpen by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf("") }
    var manualBackToEmbedded by remember { mutableStateOf(false) }
    var acquisitionSeed by remember { mutableStateOf("") }
    var acquisitionPrefillOnly by remember { mutableStateOf(false) }
    var selectedTrackId by remember { mutableStateOf<String?>(null) }
    var trackAnchor by remember { mutableStateOf(IntRect.Zero) }
    var playlistId by rememberSaveable { mutableStateOf<Long?>(null) }
    var albumId by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var profileId by rememberSaveable { mutableStateOf<Long?>(null) }
    var profileHint by remember { mutableStateOf<UserProfile?>(null) }
    val profileLoading by app.profiles.loading.collectAsStateWithLifecycle()
    val profileErrors by app.profiles.errors.collectAsStateWithLifecycle()
    val selfProfileId by app.profiles.selfId.collectAsStateWithLifecycle()
    var offline by rememberSaveable { mutableStateOf(false) }
    var editor by rememberSaveable { mutableStateOf(false) }
    var addingTo by rememberSaveable { mutableStateOf<Long?>(null) }
    var playlistTracks by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectionReset by rememberSaveable { mutableIntStateOf(0) }
    var managedPlaylist by remember { mutableStateOf<Playlist?>(null) }
    var rename by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var editPlaylistDetails by remember { mutableStateOf(false) }
    var playlistDescription by remember { mutableStateOf("") }
    var playlistCoverUrl by remember { mutableStateOf("") }
    var delete by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    var libraryRemovalTrack by remember { mutableStateOf<Track?>(null) }
    var libraryRemovalTelegram by remember { mutableStateOf(true) }
    var libraryRemoving by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val modalState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val haptic = LocalHapticFeedback.current
    val focus = LocalFocusManager.current
    val keyboardVisible = imeVisible()
    val wide = LocalConfiguration.current.screenWidthDp >= 840
    val widePanel = LocalConfiguration.current.screenWidthDp >= 600
    // Resizing must not replace an open popup's scene with a sheet during measurement.
    val trackPopup = if (sheet.isNotEmpty()) remember { widePanel } else widePanel
    val settingsPage = sheet in setOf("settings", "sharingSettings", "cache", "manual")
    fun notifyBackgroundAcquisition() {
        if (sheet == "acquisition" && app.acquisition.state.value.acquiring)
            app.notices.tryEmit(tr(R.string.acquisition_background_running))
    }
    fun closeSheet() {
        notifyBackgroundAcquisition()
        if (trackPopup && (settingsPage || sheet in setOf("track", "share", "speed"))) sheet = ""
        else {
            val closingSheet = sheet
            scope.launch {
                modalState.hide()
                if (!modalState.isVisible && sheet == closingSheet) sheet = ""
            }
        }
    }
    fun removeLocalTrack(track: Track) {
        app.scope.launch {
            val summary =
                try {
                    app.removeLocalTracks(listOf(track))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    app.notices.tryEmit(tr(R.string.action_failed))
                    return@launch
                }
            app.notices.tryEmit(localRemovalNotice(summary, single = true))
        }
    }
    fun confirmLibraryRemoval() {
        if (libraryRemoving) return
        val track = libraryRemovalTrack ?: return
        val deleteFromTelegram = libraryRemovalTelegram
        libraryRemoving = true
        app.scope.launch {
            val summary =
                try {
                    app.removeLibraryTracks(listOf(track), deleteFromTelegram)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    app.notices.tryEmit(tr(R.string.action_failed))
                    libraryRemoving = false
                    return@launch
                }
            app.notices.tryEmit(libraryRemovalNotice(summary))
            libraryRemoving = false
            libraryRemovalTrack = null
        }
    }
    val pages = rememberSaveableStateHolder()
    val glassState = rememberHazeState()
    val playlist = library.playlists.firstOrNull { it.id == playlistId }
    val activePlaylist = library.playlists.firstOrNull { it.id == managedPlaylist?.id }
    val selectedSource = library.allSources.firstOrNull { it.key == sourceId }
    val activeProfileId =
        profileId
            ?: sourceId?.takeIf { it.startsWith("profile:") }?.substringAfter(':')?.toLongOrNull()
    val profile =
        library.profiles.firstOrNull { it.id == activeProfileId }
            ?: profileHint?.takeIf { it.id == activeProfileId }
    val source = profile?.source() ?: selectedSource
    val offlineView = tab == 0 && offline
    val sectionIndex =
        when (tab) {
            -1 -> 0
            -2 -> 2
            -3 -> 3
            else -> 1
        }
    val groupedView =
        hideDuplicates &&
            playlist == null &&
            profile == null &&
            (tab in 0..1 || tab == 4 && selectedSource != null)
    val groupedFavorites = hideDuplicates && (groupedView || profile != null)
    val current =
        library.byId[playing.id]?.let {
            if (groupedFavorites) library.duplicates.display(it)
            else if (offlineView && it.local) library.localDisplay(it) else it
        }
    val selectedTrack =
        library.byId[selectedTrackId]?.let {
            if (groupedFavorites) library.duplicates.display(it)
            else if (offlineView && it.local) library.localDisplay(it) else it
        }
    LaunchedEffect(Unit) { app.notices.collectLatest { snackbar.showSnackbar(it) } }
    LaunchedEffect(playerConnecting) {
        if (playerConnecting)
            snackbar.showSnackbar(
                tr(R.string.player_connecting),
                duration = SnackbarDuration.Indefinite,
            )
    }
    LaunchedEffect(Unit) {
        app.updates.showSettings.collect { show ->
            if (show) {
                smartMixOpen = false
                sheet = "settings"
                app.updates.showSettings.value = false
            }
        }
    }
    LaunchedEffect(tab) {
        val destination =
            when {
                tab == -1 -> "home"
                tab == -2 -> "search"
                tab == -3 -> null
                tab in destinationKeys.indices -> destinationKeys[tab]
                else -> null
            }
        if (destination != null) {
            app.prefs.edit().putString("last_destination", destination).apply()
        }
    }
    LaunchedEffect(section) {
        val name =
            when (section) {
                SECTION_RADIO -> "RADIO"
                SECTION_PODCASTS -> "PODCASTS"
                else -> "MUSIC"
            }
        app.prefs.edit().putString("last_section", name).apply()
        // Entering Radio must never reopen Settings; restore the last real radio tab.
        if (section == SECTION_RADIO && radioTab !in 0..2) {
            radioTab = lastRadioDestination.coerceIn(0, 2)
        }
        if (section == SECTION_PODCASTS && podcastTab !in 0..2) {
            podcastTab = lastPodcastDestination.coerceIn(0, 2)
        }
    }
    LaunchedEffect(radioTab) {
        if (radioTab in 0..2) lastRadioDestination = radioTab
        app.prefs.edit()
            .putInt("last_radio_tab", lastRadioDestination.coerceIn(0, 2))
            .apply()
    }
    LaunchedEffect(podcastTab) {
        if (podcastTab in 0..2) lastPodcastDestination = podcastTab
        app.prefs.edit()
            .putInt("last_podcast_tab", lastPodcastDestination.coerceIn(0, 2))
            .apply()
    }
    LaunchedEffect(auth.type) { if (auth.type == "authorizationStateReady") connect = false }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // Foreground-only periodic check: it stops when the UI leaves STARTED (Android background,
    // desktop hidden) and relies on updateCheckGate for failure backoff and Retry-After.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                delay(UPDATE_PERIODIC_INTERVAL_MILLIS)
                app.updates.check()
            }
        }
    }
    LaunchedEffect(activeProfileId, auth.type, connection, lifecycle) {
        val id = activeProfileId ?: return@LaunchedEffect
        if (auth.type == "authorizationStateReady")
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                try {
                    app.profiles.load(id)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
    }
    LaunchedEffect(sheet) { if (sheet.isNotEmpty()) focus.clearFocus() }
    val authVisible =
        connect ||
            (!localMode && auth.type != "authorizationStateReady" && library.tracks.isEmpty())

    fun like(track: Track) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        snackbar.currentSnackbarData?.dismiss()
        val sameFile = offlineView && track.local
        app.action {
            val aliases =
                if (groupedFavorites) library.duplicates.aliases(track.id).map { it.id }
                else emptyList()
            val (liked, previousLikes) = app.library.like(track, sameFile, aliases)
            if (liked && app.prefs.getBoolean("auto_download_favorites", false)) {
                app.download(listOf(track.id))
            }
            if (!liked)
                scope.launch {
                    if (
                        snackbar.showSnackbar(
                            tr(R.string.removed_favorite),
                            tr(R.string.undo),
                            duration = SnackbarDuration.Short,
                        ) == SnackbarResult.ActionPerformed
                    )
                        app.action { app.library.restoreLikes(previousLikes) }
                }
        }
    }
    fun play(
        track: Track,
        tracks: List<Track>,
        sourcePlaylistId: Long? = null,
        mixOverride: Boolean = false,
    ) {
        val available = tracks.filter { it.local || it.available }
        val index = available.indexOfFirst { it.id == track.id }
        if (index < 0) {
            app.notices.tryEmit(tr(R.string.no_local_copy))
            return
        }
        onStartPlayback(available, index, null, sourcePlaylistId, mixOverride)
    }
    fun startTransientPlayback(
        tracks: List<Track>,
        index: Int,
        order: PlaybackOrder,
        sourcePlaylistId: Long? = null,
        mixOverride: Boolean = false,
    ) {
        val transient = onStartPlaybackTransient
        if (transient != null) transient(tracks, index, order, sourcePlaylistId, mixOverride)
        else onStartPlayback(tracks, index, order, sourcePlaylistId, mixOverride)
    }
    fun playAndContinueMood(track: Track) {
        val playable = listOf(track).filter { it.local || it.available }
        if (playable.isEmpty()) {
            app.notices.tryEmit(tr(R.string.no_local_copy))
            return
        }
        val callback = onStartMoodPlayback
        if (callback != null) callback(playable, 0)
        else app.playback?.startWithMoodContinuation(playable, 0, persistMode = false, sourcePlaylistId = null)
    }
    fun playMix(tracks: List<Track>, startIndex: Int, shuffle: Boolean, query: String) {
        val playable = tracks.filter { it.local || it.available }
        if (playable.isEmpty()) {
            app.notices.tryEmit(tr(R.string.no_local_copy))
            return
        }
        if (shuffle) {
            startTransientPlayback(
                SmartMix.shuffleTracks(playable, query),
                0,
                PlaybackOrder.ORDERED,
                sourcePlaylistId = null,
                mixOverride = true,
            )
            return
        }
        val id = tracks.getOrNull(startIndex)?.id
        val index = playable.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: 0
        startTransientPlayback(
            playable,
            index,
            PlaybackOrder.ORDERED,
            sourcePlaylistId = null,
            mixOverride = true,
        )
    }
    fun addToPlaylist(ids: List<String>) {
        playlistTracks = ids
        sheet = "addPlaylist"
    }
    fun downloadToDevice(ids: List<String>) {
        app.action {
            val downloadable = ids.distinct().filter { id ->
                library.byId[id]?.let { it.available && !it.offlineCopyValid } == true
            }
            if (downloadable.isNotEmpty()) onDownload(downloadable)
        }
    }
    fun editPlaylist(id: Long? = null) {
        focus.clearFocus()
        smartMixOpen = false
        addingTo = id
        editor = true
        sheet = ""
    }
    fun navigate(index: Int) {
        focus.clearFocus()
        selectionReset++
        radioHistoryOpen = false
        smartMixOpen = false
        browse = false
        metadata = false
        tab = index
        sourceId = null
        profileId = null
        profileHint = null
        playlistId = null
        offline = false
    }
    fun openSection(index: Int) {
        radioHistoryOpen = false
        smartMixOpen = false
        when (index) {
            0 -> navigate(-1)
            1 ->
                if (tab !in 0..4) {
                    navigate(0)
                }
            2 -> navigate(-2)
            else -> navigate(-3)
        }
    }
    fun selectSection(index: Int) {
        focus.clearFocus()
        radioHistoryOpen = false
        smartMixOpen = false
        if (index == SECTION_RADIO) {
            browse = false
            metadata = false
            if (radioTab !in 0..2) radioTab = lastRadioDestination.coerceIn(0, 2)
        }
        if (index == SECTION_PODCASTS) {
            browse = false
            metadata = false
            if (podcastTab !in 0..2) {
                podcastTab = lastPodcastDestination.coerceIn(0, 2)
            }
        }
        section = index
    }
    fun openBottom(index: Int) {
        focus.clearFocus()
        radioHistoryOpen = false
        smartMixOpen = false
        if (section == SECTION_RADIO) {
            browse = false
            metadata = false
            radioTab = index
        } else if (section == SECTION_PODCASTS) {
            browse = false
            metadata = false
            podcastTab = index
        } else {
            openSection(index)
        }
    }
    fun openSettingsForActiveSection() {
        sectionMenuOpen = false
        radioHistoryOpen = false
        smartMixOpen = false
        when (section) {
            SECTION_RADIO -> {
                browse = false
                metadata = false
                radioTab = 3
            }
            SECTION_PODCASTS -> {
                browse = false
                metadata = false
                sheet = "settings"
            }
            else -> navigate(-3)
        }
    }
    fun selectSectionFromMenu(index: Int) {
        sectionMenuOpen = false
        if (index == SECTION_RADIO && radioTab == 3) {
            radioTab = lastRadioDestination.coerceIn(0, 2)
        }
        if (index == SECTION_MUSIC && tab == -3) navigate(-1)
        selectSection(index)
    }
    fun playRadioStation(station: RadioStation) {
        scope.launch {
            val started =
                try {
                    app.radio.playAndRecord(station)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    false
                }
            if (!started) app.notices.tryEmit(tr(R.string.radio_play_failed))
        }
    }

    fun openProfile(value: UserProfile) {
        navigate(3)
        sheet = ""
        profileId = value.id
        profileHint = value
        app.action { app.profiles.open(value) }
    }
    fun profileChanged(track: Track, added: Boolean) {
        snackbar.currentSnackbarData?.dismiss()
        scope.launch {
            if (
                snackbar.showSnackbar(
                    tr(if (added) R.string.profile_audio_added else R.string.profile_audio_removed),
                    tr(R.string.undo),
                    duration = SnackbarDuration.Short,
                ) == SnackbarResult.ActionPerformed
            )
                app.action {
                    app.profiles.changeAudio(track, !added)
                    app.notices.emit(
                        tr(
                            if (added) R.string.profile_audio_removed
                            else R.string.profile_audio_added
                        )
                    )
                }
        }
    }
    val shareContent: @Composable (Modifier, androidx.compose.ui.unit.Dp?) -> Unit =
        { modifier, height ->
            selectedTrack?.let { track ->
                SharingSheet(
                    app,
                    track,
                    onClose = ::closeSheet,
                    onSent = { recipient, message ->
                        if (sheet == "share" && selectedTrackId == track.id) sheet = ""
                        snackbar.currentSnackbarData?.dismiss()
                        scope.launch {
                            if (
                                snackbar.showSnackbar(
                                    tr(R.string.share_sent_to, recipient.displayTitle),
                                    tr(R.string.share_open),
                                    duration = SnackbarDuration.Short,
                                ) == SnackbarResult.ActionPerformed
                            )
                                app.action {
                                    app.platform.openUrl(
                                        app.messageLink(
                                            track.copy(
                                                chatId = message.getLong("chat_id"),
                                                messageId = message.getLong("id"),
                                            )
                                        )
                                    )
                                }
                        }
                    },
                    onFailed = { message -> if (sheet != "share") app.notices.tryEmit(message) },
                    modifier = modifier,
                    maxHeight = height,
                )
            }
        }
    val trackActions: @Composable (Modifier) -> Unit = { modifier ->
        selectedTrack?.let { track ->
            TrackActions(
                app,
                track,
                mode.order,
                playlistId,
                onLike = { like(track) },
                onPlaylist = { addToPlaylist(listOf(track.id)) },
                onOrder = { sheet = "playbackOrder" },
                onPlayAndContinueMood =
                    if (track.local || track.available) ({ playAndContinueMood(track) }) else null,
                onDownload = { onDownload(listOf(track.id)) },
                onRemoveFromLibrary = {
                    sheet = ""
                    libraryRemovalTelegram = true
                    libraryRemovalTrack = track
                },
                onRemoveLocal = {
                    sheet = ""
                    removeLocalTrack(track)
                },
                onShare = { sheet = "share" },
                onOpenTelegram = {
                    snackbar.currentSnackbarData?.dismiss()
                    app.action {
                        try {
                            app.platform.openUrl(app.messageLink(track))
                        } catch (_: Exception) {
                            error(tr(R.string.telegram_app_missing))
                        }
                    }
                    sheet = ""
                },
                onProfileChanged = {
                    profileChanged(track, it)
                    sheet = ""
                },
                onClose = ::closeSheet,
                modifier = modifier,
            )
        }
    }
    val settingsPane: @Composable (
        onClose: () -> Unit,
        onBack: (() -> Unit)?,
        onMetadata: () -> Unit,
        embeddedInDock: Boolean,
    ) -> Unit =
        { onClose, onBack, onMetadata, embeddedInDock ->
            SettingsSheet(
                app,
                library,
                auth.type == "authorizationStateReady",
                onConnect = {
                    sheet = ""
                    connect = true
                    app.telegram.start()
                },
                onLogout = {
                    sheet = ""
                    confirmLogout = true
                },
                onImport = {
                    sheet = ""
                    onImport()
                },
                onLocal = {
                    section = SECTION_MUSIC
                    navigate(0)
                    offline = true
                    sheet = ""
                },
                onResume = {
                    app.action {
                        val ids = app.library.pending()
                        if (ids.isEmpty()) app.notices.emit(tr(R.string.no_pending_downloads))
                        else onDownload(ids)
                    }
                },
                onCache = { sheet = "cache" },
                onSharing = { sheet = "sharingSettings" },
                onAcquisition = { sheet = "acquisition" },
                onSources = {
                    sheet = ""
                    section = SECTION_MUSIC
                    navigate(4)
                },
                onMetadata = onMetadata,
                onManual = {
                    manualBackToEmbedded = embeddedInDock
                    sheet = "manual"
                },
                onClose = onClose,
                onBack = onBack,
                embeddedInDock = embeddedInDock,
            )
        }
    val settingsContent: @Composable () -> Unit = {
        when (sheet) {
            "settings" ->
                settingsPane(
                    ::closeSheet,
                    null,
                    {
                        closeSheet()
                        smartMixOpen = false
                        metadata = true
                        browse = false
                    },
                    false,
                )
            "sharingSettings" ->
                SharingSettings(
                    app,
                    onBack = { sheet = "settings" },
                    onClose = ::closeSheet,
                )
            "cache" ->
                CacheScreen(
                    app,
                    auth.type == "authorizationStateReady",
                    onBack = { sheet = "settings" },
                    onConnect = {
                        sheet = ""
                        connect = true
                        app.telegram.start()
                    },
                    onClose = ::closeSheet,
                )
            "manual" ->
                ManualScreen(
                    app,
                    onBack = { sheet = if (manualBackToEmbedded) "" else "settings" },
                    onClose = ::closeSheet,
                )
        }
    }
    val smartMixShowing =
        smartMixOpen && section == SECTION_MUSIC && !fullPlayer && !radioHistoryOpen
    val musicBack =
        section == SECTION_MUSIC &&
            (browse ||
                metadata ||
                tab == -3 ||
                sourceId != null ||
                profileId != null ||
                playlistId != null ||
                profileHint != null)
    BackHandler(
        enabled =
            sheet.isEmpty() &&
                !editor &&
                !authVisible &&
                (smartMixShowing ||
                    fullPlayer ||
                    musicBack ||
                    radioHistoryOpen ||
                    (section == SECTION_RADIO && radioTab == 3) ||
                    connect)
    ) {
        when {
            fullPlayer -> fullPlayer = false
            radioHistoryOpen -> radioHistoryOpen = false
            smartMixShowing -> smartMixOpen = false
            section == SECTION_RADIO && radioTab == 3 -> {
                radioTab = lastRadioDestination.coerceIn(0, 2)
                browse = false
                metadata = false
            }
            section == SECTION_MUSIC && metadata -> metadata = false
            section == SECTION_MUSIC && browse -> browse = false
            section == SECTION_MUSIC && tab == -3 -> navigate(-1)
            connect -> connect = false
            section == SECTION_MUSIC &&
                (sourceId != null ||
                    profileId != null ||
                    playlistId != null ||
                    profileHint != null) -> {
                sourceId = null
                profileId = null
                profileHint = null
                playlistId = null
            }
        }
    }
    BackHandler(enabled = sheet.isNotEmpty()) {
        if (sheet == "manual") sheet = if (manualBackToEmbedded) "" else "settings"
        else if (sheet == "cache" || sheet == "sharingSettings") sheet = "settings"
        else closeSheet()
    }
    CompositionLocalProvider(
        LocalGlassState provides glassState,
        LocalDockInset provides
            (if (keyboardVisible) 12.dp
            else
                (if (current != null || externalItem != null) 72.dp else 8.dp) +
                    (if (wide) 0.dp else 70.dp) +
                    WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
    ) {
        Surface(
            Modifier.fillMaxSize(),
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.fillMaxSize().glassContent(0f)) {
                    PrismBackdrop(Modifier.fillMaxSize())
                    if (current != null && !fullPlayer) {
                        Artwork(
                            current,
                            160.dp,
                            Modifier.align(Alignment.BottomStart)
                                .offset(x = (-32).dp, y = 36.dp)
                                .blur(40.dp, BlurredEdgeTreatment.Unbounded)
                                .alpha(0.22f),
                        )
                    }
                }
                when {
                    startupError.isNotEmpty() ->
                        Box(
                            Modifier.fillMaxSize().padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(startupError, style = MaterialTheme.typography.bodyLarge)
                        }
                    authVisible ->
                        AuthScreen(
                            app,
                            auth,
                            onLocal = {
                                localMode = true
                                app.localMode()
                                connect = false
                            },
                            onBack = {
                                localMode = true
                                app.localMode()
                                connect = false
                            },
                        )
                    editor ->
                        PlaylistEditor(
                            app,
                            library,
                            addingTo,
                            onClose = { editor = false },
                            onSaved = { id ->
                                editor = false
                                navigate(2)
                                playlistId = id
                            },
                            onPickCover = onPickCover,
                        )
                    fullPlayer && externalItem != null && externalPodcastEpisode != null ->
                        PodcastPlayerScreen(
                            externalItem,
                            externalPodcastEpisode,
                            externalPodcastShow,
                            player,
                            onBack = { fullPlayer = false },
                            onMarkPlayed = {
                                app.podcasts.setPlayed(externalPodcastEpisode.id, it)
                            },
                        )
                    fullPlayer && externalItem != null ->
                        RadioPlayerScreen(
                            app,
                            externalItem,
                            externalStation,
                            radioNowPlaying,
                            playing,
                            player,
                            onBack = { fullPlayer = false },
                            onOpenHistory = {
                                fullPlayer = false
                                smartMixOpen = false
                                browse = false
                                metadata = false
                                section = SECTION_RADIO
                                if (radioTab !in 0..2) {
                                    radioTab = lastRadioDestination.coerceIn(0, 2)
                                }
                                radioHistoryOpen = true
                            },
                        )
                    fullPlayer && current != null ->
                        PlayerScreen(
                            current,
                            playing,
                            player,
                            onBack = { fullPlayer = false },
                            onMore = { anchor ->
                                selectedTrackId = current.id
                                trackAnchor = anchor
                                sheet = "track"
                            },
                            onShare =
                                if (auth.type == "authorizationStateReady")
                                    { anchor ->
                                        selectedTrackId = current.id
                                        trackAnchor = anchor
                                        sheet = "share"
                                    }
                                else null,
                            onLike = { like(current) },
                            onDownload = { onDownload(listOf(current.id)) },
                            onQueue = { sheet = "queue" },
                            onSpeed = { anchor ->
                                trackAnchor = anchor
                                sheet = "speed"
                            },
                            onOrder = { app.changePlaybackOrder(it) },
                            onRepeat = { app.playback?.setMode(repeat = it) },
                            crossfade = crossfade,
                            crossfadeSeconds = crossfadeSeconds,
                            onCrossfadeSettings = { sheet = "settings" },
                            cueState = cueState,
                            canMixNext = canMixNext,
                            playbackInteraction = playbackInteraction,
                            onMixNext = { app.playback?.mixNextNow() },
                            onNext = {
                                nextWithMixFallback(
                                    mixNext = { app.playback?.mixNextNow() == true },
                                    next = { player?.seekToNextMediaItem() },
                                )
                            },
                            moodContinuation = moodContinuation,
                            onConfirmMoodContinuation = {
                                app.playback?.confirmMoodContinuation()
                            },
                            onDismissMoodPrompt = { app.playback?.dismissMoodPrompt() },
                            onCancelMoodContinuation = {
                                app.playback?.cancelMoodContinuation()
                            },
                        )
                    else ->
                        Scaffold(
                            modifier = Modifier.imePadding(),
                            containerColor = Color.Transparent,
                            snackbarHost = { if (sheet.isEmpty()) GlassSnackbarHost(snackbar) },
                            bottomBar = {
                                if (!keyboardVisible)
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .padding(
                                                start = if (wide) 96.dp else 0.dp,
                                                bottom = 6.dp,
                                            )
                                            .navigationBarsPadding(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        when {
                                            externalItem != null &&
                                                externalPodcastEpisode != null ->
                                                PodcastMiniPlayer(
                                                    item = externalItem,
                                                    episode = externalPodcastEpisode,
                                                    show = externalPodcastShow,
                                                    playing = playing.playing,
                                                    loading = playing.loading,
                                                    onOpen = {
                                                        smartMixOpen = false
                                                        fullPlayer = true
                                                    },
                                                    onToggle = { togglePlayback(player) },
                                                )
                                            externalItem != null ->
                                                RadioMiniPlayer(
                                                    item = externalItem,
                                                    station = externalStation,
                                                    nowPlaying = radioNowPlaying,
                                                    favorites = radioFavorites,
                                                    playing = playing.playing,
                                                    loading = playing.loading,
                                                    onOpen = {
                                                        smartMixOpen = false
                                                        fullPlayer = true
                                                    },
                                                    onToggle = { togglePlayback(player) },
                                                    onFavorite = ::playRadioStation,
                                                )
                                            current != null ->
                                                MiniPlayer(
                                                    current,
                                                    player,
                                                    onOpen = {
                                                        smartMixOpen = false
                                                        fullPlayer = true
                                                    },
                                                    onToggle = { togglePlayback(player) },
                                                    onPrevious = { player?.seekToPreviousMediaItem() },
                                                    onNext = {
                                                        nextWithMixFallback(
                                                            mixNext = {
                                                                app.playback?.mixNextNow() == true
                                                            },
                                                            next = {
                                                                player?.seekToNextMediaItem()
                                                            },
                                                        )
                                                    },
                                                )
                                        }
                                        if (!wide)
                                            BoxWithConstraints(
                                                modifier =
                                                    Modifier.widthIn(max = 720.dp)
                                                        .fillMaxWidth()
                                                        .padding(
                                                            horizontal = 12.dp,
                                                            vertical = 5.dp,
                                                        )
                                                        .height(62.dp)
                                                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(31.dp))
                                                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(31.dp))
                                                        .padding(horizontal = 5.dp)
                                            ) {
                                                // Three destinations plus the section menu keep four equal cells; the
                                                // selection lens reuses the same one-quarter cell width.
                                                val selectedIndex =
                                                    when (section) {
                                                        SECTION_RADIO -> radioTab
                                                        SECTION_PODCASTS -> podcastTab
                                                        else -> sectionIndex
                                                    }
                                                val lensIndex = selectedIndex.takeIf { it in 0..2 }
                                                val destinations =
                                                    when (section) {
                                                        SECTION_RADIO ->
                                                            listOf(
                                                                0 to
                                                                    (tr(R.string.radio_discover) to
                                                                        Icons.Rounded.Radio),
                                                                1 to
                                                                    (tr(R.string.radio_favorites) to
                                                                        Icons.Rounded.FavoriteBorder),
                                                                2 to
                                                                    (tr(R.string.nav_search) to
                                                                        Icons.Rounded.Search),
                                                            )
                                                        SECTION_PODCASTS ->
                                                            listOf(
                                                                0 to
                                                                    (tr(R.string.podcast_continue) to
                                                                        Icons.Rounded.PlayArrow),
                                                                1 to
                                                                    (tr(R.string.podcast_subscriptions) to
                                                                        Icons.Rounded.LibraryMusic),
                                                                2 to
                                                                    (tr(R.string.podcast_discover) to
                                                                        Icons.Rounded.Search),
                                                            )
                                                        else ->
                                                            listOf(
                                                                0 to
                                                                    (tr(R.string.nav_home) to
                                                                        Icons.Rounded.Home),
                                                                1 to
                                                                    (tr(R.string.library) to
                                                                        Icons.Rounded.LibraryMusic),
                                                                2 to
                                                                    (tr(R.string.nav_search) to
                                                                        Icons.Rounded.Search),
                                                            )
                                                    }
                                                val cellWidth = maxWidth / 4
                                                val offset by
                                                    animateDpAsState(
                                                        cellWidth * (lensIndex ?: 0),
                                                        spring(
                                                            dampingRatio = 0.82f,
                                                            stiffness = 550f,
                                                        ),
                                                        label = "tab lens",
                                                    )
                                                if (lensIndex != null) {
                                                    Box(
                                                        Modifier.offset {
                                                                IntOffset(
                                                                    offset.roundToPx(),
                                                                    5.dp.roundToPx(),
                                                                )
                                                            }
                                                            .width(cellWidth)
                                                            .height(52.dp)
                                                            .liquidGlass(
                                                                26.dp,
                                                                tint = spectrumAccent(lensIndex),
                                                            )
                                                    )
                                                }
                                                Row(
                                                    Modifier.fillMaxSize(),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    destinations.forEach { (index, destination) ->
                                                        val (label, icon) = destination
                                                        val selected = index == lensIndex
                                                        val accent = spectrumAccent(index)
                                                        Column(
                                                            Modifier.weight(1f)
                                                                .height(52.dp)
                                                                .clip(RoundedCornerShape(26.dp))
                                                                .selectable(
                                                                    selected,
                                                                    role = Role.Tab,
                                                                ) {
                                                                    openBottom(index)
                                                                },
                                                            horizontalAlignment =
                                                                Alignment.CenterHorizontally,
                                                            verticalArrangement =
                                                                Arrangement.Center,
                                                        ) {
                                                            Icon(
                                                                icon,
                                                                label,
                                                                Modifier.size(23.dp),
                                                                tint =
                                                                    if (selected) accent
                                                                    else
                                                                        MaterialTheme.colorScheme
                                                                            .onSurfaceVariant,
                                                            )
                                                            Text(
                                                                label,
                                                                fontSize = 11.sp,
                                                                lineHeight = 14.sp,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                                color =
                                                                    if (selected) accent
                                                                    else
                                                                        MaterialTheme.colorScheme
                                                                            .onSurfaceVariant,
                                                            )
                                                        }
                                                    }
                                                    Box(
                                                        Modifier.weight(1f)
                                                            .fillMaxHeight(),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Column(
                                                            Modifier.fillMaxSize()
                                                                .clip(RoundedCornerShape(26.dp))
                                                                .clickable { sectionMenuOpen = true }
                                                                .semantics {
                                                                    contentDescription =
                                                                        tr(R.string.section_menu)
                                                                },
                                                            horizontalAlignment =
                                                                Alignment.CenterHorizontally,
                                                            verticalArrangement =
                                                                Arrangement.Center,
                                                        ) {
                                                            Icon(
                                                                sectionIcon(section),
                                                                null,
                                                                Modifier.size(23.dp),
                                                                tint =
                                                                    MaterialTheme.colorScheme
                                                                        .onSurfaceVariant,
                                                            )
                                                            Row(
                                                                verticalAlignment =
                                                                    Alignment.CenterVertically,
                                                            ) {
                                                                Text(
                                                                    sectionLabel(section),
                                                                    fontSize = 11.sp,
                                                                    lineHeight = 14.sp,
                                                                    maxLines = 1,
                                                                    overflow =
                                                                        TextOverflow.Ellipsis,
                                                                    color =
                                                                        MaterialTheme.colorScheme
                                                                            .onSurfaceVariant,
                                                                )
                                                                Icon(
                                                                    Icons.Rounded.ExpandMore,
                                                                    null,
                                                                    Modifier.size(14.dp),
                                                                    tint =
                                                                        MaterialTheme.colorScheme
                                                                            .onSurfaceVariant,
                                                                )
                                                            }
                                                        }
                                                        SectionSwitcherMenu(
                                                            expanded = sectionMenuOpen,
                                                            section = section,
                                                            onDismiss = {
                                                                sectionMenuOpen = false
                                                            },
                                                            onSelect = ::selectSectionFromMenu,
                                                            onSettings =
                                                                ::openSettingsForActiveSection,
                                                        )
                                                    }
                                                }
                                            }
                                    }
                            },
                        ) { padding ->
                            Column(
                                Modifier.padding(
                                        top = padding.calculateTopPadding(),
                                        start = if (wide) 96.dp else 0.dp,
                                    )
                                    .fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                UpdateBanner(app)
                                if (cache.clearing) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Text(
                                        tr(R.string.cache_clearing),
                                        Modifier.padding(horizontal = 16.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (!keyboardVisible && profile == null)
                                    CompositionLocalProvider(
                                        LocalGlassSourceSelection provides GlassEnvironmentSources
                                    ) {
                                        Row(
                                            Modifier.widthIn(max = 720.dp)
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                                .padding(start = 16.dp, end = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Image(
                                                painterResource(headerSticker),
                                                null,
                                                Modifier.size(28.dp),
                                            )
                                            Text(
                                                "MLib",
                                                Modifier.weight(1f).padding(start = 8.dp),
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                        }
                                    }
                                if (
                                    showConnectionBanner &&
                                        auth.type == "authorizationStateReady"
                                )
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            when (connection) {
                                                "connectionStateWaitingForNetwork" ->
                                                    tr(R.string.no_network)
                                                "connectionStateUpdating" ->
                                                    tr(R.string.telegram_updating)
                                                else -> tr(R.string.telegram_connecting)
                                            },
                                            Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        TextButton(
                                            onClick = {
                                                app.action { app.telegram.reconnect() }
                                            },
                                        ) { Text(tr(R.string.reconnect)) }
                                    }
                                LaunchedEffect(source?.id, profileId, library.tracks.size) {
                                    if (playlist == null) {
                                        val candidates =
                                            when {
                                                source != null ->
                                                    library.tracks.filter { it.chatId == source.id }
                                                profileId != null ->
                                                    library.tracks.filter {
                                                        it.profileUserId == profileId
                                                    }
                                                else -> emptyList()
                                            }
                                        if (candidates.any {
                                                !it.available && !it.local && !it.imported
                                            }
                                        ) {
                                            app.revalidateUnavailable(candidates)
                                        }
                                    }
                                }
                                if (section == SECTION_MUSIC && tab in 0..5) {
                                    Row(
                                        Modifier.widthIn(max = 720.dp)
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState())
                                            .padding(horizontal = 12.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        listOf(
                                            0 to tr(R.string.all_tracks),
                                            1 to tr(R.string.favorites),
                                            2 to tr(R.string.playlists),
                                            3 to tr(R.string.albums),
                                            5 to tr(R.string.artists),
                                        ).forEach { (index, label) ->
                                            FilterChip(
                                                selected =
                                                    !smartMixOpen &&
                                                        !browse &&
                                                        !metadata &&
                                                        tab == index,
                                                onClick = { navigate(index) },
                                                label = { Text(label) },
                                            )
                                        }
                                        FilterChip(
                                            selected = browse && !metadata && !smartMixOpen,
                                            onClick = {
                                                focus.clearFocus()
                                                smartMixOpen = false
                                                browse = true
                                                metadata = false
                                            },
                                            label = { Text(tr(R.string.explore)) },
                                        )
                                        FilterChip(
                                            selected = smartMixOpen,
                                            onClick = {
                                                focus.clearFocus()
                                                browse = false
                                                metadata = false
                                                smartMixOpen = true
                                            },
                                            label = { Text(tr(R.string.smart_mix_chip)) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                }
                                Box(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth()) {
                                    pages.SaveableStateProvider(
                                        "$section:$radioTab:$podcastTab:$tab:$playlistId:$sourceId:$profileId:$browse:$metadata:$radioHistoryOpen:$smartMixOpen"
                                    ) {
                                        when {
                                            smartMixShowing ->
                                                SmartMixScreen(
                                                    app,
                                                    onBack = { smartMixOpen = false },
                                                    onPlayMix = ::playMix,
                                                )
                                            metadata ->
                                                MetadataScreen(
                                                    app = app,
                                                    library = library,
                                                    playingId = playing.id,
                                                    onBack = { metadata = false },
                                                    onPlay = { track, tracks ->
                                                        play(track, tracks)
                                                    },
                                                )
                                            browse ->
                                                BrowseScreen(
                                                    library = library,
                                                    playingId = playing.id,
                                                    hideDuplicates = hideDuplicates,
                                                    onBack = { browse = false },
                                                    onPlay = { track, tracks ->
                                                        play(track, tracks)
                                                    },
                                                    onEditMetadata = { track, year, genre, protect ->
                                                        scope.launch {
                                                            app.library.updateTrackMetadata(
                                                                track.id,
                                                                year,
                                                                genre,
                                                                protect,
                                                            )
                                                        }
                                                    },
                                                )
                                            section == SECTION_PODCASTS ->
                                                PodcastScreen(app, podcastTab)
                                            section == SECTION_RADIO ->
                                                if (radioHistoryOpen) {
                                                    RadioHistoryScreen(
                                                        app,
                                                        onBack = { radioHistoryOpen = false },
                                                        onAcquire = { query ->
                                                            acquisitionSeed = query
                                                            acquisitionPrefillOnly = true
                                                            sheet = "acquisition"
                                                        },
                                                    )
                                                } else {
                                                    when (radioTab) {
                                                        0 ->
                                                            RadioScreen(
                                                                app,
                                                                RadioTab.DISCOVER,
                                                                onOpenHistory = {
                                                                    smartMixOpen = false
                                                                    radioHistoryOpen = true
                                                                },
                                                            )
                                                        1 ->
                                                            RadioScreen(
                                                                app,
                                                                RadioTab.FAVORITES,
                                                                onOpenHistory = {
                                                                    smartMixOpen = false
                                                                    radioHistoryOpen = true
                                                                },
                                                            )
                                                        2 ->
                                                            RadioScreen(
                                                                app,
                                                                RadioTab.SEARCH,
                                                                onOpenHistory = {
                                                                    smartMixOpen = false
                                                                    radioHistoryOpen = true
                                                                },
                                                            )
                                                        else ->
                                                            Column(Modifier.fillMaxSize()) {
                                                                settingsPane(
                                                                    { radioTab = lastRadioDestination.coerceIn(0, 2) },
                                                                    { radioTab = lastRadioDestination.coerceIn(0, 2) },
                                                                    {
                                                                        smartMixOpen = false
                                                                        metadata = true
                                                                        browse = false
                                                                    },
                                                                    true,
                                                                )
                                                            }
                                                    }
                                                }
                                            tab == -3 ->
                                                Column(Modifier.fillMaxSize()) {
                                                    settingsPane(
                                                        { navigate(-1) },
                                                        { navigate(-1) },
                                                        {
                                                            smartMixOpen = false
                                                            metadata = true
                                                            browse = false
                                                        },
                                                        true,
                                                    )
                                                }
                                            tab == -1 ->
                                                HomeScreen(
                                                    library,
                                                    playing.id,
                                                    onPlay = { track, tracks ->
                                                        play(track, tracks)
                                                    },
                                                    onOpenPlaylist = { id ->
                                                        navigate(2)
                                                        playlistId = id
                                                    },
                                                    onSearchTelegram = { q ->
                                                        acquisitionSeed = q
                                                        acquisitionPrefillOnly = true
                                                        sheet = "acquisition"
                                                    },
                                                    missingFor = { album ->
                                                        app.knownTracklist(album)?.let { expected ->
                                                            AlbumCompletion.missing(
                                                                expected,
                                                                album.tracks
                                                                    .mapNotNull(library.byId::get)
                                                                    .map { it.title },
                                                            ).size
                                                        }
                                                    },
                                                    hideDuplicates = hideDuplicates,
                                                )
                                            tab == -2 ->
                                                SearchScreen(
                                                    library,
                                                    onPlay = { track, tracks ->
                                                        play(track, tracks)
                                                    },
                                                    onSearchTelegram = { q ->
                                                        acquisitionSeed = q
                                                        acquisitionPrefillOnly = true
                                                        sheet = "acquisition"
                                                    },
                                                    onOpenSmartMix = {
                                                        focus.clearFocus()
                                                        browse = false
                                                        metadata = false
                                                        radioHistoryOpen = false
                                                        smartMixOpen = true
                                                    },
                                                )
                                            tab == 0 ||
                                                tab == 1 ||
                                                tab == 2 && playlist != null ||
                                                tab == 4 && (source != null || profileId != null) -> {
                                                LaunchedEffect(playlist?.id, playlist?.tracks?.size) {
                                                    val current = playlist ?: return@LaunchedEffect
                                                    app.revalidateUnavailable(
                                                        current.tracks.mapNotNull { library.byId[it] }
                                                    )
                                                    val state = app.library.state.value
                                                    val after =
                                                        state.playlists.firstOrNull { it.id == current.id }
                                                            ?: return@LaunchedEffect
                                                    val unavailable =
                                                        after.tracks.mapNotNull { state.byId[it] }.filter {
                                                            !it.available && !it.local &&
                                                                !it.imported && it.profileUserId == 0L
                                                        }
                                                    if (unavailable.isNotEmpty()) {
                                                        val repaired =
                                                            app.library.repairPlaylistTracks(current.id)
                                                        if (repaired > 0) {
                                                            app.notices.emit(
                                                                tr(R.string.playlist_repaired, repaired)
                                                            )
                                                        }
                                                    }
                                                }
                                                MusicScreen(
                                                    hideDuplicates = groupedView,
                                                    library,
                                                    playing.id,
                                                    playing.order,
                                                    download,
                                                    if (profile != null)
                                                        profile.id in profileLoading
                                                    else busy,
                                                    tab == 1,
                                                    if (tab == 0) offline else false,
                                                    source,
                                                    playlist,
                                                    selectionReset,
                                                    onOffline = { offline = it },
                                                    onSource = { sourceId = it },
                                                    onBack = {
                                                        playlistId = null
                                                        sourceId = null
                                                        profileId = null
                                                        profileHint = null
                                                    },
                                                    onPlay = { track, tracks ->
                                                        play(
                                                            track,
                                                            tracks,
                                                            playlist?.id,
                                                            mixOverride = false,
                                                        )
                                                    },
                                                    onLike = { like(it) },
                                                    onMore = { track, anchor ->
                                                        selectedTrackId = track.id
                                                        trackAnchor = anchor
                                                        sheet = "track"
                                                    },
                                                    onImport = onImport,
                                                    onChats = { navigate(3) },
                                                    onChooseSource = { sheet = "sourceFilter" },
                                                    onRefresh = {
                                                        app.action {
                                                            if (profile != null)
                                                                app.profiles.load(
                                                                    profile.id,
                                                                    force = true,
                                                                )
                                                            else app.refresh()
                                                        }
                                                    },
                                                    onOrder = { app.changePlaybackOrder(it) },
                                                    onDownload = onDownload,
                                                    onAddToPlaylist = { addToPlaylist(it) },
                                                    onSearchChats = { q ->
                                                        app.action { app.searchMusic(q) }
                                                    },
                                                    onSearchTelegram = { q ->
                                                        acquisitionSeed = q
                                                        acquisitionPrefillOnly = false
                                                        sheet = "acquisition"
                                                    },
                                                    onAddTracks = { editPlaylist(playlistId) },
                                                    onPlaylistMenu = {
                                                        managedPlaylist = playlist
                                                        sheet = "playlist"
                                                    },
                                                    onRemoveTracks = { ids ->
                                                        playlistId?.let { id ->
                                                            app.action {
                                                                app.library.removeFromPlaylist(
                                                                    id,
                                                                    ids,
                                                                )
                                                            }
                                                        }
                                                    },
                                                    onRemoveLibraryTracks = { tracks, deleteFromTelegram ->
                                                        app.removeLibraryTracks(
                                                            tracks,
                                                            deleteFromTelegram,
                                                        )
                                                    },
                                                    profile = profile,
                                                    profileFavorites = groupedFavorites,
                                                    ownProfile = profile?.id == selfProfileId,
                                                    profileError = profileErrors[profile?.id],
                                                    onProfileSelected = { selected ->
                                                        profile?.let {
                                                            app.action {
                                                                app.profiles.select(it, selected)
                                                            }
                                                        }
                                                    },
                                                    onProfileTelegram = {
                                                        profile?.let {
                                                            app.platform.openUrl(
                                                                if (it.username.isNotEmpty())
                                                                    "https://t.me/${it.username}"
                                                                else "tg://user?id=${it.id}"
                                                            )
                                                        }
                                                    },
                                                )
                                                }
                                            tab == 2 ->
                                                PlaylistsScreen(
                                                    library,
                                                    onCreate = { editPlaylist() },
                                                    onOpen = { playlistId = it },
                                                    onMore = {
                                                        managedPlaylist = it
                                                        sheet = "playlist"
                                                    },
                                                    onDownloadToDevice = ::downloadToDevice,
                                                    download = download,
                                                    onReorder = { sheet = "playlists_order" },
                                                )
                                            tab == 3 ->
                                                AlbumsScreen(
                                                    library = library,
                                                    onOpen = { albumId = it },
                                                    onPlay = { track, tracks -> play(track, tracks) },
                                                    onDelete = { id -> app.action { app.library.deleteAlbum(id) } },
                                                    onCreate = { title, artist, tracks ->
                                                        app.action { app.library.createOrUpdateAlbum(title, artist, tracks) }
                                                    },
                                                    onDeduplicate = { app.action { app.library.deduplicateAlbums() } },
                                                    onAutoDetect = { app.action { app.autoDetectAlbums() } },
                                                    onRemoveTrack = { id, track -> app.action { app.library.removeFromAlbum(id, listOf(track)) } },
                                                    onReorder = { id, order -> app.action { app.library.reorderAlbum(id, order) } },
                                                    onDownloadToDevice = ::downloadToDevice,
                                                    download = download,
                                                    onDownload = { album ->
                                                        sheet = "acquisition"
                                                        app.action {
                                                            app.acquisition.search(
                                                                listOf(album.artist, album.title).filter(String::isNotBlank).joinToString(" "),
                                                                AcquisitionContentType.ALBUM,
                                                                AcquisitionProvider.DEEZER,
                                                                targetAlbumId = album.id,
                                                            )
                                                        }
                                                    },
                                                    onUpdate = { id, title, artist, year, cover, genre ->
                                                        app.action { app.library.updateAlbumMetadata(id, title, artist, year, cover, genre) }
                                                    },
                                                    onSuggestCovers = { title, artist -> app.suggestAlbumCovers(title, artist) },
                                                    onRepairUnavailable = { album ->
                                                        val tracks =
                                                            album.tracks.mapNotNull {
                                                                app.library.state.value.byId[it]
                                                            }
                                                        app.revalidateUnavailable(tracks)
                                                        val after =
                                                            app.library.state.value.albums
                                                                .firstOrNull { it.id == album.id }
                                                                ?: album
                                                        val unavailable =
                                                            after.tracks.mapNotNull {
                                                                app.library.state.value.byId[it]
                                                            }.filter {
                                                                !it.available && !it.local &&
                                                                    !it.imported && it.profileUserId == 0L
                                                            }
                                                        if (unavailable.isNotEmpty()) {
                                                            val repaired =
                                                                app.library.repairAlbumTracks(album.id)
                                                            if (repaired > 0) {
                                                                app.notices.emit(
                                                                    tr(R.string.album_repaired, repaired)
                                                                )
                                                            }
                                                        }
                                                    },
                                                    onEnrich = { album -> app.enrichAlbum(album) },
                                                    onKnowledge = { album ->
                                                        Knowledge.album(album.artist, album.title)
                                                    },
                                                    onTracklist = { album ->
                                                        app.albumTracklist(album)
                                                    },
                                                    onPickCover = onPickCover,
                                                    onPrepareCover = { bytes -> app.prepareCover(bytes) },
                                                )
                                            tab == 5 ->
                                                ArtistsScreen(
                                                    library,
                                                    playing.id,
                                                    onPlay = { track, tracks ->
                                                        play(track, tracks)
                                                    },
                                                    onDownload = onDownload,
                                                    onSearchTelegram = { q ->
                                                        acquisitionSeed = q
                                                        acquisitionPrefillOnly = true
                                                        sheet = "acquisition"
                                                    },
                                                    onKnowledge = { name ->
                                                        Knowledge.artist(name)
                                                    },
                                                )                                            else ->
                                                SourcesScreen(
                                                    app,
                                                    library,
                                                    busy,
                                                    auth.type == "authorizationStateReady",
                                                    onConnect = {
                                                        connect = true
                                                        app.telegram.start()
                                                    },
                                                    onAdd = { sheet = "chats" },
                                                    onOpen = {
                                                        sourceId = "chat:$it"
                                                    },
                                                    onProfile = ::openProfile,
                                                    onRemove = { s ->
                                                        app.action {
                                                            if (s.profile)
                                                                library.profiles
                                                                    .firstOrNull { it.id == s.id }
                                                                    ?.let {
                                                                        app.profiles.select(
                                                                            it,
                                                                            false,
                                                                        )
                                                                    }
                                                            else
                                                                app.library.source(
                                                                    ChatChoice(s.id, s.title),
                                                                    false,
                                                                )
                                                        }
                                                    },
                                                    onRefresh = { app.action { app.refresh() } },
                                                )
                                        }
                                    }
                                    if (tab == 4) {
                                        TextButton(
                                            onClick = { navigate(0) },
                                            modifier =
                                                Modifier.align(Alignment.TopStart)
                                                    .padding(8.dp),
                                        ) {
                                            Icon(
                                                Icons.AutoMirrored.Rounded.ArrowBack,
                                                tr(R.string.back),
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(tr(R.string.library))
                                        }
                                    }
                                }
                            }
                        }
                }
                if (wide && !fullPlayer && !editor && !authVisible) {
                    CompositionLocalProvider(
                        LocalGlassSourceSelection provides GlassEnvironmentSources
                    ) {
                        Column(
                            Modifier.align(Alignment.CenterStart)
                                .padding(start = 16.dp)
                                .width(76.dp)
                                .liquidGlass(32.dp, strong = true)
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val selectedIndex =
                                when (section) {
                                    SECTION_RADIO -> radioTab
                                    SECTION_PODCASTS -> podcastTab
                                    else -> sectionIndex
                                }
                            val lensIndex = selectedIndex.takeIf { it in 0..2 }
                            val destinations =
                                when (section) {
                                    SECTION_RADIO ->
                                        listOf(
                                            R.string.radio_discover to Icons.Rounded.Radio,
                                            R.string.radio_favorites to Icons.Rounded.FavoriteBorder,
                                            R.string.nav_search to Icons.Rounded.Search,
                                        )
                                    SECTION_PODCASTS ->
                                        listOf(
                                            R.string.podcast_continue to Icons.Rounded.PlayArrow,
                                            R.string.podcast_subscriptions to
                                                Icons.Rounded.LibraryMusic,
                                            R.string.podcast_discover to Icons.Rounded.Search,
                                        )
                                    else ->
                                        listOf(
                                            R.string.nav_home to Icons.Rounded.Home,
                                            R.string.library to Icons.Rounded.LibraryMusic,
                                            R.string.nav_search to Icons.Rounded.Search,
                                        )
                                }
                            destinations.forEachIndexed { index, (label, icon) ->
                                val selected = index == lensIndex
                                Column(
                                    Modifier.fillMaxWidth()
                                        .heightIn(min = 68.dp)
                                        .then(
                                            if (selected)
                                                Modifier.liquidGlass(
                                                    26.dp,
                                                    tint = spectrumAccent(index),
                                                )
                                            else Modifier
                                        )
                                        .clip(RoundedCornerShape(26.dp))
                                        .selectable(selected, role = Role.Tab) {
                                            openBottom(index)
                                        },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        icon,
                                        null,
                                        tint =
                                            if (selected) spectrumAccent(index)
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(tr(label), fontSize = 10.sp, maxLines = 1)
                                }
                            }
                            Box(
                                Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .heightIn(min = 68.dp)
                                        .clip(RoundedCornerShape(26.dp))
                                        .clickable { sectionMenuOpen = true }
                                        .semantics {
                                            contentDescription = tr(R.string.section_menu)
                                        },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Icon(
                                        sectionIcon(section),
                                        null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            sectionLabel(section),
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Icon(
                                            Icons.Rounded.ExpandMore,
                                            null,
                                            Modifier.size(12.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                SectionSwitcherMenu(
                                    expanded = sectionMenuOpen,
                                    section = section,
                                    onDismiss = { sectionMenuOpen = false },
                                    onSelect = ::selectSectionFromMenu,
                                    onSettings = ::openSettingsForActiveSection,
                                )
                            }
                        }
                    }
                }
                if (settingsPage && trackPopup) {
                    Popup(
                        alignment = Alignment.Center,
                        onDismissRequest = ::closeSheet,
                        properties = PopupProperties(focusable = true),
                    ) {
                        Column(
                            Modifier.width(
                                    (LocalConfiguration.current.screenWidthDp - 48)
                                        .dp
                                        .coerceAtMost(640.dp)
                                )
                                .heightIn(max = (LocalConfiguration.current.screenHeightDp - 48).dp)
                                .onPreviewKeyEvent {
                                    it.key == Key.Escape &&
                                        it.type == KeyEventType.KeyDown &&
                                        app.backActions.back()
                                }
                                .liquidGlass(30.dp, strong = true)
                                .padding(vertical = 12.dp)
                        ) {
                            GlassSnackbarHost(snackbar)
                            settingsContent()
                        }
                    }
                }
                if ((fullPlayer || editor || authVisible) && sheet.isEmpty())
                    Box(
                        Modifier.fillMaxSize().safeDrawingPadding().imePadding(),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        GlassSnackbarHost(snackbar)
                    }
                if (sheet in listOf("track", "share", "speed") && trackPopup) {
                    val density = LocalDensity.current
                    val margin = with(density) { 8.dp.roundToPx() }
                    Popup(
                        popupPositionProvider =
                            remember(trackAnchor, margin) {
                                TrackMenuPosition(trackAnchor, margin)
                            },
                        onDismissRequest = { sheet = "" },
                        properties = PopupProperties(focusable = true),
                    ) {
                        Column(
                            Modifier.width(
                                    (LocalConfiguration.current.screenWidthDp - 32)
                                        .dp
                                        .coerceAtMost(if (sheet == "share") 420.dp else 380.dp)
                                )
                                .heightIn(max = (LocalConfiguration.current.screenHeightDp - 32).dp)
                                .liquidGlass(24.dp, strong = true)
                                .padding(vertical = 8.dp)
                        ) {
                            if (sheet == "speed")
                                PlaybackSpeedSheet(playing, player, onClose = ::closeSheet)
                            else if (sheet == "share")
                                shareContent(
                                    Modifier,
                                    (LocalConfiguration.current.screenHeightDp - 64).dp,
                                )
                            else trackActions(Modifier.weight(1f, fill = false))
                        }
                    }
                }
                if (
                    sheet.isNotEmpty() &&
                        !(trackPopup &&
                            (settingsPage || sheet in listOf("track", "share", "speed")))
                ) {
                    ModalBottomSheet(
                        onDismissRequest = {
                            notifyBackgroundAcquisition()
                            sheet = ""
                        },
                        sheetState = modalState,
                        containerColor = Color.Transparent,
                        dragHandle = null,
                    ) {
                        Column(Modifier.fillMaxWidth().liquidGlass(30.dp, strong = true)) {
                            if (sheet == "speed")
                                Box(
                                    Modifier.align(Alignment.CenterHorizontally)
                                        .padding(top = 10.dp, bottom = 2.dp)
                                        .size(32.dp, 4.dp)
                                        .background(
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                                alpha = 0.4f
                                            ),
                                            RoundedCornerShape(2.dp),
                                        )
                                )
                            else
                                BottomSheetDefaults.DragHandle(
                                    modifier = Modifier.align(Alignment.CenterHorizontally),
                                    color =
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                            alpha = 0.5f
                                        ),
                                )
                            MatchDialogSystemBars()
                            CompositionLocalProvider(
                                LocalContentColor provides MaterialTheme.colorScheme.onSurface
                            ) {
                                GlassSnackbarHost(snackbar)
                                when (sheet) {
                                    "settings",
                                    "sharingSettings",
                                    "cache",
                                    "manual" -> settingsContent()
                                    "acquisition" ->
                                        AcquisitionSheet(
                                            app,
                                            onClose = ::closeSheet,
                                            initialQuery = acquisitionSeed,
                                            autoSearch = !acquisitionPrefillOnly,
                                        )
                                    "share" -> shareContent(Modifier, null)
                                    "chats" ->
                                        SourcePicker(
                                            app,
                                            library,
                                            onDone = {
                                                sheet = ""
                                            },
                                            onProfile = ::openProfile,
                                        )
                                    "sourceFilter" ->
                                        Box(Modifier.navigationBarsPadding().imePadding()) {
                                            SourceSelectionPanel(
                                                library,
                                                source,
                                                onSource = {
                                                    sourceId = it
                                                    sheet = ""
                                                },
                                                onManage = {
                                                    sheet = ""
                                                    navigate(3)
                                                },
                                                onClose = ::closeSheet,
                                            )
                                        }
                                    "queue" ->
                                        QueueSheet(
                                            library,
                                            playing,
                                            app,
                                            moodContinuation = moodContinuation,
                                            onConfirmMoodContinuation = {
                                                app.playback?.confirmMoodContinuation()
                                            },
                                            onDismissMoodPrompt = {
                                                app.playback?.dismissMoodPrompt()
                                            },
                                            onContinueMoodNow = {
                                                app.playback?.continueMoodNow()
                                            },
                                            onCancelMoodContinuation = {
                                                app.playback?.cancelMoodContinuation()
                                            },
                                            external = externalItem != null,
                                        )
                                    "speed" ->
                                        PlaybackSpeedSheet(
                                            playing,
                                            player,
                                            onClose = ::closeSheet,
                                        )
                                    "playbackOrder" ->
                                        Column(
                                            Modifier.fillMaxWidth()
                                                .padding(horizontal = 16.dp)
                                                .navigationBarsPadding()
                                        ) {
                                            Text(
                                                tr(R.string.playback_order),
                                                style = MaterialTheme.typography.headlineSmall,
                                                modifier = Modifier.padding(bottom = 12.dp),
                                            )
                                            PlaybackOrderChoices(mode.order) {
                                                app.changePlaybackOrder(it)
                                                sheet = ""
                                            }
                                            Spacer(Modifier.height(12.dp))
                                        }
                                    "addPlaylist" ->
                                        AddToPlaylistSheet(
                                            app,
                                            library,
                                            playlistTracks,
                                            onDone = {
                                                sheet = ""
                                                selectionReset++
                                                app.notices.tryEmit(tr(R.string.added_to_playlist))
                                            },
                                        )
                                    "order" ->
                                        (activePlaylist ?: managedPlaylist)?.let { p ->
                                            PlaylistOrderSheet(
                                                app,
                                                library,
                                                p.id,
                                                onDone = { sheet = "" },
                                            )
                                        }
                                    "playlists_order" ->
                                        PlaylistCatalogOrderSheet(
                                            app,
                                            library,
                                            onDone = { sheet = "" },
                                        )
                                    "playlist" ->
                                        (activePlaylist ?: managedPlaylist)?.let { p ->
                                            Column(
                                                Modifier.navigationBarsPadding()
                                                    .padding(horizontal = 16.dp)
                                                    .verticalScroll(rememberScrollState())
                                            ) {
                                                Text(
                                                    p.name,
                                                    style = MaterialTheme.typography.headlineSmall,
                                                    modifier = Modifier.padding(bottom = 12.dp),
                                                )
                                                PlaylistMixToggle(
                                                    mixEnabled =
                                                        activePlaylist?.mixEnabled
                                                            ?: p.mixEnabled,
                                                    enabled = activePlaylist != null,
                                                    onCheckedChange = { enabled ->
                                                        app.action {
                                                            app.library.setPlaylistMixEnabled(
                                                                p.id,
                                                                enabled,
                                                            )
                                                        }
                                                    },
                                                )
                                                ActionRow(
                                                    Icons.Rounded.PlaylistAdd,
                                                    tr(R.string.add_tracks),
                                                ) {
                                                    editPlaylist(p.id)
                                                }
                                                ActionRow(
                                                    Icons.Rounded.Download,
                                                    "Transferir para o dispositivo",
                                                ) {
                                                    downloadToDevice(p.tracks)
                                                    closeSheet()
                                                }
                                                ActionRow(
                                                    Icons.Rounded.SwapVert,
                                                    tr(R.string.change_order),
                                                ) {
                                                    sheet = "order"
                                                }
                                                ActionRow(
                                                    Icons.Rounded.Image,
                                                    tr(R.string.playlist_description_cover),
                                                ) {
                                                    playlistDescription = p.description
                                                    playlistCoverUrl = p.coverUrl
                                                    sheet = ""
                                                    editPlaylistDetails = true
                                                }
                                                ActionRow(
                                                    Icons.Rounded.Edit,
                                                    tr(R.string.rename),
                                                ) {
                                                    renameText = p.name
                                                    sheet = ""
                                                    rename = true
                                                }
                                                ActionRow(
                                                    Icons.Rounded.DeleteOutline,
                                                    tr(R.string.delete_playlist),
                                                ) {
                                                    sheet = ""
                                                    delete = true
                                                }
                                                Spacer(Modifier.height(12.dp))
                                            }
                                        }
                                    "track" -> trackActions(Modifier.navigationBarsPadding())
                                }
                            }
                        }
                    }
                }
                libraryRemovalTrack?.let { pending ->
                    LibraryRemovalConfirmDialog(
                        title = tr(R.string.library_removal_single_title),
                        track = pending,
                        deleteFromTelegram = libraryRemovalTelegram,
                        onDeleteFromTelegramChange = {
                            if (!libraryRemoving) libraryRemovalTelegram = it
                        },
                        loading = libraryRemoving,
                        onDismiss = {
                            if (!libraryRemoving) libraryRemovalTrack = null
                        },
                        onConfirm = { confirmLibraryRemoval() },
                    )
                }
                if (rename)
                    GlassDialog(
                        onDismissRequest = { rename = false },
                        title = { Text(tr(R.string.playlist_name)) },
                        text = {
                            OutlinedTextField(
                                renameText,
                                { renameText = it.take(80) },
                                singleLine = true,
                                label = { Text(tr(R.string.name)) },
                            )
                        },
                        confirmButton = {
                            TextButton(
                                enabled = renameText.isNotBlank(),
                                onClick = {
                                    val id = activePlaylist?.id ?: managedPlaylist?.id
                                    val name = renameText
                                    if (id != null)
                                        app.action { app.library.renamePlaylist(id, name) }
                                    rename = false
                                },
                            ) {
                                Text(tr(R.string.save))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { rename = false }) { Text(tr(R.string.cancel)) }
                        },
                    )
                if (editPlaylistDetails)
                    GlassDialog(
                        onDismissRequest = { editPlaylistDetails = false },
                        title = { Text(tr(R.string.playlist_description_cover_title)) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = playlistDescription,
                                    onValueChange = { playlistDescription = it.take(512) },
                                    label = { Text(tr(R.string.description)) },
                                    minLines = 2,
                                    maxLines = 4,
                                )
                                OutlinedTextField(
                                    value = playlistCoverUrl,
                                    onValueChange = { playlistCoverUrl = it.take(4096) },
                                    label = { Text(tr(R.string.cover_url)) },
                                    singleLine = true,
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    val id = activePlaylist?.id ?: managedPlaylist?.id
                                    if (id != null) app.action {
                                        app.library.updatePlaylistMetadata(
                                            id,
                                            playlistDescription,
                                            playlistCoverUrl,
                                        )
                                    }
                                    editPlaylistDetails = false
                                },
                            ) { Text(tr(R.string.save)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { editPlaylistDetails = false }) {
                                Text(tr(R.string.cancel))
                            }
                        },
                    )
                if (delete)
                    GlassDialog(
                        onDismissRequest = { delete = false },
                        title = { Text(tr(R.string.delete_playlist_title)) },
                        text = {
                            Text(
                                tr(
                                    R.string.delete_playlist_help,
                                    activePlaylist?.name ?: managedPlaylist?.name.orEmpty(),
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    val id = activePlaylist?.id ?: managedPlaylist?.id
                                    if (id != null)
                                        app.action {
                                            app.library.deletePlaylist(id)
                                            if (playlistId == id) playlistId = null
                                        }
                                    delete = false
                                }
                            ) {
                                Text(tr(R.string.delete))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { delete = false }) { Text(tr(R.string.cancel)) }
                        },
                    )
                if (confirmLogout)
                    GlassDialog(
                        onDismissRequest = { confirmLogout = false },
                        title = { Text(tr(R.string.logout_title)) },
                        text = {
                            Text(tr(R.string.logout_help))
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    confirmLogout = false
                                    app.action { app.logout() }
                                }
                            ) {
                                Text(tr(R.string.leave))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmLogout = false }) {
                                Text(tr(R.string.cancel))
                            }
                        },
                    )
            }
        }
    }
}

private class TrackMenuPosition(private val anchor: IntRect, private val margin: Int) :
    PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x =
            if (layoutDirection == LayoutDirection.Ltr) anchor.right - popupContentSize.width
            else anchor.left
        val below = anchor.bottom + margin
        val y =
            if (below + popupContentSize.height <= windowSize.height - margin) below
            else anchor.top - margin - popupContentSize.height
        return IntOffset(
            x.coerceIn(
                margin,
                (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin),
            ),
            y.coerceIn(
                margin,
                (windowSize.height - popupContentSize.height - margin).coerceAtLeast(margin),
            ),
        )
    }
}

@Composable
fun ActionRow(
    icon: ImageVector,
    text: String,
    supportingText: String? = null,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = if (compact) 48.dp else 56.dp)
            .padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(if (compact) 20.dp else 24.dp))
        Column(Modifier.weight(1f).padding(start = 18.dp)) {
            Text(
                text,
                style =
                    if (compact) MaterialTheme.typography.bodyMedium
                    else MaterialTheme.typography.bodyLarge,
            )
            if (supportingText != null)
                Text(
                    supportingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
        }
    }
}

@Composable
private fun MiniPlayer(
    track: Track,
    player: Player?,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    val app = LocalApp.current
    val crossfade by app.crossfadeState.collectAsStateWithLifecycle()
    val state = observePlayer(player)
    val narrow = LocalConfiguration.current.screenWidthDp < 360
    val controlSize =
        if (player?.supportsVolumeControl == true && LocalConfiguration.current.screenWidthDp < 480)
            40.dp
        else 48.dp
    Column(
        Modifier.widthIn(max = 720.dp)
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(26.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f), RoundedCornerShape(26.dp))
            .clip(RoundedCornerShape(26.dp))
            .clickable(onClick = onOpen)
    ) {
        Row(
            Modifier.padding(start = 8.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(track, if (narrow) 36.dp else 44.dp)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    track.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (!narrow || state.speed != 1f)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (!narrow)
                            Text(
                                track.subtitle,
                                Modifier.weight(1f, fill = false),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        if (state.speed != 1f)
                            Text(
                                playbackSpeedLabel(state.speed),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                            )
                    }
                if (crossfade.visible) {
                    Spacer(Modifier.height(2.dp))
                    CrossfadeMiniBadge(crossfade)
                }
            }
            IconButton(onClick = onPrevious, modifier = Modifier.size(controlSize)) {
                Icon(Icons.Rounded.SkipPrevious, tr(R.string.previous_track))
            }
            GlassIconButton(onClick = onToggle, tint = spectrumAccent(0), size = controlSize) {
                if (state.loading)
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else
                    Icon(
                        if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (state.playing) tr(R.string.pause) else tr(R.string.continue_action),
                    )
            }
            IconButton(onClick = onNext, modifier = Modifier.size(controlSize)) {
                Icon(Icons.Rounded.SkipNext, tr(R.string.next_track))
            }
            if (player?.supportsVolumeControl == true)
                PlaybackVolumeButton(player, state, controlSize)
        }
        MiniPlayerProgress(player)
    }
}

@Composable
private fun MiniPlayerProgress(player: Player?) {
    val state = observePlayer(player, positionUpdates = true)
    LinearProgressIndicator(
        progress = {
            if (state.duration > 0) (state.position.toFloat() / state.duration).coerceIn(0f, 1f)
            else 0f
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).height(2.dp),
        trackColor = Color.Transparent,
    )
}
