@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.spotygram

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AutomationSettingsPanel(app: SpotygramApp) {
    val rules by app.automations.rules.collectAsStateWithLifecycle()
    val travelModeEnabled by app.automations.travelModeEnabled.collectAsStateWithLifecycle()
    val favorites by app.radio.favorites.collectAsStateWithLifecycle()
    val libraryState by app.library.state.collectAsStateWithLifecycle()
    var editorOpen by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<AutomationRule?>(null) }
    var pendingDelete by remember { mutableStateOf<AutomationRule?>(null) }
    var travelSetupOpen by remember { mutableStateOf(false) }
    var travelBusy by remember { mutableStateOf(false) }
    val travelRules = rules.filter(::isAutomationTravelRule)

    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            tr(R.string.automation_local_only_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            tr(R.string.automation_reliability_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            tr(R.string.automation_permissions_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Column(
            Modifier.fillMaxWidth().liquidGlass(22.dp).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        tr(R.string.automation_travel_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        tr(R.string.automation_travel_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LabeledSwitch(
                    checked = travelModeEnabled || travelSetupOpen,
                    enabled = !travelBusy,
                    label = tr(R.string.automation_travel_title),
                    onCheckedChange = { wantOn ->
                        if (!travelBusy) {
                            if (!wantOn) {
                                if (travelSetupOpen) {
                                    travelSetupOpen = false
                                } else {
                                    travelBusy = true
                                    app.scope.launch {
                                        val ok =
                                            try {
                                                app.automations.setTravelMode(false)
                                            } catch (ce: CancellationException) {
                                                travelBusy = false
                                                throw ce
                                            } catch (_: Exception) {
                                                false
                                            }
                                        travelBusy = false
                                        app.notices.tryEmit(
                                            if (ok) tr(R.string.automation_travel_disabled)
                                            else tr(R.string.automation_travel_disable_failed)
                                        )
                                    }
                                }
                            } else if (travelRules.isNotEmpty()) {
                                travelBusy = true
                                app.scope.launch {
                                    val ok =
                                        try {
                                            app.automations.setTravelMode(true)
                                        } catch (ce: CancellationException) {
                                            travelBusy = false
                                            throw ce
                                        } catch (_: Exception) {
                                            false
                                        }
                                    travelBusy = false
                                    app.notices.tryEmit(
                                        if (ok) tr(R.string.automation_travel_enabled)
                                        else tr(R.string.automation_travel_enable_failed)
                                    )
                                }
                            } else {
                                travelSetupOpen = true
                            }
                        }
                    },
                )
            }
            Text(
                tr(R.string.automation_travel_rule_count, travelRules.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                tr(R.string.automation_travel_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    tr(R.string.automation_rules_count, rules.size, MAX_RULES),
                    style = MaterialTheme.typography.titleMedium,
                )
                if (rules.size >= MAX_RULES) {
                    Text(
                        tr(R.string.automation_rules_limit, MAX_RULES),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            GlassButton(
                onClick = {
                    editingRule = null
                    editorOpen = true
                },
                enabled = rules.size < MAX_RULES,
            ) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr(R.string.automation_add_rule))
            }
        }

        if (rules.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    tr(R.string.automation_empty_title),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    tr(R.string.automation_empty_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            rules.forEachIndexed { index, rule ->
                key(rule.id) {
                    AutomationRuleCard(
                        app = app,
                        rule = rule,
                        index = index,
                        count = rules.size,
                        favorites = favorites,
                        libraryState = libraryState,
                        onEdit = {
                            editingRule = rule
                            editorOpen = true
                        },
                        onDelete = { pendingDelete = rule },
                    )
                }
            }
        }
    }

    if (editorOpen) {
        key(editingRule?.id ?: "new") {
            AutomationRuleEditorDialog(
                app = app,
                editingRule = editingRule,
                favorites = favorites,
                libraryState = libraryState,
                onDismiss = {
                    editorOpen = false
                    editingRule = null
                },
            )
        }
    }

    if (travelSetupOpen) {
        TravelModeSetupDialog(
            app = app,
            favorites = favorites,
            libraryState = libraryState,
            existingRuleCount = rules.size,
            onDismiss = { travelSetupOpen = false },
        )
    }

    pendingDelete?.let { rule ->
        GlassDialog(
            onDismissRequest = { pendingDelete = null },
            title = {
                Text(
                    tr(
                        R.string.automation_delete_title,
                        rule.name.trim().ifBlank { tr(R.string.automation_unnamed) },
                    )
                )
            },
            text = { Text(tr(R.string.automation_delete_help)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        app.scope.launch {
                            val deleted = app.automations.delete(rule.id)
                            app.notices.tryEmit(
                                if (deleted) tr(R.string.automation_deleted)
                                else tr(R.string.automation_delete_failed)
                            )
                        }
                    }
                ) { Text(tr(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun AutomationRuleCard(
    app: SpotygramApp,
    rule: AutomationRule,
    index: Int,
    count: Int,
    favorites: List<RadioStation>,
    libraryState: LibraryState,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val name = rule.name.trim().ifBlank { tr(R.string.automation_unnamed) }
    Column(
        Modifier.fillMaxWidth().liquidGlass(22.dp).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                if (isAutomationTravelRule(rule)) {
                    Text(
                        tr(R.string.automation_travel_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier =
                            Modifier.clip(RoundedCornerShape(8.dp))
                                .background(
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(
                    tr(
                        R.string.automation_card_trigger_summary,
                        automationTriggerLabel(rule.trigger),
                        automationDaysSummary(rule.daysMask),
                        automationTimeSummary(rule.startMinute, rule.endMinute),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    automationActionSummary(rule, libraryState, favorites),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LabeledSwitch(
                checked = rule.enabled,
                label = tr(R.string.automation_rule_enabled_switch, name),
                onCheckedChange = { value ->
                    app.scope.launch {
                        val updated = app.automations.setEnabled(rule.id, value)
                        if (!updated) {
                            app.notices.tryEmit(tr(R.string.automation_update_failed))
                        }
                    }
                },
            )
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            GlassIconButton(
                onClick = {
                    app.scope.launch {
                        val moved = app.automations.move(rule.id, -1)
                        if (!moved) {
                            app.notices.tryEmit(tr(R.string.automation_reorder_failed))
                        }
                    }
                },
                enabled = index > 0,
                modifier =
                    Modifier.semantics {
                        contentDescription = tr(R.string.automation_action_move_up_rule, name)
                    },
                size = 48.dp,
            ) {
                Icon(Icons.Rounded.ArrowUpward, null)
            }
            GlassIconButton(
                onClick = {
                    app.scope.launch {
                        val moved = app.automations.move(rule.id, 1)
                        if (!moved) {
                            app.notices.tryEmit(tr(R.string.automation_reorder_failed))
                        }
                    }
                },
                enabled = index < count - 1,
                modifier =
                    Modifier.semantics {
                        contentDescription = tr(R.string.automation_action_move_down_rule, name)
                    },
                size = 48.dp,
            ) {
                Icon(Icons.Rounded.ArrowDownward, null)
            }
            TextButton(
                onClick = onEdit,
                modifier =
                    Modifier.semantics {
                        contentDescription = tr(R.string.automation_action_edit_rule, name)
                    },
            ) {
                Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(R.string.edit))
            }
            TextButton(
                modifier =
                    Modifier.semantics {
                        contentDescription = tr(R.string.automation_action_run_rule, name)
                    },
                onClick = {
                    val validation = validateAutomationRule(rule)
                    if (!validation.valid) {
                        val issues =
                            validation.issues
                                .sortedBy { it.ordinal }
                                .joinToString("; ") { automationIssueLabel(it) }
                        app.notices.tryEmit(
                            tr(R.string.automation_invalid_notice, issues)
                        )
                    } else {
                        app.automationCoordinator.runRuleNow(rule) { result ->
                            app.notices.tryEmit(automationExecutionResultMessage(result))
                        }
                    }
                }
            ) {
                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(R.string.automation_run_now))
            }
            TextButton(
                onClick = onDelete,
                modifier =
                    Modifier.semantics {
                        contentDescription = tr(R.string.automation_action_delete_rule, name)
                    },
            ) {
                Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(R.string.delete))
            }
        }
    }
}

@Composable
private fun AutomationRuleEditorDialog(
    app: SpotygramApp,
    editingRule: AutomationRule?,
    favorites: List<RadioStation>,
    libraryState: LibraryState,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(editingRule?.name.orEmpty()) }
    var enabled by remember { mutableStateOf(editingRule?.enabled ?: false) }
    var trigger by remember {
        mutableStateOf(editingRule?.trigger ?: AutomationTriggerKind.CAR_CONNECTED)
    }
    var daysMask by remember { mutableStateOf(editingRule?.daysMask ?: ALL_DAYS_MASK) }
    var restrictWindow by remember {
        mutableStateOf(
            editingRule?.let {
                it.trigger == AutomationTriggerKind.TIME_WINDOW ||
                    it.startMinute != null ||
                    it.endMinute != null
            } ?: false
        )
    }
    var startText by remember {
        mutableStateOf(
            editingRule?.startMinute?.let(::formatAutomationTime) ?: "08:00"
        )
    }
    var endText by remember {
        mutableStateOf(editingRule?.endMinute?.let(::formatAutomationTime) ?: "20:00")
    }
    var action by remember {
        mutableStateOf(
            editingRule?.let(::automationAction) ?: AutomationActionKind.PLAY_FAVORITE_RADIO
        )
    }
    var radioUuid by remember { mutableStateOf(editingRule?.radioUuid.orEmpty()) }
    var musicSource by remember {
        mutableStateOf(editingRule?.musicSource ?: AutomationMusicSource.FAVORITES)
    }
    var playlistId by remember { mutableStateOf(editingRule?.playlistId) }
    var shuffle by remember { mutableStateOf(editingRule?.shuffle ?: false) }
    var carPresetKey by remember { mutableStateOf(editingRule?.carPresetKey.orEmpty()) }
    var saving by remember { mutableStateOf(false) }

    val effectiveWindow = trigger == AutomationTriggerKind.TIME_WINDOW || restrictWindow
    val parsedStart = if (effectiveWindow) parseAutomationTimeInput(startText) else null
    val parsedEnd = if (effectiveWindow) parseAutomationTimeInput(endText) else null
    val startError = effectiveWindow && parsedStart == null
    val endError = effectiveWindow && parsedEnd == null

    fun buildRule(id: String): AutomationRule =
        AutomationRule(
            id = id,
            name = name.trim(),
            enabled = enabled,
            position = editingRule?.position ?: 0,
            trigger = trigger,
            daysMask = daysMask,
            startMinute = if (effectiveWindow) parsedStart else null,
            endMinute = if (effectiveWindow) parsedEnd else null,
            radioUuid =
                if (action == AutomationActionKind.PLAY_FAVORITE_RADIO) radioUuid.trim() else "",
            musicSource =
                if (action == AutomationActionKind.PLAY_MUSIC_QUEUE) musicSource
                else AutomationMusicSource.FAVORITES,
            playlistId =
                if (
                    action == AutomationActionKind.PLAY_MUSIC_QUEUE &&
                        musicSource == AutomationMusicSource.PLAYLIST
                )
                    playlistId
                else null,
            shuffle = if (action == AutomationActionKind.PLAY_MUSIC_QUEUE) shuffle else false,
            carPresetKey =
                if (action == AutomationActionKind.APPLY_CAR_PROFILE) carPresetKey.trim() else "",
            preset = editingRule?.preset.orEmpty(),
            createdAt = editingRule?.createdAt ?: 0,
            updatedAt = editingRule?.updatedAt ?: 0,
            action = action,
        )

    val validationId = editingRule?.id?.takeIf { it.isNotBlank() } ?: "preview"
    val previewRule = buildRule(validationId)
    val validation = validateAutomationRule(previewRule)
    val playableFavorites = favorites.filter { it.isHttpsPlayable }
    val radioMissing =
        action == AutomationActionKind.PLAY_FAVORITE_RADIO &&
            radioUuid.isNotBlank() &&
            resolveAutomationRadio(previewRule, favorites) == null
    val playlistMissing =
        action == AutomationActionKind.PLAY_MUSIC_QUEUE &&
            musicSource == AutomationMusicSource.PLAYLIST &&
            playlistId != null &&
            libraryState.playlists.none { it.id == playlistId }
    val resolvedMusicTracks by
        produceState<Int?>(null, action, musicSource, playlistId, libraryState) {
            value =
                if (action == AutomationActionKind.PLAY_MUSIC_QUEUE) {
                    withContext(Dispatchers.Default) {
                        val reviewRule =
                            AutomationRule(
                                id = "music-preview",
                                name = "",
                                trigger = AutomationTriggerKind.CAR_CONNECTED,
                                musicSource = musicSource,
                                playlistId = playlistId,
                                action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                            )
                        resolveAutomationMusicQueue(reviewRule, libraryState).size
                    }
                } else {
                    0
                }
        }
    val podcastAvailability = rememberPodcastAvailability(app)
    val podcastCheckLoading =
        action == AutomationActionKind.CONTINUE_PODCAST &&
            podcastAvailability is PodcastAvailability.Loading
    val musicCheckLoading =
        action == AutomationActionKind.PLAY_MUSIC_QUEUE && resolvedMusicTracks == null

    val requiredIssues = buildList {
        if (radioMissing) add(tr(R.string.automation_warning_radio_unavailable))
        if (playlistMissing) add(tr(R.string.automation_warning_playlist_missing))
    }
    val dependencyIssues = buildList {
        if (
            action == AutomationActionKind.CONTINUE_PODCAST &&
                podcastAvailability is PodcastAvailability.Unavailable
        ) {
            add(tr(R.string.automation_warning_no_podcast))
        }
        if (
            action == AutomationActionKind.PLAY_MUSIC_QUEUE &&
                resolvedMusicTracks == 0 &&
                !playlistMissing &&
                !(musicSource == AutomationMusicSource.PLAYLIST && playlistId == null)
        ) {
            add(
                when (musicSource) {
                    AutomationMusicSource.FAVORITES ->
                        tr(R.string.automation_warning_no_favorite_tracks)
                    AutomationMusicSource.OFFLINE ->
                        tr(R.string.automation_warning_no_offline_tracks)
                    AutomationMusicSource.PLAYLIST ->
                        tr(R.string.automation_warning_playlist_empty)
                }
            )
        }
    }
    val warnings = linkedSetOf<String>()
    if (
        action == AutomationActionKind.PLAY_FAVORITE_RADIO &&
            playableFavorites.isEmpty() &&
            !radioMissing
    ) {
        warnings += tr(R.string.automation_warning_no_favorite_radio)
    }
    if (
        action == AutomationActionKind.PLAY_MUSIC_QUEUE &&
            musicSource == AutomationMusicSource.PLAYLIST &&
            libraryState.playlists.isEmpty()
    ) {
        warnings += tr(R.string.automation_warning_no_playlists)
    }
    if (action == AutomationActionKind.APPLY_CAR_PROFILE) {
        warnings += tr(R.string.automation_car_preset_warning)
        if (trigger != AutomationTriggerKind.CAR_CONNECTED) {
            warnings += tr(R.string.automation_car_preset_trigger_warning)
        }
    }

    val displayValidationIssues =
        validation.issues
            .filterNot {
                it == AutomationIssue.INVALID_WINDOW && (startError || endError)
            }
            .sortedBy { it.ordinal }
    val timeErrors = buildList {
        if (startError) add(tr(R.string.automation_time_start_error))
        if (endError) add(tr(R.string.automation_time_end_error))
    }
    val infoLines = buildList {
        if (
            effectiveWindow &&
                !startError &&
                !endError &&
                parsedStart != null &&
                parsedEnd != null
        ) {
            if (parsedStart == parsedEnd) {
                add(tr(R.string.automation_time_same_hint))
            } else if (parsedStart > parsedEnd) {
                add(tr(R.string.automation_time_cross_midnight_hint))
            }
        }
    }
    val canSave =
        !saving &&
            validation.valid &&
            !startError &&
            !endError &&
            requiredIssues.isEmpty() &&
            !(enabled && dependencyIssues.isNotEmpty()) &&
            !(enabled && (podcastCheckLoading || musicCheckLoading))

    val previewTime =
        when {
            !effectiveWindow -> tr(R.string.automation_time_any)
            startError || endError || parsedStart == null || parsedEnd == null ->
                tr(R.string.automation_issue_invalid_window)
            else -> automationTimeSummary(parsedStart, parsedEnd)
        }

    GlassDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            Text(
                tr(
                    if (editingRule == null) R.string.automation_new_title
                    else R.string.automation_edit_title
                )
            )
        },
        text = {
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { input ->
                        if (input.length <= AUTOMATION_NAME_MAX_CHARS) name = input
                    },
                    label = { Text(tr(R.string.automation_name_label)) },
                    singleLine = true,
                    isError = name.trim().isEmpty(),
                    supportingText =
                        if (name.trim().isEmpty()) {
                            { Text(tr(R.string.automation_name_required)) }
                        } else null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            tr(R.string.automation_enabled_label),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            tr(R.string.automation_enabled_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LabeledSwitch(
                        checked = enabled,
                        label = tr(R.string.automation_enabled_label),
                        onCheckedChange = { enabled = it },
                    )
                }

                Text(
                    tr(R.string.automation_trigger_label),
                    style = MaterialTheme.typography.titleSmall,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AutomationTriggerKind.entries.forEach { kind ->
                        FilterChip(
                            selected = trigger == kind,
                            onClick = {
                                trigger = kind
                                if (kind == AutomationTriggerKind.TIME_WINDOW) {
                                    restrictWindow = true
                                }
                            },
                            label = { Text(automationTriggerLabel(kind)) },
                        )
                    }
                }

                Text(
                    tr(R.string.automation_days_label),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    tr(R.string.automation_days_help),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    (1..7).forEach { isoDay ->
                        val bit = automationDayBit(isoDay)
                        val selected = (daysMask and bit) != 0
                        FilterChip(
                            selected = selected,
                            onClick = {
                                daysMask =
                                    if (selected) daysMask and bit.inv() else daysMask or bit
                            },
                            label = { Text(automationDayLabel(isoDay)) },
                        )
                    }
                }

                if (trigger != AutomationTriggerKind.TIME_WINDOW) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                tr(R.string.automation_time_restrict),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                tr(R.string.automation_time_restrict_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        LabeledSwitch(
                            checked = restrictWindow,
                            label = tr(R.string.automation_time_restrict),
                            onCheckedChange = { restrictWindow = it },
                        )
                    }
                } else {
                    Text(
                        tr(R.string.automation_time_window_required_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (effectiveWindow) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = startText,
                            onValueChange = { input ->
                                if (
                                    input.length <= 5 &&
                                        input.all { it.isDigit() || it == ':' }
                                ) {
                                    startText = input
                                }
                            },
                            label = { Text(tr(R.string.automation_time_start_label)) },
                            singleLine = true,
                            isError = startError,
                            supportingText =
                                if (startError) {
                                    { Text(tr(R.string.automation_time_start_error)) }
                                } else null,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = endText,
                            onValueChange = { input ->
                                if (
                                    input.length <= 5 &&
                                        input.all { it.isDigit() || it == ':' }
                                ) {
                                    endText = input
                                }
                            },
                            label = { Text(tr(R.string.automation_time_end_label)) },
                            singleLine = true,
                            isError = endError,
                            supportingText =
                                if (endError) {
                                    { Text(tr(R.string.automation_time_end_error)) }
                                } else null,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        tr(R.string.automation_time_format_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    infoLines.forEach { hint ->
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Text(
                    tr(R.string.automation_action_label),
                    style = MaterialTheme.typography.titleSmall,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AutomationActionKind.entries.forEach { kind ->
                        FilterChip(
                            selected = action == kind,
                            onClick = { action = kind },
                            label = { Text(automationActionLabel(kind)) },
                        )
                    }
                }

                when (action) {
                    AutomationActionKind.PLAY_FAVORITE_RADIO -> {
                        Text(
                            tr(R.string.automation_radio_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (playableFavorites.isEmpty()) {
                            Text(
                                tr(R.string.automation_warning_no_favorite_radio),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                playableFavorites.forEach { station ->
                                    val selected = radioUuid.trim() == station.uuid.trim()
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .selectable(
                                                selected = selected,
                                                role = Role.RadioButton,
                                                onClick = { radioUuid = station.uuid },
                                            )
                                            .heightIn(min = 48.dp)
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                station.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                automationStationHost(station),
                                                style = MaterialTheme.typography.bodySmall,
                                                color =
                                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (selected) {
                                            Icon(Icons.Rounded.Check, null)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    AutomationActionKind.CONTINUE_PODCAST -> {
                        Text(
                            tr(R.string.automation_podcast_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        when (val podcast = podcastAvailability) {
                            PodcastAvailability.Loading ->
                                Text(
                                    tr(R.string.automation_podcast_checking),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            is PodcastAvailability.Available -> {
                                val title = podcast.title
                                Text(
                                    if (title != null) {
                                        tr(R.string.automation_podcast_available, title)
                                    } else {
                                        tr(R.string.automation_podcast_available_last)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary,
                                )
                            }
                            PodcastAvailability.Unavailable ->
                                Text(
                                    tr(R.string.automation_warning_no_podcast),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                        }
                    }

                    AutomationActionKind.PLAY_MUSIC_QUEUE -> {
                        Text(
                            tr(R.string.automation_music_source_label),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AutomationMusicSource.entries.forEach { source ->
                                FilterChip(
                                    selected = musicSource == source,
                                    onClick = { musicSource = source },
                                    label = { Text(automationMusicSourceLabel(source)) },
                                )
                            }
                        }
                        if (musicSource == AutomationMusicSource.PLAYLIST) {
                            if (libraryState.playlists.isEmpty()) {
                                Text(
                                    tr(R.string.automation_warning_no_playlists),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    libraryState.playlists.forEach { playlist ->
                                        val selected = playlistId == playlist.id
                                        Row(
                                            Modifier.fillMaxWidth()
                                                .selectable(
                                                    selected = selected,
                                                    role = Role.RadioButton,
                                                    onClick = { playlistId = playlist.id },
                                                )
                                                .heightIn(min = 48.dp)
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    playlist.name,
                                                    style =
                                                        MaterialTheme.typography.bodyMedium,
                                                )
                                                Text(
                                                    trackCount(playlist.tracks.size),
                                                    style =
                                                        MaterialTheme.typography.bodySmall,
                                                    color =
                                                        MaterialTheme.colorScheme
                                                            .onSurfaceVariant,
                                                )
                                            }
                                            if (selected) {
                                                Icon(Icons.Rounded.Check, null)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                tr(R.string.automation_music_shuffle),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            LabeledSwitch(
                                checked = shuffle,
                                label = tr(R.string.automation_music_shuffle),
                                onCheckedChange = { shuffle = it },
                            )
                        }
                        val trackCount = resolvedMusicTracks
                        if (trackCount == null) {
                            Text(
                                tr(R.string.automation_music_resolved_checking),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                tr(R.string.automation_music_resolved_count, trackCount),
                                style = MaterialTheme.typography.bodySmall,
                                color =
                                    if (trackCount == 0) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }

                    AutomationActionKind.APPLY_CAR_PROFILE -> {
                        Text(
                            tr(R.string.automation_car_preset_label),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = carPresetKey.trim().isEmpty(),
                                onClick = { carPresetKey = "" },
                                label = { Text(tr(R.string.automation_car_use_saved)) },
                            )
                            automationCarPresetOptions().forEach { preset ->
                                FilterChip(
                                    selected =
                                        carPresetKey.trim().equals(
                                            preset.key,
                                            ignoreCase = true,
                                        ),
                                    onClick = { carPresetKey = preset.key },
                                    label = { Text(automationCarPresetLabel(preset)) },
                                )
                            }
                        }
                        Text(
                            tr(R.string.automation_car_preset_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (trigger != AutomationTriggerKind.CAR_CONNECTED) {
                            Text(
                                tr(R.string.automation_car_preset_trigger_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        tr(R.string.automation_preview_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        tr(R.string.automation_preview_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        tr(
                            R.string.automation_preview_trigger_line,
                            automationTriggerLabel(trigger),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        tr(
                            R.string.automation_preview_days_line,
                            automationDaysSummary(daysMask),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        tr(R.string.automation_preview_time_line, previewTime),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        tr(
                            R.string.automation_preview_action_line,
                            automationActionSummary(previewRule, libraryState, favorites),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    infoLines.forEach { line ->
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    timeErrors.forEach { error ->
                        Text(
                            error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    displayValidationIssues.forEach { issue ->
                        Text(
                            automationIssueLabel(issue),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    requiredIssues.forEach { issue ->
                        Text(
                            issue,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (podcastCheckLoading) {
                        Text(
                            tr(R.string.automation_podcast_checking),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (musicCheckLoading) {
                        Text(
                            tr(R.string.automation_music_resolved_checking),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    dependencyIssues.forEach { issue ->
                        Text(
                            issue,
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                if (enabled) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    warnings.forEach { warning ->
                        Text(
                            warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (enabled && dependencyIssues.isNotEmpty()) {
                        Text(
                            tr(R.string.automation_preview_enabled_blocked),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (!enabled && dependencyIssues.isNotEmpty()) {
                        Text(
                            tr(R.string.automation_preview_disabled_dependency_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!saving && canSave) {
                        saving = true
                        val rule = buildRule(editingRule?.id.orEmpty())
                        app.scope.launch {
                            try {
                                val saved = app.automations.upsert(rule)
                                if (saved != null) {
                                    app.notices.tryEmit(
                                        tr(R.string.automation_rule_saved, saved.name)
                                    )
                                    saving = false
                                    onDismiss()
                                } else {
                                    saving = false
                                    app.notices.tryEmit(
                                        tr(R.string.automation_rule_save_failed)
                                    )
                                }
                            } catch (ce: CancellationException) {
                                saving = false
                                throw ce
                            } catch (_: Exception) {
                                saving = false
                                app.notices.tryEmit(tr(R.string.automation_rule_save_failed))
                            }
                        }
                    }
                },
                enabled = canSave,
            ) {
                Text(if (saving) tr(R.string.saving) else tr(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(tr(R.string.cancel))
            }
        },
    )
}

private enum class TravelMediaChoice {
    RADIO,
    PODCAST,
    OFFLINE,
}

@Composable
private fun TravelModeSetupDialog(
    app: SpotygramApp,
    favorites: List<RadioStation>,
    libraryState: LibraryState,
    existingRuleCount: Int,
    onDismiss: () -> Unit,
) {
    val playableFavorites = favorites.filter { it.isHttpsPlayable }
    var media by remember { mutableStateOf(TravelMediaChoice.RADIO) }
    var radioUuid by remember {
        mutableStateOf(playableFavorites.firstOrNull()?.uuid?.trim().orEmpty())
    }
    var applyCarProfile by remember { mutableStateOf(true) }
    var offlineFallback by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(playableFavorites) {
        if (playableFavorites.none { it.uuid.trim() == radioUuid.trim() }) {
            radioUuid = playableFavorites.firstOrNull()?.uuid?.trim().orEmpty()
        }
    }

    val podcastAvailability = rememberPodcastAvailability(app)
    val selectedRadio = playableFavorites.firstOrNull { it.uuid.trim() == radioUuid.trim() }
    val offlinePreviewRule =
        remember {
            AutomationRule(
                id = "travel-offline-preview",
                name = "travel",
                trigger = AutomationTriggerKind.CAR_CONNECTED,
                musicSource = AutomationMusicSource.OFFLINE,
                action = AutomationActionKind.PLAY_MUSIC_QUEUE,
            )
        }
    val offlineTracks by
        produceState<Int?>(null, libraryState) {
            value =
                withContext(Dispatchers.Default) {
                    resolveAutomationMusicQueue(offlinePreviewRule, libraryState).size
                }
        }

    fun buildRules(): List<AutomationRule> {
        val defaults = mutableListOf<AutomationRule>()
        if (applyCarProfile) {
            defaults +=
                AutomationRule(
                    id = "",
                    name = tr(R.string.automation_travel_rule_car_profile_name),
                    enabled = true,
                    trigger = AutomationTriggerKind.CAR_CONNECTED,
                    carPresetKey = "",
                    preset = AUTOMATION_TRAVEL_PRESET,
                    action = AutomationActionKind.APPLY_CAR_PROFILE,
                )
        }
        defaults +=
            when (media) {
                TravelMediaChoice.RADIO ->
                    AutomationRule(
                        id = "",
                        name = tr(R.string.automation_travel_rule_media_radio_name),
                        enabled = true,
                        trigger = AutomationTriggerKind.CAR_CONNECTED,
                        radioUuid = radioUuid.trim(),
                        preset = AUTOMATION_TRAVEL_PRESET,
                        action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                    )
                TravelMediaChoice.PODCAST ->
                    AutomationRule(
                        id = "",
                        name = tr(R.string.automation_travel_rule_media_podcast_name),
                        enabled = true,
                        trigger = AutomationTriggerKind.CAR_CONNECTED,
                        preset = AUTOMATION_TRAVEL_PRESET,
                        action = AutomationActionKind.CONTINUE_PODCAST,
                    )
                TravelMediaChoice.OFFLINE ->
                    AutomationRule(
                        id = "",
                        name = tr(R.string.automation_travel_rule_media_offline_name),
                        enabled = true,
                        trigger = AutomationTriggerKind.CAR_CONNECTED,
                        musicSource = AutomationMusicSource.OFFLINE,
                        preset = AUTOMATION_TRAVEL_PRESET,
                        action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                    )
            }
        if (offlineFallback) {
            defaults +=
                AutomationRule(
                    id = "",
                    name = tr(R.string.automation_travel_rule_fallback_name),
                    enabled = true,
                    trigger = AutomationTriggerKind.NETWORK_LOST,
                    musicSource = AutomationMusicSource.OFFLINE,
                    preset = AUTOMATION_TRAVEL_PRESET,
                    action = AutomationActionKind.PLAY_MUSIC_QUEUE,
                )
        }
        return defaults
    }

    val previewRules = buildRules()
    val remainingRuleSlots = (MAX_RULES - existingRuleCount).coerceAtLeast(0)
    val ruleCapacityExceeded = previewRules.size > remainingRuleSlots
    val ruleCapacityWarning =
        if (ruleCapacityExceeded) {
            tr(
                R.string.automation_travel_warning_rule_limit,
                previewRules.size,
                remainingRuleSlots,
                MAX_RULES,
            )
        } else {
            null
        }
    val mediaValid =
        when (media) {
            TravelMediaChoice.RADIO -> selectedRadio != null
            TravelMediaChoice.PODCAST ->
                podcastAvailability is PodcastAvailability.Available
            TravelMediaChoice.OFFLINE -> (offlineTracks ?: 0) > 0
        }
    val fallbackValid = !offlineFallback || (offlineTracks ?: 0) > 0
    val dependenciesValid = mediaValid && fallbackValid
    val podcastChecking =
        media == TravelMediaChoice.PODCAST &&
            podcastAvailability is PodcastAvailability.Loading
    val offlineChecking =
        (media == TravelMediaChoice.OFFLINE || offlineFallback) && offlineTracks == null
    val canConfirm = !saving && dependenciesValid && !ruleCapacityExceeded
    val dependencyWarnings = buildList {
        when (media) {
            TravelMediaChoice.RADIO -> {
                if (playableFavorites.isEmpty()) {
                    add(tr(R.string.automation_warning_no_favorite_radio))
                } else if (selectedRadio == null) {
                    add(tr(R.string.automation_issue_missing_radio))
                }
            }
            TravelMediaChoice.PODCAST -> {
                if (podcastAvailability is PodcastAvailability.Unavailable) {
                    add(tr(R.string.automation_travel_warning_no_podcast))
                }
            }
            TravelMediaChoice.OFFLINE -> {
                if (offlineTracks == 0) {
                    add(tr(R.string.automation_warning_no_offline_tracks))
                }
            }
        }
        if (offlineFallback && offlineTracks == 0) {
            add(tr(R.string.automation_travel_warning_fallback_no_tracks))
        }
    }

    GlassDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(tr(R.string.automation_travel_setup_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    tr(R.string.automation_travel_setup_intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    tr(R.string.automation_travel_media_label),
                    style = MaterialTheme.typography.titleSmall,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TravelMediaChoice.entries.forEach { choice ->
                        FilterChip(
                            selected = media == choice,
                            onClick = { media = choice },
                            label = { Text(travelMediaLabel(choice)) },
                        )
                    }
                }

                when (media) {
                    TravelMediaChoice.RADIO -> {
                        Text(
                            tr(R.string.automation_travel_radio_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (playableFavorites.isEmpty()) {
                            Text(
                                tr(R.string.automation_warning_no_favorite_radio),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                playableFavorites.forEach { station ->
                                    val selected = station.uuid.trim() == radioUuid.trim()
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .selectable(
                                                selected = selected,
                                                role = Role.RadioButton,
                                                onClick = { radioUuid = station.uuid },
                                            )
                                            .heightIn(min = 48.dp)
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                station.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                            Text(
                                                automationStationHost(station),
                                                style = MaterialTheme.typography.bodySmall,
                                                color =
                                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (selected) {
                                            Icon(Icons.Rounded.Check, null)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    TravelMediaChoice.PODCAST -> {
                        Text(
                            tr(R.string.automation_podcast_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        when (val podcast = podcastAvailability) {
                            PodcastAvailability.Loading ->
                                Text(
                                    tr(R.string.automation_podcast_checking),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            is PodcastAvailability.Available -> {
                                val title = podcast.title
                                if (title != null) {
                                    Text(
                                        tr(R.string.automation_podcast_available, title),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                } else {
                                    Text(
                                        tr(R.string.automation_travel_podcast_last_available),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                            }
                            PodcastAvailability.Unavailable ->
                                Text(
                                    tr(R.string.automation_travel_warning_no_podcast),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                        }
                    }

                    TravelMediaChoice.OFFLINE -> {
                        val trackCount = offlineTracks
                        if (trackCount == null) {
                            Text(
                                tr(R.string.automation_music_resolved_checking),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                tr(R.string.automation_travel_offline_count, trackCount),
                                style = MaterialTheme.typography.bodySmall,
                                color =
                                    if (trackCount == 0) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.secondary,
                            )
                            if (trackCount == 0) {
                                Text(
                                    tr(R.string.automation_warning_no_offline_tracks),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            tr(R.string.automation_travel_profile_toggle),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            tr(R.string.automation_travel_profile_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LabeledSwitch(
                        checked = applyCarProfile,
                        label = tr(R.string.automation_travel_profile_toggle),
                        onCheckedChange = { applyCarProfile = it },
                    )
                }

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            tr(R.string.automation_travel_fallback_toggle),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            tr(R.string.automation_travel_fallback_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LabeledSwitch(
                        checked = offlineFallback,
                        label = tr(R.string.automation_travel_fallback_toggle),
                        onCheckedChange = { offlineFallback = it },
                    )
                }
                if (offlineFallback && offlineTracks == 0) {
                    Text(
                        tr(R.string.automation_travel_warning_fallback_no_tracks),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Column(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        tr(R.string.automation_travel_preview_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        tr(R.string.automation_travel_preview_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    previewRules.forEach { rule ->
                        Text(
                            tr(
                                R.string.automation_travel_preview_rule_line,
                                rule.name,
                                automationActionSummary(rule, libraryState, favorites),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            tr(
                                R.string.automation_preview_trigger_line,
                                automationTriggerLabel(rule.trigger),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (podcastChecking) {
                        Text(
                            tr(R.string.automation_podcast_checking),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (offlineChecking) {
                        Text(
                            tr(R.string.automation_music_resolved_checking),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    ruleCapacityWarning?.let { warning ->
                        Text(
                            warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    dependencyWarnings.forEach { warning ->
                        Text(
                            warning,
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                if (dependenciesValid) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.error,
                        )
                    }
                    Text(
                        tr(R.string.automation_travel_preview_limits),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        tr(R.string.automation_travel_preview_editable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!saving && canConfirm) {
                        saving = true
                        val defaults = buildRules()
                        app.scope.launch {
                            try {
                                val ok = app.automations.setTravelMode(true, defaults)
                                saving = false
                                if (ok) {
                                    app.notices.tryEmit(tr(R.string.automation_travel_enabled))
                                    onDismiss()
                                } else {
                                    val currentCount = app.automations.rules.value.size
                                    val slotsLeft =
                                        (MAX_RULES - currentCount).coerceAtLeast(0)
                                    val notice =
                                        if (defaults.size > slotsLeft) {
                                            tr(
                                                R.string.automation_travel_warning_rule_limit,
                                                defaults.size,
                                                slotsLeft,
                                                MAX_RULES,
                                            )
                                        } else {
                                            tr(R.string.automation_travel_enable_failed)
                                        }
                                    app.notices.tryEmit(notice)
                                }
                            } catch (ce: CancellationException) {
                                saving = false
                                throw ce
                            } catch (_: Exception) {
                                saving = false
                                app.notices.tryEmit(
                                    tr(R.string.automation_travel_enable_failed)
                                )
                            }
                        }
                    }
                },
                enabled = canConfirm,
            ) {
                Text(
                    if (saving) tr(R.string.automation_travel_enabling)
                    else tr(R.string.automation_travel_confirm)
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !saving) {
                Text(tr(R.string.automation_travel_cancel))
            }
        },
    )
}

private sealed class PodcastAvailability {
    object Loading : PodcastAvailability()

    data class Available(val title: String?) : PodcastAvailability()

    object Unavailable : PodcastAvailability()
}

@Composable
private fun rememberPodcastAvailability(app: SpotygramApp): PodcastAvailability {
    val continueListening by app.podcasts.continueListening.collectAsStateWithLifecycle()
    val shows by app.podcasts.shows.collectAsStateWithLifecycle()
    val recent by app.podcasts.recent.collectAsStateWithLifecycle()
    var availability by remember(app) {
        mutableStateOf<PodcastAvailability>(PodcastAvailability.Loading)
    }
    LaunchedEffect(app, continueListening, shows, recent) {
        availability = PodcastAvailability.Loading
        val canContinue =
            try {
                app.automationCoordinator.canContinuePodcast()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                false
            }
        val title =
            if (canContinue) {
                continueListening.firstOrNull { !it.played && podcastAudioPlayable(it) }?.title
            } else {
                null
            }
        availability =
            if (canContinue) PodcastAvailability.Available(title)
            else PodcastAvailability.Unavailable
    }
    return availability
}

@Composable
private fun LabeledSwitch(
    checked: Boolean,
    label: String,
    onCheckedChange: ((Boolean) -> Unit)?,
    enabled: Boolean = true,
) {
    Box(
        Modifier.semantics(mergeDescendants = true) {
            contentDescription = label
            stateDescription =
                tr(
                    if (checked) R.string.automation_switch_on
                    else R.string.automation_switch_off
                )
        }
    ) {
        GlassSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

private fun travelMediaLabel(choice: TravelMediaChoice): String =
    when (choice) {
        TravelMediaChoice.RADIO -> tr(R.string.automation_travel_media_radio)
        TravelMediaChoice.PODCAST -> tr(R.string.automation_travel_media_podcast)
        TravelMediaChoice.OFFLINE -> tr(R.string.automation_travel_media_offline)
}

private fun automationTriggerLabel(kind: AutomationTriggerKind): String =
    when (kind) {
        AutomationTriggerKind.CAR_CONNECTED -> tr(R.string.automation_trigger_car_connected)
        AutomationTriggerKind.HEADSET_CONNECTED -> tr(R.string.automation_trigger_headset_connected)
        AutomationTriggerKind.WIFI_CONNECTED -> tr(R.string.automation_trigger_wifi_connected)
        AutomationTriggerKind.NETWORK_LOST -> tr(R.string.automation_trigger_network_lost)
        AutomationTriggerKind.BATTERY_LOW -> tr(R.string.automation_trigger_battery_low)
        AutomationTriggerKind.TIME_WINDOW -> tr(R.string.automation_trigger_time_window)
    }

private fun automationActionLabel(kind: AutomationActionKind): String =
    when (kind) {
        AutomationActionKind.PLAY_FAVORITE_RADIO ->
            tr(R.string.automation_action_play_favorite_radio)
        AutomationActionKind.CONTINUE_PODCAST -> tr(R.string.automation_action_continue_podcast)
        AutomationActionKind.PLAY_MUSIC_QUEUE -> tr(R.string.automation_action_play_music_queue)
        AutomationActionKind.APPLY_CAR_PROFILE -> tr(R.string.automation_action_apply_car_profile)
    }

private fun automationMusicSourceLabel(source: AutomationMusicSource): String =
    when (source) {
        AutomationMusicSource.FAVORITES -> tr(R.string.automation_music_source_favorites)
        AutomationMusicSource.OFFLINE -> tr(R.string.automation_music_source_offline)
        AutomationMusicSource.PLAYLIST -> tr(R.string.automation_music_source_playlist)
    }

private fun automationDayLabel(isoDay: Int): String =
    when (isoDay) {
        1 -> tr(R.string.automation_day_mon)
        2 -> tr(R.string.automation_day_tue)
        3 -> tr(R.string.automation_day_wed)
        4 -> tr(R.string.automation_day_thu)
        5 -> tr(R.string.automation_day_fri)
        6 -> tr(R.string.automation_day_sat)
        else -> tr(R.string.automation_day_sun)
    }

private fun automationDaysSummary(daysMask: Int): String {
    val validMask = daysMask and ALL_DAYS_MASK
    if (validMask == 0) return tr(R.string.automation_days_none)
    if (validMask == ALL_DAYS_MASK) return tr(R.string.automation_days_all)
    return (1..7)
        .filter { isoDay -> (validMask and automationDayBit(isoDay)) != 0 }
        .joinToString(", ") { isoDay -> automationDayLabel(isoDay) }
}

private fun formatAutomationTime(minute: Int): String {
    val clamped = minute.coerceIn(0, 1439)
    return String.format(Locale.US, "%02d:%02d", clamped / 60, clamped % 60)
}

private fun parseAutomationTimeInput(raw: String): Int? {
    val match =
        Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(raw.trim()) ?: return null
    val hour = match.groupValues[1].toIntOrNull() ?: return null
    val minute = match.groupValues[2].toIntOrNull() ?: return null
    if (hour !in 0..23 || minute !in 0..59) return null
    return hour * 60 + minute
}

private fun automationTimeSummary(startMinute: Int?, endMinute: Int?): String {
    if (startMinute == null && endMinute == null) return tr(R.string.automation_time_any)
    if (startMinute == null || endMinute == null) {
        return tr(R.string.automation_issue_invalid_window)
    }
    if (startMinute !in 0..1439 || endMinute !in 0..1439) {
        return tr(R.string.automation_issue_invalid_window)
    }
    if (startMinute == endMinute) return tr(R.string.automation_time_full_day)
    val start = formatAutomationTime(startMinute)
    val end = formatAutomationTime(endMinute)
    return if (startMinute < endMinute) {
        tr(R.string.automation_time_range, start, end)
    } else {
        tr(R.string.automation_time_range_overnight, start, end)
    }
}

private fun automationStationHost(station: RadioStation): String {
    val raw = station.urlResolved.trim()
    val host = runCatching { java.net.URI(raw).host }.getOrNull()
    return host?.takeIf { it.isNotBlank() } ?: raw
}

private fun automationCarPresetLabel(preset: EqualizerPreset): String =
    when (preset) {
        EqualizerPreset.OFF -> tr(R.string.equalizer_off)
        EqualizerPreset.FLAT -> tr(R.string.equalizer_flat)
        EqualizerPreset.ROCK -> tr(R.string.equalizer_rock)
        EqualizerPreset.POP -> tr(R.string.equalizer_pop)
        EqualizerPreset.JAZZ -> tr(R.string.equalizer_jazz)
        EqualizerPreset.BASS -> tr(R.string.equalizer_bass)
        EqualizerPreset.VOCAL -> tr(R.string.equalizer_vocal)
        EqualizerPreset.CUSTOM -> tr(R.string.equalizer_custom)
    }

private fun automationActionSummary(
    rule: AutomationRule,
    state: LibraryState,
    favorites: List<RadioStation>,
): String =
    when (automationAction(rule)) {
        AutomationActionKind.PLAY_FAVORITE_RADIO -> {
            val uuid = rule.radioUuid.trim()
            if (uuid.isEmpty()) {
                tr(R.string.automation_summary_radio_none)
            } else {
                val station = resolveAutomationRadio(rule, favorites)
                if (station != null) tr(R.string.automation_summary_radio, station.name)
                else tr(R.string.automation_summary_radio_missing)
            }
        }
        AutomationActionKind.CONTINUE_PODCAST -> tr(R.string.automation_summary_podcast)
        AutomationActionKind.PLAY_MUSIC_QUEUE -> {
            val source =
                when (rule.musicSource) {
                    AutomationMusicSource.FAVORITES ->
                        tr(R.string.automation_music_source_favorites)
                    AutomationMusicSource.OFFLINE ->
                        tr(R.string.automation_music_source_offline)
                    AutomationMusicSource.PLAYLIST -> {
                        val playlist =
                            rule.playlistId?.let { id ->
                                state.playlists.firstOrNull { it.id == id }
                            }
                        tr(
                            R.string.automation_playlist_source,
                            playlist?.name ?: tr(R.string.automation_playlist_missing),
                        )
                    }
                }
            val order =
                if (rule.shuffle) tr(R.string.automation_music_order_shuffle)
                else tr(R.string.automation_music_order_ordered)
            tr(R.string.automation_summary_music, source, order)
        }
        AutomationActionKind.APPLY_CAR_PROFILE -> {
            val key = rule.carPresetKey.trim()
            if (key.isEmpty()) {
                tr(R.string.automation_summary_car_saved)
            } else {
                val preset = automationCarPreset(rule)
                val label =
                    preset?.let(::automationCarPresetLabel)
                        ?: tr(R.string.automation_summary_car_missing_preset)
                tr(R.string.automation_summary_car_preset, label)
            }
        }
        null -> tr(R.string.automation_issue_invalid_action)
    }

private fun automationIssueLabel(issue: AutomationIssue): String =
    when (issue) {
        AutomationIssue.INVALID_ID -> tr(R.string.automation_issue_invalid_id)
        AutomationIssue.INVALID_NAME ->
            tr(R.string.automation_issue_invalid_name, AUTOMATION_NAME_MAX_CHARS)
        AutomationIssue.INVALID_TRIGGER -> tr(R.string.automation_issue_invalid_trigger)
        AutomationIssue.INVALID_DAYS -> tr(R.string.automation_issue_invalid_days)
        AutomationIssue.INVALID_WINDOW -> tr(R.string.automation_issue_invalid_window)
        AutomationIssue.MISSING_RADIO -> tr(R.string.automation_issue_missing_radio)
        AutomationIssue.MISSING_PLAYLIST -> tr(R.string.automation_issue_missing_playlist)
        AutomationIssue.INVALID_CAR_PROFILE -> tr(R.string.automation_issue_invalid_car_profile)
        AutomationIssue.INVALID_ACTION -> tr(R.string.automation_issue_invalid_action)
    }

private fun automationExecutionResultMessage(result: AutomationExecutionResult): String =
    when (result) {
        AutomationExecutionResult.STARTED -> tr(R.string.automation_result_started)
        AutomationExecutionResult.CAR_PROFILE_APPLIED ->
            tr(R.string.automation_result_car_profile_applied)
        AutomationExecutionResult.NO_MATCH -> tr(R.string.automation_result_no_match)
        AutomationExecutionResult.NO_PLAYER -> tr(R.string.automation_result_no_player)
        AutomationExecutionResult.ALREADY_PLAYING ->
            tr(R.string.automation_result_already_playing)
        AutomationExecutionResult.ON_COOLDOWN -> tr(R.string.automation_result_on_cooldown)
        AutomationExecutionResult.NO_FAVORITE -> tr(R.string.automation_result_no_favorite)
        AutomationExecutionResult.RADIO_UNAVAILABLE ->
            tr(R.string.automation_result_radio_unavailable)
        AutomationExecutionResult.RADIO_HTTPS_ONLY ->
            tr(R.string.automation_result_radio_https_only)
        AutomationExecutionResult.RADIO_FAILED -> tr(R.string.automation_result_radio_failed)
        AutomationExecutionResult.NO_PODCAST -> tr(R.string.automation_result_no_podcast)
        AutomationExecutionResult.PODCAST_FAILED -> tr(R.string.automation_result_podcast_failed)
        AutomationExecutionResult.NO_TRACKS -> tr(R.string.automation_result_no_tracks)
        AutomationExecutionResult.PLAYBACK_FAILED ->
            tr(R.string.automation_result_playback_failed)
        AutomationExecutionResult.NO_CAR_SESSION -> tr(R.string.automation_result_no_car_session)
        AutomationExecutionResult.BUSY -> tr(R.string.automation_result_busy)
        AutomationExecutionResult.INVALID -> tr(R.string.automation_result_invalid)
        AutomationExecutionResult.FAILED -> tr(R.string.automation_result_failed)
    }



