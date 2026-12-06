package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TdRoutingTest {
    @Test
    fun routesToTheOwningClient() {
        val seen = mutableListOf<String>()
        val client =
            TdRouting.route("""{"@client_id":7,"@type":"updateConnectionState"}""") { id, text ->
                if (id == 7) {
                    seen += text
                    true
                } else {
                    false
                }
            }
        assertEquals(7, client)
        assertEquals(1, seen.size)
    }

    @Test
    fun ignoresUpdatesWithoutAnOwner() {
        assertNull(TdRouting.route("""{"@type":"updateOption"}""") { _, _ -> true })
        assertNull(TdRouting.route("not json") { _, _ -> true })
        assertNull(TdRouting.route("""{"@client_id":3}""") { _, _ -> false })
    }

    @Test
    fun clientIdIsParsedWhenPresent() {
        assertEquals(12, TdRouting.clientId("""{"@client_id":12}"""))
        assertNull(TdRouting.clientId("{}"))
    }

    @Test
    fun registryRegistersBeforeRoutingAndRemovesOnClose() {
        val registry = TdQueueRegistry(capacity = 4)
        assertEquals(true, registry.register(1))
        assertEquals(false, registry.register(1))
        assertEquals(true, registry.route(1, "first"))
        assertEquals("first", registry.receive(1, 100))
        assertEquals(true, registry.close(1))
        assertNull(registry.receive(1, 10))
        assertEquals(false, registry.close(1))
    }

    @Test
    fun registryBuffersUpdatesInTheCreateRegisterWindow() {
        val registry = TdQueueRegistry(capacity = 4)
        assertEquals(true, registry.route(7, "early"))
        assertEquals(1, registry.pendingSize(7))
        assertEquals(true, registry.register(7))
        assertEquals(0, registry.pendingSize(7))
        assertEquals("early", registry.receive(7, 100))
    }

    @Test
    fun registryIsBoundedPerClient() {
        val registry = TdQueueRegistry(capacity = 2)
        registry.register(3)
        assertEquals(true, registry.route(3, "a"))
        assertEquals(true, registry.route(3, "b"))
        assertEquals(false, registry.route(3, "c"))
        assertEquals(2, registry.size(3))
    }

    @Test
    fun staleGenerationStopsRouting() {
        val registry = TdQueueRegistry(capacity = 4)
        registry.register(5)
        val generation = registry.nextGeneration()
        assertEquals(true, registry.route(5, "current", generation))
        val newer = registry.nextGeneration()
        assertEquals(false, registry.route(5, "stale", generation))
        assertEquals(true, registry.route(5, "current", newer))
    }

    @Test
    fun reusedNativeClientIdDropsTheStaleQueue() {
        val registry = TdQueueRegistry(capacity = 4)
        TdRouter.registerClientId(registry, 9)
        assertEquals(true, registry.route(9, "stale"))
        assertEquals(1, registry.size(9))

        // A native id may be handed out again. The new client must not inherit
        // the previous queue or its pending updates.
        TdRouter.registerClientId(registry, 9)
        assertEquals(0, registry.size(9))
        assertNull(registry.receive(9, 10))
    }

    @Test
    fun reusedClientKeepsUpdatesBufferedBeforeReRegistration() {
        val registry = TdQueueRegistry(capacity = 4)
        TdRouter.registerClientId(registry, 11)
        assertEquals(true, registry.route(11, "stale"))

        // Simulate the create/register window: the stale queue is removed, an
        // update is buffered for the reused id, then registration drains it.
        registry.reset(11)
        assertEquals(true, registry.route(11, "early"))
        assertEquals(1, registry.pendingSize(11))
        assertEquals(true, registry.register(11))
        assertEquals(0, registry.pendingSize(11))
        assertEquals("early", registry.receive(11, 100))
    }

    @Test
    fun unavailableNativeDoesNotStartTheReceiver() {
        assertNull(
            TdRouter.loadNativeWith {
                throw UnsatisfiedLinkError("missing tdjson for test")
            }
        )
        assertFalse(TdRouter.ensureReceiverWith { null })
        assertFalse(TdRouter.receiverActive())
    }

    @Test
    fun receiverBackoffIsBounded() {
        assertEquals(100L, TdRouter.receiverBackoffMillis(0))
        assertTrue(TdRouter.receiverBackoffMillis(1) > TdRouter.receiverBackoffMillis(0))
        assertEquals(5_000L, TdRouter.receiverBackoffMillis(100))
    }
}
