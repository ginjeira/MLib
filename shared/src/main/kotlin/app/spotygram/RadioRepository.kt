package app.spotygram

import java.net.URI
import java.util.LinkedHashMap
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Thrown when every Radio Browser mirror fails to answer a search. */
class RadioSearchException : Exception("radio search failed")

/** Outcome of a play request, so the UI can distinguish unavailable from HTTPS-only/failed. */
enum class RadioPlayResult {
    STARTED,
    UNAVAILABLE,
    HTTPS_ONLY,
    FAILED,
}

enum class RadioAddStationStatus {
    ADDED,
    EXISTS,
    INVALID,
    HTTPS_ONLY,
    LIMIT,
    FAILED,
}

/** Outcome of adding a manual radio fallback stream from the sources UI. */
enum class RadioFallbackAddResult {
    ADDED,
    INVALID,
    HTTPS_ONLY,
    DUPLICATE,
    LIMIT,
    FAILED,
}

data class RadioAddStationResult(
    val status: RadioAddStationStatus,
    val station: RadioStation? = null,
    val health: RadioHealth? = null,
)

data class RadioImportResult(
    val added: Int = 0,
    val skipped: Int = 0,
    val errors: Int = 0,
)

/**
 * Radio favorites, recents and top stations.
 *
 * Network work always runs on [Dispatchers.IO]. Only HTTPS resolved streams are stored as
 * favorites/recents or handed to the player; HTTP-only stations can still appear in the
 * transient top/search lists and are rejected by [playAndRecord].
 */
class RadioRepository(
    private val store: RadioStore,
    private val client: RadioBrowserClient,
    private val tuneIn: RadioTuneInClient = RadioTuneInClient(),
    private val tuneInEnabled: () -> Boolean = { true },
    private val scope: CoroutineScope,
    private val playRadio: suspend (RadioStation) -> Boolean,
    private val onLastRadio: (String) -> Unit = {},
    private val artworkLookup: RadioArtworkLookup = RadioArtworkLookup(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val probe: RadioProbe = RadioProbe(),
    private val healthStore: RadioHealthStore = RadioHealthStore(),
    private val customStore: RadioCustomStationStore? = null,
    private val filterStore: RadioFilterStore? = null,
    initialFilters: RadioFilters = RadioFilters(),
    private val logoStore: RadioLogoStore? = null,
    private val logoResolver: RadioLogoResolver? = null,
    private val endpointStore: RadioEndpointStore = RadioEndpointStore(),
    private val diagnosticsStore: RadioDiagnosticsStore = RadioDiagnosticsStore(),
    private val autoValidateEndpoints: Boolean = true,
    private val onSongDiscovered:
        (
            stationUuid: String,
            stationName: String,
            artist: String,
            title: String,
            discoveredAt: Long,
        ) -> Unit = { _, _, _, _, _ -> },
) {
    constructor(app: SpotygramApp) : this(
        store = RadioStore(app.getSharedPreferences(RADIO_PREFERENCES)),
        client = RadioBrowserClient(),
        tuneInEnabled = {
            app.getSharedPreferences(RADIO_PREFERENCES)
                .getBoolean(RADIO_TUNEIN_ENABLED_KEY, true)
        },
        scope = app.scope,
        playRadio = { station -> app.playRadio(station) },
        onLastRadio = { uuid -> app.recordLastRadio(uuid) },
        healthStore = RadioHealthStore(app.getSharedPreferences(RADIO_PREFERENCES)),
        customStore = RadioCustomStationStore(app.getSharedPreferences(RADIO_PREFERENCES)),
        filterStore = RadioFilterStore(app.getSharedPreferences(RADIO_PREFERENCES)),
        initialFilters = RadioFilterStore(app.getSharedPreferences(RADIO_PREFERENCES)).initialFilters(),
        logoStore = RadioLogoStore(app.getSharedPreferences(RADIO_PREFERENCES)),
        endpointStore = RadioEndpointStore(app.getSharedPreferences(RADIO_PREFERENCES)),
        diagnosticsStore = RadioDiagnosticsStore(app.getSharedPreferences(RADIO_PREFERENCES)),
        onSongDiscovered = { stationUuid, stationName, artist, title, discoveredAt ->
            app.radioHistory.record(
                stationUuid,
                stationName,
                artist,
                title,
                discoveredAt,
            )
        },
    )

    private val effectiveLogoResolver: RadioLogoResolver? =
        logoResolver ?: logoStore?.let { DefaultRadioLogoResolver(store = it) }
    private val logoLock = Any()
    private val logosInFlight = mutableSetOf<String>()

    private val indexLock = Any()
    private val index = LinkedHashMap<String, RadioStation>()

    private val _favorites = MutableStateFlow(store.favorites())
    val favorites: StateFlow<List<RadioStation>> = _favorites.asStateFlow()

    private val _recents = MutableStateFlow(store.recents())
    val recents: StateFlow<List<RadioStation>> = _recents.asStateFlow()

    private val _custom = MutableStateFlow(customStore?.stations().orEmpty())
    val customStations: StateFlow<List<RadioStation>> = _custom.asStateFlow()

    private val _top = MutableStateFlow<List<RadioStation>>(emptyList())
    val top: StateFlow<List<RadioStation>> = _top.asStateFlow()

    private val _activeFilters = MutableStateFlow(initialFilters)
    val activeFilters: StateFlow<RadioFilters> = _activeFilters.asStateFlow()

    private val _health = MutableStateFlow(seedHealth())
    val health: StateFlow<Map<String, RadioHealth>> = _health.asStateFlow()

    private val _endpoints = MutableStateFlow(endpointStore.all())
    val endpoints: StateFlow<Map<String, List<RadioEndpoint>>> = _endpoints.asStateFlow()

    private val _diagnostics = MutableStateFlow(diagnosticsStore.all())
    val diagnostics: StateFlow<List<RadioDiagnosticEvent>> = _diagnostics.asStateFlow()

    private val diagnosticsLock = Any()
    private val endpointPublishLock = Any()
    private val endpointRefreshLock = Any()
    private val endpointRefreshesInFlight = mutableMapOf<String, EndpointRefreshInFlight>()

    private data class EndpointRefreshInFlight(
        val done: CompletableDeferred<Unit>,
        val forced: Boolean,
    )

    private val topCacheLock = Any()
    private val topCache = LinkedHashMap<String, TopCacheEntry>()
    internal var topCacheTtlMillis: Long = TOP_CACHE_TTL_MILLIS

    private data class TopCacheEntry(
        val stations: List<RadioStation>,
        val storedAtMillis: Long,
    )

    private val filterOptionsLock = Any()
    private var filterOptionsCache: RadioFilterOptions? = null
    private var filterOptionsCachedAtMillis = 0L
    internal var filterOptionsTtlMillis: Long = RadioFilters.OPTIONS_TTL_MILLIS

    private val _nowPlaying = MutableStateFlow(RadioNowPlaying())
    val nowPlaying: StateFlow<RadioNowPlaying> = _nowPlaying.asStateFlow()
    private var artworkJob: Job? = null

    init {
        logoStore?.loadIntoRegistry()
        requestLogos(_favorites.value.take(30))
    }

    /** Best-effort background logo resolution; never blocks playback or the caller. */
    fun requestLogo(station: RadioStation) {
        val id = station.uuid.trim()
        val resolver = effectiveLogoResolver ?: return
        if (id.isEmpty() || RadioLogoRegistry.get(id) != null) return
        synchronized(logoLock) { if (!logosInFlight.add(id)) return }
        scope.launch(Dispatchers.IO) {
            try {
                resolver.resolve(station)?.let { RadioLogoRegistry.put(id, it) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // logo resolution is best-effort
            } finally {
                synchronized(logoLock) { logosInFlight.remove(id) }
            }
        }
    }

    fun requestLogos(stations: List<RadioStation>) {
        stations.asSequence()
            .filter { it.uuid.isNotBlank() }
            .distinctBy { it.uuid }
            .take(64)
            .forEach(::requestLogo)
    }

    /** Sets the filters used by default [search] and [refreshTop] calls. */
    fun setActiveFilters(filters: RadioFilters) {
        if (_activeFilters.value == filters) return
        _activeFilters.value = filters
        filterStore?.save(filters)
    }

    /** Filters derived from the device locale for the "Near me"/"Local" shortcut. */
    fun localFilters(): RadioFilters = RadioLocaleDefaults.from().toFilters()

    /** Stored fallback endpoints for [uuid], oldest-to-newest discovery order. */
    fun fallbackEndpoints(uuid: String): List<RadioEndpoint> = endpointStore.fallbacks(uuid)

    /** Reloads the published endpoint snapshot from the sidecar store. */
    fun refreshEndpoints() {
        publishEndpoints()
    }

    /**
     * Adds a manual HTTPS fallback for [stationUuid]. It never changes the station identity,
     * primary URL or favourites, and existing fallbacks are preserved up to the store cap.
     */
    fun addRadioFallback(
        stationUuid: String,
        primaryUrl: String,
        rawUrl: String,
    ): RadioFallbackAddResult {
        val id = stationUuid.trim()
        if (id.isEmpty()) return RadioFallbackAddResult.INVALID
        val raw = rawUrl.trim()
        if (raw.isEmpty()) return RadioFallbackAddResult.INVALID
        if (!raw.startsWith("https://", ignoreCase = true)) {
            return RadioFallbackAddResult.HTTPS_ONLY
        }
        val normalized = normalizeRadioEndpointUrl(raw) ?: return RadioFallbackAddResult.INVALID
        val primaryNormalized = normalizeRadioEndpointUrl(primaryUrl)
        val existing = endpointStore.fallbacks(id)
        if (normalized == primaryNormalized ||
            existing.any { radioEndpointCanonicalUrl(it.url) == normalized }
        ) {
            return RadioFallbackAddResult.DUPLICATE
        }
        if (existing.size >= RADIO_MAX_FALLBACK_ENDPOINTS) {
            return RadioFallbackAddResult.LIMIT
        }
        val added = runCatching {
            mutateEndpoints {
                endpointStore.addManualFallback(id, primaryUrl, normalized, nowMillis())
            }
        }
            .getOrDefault(false)
        if (!added) {
            val after = endpointStore.fallbacks(id)
            return when {
                after.any { radioEndpointCanonicalUrl(it.url) == normalized } ->
                    RadioFallbackAddResult.DUPLICATE
                after.size >= RADIO_MAX_FALLBACK_ENDPOINTS -> RadioFallbackAddResult.LIMIT
                else -> RadioFallbackAddResult.FAILED
            }
        }
        return RadioFallbackAddResult.ADDED
    }

    /** Removes one stored fallback for [stationUuid] and publishes the updated snapshot. */
    fun removeRadioFallback(stationUuid: String, url: String): Boolean {
        val id = stationUuid.trim()
        if (id.isEmpty()) return false
        return runCatching {
            mutateEndpoints { endpointStore.removeFallback(id, url) }
        }
            .getOrDefault(false)
    }

    /**
     * Marks a stored fallback endpoint for [stationUuid] as UNHEALTHY after a fatal playback
     * error. The primary URL is not part of the endpoint sidecar, so marking it is a no-op
     * and the primary health flow is untouched.
     */
    fun markRadioEndpointFailed(
        stationUuid: String,
        failedUrl: String,
        reason: String? = null,
    ): Boolean {
        val id = stationUuid.trim()
        if (id.isEmpty()) return false
        val url = failedUrl.trim()
        if (url.isEmpty()) return false
        val normalizedReason = reason?.trim()?.takeIf { it.isNotEmpty() }
        return runCatching {
            mutateEndpoints {
                endpointStore.updateEndpointStatus(
                    id,
                    url,
                    RadioHealthStatus.UNHEALTHY,
                    nowMillis(),
                    latencyMs = null,
                    reason = normalizedReason,
                )
            }
        }
            .getOrDefault(false)
    }

    /** Publishes any discovered [station] candidate URLs into the endpoint sidecar. */
    fun syncRadioCandidates(station: RadioStation) {
        syncEndpointCandidates(station)
    }

    fun recordDiagnostic(
        stationUuid: String,
        stationName: String,
        url: String,
        event: String,
        detail: String? = null,
        errorCode: String? = null,
    ) {
        recordRadioDiagnostic(
            RadioDiagnosticEvent(
                timestampMillis = nowMillis(),
                stationUuid = stationUuid,
                stationName = stationName,
                url = url,
                event = event,
                detail = detail,
                errorCode = errorCode,
            )
        )
    }

    fun recordRadioDiagnostic(event: RadioDiagnosticEvent) {
        val sanitized = sanitizeDiagnosticEvent(event) ?: return
        synchronized(diagnosticsLock) {
            if (diagnosticsStore.append(sanitized)) {
                _diagnostics.value = diagnosticsStore.all()
            }
        }
    }

    fun clearRadioDiagnostics() {
        synchronized(diagnosticsLock) {
            diagnosticsStore.clear()
            _diagnostics.value = emptyList()
        }
    }

    private fun sanitizeDiagnosticEvent(event: RadioDiagnosticEvent): RadioDiagnosticEvent? {
        val eventCode =
            event.event
                .trim()
                .filter { it.code in 0x21..0x7E }
                .take(MAX_DIAGNOSTIC_EVENT_CHARS)
        if (eventCode.isEmpty()) return null
        return event.copy(
            stationUuid = sanitizeDiagnosticText(event.stationUuid, MAX_DIAGNOSTIC_UUID_CHARS),
            stationName = sanitizeDiagnosticText(event.stationName, MAX_DIAGNOSTIC_NAME_CHARS),
            url = sanitizeDiagnosticText(event.url, MAX_DIAGNOSTIC_URL_CHARS),
            event = eventCode,
            detail = sanitizeDiagnosticOptional(event.detail, MAX_DIAGNOSTIC_DETAIL_CHARS),
            errorCode = sanitizeDiagnosticOptional(event.errorCode, MAX_DIAGNOSTIC_ERROR_CODE_CHARS),
        )
    }

    private fun sanitizeDiagnosticText(raw: String, maxChars: Int): String =
        raw.trim()
            .trim('\uFEFF')
            .filterNot(Char::isISOControl)
            .trim()
            .take(maxChars)

    private fun sanitizeDiagnosticOptional(raw: String?, maxChars: Int): String? =
        raw?.let { sanitizeDiagnosticText(it, maxChars) }?.takeIf { it.isNotEmpty() }

    /**
     * Validates stored fallback endpoints for [station] with [probe] on IO, honouring the
     * healthy (24 h) and failure (15 min) TTLs unless [force] is true. Concurrent calls for
     * the same station coalesce onto the in-flight validation. This never touches primary
     * playback or the existing [health] flow.
     */
    suspend fun refreshRadioEndpoints(
        station: RadioStation,
        force: Boolean = false,
    ): List<RadioEndpoint> =
        withContext(Dispatchers.IO) {
            val id = station.uuid.trim()
            if (id.isEmpty()) return@withContext emptyList()
            while (true) {
                var pending: CompletableDeferred<Unit>? = null
                var coalescedForced = false
                val owned: EndpointRefreshInFlight? =
                    synchronized(endpointRefreshLock) {
                        val inFlight = endpointRefreshesInFlight[id]
                        if (inFlight != null) {
                            pending = inFlight.done
                            coalescedForced = inFlight.forced
                            null
                        } else {
                            val created =
                                EndpointRefreshInFlight(
                                    done = CompletableDeferred(),
                                    forced = force,
                                )
                            endpointRefreshesInFlight[id] = created
                            created
                        }
                    }
                if (owned == null) {
                    try {
                        pending?.await()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        // Another refresh failed; report the current snapshot.
                    }
                    if (!force || coalescedForced) return@withContext endpointStore.fallbacks(id)
                    // A non-forced refresh was in flight when force was requested; start the
                    // forced refresh now (unless a forced one raced in, handled by the loop).
                    continue
                }
                try {
                    val fallbacks =
                        endpointStore.fallbacks(id)
                            .take(RadioEndpointStore.MAX_FALLBACKS_PER_STATION)
                    for (endpoint in fallbacks) {
                        val now = nowMillis()
                        if (!owned.forced && isEndpointFresh(endpoint, now)) continue
                        val normalized = normalizeRadioEndpointUrl(endpoint.url)
                        if (normalized == null) {
                            val checkedAt = nowMillis()
                            if (
                                mutateEndpoints {
                                    endpointStore.updateEndpointStatus(
                                        id,
                                        endpoint.url,
                                        RadioHealthStatus.UNHEALTHY,
                                        checkedAt,
                                        latencyMs = null,
                                        reason = RadioProbe.REASON_HTTPS,
                                    )
                                }
                            ) {
                                recordDiagnostic(
                                    stationUuid = id,
                                    stationName = station.name,
                                    url = endpoint.url,
                                    event = RadioDiagnosticEvent.PROBE_FAILED,
                                    errorCode = RadioProbe.REASON_HTTPS,
                                )
                            }
                            continue
                        }
                        val startedNanos = System.nanoTime()
                        val health =
                            try {
                                probe.probe(normalized)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                RadioHealth(
                                    status = RadioHealthStatus.UNHEALTHY,
                                    url = normalized,
                                    checkedAtMillis = nowMillis(),
                                    reason = RadioProbe.REASON_UNAVAILABLE,
                                )
                            }
                        val latencyMs =
                            ((System.nanoTime() - startedNanos) / 1_000_000L)
                                .coerceAtLeast(0L)
                        val checkedAt = nowMillis()
                        val reason = health.reason.trim().takeIf { it.isNotEmpty() }
                        if (
                            mutateEndpoints {
                                endpointStore.updateEndpointStatus(
                                    id,
                                    endpoint.url,
                                    health.status,
                                    checkedAt,
                                    latencyMs = latencyMs,
                                    reason = reason,
                                )
                            }
                        ) {
                            recordDiagnostic(
                                stationUuid = id,
                                stationName = station.name,
                                url = endpoint.url,
                                event =
                                    if (health.status == RadioHealthStatus.HEALTHY) {
                                        RadioDiagnosticEvent.PROBE_OK
                                    } else {
                                        RadioDiagnosticEvent.PROBE_FAILED
                                    },
                                errorCode =
                                    if (health.status == RadioHealthStatus.HEALTHY) null
                                    else reason,
                            )
                        }
                    }
                    return@withContext endpointStore.fallbacks(id)
                } finally {
                    synchronized(endpointRefreshLock) {
                        if (endpointRefreshesInFlight[id] === owned) {
                            endpointRefreshesInFlight.remove(id)
                        }
                    }
                    owned.done.complete(Unit)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            emptyList()
        }

    /**
     * Chooses the next playable endpoint for [station] after [failedUrl] using the stored
     * sidecar fallbacks. The returned copy keeps the same identity/source and never points
     * at an HTTP URL, a TuneIn placeholder or the failed URL.
     */
    suspend fun nextPlaybackEndpoint(
        station: RadioStation,
        failedUrl: String,
    ): RadioStation? =
        withContext(Dispatchers.IO) {
            val id = station.uuid.trim()
            val fallbacks = if (id.isEmpty()) emptyList() else endpointStore.fallbacks(id)
            val chosen =
                chooseNextRadioEndpoint(
                    primaryUrl = station.urlResolved,
                    fallbacks = fallbacks,
                    failedUrl = failedUrl,
                    nowMillis = nowMillis(),
                    primaryOrigin = radioEndpointOriginFor(station),
                ) ?: return@withContext null
            val chosenUrl = chosen.url.trim()
            if (!chosenUrl.startsWith("https://", ignoreCase = true) ||
                isTuneInResolveEndpoint(chosenUrl)
            ) {
                return@withContext null
            }
            val chosenHls = chosen.hls || isRadioHlsUrl(chosenUrl)
            recordDiagnostic(
                stationUuid = id,
                stationName = station.name,
                url = chosenUrl,
                event = RadioDiagnosticEvent.FAILOVER_SELECTED,
                detail = chosen.origin.takeIf { it.isNotBlank() },
            )
            station.copy(urlResolved = chosenUrl, hls = chosenHls)
        }

    private fun isEndpointFresh(endpoint: RadioEndpoint, now: Long): Boolean {
        val age = now - endpoint.checkedAtMillis
        if (age < 0L) return false
        return when (endpoint.status) {
            RadioHealthStatus.HEALTHY -> age < RadioEndpointStore.HEALTHY_TTL_MILLIS
            RadioHealthStatus.UNHEALTHY -> age < RadioEndpointStore.FAILURE_TTL_MILLIS
            RadioHealthStatus.UNKNOWN -> false
        }
    }

    private fun publishEndpoints() {
        synchronized(endpointPublishLock) { publishEndpointsLocked() }
    }

    private fun publishEndpointsLocked() {
        val snapshot = endpointStore.all()
        if (_endpoints.value != snapshot) _endpoints.value = snapshot
    }

    private fun mutateEndpoints(mutation: () -> Boolean): Boolean =
        synchronized(endpointPublishLock) {
            val changed = mutation()
            if (changed) publishEndpointsLocked()
            changed
        }

    private fun syncEndpointCandidates(station: RadioStation) {
        val id = station.uuid.trim()
        if (id.isEmpty()) return
        val origin = radioEndpointOriginFor(station)
        val candidates =
            station.additionalUrls.map { url -> RadioEndpointCandidate(url, origin) }
        mutateEndpoints {
            endpointStore.syncDiscoveredCandidates(
                id,
                station.urlResolved,
                candidates,
                nowMillis(),
            )
        }
    }

    /** Best-effort background fallback validation; never probes when no fallback is stored. */
    private fun scheduleEndpointRefresh(station: RadioStation) {
        if (!autoValidateEndpoints) return
        val id = station.uuid.trim()
        if (id.isEmpty()) return
        if (endpointStore.fallbacks(id).isEmpty()) return
        scope.launch(Dispatchers.IO) {
            try {
                refreshRadioEndpoints(station, force = false)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Endpoint validation is advisory.
            }
        }
    }

    /**
     * Health status honouring the [RadioHealthStore] success/failure TTLs and the resolved
     * URL. An expired or URL-changed entry is unknown and will be re-probed on the next play.
     */
    fun healthStatus(station: RadioStation): RadioHealthStatus =
        healthStore.status(station.healthKey(), station.urlResolved)

    /**
     * Countries, tags and languages for the filter picker. Cached in memory for
     * [filterOptionsTtlMillis]; a failed load is not cached and surfaces as
     * [RadioSearchException] so the UI can retry.
     */
    suspend fun filterOptions(force: Boolean = false): RadioFilterOptions =
        withContext(Dispatchers.IO) {
            val now = nowMillis()
            synchronized(filterOptionsLock) {
                val cached = filterOptionsCache
                if (!force &&
                    cached != null &&
                    now >= filterOptionsCachedAtMillis &&
                    now - filterOptionsCachedAtMillis < filterOptionsTtlMillis
                ) {
                    return@withContext cached
                }
            }
            val loaded = client.filterOptionsOrNull() ?: throw RadioSearchException()
            synchronized(filterOptionsLock) {
                filterOptionsCache = loaded
                filterOptionsCachedAtMillis = now
            }
            loaded
        }

    /** Searches using the active filters; results are indexed for [station]. */
    suspend fun search(query: String, limit: Int = 50): List<RadioStation> =
        search(query, _activeFilters.value, limit)

    /** Searches with explicit [filters]; results are indexed for [station]. */
    suspend fun search(
        query: String,
        filters: RadioFilters,
        limit: Int = 50,
    ): List<RadioStation> =
        withContext(Dispatchers.IO) {
            val text = query.trim()
            val browserDeferred =
                async {
                    client.searchOrNull(
                        RadioSearch(
                            name = query,
                            tag = filters.tag,
                            countryCode = filters.countryCode,
                            language = filters.language,
                            codec = filters.codec,
                            bitrateMin = filters.bitrateMin,
                            limit = limit,
                        )
                    )
                }
            val tuneInDeferred =
                if (text.isNotEmpty() && tuneInEnabled()) {
                    async {
                        try {
                            tuneIn.search(text, limit)
                        } catch (exception: kotlinx.coroutines.CancellationException) {
                            throw exception
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                } else {
                    null
                }
            val browser = browserDeferred.await()
            val tuneInResults = tuneInDeferred?.await().orEmpty()
            if (browser == null && tuneInResults.isEmpty()) throw RadioSearchException()
            val merged =
                mergeRadioStationSources(
                    browser = browser.orEmpty(),
                    tuneIn = tuneInResults,
                    limit = limit,
                )
            val ordered = orderByKnownHealth(merged)
            indexStations(ordered)
            publishKnownHealth(ordered)
            ordered
        }

    /** Refreshes the cached top list using the active filters. */
    suspend fun refreshTop(limit: Int = 50): List<RadioStation> =
        refreshTop(_activeFilters.value, limit)

    /**
     * Refreshes the top list for [filters]. Results are cached per filter key (bounded);
     * a cache hit avoids another API request and still updates [top].
     */
    suspend fun refreshTop(
        filters: RadioFilters,
        limit: Int = 50,
    ): List<RadioStation> =
        withContext(Dispatchers.IO) {
            val key = topCacheKey(filters, limit)
            val now = nowMillis()
            val cached = synchronized(topCacheLock) { topCache[key] }
            if (cached != null &&
                now >= cached.storedAtMillis &&
                now - cached.storedAtMillis < topCacheTtlMillis
            ) {
                val ordered = orderByKnownHealth(cached.stations)
                _top.value = ordered
                indexStations(ordered)
                publishKnownHealth(ordered)
                return@withContext ordered
            }
            val stations = client.topOrNull(filters, limit) ?: throw RadioSearchException()
            val ordered = orderByKnownHealth(stations)
            synchronized(topCacheLock) {
                topCache.remove(key)
                topCache[key] = TopCacheEntry(ordered, now)
                while (topCache.size > TOP_CACHE_LIMIT) {
                    val oldest = topCache.keys.firstOrNull() ?: break
                    topCache.remove(oldest)
                }
            }
            _top.value = ordered
            indexStations(ordered)
            publishKnownHealth(ordered)
            ordered
        }

    private fun topCacheKey(filters: RadioFilters, limit: Int): String =
        "${filters.cacheKey}#$limit"

    /** Moves a favourite by index and publishes the persisted order. */
    fun reorderFavorites(fromIndex: Int, toIndex: Int): Boolean {
        if (!store.reorderFavorites(fromIndex, toIndex)) return false
        _favorites.value = store.favorites()
        return true
    }

    /** Looks up a station from favorites, recents, top or the bounded search index. */
    fun station(uuid: String): RadioStation? {
        val id = uuid.trim()
        if (id.isEmpty()) return null
        _favorites.value.firstOrNull { it.uuid == id }?.let { return it }
        _recents.value.firstOrNull { it.uuid == id }?.let { return it }
        _custom.value.firstOrNull { it.uuid == id }?.let { return it }
        _top.value.firstOrNull { it.uuid == id }?.let { return it }
        return synchronized(indexLock) { index[id] }
    }

    /** Distinct cached stations (favorites, recents, custom, top) for the phone/AA cache. */
    fun cachedStations(): List<RadioStation> {
        val seen = LinkedHashMap<String, RadioStation>()
        for (station in _favorites.value + _recents.value + _custom.value + _top.value) {
            if (station.uuid.isNotBlank()) seen.putIfAbsent(station.uuid, station)
        }
        return seen.values.toList()
    }

    /**
     * Resolves a playable HTTPS station. An already-HTTPS station whose URL is not a TuneIn
     * resolver placeholder is returned directly; otherwise the station is re-resolved by
     * UUID and cached snapshots are refreshed. When the API is unavailable the last cached
     * HTTPS URL is used. Failures never remove a favorite.
     *
     * When TuneIn is disabled ([tuneInEnabled] is false), no TuneIn resolution request is
     * made: an already cached direct URL may still play, otherwise the station is unavailable.
     */
    suspend fun resolveForPlayback(station: RadioStation): RadioStation? =
        withContext(Dispatchers.IO) {
            resolveForPlaybackBlocking(station)?.also { candidate ->
                scheduleEndpointRefresh(candidate)
            }
        }

    /**
     * Resolves [station], probes its health on IO (honouring the TTL cache) and re-resolves
     * once after a failed probe, but never starts playback. The probe is advisory: a failed
     * probe never blocks playback. Callers that own the player (Android Auto) use the
     * returned station to build media items; [playAndRecordResult] uses the same path before
     * starting.
     */
    suspend fun resolvePlayable(
        station: RadioStation,
        forceProbe: Boolean = false,
    ): RadioStation? =
        withContext(Dispatchers.IO) {
            resolvePlayback(station, forceProbe).station?.also { candidate ->
                scheduleEndpointRefresh(candidate)
            }
        }

    /**
     * Resolves [station], probes its health on IO (honouring the TTL cache), and starts it.
     * A failed probe first re-resolves the station by UUID once, updates the cached URL and
     * re-probes, but the failed probe never blocks playback. [forceProbe] bypasses the cache
     * for an explicit user retry.
     */
    suspend fun playAndRecordResult(
        station: RadioStation,
        forceProbe: Boolean = false,
    ): RadioPlayResult =
        withContext(Dispatchers.IO) {
            val resolved = resolvePlayback(station, forceProbe)
            val candidate =
                resolved.station ?: return@withContext resolved.failure ?: RadioPlayResult.FAILED
            // The callback marshals to the player's main thread; never call
            // Player.playExternal directly from this IO block.
            if (!playRadio(candidate)) return@withContext RadioPlayResult.FAILED
            recordPlayed(candidate)
            RadioPlayResult.STARTED
        }

    private data class ResolvedPlayback(
        val station: RadioStation? = null,
        val failure: RadioPlayResult? = null,
    )

    /**
     * Resolves and probes a station. The probe is advisory and a failed probe never blocks
     * playback: it only updates health and triggers one re-resolution to refresh a stale URL.
     * Resolution itself still enforces a direct HTTPS (non-placeholder) URL.
     */
    private fun resolvePlayback(
        station: RadioStation,
        forceProbe: Boolean,
    ): ResolvedPlayback {
        val resolved =
            resolveForPlaybackBlocking(station)
                ?: return ResolvedPlayback(
                    failure =
                        if (station.isHttpsPlayable) RadioPlayResult.UNAVAILABLE
                        else RadioPlayResult.HTTPS_ONLY
                )
        if (!resolved.isHttpsPlayable) {
            return ResolvedPlayback(failure = RadioPlayResult.HTTPS_ONLY)
        }
        // The probe is advisory: the player's ICY-aware HTTP stack may succeed where plain
        // HttpURLConnection fails. A probe failure only updates health and triggers one
        // re-resolution; it never blocks a valid HTTPS stream.
        var candidate = resolved
        val health = checkHealth(candidate, forceProbe)
        if (!health.isHealthy) {
            val fresh = reResolve(resolved)
            if (fresh != null) {
                candidate = fresh
                checkHealth(fresh, force = true)
            }
        }
        return ResolvedPlayback(station = candidate)
    }

    /** Same rules as [resolveForPlayback] without another dispatcher switch. */
    private fun resolveForPlaybackBlocking(station: RadioStation): RadioStation? {
        val id = station.uuid.trim()
        if (id.isEmpty()) {
            return station.takeIf { it.isHttpsPlayable && !it.isTuneInPlaceholder }
        }
        if (station.isHttpsPlayable && !station.isTuneInPlaceholder) {
            syncEndpointCandidates(station)
            return station
        }
        if (station.isTuneIn) {
            if (!tuneInEnabled()) {
                val cached = cachedTuneInFallback(id, station)
                if (cached != null) return cached.also(::syncEndpointCandidates)
                return storedFallbackForPlayback(station)
            }
            val resolved = tuneIn.resolveStream(station)
            if (resolved != null && resolved.isHttpsPlayable) {
                cacheResolved(resolved)
                return resolved
            }
            val cached = cachedTuneInFallback(id, station)
            if (cached != null) return cached.also(::syncEndpointCandidates)
            return storedFallbackForPlayback(station)
        }
        val fresh = client.byUuid(id)
        if (fresh != null && fresh.isHttpsPlayable) {
            store.refresh(fresh)
            reloadCached()
            indexStations(listOf(fresh))
            syncEndpointCandidates(fresh)
            return fresh
        }
        val cached = cachedStation(id)?.takeIf { it.isHttpsPlayable }
        if (cached != null) {
            syncEndpointCandidates(cached)
            return cached
        }
        return storedFallbackForPlayback(station)
    }

    /**
     * Resolution-time fallback: when the primary URL cannot be resolved, selects a stored
     * HTTPS fallback while preserving the station UUID/identity and primary favourite.
     */
    private fun storedFallbackForPlayback(station: RadioStation): RadioStation? {
        val id = station.uuid.trim()
        if (id.isEmpty()) return null
        val fallbacks = endpointStore.fallbacks(id)
        if (fallbacks.isEmpty()) return null
        val chosen =
            chooseNextRadioEndpoint(
                primaryUrl = station.urlResolved,
                fallbacks = fallbacks,
                failedUrl = station.urlResolved,
                nowMillis = nowMillis(),
                primaryOrigin = radioEndpointOriginFor(station),
            ) ?: return null
        val chosenUrl = chosen.url.trim()
        if (!chosenUrl.startsWith("https://", ignoreCase = true) ||
            isTuneInResolveEndpoint(chosenUrl)
        ) {
            return null
        }
        syncEndpointCandidates(station)
        return station.copy(
            urlResolved = chosenUrl,
            hls = chosen.hls || isRadioHlsUrl(chosenUrl),
        )
    }

    /** Boolean compatibility wrapper; see [playAndRecordResult] for the detailed outcome. */
    suspend fun playAndRecord(station: RadioStation, forceProbe: Boolean = false): Boolean =
        playAndRecordResult(station, forceProbe) == RadioPlayResult.STARTED

    private fun checkHealth(station: RadioStation, force: Boolean): RadioHealth {
        if (!force) {
            healthStore.get(station.healthKey(), station.urlResolved)?.let { cached ->
                publishHealth(station, cached)
                return cached
            }
        }
        val probed = probe.probe(station.urlResolved)
        healthStore.record(station.healthKey(), probed)
        publishHealth(station, probed)
        return probed
    }

    private fun reResolve(station: RadioStation): RadioStation? {
        if (station.isCustom) return null
        if (station.isTuneIn) {
            if (!tuneInEnabled()) return null
            val fresh = tuneIn.resolveStream(station) ?: return null
            if (!fresh.isHttpsPlayable) return null
            cacheResolved(fresh)
            return fresh
        }
        val id = station.uuid.trim()
        if (id.isEmpty()) return null
        val fresh = client.byUuid(id) ?: return null
        if (!fresh.isHttpsPlayable) return null
        store.refresh(fresh)
        reloadCached()
        indexStations(listOf(fresh))
        syncEndpointCandidates(fresh)
        return fresh
    }

    private fun cacheResolved(station: RadioStation) {
        store.refresh(station)
        reloadCached()
        indexStations(listOf(station))
        syncEndpointCandidates(station)
    }

    private fun cachedTuneInFallback(uuid: String, station: RadioStation): RadioStation? {
        val cached = cachedStation(uuid)
        if (cached != null && cached.isHttpsPlayable && !cached.isTuneInPlaceholder) {
            return cached
        }
        return station.takeIf { it.isHttpsPlayable && !it.isTuneInPlaceholder }
    }

    /**
     * Records a station that is actually playing (phone or Android Auto). Click registration
     * runs off the main thread and never fails playback.
     */
    fun recordPlayed(station: RadioStation) {
        if (station.uuid.isBlank() || !station.isHttpsPlayable) return
        store.recordRecent(station)
        _recents.value = store.recents()
        indexStations(listOf(station))
        syncEndpointCandidates(station)
        scheduleEndpointRefresh(station)
        requestLogo(station)
        onLastRadio(station.uuid)
        if (!station.isCustom) {
            if (!station.isTuneIn) {
                scope.launch(Dispatchers.IO) {
                    runCatching { client.registerClick(station.uuid) }
                }
            }
        }
    }

    /**
     * Starts a fresh now-playing session for [stationUuid]. A different station replaces the
     * current song and cover; the same station keeps an already received ICY title and song
     * cover so duplicate playlist transitions do not flicker the metadata.
     */
    fun beginNowPlaying(stationUuid: String, stationName: String) {
        val id = stationUuid.trim()
        if (id.isEmpty()) return
        cachedStation(id)?.let(::requestLogo)
        val name = stationName.trim().take(200)
        val current = _nowPlaying.value
        if (current.stationUuid == id) {
            if (current.stationName == name) return
            _nowPlaying.value =
                current.copy(
                    stationName = name.ifBlank { current.stationName },
                    updatedAt = nowMillis(),
                )
            return
        }
        artworkJob?.cancel()
        artworkJob = null
        _nowPlaying.value =
            RadioNowPlaying(
                stationUuid = id,
                stationName = name,
                updatedAt = nowMillis(),
            )
    }

    /**
     * Applies an ICY `StreamTitle` to the active station. A song text update initializes the
     * now-playing state when it is still missing (an early ICY event or a transient clear),
     * and the artwork stays empty until a provider cover is found; the UI uses the station
     * logo as the fallback in the meantime. The cover lookup runs off the caller/UI thread.
     */
    fun updateNowPlayingTitle(rawTitle: String, stationUuid: String? = null) {
        var current = _nowPlaying.value
        val expected = stationUuid?.trim().orEmpty()
        if (current.stationUuid.isEmpty()) {
            beginNowPlaying(expected, station(expected)?.name.orEmpty())
            current = _nowPlaying.value
            if (expected.isEmpty()) return
        }
        if (expected.isNotEmpty() && expected != current.stationUuid) return
        val parsed = parseIcyNowPlaying(rawTitle) ?: return
        if (current.songTitle == parsed.title && current.artist == parsed.artist) return
        val changedAt = nowMillis()
        _nowPlaying.value =
            current.copy(
                songTitle = parsed.title,
                artist = parsed.artist,
                artworkUri = "",
                updatedAt = changedAt,
            )
        scheduleArtwork(current.stationUuid, parsed.artist, parsed.title)
        val station = station(current.stationUuid)
        val stationName =
            station?.name?.trim()?.takeIf { it.isNotEmpty() }
                ?: current.stationName
        if (
            !isRadioHistoryAdOrPlaceholder(parsed.artist, parsed.title) &&
                !isRadioHistoryStationMetadata(
                    parsed.artist,
                    parsed.title,
                    station,
                    stationName,
                )
        ) {
            try {
                onSongDiscovered(
                    current.stationUuid,
                    stationName,
                    parsed.artist,
                    parsed.title,
                    changedAt,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // History recording is best-effort and must never affect playback.
            }
        }
    }

    /**
     * Clears only the song text and cover for [stationUuid], keeping the station identity so
     * the UI falls back to the station name when a stream announces an ad, slogan or empty
     * metadata. A blank expected UUID applies to the active station.
     */
    fun clearNowPlayingSong(stationUuid: String? = null) {
        val current = _nowPlaying.value
        if (current.stationUuid.isBlank()) return
        val expected = stationUuid?.trim().orEmpty()
        if (expected.isNotEmpty() && expected != current.stationUuid) return
        if (current.songTitle.isBlank() &&
            current.artist.isBlank() &&
            current.artworkUri.isBlank()
        ) {
            return
        }
        artworkJob?.cancel()
        artworkJob = null
        _nowPlaying.value =
            current.copy(
                songTitle = "",
                artist = "",
                artworkUri = "",
                updatedAt = nowMillis(),
            )
    }

    /** Clears the now-playing song/artwork when external radio stops or music takes over. */
    fun clearNowPlaying() {
        if (_nowPlaying.value == RadioNowPlaying()) return
        artworkJob?.cancel()
        artworkJob = null
        _nowPlaying.value = RadioNowPlaying()
    }

    private fun scheduleArtwork(stationUuid: String, artist: String, title: String) {
        val key = radioArtworkKey(artist, title)
        if (key.isEmpty()) return
        artworkJob?.cancel()
        artworkJob =
            scope.launch {
                val artwork =
                    try {
                        withContext(Dispatchers.IO) { artworkLookup.lookup(artist, title) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                val resolved = normalizedRadioArtwork(artwork)
                if (resolved.isEmpty()) return@launch
                val current = _nowPlaying.value
                if (current.stationUuid == stationUuid &&
                    radioArtworkKey(current.artist, current.songTitle) == key
                ) {
                    _nowPlaying.value =
                        current.copy(artworkUri = resolved, updatedAt = nowMillis())
                }
            }
    }

    /** Suspend alias for callers that already run in a coroutine. */
    suspend fun play(station: RadioStation): Boolean = playAndRecord(station)

    /** Fire-and-forget play for UI/AA callbacks. */
    fun requestPlay(station: RadioStation): Job = scope.launch { playAndRecord(station) }

    /**
     * Toggles a favorite. Non-HTTPS stations are rejected unless an existing favorite is
     * being removed, so an unplayable snapshot can always be cleaned up.
     */
    fun toggleFavorite(station: RadioStation): Boolean =
        when (toggleFavoriteResult(station)) {
            RadioFavoriteResult.ADDED -> true
            else -> false
        }

    /** Detailed result so the UI can tell the 200 cap from a failed store commit. */
    fun toggleFavoriteResult(station: RadioStation): RadioFavoriteResult {
        val id = station.uuid.trim()
        if (id.isEmpty()) return RadioFavoriteResult.INVALID
        val current = store.isFavorite(id)
        if (!current && !station.isHttpsPlayable) return RadioFavoriteResult.HTTPS_ONLY
        val result = store.toggleFavoriteResult(station)
        _favorites.value = store.favorites()
        when (result) {
            RadioFavoriteResult.ADDED -> {
                indexStations(listOf(station))
                syncEndpointCandidates(station)
                requestLogo(station)
                publishKnownHealth(listOf(station))
            }
            RadioFavoriteResult.REMOVED -> {
                // A custom station only exists to back its favorite entry. Removing the
                // favorite without the custom snapshot would leave an undeletable orphan
                // and make a later re-add report EXISTS without favoriting it.
                if (station.isCustom && customStore?.remove(id) == true) {
                    _custom.value = customStore.stations()
                    synchronized(indexLock) { index.remove(id) }
                }
            }
            else -> Unit
        }
        return result
    }

    /**
     * Adds an HTTPS custom station, persists it, adds it to favourites and probes its health.
     * The station is kept when the probe fails; the cached health tells the UI it is
     * unavailable and a later play/retry re-probes it.
     */
    suspend fun addCustomStation(
        url: String,
        name: String = "",
        logo: String = "",
    ): RadioAddStationResult = addCustomStation(url, name, logo, probeHealth = true)

    private suspend fun addCustomStation(
        url: String,
        name: String,
        logo: String,
        probeHealth: Boolean,
    ): RadioAddStationResult =
        withContext(Dispatchers.IO) {
            val raw = url.trim()
            if (!raw.startsWith("https://", ignoreCase = true)) {
                return@withContext RadioAddStationResult(RadioAddStationStatus.HTTPS_ONLY)
            }
            val station =
                RadioCustomStationStore.build(raw, name, logo)
                    ?: return@withContext RadioAddStationResult(RadioAddStationStatus.INVALID)
            val custom = customStore
                ?: return@withContext RadioAddStationResult(RadioAddStationStatus.FAILED)
            if (_custom.value.any { it.uuid == station.uuid } ||
                store.isFavorite(station.uuid)
            ) {
                return@withContext RadioAddStationResult(
                    RadioAddStationStatus.EXISTS,
                    station,
                    if (probeHealth) checkHealth(station, force = false)
                    else healthStore.get(station.healthKey(), station.urlResolved),
                )
            }
            if (store.favorites().size >= RadioStore.FAVORITES_CAP) {
                return@withContext RadioAddStationResult(RadioAddStationStatus.LIMIT)
            }
            if (!custom.add(station)) {
                return@withContext RadioAddStationResult(RadioAddStationStatus.FAILED)
            }
            if (store.toggleFavoriteResult(station) != RadioFavoriteResult.ADDED) {
                custom.remove(station.uuid)
                return@withContext RadioAddStationResult(RadioAddStationStatus.FAILED)
            }
            _custom.value = custom.stations()
            _favorites.value = store.favorites()
            indexStations(listOf(station))
            syncEndpointCandidates(station)
            requestLogo(station)
            val health =
                if (probeHealth) {
                    checkHealth(station, force = true)
                } else {
                    healthStore.get(station.healthKey(), station.urlResolved)
                }
            RadioAddStationResult(RadioAddStationStatus.ADDED, station, health)
        }

    /** Removes a custom station and its favourite entry. */
    fun removeCustomStation(uuid: String): Boolean {
        val id = uuid.trim()
        if (id.isEmpty()) return false
        val station =
            _custom.value.firstOrNull { it.uuid == id }
                ?: customStore?.station(id)
                ?: store.favorites().firstOrNull { it.uuid == id }
                ?: return false
        val removedCustom = customStore?.remove(id) ?: false
        val removedFavorite =
            if (store.isFavorite(id)) {
                store.toggleFavoriteResult(station) != RadioFavoriteResult.ADDED
            } else {
                false
            }
        if (removedCustom) _custom.value = customStore?.stations().orEmpty()
        if (removedFavorite) _favorites.value = store.favorites()
        synchronized(indexLock) { index.remove(id) }
        return removedCustom || removedFavorite
    }

    /** Edits a custom station; changing the URL yields a new stable id. */
    suspend fun updateCustomStation(
        uuid: String,
        url: String,
        name: String = "",
        logo: String = "",
    ): RadioAddStationResult =
        withContext(Dispatchers.IO) {
            val id = uuid.trim()
            val current = customStore?.station(id)
                ?: return@withContext RadioAddStationResult(RadioAddStationStatus.INVALID)
            val raw = url.trim()
            if (!raw.startsWith("https://", ignoreCase = true)) {
                return@withContext RadioAddStationResult(RadioAddStationStatus.HTTPS_ONLY)
            }
            val station =
                RadioCustomStationStore.build(
                    raw,
                    name.trim().ifBlank { current.name },
                    logo.trim().ifBlank { current.favicon },
                ) ?: return@withContext RadioAddStationResult(RadioAddStationStatus.INVALID)
            if (station.uuid == current.uuid) {
                if (!customStore.update(station)) {
                    return@withContext RadioAddStationResult(RadioAddStationStatus.FAILED)
                }
                _custom.value = customStore.stations()
                store.refresh(station)
                reloadCached()
                indexStations(listOf(station))
                syncEndpointCandidates(station)
                val health = checkHealth(station, force = true)
                return@withContext RadioAddStationResult(
                    RadioAddStationStatus.ADDED,
                    station,
                    health,
                )
            }
            if (customStore.station(station.uuid) != null) {
                return@withContext RadioAddStationResult(
                    RadioAddStationStatus.EXISTS,
                    station,
                    checkHealth(station, force = false),
                )
            }
            removeCustomStation(current.uuid)
            addCustomStation(station.urlResolved, station.name, station.favicon)
        }

    /** Parses pasted M3U/PLS text and adds each HTTPS entry as a custom station. */
    suspend fun importStations(text: String): RadioImportResult =
        withContext(Dispatchers.IO) {
            val parsed = parseRadioPlaylist(text)
            var added = 0
            var skipped = parsed.skipped
            var failed = 0
            for (entry in parsed.entries) {
                when (addCustomStation(entry.url, entry.name, "", probeHealth = false).status) {
                    RadioAddStationStatus.ADDED -> added += 1
                    RadioAddStationStatus.EXISTS -> skipped += 1
                    RadioAddStationStatus.INVALID,
                    RadioAddStationStatus.HTTPS_ONLY -> skipped += 1
                    RadioAddStationStatus.LIMIT -> failed += 1
                    RadioAddStationStatus.FAILED -> failed += 1
                }
            }
            RadioImportResult(added = added, skipped = skipped, errors = parsed.errors + failed)
        }

    private fun seedHealth(): Map<String, RadioHealth> {
        val result = LinkedHashMap<String, RadioHealth>()
        for (station in _favorites.value + _recents.value + _custom.value) {
            val health = healthStore.get(station.healthKey(), station.urlResolved) ?: continue
            result[station.uuid] = health
        }
        return result
    }

    private fun publishHealth(station: RadioStation, health: RadioHealth) {
        _health.value = LinkedHashMap(_health.value).apply { put(station.uuid, health) }
    }

    private fun publishKnownHealth(stations: List<RadioStation>) {
        if (stations.isEmpty()) return
        // Rebuild from the store so expired entries (success 24 h / failure 15 min) and
        // entries tied to an old stream URL disappear instead of lingering until restart.
        val updated = LinkedHashMap<String, RadioHealth>()
        for (uuid in _health.value.keys) {
            val cached = station(uuid) ?: continue
            val health = healthStore.get(cached.healthKey(), cached.urlResolved) ?: continue
            updated[uuid] = health
        }
        for (station in stations) {
            val health = healthStore.get(station.healthKey(), station.urlResolved) ?: continue
            updated[station.uuid] = health
        }
        if (updated != _health.value) _health.value = updated
    }

    /** Keeps known-unavailable stations last without probing anything at browse time. */
    private fun orderByKnownHealth(stations: List<RadioStation>): List<RadioStation> {
        if (stations.size <= 1) return stations
        return stations.sortedWith(
            compareBy<RadioStation> {
                when (healthStore.status(it.healthKey(), it.urlResolved)) {
                    RadioHealthStatus.HEALTHY -> 0
                    RadioHealthStatus.UNHEALTHY -> 2
                    else -> 1
                }
            }
        )
    }

    private fun cachedStation(uuid: String): RadioStation? {
        _favorites.value.firstOrNull { it.uuid == uuid }?.let { return it }
        _recents.value.firstOrNull { it.uuid == uuid }?.let { return it }
        _custom.value.firstOrNull { it.uuid == uuid }?.let { return it }
        _top.value.firstOrNull { it.uuid == uuid }?.let { return it }
        return synchronized(indexLock) { index[uuid] }
    }

    private fun reloadCached() {
        _favorites.value = store.favorites()
        _recents.value = store.recents()
    }

    private fun indexStations(stations: List<RadioStation>) {
        if (stations.isEmpty()) return
        synchronized(indexLock) {
            for (station in stations) {
                if (station.uuid.isBlank()) continue
                index.remove(station.uuid)
                index[station.uuid] = station
            }
            while (index.size > MAX_INDEX) {
                val oldest = index.keys.firstOrNull() ?: break
                index.remove(oldest)
            }
        }
    }

    companion object {
        const val RADIO_PREFERENCES = "radio"
        const val RADIO_TUNEIN_ENABLED_KEY = "radio_tunein_enabled"
        const val MAX_INDEX = 500
        const val TOP_CACHE_LIMIT = 8
        const val TOP_CACHE_TTL_MILLIS = 10 * 60 * 1000L
        const val MAX_DIAGNOSTIC_UUID_CHARS = 128
        const val MAX_DIAGNOSTIC_NAME_CHARS = 200
        const val MAX_DIAGNOSTIC_URL_CHARS = 512
        const val MAX_DIAGNOSTIC_EVENT_CHARS = 64
        const val MAX_DIAGNOSTIC_DETAIL_CHARS = 240
        const val MAX_DIAGNOSTIC_ERROR_CODE_CHARS = 128
    }
}

/**
 * Merges Radio Browser and TuneIn results without duplicates.
 *
 * Results alternate between the two sources so a full Radio Browser page cannot hide every
 * TuneIn station. A station is a duplicate when its normalized stream URL matches, or, when
 * there is no URL, when its normalized name and source match. The merged list is capped at
 * [limit].
 */
internal fun mergeRadioStationSources(
    browser: List<RadioStation>,
    tuneIn: List<RadioStation>,
    limit: Int,
): List<RadioStation> {
    val cap = limit.coerceAtLeast(0)
    if (cap == 0) return emptyList()
    val result = ArrayList<RadioStation>(cap)
    val seen = HashSet<String>()
    fun add(station: RadioStation) {
        if (result.size >= cap) return
        if (seen.add(radioStationDedupeKey(station))) result += station
    }
    var browserIndex = 0
    var tuneInIndex = 0
    while (result.size < cap && (browserIndex < browser.size || tuneInIndex < tuneIn.size)) {
        if (browserIndex < browser.size) add(browser[browserIndex++])
        if (result.size < cap && tuneInIndex < tuneIn.size) add(tuneIn[tuneInIndex++])
    }
    return result
}

internal fun radioStationDedupeKey(station: RadioStation): String {
    val url = normalizeRadioDedupeUrl(station.urlResolved)
    if (url.isNotEmpty()) return "url:$url"
    val name = station.name.trim().lowercase(Locale.ROOT)
    val source = station.source.trim().lowercase(Locale.ROOT)
    return "name:$name|$source"
}

private fun normalizeRadioDedupeUrl(raw: String): String {
    val value = raw.trim()
    if (value.isEmpty()) return ""
    val uri = runCatching { URI(value) }.getOrNull()
    val scheme = uri?.scheme?.lowercase(Locale.ROOT)
    val host = uri?.host?.lowercase(Locale.ROOT)?.removePrefix("www.")
    if (uri == null || scheme.isNullOrEmpty() || host.isNullOrEmpty()) {
        return value.lowercase(Locale.ROOT)
    }
    val port =
        if (uri.port == -1 ||
            (scheme == "https" && uri.port == 443) ||
            (scheme == "http" && uri.port == 80)
        ) {
            ""
        } else {
            ":${uri.port}"
        }
    val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
    val query = uri.rawQuery.orEmpty().let { if (it.isEmpty()) "" else "?$it" }
    return "$scheme://$host$port$path$query"
}
