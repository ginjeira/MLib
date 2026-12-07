package app.spotygram

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

data class UpdateState(
    val automatic: Boolean = true,
    val checking: Boolean = false,
    val version: String = "",
    val dismissed: String = "",
    val result: Int = 0,
    val lastChecked: Long = 0,
)

// Foreground checks run on every open and periodically while the UI is visible.
// ETag/304 makes repeat checks cheap, but GitHub's unauthenticated limit is 60/h,
// so a 15-minute period keeps automatic checks well below the ceiling.
internal const val UPDATE_PERIODIC_INTERVAL_MILLIS = 15L * 60 * 1000
internal const val UPDATE_FAILURE_BACKOFF_MILLIS = 10L * 60 * 1000

internal data class UpdateCheckGate(
    val allowed: Boolean,
    val rateLimited: Boolean = false,
)

/**
 * Automatic checks are not gated by a previous success: a foreground open or the periodic
 * foreground timer must be able to detect a release published minutes after the last check.
 * Only a recent failure backoff and GitHub's Retry-After can suppress them.
 */
internal fun updateCheckGate(
    manual: Boolean,
    automatic: Boolean,
    now: Long,
    lastFailure: Long,
    retryAfter: Long,
): UpdateCheckGate {
    if (now < retryAfter) return UpdateCheckGate(allowed = false, rateLimited = manual)
    if (!manual) {
        if (!automatic) return UpdateCheckGate(allowed = false)
        if (lastFailure > 0 && now - lastFailure < UPDATE_FAILURE_BACKOFF_MILLIS) {
            return UpdateCheckGate(allowed = false)
        }
    }
    return UpdateCheckGate(allowed = true)
}

/** An automatic check announces a version once, unless the user dismissed that same version. */
internal fun shouldNotifyAutomaticUpdate(
    manual: Boolean,
    available: String,
    dismissed: String,
    notified: String,
): Boolean =
    !manual &&
        available.isNotEmpty() &&
        available != dismissed &&
        available != notified

internal sealed interface LastCheckedAge {
    data object Never : LastCheckedAge
    data object JustNow : LastCheckedAge
    data class Minutes(val minutes: Long) : LastCheckedAge
    data class Hours(val hours: Long) : LastCheckedAge
    data class Days(val days: Long) : LastCheckedAge
}

/** Classifies the time since the last check for the concise settings label. */
internal fun lastCheckedAge(lastChecked: Long, now: Long): LastCheckedAge {
    if (lastChecked <= 0) return LastCheckedAge.Never
    val elapsed = (now - lastChecked).coerceAtLeast(0)
    return when {
        elapsed < 60_000 -> LastCheckedAge.JustNow
        elapsed < 3_600_000 -> LastCheckedAge.Minutes(elapsed / 60_000)
        elapsed < 86_400_000 -> LastCheckedAge.Hours(elapsed / 3_600_000)
        else -> LastCheckedAge.Days(elapsed / 86_400_000)
    }
}

/** Foreground update check with manual retry and explicit error reporting. */
class AppUpdates(private val app: SpotygramApp) {
    private val prefs = app.getSharedPreferences("updates")
    val installer by lazy { app.platform.installer(app) }
    val showSettings = MutableStateFlow(false)
    var asset: UpdateAsset? = UpdateAsset.fromJson(prefs.getString("asset", null))
        private set

    val state = MutableStateFlow(
        UpdateState(
            automatic = prefs.getBoolean("automatic", true),
            version = newer(prefs.getString("version", "").orEmpty()),
            dismissed = prefs.getString("dismissed", "").orEmpty(),
            lastChecked = prefs.getLong("attempt", 0),
        )
    )

    fun automatic(enabled: Boolean) {
        prefs.edit().putBoolean("automatic", enabled).apply()
        state.value = state.value.copy(automatic = enabled)
        if (enabled) check(manual = true)
    }

    fun dismiss(version: String = state.value.version) {
        prefs.edit().putString("dismissed", version).apply()
        state.value = state.value.copy(dismissed = version)
    }

    fun openRelease() {
        val version = state.value.version
        if (newer(version).isEmpty()) return
        try {
            app.platform.openUrl("https://github.com/ginjeira/MLib/releases/tag/v$version")
        } catch (_: Exception) {
            app.notices.tryEmit(tr(R.string.update_no_browser))
        }
    }

    // Manual checks bypass the local failure backoff. GitHub's Retry-After remains respected.
    fun check(manual: Boolean = false) {
        if (state.value.checking) return
        val now = System.currentTimeMillis()
        val gate =
            updateCheckGate(
                manual = manual,
                automatic = state.value.automatic,
                now = now,
                lastFailure = prefs.getLong("failure", 0),
                retryAfter = prefs.getLong("retry_after", 0),
            )
        if (!gate.allowed) {
            if (gate.rateLimited) {
                state.value = state.value.copy(result = R.string.update_rate_limited)
            }
            return
        }
        prefs.edit().putLong("attempt", now).apply()
        state.value = state.value.copy(checking = true, result = 0, lastChecked = now)
        app.scope.launch {
            try {
                val version = withContext(Dispatchers.IO) { fetch(now) }
                prefs.edit().putLong("success", now).putLong("failure", 0).commit()
                val available = newer(version)
                state.value = state.value.copy(
                    version = available,
                    result = if (manual && available.isEmpty()) R.string.update_current else 0,
                )
                val notified = prefs.getString("notified", "").orEmpty()
                if (
                    shouldNotifyAutomaticUpdate(
                        manual = manual,
                        available = available,
                        dismissed = state.value.dismissed,
                        notified = notified,
                    )
                ) {
                    prefs.edit().putString("notified", available).apply()
                    app.notices.tryEmit(tr(R.string.update_available, available))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                prefs.edit().putLong("failure", now).commit()
                val message = when (e) {
                    is SocketTimeoutException -> R.string.update_timeout
                    is IOException -> R.string.update_connection_failed
                    is UpdateCheckException -> e.messageId
                    else -> R.string.update_invalid_response
                }
                state.value = state.value.copy(result = message)
            } finally {
                state.value = state.value.copy(checking = false)
            }
        }
    }

    private fun fetch(now: Long): String {
        val connection = URL("https://api.github.com/repos/ginjeira/MLib/releases/latest")
            .openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 7_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("User-Agent", "MLib/${BuildConfig.VERSION_NAME}")
            prefs.getString("etag", null)?.takeIf { asset != null }?.let {
                connection.setRequestProperty("If-None-Match", it)
            }
            val code = connection.responseCode
            if (code == 304) return prefs.getString("version", "").orEmpty()
            if (code == 403 || code == 429) {
                val seconds = connection.getHeaderField("Retry-After")?.toLongOrNull()
                val reset = connection.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()
                val until = maxOf(
                    now + 3_600_000L,
                    now + (seconds ?: 0).coerceIn(0, 86_400) * 1000,
                    (reset ?: 0).coerceIn(0, (now + 86_400_000L) / 1000) * 1000,
                )
                prefs.edit().putLong("retry_after", until).commit()
                throw UpdateCheckException(R.string.update_rate_limited)
            }
            if (code != 200) throw UpdateCheckException(R.string.update_server_error)
            val data = connection.inputStream.use { input ->
                val buffer = ByteArray(262_144)
                var length = 0
                while (length < buffer.size) {
                    val count = input.read(buffer, length, buffer.size - length)
                    if (count == -1) break
                    length += count
                }
                if (length == buffer.size) throw UpdateCheckException(R.string.update_invalid_response)
                String(buffer, 0, length, Charsets.UTF_8)
            }
            val release = try { JSONObject(data) } catch (_: Exception) {
                throw UpdateCheckException(R.string.update_invalid_response)
            }
            if (release.optBoolean("draft") || release.optBoolean("prerelease"))
                throw UpdateCheckException(R.string.update_invalid_response)
            val tag = release.optString("tag_name")
            if (!tag.startsWith("v") || parts(tag.drop(1)) == null)
                throw UpdateCheckException(R.string.update_invalid_response)
            val version = tag.drop(1)
            val assets = release.optJSONArray("assets")
                ?: throw UpdateCheckException(R.string.update_asset_missing)
            val selected = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull {
                it.optString("name") == app.platform.assetName(version) &&
                    it.optString("state") == "uploaded" && it.optLong("size") > 0
            } ?: throw UpdateCheckException(R.string.update_asset_missing)
            val candidate = UpdateAsset(
                version,
                selected.getLong("size"),
                selected.getString("digest").removePrefix("sha256:"),
                app.platform.releaseAbi,
            )
            if (!candidate.valid()) throw UpdateCheckException(R.string.update_invalid_response)
            if (!prefs.edit().putString("version", version).putString("asset", candidate.toJson())
                    .putString("etag", connection.getHeaderField("ETag"))
                    .putLong("retry_after", 0).commit())
                throw UpdateCheckException(R.string.update_storage_failed)
            asset = candidate
            return version
        } finally {
            connection.disconnect()
        }
    }

    private fun parts(version: String): List<Int>? {
        if (!Regex("[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}").matches(version)) return null
        return version.split('.').map { it.toInt() }
    }

    private fun newer(version: String): String {
        val candidate = parts(version) ?: return ""
        val installed = parts(BuildConfig.VERSION_NAME) ?: return ""
        for (i in 0..2) {
            if (candidate[i] > installed[i]) return version
            if (candidate[i] < installed[i]) return ""
        }
        return ""
    }

    private class UpdateCheckException(val messageId: Int) : Exception()
}
