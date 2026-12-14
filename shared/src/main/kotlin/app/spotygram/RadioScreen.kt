package app.spotygram

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RadioTab {
    DISCOVER,
    FAVORITES,
    SEARCH,
}

private data class FavoriteFailure(
    val station: RadioStation,
    val result: RadioFavoriteResult,
)

private data class PlayFailure(
    val station: RadioStation,
    val result: RadioPlayResult,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RadioScreen(
    app: SpotygramApp,
    tab: RadioTab = RadioTab.DISCOVER,
    onOpenHistory: () -> Unit = {},
) {
    val favorites by app.radio.favorites.collectAsStateWithLifecycle()
    val recents by app.radio.recents.collectAsStateWithLifecycle()
    val top by app.radio.top.collectAsStateWithLifecycle()
    val activeFilters by app.radio.activeFilters.collectAsStateWithLifecycle()
    val health by app.radio.health.collectAsStateWithLifecycle()
    val resolvedLogos by RadioLogoRegistry.logos.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val desktop = app.platform.isDesktop
    val favoritesById = remember(favorites) { favorites.associateBy { it.uuid } }
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<RadioStation>>(emptyList()) }
    var searchLoading by remember { mutableStateOf(false) }
    var searchFailed by remember { mutableStateOf(false) }
    var searchAttempt by remember { mutableIntStateOf(0) }
    var topLoading by remember { mutableStateOf(false) }
    var topFailed by remember { mutableStateOf(false) }
    var topAttempt by remember { mutableIntStateOf(0) }
    var playFailure by remember { mutableStateOf<PlayFailure?>(null) }
    var favoriteFailure by remember { mutableStateOf<FavoriteFailure?>(null) }
    var showFilters by remember { mutableStateOf(false) }
    var showAddStation by remember { mutableStateOf(false) }
    var showImportStations by remember { mutableStateOf(false) }
    val localFilters = remember { app.radio.localFilters() }
    val hasQuery = query.isNotBlank()
    val searchActive = radioSearchActive(query, activeFilters)
    val focusRequester = remember { FocusRequester() }

    val favoritesListState = rememberLazyListState()
    var favoriteOrder by remember { mutableStateOf(favorites.map { it.uuid }) }
    var draggedFavorite by remember { mutableStateOf<String?>(null) }
    var beforeFavoriteDrag by remember { mutableStateOf(emptyList<String>()) }
    var favoriteFingerY by remember { mutableFloatStateOf(0f) }
    val haptic = LocalHapticFeedback.current
    val dragEdge = with(LocalDensity.current) { 48.dp.toPx() }
    val orderedFavorites =
        remember(favoriteOrder, favorites, favoritesById) {
            val seen = favoriteOrder.toSet()
            favoriteOrder.mapNotNull { favoritesById[it] } +
                favorites.filterNot { it.uuid in seen }
        }

    fun moveFavorite(from: Int, to: Int) {
        if (from !in favoriteOrder.indices || to !in favoriteOrder.indices || from == to) return
        favoriteOrder = favoriteOrder.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun moveFavoriteToFinger() {
        val dragged = draggedFavorite ?: return
        val target =
            favoritesListState.layoutInfo.visibleItemsInfo.firstOrNull {
                favoriteFingerY >= it.offset && favoriteFingerY < it.offset + it.size
            } ?: return
        val key = target.key as? String ?: return
        if (!key.startsWith("favorite:")) return
        val targetUuid = key.removePrefix("favorite:")
        if (targetUuid !in favoriteOrder) return
        moveFavorite(favoriteOrder.indexOf(dragged), favoriteOrder.indexOf(targetUuid))
    }

    fun persistFavoriteDrag(uuid: String) {
        val from = beforeFavoriteDrag.indexOf(uuid)
        val to = favoriteOrder.indexOf(uuid)
        if (from >= 0 && to >= 0 && from != to) {
            if (!app.radio.reorderFavorites(from, to))
                app.notices.tryEmit(tr(R.string.radio_reorder_failed))
        }
    }

    fun moveFavoriteBy(uuid: String, delta: Int) {
        val from = favorites.indexOfFirst { it.uuid == uuid }
        val to = from + delta
        if (from >= 0 && to in favorites.indices) {
            if (!app.radio.reorderFavorites(from, to))
                app.notices.tryEmit(tr(R.string.radio_reorder_failed))
        }
    }

    LaunchedEffect(favorites, draggedFavorite) {
        if (draggedFavorite == null) {
            val ids = favorites.map { it.uuid }
            if (favoriteOrder != ids) favoriteOrder = ids
        }
    }

    LaunchedEffect(draggedFavorite) {
        while (draggedFavorite != null) {
            val layout = favoritesListState.layoutInfo
            val delta =
                when {
                    favoriteFingerY < layout.viewportStartOffset + dragEdge -> -dragEdge / 5
                    favoriteFingerY > layout.viewportEndOffset - dragEdge -> dragEdge / 5
                    else -> 0f
                }
            if (delta != 0f) {
                favoritesListState.scrollBy(delta)
                moveFavoriteToFinger()
            }
            delay(16)
        }
    }

    LaunchedEffect(tab) {
        if (tab == RadioTab.SEARCH) runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(query, searchAttempt, tab, activeFilters) {
        if (tab != RadioTab.SEARCH) return@LaunchedEffect
        val text = query.trim()
        if (text.isEmpty() && activeFilters.isEmpty) {
            results = emptyList()
            searchLoading = false
            searchFailed = false
            return@LaunchedEffect
        }
        searchLoading = true
        searchFailed = false
        delay(300)
        try {
            results = withContext(Dispatchers.IO) { app.radio.search(text, activeFilters) }
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            results = emptyList()
            searchFailed = true
        } finally {
            searchLoading = false
        }
    }

    LaunchedEffect(topAttempt, tab, activeFilters) {
        if (tab != RadioTab.DISCOVER) return@LaunchedEffect
        topLoading = true
        topFailed = false
        try {
            app.radio.refreshTop(filters = activeFilters)
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            topFailed = true
        } finally {
            topLoading = false
        }
    }

    fun play(station: RadioStation, forceProbe: Boolean = false) {
        if (desktop) return
        playFailure = null
        scope.launch {
            val result =
                try {
                    app.radio.playAndRecordResult(
                        station,
                        forceProbe ||
                            health[station.uuid]?.status == RadioHealthStatus.UNHEALTHY,
                    )
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    RadioPlayResult.FAILED
                }
            if (result != RadioPlayResult.STARTED) playFailure = PlayFailure(station, result)
        }
    }

    fun addMessage(result: RadioAddStationResult): String =
        tr(
            when (result.status) {
                RadioAddStationStatus.ADDED -> R.string.radio_station_added
                RadioAddStationStatus.EXISTS -> R.string.radio_station_exists
                RadioAddStationStatus.INVALID -> R.string.radio_station_invalid
                RadioAddStationStatus.HTTPS_ONLY -> R.string.radio_https_only
                RadioAddStationStatus.LIMIT -> R.string.radio_favorite_limit
                RadioAddStationStatus.FAILED -> R.string.radio_station_add_failed
            }
        )

    fun toggleFavorite(station: RadioStation) {
        val result = app.radio.toggleFavoriteResult(station)
        favoriteFailure =
            when (result) {
                RadioFavoriteResult.ADDED,
                RadioFavoriteResult.REMOVED,
                RadioFavoriteResult.INVALID -> null
                else -> FavoriteFailure(station, result)
            }
    }

    fun applyFilters(filters: RadioFilters) {
        showFilters = false
        app.radio.setActiveFilters(filters)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = favoritesListState,
        contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
    ) {
        item(key = "header") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp)) {
                Text(
                    tr(R.string.radio),
                    style = MaterialTheme.typography.headlineSmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!desktop && tab != RadioTab.SEARCH) {
                        TextButton(onClick = { showAddStation = true }) {
                            Text(tr(R.string.radio_add_station))
                        }
                        TextButton(onClick = { showImportStations = true }) {
                            Text(tr(R.string.radio_import_stations))
                        }
                    }
                    TextButton(onClick = onOpenHistory) {
                        Icon(
                            Icons.Rounded.History,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(tr(R.string.radio_history_title))
                    }
                }
            }
        }
        if (tab != RadioTab.FAVORITES) {
            item(key = "filters") {
                RadioFilterBar(
                    filters = activeFilters,
                    localFilters = localFilters.takeIf { !it.isEmpty },
                    onOpen = { showFilters = true },
                    onLocal = {
                        applyFilters(
                            if (activeFilters == localFilters) RadioFilters() else localFilters
                        )
                    },
                    onClear = { applyFilters(RadioFilters()) },
                )
            }
        }
        if (desktop) {
            item(key = "desktop") {
                RadioNotice(title = tr(R.string.radio_unsupported_desktop))
            }
        }
        playFailure?.let { failure ->
            item(key = "playFailure") {
                val (title, help) =
                    when (failure.result) {
                        RadioPlayResult.HTTPS_ONLY ->
                            R.string.radio_https_only to R.string.radio_https_only_help
                        RadioPlayResult.UNAVAILABLE ->
                            R.string.radio_station_unavailable to
                                R.string.radio_station_unavailable_help
                        RadioPlayResult.STARTED,
                        RadioPlayResult.FAILED -> R.string.radio_play_failed to null
                    }
                RadioNotice(
                    title = tr(title),
                    help = help?.let { tr(it) },
                    onRetry = { play(failure.station, forceProbe = true) },
                    onDismiss = { playFailure = null },
                )
            }
        }
        favoriteFailure?.let { failure ->
            item(key = "favoriteFailure") {
                val title =
                    when (failure.result) {
                        RadioFavoriteResult.LIMIT -> R.string.radio_favorite_limit
                        RadioFavoriteResult.HTTPS_ONLY -> R.string.radio_https_only
                        else -> R.string.radio_favorite_failed
                    }
                val help =
                    when (failure.result) {
                        RadioFavoriteResult.LIMIT -> R.string.radio_favorite_limit_help
                        RadioFavoriteResult.HTTPS_ONLY -> R.string.radio_https_only_help
                        else -> R.string.radio_favorite_failed_help
                    }
                RadioNotice(
                    title = tr(title),
                    help = tr(help),
                    onDismiss = { favoriteFailure = null },
                )
            }
        }
        when (tab) {
            RadioTab.SEARCH -> {
                item(key = "search") {
                    Column {
                        MusicSearch(
                            value = query,
                            onChange = { query = it },
                            placeholder = tr(R.string.radio_search),
                            modifier = Modifier.focusRequester(focusRequester),
                        )
                        if (!searchActive)
                            Text(
                                tr(R.string.radio_search_hint),
                                Modifier.padding(horizontal = 20.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                    }
                }
                if (searchActive) {
                    item(key = "resultsHeader") {
                        SectionTitle(tr(if (hasQuery) R.string.radio_search else R.string.radio_top))
                    }
                    when {
                        searchLoading ->
                            item(key = "searchLoading") {
                                LoadingRow()
                            }
                        searchFailed ->
                            item(key = "searchFailed") {
                                RadioNotice(
                                    title = tr(R.string.radio_search_failed),
                                    onRetry = { searchAttempt++ },
                                )
                            }
                        results.isEmpty() ->
                            item(key = "noResults") {
                                Text(
                                    tr(R.string.radio_no_results),
                                    Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        else ->
                            items(results, key = { "result:${it.uuid}" }) { station ->
                                RadioStationRow(
                                    station = station,
                                    health =
                                        health[station.uuid]?.status
                                            ?: RadioHealthStatus.UNKNOWN,
                                    favorite = favoritesById.containsKey(station.uuid),
                                    playEnabled = !desktop,
                                    onPlay = { play(station) },
                                    onToggleFavorite = { toggleFavorite(station) },
                                    onOpenHomepage = { url ->
                                        runCatching { app.platform.openUrl(url) }
                                    },
                                    logoOverride = resolvedLogos[station.uuid],
                                    onRequestLogo = { app.radio.requestLogo(station) },
                                )
                            }
                    }
                }
            }
            RadioTab.FAVORITES -> {
                if (favorites.isEmpty()) {
                    item(key = "favoritesEmpty") {
                        RadioEmptyState(
                            title = tr(R.string.radio_favorites_empty_title),
                            help = tr(R.string.radio_favorites_empty_help),
                        )
                    }
                } else {
                    item(key = "favoritesHeader") {
                        SectionTitle(tr(R.string.radio_favorites))
                    }
                    itemsIndexed(
                        orderedFavorites,
                        key = { _, station -> "favorite:${station.uuid}" },
                    ) { index, station ->
                        val itemKey = "favorite:${station.uuid}"
                        val dragging = draggedFavorite == station.uuid
                        val rowModifier =
                            Modifier.fillMaxWidth()
                                .zIndex(if (dragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY =
                                        if (dragging)
                                            favoritesListState.layoutInfo.visibleItemsInfo
                                                .firstOrNull { it.key == itemKey }
                                                ?.let {
                                                    favoriteFingerY - it.offset - it.size / 2f
                                                } ?: 0f
                                        else 0f
                                }
                        val dragModifier =
                            Modifier.size(48.dp)
                                .semantics {
                                    contentDescription =
                                        tr(R.string.drag_track, station.name)
                                    customActions =
                                        listOfNotNull(
                                            if (index > 0)
                                                CustomAccessibilityAction(tr(R.string.move_up)) {
                                                    moveFavoriteBy(station.uuid, -1)
                                                    true
                                                }
                                            else null,
                                            if (index < orderedFavorites.lastIndex)
                                                CustomAccessibilityAction(tr(R.string.move_down)) {
                                                    moveFavoriteBy(station.uuid, 1)
                                                    true
                                                }
                                            else null,
                                        )
                                }
                                .pointerInput(station.uuid) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            beforeFavoriteDrag = favoriteOrder.toList()
                                            draggedFavorite = station.uuid
                                            favoritesListState.layoutInfo.visibleItemsInfo
                                                .firstOrNull { it.key == itemKey }
                                                ?.let {
                                                    favoriteFingerY = it.offset + it.size / 2f
                                                }
                                            haptic.performHapticFeedback(
                                                HapticFeedbackType.LongPress
                                            )
                                        },
                                        onDrag = { change, amount ->
                                            if (draggedFavorite == station.uuid) {
                                                change.consume()
                                                favoriteFingerY += amount.y
                                                moveFavoriteToFinger()
                                            }
                                        },
                                        onDragEnd = {
                                            if (draggedFavorite == station.uuid) {
                                                draggedFavorite = null
                                                persistFavoriteDrag(station.uuid)
                                            }
                                        },
                                        onDragCancel = {
                                            if (draggedFavorite == station.uuid) {
                                                favoriteOrder = beforeFavoriteDrag
                                                draggedFavorite = null
                                            }
                                        },
                                    )
                                }
                        FavoriteStationRow(
                            station = station,
                            health =
                                health[station.uuid]?.status
                                    ?: RadioHealthStatus.UNKNOWN,
                            rowModifier = rowModifier,
                            dragModifier = dragModifier,
                            playEnabled = !desktop,
                            onPlay = { play(station) },
                            onToggleFavorite = { toggleFavorite(station) },
                            onOpenHomepage = { url ->
                                runCatching { app.platform.openUrl(url) }
                            },
                            logoOverride = resolvedLogos[station.uuid],
                            onRequestLogo = { app.radio.requestLogo(station) },
                        )
                    }
                }
            }
            RadioTab.DISCOVER -> {
                if (recents.isNotEmpty()) {
                    item(key = "recentsHeader") {
                        SectionTitle(tr(R.string.radio_recent))
                    }
                    items(recents, key = { "recent:${it.uuid}" }) { station ->
                        RadioStationRow(
                            station = station,
                            health =
                                health[station.uuid]?.status
                                    ?: RadioHealthStatus.UNKNOWN,
                            favorite = favoritesById.containsKey(station.uuid),
                            playEnabled = !desktop,
                            onPlay = { play(station) },
                            onToggleFavorite = { toggleFavorite(station) },
                            onOpenHomepage = { url ->
                                runCatching { app.platform.openUrl(url) }
                            },
                            logoOverride = resolvedLogos[station.uuid],
                            onRequestLogo = { app.radio.requestLogo(station) },
                        )
                    }
                }
                when {
                    topLoading ->
                        item(key = "topLoading") {
                            LoadingRow()
                        }
                    topFailed ->
                        item(key = "topFailed") {
                            RadioNotice(
                                title = tr(R.string.radio_search_failed),
                                onRetry = { topAttempt++ },
                            )
                        }
                    top.isNotEmpty() -> {
                        item(key = "topHeader") {
                            SectionTitle(tr(R.string.radio_top))
                        }
                        items(top, key = { "top:${it.uuid}" }) { station ->
                            RadioStationRow(
                                station = station,
                                health =
                                    health[station.uuid]?.status
                                        ?: RadioHealthStatus.UNKNOWN,
                                favorite = favoritesById.containsKey(station.uuid),
                                playEnabled = !desktop,
                                onPlay = { play(station) },
                                onToggleFavorite = { toggleFavorite(station) },
                                onOpenHomepage = { url ->
                                    runCatching { app.platform.openUrl(url) }
                                },
                                logoOverride = resolvedLogos[station.uuid],
                                onRequestLogo = { app.radio.requestLogo(station) },
                            )
                        }
                    }
                }
                if (recents.isEmpty() &&
                    top.isEmpty() &&
                    !topLoading &&
                    !topFailed &&
                    activeFilters.isEmpty
                ) {
                    item(key = "empty") { RadioEmptyState() }
                }
                if (!topLoading && !topFailed && top.isEmpty() && activeFilters.activeCount > 0) {
                    item(key = "noTopMatches") {
                        Text(
                            tr(R.string.radio_no_results),
                            Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
    if (showFilters) {
        RadioFilterDialog(
            initial = activeFilters,
            loadOptions = { app.radio.filterOptions() },
            onApply = ::applyFilters,
            onDismiss = { showFilters = false },
        )
    }
    if (showAddStation) {
        RadioAddStationDialog(
            onSubmit = { url, name, logo -> app.radio.addCustomStation(url, name, logo) },
            onFinished = { result ->
                showAddStation = false
                app.notices.tryEmit(addMessage(result))
            },
            onDismiss = { showAddStation = false },
        )
    }
    if (showImportStations) {
        RadioImportDialog(
            onSubmit = { text -> app.radio.importStations(text) },
            onFinished = { result ->
                showImportStations = false
                app.notices.tryEmit(
                    tr(
                        R.string.radio_import_summary,
                        result.added,
                        result.skipped,
                        result.errors,
                    )
                )
            },
            onDismiss = { showImportStations = false },
        )
    }
}

@Composable
private fun RadioAddStationDialog(
    onSubmit: suspend (url: String, name: String, logo: String) -> RadioAddStationResult,
    onFinished: (RadioAddStationResult) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var logo by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun message(result: RadioAddStationResult): String =
        tr(
            when (result.status) {
                RadioAddStationStatus.HTTPS_ONLY -> R.string.radio_https_only
                RadioAddStationStatus.INVALID -> R.string.radio_station_invalid
                RadioAddStationStatus.EXISTS -> R.string.radio_station_exists
                RadioAddStationStatus.LIMIT -> R.string.radio_favorite_limit
                RadioAddStationStatus.FAILED -> R.string.radio_station_add_failed
                RadioAddStationStatus.ADDED -> R.string.radio_station_added
            }
        )

    GlassDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(tr(R.string.radio_add_station)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(tr(R.string.radio_add_station_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(tr(R.string.radio_add_station_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = logo,
                    onValueChange = { logo = it },
                    label = { Text(tr(R.string.radio_add_station_logo)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && url.isNotBlank(),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        val result =
                            try {
                                onSubmit(url, name, logo)
                            } catch (exception: CancellationException) {
                                throw exception
                            } catch (_: Exception) {
                                RadioAddStationResult(RadioAddStationStatus.FAILED)
                            }
                        busy = false
                        if (result.status == RadioAddStationStatus.ADDED) onFinished(result)
                        else error = message(result)
                    }
                },
            ) {
                Text(
                    tr(
                        if (busy) R.string.radio_add_station_working
                        else R.string.radio_add_station_confirm
                    )
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(tr(R.string.close)) }
        },
    )
}

@Composable
private fun RadioImportDialog(
    onSubmit: suspend (text: String) -> RadioImportResult,
    onFinished: (RadioImportResult) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    GlassDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(tr(R.string.radio_import_stations)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    tr(R.string.radio_import_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(tr(R.string.radio_import_text)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                    minLines = 6,
                    maxLines = 10,
                    isError = error,
                )
                if (error)
                    Text(
                        tr(R.string.radio_import_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && text.isNotBlank(),
                onClick = {
                    busy = true
                    error = false
                    scope.launch {
                        val result =
                            try {
                                onSubmit(text)
                            } catch (exception: CancellationException) {
                                throw exception
                            } catch (_: Exception) {
                                null
                            }
                        busy = false
                        if (result == null) error = true else onFinished(result)
                    }
                },
            ) {
                Text(
                    tr(
                        if (busy) R.string.radio_import_working
                        else R.string.radio_import_confirm
                    )
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text(tr(R.string.close)) }
        },
    )
}

@Composable
private fun RadioStationRow(
    station: RadioStation,
    health: RadioHealthStatus = RadioHealthStatus.UNKNOWN,
    favorite: Boolean,
    playEnabled: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenHomepage: (String) -> Unit,
    logoOverride: String? = null,
    onRequestLogo: () -> Unit = {},
) {
    LaunchedEffect(station.uuid) { onRequestLogo() }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StationArtwork(logoOverride ?: station.logoUrl, 56.dp, label = station.name)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(
                        station.name,
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = stationSubtitle(station)
                    if (subtitle.isNotEmpty())
                        Text(
                            subtitle,
                            Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LiveBadge()
                    if (station.isTuneIn)
                        Text(
                            tr(R.string.radio_via_source, tr(R.string.radio_source_tunein)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                }
                if (health == RadioHealthStatus.UNHEALTHY)
                    Text(
                        tr(R.string.radio_station_unavailable),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                if (!station.isHttpsPlayable)
                    Text(
                        tr(R.string.radio_https_only),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val homepage = station.homepage.trim()
                if (homepage.startsWith("https://", true) || homepage.startsWith("http://", true))
                    IconButton(onClick = { onOpenHomepage(homepage) }) {
                        Icon(
                            Icons.Rounded.OpenInNew,
                            tr(R.string.radio_open_homepage),
                            Modifier.size(20.dp),
                        )
                    }
                IconToggleButton(checked = favorite, onCheckedChange = { onToggleFavorite() }) {
                    Icon(
                        if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        tr(
                            if (favorite) R.string.radio_favorite_remove
                            else R.string.radio_favorite_add
                        ),
                        tint =
                            if (favorite) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onPlay, enabled = playEnabled) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        tr(R.string.radio_play_station, station.name),
                        tint =
                            if (playEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoriteStationRow(
    station: RadioStation,
    health: RadioHealthStatus = RadioHealthStatus.UNKNOWN,
    rowModifier: Modifier,
    dragModifier: Modifier,
    playEnabled: Boolean,
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenHomepage: (String) -> Unit,
    logoOverride: String? = null,
    onRequestLogo: () -> Unit = {},
) {
    Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            RadioStationRow(
                station = station,
                health = health,
                favorite = true,
                playEnabled = playEnabled,
                onPlay = onPlay,
                onToggleFavorite = onToggleFavorite,
                onOpenHomepage = onOpenHomepage,
                logoOverride = logoOverride,
                onRequestLogo = onRequestLogo,
            )
        }
        Box(dragModifier, contentAlignment = Alignment.Center) {
            Icon(
                Icons.Rounded.DragHandle,
                null,
                Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun stationInitials(label: String): String =
    label.trim()
        .split(Regex("\\s+"))
        .asSequence()
        .filter(String::isNotBlank)
        .take(2)
        .map { it.first().uppercaseChar() }
        .joinToString("")

@Composable
internal fun StationArtwork(
    url: String,
    size: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    label: String = "",
) {
    val initials = stationInitials(label)
    Box(
        modifier.size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (initials.isEmpty()) {
            Icon(
                Icons.Rounded.Radio,
                null,
                Modifier.size(size * 0.45f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                initials,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() },
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        safeArtwork(url)?.let { artwork ->
            AsyncImage(
                model = artwork,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
internal fun LiveBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            tr(R.string.radio_live),
            Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun LoadingRow() {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            tr(R.string.radio_search),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun RadioNotice(
    title: String,
    help: String? = null,
    onRetry: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        if (help != null)
            Text(
                help,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        if (onRetry != null || onDismiss != null)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onRetry != null)
                    TextButton(onClick = onRetry) {
                        Text(tr(R.string.radio_retry))
                    }
                if (onDismiss != null)
                    TextButton(onClick = onDismiss) {
                        Text(tr(R.string.close))
                    }
            }
    }
}

@Composable
private fun RadioEmptyState(
    title: String = tr(R.string.radio_empty_title),
    help: String = tr(R.string.radio_empty_help),
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Rounded.Radio,
            null,
            Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            title,
            Modifier.padding(top = 12.dp),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Text(
            help,
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

internal fun stationSubtitle(station: RadioStation): String {
    val tags =
        station.tags
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(3)
            .joinToString(" · ")
    return listOfNotNull(
        station.countryCode.takeIf { it.isNotBlank() },
        tags.takeIf { it.isNotEmpty() },
        station.codec.takeIf { it.isNotBlank() },
        station.bitrate.takeIf { it > 0 }?.let { "$it kbps" },
    )
        .joinToString(" · ")
}

private fun safeArtwork(url: String): String? =
    url.trim().takeIf {
        it.startsWith("https://", ignoreCase = true) ||
            it.startsWith("data:image/", ignoreCase = true)
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadioFilterBar(
    filters: RadioFilters,
    localFilters: RadioFilters?,
    onOpen: () -> Unit,
    onLocal: () -> Unit,
    onClear: () -> Unit,
) {
    val chips =
        buildList {
            filters.countryCode
                .takeIf { it.isNotBlank() }
                ?.let { add("${tr(R.string.radio_filter_country)}: $it") }
            filters.tag
                .takeIf { it.isNotBlank() }
                ?.let { add("${tr(R.string.radio_filter_genre)}: $it") }
            filters.language
                .takeIf { it.isNotBlank() }
                ?.let { add("${tr(R.string.radio_filter_language)}: $it") }
            filters.codec
                .takeIf { it.isNotBlank() }
                ?.let { add("${tr(R.string.radio_filter_codec)}: $it") }
            if (filters.bitrateMin > 0) {
                add(tr(R.string.radio_filter_bitrate_value, filters.bitrateMin))
            }
        }
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FilterChip(
            selected = filters.activeCount > 0,
            onClick = onOpen,
            label = {
                Text(
                    if (filters.activeCount > 0)
                        tr(R.string.radio_filters_count, filters.activeCount)
                    else tr(R.string.radio_filters)
                )
            },
            leadingIcon = { Icon(Icons.Rounded.FilterList, null, Modifier.size(18.dp)) },
        )
        if (localFilters != null) {
            FilterChip(
                selected = filters == localFilters,
                onClick = onLocal,
                label = { Text(tr(R.string.radio_local)) },
            )
        }
        for (label in chips) {
            FilterChip(selected = true, onClick = onOpen, label = { Text(label) })
        }
        if (!filters.isEmpty) {
            TextButton(onClick = onClear) { Text(tr(R.string.clear)) }
        }
    }
}

private enum class RadioFilterPicker {
    COUNTRY,
    TAG,
    LANGUAGE,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RadioFilterDialog(
    initial: RadioFilters,
    loadOptions: suspend () -> RadioFilterOptions,
    onApply: (RadioFilters) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    var options by remember { mutableStateOf<RadioFilterOptions?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<RadioFilterPicker?>(null) }

    LaunchedEffect(attempt) {
        loading = true
        failed = false
        options =
            try {
                loadOptions()
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                failed = true
                null
            }
        loading = false
    }

    val loaded = options
    if (picker != null && loaded != null) {
        val current = picker
        val pickerOptions =
            when (current) {
                RadioFilterPicker.COUNTRY -> loaded.countries
                RadioFilterPicker.TAG -> loaded.tags
                RadioFilterPicker.LANGUAGE -> loaded.languages
                null -> emptyList()
            }
        val selectedValue =
            when (current) {
                RadioFilterPicker.COUNTRY -> draft.countryCode
                RadioFilterPicker.TAG -> draft.tag
                RadioFilterPicker.LANGUAGE -> draft.language
                null -> ""
            }
        RadioFilterOptionPicker(
            title =
                when (current) {
                    RadioFilterPicker.COUNTRY -> tr(R.string.radio_filter_country)
                    RadioFilterPicker.TAG -> tr(R.string.radio_filter_genre)
                    RadioFilterPicker.LANGUAGE -> tr(R.string.radio_filter_language)
                    null -> ""
                },
            options = pickerOptions,
            selectedValue = selectedValue,
            useCode = current == RadioFilterPicker.COUNTRY,
            onSelect = { value ->
                draft =
                    when (current) {
                        RadioFilterPicker.COUNTRY -> draft.copy(countryCode = value)
                        RadioFilterPicker.TAG -> draft.copy(tag = value)
                        RadioFilterPicker.LANGUAGE -> draft.copy(language = value)
                        null -> draft
                    }
                picker = null
            },
            onDismiss = { picker = null },
        )
        return
    }

    val countryLabel =
        loaded?.countries?.firstOrNull { it.code == draft.countryCode }?.name
            ?: draft.countryCode
    val languageLabel =
        loaded?.languages
            ?.firstOrNull { it.name == draft.language || it.code == draft.language }
            ?.name
            ?: draft.language

    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.radio_filters)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                when {
                    loading -> {
                        Row(
                            Modifier.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                tr(R.string.radio_filter_loading),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    failed ->
                        RadioNotice(
                            title = tr(R.string.radio_filter_failed),
                            onRetry = { attempt++ },
                        )
                    else -> {
                        RadioFilterValueRow(
                            label = tr(R.string.radio_filter_country),
                            value = countryLabel.ifBlank { tr(R.string.radio_filter_any) },
                            onClick = { picker = RadioFilterPicker.COUNTRY },
                        )
                        RadioFilterValueRow(
                            label = tr(R.string.radio_filter_genre),
                            value = draft.tag.ifBlank { tr(R.string.radio_filter_any) },
                            onClick = { picker = RadioFilterPicker.TAG },
                        )
                        RadioFilterValueRow(
                            label = tr(R.string.radio_filter_language),
                            value = languageLabel.ifBlank { tr(R.string.radio_filter_any) },
                            onClick = { picker = RadioFilterPicker.LANGUAGE },
                        )
                    }
                }
                Text(
                    tr(R.string.radio_filter_codec),
                    Modifier.padding(top = 10.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    FilterChip(
                        selected = draft.codec.isBlank(),
                        onClick = { draft = draft.copy(codec = "") },
                        label = { Text(tr(R.string.radio_filter_any)) },
                    )
                    for (codec in RadioFilters.CODECS) {
                        FilterChip(
                            selected = draft.codec.equals(codec, ignoreCase = true),
                            onClick = {
                                draft =
                                    draft.copy(
                                        codec =
                                            if (draft.codec.equals(codec, ignoreCase = true))
                                                ""
                                            else codec
                                    )
                            },
                            label = { Text(codec) },
                        )
                    }
                }
                Text(
                    tr(R.string.radio_filter_bitrate),
                    Modifier.padding(top = 10.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    FilterChip(
                        selected = draft.bitrateMin <= 0,
                        onClick = { draft = draft.copy(bitrateMin = 0) },
                        label = { Text(tr(R.string.radio_filter_any)) },
                    )
                    for (rate in RadioFilters.BITRATES) {
                        FilterChip(
                            selected = draft.bitrateMin == rate,
                            onClick = {
                                draft =
                                    draft.copy(
                                        bitrateMin = if (draft.bitrateMin == rate) 0 else rate
                                    )
                            },
                            label = { Text(tr(R.string.radio_filter_bitrate_value, rate)) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(draft) }) {
                Text(tr(R.string.radio_filter_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = { onApply(RadioFilters()) }) { Text(tr(R.string.clear)) }
        },
    )
}

@Composable
private fun RadioFilterValueRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(
            value,
            Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RadioFilterOptionPicker(
    title: String,
    options: List<RadioFilterOption>,
    selectedValue: String,
    useCode: Boolean,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val filtered =
        remember(options, search) {
            val needle = search.trim()
            if (needle.isEmpty()) options
            else
                options.filter {
                    it.name.contains(needle, ignoreCase = true) ||
                        it.code.contains(needle, ignoreCase = true)
                }
        }
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                MusicSearch(
                    value = search,
                    onChange = { search = it },
                    placeholder = tr(R.string.radio_filter_search),
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    item(key = "any") {
                        RadioFilterOptionRow(
                            label = tr(R.string.radio_filter_any),
                            selected = selectedValue.isBlank(),
                            onClick = { onSelect("") },
                        )
                    }
                    items(filtered, key = { "${it.code}\u0000${it.name}" }) { option ->
                        val value = if (useCode) option.code else option.name
                        RadioFilterOptionRow(
                            label = option.name,
                            selected = selectedValue == value,
                            onClick = { onSelect(value) },
                        )
                    }
                    if (filtered.isEmpty()) {
                        item(key = "none") {
                            Text(
                                tr(R.string.radio_filter_no_options),
                                Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr(R.string.close)) }
        },
    )
}

@Composable
private fun RadioFilterOptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (selected) {
            Icon(
                Icons.Rounded.Check,
                null,
                Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
