package app.spotygram

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File

interface ServerTdJsonNative : Library {
    fun td_create_client_id(): Int
    fun td_send(client: Int, request: String)
    fun td_receive(timeout: Double): Pointer?
    fun td_execute(request: String): Pointer?
}

/**
 * Single receiver for the whole process. TDLib's td_receive is global: every
 * update must be routed by @client_id, never consumed by a per-profile loop.
 */
object TdRouter {
    private const val MAX_RECEIVE_FAILURES = 10
    private val registry = TdQueueRegistry(capacity = 512)
    private val nativeLock = Any()
    @Volatile private var native: ServerTdJsonNative? = null
    @Volatile private var nativeFailure: Throwable? = null
    @Volatile private var receiver: Thread? = null

    private fun openNative(): ServerTdJsonNative {
        val directory = ServerConfig().nativeDir?.let(::File)
        val explicit =
            directory
                ?.takeIf { it.isDirectory }
                ?.listFiles()
                ?.firstOrNull { it.name.contains("tdjson", ignoreCase = true) }
        return if (explicit != null) {
            Native.load(explicit.absolutePath, ServerTdJsonNative::class.java)
        } else {
            Native.load("tdjson", ServerTdJsonNative::class.java)
        }
    }

    /**
     * Loads the native library before the receiver starts. A failure is logged
     * once, cached, and reported as null so callers never enter the receive
     * loop (which would otherwise spin at 100% CPU).
     */
    private fun loadNative(): ServerTdJsonNative? {
        native?.let { return it }
        synchronized(nativeLock) {
            native?.let { return it }
            if (nativeFailure != null) return null
            val loaded = loadNativeWith(::openNative)
            if (loaded == null) {
                nativeFailure = IllegalStateException("TDLib native library is unavailable")
            }
            native = loaded
            return loaded
        }
    }

    /** Test/probe seam: safely attempt a native load and report failure. */
    internal fun loadNativeWith(loader: () -> ServerTdJsonNative?): ServerTdJsonNative? =
        try {
            loader()
        } catch (error: Throwable) {
            System.err.println(
                "MLib TDLib native library unavailable " +
                    "(${error.message ?: error.javaClass.simpleName}); TDLib features are disabled"
            )
            null
        }

    private fun ensureReceiver(): Boolean = ensureReceiverWith(::loadNative)

    /** Test seam: starts the receiver only when a native handle is available. */
    internal fun ensureReceiverWith(loader: () -> ServerTdJsonNative?): Boolean {
        if (receiver != null) return true
        val library = loadNativeWith(loader) ?: return false
        synchronized(this) {
            if (receiver != null) return true
            startReceiver(library)
            return true
        }
    }

    private fun startReceiver(library: ServerTdJsonNative) {
        val generation = registry.nextGeneration()
        val thread =
            Thread(
                {
                    var failures = 0
                    try {
                        while (
                            !Thread.currentThread().isInterrupted &&
                                registry.currentGeneration() == generation
                        ) {
                            val pointer =
                                try {
                                    library.td_receive(0.5)
                                } catch (error: Throwable) {
                                    failures++
                                    if (failures == 1) {
                                        System.err.println(
                                            "MLib TDLib receive failed " +
                                                "(${error.message ?: error.javaClass.simpleName}); backing off"
                                        )
                                    }
                                    if (failures >= MAX_RECEIVE_FAILURES) {
                                        System.err.println(
                                            "MLib TDLib receiver stopping after $failures consecutive failures"
                                        )
                                        break
                                    }
                                    if (!backoff(failures)) break
                                    continue
                                }
                            failures = 0
                            val text =
                                try {
                                    pointer?.getString(0, "UTF-8")
                                } catch (_: Throwable) {
                                    null
                                } ?: continue
                            val client = TdRouting.clientId(text) ?: continue
                            if (!registry.route(client, text, generation)) {
                                if (registry.currentGeneration() != generation) break
                                System.err.println("MLib TDLib queue full for client $client")
                            }
                        }
                    } finally {
                        synchronized(this) {
                            if (receiver === Thread.currentThread()) receiver = null
                        }
                    }
                },
                "MLib TDLib dispatcher",
            )
                .apply { isDaemon = true }
        receiver = thread
        thread.start()
    }

    private fun backoff(failures: Int): Boolean =
        try {
            Thread.sleep(receiverBackoffMillis(failures))
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

    /** Exponential backoff for native receive errors, capped at five seconds. */
    internal fun receiverBackoffMillis(failures: Int): Long =
        (100L shl failures.coerceIn(0, 6)).coerceAtMost(5_000L)

    internal fun receiverActive(): Boolean = receiver != null

    fun createClientId(): Int {
        if (!ensureReceiver()) {
            throw IllegalStateException("TDLib native library is unavailable; cannot create a client")
        }
        val id = requireNotNull(native).td_create_client_id()
        // Updates that arrived between native id allocation and this registration
        // were buffered by the registry and are drained here.
        registerClientId(registry, id)
        return id
    }

    /**
     * A reused native id must not inherit the previous client's queue or any
     * updates buffered for it. Close the stale entry before registering.
     */
    internal fun registerClientId(registry: TdQueueRegistry, id: Int) {
        // Remove only the stale queue; pending updates buffered between the
        // native id allocation and this registration must survive into the new
        // queue (reset leaves the pending buffer intact).
        registry.reset(id)
        registry.register(id)
    }

    fun send(client: Int, request: String) {
        if (!ensureReceiver()) return
        native?.td_send(client, request)
    }

    fun receive(client: Int, timeoutSeconds: Double): String? {
        if (!ensureReceiver()) return null
        val millis = (timeoutSeconds * 1000).toLong().coerceAtLeast(1)
        return registry.receive(client, millis)
    }

    fun execute(request: String): String? {
        if (!ensureReceiver()) return null
        return runCatching { native?.td_execute(request)?.getString(0, "UTF-8") }.getOrNull()
    }

    /** Stops routing to a client and drops its pending queue. */
    fun closeClient(client: Int): Boolean = registry.close(client)

    /** Stops routing to every client; used by the server shutdown hook. */
    fun closeAll() = registry.closeAll()
}

class ServerTdClient : TdClient {
    @Volatile private var client = 0

    override fun createClientId(): Int {
        val previous = client
        val next = TdRouter.createClientId()
        if (previous != 0 && previous != next) TdRouter.closeClient(previous)
        client = next
        return next
    }

    /** Releases this client's queue; callers that recreate a client use it. */
    fun close() {
        val current = client
        client = 0
        if (current != 0) TdRouter.closeClient(current)
    }

    override fun send(client: Int, request: String) = TdRouter.send(client, request)
    override fun receive(timeout: Double) =
        if (client == 0) null else TdRouter.receive(client, timeout)
    override fun execute(request: String) = TdRouter.execute(request)
}
