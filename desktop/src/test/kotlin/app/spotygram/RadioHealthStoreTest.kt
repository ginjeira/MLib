package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RadioHealthStoreTest {
    @Test
    fun successExpiresAfterTwentyFourHours() {
        var now = 1_000L
        val store = RadioHealthStore(nowMillis = { now })
        store.record("browser:u1", RadioHealth(RadioHealthStatus.HEALTHY, "https://x", 1_000L))

        assertEquals(RadioHealthStatus.HEALTHY, store.status("browser:u1", "https://x"))
        now += RadioHealthStore.SUCCESS_TTL_MILLIS - 1
        assertEquals(RadioHealthStatus.HEALTHY, store.status("browser:u1", "https://x"))
        now += 2
        assertEquals(RadioHealthStatus.UNKNOWN, store.status("browser:u1", "https://x"))
    }

    @Test
    fun failureExpiresAfterFifteenMinutes() {
        var now = 1_000L
        val store = RadioHealthStore(nowMillis = { now })
        store.record(
            "browser:u1",
            RadioHealth(RadioHealthStatus.UNHEALTHY, "https://x", 1_000L, "status"),
        )

        assertEquals(RadioHealthStatus.UNHEALTHY, store.status("browser:u1", "https://x"))
        now += RadioHealthStore.FAILURE_TTL_MILLIS - 1
        assertEquals(RadioHealthStatus.UNHEALTHY, store.status("browser:u1", "https://x"))
        now += 2
        assertEquals(RadioHealthStatus.UNKNOWN, store.status("browser:u1", "https://x"))
    }

    @Test
    fun urlChangesInvalidateTheEntry() {
        val store = RadioHealthStore(nowMillis = { 1_000L })
        store.record("browser:u1", RadioHealth(RadioHealthStatus.HEALTHY, "https://old", 1_000L))

        assertNull(store.get("browser:u1", "https://new"))
        assertEquals(RadioHealthStatus.UNKNOWN, store.status("browser:u1", "https://new"))
    }

    @Test
    fun entriesPersistAcrossInstances() {
        val prefs = LocalPreferences()
        val first = RadioHealthStore(prefs, nowMillis = { 1_000L })
        first.record(
            "browser:u1",
            RadioHealth(RadioHealthStatus.HEALTHY, "https://x", 1_000L),
        )

        val second = RadioHealthStore(prefs, nowMillis = { 1_000L })
        assertEquals(
            RadioHealthStatus.HEALTHY,
            second.status("browser:u1", "https://x"),
        )
    }

    @Test
    fun unknownAndInvalidKeysAreNotStored() {
        val store = RadioHealthStore(nowMillis = { 1_000L })
        store.record("", RadioHealth(RadioHealthStatus.HEALTHY, "https://x"))
        store.record("browser:u1", RadioHealth())
        assertEquals(RadioHealthStatus.UNKNOWN, store.status("browser:u1", "https://x"))
    }
}

private class LocalPreferences : Preferences {
    val values = mutableMapOf<String, Any?>()

    override fun contains(key: String) = values.containsKey(key)
    override fun getString(key: String, default: String?) = values[key] as? String ?: default
    override fun getBoolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
    override fun getInt(key: String, default: Int) = values[key] as? Int ?: default
    override fun getLong(key: String, default: Long) = values[key] as? Long ?: default
    override fun getFloat(key: String, default: Float) = values[key] as? Float ?: default

    override fun edit(): Preferences.Editor = object : Preferences.Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun remove(key: String) = apply { values.remove(key) }
        override fun clear() = apply { values.clear() }
        override fun commit() = true
        override fun apply() = Unit
    }
}
