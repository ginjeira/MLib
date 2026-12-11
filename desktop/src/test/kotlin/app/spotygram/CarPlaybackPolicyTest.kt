package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarPlaybackPolicyTest {
    private fun shouldResume(
        enabled: Boolean = true,
        carActive: Boolean = true,
        isPlaying: Boolean = false,
        hasQueue: Boolean = true,
        restoring: Boolean = false,
    ) = shouldAutoResumeOnCarConnection(enabled, carActive, isPlaying, hasQueue, restoring)

    @Test
    fun resumesWhenEnabledOnCarWithRestoredQueuePaused() {
        assertTrue(shouldResume())
    }

    @Test
    fun disabledSettingNeverResumes() {
        assertFalse(shouldResume(enabled = false))
    }

    @Test
    fun noCarControllerNeverResumes() {
        assertFalse(shouldResume(carActive = false))
    }

    @Test
    fun alreadyPlayingIsNotInterrupted() {
        assertFalse(shouldResume(isPlaying = true))
    }

    @Test
    fun emptyQueueDoesNotStartPlayback() {
        assertFalse(shouldResume(hasQueue = false))
    }

    @Test
    fun restoreInProgressDoesNotResumeYet() {
        assertFalse(shouldResume(restoring = true))
    }

    @Test
    fun allConditionsMustHold() {
        assertFalse(
            shouldResume(
                enabled = false,
                carActive = false,
                isPlaying = true,
                hasQueue = false,
                restoring = true,
            )
        )
    }

    @Test
    fun lastKindParsesOnlyRadioAsRadio() {
        assertEquals(LastMediaKind.RADIO, LastMediaKind.from("radio"))
        assertEquals(LastMediaKind.MUSIC, LastMediaKind.from("music"))
        assertEquals(LastMediaKind.MUSIC, LastMediaKind.from(null))
        assertEquals(LastMediaKind.MUSIC, LastMediaKind.from("other"))
    }

    @Test
    fun radioLastKindRestartsItsStation() {
        val station = station("u1")
        assertEquals(
            station,
            resumeStationForCar(
                enabled = true,
                isPlaying = false,
                kind = LastMediaKind.RADIO,
                station = station,
            ),
        )
    }

    @Test
    fun musicLastKindFallsBackToMusicQueue() {
        assertNull(
            resumeStationForCar(
                enabled = true,
                isPlaying = false,
                kind = LastMediaKind.MUSIC,
                station = station("u1"),
            )
        )
    }

    @Test
    fun radioResumeRequiresEnabledAndIdle() {
        assertNull(
            resumeStationForCar(
                enabled = false,
                isPlaying = false,
                kind = LastMediaKind.RADIO,
                station = station("u1"),
            )
        )
        assertNull(
            resumeStationForCar(
                enabled = true,
                isPlaying = true,
                kind = LastMediaKind.RADIO,
                station = station("u1"),
            )
        )
    }

    @Test
    fun missingRadioFallsBackToMusicQueue() {
        assertNull(
            resumeStationForCar(
                enabled = true,
                isPlaying = false,
                kind = LastMediaKind.RADIO,
                station = null,
            )
        )
    }

    @Test
    fun httpRadioIsAttemptedSoPlayAndRecordCanResolveIt() {
        val http = station("http", url = "http://plain.example/stream")
        assertEquals(
            http,
            resumeStationForCar(
                enabled = true,
                isPlaying = false,
                kind = LastMediaKind.RADIO,
                station = http,
            ),
        )
    }

    private fun station(uuid: String, url: String = "https://stream.example/$uuid") =
        RadioStation(
            uuid = uuid,
            name = "Station $uuid",
            urlResolved = url,
            homepage = "",
            favicon = "",
            tags = "",
            countryCode = "",
            language = "",
            codec = "MP3",
            bitrate = 128,
            hls = false,
            lastCheckOk = true,
            sslError = false,
            clickCount = 0,
            votes = 0,
        )
}
