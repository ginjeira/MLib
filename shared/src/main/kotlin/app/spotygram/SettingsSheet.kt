package app.spotygram

import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SettingsHeader(
    title: Int,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null)
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, tr(R.string.back))
            }
        Text(
            tr(title),
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.weight(1f),
        )
        actions()
        IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, tr(R.string.close)) }
    }
}

@Composable
private fun SettingsAreaHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Column {
        Row(
            Modifier.fillMaxWidth()
                .toggleable(
                    value = expanded,
                    role = Role.Button,
                    onValueChange = { onToggle() },
                )
                .semantics {
                    stateDescription =
                        if (expanded) tr(R.string.settings_area_expanded)
                        else tr(R.string.settings_area_collapsed)
                }
                .heightIn(min = 56.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            Icon(
                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
    }
}

fun LazyListScope.settingsArea(
    id: String,
    title: String,
    expandedAreas: MutableMap<String, Boolean>,
    content: LazyListScope.() -> Unit,
) {
    item(key = "area:$id") {
        SettingsAreaHeader(
            title = title,
            expanded = expandedAreas[id] == true,
            onToggle = { expandedAreas[id] = expandedAreas[id] != true },
        )
    }
    if (expandedAreas[id] == true) content()
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SettingsSheet(
    app: SpotygramApp,
    library: LibraryState,
    connected: Boolean,
    onConnect: () -> Unit,
    onLogout: () -> Unit,
    onImport: () -> Unit,
    onLocal: () -> Unit,
    onResume: () -> Unit,
    onCache: () -> Unit,
    onSharing: () -> Unit,
    onAcquisition: () -> Unit,
    onSources: () -> Unit,
    onMetadata: () -> Unit,
    onManual: () -> Unit,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null,
    embeddedInDock: Boolean = false,
) {
    val theme by app.theme.collectAsStateWithLifecycle()
    val hideDuplicates by app.hideDuplicates.collectAsStateWithLifecycle()
    var dedupDestinationOnly by remember {
        // ACQ-02: an absent preference means the new destination-only default.
        // Older builds only wrote this key when the user changed it, so a stored
        // false is an explicit opt-in to cross-source reuse and is preserved.
        mutableStateOf(
            app.prefs.getBoolean(
                "dedup_destination_only",
                MusicAcquisitionRules.DEFAULT_DEDUP_DESTINATION_ONLY,
            )
        )
    }
    var autoDownloadFavorites by remember {
        mutableStateOf(app.prefs.getBoolean("auto_download_favorites", false))
    }
    var appLock by remember { mutableStateOf(app.prefs.getBoolean("app_lock", false)) }
    val resumeLongAudio by app.resumeLongAudio.collectAsStateWithLifecycle()
    val resumeMinutes by app.resumeMinutes.collectAsStateWithLifecycle()
    val androidAutoAutoplay by app.androidAutoAutoplay.collectAsStateWithLifecycle()
    val currentEqualizer by app.equalizerPreset.collectAsStateWithLifecycle()
    val currentCustom by app.customEqualizer.collectAsStateWithLifecycle()
    val currentCarEqualizer by app.carEqualizerPreset.collectAsStateWithLifecycle()
    val currentCarCustom by app.carCustomEqualizer.collectAsStateWithLifecycle()
    val carSession by app.carSession.collectAsStateWithLifecycle()
    val normalizePreampDb by app.normalizePreampDb.collectAsStateWithLifecycle()
    val loudnessMode by app.loudnessMode.collectAsStateWithLifecycle()
    val loudnessTargetLufs by app.loudnessTargetLufs.collectAsStateWithLifecycle()
    val loudnessCeilingDbtp by app.loudnessCeilingDbtp.collectAsStateWithLifecycle()
    val crossfadeSeconds by app.crossfadeSeconds.collectAsStateWithLifecycle()
    val automixEnabled by app.automixEnabled.collectAsStateWithLifecycle()
    val automixMaxTempoPercent by app.automixMaxTempoPercent.collectAsStateWithLifecycle()
    val moodContinuationMode by app.moodContinuationMode.collectAsStateWithLifecycle()
    val radioBufferSeconds by app.radioBufferSeconds.collectAsStateWithLifecycle()
    val radioHistory by app.radioHistory.history.collectAsStateWithLifecycle()
    val radioWishlist by app.radioHistory.wishlist.collectAsStateWithLifecycle()
    val crossfadeSupported = !app.platform.isDesktop
    val measuredLoudnessSupported = app.platform.supportsLoudnessAnalysis
    var editingResume by rememberSaveable { mutableStateOf(false) }
    var editingSyncKey by rememberSaveable { mutableStateOf(false) }
    var repairSync by rememberSaveable { mutableStateOf(false) }
    var confirmArchive by remember { mutableStateOf(false) }
    var sleepDialog by remember { mutableStateOf(false) }
    var equalizerDialog by remember { mutableStateOf(false) }
    var equalizerTarget by rememberSaveable { mutableStateOf(EqualizerTarget.DEVICE) }
    var equalizerCustomDialog by rememberSaveable { mutableStateOf(false) }
    var preampDialog by remember { mutableStateOf(false) }
    var loudnessModeDialog by remember { mutableStateOf(false) }
    var loudnessTargetDialog by remember { mutableStateOf(false) }
    var loudnessCeilingDialog by remember { mutableStateOf(false) }
    var crossfadeDialog by remember { mutableStateOf(false) }
    var moodContinuationDialog by remember { mutableStateOf(false) }
    var radioBufferDialog by remember { mutableStateOf(false) }
    var confirmClearRadioHistory by remember { mutableStateOf(false) }
    var radioHistoryCleared by remember { mutableStateOf(false) }
    var changelogOpen by remember { mutableStateOf(false) }
    var duplicateDialog by remember { mutableStateOf(false) }
    var recoveryCode by remember { mutableStateOf("") }
    var syncKeyInput by remember { mutableStateOf("") }
    var syncKeyError by rememberSaveable { mutableStateOf("") }
    val expandedAreas = remember { mutableStateMapOf<String, Boolean>() }
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(Unit) { app.radioHistory.refresh() }
    Column(Modifier.fillMaxWidth()) {
        SettingsHeader(R.string.settings, onClose, onBack)
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false).then(
                if (embeddedInDock) Modifier else Modifier.navigationBarsPadding()
            ),
            state =
                rememberLazyListState(
                    cacheWindow =
                        remember { LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f) }
                ),
            contentPadding =
                PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    bottom = if (embeddedInDock) LocalDockInset.current + 16.dp else 16.dp,
                ),
        ) {
            item(key = "manual") {
                ListItem(
                    headlineContent = { Text(tr(R.string.manual)) },
                    supportingContent = { Text(tr(R.string.manual_settings_help)) },
                    leadingContent = { Icon(Icons.AutoMirrored.Rounded.MenuBook, null) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                    modifier = Modifier.clickable(onClick = onManual),
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }

            settingsArea(
                id = "music",
                title = tr(R.string.settings_area_music),
                expandedAreas = expandedAreas,
            ) {
                item(key = "acquisition") {
                    ListItem(
                        headlineContent = { Text(tr(R.string.music_acquisition)) },
                        supportingContent = { Text(tr(R.string.acquisition_help)) },
                        leadingContent = { Icon(Icons.Rounded.Search, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier = Modifier.clickable(onClick = onAcquisition),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }

            settingsArea(
                id = "playback",
                title = tr(R.string.settings_area_playback),
                expandedAreas = expandedAreas,
            ) {
                item(key = "sleep") {
                    ActionRow(Icons.Rounded.Bedtime, tr(R.string.sleep_timer)) {
                        sleepDialog = true
                    }
                }
                item(key = "mood_continuation") {
                    val modeLabel = moodContinuationModeLabel(moodContinuationMode)
                    ListItem(
                        headlineContent = { Text(tr(R.string.mood_continuation)) },
                        supportingContent = {
                            Column {
                                Text(modeLabel)
                                Text(
                                    tr(R.string.mood_continuation_help),
                                    Modifier.padding(top = 2.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        leadingContent = { Icon(Icons.Rounded.QueueMusic, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier =
                            Modifier.clickable { moodContinuationDialog = true }
                                .semantics { stateDescription = modeLabel },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
                item(key = "audio_quality") {
                    Text(
                        tr(R.string.audio_quality),
                        Modifier.padding(top = 8.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    ListItem(
                        headlineContent = { Text(tr(R.string.equalizer)) },
                        supportingContent = {
                            Text(equalizerSummary(currentEqualizer, currentCarEqualizer))
                        },
                        leadingContent = { Icon(Icons.Rounded.Equalizer, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier =
                            Modifier.clickable {
                                equalizerTarget =
                                    if (carSession) EqualizerTarget.CAR else EqualizerTarget.DEVICE
                                equalizerDialog = true
                            },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    ListItem(
                        headlineContent = { Text(tr(R.string.volume_normalization)) },
                        supportingContent = {
                            Text(
                                loudnessModeLabel(loudnessMode, measuredLoudnessSupported)
                            )
                        },
                        leadingContent = { Icon(Icons.Rounded.VolumeDown, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier = Modifier.clickable { loudnessModeDialog = true },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    if (loudnessMode != LoudnessMode.OFF) {
                        Text(
                            tr(R.string.loudness_auto_help),
                            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (measuredLoudnessSupported && loudnessMode == LoudnessMode.MEASURED) {
                        ListItem(
                            headlineContent = { Text(tr(R.string.volume_target_lufs)) },
                            supportingContent = {
                                Text(
                                    tr(
                                        R.string.volume_target_lufs_value,
                                        formatLufs(loudnessTargetLufs),
                                    )
                                )
                            },
                            leadingContent = { Icon(Icons.Rounded.GraphicEq, null) },
                            trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                            modifier = Modifier.clickable { loudnessTargetDialog = true },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                        ListItem(
                            headlineContent = { Text(tr(R.string.volume_ceiling_dbtp)) },
                            supportingContent = {
                                Text(
                                    tr(
                                        R.string.volume_ceiling_dbtp_value,
                                        formatCeiling(loudnessCeilingDbtp),
                                    )
                                )
                            },
                            leadingContent = { Icon(Icons.Rounded.Speed, null) },
                            trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                            modifier = Modifier.clickable { loudnessCeilingDialog = true },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }
                    ListItem(
                        headlineContent = { Text(tr(R.string.volume_preamp)) },
                        supportingContent = {
                            Text(
                                tr(R.string.volume_preamp_value, formatPreamp(normalizePreampDb))
                            )
                        },
                        leadingContent = { Icon(Icons.Rounded.VolumeUp, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier = Modifier.clickable { preampDialog = true },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    ListItem(
                        headlineContent = { Text(tr(R.string.crossfade)) },
                        supportingContent = {
                            Text(
                                if (!crossfadeSupported) tr(R.string.crossfade_android_only)
                                else if (crossfadeSeconds <= 0) tr(R.string.crossfade_off)
                                else crossfadeLabel(crossfadeSeconds)
                            )
                        },
                        leadingContent = { Icon(Icons.Rounded.SwapVert, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier =
                            Modifier.clickable(enabled = crossfadeSupported) {
                                crossfadeDialog = true
                            },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    if (!app.platform.isDesktop) {
                        ListItem(
                            headlineContent = { Text(tr(R.string.radio_buffer)) },
                            supportingContent = {
                                Text(tr(R.string.radio_buffer_help, radioBufferSeconds))
                            },
                            leadingContent = { Icon(Icons.Rounded.CloudQueue, null) },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(tr(R.string.radio_buffer_seconds, radioBufferSeconds))
                                    Icon(Icons.Rounded.ChevronRight, null)
                                }
                            },
                            modifier = Modifier.clickable { radioBufferDialog = true },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }
                }
                item(key = "radio_history") {
                    val historyCount = radioHistory.size
                    val savedCount = radioWishlist.size
                    val canClear = historyCount > 0 || savedCount > 0
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(Icons.Rounded.History, null, Modifier.size(24.dp))
                            Column(Modifier.weight(1f).padding(start = 18.dp)) {
                                Text(
                                    tr(R.string.radio_history_title),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    tr(R.string.radio_history_summary, historyCount, savedCount),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    tr(R.string.radio_history_settings_help),
                                    Modifier.padding(top = 2.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (radioHistoryCleared && !canClear) {
                                    Text(
                                        tr(R.string.radio_history_cleared),
                                        Modifier.padding(top = 4.dp),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = { confirmClearRadioHistory = true },
                            enabled = canClear,
                            modifier =
                                Modifier.padding(start = 24.dp).heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(R.string.radio_history_clear))
                        }
                    }
                }
                item(key = "positions") {
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(
                                value = resumeLongAudio,
                                role = Role.Switch,
                                onValueChange = app::changeResumeLongAudio,
                            )
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(tr(R.string.resume_long_audio))
                            Text(
                                tr(R.string.resume_long_audio_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(checked = resumeLongAudio, onCheckedChange = null)
                    }
                    ListItem(
                        headlineContent = { Text(tr(R.string.resume_threshold)) },
                        supportingContent = {
                            Column {
                                Text(tr(R.string.resume_threshold_minutes, resumeMinutes))
                                Text(
                                    tr(R.string.resume_threshold_help),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        leadingContent = { Icon(Icons.Rounded.History, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier = Modifier.clickable { editingResume = true },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    HorizontalDivider(
                        Modifier.padding(vertical = 16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
            }

            settingsArea(
                id = "library",
                title = tr(R.string.settings_area_library),
                expandedAreas = expandedAreas,
            ) {
                item(key = "health") {
                    val unavailable =
                        library.tracks.count { !it.available && !it.local && !it.imported }
                    val duplicates = library.duplicates.groupCount()
                    val noCover = library.tracks.count { it.art.isBlank() }
                    Text(
                        tr(R.string.library_health),
                        Modifier.padding(top = 8.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        if (unavailable + duplicates + noCover == 0) {
                            tr(R.string.library_health_ok)
                        } else {
                            tr(R.string.library_health_summary, unavailable, duplicates, noCover)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ActionRow(
                        Icons.Rounded.Tune,
                        tr(R.string.metadata_center),
                        supportingText = tr(R.string.metadata_center_help),
                    ) {
                        onMetadata()
                    }
                    ActionRow(Icons.Rounded.Build, tr(R.string.repair_library)) {
                        app.action {
                            val repaired = app.repairUnavailableLibrary()
                            app.notices.emit(
                                if (repaired == 0) tr(R.string.library_repair_none)
                                else tr(R.string.library_repaired, repaired)
                            )
                        }
                    }
                    ActionRow(Icons.Rounded.ContentCopy, tr(R.string.review_duplicates)) {
                        duplicateDialog = true
                    }
                    ActionRow(Icons.Rounded.ContentCopy, tr(R.string.export_library)) {
                        app.action {
                            val file = app.library.exportFile()
                            app.platform.shareFile(file, "application/json")
                            app.notices.emit(tr(R.string.export_library_done))
                        }
                    }
                    if (app.platform.supportsAppLock) {
                        ListItem(
                            headlineContent = { Text(tr(R.string.app_lock)) },
                            supportingContent = { Text(tr(R.string.app_lock_help)) },
                            trailingContent = {
                                GlassSwitch(
                                    checked = appLock,
                                    onCheckedChange = {
                                        appLock = it
                                        app.prefs.edit().putBoolean("app_lock", it).apply()
                                    },
                                )
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }
                    ListItem(
                        headlineContent = { Text(tr(R.string.auto_download_favorites)) },
                        supportingContent = {
                            Text(tr(R.string.auto_download_favorites_help))
                        },
                        trailingContent = {
                            GlassSwitch(
                                checked = autoDownloadFavorites,
                                onCheckedChange = {
                                    autoDownloadFavorites = it
                                    app.prefs.edit()
                                        .putBoolean("auto_download_favorites", it)
                                        .apply()
                                },
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    ListItem(
                        headlineContent = { Text(tr(R.string.dedup_destination_only)) },
                        supportingContent = { Text(tr(R.string.dedup_destination_only_help)) },
                        trailingContent = {
                            GlassSwitch(
                                checked = dedupDestinationOnly,
                                onCheckedChange = {
                                    dedupDestinationOnly = it
                                    app.prefs.edit()
                                        .putBoolean("dedup_destination_only", it)
                                        .apply()
                                },
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
                item(key = "duplicates") {
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(
                                value = hideDuplicates,
                                role = Role.Switch,
                                onValueChange = app::changeHideDuplicates,
                            )
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(tr(R.string.hide_duplicates))
                            Text(
                                tr(R.string.hide_duplicates_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(checked = hideDuplicates, onCheckedChange = null)
                    }
                }
            }

            settingsArea(
                id = "appearance",
                title = tr(R.string.settings_area_appearance),
                expandedAreas = expandedAreas,
            ) {
                item(key = "appearance") {
                    Text(
                        tr(R.string.appearance),
                        Modifier.padding(top = 8.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val selectedTheme = resolvedTheme(theme, isSystemInDarkTheme())
                    Row(Modifier.fillMaxWidth().liquidGlass(22.dp).padding(4.dp)) {
                        listOf(
                            "light" to tr(R.string.light_theme),
                            "dark" to tr(R.string.dark_theme),
                            "amoled" to tr(R.string.amoled_theme),
                            "contrast" to tr(R.string.contrast_theme),
                        )
                            .forEach { (key, label) ->
                                Box(
                                    Modifier.weight(1f)
                                        .height(48.dp)
                                        .clip(RoundedCornerShape(24.dp))
                                        .then(
                                            if (selectedTheme == key)
                                                Modifier.liquidGlass(24.dp, tint = spectrumAccent(0))
                                            else Modifier
                                        )
                                        .clickable { app.changeTheme(key) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color =
                                            if (selectedTheme == key) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                    }
                    ActionRow(Icons.Rounded.Language, tr(R.string.language)) {
                        app.platform.languageSettings(app)
                    }
                    Text(
                        tr(R.string.language_help),
                        Modifier.padding(horizontal = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    HorizontalDivider(
                        Modifier.padding(vertical = 16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
            }

            settingsArea(
                id = "sharing",
                title = tr(R.string.settings_area_sharing),
                expandedAreas = expandedAreas,
            ) {
                item(key = "sharing") {
                    ListItem(
                        headlineContent = { Text(tr(R.string.share_settings)) },
                        supportingContent = { Text(tr(R.string.share_settings_help)) },
                        leadingContent = { Icon(Icons.Rounded.IosShare, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier = Modifier.clickable(onClick = onSharing),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }

            settingsArea(
                id = "android_auto",
                title = tr(R.string.settings_area_android_auto),
                expandedAreas = expandedAreas,
            ) {
                item(key = "android_auto") {
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(
                                value = androidAutoAutoplay,
                                role = Role.Switch,
                                onValueChange = app::changeAndroidAutoAutoplay,
                            )
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(tr(R.string.android_auto_autoplay))
                            Text(
                                tr(R.string.android_auto_autoplay_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(checked = androidAutoAutoplay, onCheckedChange = null)
                    }
                    HorizontalDivider(
                        Modifier.padding(vertical = 16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
            }

            if (!app.platform.isDesktop) {
                settingsArea(
                    id = "automations",
                    title = tr(R.string.settings_area_automations),
                    expandedAreas = expandedAreas,
                ) {
                    item(key = "automations") {
                        AutomationSettingsPanel(app)
                    }
                }
            }

            settingsArea(
                id = "storage",
                title = tr(R.string.settings_area_storage),
                expandedAreas = expandedAreas,
            ) {
                item(key = "local") {
                    val localCount =
                        if (hideDuplicates) library.localRecordingCount else library.localTracks.size
                    ListItem(
                        headlineContent = { Text(tr(R.string.on_device)) },
                        supportingContent = {
                            Text("${trackCount(localCount)} · ${bytes(library.localSize)}")
                        },
                        leadingContent = { Icon(Icons.Rounded.DownloadForOffline, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier = Modifier.clickable(onClick = onLocal),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                    Text(
                        tr(R.string.local_storage_help),
                        Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item(key = "listening-cache") {
                    val listening by app.listeningCache.state.collectAsStateWithLifecycle()
                    Row(
                        Modifier.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(tr(R.string.discard_listened))
                            Text(
                                tr(R.string.discard_listened_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(
                            checked = listening.enabled,
                            onCheckedChange = { app.listeningCache.setEnabled(it) },
                            enabled = !listening.changing,
                        )
                    }
                    Text(
                        tr(R.string.discard_listened_limits),
                        Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (listening.changing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (listening.deferred) {
                        Text(
                            tr(R.string.temporary_cleanup_deferred),
                            Modifier.padding(horizontal = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { app.listeningCache.retry() }) {
                            Text(tr(R.string.retry_temporary_cleanup))
                        }
                    }
                    ListItem(
                        headlineContent = { Text(tr(R.string.clear_music_cache)) },
                        supportingContent = { Text(tr(R.string.cache_settings_help)) },
                        leadingContent = { Icon(Icons.Rounded.DeleteSweep, null) },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
                        modifier = Modifier.clickable(onClick = onCache),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }

            settingsArea(
                id = "downloads",
                title = tr(R.string.settings_area_downloads),
                expandedAreas = expandedAreas,
            ) {
                item(key = "downloads") {
                    val syncState by app.cloudSync.state.collectAsStateWithLifecycle()
                    var wifi by
                        remember(syncState.lastSync) {
                            mutableStateOf(app.prefs.getBoolean("wifi_only", false))
                        }
                    val download by app.downloading.collectAsStateWithLifecycle()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(tr(R.string.wifi_only))
                            Text(
                                tr(R.string.wifi_only_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(
                            wifi,
                            {
                                wifi = it
                                app.changeSetting("wifi_only", it)
                            },
                        )
                    }
                    if (download.queued > 0)
                        Text(
                            tr(
                                R.string.download_progress,
                                download.queued,
                                (download.progress * 100).toInt(),
                            ),
                            Modifier.padding(12.dp),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    ActionRow(Icons.Rounded.Download, tr(R.string.resume_downloads), onClick = onResume)
                    if (download.queued > 0)
                        ActionRow(Icons.Rounded.Close, tr(R.string.stop_downloads)) {
                            app.platform.stopDownloads(app)
                        }
                    ActionRow(Icons.Rounded.Add, tr(R.string.import_files), onClick = onImport)
                    ActionRow(Icons.Rounded.Widgets, tr(R.string.sources), onClick = onSources)
                    ActionRow(Icons.Rounded.Forum, tr(R.string.music_bot_setup_action)) {
                        app.action {
                            val activated = app.acquisition.activateBot()
                            app.notices.emit(
                                tr(
                                    if (activated) R.string.music_bot_activated
                                    else R.string.music_bot_already_used
                                )
                            )
                        }
                    }
                    val archiveSource =
                        library.sources.firstOrNull {
                            it.title.equals("MLib Archive", ignoreCase = true)
                        }
                    if (archiveSource == null) {
                        ActionRow(Icons.Rounded.CreateNewFolder, tr(R.string.create_archive_channel)) {
                            confirmArchive = true
                        }
                    } else {
                        ListItem(
                            headlineContent = { Text(tr(R.string.archive_channel_ready)) },
                            supportingContent = {
                                Text(tr(R.string.archive_channel_ready_help, archiveSource.title))
                            },
                            leadingContent = { Icon(Icons.Rounded.Folder, null) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                    }

                    ActionRow(Icons.Rounded.Build, tr(R.string.repair_library)) {
                        app.action {
                            val repaired = app.repairUnavailableLibrary()
                            app.notices.emit(
                                if (repaired == 0) tr(R.string.library_repair_none)
                                else tr(R.string.library_repaired, repaired)
                            )
                        }
                    }
                    HorizontalDivider(
                        Modifier.padding(vertical = 16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    )
                }
            }

            settingsArea(
                id = "account",
                title = tr(R.string.settings_area_account),
                expandedAreas = expandedAreas,
            ) {
                item(key = "account") {
                    val syncState by app.cloudSync.state.collectAsStateWithLifecycle()
                    ActionRow(
                        Icons.Rounded.Forum,
                        if (connected) tr(R.string.logout_telegram) else tr(R.string.connect_telegram),
                        onClick = if (connected) onLogout else onConnect,
                    )
                    if (connected) {
                        ListItem(
                            headlineContent = { Text(tr(R.string.sync_title)) },
                            supportingContent = {
                                val status =
                                    tr(
                                        when (syncState.phase) {
                                            "ready" -> R.string.sync_ready
                                            "syncing" -> R.string.sync_working
                                            "error" -> R.string.sync_paused
                                            else -> R.string.sync_offline
                                        }
                                    )
                                Text(
                                    when {
                                        syncState.phase == "key_required" -> tr(R.string.sync_suspended_key_required)
                                        syncState.phase == "error" && syncState.error.isNotBlank() -> "$status\n${syncState.error}"
                                        else -> status
                                    }
                                )
                            },
                            leadingContent = {
                                Icon(
                                    if (syncState.phase == "ready") Icons.Rounded.CloudDone
                                    else Icons.Rounded.CloudSync,
                                    null,
                                )
                            },
                            trailingContent =
                                if (syncState.phase == "error") {
                                    {
                                        IconButton(onClick = { app.cloudSync.retry() }) {
                                            Icon(Icons.Rounded.Refresh, tr(R.string.retry_chat_loading))
                                        }
                                    }
                                } else null,
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        )
                        if (syncState.phase == "error") {
                            ActionRow(
                                Icons.Rounded.Build,
                                tr(R.string.sync_repair),
                                onClick = { repairSync = true },
                            )
                        }
                        ActionRow(
                            Icons.Rounded.Key,
                            tr(R.string.sync_key_settings),
                            onClick = {
                                recoveryCode = app.cloudSync.recoveryCode().orEmpty()
                                syncKeyInput = ""
                                syncKeyError = ""
                                editingSyncKey = true
                            },
                        )
                    }
                }
            }

            settingsArea(
                id = "about",
                title = tr(R.string.settings_area_about),
                expandedAreas = expandedAreas,
            ) {
                item(key = "updates") {
                    UpdateSettings(app)
                }
                item(key = "about") {
                    TextButton(
                        onClick = { changelogOpen = true },
                        contentPadding = PaddingValues(vertical = 4.dp),
                        modifier = Modifier.padding(top = 12.dp),
                    ) {
                        Text(
                            "MLib ${BuildConfig.VERSION_NAME} · ${tr(R.string.changelog)}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Text(
                        tr(R.string.app_description),
                        Modifier.padding(vertical = 12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
    if (duplicateDialog) {
        val groups by
            produceState<List<DuplicateGroupInfo>?>(initialValue = null, library, duplicateDialog) {
                value =
                    if (duplicateDialog)
                        withContext(Dispatchers.Default) {
                            DuplicateMergeSelection.groups(library.duplicates)
                        }
                    else emptyList()
            }
        var selected by remember { mutableStateOf(emptySet<String>()) }
        var keepers by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
        var expanded by remember { mutableStateOf<Set<String>>(emptySet()) }
        var confirming by remember { mutableStateOf(false) }
        var merging by remember { mutableStateOf(false) }
        var initialized by remember { mutableStateOf(false) }
        LaunchedEffect(groups) {
            val loaded = groups ?: return@LaunchedEffect
            if (!initialized) {
                selected = loaded.filter { it.strong }.map { it.key }.toSet()
                initialized = true
            }
        }
        val loadedGroups = groups
        val plans = DuplicateMergeSelection.plan(loadedGroups.orEmpty(), selected, keepers)
        fun previewKeeper(group: DuplicateGroupInfo): Track {
            plans.firstOrNull { it.key == group.key }?.keeperId?.let { id ->
                group.tracks.firstOrNull { it.id == id }?.let { return it }
            }
            keepers[group.key]?.let { id ->
                group.tracks.firstOrNull { it.id == id }?.let { return it }
            }
            return DuplicateMergeSelection.keeper(group.tracks)
        }
        AlertDialog(
            onDismissRequest = { if (!merging) duplicateDialog = false },
            title = { Text(tr(R.string.review_duplicates)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (loadedGroups == null) {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) { CircularProgressIndicator() }
                    } else if (loadedGroups.isEmpty()) {
                        Text(tr(R.string.no_duplicates))
                    } else {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tr(
                                    R.string.merge_duplicates_summary,
                                    loadedGroups.count { it.strong },
                                    loadedGroups.count { !it.strong },
                                ),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = { selected = loadedGroups.map { it.key }.toSet() },
                                enabled = !merging,
                            ) { Text(tr(R.string.merge_duplicates_select_all)) }
                            TextButton(
                                onClick = { selected = emptySet() },
                                enabled = !merging,
                            ) { Text(tr(R.string.merge_duplicates_clear)) }
                        }
                        Column(
                            Modifier.heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            loadedGroups.forEach { group ->
                                val checked = group.key in selected
                                val covered = checked && plans.none { it.key == group.key }
                                val keeper = previewKeeper(group)
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth().toggleable(
                                            value = checked,
                                            enabled = !merging,
                                            role = Role.Checkbox,
                                            onValueChange = { on ->
                                                selected =
                                                    if (on) selected + group.key
                                                    else selected - group.key
                                            },
                                        ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                                            Text(
                                                "${keeper.title} — ${keeper.artist}",
                                                style = MaterialTheme.typography.titleSmall,
                                            )
                                            Text(
                                                tr(
                                                    R.string.duplicate_group_count,
                                                    group.tracks.size,
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            if (covered)
                                                Text(
                                                    tr(R.string.duplicates_covered_by_strong),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                        }
                                    }
                                    if (!group.strong) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(50),
                                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                            ) {
                                                Text(
                                                    tr(R.string.duplicates_possible),
                                                    Modifier.padding(
                                                        horizontal = 8.dp,
                                                        vertical = 2.dp,
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme
                                                        .onTertiaryContainer,
                                                )
                                            }
                                            Text(
                                                tr(R.string.duplicates_possible_help),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    if (!covered)
                                        TextButton(
                                            onClick = {
                                                expanded =
                                                    if (group.key in expanded)
                                                        expanded - group.key
                                                    else expanded + group.key
                                            },
                                            enabled = !merging,
                                        ) { Text(tr(R.string.merge_duplicates_details)) }
                                    if (!covered && group.key in expanded) {
                                        Column(
                                            Modifier.padding(start = 8.dp).selectableGroup(),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            group.tracks.forEach { track ->
                                                val isKeeper = track.id == keeper.id
                                                Row(
                                                    Modifier.fillMaxWidth().toggleable(
                                                        value = isKeeper,
                                                        enabled = !merging,
                                                        role = Role.RadioButton,
                                                        onValueChange = { on ->
                                                            if (on)
                                                                keepers =
                                                                    keepers +
                                                                        (group.key to track.id)
                                                        },
                                                    ),
                                                    verticalAlignment =
                                                        Alignment.CenterVertically,
                                                ) {
                                                    RadioButton(
                                                        selected = isKeeper,
                                                        onClick = null,
                                                    )
                                                    Column(
                                                        Modifier.weight(1f)
                                                            .padding(start = 4.dp)
                                                    ) {
                                                        Row(
                                                            verticalAlignment =
                                                                Alignment.CenterVertically,
                                                            horizontalArrangement =
                                                                Arrangement.spacedBy(6.dp),
                                                        ) {
                                                            Text(
                                                                "${track.title} — ${track.artist}",
                                                                style = MaterialTheme.typography
                                                                    .bodyMedium,
                                                                modifier = Modifier.weight(1f),
                                                            )
                                                            if (isKeeper)
                                                                Text(
                                                                    tr(R.string.merge_duplicates_keeper),
                                                                    style = MaterialTheme.typography
                                                                        .labelSmall,
                                                                    color = MaterialTheme
                                                                        .colorScheme.primary,
                                                                )
                                                        }
                                                        val playlistCount =
                                                            library.playlists.count {
                                                                track.id in it.tracks
                                                            }
                                                        val albumCount =
                                                            library.albums.count {
                                                                track.id in it.tracks
                                                            }
                                                        val details =
                                                            buildList {
                                                                add(
                                                                    tr(
                                                                        R.string.metadata_source_label,
                                                                        track.sourceTitle,
                                                                    )
                                                                )
                                                                add(bytes(track.size))
                                                                add(
                                                                    seconds(
                                                                        track.duration.toLong()
                                                                    )
                                                                )
                                                                if (track.local)
                                                                    add(tr(R.string.on_device))
                                                                if (!track.available)
                                                                    add(
                                                                        tr(
                                                                            R.string
                                                                                .audio_unavailable
                                                                        )
                                                                    )
                                                                if (track.liked)
                                                                    add(
                                                                        tr(
                                                                            R.string.favorites
                                                                        )
                                                                    )
                                                                add(
                                                                    "${tr(R.string.playlists)} $playlistCount"
                                                                )
                                                                add(
                                                                    "${tr(R.string.albums)} $albumCount"
                                                                )
                                                            }.joinToString(" · ")
                                                        Text(
                                                            details,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme
                                                                .colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (loadedGroups?.isNotEmpty() == true)
                    TextButton(
                        onClick = { confirming = true },
                        enabled = plans.isNotEmpty() && !merging,
                    ) {
                        Text(
                            if (merging) tr(R.string.merge_duplicates_running)
                            else
                                "${tr(R.string.merge_selected_duplicates)} " +
                                    "(${plans.size})"
                        )
                    }
            },
            dismissButton = {
                TextButton(
                    onClick = { duplicateDialog = false },
                    enabled = !merging,
                ) { Text(tr(R.string.close)) }
            },
        )
        if (confirming) {
            AlertDialog(
                onDismissRequest = { if (!merging) confirming = false },
                title = {
                    Text(tr(R.string.merge_duplicates_confirm_title, plans.size))
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            tr(
                                R.string.merge_duplicates_confirm_help,
                                DuplicateMergeSelection.removedCopies(plans),
                            )
                        )
                        if (plans.any { !it.strong })
                            Text(
                                tr(R.string.duplicates_possible_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        TextButton(
                            onClick = {
                                app.action {
                                    val file = app.library.exportFile()
                                    app.platform.shareFile(file, "application/json")
                                    app.notices.emit(tr(R.string.export_library_done))
                                }
                            },
                            enabled = !merging,
                        ) { Text(tr(R.string.merge_duplicates_export_snapshot)) }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            merging = true
                            confirming = false
                            app.action {
                                try {
                                    val merged =
                                        app.library.mergeTrackGroups(
                                            plans.map { it.keeperId to it.duplicateIds }
                                        )
                                    app.notices.emit(
                                        tr(
                                            R.string.duplicates_bulk_merged,
                                            merged,
                                            plans.size,
                                        )
                                    )
                                } finally {
                                    merging = false
                                    duplicateDialog = false
                                }
                            }
                        },
                        enabled = !merging,
                    ) {
                        Text(
                            if (merging) tr(R.string.merge_duplicates_running)
                            else tr(R.string.merge_selected_duplicates)
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { confirming = false },
                        enabled = !merging,
                    ) { Text(tr(R.string.cancel)) }
                },
            )
        }
    }
    if (changelogOpen) {
        AlertDialog(
            onDismissRequest = { changelogOpen = false },
            title = { Text(tr(R.string.changelog_title)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    val language = app.platform.locale.language
                    Changelog.forLanguage(language).forEach { (version, text) ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                "v$version",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(text, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    app.platform.openUrl("https://github.com/ginjeira/MLib/releases")
                }) { Text(tr(R.string.changelog_all_versions)) }
            },
            dismissButton = {
                TextButton(onClick = { changelogOpen = false }) { Text(tr(R.string.close)) }
            },
        )
    }
    if (sleepDialog) {
        AlertDialog(
            onDismissRequest = { sleepDialog = false },
            title = { Text(tr(R.string.sleep_timer)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(15, 30, 60, 90).forEach { minutes ->
                        TextButton(onClick = {
                            sleepDialog = false
                            app.playback?.setSleepTimer(minutes)
                            app.action {
                                app.notices.emit(tr(R.string.sleep_timer_set, minutes))
                            }
                        }) { Text(tr(R.string.sleep_timer_minutes, minutes)) }
                    }
                    TextButton(onClick = {
                        sleepDialog = false
                        app.playback?.cancelSleepTimer()
                    }) { Text(tr(R.string.sleep_timer_cancel)) }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { sleepDialog = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
    if (equalizerDialog) {
        GlassDialog(
            onDismissRequest = { equalizerDialog = false },
            title = { Text(tr(R.string.equalizer)) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    val targetKey =
                        if (equalizerTarget == EqualizerTarget.CAR) currentCarEqualizer
                        else currentEqualizer
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = equalizerTarget == EqualizerTarget.DEVICE,
                            onClick = { equalizerTarget = EqualizerTarget.DEVICE },
                            label = { Text(tr(R.string.equalizer_target_device)) },
                        )
                        FilterChip(
                            selected = equalizerTarget == EqualizerTarget.CAR,
                            onClick = { equalizerTarget = EqualizerTarget.CAR },
                            label = { Text(tr(R.string.equalizer_android_auto)) },
                        )
                    }
                    Text(
                        tr(R.string.equalizer_targets_help),
                        Modifier.padding(top = 8.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        tr(R.string.equalizer_help),
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    EqualizerPreset.entries.forEach { preset ->
                        val selected = preset.key == targetKey
                        TextButton(
                            onClick = {
                                if (preset == EqualizerPreset.CUSTOM) {
                                    equalizerDialog = false
                                    app.changeEqualizerPreset(preset.key, equalizerTarget)
                                    equalizerCustomDialog = true
                                } else {
                                    app.changeEqualizerPreset(preset.key, equalizerTarget)
                                    equalizerDialog = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(equalizerLabel(preset.key), Modifier.weight(1f))
                            if (selected) Icon(Icons.Rounded.Check, contentDescription = null)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    app.changeEqualizerPreset(EqualizerPreset.OFF.key, equalizerTarget)
                    equalizerDialog = false
                }) { Text(tr(R.string.equalizer_reset)) }
            },
            dismissButton = {
                TextButton(onClick = { equalizerDialog = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
    if (equalizerCustomDialog) {
        val targetCustom =
            if (equalizerTarget == EqualizerTarget.CAR) currentCarCustom else currentCustom
        val gains =
            remember {
                mutableStateListOf<Float>().apply {
                    addAll(targetCustom.normalized().gainsDb)
                }
            }
        var preamp by remember { mutableStateOf(targetCustom.normalized().preampDb) }
        val targetLabel =
            if (equalizerTarget == EqualizerTarget.CAR) tr(R.string.equalizer_android_auto)
            else tr(R.string.equalizer_target_device)
        GlassDialog(
            onDismissRequest = { equalizerCustomDialog = false },
            title = { Text("${tr(R.string.equalizer_custom)} · $targetLabel") },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        tr(R.string.equalizer_custom_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    EQ_FREQUENCIES.forEachIndexed { index, hz ->
                        val label = bandLabel(hz)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.width(64.dp))
                            Slider(
                                value = gains[index],
                                onValueChange = { gains[index] = it },
                                onValueChangeFinished = {
                                    app.changeCustomEqualizer(gains.toList(), preamp, equalizerTarget)
                                },
                                valueRange = -12f..12f,
                                steps = 47,
                                modifier =
                                    Modifier.weight(1f)
                                        .padding(horizontal = 8.dp)
                                        .semantics {
                                            contentDescription =
                                                tr(
                                                    R.string.equalizer_band_content_description,
                                                    label,
                                                    formatPreamp(gains[index]),
                                                )
                                        },
                            )
                            Text(tr(R.string.volume_preamp_value, formatPreamp(gains[index])))
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr(R.string.volume_preamp_label), Modifier.width(64.dp))
                        Slider(
                            value = preamp,
                            onValueChange = { preamp = it },
                            onValueChangeFinished = {
                                app.changeCustomEqualizer(gains.toList(), preamp, equalizerTarget)
                            },
                            valueRange = -12f..0f,
                            steps = 23,
                            modifier =
                                Modifier.weight(1f)
                                    .padding(horizontal = 8.dp)
                                    .semantics {
                                        contentDescription = tr(R.string.volume_preamp_label)
                                        stateDescription =
                                            tr(
                                                R.string.volume_preamp_value,
                                                formatPreamp(preamp),
                                            )
                                    },
                        )
                        Text(tr(R.string.volume_preamp_value, formatPreamp(preamp)))
                    }
                    Text(
                        tr(R.string.equalizer_preamp_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            for (i in gains.indices) gains[i] = 0f
                            preamp = 0f
                            app.changeCustomEqualizer(gains.toList(), preamp, equalizerTarget)
                        }
                    ) {
                        Text(tr(R.string.equalizer_reset))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        app.changeCustomEqualizer(gains.toList(), preamp, equalizerTarget)
                        equalizerCustomDialog = false
                    }
                ) {
                    Text(tr(R.string.equalizer_apply))
                }
            },
            dismissButton = {
                TextButton(onClick = { equalizerCustomDialog = false }) {
                    Text(tr(R.string.close))
                }
            },
        )
    }
    if (preampDialog) {
        var value by rememberSaveable { mutableStateOf(formatPreamp(normalizePreampDb)) }
        val parsed =
            value.replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() && it in -12f..12f }
        val apply = {
            if (parsed != null) {
                app.changeNormalizePreampDb((parsed * 2f).roundToInt() / 2f)
                preampDialog = false
            }
        }
        GlassDialog(
            onDismissRequest = { preampDialog = false },
            title = { Text(tr(R.string.volume_preamp)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(tr(R.string.volume_preamp_help))
                    OutlinedTextField(
                        value = value,
                        onValueChange = { input ->
                            if (
                                input.length <= 6 &&
                                    input.all {
                                        it.isDigit() || it == '-' || it == '.' || it == ','
                                    }
                            )
                                value = input
                        },
                        label = { Text(tr(R.string.volume_preamp_label)) },
                        singleLine = true,
                        isError = parsed == null,
                        supportingText =
                            if (parsed == null) {
                                { Text(tr(R.string.volume_preamp_error)) }
                            } else null,
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Decimal,
                                imeAction = ImeAction.Done,
                            ),
                        keyboardActions = KeyboardActions(onDone = { apply() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = apply, enabled = parsed != null) { Text(tr(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { preampDialog = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
    if (loudnessModeDialog) {
        GlassDialog(
            onDismissRequest = { loudnessModeDialog = false },
            title = { Text(tr(R.string.volume_normalization)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        tr(R.string.volume_normalization_mode_help),
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val options =
                        buildList {
                            if (measuredLoudnessSupported)
                                add(
                                    LoudnessMode.MEASURED to
                                        R.string.volume_normalization_measured
                                )
                            add(LoudnessMode.OFF to R.string.volume_normalization_off)
                            if (!measuredLoudnessSupported)
                                add(
                                    LoudnessMode.REPLAYGAIN to
                                        R.string.volume_normalization_replaygain
                                )
                        }
                    options.forEach { (mode, label) ->
                        val selected = mode == loudnessMode
                        TextButton(
                            onClick = {
                                app.changeLoudnessMode(mode)
                                loudnessModeDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(tr(label), Modifier.weight(1f))
                            if (selected) Icon(Icons.Rounded.Check, contentDescription = null)
                        }
                    }
                    if (!measuredLoudnessSupported) {
                        Text(
                            tr(R.string.volume_normalization_android_only),
                            Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { loudnessModeDialog = false }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
    if (loudnessTargetDialog) {
        GlassDialog(
            onDismissRequest = { loudnessTargetDialog = false },
            title = { Text(tr(R.string.volume_target_lufs)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        tr(R.string.volume_target_lufs_help),
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    listOf(-14f, -16f, -18f, -23f).forEach { target ->
                        val selected = target == loudnessTargetLufs
                        TextButton(
                            onClick = {
                                app.changeLoudnessTargetLufs(target)
                                loudnessTargetDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                tr(R.string.volume_target_lufs_value, formatLufs(target)),
                                Modifier.weight(1f),
                            )
                            if (selected) Icon(Icons.Rounded.Check, contentDescription = null)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { loudnessTargetDialog = false }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
    if (loudnessCeilingDialog) {
        GlassDialog(
            onDismissRequest = { loudnessCeilingDialog = false },
            title = { Text(tr(R.string.volume_ceiling_dbtp)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        tr(R.string.volume_ceiling_dbtp_help),
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    listOf(-1f, -2f, -3f, -4f, -6f).forEach { ceiling ->
                        val selected = ceiling == loudnessCeilingDbtp
                        TextButton(
                            onClick = {
                                app.changeLoudnessCeilingDbtp(ceiling)
                                loudnessCeilingDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                tr(R.string.volume_ceiling_dbtp_value, formatCeiling(ceiling)),
                                Modifier.weight(1f),
                            )
                            if (selected) Icon(Icons.Rounded.Check, contentDescription = null)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { loudnessCeilingDialog = false }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
    if (crossfadeDialog && crossfadeSupported) {
        GlassDialog(
            onDismissRequest = { crossfadeDialog = false },
            title = { Text(tr(R.string.crossfade)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        tr(R.string.crossfade_help),
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        tr(R.string.crossfade_adaptive_help),
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ALLOWED_CROSSFADE_SECONDS.forEach { seconds ->
                        val selected = seconds == crossfadeSeconds
                        TextButton(
                            onClick = {
                                app.changeCrossfadeSeconds(seconds)
                                crossfadeDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(crossfadeLabel(seconds), Modifier.weight(1f))
                            if (selected) Icon(Icons.Rounded.Check, contentDescription = null)
                        }
                    }
                    HorizontalDivider(
                        Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    )
                    Text(
                        tr(R.string.automix_title),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        tr(R.string.automix_help),
                        Modifier.padding(top = 4.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(
                                value = automixEnabled,
                                role = Role.Switch,
                                onValueChange = { enabled ->
                                    if (enabled && app.crossfadeSeconds.value <= 0) {
                                        app.changeCrossfadeSeconds(8)
                                    }
                                    app.changeAutomixEnabled(enabled)
                                },
                            )
                            .heightIn(min = 48.dp)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(tr(R.string.automix_enable))
                            Text(
                                tr(R.string.automix_enable_help),
                                Modifier.padding(top = 2.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        GlassSwitch(checked = automixEnabled, onCheckedChange = null)
                    }
                    Text(
                        tr(R.string.automix_tempo_limit),
                        Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        tr(R.string.automix_tempo_limit_help),
                        Modifier.padding(top = 2.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(Modifier.selectableGroup()) {
                        ALLOWED_AUTOMIX_TEMPO_PERCENTS.forEach { percent ->
                            val selected = percent == automixMaxTempoPercent
                            Row(
                                Modifier.fillMaxWidth()
                                    .selectable(
                                        selected = selected,
                                        enabled = automixEnabled,
                                        role = Role.RadioButton,
                                        onClick = { app.changeAutomixMaxTempoPercent(percent) },
                                    )
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = null,
                                    enabled = automixEnabled,
                                )
                                Text(
                                    tr(R.string.automix_tempo_percent, percent),
                                    Modifier.weight(1f).padding(start = 8.dp),
                                    color =
                                        if (automixEnabled)
                                            MaterialTheme.colorScheme.onSurface
                                        else
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { crossfadeDialog = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
    if (moodContinuationDialog) {
        GlassDialog(
            onDismissRequest = { moodContinuationDialog = false },
            title = { Text(tr(R.string.mood_continuation)) },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        tr(R.string.mood_continuation_help),
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(Modifier.selectableGroup()) {
                        MoodContinuationMode.entries.forEach { mode ->
                            val selected = mode == moodContinuationMode
                            Row(
                                Modifier.fillMaxWidth()
                                    .selectable(
                                        selected = selected,
                                        role = Role.RadioButton,
                                        onClick = {
                                            app.changeMoodContinuationMode(mode)
                                            moodContinuationDialog = false
                                        },
                                    )
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = selected, onClick = null)
                                Text(
                                    moodContinuationModeLabel(mode),
                                    Modifier.weight(1f).padding(start = 8.dp),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { moodContinuationDialog = false }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
    if (radioBufferDialog) {
        GlassDialog(
            onDismissRequest = { radioBufferDialog = false },
            title = { Text(tr(R.string.radio_buffer)) },
            text = {
                Column(
                    Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .selectableGroup(),
                ) {
                    Text(
                        tr(R.string.radio_buffer_help, radioBufferSeconds),
                        Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    RADIO_BUFFER_SECONDS.forEach { seconds ->
                        val selected = seconds == radioBufferSeconds
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        app.changeRadioBufferSeconds(seconds)
                                        radioBufferDialog = false
                                    },
                                )
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tr(R.string.radio_buffer_seconds, seconds),
                                Modifier.weight(1f),
                            )
                            if (selected) Icon(Icons.Rounded.Check, contentDescription = null)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { radioBufferDialog = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
    if (confirmClearRadioHistory) {
        GlassDialog(
            onDismissRequest = { confirmClearRadioHistory = false },
            title = { Text(tr(R.string.radio_history_clear_confirm_title)) },
            text = { Text(tr(R.string.radio_history_clear_confirm_help)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearRadioHistory = false
                        app.action {
                            if (app.radioHistory.clearAllNow()) {
                                radioHistoryCleared = true
                                app.notices.emit(tr(R.string.radio_history_cleared))
                            }
                        }
                    }
                ) { Text(tr(R.string.radio_history_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearRadioHistory = false }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
    if (confirmArchive) {
        AlertDialog(
            onDismissRequest = { confirmArchive = false },
            title = { Text(tr(R.string.create_archive_channel)) },
            text = { Text(tr(R.string.create_archive_help)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmArchive = false
                    app.action {
                        val channel = app.createArchiveChannel()
                        app.notices.emit(tr(R.string.archive_channel_created, channel.displayTitle))
                    }
                }) { Text(tr(R.string.create)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmArchive = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
    if (repairSync) {
        AlertDialog(
            onDismissRequest = { repairSync = false },
            title = { Text(tr(R.string.sync_repair_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr(R.string.sync_repair_help))
                    TextButton(onClick = {
                        repairSync = false
                        app.action { app.cloudSync.repairStorage(clearKey = true) }
                    }) { Text(tr(R.string.sync_repair_forget_key)) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    repairSync = false
                    app.action { app.cloudSync.repairStorage() }
                }) { Text(tr(R.string.sync_repair_action)) }
            },
            dismissButton = {
                TextButton(onClick = { repairSync = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
    if (editingSyncKey) {
        AlertDialog(
            onDismissRequest = { editingSyncKey = false },
            title = { Text(tr(R.string.sync_key_settings)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(tr(R.string.sync_key_help))
                    if (recoveryCode.isNotBlank()) {
                        OutlinedTextField(
                            value = recoveryCode,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text(tr(R.string.sync_recovery_device)) },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(onClick = { clipboard.setText(AnnotatedString(recoveryCode)) }) {
                            Text(tr(R.string.copy_code))
                        }
                    } else {
                        Text(tr(R.string.sync_no_key_yet))
                        TextButton(
                            onClick = {
                                runCatching { app.cloudSync.createRecoveryCode() }
                                    .onSuccess { recoveryCode = it; syncKeyError = "" }
                                    .onFailure { syncKeyError = it.message.orEmpty() }
                            },
                        ) { Text(tr(R.string.sync_create_first_key)) }
                    }
                    OutlinedTextField(
                        value = syncKeyInput,
                        onValueChange = { syncKeyInput = it; syncKeyError = "" },
                        label = { Text(tr(R.string.sync_import_device)) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (syncKeyError.isNotBlank())
                        Text(syncKeyError, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = syncKeyInput.isNotBlank(),
                    onClick = {
                        runCatching { app.cloudSync.importRecoveryCode(syncKeyInput) }
                            .onSuccess {
                                recoveryCode = app.cloudSync.recoveryCode().orEmpty()
                                syncKeyInput = ""
                                syncKeyError = ""
                            }
                            .onFailure { syncKeyError = it.message.orEmpty() }
                    },
                ) { Text(tr(R.string.sync_import_key)) }
            },
            dismissButton = {
                TextButton(onClick = { editingSyncKey = false }) { Text(tr(R.string.close)) }
            },
        )
    }
    if (editingResume) {
        var value by rememberSaveable { mutableStateOf(resumeMinutes.toString()) }
        val minutes = value.toIntOrNull()?.takeIf { it > 0 }
        val apply = {
            if (minutes != null) {
                app.changeResumeMinutes(minutes)
                editingResume = false
            }
        }
        GlassDialog(
            onDismissRequest = { editingResume = false },
            title = { Text(tr(R.string.resume_threshold)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(tr(R.string.resume_threshold_help))
                    OutlinedTextField(
                        value = value,
                        onValueChange = { input ->
                            if (input.length <= 10 && input.all { it in '0'..'9' }) value = input
                        },
                        label = { Text(tr(R.string.resume_minutes_label)) },
                        singleLine = true,
                        isError = minutes == null,
                        supportingText =
                            if (minutes == null) {
                                { Text(tr(R.string.resume_minutes_error)) }
                            } else null,
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Done,
                            ),
                        keyboardActions = KeyboardActions(onDone = { apply() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = apply, enabled = minutes != null) { Text(tr(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { editingResume = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
    val choosingLanguage by app.languagePicker.collectAsStateWithLifecycle()
    if (choosingLanguage) {
        GlassDialog(
            onDismissRequest = { app.languagePicker.value = false },
            title = { Text(tr(R.string.language)) },
            text = {
                Column {
                    listOf(
                            "system" to R.string.system_default,
                            "en" to R.string.language_english,
                            "pt" to R.string.language_portuguese,
                        )
                        .forEach { (value, label) ->
                            TextButton(
                                onClick = {
                                    app.changeLanguage(value)
                                    app.languagePicker.value = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(tr(label))
                            }
                        }
                }
            },
            confirmButton = {
                TextButton(onClick = { app.languagePicker.value = false }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
}

private fun moodContinuationModeLabel(mode: MoodContinuationMode): String =
    when (mode) {
        MoodContinuationMode.OFF -> tr(R.string.mood_continuation_mode_off)
        MoodContinuationMode.PROMPT -> tr(R.string.mood_continuation_mode_prompt)
        MoodContinuationMode.ALWAYS -> tr(R.string.mood_continuation_mode_always)
    }

private fun crossfadeLabel(seconds: Int): String =
    if (seconds <= 0) tr(R.string.crossfade_off)
    else tr(R.string.crossfade_seconds, seconds)

private fun equalizerLabel(key: String): String =
    when (equalizerPreset(key)) {
        EqualizerPreset.OFF -> tr(R.string.equalizer_off)
        EqualizerPreset.FLAT -> tr(R.string.equalizer_flat)
        EqualizerPreset.ROCK -> tr(R.string.equalizer_rock)
        EqualizerPreset.POP -> tr(R.string.equalizer_pop)
        EqualizerPreset.JAZZ -> tr(R.string.equalizer_jazz)
        EqualizerPreset.BASS -> tr(R.string.equalizer_bass)
        EqualizerPreset.VOCAL -> tr(R.string.equalizer_vocal)
        EqualizerPreset.CUSTOM -> tr(R.string.equalizer_custom)
    }

private fun equalizerSummary(deviceKey: String, carKey: String): String {
    val device = equalizerLabel(deviceKey)
    val car = equalizerLabel(carKey)
    return if (device == car) device
    else "$device · ${tr(R.string.equalizer_android_auto)}: $car"
}

private fun bandLabel(hz: Int): String =
    if (hz >= 1000) tr(R.string.equalizer_band_khz, hz / 1000)
    else tr(R.string.equalizer_band_hz, hz)

private fun formatPreamp(value: Float): String {
    val snapped = (value.coerceIn(-12f, 12f) * 2f).roundToInt() / 2f
    return if (snapped == snapped.toInt().toFloat()) snapped.toInt().toString()
    else snapped.toString()
}

private fun loudnessModeLabel(mode: LoudnessMode, measuredSupported: Boolean): String =
    when (mode) {
        LoudnessMode.OFF -> tr(R.string.volume_normalization_off)
        LoudnessMode.REPLAYGAIN ->
            if (measuredSupported) tr(R.string.volume_normalization_measured)
            else tr(R.string.volume_normalization_replaygain)
        LoudnessMode.MEASURED ->
            if (measuredSupported) tr(R.string.volume_normalization_measured)
            else tr(R.string.volume_normalization_replaygain)
    }

private fun formatLufs(value: Float): String {
    val snapped = loudnessTargetFrom(value)
    return if (snapped == snapped.toInt().toFloat()) snapped.toInt().toString()
    else String.format(Locale.US, "%.1f", snapped)
}

private fun formatCeiling(value: Float): String {
    val snapped = loudnessCeilingFrom(value)
    return if (snapped == snapped.toInt().toFloat()) snapped.toInt().toString()
    else String.format(Locale.US, "%.1f", snapped)
}
