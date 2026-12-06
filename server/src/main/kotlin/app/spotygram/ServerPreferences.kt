package app.spotygram

import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.json.JSONObject

/** Atomic JSON preference files for the server profile. */
class ServerPreferences(private val file: File) : Preferences {
    private val lock = Any()
    private val writeLock = Any()
    private val values = mutableMapOf<String, Any>()
    private val writer: ExecutorService =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "MLib server settings").apply { isDaemon = true }
        }
    private var revision = 0L
    private var persistedRevision = 0L

    init {
        if (file.isFile) {
            // A pre-existing preferences file may predate the private-mode
            // hardening; tighten it before parsing so a corrupt file is also
            // left inaccessible to other users.
            FileSecurity.setPrivateFile(file)
            val data = JSONObject(file.readText())
            data.keys().forEach { key -> values[key] = data.get(key) }
        }
    }

    override fun contains(key: String) = synchronized(lock) { key in values }
    override fun getString(key: String, default: String?) = synchronized(lock) { values[key] as? String ?: default }
    override fun getBoolean(key: String, default: Boolean) = synchronized(lock) { values[key] as? Boolean ?: default }
    override fun getInt(key: String, default: Int) = synchronized(lock) { (values[key] as? Number)?.toInt() ?: default }
    override fun getLong(key: String, default: Long) = synchronized(lock) { (values[key] as? Number)?.toLong() ?: default }
    override fun getFloat(key: String, default: Float) = synchronized(lock) { (values[key] as? Number)?.toFloat() ?: default }
    override fun edit(): Preferences.Editor = Editor()

    private enum class PersistOutcome { Written, Failed }

    private fun persist(ticket: Long, snapshot: Map<String, Any>): PersistOutcome =
        synchronized(writeLock) {
            val currentRevision = synchronized(lock) { revision }
            if (currentRevision != ticket) {
                // A newer snapshot superseded this ticket. If that newer state
                // already reached disk, this edit is safe to report as written:
                // its change is either on disk or superseded by a later one.
                if (persistedRevision >= currentRevision) {
                    return@synchronized PersistOutcome.Written
                }
                // The newer state is still in memory only. Write it now so a
                // stale ticket cannot leave the file behind the latest values.
                val latest = synchronized(lock) { values.toMap() }
                return@synchronized write(currentRevision, latest)
            }
            if (persistedRevision >= ticket) return@synchronized PersistOutcome.Written
            write(ticket, snapshot)
        }

    private fun write(ticket: Long, snapshot: Map<String, Any>): PersistOutcome =
        try {
            FileSecurity.writeAtomically(
                file,
                JSONObject(snapshot).toString().toByteArray(Charsets.UTF_8),
            )
            persistedRevision = ticket
            PersistOutcome.Written
        } catch (_: Exception) {
            PersistOutcome.Failed
        }

    private fun snapshot(
        cleared: Boolean,
        changes: Map<String, Any?>,
    ): Pair<Long, Map<String, Any>> = synchronized(lock) {
        if (cleared) values.clear()
        changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
        ++revision to values.toMap()
    }

    /** Test seam: captures a revision as an editor would, without persisting. */
    internal fun snapshotForTest(changes: Map<String, Any?>): Pair<Long, Map<String, Any>> =
        snapshot(cleared = false, changes = changes)

    /** Test seam: exercises the persistence outcome for a captured revision. */
    internal fun persistForTest(ticket: Long, snapshot: Map<String, Any>): Boolean =
        persist(ticket, snapshot) == PersistOutcome.Written

    private inner class Editor : Preferences.Editor {
        private val changes = mutableMapOf<String, Any?>()
        private var cleared = false
        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun remove(key: String) = apply { changes[key] = null }
        override fun clear() = apply { cleared = true }

        private fun snapshot(): Pair<Long, Map<String, Any>> = snapshot(cleared, changes)

        override fun commit(): Boolean {
            val (ticket, copy) = snapshot()
            return persist(ticket, copy) == PersistOutcome.Written
        }

        override fun apply() {
            val (ticket, copy) = snapshot()
            writer.execute {
                if (persist(ticket, copy) == PersistOutcome.Failed) {
                    System.err.println("MLib server preferences could not be saved")
                }
            }
        }
    }
}
