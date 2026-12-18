package app.spotygram

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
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
 * A per-profile mutex serializes actions within one profile; [globalMutex] guards the active
 * runtime/lease counters only for short state transitions, while [withRuntimeLease] pins the
 * active runtime for the duration of a block without holding it. Profile switches and close
 * wait for active leases to drain outside [globalMutex]. Runtime creation is strictly lazy:
 * status GET and gated incomplete product requests never call this class.
 */
class ProfileRuntimeManager(
    private val config: ServerConfig,
    private val runtimeFactory: (Long, ServerPlatform) -> OnboardingRuntime =
        { profileId, platform -> RealOnboardingRuntime(profileId, platform, config) },
    override val cloudSyncRestoreSupported: Boolean = true,
) : OnboardingRuntimeProvider {
    private class ActiveRuntime(
        val profileId: Long,
        val runtime: OnboardingRuntime,
        val platform: ServerPlatform,
    ) {
        var retiring: Boolean = false
    }

    private class LeaseHandle(val runtime: ActiveRuntime, val openedNow: Boolean)

    private val globalMutex = Mutex()
    private val transitionMutex = Mutex()
    private val profileMutexes = ConcurrentHashMap<Long, Mutex>()
    @Volatile private var active: ActiveRuntime? = null
    private var activeLeases = 0
    private var leaseDrained: CompletableDeferred<Unit>? = null
    private val cacheLock = Any()
    private val caches = ConcurrentHashMap<Long, MediaCache>()
    @Volatile private var runtimeOpenedListener: ((Long) -> Unit)? = null
    @Volatile private var closed = false

    override fun setRuntimeOpenedListener(listener: (Long) -> Unit) {
        runtimeOpenedListener = listener
    }

    override fun peekRuntime(profileId: Long): OnboardingRuntime? {
        val current = active
        return if (current != null && current.profileId == profileId) current.runtime else null
    }

    /** Test seam: number of live runtime media caches, keyed per profile. */
    internal fun cachedProfileIds(): Set<Long> = caches.keys.toSet()

    override suspend fun <T> withRuntime(
        profileId: Long,
        block: suspend (OnboardingRuntime) -> T,
    ): T {
        check(!closed) { "Profile runtime manager is closed" }
        val profileMutex = profileMutexes.computeIfAbsent(profileId) { Mutex() }
        return profileMutex.withLock { withRuntimeLease(profileId, block) }
    }

    /**
     * Pins the active runtime for [profileId] without holding the global state mutex while
     * [block] runs. Concurrent leases for the same profile are allowed; a profile switch or
     * [close] waits outside [globalMutex] until the active lease count drains to zero.
     */
    override suspend fun <T> withRuntimeLease(
        profileId: Long,
        block: suspend (OnboardingRuntime) -> T,
    ): T {
        check(!closed) { "Profile runtime manager is closed" }
        var openedNow = false
        val handle = acquireLease(profileId).also { openedNow = it.openedNow }
        try {
            return block(handle.runtime.runtime)
        } finally {
            releaseLease()
            if (openedNow) {
                runtimeOpenedListener?.let { listener ->
                    runCatching { listener(profileId) }
                }
            }
        }
    }

    private suspend fun acquireLease(profileId: Long): LeaseHandle {
        check(!closed) { "Profile runtime manager is closed" }
        var fast: ActiveRuntime? = null
        globalMutex.withLock {
            check(!closed) { "Profile runtime manager is closed" }
            val current = active
            if (current != null && current.profileId == profileId && !current.retiring) {
                activeLeases++
                fast = current
            }
        }
        fast?.let { return LeaseHandle(it, openedNow = false) }

        return transitionMutex.withLock {
            check(!closed) { "Profile runtime manager is closed" }
            var chosen: ActiveRuntime? = null
            globalMutex.withLock {
                check(!closed) { "Profile runtime manager is closed" }
                val current = active
                if (current != null && current.profileId == profileId && !current.retiring) {
                    activeLeases++
                    chosen = current
                }
            }
            chosen?.let { return@withLock LeaseHandle(it, openedNow = false) }

            var old: ActiveRuntime? = null
            var waiter: CompletableDeferred<Unit>? = null
            globalMutex.withLock {
                val current = active
                if (current != null) {
                    current.retiring = true
                    old = current
                    if (activeLeases > 0) {
                        waiter =
                            leaseDrained
                                ?: CompletableDeferred<Unit>().also { leaseDrained = it }
                    } else {
                        active = null
                        leaseDrained = null
                    }
                }
            }
            waiter?.let { drain ->
                drain.await()
                globalMutex.withLock {
                    if (active === old && activeLeases == 0) {
                        active = null
                        leaseDrained = null
                    }
                }
            }
            old?.let { closeRuntime(it) }

            check(!closed) { "Profile runtime manager is closed" }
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
            var installed = false
            globalMutex.withLock {
                if (!closed) {
                    active = created
                    activeLeases = 1
                    leaseDrained = null
                    installed = true
                }
            }
            if (!installed) {
                closeRuntime(created)
                throw IllegalStateException("Profile runtime manager is closed")
            }
            try {
                setupMediaCache(created)
            } catch (error: Throwable) {
                globalMutex.withLock {
                    if (active === created) {
                        active = null
                        activeLeases = 0
                        leaseDrained = null
                    }
                }
                closeRuntime(created)
                throw error
            }
            LeaseHandle(created, openedNow = true)
        }
    }

    private suspend fun releaseLease() {
        var drained: CompletableDeferred<Unit>? = null
        globalMutex.withLock {
            if (activeLeases > 0) activeLeases--
            if (activeLeases == 0) {
                drained = leaseDrained
                leaseDrained = null
            }
        }
        drained?.complete(Unit)
    }

    private fun setupMediaCache(created: ActiveRuntime) {
        val runtime = created.runtime as? RealOnboardingRuntime ?: return
        synchronized(cacheLock) {
            caches.remove(created.profileId)?.close()
            val cache =
                MediaCache(
                    config,
                    ProfileMediaSource(runtime.app, config.profileRoot(created.profileId)),
                ).also { it.start() }
            caches[created.profileId] = cache
        }
    }

    private suspend fun closeRuntime(target: ActiveRuntime) {
        runCatching { target.runtime.close() }
        runCatching { (target.platform.tdlib as? ServerTdClient)?.close() }
        synchronized(cacheLock) {
            caches.remove(target.profileId)?.let { runCatching { it.close() } }
        }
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
        transitionMutex.withLock {
            var old: ActiveRuntime? = null
            var waiter: CompletableDeferred<Unit>? = null
            globalMutex.withLock {
                val current = active
                if (current != null) {
                    current.retiring = true
                    old = current
                    if (activeLeases > 0) {
                        waiter =
                            leaseDrained
                                ?: CompletableDeferred<Unit>().also { leaseDrained = it }
                    } else {
                        active = null
                        leaseDrained = null
                    }
                }
            }
            waiter?.let { drain ->
                drain.await()
                globalMutex.withLock {
                    if (active === old && activeLeases == 0) {
                        active = null
                        leaseDrained = null
                    }
                }
            }
            old?.let { closeRuntime(it) }
            synchronized(cacheLock) {
                caches.values.forEach { runCatching { it.close() } }
                caches.clear()
            }
        }
    }
}
