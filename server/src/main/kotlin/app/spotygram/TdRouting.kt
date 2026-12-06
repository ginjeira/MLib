package app.spotygram

import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** Pure routing of TDLib updates by @client_id; testable without native code. */
object TdRouting {
    fun clientId(text: String): Int? =
        try {
            JSONObject(text).optInt("@client_id", -1).takeIf { it >= 0 }
        } catch (_: Throwable) {
            null
        }

    fun route(text: String, offer: (Int, String) -> Boolean): Int? {
        val client = clientId(text) ?: return null
        return if (offer(client, text)) client else null
    }
}

/**
 * Per-client queues with a bounded backlog and a generation token. Registering
 * a queue before routing starts (or buffering updates that arrive in the
 * create/register window) prevents silent update loss.
 */
internal class TdQueueRegistry(private val capacity: Int = 512) {
    private val lock = Any()
    private val queues = HashMap<Int, ArrayBlockingQueue<String>>()
    private val pending = HashMap<Int, ArrayDeque<String>>()
    private var generation = 0L

    fun nextGeneration(): Long = synchronized(lock) { ++generation }

    fun currentGeneration(): Long = synchronized(lock) { generation }

    fun register(id: Int): Boolean = synchronized(lock) {
        if (queues.containsKey(id)) return false
        val queue = ArrayBlockingQueue<String>(capacity)
        queues[id] = queue
        pending.remove(id)?.forEach { queue.offer(it) }
        true
    }

    /**
     * Buffers updates for a client that has not been registered yet, which
     * closes the native-id/create vs. queue-registration window.
     */
    fun route(id: Int, text: String, expectedGeneration: Long? = null): Boolean = synchronized(lock) {
        if (expectedGeneration != null && expectedGeneration != generation) return false
        val queue = queues[id]
        if (queue != null) return queue.offer(text)
        val buffer = pending.getOrPut(id) { ArrayDeque() }
        if (buffer.size >= capacity) buffer.removeFirst()
        buffer.addLast(text)
        true
    }

    fun receive(id: Int, timeoutMillis: Long): String? {
        val queue = synchronized(lock) { queues[id] } ?: return null
        return queue.poll(timeoutMillis.coerceAtLeast(1), TimeUnit.MILLISECONDS)
    }

    fun close(id: Int): Boolean = synchronized(lock) {
        val removed = queues.remove(id) != null
        pending.remove(id)
        removed
    }

    /**
     * Drops a reused client's stale queue but keeps updates buffered in the
     * create/register window, which [register] then drains into the new queue.
     */
    fun reset(id: Int): Boolean = synchronized(lock) { queues.remove(id) != null }

    fun closeAll() {
        synchronized(lock) {
            queues.clear()
            pending.clear()
        }
    }

    fun size(id: Int): Int = synchronized(lock) { queues[id]?.size ?: 0 }

    fun pendingSize(id: Int): Int = synchronized(lock) { pending[id]?.size ?: 0 }
}
