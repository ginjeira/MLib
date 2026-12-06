package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileCompletionQueueTest {
    @Test
    fun completionsSurviveBeyondTheBoundedUpdatesChannel() {
        val queue = FileCompletionQueue()
        val expected = (1..300).associateWith { "path-$it" }

        // The legacy channel holds only 256 events, so this would lose completions.
        expected.forEach { (id, path) -> queue.offer(id, path) }
        assertEquals(expected, queue.state.value)

        expected.forEach { (id, path) ->
            assertTrue(queue.take(id, path))
            assertFalse(queue.take(id, path))
        }
        assertTrue(queue.state.value.isEmpty())
    }

    @Test
    fun takeRejectsAStalePathAndClearDropsPendingCompletions() {
        val queue = FileCompletionQueue()
        queue.offer(7, "/new/path")
        assertFalse(queue.take(7, "/old/path"))
        assertTrue(queue.take(7, "/new/path"))

        queue.offer(8, "/path")
        queue.clear()
        assertTrue(queue.state.value.isEmpty())
    }
}
