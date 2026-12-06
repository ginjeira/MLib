package app.spotygram

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSyncRepairTest {
    @Test
    fun ignoredChannelsMergeWithoutZeroAndStaySorted() {
        assertEquals("1,2,3", mergeIgnoredChannels("2,1", listOf(0L, 3L, 2L)))
        assertEquals("5", mergeIgnoredChannels("", listOf(5L)))
        assertEquals(emptySet<Long>(), ignoredChannelIds(""))
        assertEquals(setOf(7L, 8L), ignoredChannelIds("7,8,7"))
    }
}

class SyncPacketLimitTest {
    private val writer = "00000000-0000-0000-0000-000000000001"

    @Test
    fun oversizedSnapshotIsRejectedWhileEncoding() {
        val records = (0 until 10).map {
            LibrarySync.Record("setting/theme", it + 1L, writer, """{"v":"dark"}""")
        }
        val failure =
            runCatching {
                encodeSyncPacket(1, "snapshot", 0, records, maxPlain = 64)
            }
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull() is SyncPayloadTooLargeException)
    }

    @Test
    fun packetEncodingKeepsRecordsWhenWithinLimit() {
        val records =
            listOf(
                LibrarySync.Record("setting/theme", 1, writer, """{"v":"dark"}"""),
                LibrarySync.Record("setting/language", 2, writer, """{"v":"en"}"""),
            )
        val packet =
            JSONObject(encodeSyncPacket(1, "delta", 5, records, maxPlain = 10_000).toString(Charsets.UTF_8))
        assertEquals(LibrarySync.FORMAT, packet.getInt("format"))
        assertEquals(1L, packet.getLong("account"))
        assertEquals("delta", packet.getString("kind"))
        assertEquals(5L, packet.getLong("through"))
        assertEquals(2, packet.getJSONArray("records").length())
    }

    @Test
    fun incomingBufferRejectsRecordCountOverflow() {
        val buffer = SyncIncomingBuffer(maxRecords = 2, maxBytes = 1_000_000)
        buffer.offer(LibrarySync.Record("setting/theme", 1, writer, """{"v":"dark"}"""))
        buffer.offer(LibrarySync.Record("setting/language", 1, writer, """{"v":"en"}"""))
        val failure =
            runCatching {
                buffer.offer(LibrarySync.Record("setting/hide_duplicates", 1, writer, """{"v":true}"""))
            }
        assertTrue(failure.exceptionOrNull() is SyncPayloadTooLargeException)
        assertEquals(2, buffer.size)
    }

    @Test
    fun incomingBufferRejectsByteOverflow() {
        val buffer = SyncIncomingBuffer(maxRecords = 100, maxBytes = 40)
        buffer.offer(LibrarySync.Record("setting/theme", 1, writer, """{"v":"dark"}"""))
        val failure =
            runCatching {
                buffer.offer(LibrarySync.Record("setting/language", 1, writer, """{"v":"${"x".repeat(100)}"}"""))
            }
        assertTrue(failure.exceptionOrNull() is SyncPayloadTooLargeException)
        assertEquals(1, buffer.size)
    }

    @Test
    fun incomingBufferReplacesSameKeyWithoutGrowing() {
        val buffer = SyncIncomingBuffer(maxRecords = 1, maxBytes = 1_000_000)
        buffer.offer(LibrarySync.Record("setting/theme", 1, writer, """{"v":"dark"}"""))
        buffer.offer(LibrarySync.Record("setting/theme", 2, writer, """{"v":"light"}"""))
        assertEquals(1, buffer.size)
        assertEquals(2L, buffer.values().single().clock)
    }
}
