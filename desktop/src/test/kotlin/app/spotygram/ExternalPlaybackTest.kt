package app.spotygram

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalPlaybackTest {
    @Test
    fun externalUriAcceptsHttpAndHttpsOnly() {
        assertTrue(isExternalStreamUri("https://stream.example/live"))
        assertTrue(isExternalStreamUri("HTTP://stream.example/live"))
        assertFalse(isExternalStreamUri("spotygram://track/abc"))
        assertFalse(isExternalStreamUri("file:///music/song.mp3"))
        assertFalse(isExternalStreamUri(""))
        assertFalse(isExternalStreamUri(null))
    }

    @Test
    fun hlsDetectedFromExtension() {
        assertTrue(isHlsStream("https://stream.example/live.m3u8", null))
        assertTrue(isHlsStream("https://stream.example/live.M3U8?token=1", null))
        assertTrue(isHlsStream("https://stream.example/live.m3u8#frag", null))
        assertFalse(isHlsStream("https://stream.example/live.mp3", null))
        assertFalse(isHlsStream("https://stream.example/live", null))
    }

    @Test
    fun hlsDetectedFromMimeType() {
        assertTrue(isHlsStream("https://stream.example/live", "application/x-mpegURL"))
        assertTrue(isHlsStream("https://stream.example/live", "application/vnd.apple.mpegurl"))
        assertTrue(isHlsStream("https://stream.example/live", "application/x-mpegURL; charset=utf-8"))
        assertFalse(isHlsStream("https://stream.example/live", "audio/mpeg"))
        assertFalse(isHlsStream("https://stream.example/live", null))
    }

    @Test
    fun hlsMimeIsCanonicalized() {
        assertEquals(
            EXTERNAL_HLS_MIME_TYPE,
            externalStreamMimeType("https://stream.example/live.m3u8", null),
        )
        assertEquals(
            EXTERNAL_HLS_MIME_TYPE,
            externalStreamMimeType("https://stream.example/live", "application/x-mpegURL"),
        )
        assertEquals(
            "audio/mpeg",
            externalStreamMimeType("https://stream.example/live", "audio/mpeg"),
        )
        assertEquals(
            "audio/mpeg",
            externalStreamMimeType("https://stream.example/live.mp3", "audio/mpeg"),
        )
        assertNull(externalStreamMimeType("https://stream.example/live", null))
    }

    @Test
    fun mediaItemUsesStableRadioIdAndMetadata() {
        val item =
            externalMediaItem(
                uri = "https://stream.example/live",
                title = "  Jazz FM  ",
                artist = "  jazz  ",
                artworkUri = "  https://stream.example/cover.png  ",
            )

        assertEquals("radio:https://stream.example/live", item.mediaId)
        assertEquals(externalMediaId(item.mediaId.removePrefix("radio:")), item.mediaId)
        assertEquals("Jazz FM", item.title)
        assertEquals("jazz", item.artist)
        assertEquals("https://stream.example/cover.png", item.artwork)
    }

    @Test
    fun mediaItemToleratesMissingOptionalFields() {
        val item = externalMediaItem("https://stream.example/live", "News", null, null)

        assertEquals("News", item.title)
        assertEquals("", item.artist)
        assertEquals("", item.artwork)
    }

    @Test
    fun externalMediaIdPrefersStableStationId() {
        assertEquals(
            "radio:uuid-1",
            externalMediaId("https://stream.example/live", "radio:uuid-1"),
        )
        assertEquals(
            "radio:https://stream.example/live",
            externalMediaId("https://stream.example/live", null),
        )
        assertEquals(
            "radio:https://stream.example/live",
            externalMediaId("https://stream.example/live", "   "),
        )
    }

    @Test
    fun mediaItemPreservesStableStationIdAcrossUrlChanges() {
        val item =
            externalMediaItem(
                uri = "https://stream.example/moved",
                title = "Jazz FM",
                artist = null,
                artworkUri = null,
                mediaId = "radio:uuid-1",
            )

        assertEquals("radio:uuid-1", item.mediaId)
        assertTrue(isExternalStreamUri("https://stream.example/moved"))
        assertFalse(isExternalStreamUri(item.mediaId))
    }
}
