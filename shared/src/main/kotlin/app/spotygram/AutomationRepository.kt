package app.spotygram

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Off-main-thread owner of the local automation rules and travel mode flag.
 *
 * The store is resolved lazily so the repository can be constructed before the library is
 * ready. All SQLite work is serialized on [ioDispatcher] through a [Mutex]; failures never
 * replace the last published snapshot with an empty list.
 */
class AutomationRepository(
    private val scope: CoroutineScope,
    private val storeProvider: () -> AutomationStore?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    constructor(
        scope: CoroutineScope,
        store: AutomationStore,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        nowMillis: () -> Long = System::currentTimeMillis,
    ) : this(scope, { store }, ioDispatcher, nowMillis)

    constructor(app: SpotygramApp) : this(
        scope = app.scope,
        storeProvider = {
            runCatching { app.library.automationStore }.getOrNull()
        },
    )

    private val mutex = Mutex()
    private var idCounter = 0L

    private val _rules = MutableStateFlow<List<AutomationRule>>(emptyList())
    val rules: StateFlow<List<AutomationRule>> = _rules.asStateFlow()

    private val _travelModeEnabled = MutableStateFlow(false)
    val travelModeEnabled: StateFlow<Boolean> = _travelModeEnabled.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    val isLoaded: Boolean
        get() = _loaded.value

    init {
        scope.launch { refreshNow() }
    }

    fun refresh() {
        scope.launch { refreshNow() }
    }

    suspend fun refreshNow() {
        mutex.withLock { loadLocked() }
    }

    /**
     * Ensures the repository has completed at least one successful store read. Concurrent
     * cold-start callers coalesce on the repository mutex and share the same load; a failed
     * read keeps the previous flows untouched and leaves [loaded] false so a later call retries.
     */
    suspend fun ensureLoaded(): Boolean {
        if (_loaded.value) return true
        mutex.withLock {
            if (!_loaded.value) loadLocked()
        }
        return _loaded.value
    }

    private suspend fun loadLocked() {
        withContext(ioDispatcher) {
            try {
                val store = storeProvider() ?: return@withContext
                if (publishLocked(store)) _loaded.value = true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Keep the last published snapshot when the local store is unavailable.
            }
        }
    }

    suspend fun upsert(rule: AutomationRule): AutomationRule? =
        withStore(null) { store ->
            val existing = store.loadRulesOrNull() ?: return@withStore null
            val now = nowMillis()
            val requestedId = rule.id.trim()
            val usedIds = existing.map { it.id }.toMutableSet()
            val id =
                if (requestedId.isEmpty()) {
                    generateUniqueId("rule", usedIds, now)
                } else {
                    requestedId
                }
            val previous = existing.firstOrNull { it.id == id }
            if (previous == null && existing.size >= MAX_RULES) return@withStore null
            val candidate =
                rule.copy(
                    id = id,
                    name = rule.name.trim().take(AUTOMATION_NAME_MAX_CHARS),
                    position = previous?.position ?: nextPosition(existing),
                    createdAt = previous?.createdAt ?: now,
                    updatedAt = now,
                )
            if (!validateAutomationRule(candidate).valid) return@withStore null
            if (!store.putRule(candidate)) return@withStore null
            _rules.value = sanitizeRules(existing.filterNot { it.id == id } + candidate)
            candidate
        }

    suspend fun delete(id: String): Boolean =
        withStore(false) { store ->
            val cleanId = id.trim()
            if (cleanId.isEmpty()) return@withStore false
            val existing = store.loadRulesOrNull() ?: return@withStore false
            if (existing.none { it.id == cleanId }) return@withStore false
            val remaining =
                existing
                    .filterNot { it.id == cleanId }
                    .mapIndexed { index, rule -> rule.copy(position = index) }
            if (!store.replaceRules(remaining)) return@withStore false
            _rules.value = sanitizeRules(remaining)
            true
        }

    suspend fun setEnabled(id: String, enabled: Boolean): Boolean =
        withStore(false) { store ->
            val cleanId = id.trim()
            if (cleanId.isEmpty()) return@withStore false
            val existing = store.loadRulesOrNull() ?: return@withStore false
            val index = existing.indexOfFirst { it.id == cleanId }
            if (index < 0) return@withStore false
            val updated =
                existing[index].copy(enabled = enabled, updatedAt = nowMillis())
            if (!store.putRule(updated)) return@withStore false
            val next = existing.toMutableList().also { it[index] = updated }
            _rules.value = sanitizeRules(next)
            true
        }

    suspend fun move(id: String, delta: Int): Boolean =
        withStore(false) { store ->
            val cleanId = id.trim()
            if (cleanId.isEmpty() || delta == 0) return@withStore false
            val existing = store.loadRulesOrNull() ?: return@withStore false
            if (existing.isEmpty()) return@withStore false
            val index = existing.indexOfFirst { it.id == cleanId }
            if (index < 0) return@withStore false
            val target =
                (index.toLong() + delta.toLong())
                    .coerceIn(0L, existing.lastIndex.toLong())
                    .toInt()
            if (target == index) return@withStore false
            val reordered = existing.toMutableList()
            val moved = reordered.removeAt(index)
            reordered.add(target, moved)
            val compacted =
                reordered.mapIndexed { position, rule -> rule.copy(position = position) }
            if (!store.replaceRules(compacted)) return@withStore false
            _rules.value = sanitizeRules(compacted)
            true
        }

    suspend fun setTravelMode(
        enabled: Boolean,
        defaultRules: List<AutomationRule> = emptyList(),
    ): Boolean =
        withStore(false) { store ->
            val existing = store.loadRulesOrNull() ?: return@withStore false
            val hasTravelRules = existing.any(::isAutomationTravelRule)
            val nextRules: List<AutomationRule>
            if (enabled && !hasTravelRules) {
                val now = nowMillis()
                val usedIds = existing.map { it.id }.toMutableSet()
                var nextPos = nextPosition(existing)
                val seeded = mutableListOf<AutomationRule>()
                for (default in defaultRules) {
                    val requestedId = default.id.trim()
                    val id =
                        if (requestedId.isEmpty() || requestedId in usedIds) {
                            generateUniqueId("travel", usedIds, now)
                        } else {
                            requestedId.also { usedIds += it }
                        }
                    val inferredAction =
                        default.action
                            ?: automationAction(default)
                            ?: automationAction(default.copy(preset = ""))
                    val candidate =
                        default.copy(
                            id = id,
                            name = default.name.trim().take(AUTOMATION_NAME_MAX_CHARS),
                            enabled = true,
                            position = nextPos,
                            preset = AUTOMATION_TRAVEL_PRESET,
                            action = inferredAction,
                            createdAt = if (default.createdAt > 0L) default.createdAt else now,
                            updatedAt = now,
                        )
                    if (!validateAutomationRule(candidate).valid) continue
                    seeded += candidate
                    nextPos =
                        if (nextPos == Int.MAX_VALUE) nextPos else nextPos + 1
                }
                if (existing.size + seeded.size > MAX_RULES) return@withStore false
                nextRules = existing + seeded
                if (!store.replaceRules(nextRules, travelModeEnabled = true)) {
                    return@withStore false
                }
            } else {
                nextRules =
                    existing.map { rule ->
                        if (isAutomationTravelRule(rule)) {
                            rule.copy(enabled = enabled)
                        } else {
                            rule
                        }
                    }
                if (!store.replaceRules(nextRules, travelModeEnabled = enabled)) {
                    return@withStore false
                }
            }
            _rules.value = sanitizeRules(nextRules)
            _travelModeEnabled.value = enabled
            true
        }

    suspend fun clear(): Boolean =
        withStore(false) { store ->
            if (!store.clear()) return@withStore false
            _rules.value = emptyList()
            _travelModeEnabled.value = false
            true
        }

    private suspend fun <T> withStore(default: T, block: (AutomationStore) -> T): T =
        mutex.withLock {
            withContext(ioDispatcher) {
                try {
                    val store = storeProvider() ?: return@withContext default
                    block(store)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    default
                }
            }
        }

    private fun publishLocked(store: AutomationStore): Boolean {
        val loadedRules = store.loadRulesOrNull() ?: return false
        val loadedTravel = store.travelModeEnabledOrNull() ?: return false
        _rules.value = sanitizeRules(loadedRules)
        _travelModeEnabled.value = loadedTravel
        return true
    }

    private fun sanitizeRules(rules: List<AutomationRule>): List<AutomationRule> {
        val seen = HashSet<String>()
        return rules
            .asSequence()
            .filter {
                it.id.isNotBlank() && validateAutomationRule(it).valid && seen.add(it.id)
            }
            .sortedWith(compareBy<AutomationRule> { it.position }.thenBy { it.id })
            .take(MAX_RULES)
            .toList()
    }

    private fun generateUniqueId(
        prefix: String,
        used: Set<String>,
        stamp: Long,
    ): String {
        while (true) {
            idCounter += 1
            val candidate = "$prefix-$stamp-$idCounter"
            if (candidate !in used) {
                if (used is MutableSet) used.add(candidate)
                return candidate
            }
        }
    }

    private fun nextPosition(rules: List<AutomationRule>): Int {
        val max = rules.maxOfOrNull { it.position } ?: -1
        return when {
            max < 0 -> 0
            max == Int.MAX_VALUE -> rules.size
            else -> max + 1
        }
    }
}
