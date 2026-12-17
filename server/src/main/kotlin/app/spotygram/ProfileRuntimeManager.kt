package app.spotygram

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Lazy per-profile runtime registry with single-active-runtime serialization.
 *
 * The shared Spotygram stack still has process singletons (AppText/Knowledge) and TDLib's
 * global receive loop. Wave 3 therefore allows only one active SpotygramApp/platform/TDLib
 * session per server process: switching closes the previous runtime/telegram cleanly before
 * opening the next profile's directories. Profile directories persist across switches.
 *
 * A per-profile mutex serializes actions within one profile; the global runtime mutex
 * serializes activation/switching and active operations across profiles. Runtime creation
 * is strictly lazy: status GET and gated incomplete product requests never call this class.
 */
class ProfileRuntimeManager(
    private val config: ServerConfig,
    private val runtimeFactory: (Long, ServerPlatform) -> OnboardingRuntime =
        { profileId, platform -> RealOnboardingRuntime(profileId, platform, config) },
    override val cloudSyncRestoreSupported: Boolean = true,
) : OnboardingRuntimeProvider {
    private data class ActiveRuntime(
        val profileId: Long,
        val runtime: OnboardingRuntime,
        val platform: ServerPlatform,
    )

    private val globalMutex = Mutex()
    private val profileMutexes = ConcurrentHashMap<Long, Mutex>()
    private val activeLock = Any()
    @Volatile private var active: ActiveRuntime? = null
    private val cacheLock = Any()
    private val caches = ConcurrentHashMap<Long, MediaCache>()
    @Volatile private var runtimeOpenedListener: ((Long) -> Unit)? = null
    @Volatile private var closed = false

    override fun setRuntimeOpenedListener(listener: (Long) -> Unit) {
        runtimeOpenedListener = listener
    }

    override fun peekRuntime(profileId: Long): OnboardingRuntime? =
        synchronized(activeLock) {
            val current = active
            if (current != null && current.profileId == profileId) current.runtime else null
        }

    /** Test seam: number of live runtime media caches, keyed per profile. */
    internal fun cachedProfileIds(): Set<Long> = caches.keys.toSet()

    override suspend fun <T> withRuntime(
        profileId: Long,
        block: suspend (OnboardingRuntime) -> T,
    ): T {
        check(!closed) { "Profile runtime manager is closed" }
        val profileMutex = profileMutexes.computeIfAbsent(profileId) { Mutex() }
        var openedNow = false
        try {
            return profileMutex.withLock {
                globalMutex.withLock {
                    val current = ensureActiveLocked(profileId)
                    openedNow = current.first
                    block(current.second.runtime)
                }
            }
        } finally {
            if (openedNow) {
                runtimeOpenedListener?.let { listener ->
                    runCatching { listener(profileId) }
                }
            }
        }
    }

    private suspend fun ensureActiveLocked(profileId: Long): Pair<Boolean, ActiveRuntime> {
        val current = active
        if (current != null && current.profileId == profileId) {
            return false to current
        }
        if (current != null) {
            closeActive(current)
        }
        ServerDataMigrator.migrate(config)
        val platform = ServerPlatform.forProfile(config, profileId)
        val runtime = runtimeFactory(profileId, platform)
        try {
            runtime.open()
        } catch (error: Throwable) {
            runCatching { runtime.close() }
            runCatching { (platform.tdlib as? ServerTdClient)?.close() }
            throw error
        }
        val created = ActiveRuntime(profileId, runtime, platform)
        synchronized(activeLock) { active = created }
        if (runtime is RealOnboardingRuntime) {
            val cache =
                synchronized(cacheLock) {
                    caches.remove(profileId)?.close()
                    MediaCache(
                        config,
                        ProfileMediaSource(runtime.app, config.profileRoot(profileId)),
                    ).also { it.start() }
                        .also { caches[profileId] = it }
                }
            @Suppress("UNUSED_VARIABLE") val initialized = cache
        }
        return true to created
    }

    private suspend fun closeActive(target: ActiveRuntime) {
        synchronized(activeLock) {
            if (active === target) active = null
        }
        runCatching { target.runtime.close() }
        runCatching { (target.platform.tdlib as? ServerTdClient)?.close() }
        synchronized(cacheLock) { caches[target.profileId]?.close() }
    }

    private fun mediaCacheFor(profileId: Long, runtime: RealOnboardingRuntime): MediaCache {
        synchronized(cacheLock) {
            caches[profileId]?.let { return it }
            return MediaCache(
                config,
                ProfileMediaSource(runtime.app, config.profileRoot(profileId)),
            )
                .also { it.start() }
                .also { caches[profileId] = it }
        }
    }

    suspend fun tracks(profileId: Long): List<Track> =
        withRuntime(profileId) { runtime ->
            (runtime as? RealOnboardingRuntime)?.app?.library?.state?.value?.tracks.orEmpty()
        }

    suspend fun telegramReady(profileId: Long): Boolean =
        withRuntime(profileId) { runtime ->
            val real = runtime as? RealOnboardingRuntime ?: return@withRuntime false
            val result = real.ensureTelegramReady()
            val auth = result.auth ?: real.telegramAuthState()
            auth?.type == "authorizationStateReady"
        }

    suspend fun acquire(profileId: Long, trackId: String): MediaCache.AcquireResult =
        withRuntime(profileId) { runtime ->
            val real = runtime as? RealOnboardingRuntime
                ?: return@withRuntime MediaCache.AcquireResult.Unavailable
            mediaCacheFor(profileId, real).acquire(trackId)
        }

    fun release(profileId: Long, entry: MediaCache.Entry) {
        val cache = synchronized(cacheLock) { caches[profileId] } ?: return
        runCatching { cache.release(entry) }
    }

    suspend fun close() {
        if (closed) return
        closed = true
        globalMutex.withLock {
            active?.let { runCatching { closeActive(it) } }
            synchronized(activeLock) { active = null }
            synchronized(cacheLock) {
                caches.values.forEach { runCatching { it.close() } }
                caches.clear()
            }
        }
    }
}
