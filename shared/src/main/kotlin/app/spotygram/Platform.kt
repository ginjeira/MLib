package app.spotygram

import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The host owns OS facilities; screens, catalog and playback rules use the same source. */
interface Platform {
    val filesDir: File
    val cacheDir: File
    /** App-owned directory for imported audio and embedded artwork copies. */
    val importsDir: File get() = File(filesDir, "imports")
    val fullOptics: Boolean
    val deviceModel: String
    val systemVersion: String
    val locale: Locale
    /** Device locale, independent of the app language; defaults to [locale]. */
    val deviceLocale: Locale get() = locale
    val releaseAbi: String
    val testDc: Boolean get() = false
    val wifi: Boolean
    val tdlib: TdClient
    /** Desktop builds reuse the shared UI but cannot provide the Android dual-engine overlap. */
    val isDesktop: Boolean get() = false

    /** True when [path] canonically resolves inside the app-owned imports directory. */
    fun ownsImportsPath(path: String): Boolean = TrackDeletion.isConfinedToImports(path, importsDir)

    fun preferences(name: String): Preferences
    fun string(id: Int, vararg arguments: Any?): String
    fun plural(id: Int, quantity: Int, vararg arguments: Any?): String
    fun openDatabase(
        name: String,
        version: Int,
        create: (SqlDatabase) -> Unit,
        upgrade: (SqlDatabase, Int, Int) -> Unit,
        opened: (SqlDatabase) -> Unit,
    ): SqlDatabase
    fun databaseKey(): String
    /** Device-local protected storage for the shared MLib CloudSync encryption key. */
    fun syncEncryptionKey(): ByteArray? = null
    fun storeSyncEncryptionKey(key: ByteArray) { error("Secure sync-key storage is unavailable") }
    fun clearSyncEncryptionKey() {}
    fun observeNetwork(onType: (String) -> Unit): AutoCloseable
    fun metadata(path: String, name: String = ""): AudioMetadata
    /**
     * Measures integrated loudness and true peak for [file], or returns null when the
     * host has no implementation or cannot decode the file. Desktop and server builds
     * return null until measured loudness is implemented there; Android decodes PCM
     * synchronously, so callers must run this off the main thread.
     */
    fun analyzeLoudness(file: java.io.File): LoudnessAnalysis? = null
    /**
     * Structured loudness analysis outcome. The default wraps [analyzeLoudness] so existing
     * hosts/fakes keep working: a result is [LoudnessAnalyzeOutcome.Success] and null is
     * treated as a genuinely unsupported input. Android overrides this to distinguish
     * permanent format failures from retryable I/O, interruption or codec errors.
     */
    fun analyzeLoudnessOutcome(file: java.io.File): LoudnessAnalyzeOutcome =
        analyzeLoudness(file)?.let { LoudnessAnalyzeOutcome.Success(it) }
            ?: LoudnessAnalyzeOutcome.Unsupported()
    /** Whether [analyzeLoudness] is implemented. Only Android decodes PCM today. */
    val supportsLoudnessAnalysis: Boolean get() = false
    fun analyzeCrossfadeEnvelope(file: java.io.File): TrackEnvelopeSummary? = null
    val supportsCrossfadeEnvelopeAnalysis: Boolean get() = false
    /**
     * Optional local beat/mix analysis. Android decodes the file synchronously and returns
     * the beat grid/confidence used by local Automix; hosts without a decoder return null.
     * Callers must run this off the main thread.
     */
    fun analyzeMixAnalysis(file: java.io.File): TrackMixAnalysis? = null
    /** Whether [analyzeMixAnalysis] is implemented. */
    val supportsMixAnalysis: Boolean get() = false
    val supportsAppLock: Boolean get() = false
    /** Re-encodes a picked image into a compact JPEG suitable for a stored cover. */
    fun prepareCoverImage(bytes: ByteArray, maxSize: Int = 512): ByteArray? = null
    fun openUrl(url: String)
    fun shareFile(file: java.io.File, mime: String) {}
    fun personalMessageLink(user: Long, message: Long, account: Long): String
    fun languageSettings(app: SpotygramApp)
    fun startDownloads(app: SpotygramApp)
    fun stopDownloads(app: SpotygramApp)
    fun startAudioTransfer(app: SpotygramApp) {}
    /**
     * Starts the combined metadata preview. The default keeps it in-process so desktop/server
     * builds continue while the app runs; Android overrides this with a foreground service.
     */
    fun startMetadataJob(app: SpotygramApp, providers: Set<String>) {
        app.scope.launch {
            app.runMetadataJob(providers)
            when (val state = app.metadataJob.value) {
                is MetadataJobState.Ready -> app.notices.tryEmit(tr(R.string.metadata_job_ready_title))
                is MetadataJobState.Failed -> app.notices.tryEmit(state.message)
                else -> Unit
            }
        }
    }
    fun cancelMetadataJob(app: SpotygramApp) {}
    /**
     * Starts the explicit loudness analysis. The default keeps it in-process so desktop and
     * server builds continue while the app runs; Android overrides this with a foreground
     * service. [trackIds] limits the run to specific tracks, otherwise all local tracks are
     * considered.
     */
    fun startLoudnessJob(app: SpotygramApp, trackIds: Set<String>? = null) {
        app.scope.launch { app.runLoudnessJob(trackIds) }
    }
    fun cancelLoudnessJob(app: SpotygramApp) {}
    fun installer(app: SpotygramApp): UpdateInstallation
    fun assetName(version: String, abi: String = releaseAbi): String
    fun logPlaybackError(code: String)
    /** Diagnostic log for the crossfade/gain handoff, visible with `adb logcat -s MLibCrossfade`. */
    fun logCrossfade(message: String) {}
}

/** Result of a host loudness analysis attempt. */
sealed class LoudnessAnalyzeOutcome {
    /** Measured result; [analysis] carries the BS.1770 values and optional envelope/mix. */
    data class Success(val analysis: LoudnessAnalysis) : LoudnessAnalyzeOutcome()

    /** Permanent unsupported input/format/mime; callers may cache [LoudnessStatus.UNSUPPORTED]. */
    data class Unsupported(val reason: String = "") : LoudnessAnalyzeOutcome()

    /**
     * Transient/retryable failure (missing or changing file, interruption, I/O or codec
     * hiccup). Callers cache [LoudnessStatus.ERROR] and retry with bounded backoff.
     */
    data class Retryable(val reason: String = "") : LoudnessAnalyzeOutcome()
}

data class AudioMetadata(
    val duration: Long,
    val title: String = "",
    val artist: String = "",
    val artwork: ByteArray? = null,
    val album: String = "",
    val year: String = "",
    val genre: String = "",
)

interface TdClient {
    fun createClientId(): Int
    fun send(client: Int, request: String)
    fun receive(timeout: Double): String?
    fun execute(request: String): String?
}

interface Preferences {
    fun contains(key: String): Boolean
    fun getString(key: String, default: String?): String?
    fun getBoolean(key: String, default: Boolean): Boolean
    fun getInt(key: String, default: Int): Int
    fun getLong(key: String, default: Long): Long
    fun getFloat(key: String, default: Float): Float
    fun edit(): Editor

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun putBoolean(key: String, value: Boolean): Editor
        fun putInt(key: String, value: Int): Editor
        fun putLong(key: String, value: Long): Editor
        fun putFloat(key: String, value: Float): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }
}

class Values : LinkedHashMap<String, Any?>() {
    fun put(key: String, value: String?) { super.put(key, value) }
    fun put(key: String, value: Int) { super.put(key, value) }
    fun put(key: String, value: Long) { super.put(key, value) }
}

interface SqlDatabase : AutoCloseable {
    fun execSQL(sql: String, arguments: Array<out Any?> = emptyArray())
    fun rawQuery(sql: String, arguments: Array<out String>?): SqlCursor
    fun update(table: String, values: Values, where: String, arguments: Array<out String>): Int
    fun delete(table: String, where: String?, arguments: Array<out String>?): Int
    fun insertOrThrow(table: String, nullColumnHack: String?, values: Values): Long
    fun insertWithOnConflict(table: String, nullColumnHack: String?, values: Values, conflict: Int): Long
    fun compileStatement(sql: String): SqlStatement
    fun beginTransaction()
    fun setTransactionSuccessful()
    fun endTransaction()

    companion object { const val CONFLICT_IGNORE = 4 }
}

interface SqlCursor : AutoCloseable {
    fun moveToFirst(): Boolean
    fun moveToNext(): Boolean
    fun getString(index: Int): String
    fun getInt(index: Int): Int
    fun getLong(index: Int): Long
}

interface SqlStatement : AutoCloseable {
    fun bindString(index: Int, value: String)
    fun bindLong(index: Int, value: Long)
    fun executeUpdateDelete(): Int
    fun executeInsert(): Long
}

inline fun <T> SqlDatabase.transaction(block: SqlDatabase.() -> T): T {
    beginTransaction()
    return try {
        val result = block()
        setTransactionSuccessful()
        result
    } finally { endTransaction() }
}

/** Posts after a player callback has settled, preserving Media3 timeline ordering. */
class MainTasks(private val scope: CoroutineScope) {
    private val jobs = mutableMapOf<Runnable, Job>()

    fun post(task: Runnable) = postDelayed(task, 0)
    fun postDelayed(task: Runnable, milliseconds: Long) {
        removeCallbacks(task)
        jobs[task] = scope.launch(Dispatchers.Main) {
            if (milliseconds > 0) delay(milliseconds)
            jobs.remove(task)
            task.run()
        }
    }
    fun removeCallbacks(task: Runnable) { jobs.remove(task)?.cancel() }
}
