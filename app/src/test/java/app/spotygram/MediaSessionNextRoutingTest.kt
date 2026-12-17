package app.spotygram

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Exercises the real MediaController -> MediaSession -> RadioSessionPlayer -> CrossfadePlayer
 * Next routing used by the phone controller, notification, Android Auto and hardware keys.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@androidx.annotation.OptIn(UnstableApi::class)
class MediaSessionNextRoutingTest {
    private var controller: MediaController? = null
    private var serviceController: org.robolectric.android.controller.ServiceController<ProbeService>? = null
    private var player: CrossfadePlayer? = null

    class ProbeService : MediaSessionService() {
        override fun onCreate() {
            super.onCreate()
            session = MediaSession.Builder(this, sharedPlayer).build()
        }

        override fun onGetSession(
            controllerInfo: MediaSession.ControllerInfo,
        ): MediaSession? = session

        override fun onDestroy() {
            session?.release()
            super.onDestroy()
        }

        companion object {
            lateinit var sharedPlayer: Player
            var session: MediaSession? = null
        }
    }

    @After
    fun tearDown() {
        controller?.release()
        controller = null
        serviceController?.destroy()
        serviceController = null
        player?.release()
        player = null
        ProbeService.session = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun mediaItem(id: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setUri("file:///tmp/$id.mp3")
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder().setTitle(id).build()
            )
            .build()

    @Test
    fun controllerNextInvokesQueueMixHandlerAndSurvivesSeekDiscontinuityCancellation() {
        val engineA = ScriptedExoPlayer("A", initialAudioFocus = true, sessionId = 1)
        val engineB = ScriptedExoPlayer("B", initialAudioFocus = false, sessionId = 2)
        val composite =
            CrossfadePlayer(
                engineA,
                engineB,
                CrossfadeText({ outgoing, incoming -> "XF $outgoing -> $incoming" }, { "XF" }),
                GainAudioProcessor(),
                GainAudioProcessor(),
            ).also { player = it }
        composite.setMediaItems(listOf("A", "B", "C").map(::mediaItem), 0, 0L)
        composite.prepare()
        composite.play()
        shadowOf(Looper.getMainLooper()).idle()

        val seekDiscontinuities = mutableListOf<Int>()
        composite.addListener(
            object : Player.Listener {
                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        seekDiscontinuities += reason
                        // PlaybackQueue cancels pending/active mixes on a user SEEK discontinuity.
                        composite.cancelCrossfade()
                    }
                }
            }
        )
        var handlerCalls = 0
        composite.nextCommandHandler = {
            handlerCalls++
            composite.beginMixCrossfade(2_000L)
            true
        }
        val sessionPlayer =
            RadioSessionPlayer(
                player = composite,
                nowPlaying = { RadioNowPlaying() },
                station = { null },
            )
        ProbeService.sharedPlayer = sessionPlayer
        val service = Robolectric.buildService(ProbeService::class.java).create().also {
            serviceController = it
        }
        val binder = service.get().onBind(Intent("androidx.media3.session.MediaSessionService"))
        val app = ApplicationProvider.getApplicationContext<Application>()
        val component = ComponentName(app, PlaybackService::class.java)
        shadowOf(app).setComponentNameAndServiceForBindService(component, binder)
        val future = MediaController.Builder(app, SessionToken(app, component)).buildAsync()
        shadowOf(Looper.getMainLooper()).idle()
        val connected = future.get().also { controller = it }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(connected.isConnected)

        connected.seekToNextMediaItem()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, handlerCalls)
        assertTrue(
            "MediaSession Next must not emit a synthetic SEEK discontinuity that cancels the mix: " +
                seekDiscontinuities,
            seekDiscontinuities.isEmpty(),
        )
        assertTrue("queue mix started via MediaSession must stay active", engineB.playWhenReady)
        assertEquals("A", composite.currentMediaItem?.mediaId)
        assertEquals(0, composite.currentMediaItemIndex)
    }
}
