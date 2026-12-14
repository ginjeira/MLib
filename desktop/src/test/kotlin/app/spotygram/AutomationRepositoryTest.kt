package app.spotygram

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationRepositoryTest {
    private fun rule(
        id: String = "rule-1",
        name: String = "Rule",
        enabled: Boolean = true,
        position: Int = 0,
        trigger: AutomationTriggerKind = AutomationTriggerKind.CAR_CONNECTED,
        daysMask: Int = ALL_DAYS_MASK,
        startMinute: Int? = null,
        endMinute: Int? = null,
        radioUuid: String = "station-1",
        musicSource: AutomationMusicSource = AutomationMusicSource.FAVORITES,
        playlistId: Long? = null,
        shuffle: Boolean = false,
        carPresetKey: String = "",
        preset: String = "",
        createdAt: Long = 0L,
        updatedAt: Long = 0L,
        action: AutomationActionKind? = AutomationActionKind.PLAY_FAVORITE_RADIO,
    ) =
        AutomationRule(
            id = id,
            name = name,
            enabled = enabled,
            position = position,
            trigger = trigger,
            daysMask = daysMask,
            startMinute = startMinute,
            endMinute = endMinute,
            radioUuid = radioUuid,
            musicSource = musicSource,
            playlistId = playlistId,
            shuffle = shuffle,
            carPresetKey = carPresetKey,
            preset = preset,
            createdAt = createdAt,
            updatedAt = updatedAt,
            action = action,
        )

    private fun withRepository(
        now: () -> Long = { 1_000L },
        block: suspend (
            DesktopDatabase,
            AutomationStore,
            AutomationRepository,
            CoroutineScope,
        ) -> Unit,
    ) {
        val root = Files.createTempDirectory("mlib-automation-repo").toFile()
        val db = DesktopDatabase(File(root, "automation.db"))
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            createAutomationStorage(db)
            val store = AutomationStore(db)
            val repository =
                AutomationRepository(
                    scope = scope,
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    nowMillis = now,
                )
            runBlocking { block(db, store, repository, scope) }
        } finally {
            scope.cancel()
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun initialLoadPublishesStoredRulesAndTravelMode() = withRepository { _, store, _, _ ->
        val first = rule(id = "a", name = "First", position = 0, createdAt = 10, updatedAt = 11)
        val second = rule(id = "b", name = "Second", position = 1, createdAt = 12, updatedAt = 13)
        assertTrue(store.putRule(first))
        assertTrue(store.putRule(second))
        assertTrue(store.setTravelModeEnabled(true))

        val loadedScope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val loaded = AutomationRepository(
                scope = loadedScope,
                store = store,
                ioDispatcher = Dispatchers.Unconfined,
                nowMillis = { 1_000L },
            )
            assertEquals(listOf(first, second), loaded.rules.value)
            assertTrue(loaded.travelModeEnabled.value)
        } finally {
            loadedScope.cancel()
        }
    }

    @Test
    fun upsertValidatesTrimsCapsGeneratesIdsAndPreservesCreatedAt() = withRepository(now = { 1_000L }) { _, store, repository, _ ->
        val longName = "  " + "x".repeat(100) + "  "
        val created =
            repository.upsert(
                rule(
                    id = "  ",
                    name = longName,
                    enabled = true,
                    radioUuid = "station-1",
                    action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                )
            )
        assertNotNull(created)
        val first = created!!
        assertEquals(AUTOMATION_NAME_MAX_CHARS, first.name.length)
        assertEquals("x".repeat(AUTOMATION_NAME_MAX_CHARS), first.name)
        assertTrue(first.id.isNotBlank())
        assertEquals(0, first.position)
        assertEquals(1_000L, first.createdAt)
        assertEquals(1_000L, first.updatedAt)
        assertEquals(listOf(first), repository.rules.value)
        assertEquals(first, store.loadRules().single())

        val second =
            repository.upsert(
                rule(
                    id = "",
                    name = "Second",
                    action = AutomationActionKind.CONTINUE_PODCAST,
                    radioUuid = "",
                )
            )!!
        assertTrue(second.id.isNotBlank())
        assertTrue(second.id != first.id)
        assertEquals(1, second.position)
        assertEquals(listOf(first.id, second.id), repository.rules.value.map { it.id })

        val updated =
            repository.upsert(
                rule(
                    id = " ${first.id} ",
                    name = " Renamed ",
                    enabled = false,
                    action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                    radioUuid = "station-1",
                    createdAt = 9_999L,
                    updatedAt = 9_999L,
                )
            )
        assertNotNull(updated)
        assertEquals(first.id, updated!!.id)
        assertEquals("Renamed", updated.name)
        assertFalse(updated.enabled)
        assertEquals(0, updated.position)
        assertEquals(1_000L, updated.createdAt)
        assertEquals(1_000L, updated.updatedAt)
        assertEquals(2, repository.rules.value.size)

        assertNull(
            repository.upsert(
                rule(id = "bad", name = "   ", radioUuid = "station-1")
            )
        )
        assertNull(
            repository.upsert(
                rule(
                    id = "bad-radio",
                    name = "Bad",
                    radioUuid = "",
                    action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                )
            )
        )
        assertNull(
            repository.upsert(
                rule(
                    id = "bad-action",
                    name = "Bad action",
                    action = null,
                    radioUuid = "",
                    preset = "made_up",
                )
            )
        )
        assertEquals(2, repository.rules.value.size)
    }

    @Test
    fun upsertEnforcesCapButAllowsUpdatingExistingRule() = withRepository { _, store, repository, _ ->
        for (index in 0 until MAX_RULES) {
            assertNotNull(
                repository.upsert(
                    rule(
                        id = "rule-$index",
                        name = "Rule $index",
                        action = AutomationActionKind.CONTINUE_PODCAST,
                        radioUuid = "",
                    )
                )
            )
        }
        assertEquals(MAX_RULES, repository.rules.value.size)
        assertEquals(MAX_RULES, store.count())
        assertNull(
            repository.upsert(
                rule(
                    id = "overflow",
                    name = "Overflow",
                    action = AutomationActionKind.CONTINUE_PODCAST,
                    radioUuid = "",
                )
            )
        )
        assertEquals(MAX_RULES, repository.rules.value.size)

        val updated =
            repository.upsert(
                rule(
                    id = "rule-0",
                    name = "Updated",
                    action = AutomationActionKind.CONTINUE_PODCAST,
                    radioUuid = "",
                )
            )
        assertNotNull(updated)
        assertEquals("Updated", updated!!.name)
        assertEquals(MAX_RULES, store.count())
    }

    @Test
    fun deleteCompactsPositionsAndSetEnabledAndMoveWork() = withRepository(now = { 1_000L }) { _, store, repository, _ ->
        val a =
            repository.upsert(
                rule(id = "a", name = "A", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = "")
            )!!
        val b =
            repository.upsert(
                rule(id = "b", name = "B", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = "")
            )!!
        val c =
            repository.upsert(
                rule(id = "c", name = "C", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = "")
            )!!
        assertEquals(listOf(a.id, b.id, c.id), repository.rules.value.map { it.id })

        assertTrue(repository.delete("b"))
        assertEquals(listOf("a", "c"), repository.rules.value.map { it.id })
        assertEquals(listOf(0, 1), repository.rules.value.map { it.position })
        assertEquals(listOf(0, 1), store.loadRules().map { it.position })
        assertFalse(repository.delete("b"))
        assertFalse(repository.delete(" "))
        assertEquals(listOf("a", "c"), repository.rules.value.map { it.id })

        val failingDelete =
            runBlocking { repository.delete("c") }
        assertTrue(failingDelete)
        assertEquals(listOf("a"), repository.rules.value.map { it.id })
        assertEquals(0, repository.rules.value.single().position)

        assertTrue(repository.setEnabled("a", false))
        val disabled = repository.rules.value.single()
        assertFalse(disabled.enabled)
        assertEquals(1_000L, disabled.updatedAt)
        assertTrue(repository.setEnabled("a", true))
        assertTrue(repository.rules.value.single().enabled)
        assertFalse(repository.setEnabled("missing", false))

        repository.upsert(
            rule(
                id = "b",
                name = "B",
                action = AutomationActionKind.CONTINUE_PODCAST,
                radioUuid = "",
                position = 99,
            )
        )
        repository.upsert(
            rule(
                id = "c",
                name = "C",
                action = AutomationActionKind.CONTINUE_PODCAST,
                radioUuid = "",
                position = 99,
            )
        )
        assertEquals(listOf("a", "b", "c"), repository.rules.value.map { it.id })
        assertFalse(repository.move("a", -1))
        assertFalse(repository.move("a", 0))
        assertFalse(repository.move("missing", 1))
        assertTrue(repository.move("a", 1))
        assertEquals(listOf("b", "a", "c"), repository.rules.value.map { it.id })
        assertEquals(listOf(0, 1, 2), repository.rules.value.map { it.position })
        assertTrue(repository.move("a", -1))
        assertEquals(listOf("a", "b", "c"), repository.rules.value.map { it.id })
        assertTrue(repository.move("a", 5))
        assertEquals(listOf("b", "c", "a"), repository.rules.value.map { it.id })
        assertTrue(repository.move("a", -5))
        assertEquals(listOf("a", "b", "c"), repository.rules.value.map { it.id })
        assertFalse(repository.move("a", -1))
        assertEquals(listOf("a", "b", "c"), store.loadRules().map { it.id })
    }

    @Test
    fun setEnabledUpdatesUpdatedAt() {
        var now = 1_000L
        withRepository(now = { now }) { _, _, repository, _ ->
            val saved =
                repository.upsert(
                    rule(
                        id = "a",
                        name = "A",
                        enabled = true,
                        action = AutomationActionKind.CONTINUE_PODCAST,
                        radioUuid = "",
                    )
                )!!
            assertEquals(1_000L, saved.updatedAt)
            now = 2_000L
            assertTrue(repository.setEnabled("a", false))
            val updated = repository.rules.value.single()
            assertFalse(updated.enabled)
            assertEquals(1_000L, updated.createdAt)
            assertEquals(2_000L, updated.updatedAt)
        }
    }

    @Test
    fun travelModeSeedsReenablesDisablesAndPreservesCustomRules() = withRepository(now = { 1_000L }) { _, store, repository, _ ->
        val custom =
            repository.upsert(
                rule(
                    id = "custom",
                    name = "Custom",
                    enabled = true,
                    trigger = AutomationTriggerKind.WIFI_CONNECTED,
                    action = AutomationActionKind.CONTINUE_PODCAST,
                    radioUuid = "",
                )
            )!!
        val radioDefault =
            rule(
                id = "",
                name = "  Travel Radio  ",
                enabled = false,
                trigger = AutomationTriggerKind.CAR_CONNECTED,
                radioUuid = "station-1",
                action = AutomationActionKind.PLAY_FAVORITE_RADIO,
            )
        val podcastDefault =
            rule(
                id = "pod",
                name = "Podcast",
                enabled = false,
                trigger = AutomationTriggerKind.HEADSET_CONNECTED,
                action = AutomationActionKind.CONTINUE_PODCAST,
                radioUuid = "",
                createdAt = 55L,
            )
        val invalidBlankName =
            rule(
                id = "invalid-1",
                name = "   ",
                action = AutomationActionKind.CONTINUE_PODCAST,
                radioUuid = "",
            )
        val invalidMissingRadio =
            rule(
                id = "invalid-2",
                name = "Missing radio",
                action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                radioUuid = "",
            )
        val defaults = listOf(radioDefault, podcastDefault, invalidBlankName, invalidMissingRadio)

        assertTrue(repository.setTravelMode(true, defaults))
        assertTrue(repository.travelModeEnabled.value)
        assertTrue(store.travelModeEnabled())
        assertEquals(3, repository.rules.value.size)
        val customAfter = repository.rules.value.single { it.id == "custom" }
        assertEquals(custom, customAfter)
        val travel = repository.rules.value.filter { it.preset == "travel" }
        assertEquals(2, travel.size)
        assertTrue(travel.all { it.enabled })
        assertEquals(listOf(1, 2), travel.map { it.position })
        val seededRadio = travel.single { it.name == "Travel Radio" }
        assertTrue(seededRadio.id.isNotBlank())
        assertTrue(seededRadio.id != "pod")
        assertEquals(1_000L, seededRadio.createdAt)
        assertEquals(1_000L, seededRadio.updatedAt)
        assertEquals(AutomationActionKind.PLAY_FAVORITE_RADIO, seededRadio.action)
        val seededPodcast = travel.single { it.id == "pod" }
        assertEquals(55L, seededPodcast.createdAt)
        assertEquals(1_000L, seededPodcast.updatedAt)
        assertEquals(AutomationActionKind.CONTINUE_PODCAST, seededPodcast.action)

        val travelIds = travel.map { it.id }.toSet()
        assertTrue(repository.setTravelMode(true, defaults))
        assertEquals(3, repository.rules.value.size)
        assertEquals(travelIds, repository.rules.value.filter { it.preset == "travel" }.map { it.id }.toSet())
        assertEquals(custom, repository.rules.value.single { it.id == "custom" })

        assertTrue(repository.setTravelMode(false))
        assertFalse(repository.travelModeEnabled.value)
        assertFalse(store.travelModeEnabled())
        assertTrue(repository.rules.value.filter { it.preset == "travel" }.all { !it.enabled })
        assertEquals(custom, repository.rules.value.single { it.id == "custom" })
        assertEquals(listOf(true, false, false), repository.rules.value.map { it.enabled })

        assertTrue(repository.setTravelMode(true, defaults))
        assertTrue(repository.travelModeEnabled.value)
        assertTrue(repository.rules.value.filter { it.preset == "travel" }.all { it.enabled })
        assertEquals(3, repository.rules.value.size)
        assertEquals(custom, repository.rules.value.single { it.id == "custom" })
        assertEquals(listOf(0, 1, 2), repository.rules.value.map { it.position })
    }

    @Test
    fun travelModeFiltersInvalidDefaultsAndHandlesIdCollisions() = withRepository { _, _, repository, _ ->
        val custom =
            repository.upsert(
                rule(
                    id = "shared-id",
                    name = "Custom",
                    action = AutomationActionKind.CONTINUE_PODCAST,
                    radioUuid = "",
                )
            )!!
        val defaults =
            listOf(
                rule(
                    id = "shared-id",
                    name = "Colliding Travel",
                    action = AutomationActionKind.CONTINUE_PODCAST,
                    radioUuid = "",
                ),
                rule(
                    id = "ok",
                    name = "Valid Travel",
                    action = AutomationActionKind.CONTINUE_PODCAST,
                    radioUuid = "",
                ),
                rule(
                    id = "bad",
                    name = "Bad",
                    action = AutomationActionKind.PLAY_FAVORITE_RADIO,
                    radioUuid = "",
                ),
            )
        assertTrue(repository.setTravelMode(true, defaults))
        val rules = repository.rules.value
        assertEquals(3, rules.size)
        assertEquals(custom, rules.single { it.id == "shared-id" })
        assertEquals(2, rules.count { it.preset == "travel" })
        assertTrue(rules.single { it.name == "Colliding Travel" }.id != "shared-id")
        assertTrue(rules.single { it.name == "Valid Travel" }.id == "ok")
    }

    @Test
    fun travelModeReturnsFalseWhenCapacityWouldBeExceeded() = withRepository { _, store, repository, _ ->
        val existing =
            (0 until MAX_RULES - 1).map { index ->
                rule(
                    id = "existing-$index",
                    name = "Existing $index",
                    position = index,
                    action = AutomationActionKind.CONTINUE_PODCAST,
                    radioUuid = "",
                )
            }
        assertTrue(store.replaceRules(existing))
        repository.refreshNow()
        assertEquals(MAX_RULES - 1, repository.rules.value.size)

        val defaults =
            listOf(
                rule(id = "", name = "Travel A", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = ""),
                rule(id = "", name = "Travel B", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = ""),
            )
        assertFalse(repository.setTravelMode(true, defaults))
        assertFalse(repository.travelModeEnabled.value)
        assertFalse(store.travelModeEnabled())
        assertEquals(MAX_RULES - 1, repository.rules.value.size)
        assertEquals(MAX_RULES - 1, store.count())

        val oneValidWithInvalid =
            listOf(
                rule(id = "", name = "Travel A", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = ""),
                rule(id = "", name = "   ", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = ""),
            )
        assertTrue(repository.setTravelMode(true, oneValidWithInvalid))
        assertTrue(repository.travelModeEnabled.value)
        assertEquals(MAX_RULES, repository.rules.value.size)
    }

    @Test
    fun storeUnavailableAndFailuresPreservePriorFlows() {
        val root = Files.createTempDirectory("mlib-automation-repo-errors").toFile()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            val throwing =
                AutomationRepository(
                    scope = scope,
                    storeProvider = { throw IllegalStateException("unavailable") },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertTrue(throwing.rules.value.isEmpty())
            assertFalse(throwing.travelModeEnabled.value)
            assertFalse(runBlocking { throwing.ensureLoaded() })
            assertFalse(throwing.loaded.value)
            assertNull(
                runBlocking {
                    throwing.upsert(
                        rule(id = "x", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = "")
                    )
                }
            )
            assertFalse(runBlocking { throwing.delete("x") })
            assertFalse(runBlocking { throwing.setEnabled("x", false) })
            assertFalse(runBlocking { throwing.move("x", 1) })
            assertFalse(runBlocking { throwing.setTravelMode(true) })
            assertFalse(runBlocking { throwing.clear() })
            runBlocking { throwing.refreshNow() }
            throwing.refresh()
            assertTrue(throwing.rules.value.isEmpty())

            val nullRepo =
                AutomationRepository(
                    scope = scope,
                    storeProvider = { null },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertNull(
                runBlocking {
                    nullRepo.upsert(
                        rule(id = "x", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = "")
                    )
                }
            )
            assertFalse(runBlocking { nullRepo.setTravelMode(false) })
            assertFalse(runBlocking { nullRepo.ensureLoaded() })
            assertFalse(nullRepo.loaded.value)
            assertTrue(nullRepo.rules.value.isEmpty())

            val db = DesktopDatabase(File(root, "automation.db"))
            createAutomationStorage(db)
            val store = AutomationStore(db)
            val repo =
                AutomationRepository(
                    scope = scope,
                    store = store,
                    ioDispatcher = Dispatchers.Unconfined,
                    nowMillis = { 1_000L },
                )
            val persisted =
                runBlocking {
                    repo.upsert(
                        rule(
                            id = "kept",
                            name = "Kept",
                            action = AutomationActionKind.CONTINUE_PODCAST,
                            radioUuid = "",
                        )
                    )
                }!!
            assertTrue(runBlocking { repo.setTravelMode(true, emptyList()) })
            assertTrue(repo.travelModeEnabled.value)
            val rulesBefore = repo.rules.value

            db.close()
            assertNull(
                runBlocking {
                    repo.upsert(
                        rule(id = "new", action = AutomationActionKind.CONTINUE_PODCAST, radioUuid = "")
                    )
                }
            )
            assertFalse(runBlocking { repo.delete("kept") })
            assertFalse(runBlocking { repo.setEnabled("kept", false) })
            assertFalse(runBlocking { repo.move("kept", 1) })
            assertFalse(runBlocking { repo.setTravelMode(false) })
            assertFalse(runBlocking { repo.setTravelMode(true, emptyList()) })
            assertFalse(runBlocking { repo.clear() })
            runBlocking { repo.refreshNow() }
            repo.refresh()
            assertEquals(rulesBefore, repo.rules.value)
            assertEquals(listOf(persisted), repo.rules.value)
            assertTrue(repo.travelModeEnabled.value)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun refreshAndOperationsRunOnInjectedDispatcher() {
        val root = Files.createTempDirectory("mlib-automation-repo-io").toFile()
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val db = DesktopDatabase(File(root, "automation.db"))
        try {
            createAutomationStorage(db)
            val store = AutomationStore(db)
            val providerThread = AtomicReference<String>("")
            val repository =
                AutomationRepository(
                    scope = scope,
                    storeProvider = {
                        providerThread.set(Thread.currentThread().name)
                        store
                    },
                    ioDispatcher = dispatcher,
                    nowMillis = { 5_000L },
                )
            val saved =
                runBlocking {
                    repository.upsert(
                        rule(
                            id = "",
                            name = "Async",
                            action = AutomationActionKind.CONTINUE_PODCAST,
                            radioUuid = "",
                        )
                    )
                }
            assertNotNull(saved)
            assertTrue(providerThread.get() != Thread.currentThread().name)
            runBlocking {
                withTimeout(2_000) {
                    while (repository.rules.value.isEmpty()) delay(10)
                }
            }
            assertEquals(listOf("Async"), repository.rules.value.map { it.name })

            assertTrue(
                store.putRule(
                    rule(
                        id = "external",
                        name = "External",
                        position = 1,
                        action = AutomationActionKind.CONTINUE_PODCAST,
                        radioUuid = "",
                    )
                )
            )
            repository.refresh()
            runBlocking {
                withTimeout(2_000) {
                    while (repository.rules.value.size < 2) delay(10)
                }
            }
            assertEquals(listOf("Async", "External"), repository.rules.value.map { it.name })
        } finally {
            scope.cancel()
            dispatcher.close()
            executor.shutdownNow()
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun ensureLoadedRemainsFalseAfterFailureAndRetriesWhenStoreAppears() {
        val root = Files.createTempDirectory("mlib-automation-repo-retry").toFile()
        val db = DesktopDatabase(File(root, "automation.db"))
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            createAutomationStorage(db)
            val store = AutomationStore(db)
            assertTrue(
                store.putRule(
                    rule(
                        id = "cold",
                        name = "Cold",
                        action = AutomationActionKind.CONTINUE_PODCAST,
                        radioUuid = "",
                    )
                )
            )
            var available: AutomationStore? = null
            val repository =
                AutomationRepository(
                    scope = scope,
                    storeProvider = { available },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertFalse(repository.loaded.value)
            assertFalse(runBlocking { repository.ensureLoaded() })
            assertFalse(repository.loaded.value)
            assertTrue(repository.rules.value.isEmpty())

            available = store
            assertTrue(runBlocking { repository.ensureLoaded() })
            assertTrue(repository.loaded.value)
            assertEquals(listOf("cold"), repository.rules.value.map { it.id })
        } finally {
            scope.cancel()
            db.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun ensureLoadedCoalescesConcurrentColdStartLoads() = runBlocking {
        val root = Files.createTempDirectory("mlib-automation-repo-coalesce").toFile()
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val db = DesktopDatabase(File(root, "automation.db"))
        try {
            createAutomationStorage(db)
            val store = AutomationStore(db)
            assertTrue(
                store.putRule(
                    rule(
                        id = "coalesced",
                        name = "Coalesced",
                        action = AutomationActionKind.CONTINUE_PODCAST,
                        radioUuid = "",
                    )
                )
            )
            val calls = AtomicInteger()
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val firstAvailable = AtomicBoolean(true)
            val available = AtomicBoolean(false)
            val repository =
                AutomationRepository(
                    scope = scope,
                    storeProvider = {
                        calls.incrementAndGet()
                        if (!available.get()) {
                            null
                        } else {
                            if (firstAvailable.compareAndSet(true, false)) {
                                entered.countDown()
                                if (!release.await(5, TimeUnit.SECONDS)) {
                                    error("timed out waiting for release")
                                }
                            }
                            store
                        }
                    },
                    ioDispatcher = dispatcher,
                )
            withTimeout(2_000) { while (calls.get() < 1) delay(10) }
            available.set(true)
            val first = async(Dispatchers.Default) { repository.ensureLoaded() }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val second = async(Dispatchers.Default) { repository.ensureLoaded() }
            delay(50)
            release.countDown()
            assertTrue(first.await())
            assertTrue(second.await())
            assertEquals(2, calls.get())
            assertEquals(listOf("coalesced"), repository.rules.value.map { it.id })
        } finally {
            scope.cancel()
            dispatcher.close()
            executor.shutdownNow()
            db.close()
            root.deleteRecursively()
        }
    }

}
