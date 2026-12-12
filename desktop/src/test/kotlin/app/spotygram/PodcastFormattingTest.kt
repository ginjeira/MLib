package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Test

class PodcastFormattingTest {
    @Test
    fun timeBelowAnHourUsesMinutesAndSeconds() {
        assertEquals("0:00", formatPodcastTime(0))
        assertEquals("0:05", formatPodcastTime(5_000))
        assertEquals("1:05", formatPodcastTime(65_000))
    }

    @Test
    fun timeFromAnHourIncludesHours() {
        assertEquals("1:01:01", formatPodcastTime(3_661_000))
    }

    @Test
    fun negativeTimeClampsToZero() {
        assertEquals("0:00", formatPodcastTime(-5_000))
    }
}
