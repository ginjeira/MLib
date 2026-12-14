package app.spotygram

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationStoreTest {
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
        createdAt: Long = 1_000L,
        updatedAt: Long = 2_000L,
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

    private fun withDb(block: (File, DesktopDatabase) -> Unit) {
        val root = Files.createTempDirectory("mlib-automation-store").toFile()
        val db = DesktopDatabase(File(root, "automation.db"))
        try {
            createAutomationStorage(db)
            block(root, db)
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    private fun rawInsert(
        db: SqlDatabase,
        id: String,
        position: Int = 0,
        name: String = "Raw",
        enabled: Int = 1,
        triggerKind: String = "CAR_CONNECTED",
        triggerParams: String = """{"daysMask":127}""",
        actionKind: String = "PLAY_FAVORITE_RADIO",
        actionParams: String = """{"radioUuid":"r","musicSource":"FAVORITES","shuffle":false,"carPresetKey":""}""",
        preset: String = "",
        createdAt: Long = 1_000L,
        updatedAt: Long = 2_000L,
    ) {
        db.execSQL(
            "INSERT OR REPLACE INTO automation_rules(id,name,enabled,position,trigger_kind,trigger_params,action_kind,action_params,preset,created_at,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(
                id,
                name,
                enabled,
                position,
                triggerKind,
                triggerParams,
                actionKind,
                actionParams,
                preset,
                createdAt,
                updatedAt,
            ),
        )
    }

    @Test
    fun roundTripsAllFieldsAndOptionalAction() = withDb { _, db ->
        val store = AutomationStore(db)
        val full =
            rule(
                id = "full",
                name = "Full Rule",
                enabled = true,
                position = 0,
                trigger = AutomationTriggerKind.TIME_WINDOW,
                daysMask = 0b1010101,
                startMinute = 480,
                endMinute = 1020,
                radioUuid = "radio-uuid",
                musicSource = AutomationMusicSource.PLAYLIST,
                playlistId = 42L,
                shuffle = true,
                carPresetKey = "rock",
                preset = "custom-preset",
                createdAt = 111L,
                updatedAt = 222L,
                action = AutomationActionKind.PLAY_FAVORITE_RADIO,
            )
        val inferred =
            rule(
                id = "inferred",
                name = "Inferred",
                enabled = false,
                position = 1,
                trigger = AutomationTriggerKind.WIFI_CONNECTED,
                daysMask = ALL_DAYS_MASK,
                startMinute = null,
                endMinute = null,
                radioUuid = "radio-2",
                musicSource = AutomationMusicSource.FAVORITES,
                playlistId = null,
                shuffle = false,
                carPresetKey = "",
                preset = "",
                createdAt = 0L,
                updatedAt = 0L,
                action = null,
            )
        assertTrue(store.putRule(full))
        assertTrue(store.putRule(inferred))
        val loaded = store.loadRules()
        assertEquals(listOf(full, inferred), loaded)
        assertNull(loaded[1].action)
    }

    @Test
    fun loadsSortedByPositionThenId() = withDb { _, db ->
        val store = AutomationStore(db)
        assertTrue(store.putRule(rule(id = "b", position = 2)))
        assertTrue(store.putRule(rule(id = "z", position = 0)))
        assertTrue(store.putRule(rule(id = "a", position = 0)))
        assertTrue(store.putRule(rule(id = "c", position = 1)))
        assertEquals(listOf("a", "z", "c", "b"), store.loadRules().map { it.id })
    }

    @Test
    fun skipsMalformedJsonAndUnknownEnumRowsSafely() = withDb { _, db ->
        val store = AutomationStore(db)
        rawInsert(db, id = "good")
        rawInsert(db, id = "bad-trigger", triggerKind = "NOT_A_TRIGGER")
        rawInsert(db, id = "bad-action", actionKind = "NOT_AN_ACTION")
        rawInsert(db, id = "bad-trigger-json", triggerParams = "{oops")
        rawInsert(db, id = "bad-action-json", actionParams = "[1,2]")
        rawInsert(db, id = "bad-name", name = "x".repeat(AUTOMATION_NAME_MAX_CHARS + 1))
        rawInsert(
            db,
            id = "unknown-music-source",
            actionParams = """{"radioUuid":"r","musicSource":"BOGUS","shuffle":"wrong","carPresetKey":123}""",
        )
        val loaded = store.loadRules()
        assertEquals(listOf("good", "unknown-music-source"), loaded.map { it.id })
        val robust = loaded.single { it.id == "unknown-music-source" }
        assertEquals(AutomationMusicSource.FAVORITES, robust.musicSource)
        assertFalse(robust.shuffle)
        assertEquals("", robust.carPresetKey)
    }

    @Test
    fun repairsMissingColumnsAndMetaTable() = withDb { root, db ->
        val store = AutomationStore(db)
        val kept =
            rule(
                id = "keep",
                action = AutomationActionKind.CONTINUE_PODCAST,
                radioUuid = "",
                musicSource = AutomationMusicSource.FAVORITES,
            )
        assertTrue(store.putRule(kept))
        db.execSQL("DROP INDEX IF EXISTS automation_rules_position")
        db.execSQL("ALTER TABLE automation_rules DROP COLUMN action_params")
        db.execSQL("ALTER TABLE automation_rules DROP COLUMN preset")
        db.execSQL("ALTER TABLE automation_rules DROP COLUMN updated_at")
        db.execSQL("DROP TABLE automation_meta")

        createAutomationStorage(db)
        val columns =
            db.rawQuery("PRAGMA table_info(automation_rules)", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }
        assertTrue(
            columns.containsAll(
                listOf(
                    "id",
                    "name",
                    "enabled",
                    "position",
                    "trigger_kind",
                    "trigger_params",
                    "action_kind",
                    "action_params",
                    "preset",
                    "created_at",
                    "updated_at",
                )
            )
        )
        val loaded = store.loadRules().single()
        assertEquals("keep", loaded.id)
        assertEquals(0L, loaded.updatedAt)
        assertEquals("", loaded.preset)
        val tables =
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
        assertTrue("automation_meta" in tables)
        assertFalse(store.travelModeEnabled())
        assertTrue(store.setTravelModeEnabled(true))
        assertEquals(true, store.travelModeEnabled())
    }

    @Test
    fun rebuildsTableMissingIdAndNormalizesDuplicateOrNegativePositions() = withDb { _, db ->
        val store = AutomationStore(db)
        db.execSQL("DROP TABLE automation_rules")
        db.execSQL("CREATE TABLE automation_rules(name TEXT)")
        db.execSQL("INSERT INTO automation_rules(name) VALUES('orphan')")
        createAutomationStorage(db)
        assertTrue(store.loadRules().isEmpty())
        assertTrue(store.putRule(rule(id = "after-rebuild")))

        db.execSQL("DELETE FROM automation_rules")
        rawInsert(db, id = "a", position = 0)
        rawInsert(db, id = "b", position = 0)
        rawInsert(db, id = "c", position = -5)
        rawInsert(db, id = "d", position = 2)
        createAutomationStorage(db)
        val loaded = store.loadRules()
        assertEquals(listOf("c", "a", "b", "d"), loaded.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), loaded.map { it.position })
        val storedPositions =
            db.rawQuery("SELECT id,position FROM automation_rules ORDER BY id", null).use { c ->
                buildMap { while (c.moveToNext()) put(c.getString(0), c.getInt(1)) }
            }
        assertEquals(mapOf("a" to 1, "b" to 2, "c" to 0, "d" to 3), storedPositions)
    }

    @Test
    fun capsAtFiftyRulesOnPutReplaceAndRepair() = withDb { _, db ->
        val store = AutomationStore(db)
        for (index in 0 until MAX_RULES) {
            assertTrue(
                store.putRule(
                    rule(
                        id = "rule-$index",
                        name = "Rule $index",
                        position = index,
                    )
                )
            )
        }
        assertFalse(store.putRule(rule(id = "overflow", name = "Overflow", position = MAX_RULES)))
        assertTrue(store.putRule(rule(id = "rule-0", name = "Updated", position = 0)))
        val loaded = store.loadRules()
        assertEquals(MAX_RULES, loaded.size)
        assertEquals("Updated", loaded.first { it.id == "rule-0" }.name)

        val extra = (0 until MAX_RULES + 5).map {
            rule(id = "replace-$it", name = "Replace $it", position = it)
        }
        assertFalse(store.replaceRules(extra))
        assertEquals(MAX_RULES, store.loadRules().size)
        assertEquals(MAX_RULES, store.count())
        val replacement = extra.take(MAX_RULES)
        assertTrue(store.replaceRules(replacement))
        assertEquals(MAX_RULES, store.loadRules().size)
        assertEquals(MAX_RULES, store.count())

        db.execSQL("DELETE FROM automation_rules")
        for (index in 0 until MAX_RULES + 7) {
            rawInsert(db, id = "raw-$index", position = index)
        }
        createAutomationStorage(db)
        assertEquals(MAX_RULES, store.loadRules().size)
        assertEquals(MAX_RULES, store.count())
    }

    @Test
    fun deleteReplaceAndReopenPersistRulesAndTravelFlag() {
        val root = Files.createTempDirectory("mlib-automation-reopen").toFile()
        try {
            val dbFile = File(root, "automation.db")
            val first = DesktopDatabase(dbFile)
            try {
                createAutomationStorage(first)
                val store = AutomationStore(first)
                assertTrue(store.putRule(rule(id = "a", position = 0)))
                assertTrue(store.putRule(rule(id = "b", position = 1)))
                assertTrue(store.putRule(rule(id = "c", position = 2)))
                assertTrue(store.deleteRule("b"))
                assertFalse(store.deleteRule("b"))
                assertFalse(store.deleteRule("  "))
                assertTrue(store.replaceRules(listOf(rule(id = "c", position = 0), rule(id = "a", position = 1)), travelModeEnabled = true))
                assertTrue(store.travelModeEnabled())
            } finally {
                first.close()
            }
            val second = DesktopDatabase(dbFile)
            try {
                createAutomationStorage(second)
                val store = AutomationStore(second)
                val loaded = store.loadRules()
                assertEquals(listOf("c", "a"), loaded.map { it.id })
                assertEquals(listOf(0, 1), loaded.map { it.position })
                assertTrue(store.travelModeEnabled())
                assertTrue(store.clearRules())
                assertTrue(store.loadRules().isEmpty())
                assertTrue(store.clear())
                assertTrue(store.loadRules().isEmpty())
                assertFalse(store.travelModeEnabled())
            } finally {
                second.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun travelModeFlagDefaultsFalseAndParsesStoredValues() = withDb { _, db ->
        val store = AutomationStore(db)
        assertFalse(store.travelModeEnabled())
        assertTrue(store.setTravelModeEnabled(true))
        assertTrue(store.travelModeEnabled())
        assertTrue(store.setTravelModeEnabled(false))
        assertFalse(store.travelModeEnabled())
        db.execSQL(
            "INSERT OR REPLACE INTO automation_meta(key,value) VALUES('travel_mode_enabled','true')"
        )
        assertTrue(store.travelModeEnabled())
        db.execSQL(
            "INSERT OR REPLACE INTO automation_meta(key,value) VALUES('travel_mode_enabled','garbage')"
        )
        assertFalse(store.travelModeEnabled())
    }

    @Test
    fun countAndCapacityIgnoreMalformedRowsAndTrimIdsConsistently() = withDb { _, db ->
        val store = AutomationStore(db)
        for (index in 0 until MAX_RULES - 1) {
            assertTrue(
                store.putRule(
                    rule(
                        id = "rule-$index",
                        name = "Rule $index",
                        position = index,
                    )
                )
            )
        }
        for (index in 0 until 5) {
            rawInsert(db, id = "bad-$index", triggerKind = "NOT_A_TRIGGER", position = 100 + index)
        }
        assertEquals(MAX_RULES - 1, store.count())
        assertTrue(
            store.putRule(
                rule(
                    id = "  last  ",
                    name = "Last",
                    position = MAX_RULES - 1,
                )
            )
        )
        assertEquals(MAX_RULES, store.count())
        assertEquals("last", store.loadRules().last().id)
        assertFalse(
            store.putRule(
                rule(id = "overflow", name = "Overflow", position = MAX_RULES)
            )
        )
        assertEquals(MAX_RULES, store.count())
        assertTrue(store.deleteRule("  last  "))
        assertEquals(MAX_RULES - 1, store.count())
    }

    @Test
    fun repairDeletesInvalidRowsAndNormalizesTrimmedIds() = withDb { _, db ->
        val store = AutomationStore(db)
        rawInsert(db, id = "good", name = "Good", position = 0)
        rawInsert(db, id = "bad", name = "Bad", triggerKind = "NOT_A_TRIGGER", position = 1)
        rawInsert(db, id = " spaced ", name = "Spaced", position = 2)
        createAutomationStorage(db)
        val loaded = store.loadRules()
        assertEquals(listOf("good", "spaced"), loaded.map { it.id })
        assertEquals(listOf(0, 1), loaded.map { it.position })
        assertEquals(2, store.count())
        val storedIds =
            db.rawQuery("SELECT id FROM automation_rules ORDER BY position", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
        assertEquals(listOf("good", "spaced"), storedIds)
    }

    @Test
    fun closedOrUninitializedDatabaseNeverThrows() {
        val root = Files.createTempDirectory("mlib-automation-errors").toFile()
        try {
            val empty = DesktopDatabase(File(root, "empty.db"))
            try {
                val store = AutomationStore(empty)
                assertTrue(store.loadRules().isEmpty())
                assertFalse(store.putRule(rule()))
                assertFalse(store.deleteRule("rule-1"))
                assertFalse(store.replaceRules(listOf(rule())))
                assertFalse(store.travelModeEnabled())
                assertFalse(store.setTravelModeEnabled(true))
                assertFalse(store.clearRules())
                assertFalse(store.clear())
                assertEquals(0, store.count())
                assertNull(store.loadRulesOrNull())
                assertNull(store.travelModeEnabledOrNull())
            } finally {
                empty.close()
            }

            val closed = DesktopDatabase(File(root, "closed.db"))
            createAutomationStorage(closed)
            val store = AutomationStore(closed)
            closed.close()
            assertTrue(store.loadRules().isEmpty())
            assertFalse(store.putRule(rule()))
            assertFalse(store.deleteRule("rule-1"))
            assertFalse(store.replaceRules(listOf(rule())))
            assertFalse(store.travelModeEnabled())
            assertFalse(store.setTravelModeEnabled(true))
            assertFalse(store.clear())
        } finally {
            root.deleteRecursively()
        }
    }
}
