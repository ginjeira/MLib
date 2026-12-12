package app.spotygram

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun PodcastScreen(app: SpotygramApp, tab: Int) {
    val shows by app.podcasts.shows.collectAsStateWithLifecycle()
    val continueListening by app.podcasts.continueListening.collectAsStateWithLifecycle()
    val recent by app.podcasts.recent.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var selectedShowId by rememberSaveable { mutableStateOf<String?>(null) }
    var addOpen by rememberSaveable { mutableStateOf(false) }
    var addUrl by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageDetail by remember { mutableStateOf<String?>(null) }
    var messageError by remember { mutableStateOf(false) }
    var confirmRemoveId by remember { mutableStateOf<String?>(null) }
    var reorderMode by rememberSaveable { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var manualRegion by rememberSaveable {
        mutableStateOf(app.prefs.contains("podcast_region"))
    }
    var regionCode by rememberSaveable {
        mutableStateOf(
            app.prefs.getString("podcast_region", null)?.takeIf { it in setOf("PT", "BR", "US", "GB") }
                ?: podcastRegionCode(app.platform.deviceLocale)
        )
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchRequestId by remember { mutableStateOf(0) }
    var searchResults by remember { mutableStateOf<List<PodcastSearchResult>>(emptyList()) }
    var searchLoading by remember { mutableStateOf(false) }
    var searchPerformed by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchErrorDetail by remember { mutableStateOf<String?>(null) }
    var featuredResults by remember { mutableStateOf<List<PodcastSearchResult>>(emptyList()) }
    var featuredLoading by remember { mutableStateOf(false) }
    var featuredRequestId by remember { mutableStateOf(0) }
    var featuredError by remember { mutableStateOf<String?>(null) }
    var featuredErrorDetail by remember { mutableStateOf<String?>(null) }
    var featuredRequested by remember { mutableStateOf(false) }
    var subscribingFeed by remember { mutableStateOf<String?>(null) }
    val selectedShow = selectedShowId?.let { id -> shows.firstOrNull { it.id == id } }
    val showingSearchResults =
        searchQuery.isNotBlank() && (searchLoading || searchPerformed)

    LaunchedEffect(selectedShowId, shows) {
        if (selectedShowId != null && shows.isNotEmpty() && selectedShow == null) {
            selectedShowId = null
        }
    }

    BackHandler(enabled = selectedShowId != null || addOpen || confirmRemoveId != null) {
        when {
            confirmRemoveId != null -> confirmRemoveId = null
            addOpen -> addOpen = false
            selectedShowId != null -> selectedShowId = null
        }
    }

    fun submitFeed() {
        if (busy) return
        if (podcastNormalizeFeedUrl(addUrl) == null) {
            message = tr(R.string.podcast_invalid_url)
            messageDetail = null
            messageError = true
            return
        }
        busy = true
        message = null
        messageDetail = null
        messageError = false
        scope.launch {
            val result =
                try {
                    app.podcasts.subscribe(addUrl)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    PodcastResult.Failure(exception.message.orEmpty())
                }
            busy = false
            when (result) {
                is PodcastResult.Success -> {
                    addUrl = ""
                    addOpen = false
                    message = tr(R.string.podcast_added)
                    messageError = false
                    selectedShowId = result.show.id
                }
                PodcastResult.NotModified -> {
                    addOpen = false
                    message = tr(R.string.podcast_added)
                    messageError = false
                }
                is PodcastResult.Failure -> {
                    message = tr(R.string.podcast_feed_error)
                    messageDetail = result.message.takeIf { it.isNotBlank() }
                    messageError = true
                }
            }
        }
    }

    fun submitSearch(queryOverride: String? = null) {
        val query = (queryOverride ?: searchQuery).trim()
        if (query.isEmpty()) return
        val region = regionCode
        val requestId = searchRequestId + 1
        searchRequestId = requestId
        searchQuery = query
        keyboard?.hide()
        searchLoading = true
        searchPerformed = false
        searchError = null
        searchErrorDetail = null
        scope.launch {
            val outcome =
                try {
                    app.podcastSearch.search(query, region)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    PodcastSearchOutcome.Failure(exception.message.orEmpty())
                }
            if (requestId != searchRequestId) return@launch
            searchLoading = false
            if (regionCode != region) return@launch
            if (searchQuery.isBlank()) {
                searchResults = emptyList()
                searchPerformed = false
                searchError = null
                searchErrorDetail = null
            } else {
                searchPerformed = true
                when (outcome) {
                    is PodcastSearchOutcome.Success -> {
                        searchResults = outcome.results
                        searchError = null
                        searchErrorDetail = null
                    }
                    is PodcastSearchOutcome.Failure -> {
                        searchResults = emptyList()
                        searchError = tr(R.string.podcast_search_error)
                        searchErrorDetail = outcome.message.takeIf { it.isNotBlank() }
                    }
                }
            }
        }
    }

    fun loadFeatured() {
        val region = regionCode
        val requestId = featuredRequestId + 1
        featuredRequestId = requestId
        featuredLoading = true
        featuredError = null
        featuredErrorDetail = null
        scope.launch {
            val outcome =
                try {
                    app.podcastSearch.top(region)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    PodcastSearchOutcome.Failure(exception.message.orEmpty())
                }
            if (requestId != featuredRequestId) return@launch
            featuredLoading = false
            if (regionCode != region) return@launch
            when (outcome) {
                is PodcastSearchOutcome.Success -> {
                    featuredResults = outcome.results
                    featuredError = null
                    featuredErrorDetail = null
                }
                is PodcastSearchOutcome.Failure -> {
                    featuredResults = emptyList()
                    featuredError = tr(R.string.podcast_search_error)
                    featuredErrorDetail = outcome.message.takeIf { it.isNotBlank() }
                }
            }
        }
    }

    fun retryFeatured() {
        if (featuredLoading) return
        featuredRequested = true
        loadFeatured()
    }

    fun selectRegion(code: String) {
        if (code == "AUTO") {
            app.prefs.edit().remove("podcast_region").apply()
            manualRegion = false
            regionCode = podcastRegionCode(app.platform.deviceLocale)
        } else {
            if (regionCode == code && manualRegion) return
            regionCode = code
            app.prefs.edit().putString("podcast_region", code).apply()
            manualRegion = true
        }
        searchResults = emptyList()
        searchPerformed = false
        searchError = null
        searchErrorDetail = null
        featuredResults = emptyList()
        featuredError = null
        featuredErrorDetail = null
        featuredRequested = false
        if (searchQuery.isNotBlank()) submitSearch()
    }

    fun subscribeResult(result: PodcastSearchResult) {
        if (subscribingFeed != null) return
        subscribingFeed = result.feedUrl
        message = null
        messageDetail = null
        messageError = false
        scope.launch {
            val outcome =
                try {
                    app.podcasts.subscribe(result.feedUrl)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    PodcastResult.Failure(exception.message.orEmpty())
                }
            subscribingFeed = null
            when (outcome) {
                is PodcastResult.Success -> {
                    searchResults = emptyList()
                    searchPerformed = false
                    searchError = null
                    searchErrorDetail = null
                    selectedShowId = outcome.show.id
                }
                is PodcastResult.Failure -> {
                    message = tr(R.string.podcast_search_error)
                    messageDetail = outcome.message.takeIf { it.isNotBlank() }
                    messageError = true
                }
                PodcastResult.NotModified -> {
                    message = tr(R.string.podcast_search_error)
                    messageDetail = null
                    messageError = true
                }
            }
        }
    }

    fun playEpisode(show: PodcastShow, episode: PodcastEpisode) {
        scope.launch {
            val error = startPodcastEpisode(app, show, episode)
            if (error != null) {
                message = error
                messageDetail = null
                messageError = true
            }
        }
    }

    fun refreshAll() {
        if (busy) return
        busy = true
        message = tr(R.string.podcast_refreshing)
        messageDetail = null
        messageError = false
        scope.launch {
            try {
                app.podcasts.refreshAll()
            } finally {
                busy = false
                message = null
            }
        }
    }

    fun moveShow(from: Int, to: Int) {
        if (moving) return
        if (from !in shows.indices || to !in shows.indices || from == to) return
        val ids = shows.map { it.id }
        val reordered = ids.toMutableList().apply { add(to, removeAt(from)) }
        if (reordered == ids) return
        moving = true
        message = null
        messageDetail = null
        messageError = false
        scope.launch {
            val saved =
                try {
                    app.podcasts.reorderShows(reordered)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    false
                }
            moving = false
            if (!saved) {
                message = tr(R.string.podcast_reorder_failed)
                messageDetail = null
                messageError = true
            }
        }
    }

    LaunchedEffect(tab, searchQuery.isBlank(), regionCode) {
        if (tab == 2 && !featuredRequested && searchQuery.isBlank()) {
            featuredRequested = true
            loadFeatured()
        }
    }

    LaunchedEffect(tab) {
        if (tab != 1) reorderMode = false
    }

    if (selectedShow != null) {
        PodcastShowPage(
            app = app,
            show = selectedShow,
            onBack = { selectedShowId = null },
            onUnsubscribe = { confirmRemoveId = selectedShow.id },
        )
        PodcastRemoveDialog(
            target = confirmRemoveId?.let { id -> shows.firstOrNull { it.id == id } },
            onDismiss = { confirmRemoveId = null },
            onConfirm = { show ->
                app.podcasts.remove(show.id)
                confirmRemoveId = null
                selectedShowId = null
            },
        )
        return
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
    ) {
        item(key = "header") {
            Column(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            tr(R.string.section_podcasts),
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            tr(R.string.podcast_show_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { addOpen = true }) {
                        Icon(Icons.Rounded.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(R.string.podcast_add_feed))
                    }
                }
            }
        }
        message?.let { status ->
            item(key = "message") {
                PodcastStatus(
                    message = status,
                    detail = messageDetail,
                    error = messageError,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }
        when (tab) {
            0 -> {
                if (continueListening.isNotEmpty()) {
                    item(key = "continueHeader") {
                        PodcastSectionTitle(tr(R.string.podcast_continue))
                    }
                    items(continueListening, key = { "continue:${it.id}" }) { episode ->
                        PodcastContinueCard(
                            episode = episode,
                            show = shows.firstOrNull { it.id == episode.showId },
                            onPlay = { show ->
                                if (show != null) playEpisode(show, episode)
                            },
                        )
                    }
                } else {
                    item(key = "continueEmpty") {
                        PodcastEmptyState(
                            icon = Icons.Rounded.PlayArrow,
                            title = tr(R.string.podcast_no_continue),
                            help = tr(R.string.podcast_feed_hint),
                            action = tr(R.string.podcast_add_feed),
                            onAction = { addOpen = true },
                        )
                    }
                }
                if (recent.isNotEmpty()) {
                    item(key = "recentHeader") {
                        PodcastSectionTitle(tr(R.string.podcast_recent_episodes))
                    }
                    items(recent.take(20), key = { "recent:${it.id}" }) { episode ->
                        PodcastRecentRow(
                            episode = episode,
                            show = shows.firstOrNull { it.id == episode.showId },
                            onPlay = { show ->
                                if (show != null) playEpisode(show, episode)
                            },
                        )
                    }
                } else if (continueListening.isNotEmpty()) {
                    item(key = "recentEmpty") {
                        Text(
                            tr(R.string.podcast_no_episodes),
                            Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            1 -> {
                if (shows.isEmpty()) {
                    item(key = "subscriptionsEmpty") {
                        PodcastEmptyState(
                            icon = Icons.Rounded.LibraryMusic,
                            title = tr(R.string.podcast_no_subscriptions),
                            help = tr(R.string.podcast_feed_hint),
                            action = tr(R.string.podcast_add_feed),
                            onAction = { addOpen = true },
                        )
                    }
                } else {
                    item(key = "subscriptionsHeader") {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PodcastSectionTitle(
                                tr(R.string.podcast_subscriptions),
                                Modifier.weight(1f).padding(start = 8.dp),
                            )
                            if (shows.size > 1) {
                                TextButton(
                                    enabled = !busy && !moving,
                                    onClick = { reorderMode = !reorderMode },
                                ) {
                                    Icon(
                                        if (reorderMode) Icons.Rounded.Check
                                        else Icons.Rounded.SwapVert,
                                        null,
                                        Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        tr(
                                            if (reorderMode) R.string.podcast_reorder_done
                                            else R.string.podcast_reorder
                                        )
                                    )
                                }
                            }
                            TextButton(enabled = !busy, onClick = ::refreshAll) {
                                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr(R.string.podcast_refresh_all))
                            }
                        }
                    }
                    itemsIndexed(shows, key = { _, show -> "show:${show.id}" }) { index, show ->
                        PodcastSubscriptionRow(
                            show = show,
                            onOpen = { selectedShowId = show.id },
                            onRemove = { confirmRemoveId = show.id },
                            reorderMode = reorderMode,
                            canMoveUp = index > 0,
                            canMoveDown = index < shows.lastIndex,
                            moving = moving,
                            onMoveUp = { moveShow(index, index - 1) },
                            onMoveDown = { moveShow(index, index + 1) },
                        )
                    }
                }
            }
            2 -> {
                item(key = "search") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            tr(R.string.podcast_discover),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { value ->
                                    if (value.isBlank() && searchQuery.isNotBlank()) {
                                        searchResults = emptyList()
                                        searchPerformed = false
                                        searchError = null
                                        searchErrorDetail = null
                                        if (featuredResults.isEmpty() && !featuredLoading) {
                                            featuredRequested = false
                                        }
                                    }
                                    searchQuery = value
                                },
                                placeholder = { Text(tr(R.string.podcast_search_hint)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                enabled = !searchLoading && searchQuery.isNotBlank(),
                                onClick = { submitSearch() },
                            ) {
                                Text(tr(R.string.podcast_search_action))
                            }
                        }
                        if (searchLoading)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    tr(R.string.podcast_search_loading),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        searchError?.let { error ->
                            Column {
                                Text(
                                    error,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                                searchErrorDetail?.let { detail ->
                                    Text(
                                        detail,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (
                            searchPerformed &&
                                !searchLoading &&
                                searchError == null &&
                                searchResults.isEmpty()
                        )
                            Text(
                                tr(R.string.podcast_search_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                    }
                }
                item(key = "region") {
                    PodcastRegionChips(
                        selected = regionCode,
                        manual = manualRegion,
                        onSelect = ::selectRegion,
                    )
                }
                if (showingSearchResults) {
                    items(searchResults, key = { "search:${it.collectionId}:${it.feedUrl}" }) { result ->
                        PodcastSearchRow(
                            result = result,
                            subscribing = subscribingFeed == result.feedUrl,
                            enabled = subscribingFeed == null,
                            onSubscribe = { subscribeResult(result) },
                        )
                    }
                } else {
                    item(key = "categories") {
                        PodcastCategoryChips(
                            enabled = !searchLoading,
                            onSelect = { label -> submitSearch(label) },
                        )
                    }
                    item(key = "featuredHeader") {
                        PodcastSectionTitle(
                            "${tr(R.string.podcast_featured)} · ${podcastRegionLabel(regionCode)}"
                        )
                    }
                    when {
                        featuredLoading ->
                            item(key = "featuredLoading") {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator(
                                        Modifier.size(18.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        tr(R.string.podcast_search_loading),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        featuredError != null ->
                            item(key = "featuredError") {
                                Column(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                ) {
                                    PodcastStatus(
                                        message = featuredError,
                                        detail = featuredErrorDetail,
                                        error = true,
                                    )
                                    TextButton(
                                        enabled = !featuredLoading,
                                        onClick = ::retryFeatured,
                                    ) {
                                        Text(tr(R.string.podcast_retry))
                                    }
                                }
                            }
                        featuredResults.isEmpty() ->
                            item(key = "featuredEmpty") {
                                Column(
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        tr(R.string.podcast_featured_empty),
                                        Modifier.padding(vertical = 8.dp),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    TextButton(
                                        enabled = !featuredLoading,
                                        onClick = ::retryFeatured,
                                    ) {
                                        Text(tr(R.string.podcast_retry))
                                    }
                                }
                            }
                        else ->
                            items(featuredResults, key = { "featured:${it.collectionId}:${it.feedUrl}" }) { result ->
                                PodcastSearchRow(
                                    result = result,
                                    subscribing = subscribingFeed == result.feedUrl,
                                    enabled = subscribingFeed == null,
                                    onSubscribe = { subscribeResult(result) },
                                )
                            }
                    }
                }
                item(key = "searchAttribution") {
                    Text(
                        tr(R.string.podcast_search_attribution),
                        Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            else -> {
                item(key = "settings") {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            tr(R.string.podcast_subscriptions),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "${shows.size}",
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        OutlinedButton(enabled = !busy, onClick = ::refreshAll) {
                            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(R.string.podcast_refresh_all))
                        }
                        Text(
                            tr(R.string.podcast_source_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    PodcastRemoveDialog(
        target = confirmRemoveId?.let { id -> shows.firstOrNull { it.id == id } },
        onDismiss = { confirmRemoveId = null },
        onConfirm = { show ->
            app.podcasts.remove(show.id)
            confirmRemoveId = null
            selectedShowId = null
        },
    )

    if (addOpen) {
        GlassDialog(
            onDismissRequest = { if (!busy) addOpen = false },
            title = { Text(tr(R.string.podcast_add_feed)) },
            text = {
                PodcastFeedFields(
                    url = addUrl,
                    onUrlChange = { addUrl = it },
                    busy = busy,
                    message = message,
                    detail = messageDetail,
                    error = messageError,
                    onSubmit = ::submitFeed,
                    showButton = false,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && addUrl.isNotBlank(),
                    onClick = ::submitFeed,
                ) {
                    Text(
                        tr(
                            if (busy) R.string.podcast_subscribing
                            else R.string.podcast_subscribe
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { addOpen = false }) {
                    Text(tr(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun PodcastShowPage(
    app: SpotygramApp,
    show: PodcastShow,
    onBack: () -> Unit,
    onUnsubscribe: () -> Unit,
) {
    val episodes by app.podcasts.episodes(show.id).collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var loading by remember(show.id) { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageDetail by remember { mutableStateOf<String?>(null) }
    var messageError by remember { mutableStateOf(false) }

    LaunchedEffect(show.id) {
        loading = true
        try {
            app.podcasts.loadEpisodes(show.id)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            message = tr(R.string.podcast_feed_error)
            messageDetail = exception.message?.takeIf { it.isNotBlank() }
            messageError = true
        } finally {
            loading = false
        }
    }

    fun refresh() {
        if (busy) return
        busy = true
        message = tr(R.string.podcast_refreshing)
        messageDetail = null
        messageError = false
        scope.launch {
            val result =
                try {
                    app.podcasts.refresh(show)
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    PodcastResult.Failure(exception.message.orEmpty())
                }
            busy = false
            when (result) {
                is PodcastResult.Success -> {
                    message = tr(R.string.done)
                    messageError = false
                }
                PodcastResult.NotModified -> {
                    message = tr(R.string.done)
                    messageError = false
                }
                is PodcastResult.Failure -> {
                    message = tr(R.string.podcast_feed_error)
                    messageDetail = result.message.takeIf { it.isNotBlank() }
                    messageError = true
                }
            }
        }
    }

    fun play(episode: PodcastEpisode) {
        scope.launch {
            val error = startPodcastEpisode(app, show, episode)
            if (error != null) {
                message = error
                messageDetail = null
                messageError = true
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
    ) {
        item(key = "showHeader") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    GlassIconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowBack,
                            tr(R.string.back),
                        )
                    }
                }
                StationArtwork(
                    podcastArtwork(show.imageUrl),
                    168.dp,
                    Modifier.padding(vertical = 12.dp),
                    label = show.title,
                )
                Text(
                    show.title,
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
                if (show.author.isNotBlank())
                    Text(
                        show.author,
                        Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                val description = podcastPlainText(show.description)
                if (description.isNotBlank())
                    Text(
                        description,
                        Modifier.padding(top = 12.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                if (show.lastError.isNotBlank())
                    Text(
                        tr(R.string.podcast_last_error, show.lastError),
                        Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                Row(
                    Modifier.padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(enabled = !busy, onClick = ::refresh) {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(R.string.podcast_refresh))
                    }
                    OutlinedButton(onClick = onUnsubscribe) {
                        Icon(Icons.Rounded.DeleteOutline, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(R.string.podcast_unsubscribe))
                    }
                }
                PodcastStatus(
                    message = message,
                    detail = messageDetail,
                    error = messageError,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        item(key = "episodesHeader") {
            PodcastSectionTitle(tr(R.string.podcast_episodes))
        }
        when {
            loading && episodes.isEmpty() ->
                item(key = "episodesLoading") {
                    Column(
                        Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                        Text(
                            tr(R.string.podcast_loading),
                            Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            episodes.isEmpty() ->
                item(key = "episodesEmpty") {
                    Text(
                        tr(R.string.podcast_no_episodes),
                        Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            else ->
                items(episodes, key = { "episode:${it.id}" }) { episode ->
                    PodcastEpisodeRow(
                        episode = episode,
                        show = show,
                        onPlay = { play(episode) },
                        onTogglePlayed = {
                            app.podcasts.setPlayed(episode.id, !episode.played)
                        },
                    )
                }
        }
    }
}

@Composable
private fun PodcastContinueCard(
    episode: PodcastEpisode,
    show: PodcastShow?,
    onPlay: (PodcastShow?) -> Unit,
) {
    val duration = episode.durationMs.coerceAtLeast(0L)
    val position = episode.positionMs.coerceAtLeast(0L)
    val fraction =
        if (duration > 0L) (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationArtwork(
            podcastArtwork(
                episode.imageUrl.ifBlank { show?.imageUrl.orEmpty() }
            ),
            64.dp,
            label = show?.title ?: episode.title,
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                episode.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (show?.title?.isNotBlank() == true)
                Text(
                    show.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            if (duration > 0L)
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(top = 8.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(2.dp)),
                )
            Text(
                if (duration > 0L)
                    "${formatPodcastTime(position)} / ${formatPodcastTime(duration)}"
                else formatPodcastTime(position),
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onPlay(show) }) {
            Icon(
                Icons.Rounded.PlayArrow,
                tr(
                    if (position > 0L && !episode.played) R.string.podcast_resume
                    else R.string.podcast_play
                ),
            )
        }
    }
}

@Composable
private fun PodcastRecentRow(
    episode: PodcastEpisode,
    show: PodcastShow?,
    onPlay: (PodcastShow?) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationArtwork(
            podcastArtwork(
                episode.imageUrl.ifBlank { show?.imageUrl.orEmpty() }
            ),
            52.dp,
            label = show?.title ?: episode.title,
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                episode.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (show?.title?.isNotBlank() == true)
                Text(
                    show.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            podcastPublishedText(episode.publishedAt)?.let { published ->
                Text(
                    "${tr(R.string.podcast_published)} $published",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = { onPlay(show) }) {
            Icon(Icons.Rounded.PlayArrow, tr(R.string.podcast_play))
        }
    }
}

@Composable
private fun PodcastSubscriptionRow(
    show: PodcastShow,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
    reorderMode: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    moving: Boolean = false,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !reorderMode, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationArtwork(podcastArtwork(show.imageUrl), 56.dp, label = show.title)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                show.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (show.author.isNotBlank())
                Text(
                    show.author,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            if (show.lastError.isNotBlank())
                Text(
                    tr(R.string.podcast_last_error, show.lastError),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        if (reorderMode) {
            IconButton(
                onClick = onMoveUp,
                enabled = canMoveUp && !moving,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Rounded.ArrowUpward, tr(R.string.move_up))
            }
            IconButton(
                onClick = onMoveDown,
                enabled = canMoveDown && !moving,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Rounded.ArrowDownward, tr(R.string.move_down))
            }
        } else {
            IconButton(onClick = onRemove) {
                Icon(Icons.Rounded.DeleteOutline, tr(R.string.podcast_remove))
            }
        }
    }
}

@Composable
private fun PodcastEpisodeRow(
    episode: PodcastEpisode,
    show: PodcastShow,
    onPlay: () -> Unit,
    onTogglePlayed: () -> Unit,
) {
    val duration = episode.durationMs.coerceAtLeast(0L)
    val position = episode.positionMs.coerceAtLeast(0L)
    val fraction =
        if (duration > 0L) (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationArtwork(
            podcastArtwork(
                episode.imageUrl.ifBlank { show.imageUrl }
            ),
            48.dp,
            label = show.title,
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    episode.title,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (episode.played)
                    Icon(
                        Icons.Rounded.Check,
                        tr(R.string.podcast_played),
                        Modifier.padding(start = 6.dp).size(18.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
            }
            val details =
                listOfNotNull(
                    podcastPublishedText(episode.publishedAt)
                        ?.let { "${tr(R.string.podcast_published)} $it" },
                    duration.takeIf { it > 0L }?.let(::formatPodcastTime),
                )
            if (details.isNotEmpty())
                Text(
                    details.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            if (position > 0L && duration > 0L)
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier =
                        Modifier.fillMaxWidth()
                            .padding(top = 6.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                )
        }
        Column {
            IconButton(onClick = onPlay) {
                Icon(
                    Icons.Rounded.PlayArrow,
                    tr(
                        if (position > 0L && !episode.played) R.string.podcast_resume
                        else R.string.podcast_play
                    ),
                )
            }
            IconButton(onClick = onTogglePlayed) {
                Icon(
                    if (episode.played) Icons.Rounded.Replay else Icons.Rounded.Check,
                    tr(
                        if (episode.played) R.string.podcast_mark_unplayed
                        else R.string.podcast_mark_played
                    ),
                )
            }
        }
    }
}

private val podcastRegionStrings =
    listOf(
        "PT" to R.string.podcast_region_portugal,
        "BR" to R.string.podcast_region_brazil,
        "US" to R.string.podcast_region_us,
        "GB" to R.string.podcast_region_uk,
    )

private fun podcastRegionLabel(code: String): String =
    podcastRegionStrings.firstOrNull { it.first == code }?.let { tr(it.second) } ?: code

private val podcastCategoryStrings =
    listOf(
        R.string.podcast_category_news,
        R.string.podcast_category_comedy,
        R.string.podcast_category_technology,
        R.string.podcast_category_sports,
        R.string.podcast_category_culture,
        R.string.podcast_category_history,
        R.string.podcast_category_science,
    )

@Composable
private fun PodcastRegionChips(
    selected: String,
    manual: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            tr(R.string.podcast_region),
            style = MaterialTheme.typography.titleSmall,
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = !manual,
                onClick = { onSelect("AUTO") },
                label = { Text(tr(R.string.podcast_region_auto)) },
            )
            podcastRegionStrings.forEach { (code, id) ->
                FilterChip(
                    selected = manual && selected == code,
                    onClick = { onSelect(code) },
                    label = { Text(tr(id)) },
                )
            }
        }
    }
}

@Composable
private fun PodcastCategoryChips(enabled: Boolean, onSelect: (String) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            tr(R.string.podcast_categories),
            style = MaterialTheme.typography.titleSmall,
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            podcastCategoryStrings.forEach { id ->
                val label = tr(id)
                FilterChip(
                    selected = false,
                    enabled = enabled,
                    onClick = { onSelect(label) },
                    label = { Text(label) },
                )
            }
        }
    }
}

@Composable
private fun PodcastSearchRow(
    result: PodcastSearchResult,
    subscribing: Boolean,
    enabled: Boolean,
    onSubscribe: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationArtwork(podcastArtwork(result.artworkUrl), 56.dp, label = result.name)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                result.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (result.publisher.isNotBlank())
                Text(
                    result.publisher,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            val details =
                listOfNotNull(
                    result.genre.takeIf { it.isNotBlank() },
                    result.episodeCount.takeIf { it > 0 }?.let {
                        "$it ${tr(R.string.podcast_episodes)}"
                    },
                )
            if (details.isNotEmpty())
                Text(
                    details.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
        }
        if (subscribing) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            OutlinedButton(enabled = enabled, onClick = onSubscribe) {
                Text(tr(R.string.podcast_subscribe))
            }
        }
    }
}

@Composable
private fun PodcastFeedFields(
    url: String,
    onUrlChange: (String) -> Unit,
    busy: Boolean,
    message: String?,
    detail: String?,
    error: Boolean,
    onSubmit: () -> Unit,
    showButton: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = url,
            onValueChange = onUrlChange,
            label = { Text(tr(R.string.podcast_feed_url)) },
            placeholder = { Text(tr(R.string.podcast_feed_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        if (showButton)
            Button(
                enabled = !busy && url.isNotBlank(),
                onClick = onSubmit,
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    tr(
                        if (busy) R.string.podcast_subscribing
                        else R.string.podcast_subscribe
                    )
                )
            }
        PodcastStatus(message = message, detail = detail, error = error)
    }
}

@Composable
private fun PodcastStatus(
    message: String?,
    detail: String?,
    error: Boolean,
    modifier: Modifier = Modifier,
) {
    if (message == null && detail == null) return
    Column(modifier) {
        message?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (error) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary,
            )
        }
        detail?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PodcastSectionTitle(text: String, modifier: Modifier = Modifier.fillMaxWidth()) {
    Text(
        text,
        modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun PodcastEmptyState(
    icon: ImageVector,
    title: String,
    help: String,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            icon,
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
        if (action != null && onAction != null)
            TextButton(onClick = onAction, modifier = Modifier.padding(top = 8.dp)) {
                Text(action)
            }
    }
}

@Composable
private fun PodcastRemoveDialog(
    target: PodcastShow?,
    onDismiss: () -> Unit,
    onConfirm: (PodcastShow) -> Unit,
) {
    if (target == null) return
    GlassDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.podcast_unsubscribe)) },
        text = { Text(tr(R.string.podcast_unsubscribe_confirm)) },
        confirmButton = {
            TextButton(onClick = { onConfirm(target) }) {
                Text(tr(R.string.podcast_remove))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) }
        },
    )
}

private suspend fun startPodcastEpisode(
    app: SpotygramApp,
    show: PodcastShow,
    episode: PodcastEpisode,
): String? {
    if (!podcastAudioPlayable(episode)) return tr(R.string.podcast_https_only)
    val started =
        try {
            app.playPodcastEpisode(
                show,
                episode,
                startPositionMs = if (episode.played) 0L else episode.positionMs,
            )
        } catch (exception: CancellationException) {
            throw exception
        } catch (_: Exception) {
            false
        }
    return if (started) null else tr(R.string.playback_failed)
}

private fun podcastPublishedText(publishedAt: Long): String? =
    if (publishedAt > 0L)
        DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault())
            .format(Date(publishedAt))
    else null

private fun podcastPlainText(raw: String): String =
    raw.replace(Regex("<[^>]*>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace(Regex("\\s+"), " ")
        .trim()
