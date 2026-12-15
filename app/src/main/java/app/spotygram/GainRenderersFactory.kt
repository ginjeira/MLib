package app.spotygram

import android.content.Context
import android.os.Handler
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Renderers factory for one normalization-enabled ExoPlayer engine.
 *
 * It wires [gainAudioProcessor] into the engine's [DefaultAudioSink] chain and intentionally
 * disables Media3's automatic Android 15 CTA-2075 loudness controller for the audio decoder.
 *
 * CTA-2075 handling: Media3 1.8's 7-argument `MediaCodecAudioRenderer` constructor creates a
 * `LoudnessCodecController` automatically on API 35+ (verified in the 1.8 bytecode), which
 * registers the decoder with `android.media.LoudnessCodecController` and lets the platform apply
 * its own AAC/xHE-AAC loudness normalization/DRC in addition to our DSP. The public 8-argument
 * constructor accepts the controller explicitly, and Media3 null-checks it in
 * `MediaCodecAudioRenderer.setAudioSessionId`/`onRelease`, `MediaCodecAdapter.Configuration` and
 * both `SynchronousMediaCodecAdapter`/`AsynchronousMediaCodecAdapter` (API 35 guards). Passing
 * `null` therefore cleanly disables the platform controller on every API level while preserving
 * decoder selection, output format and all other renderer behaviour.
 *
 * Extension renderer loading is not used by MLib (`extensionRendererMode` remains OFF); this
 * override mirrors the default OFF path and only replaces the audio renderer construction so the
 * loudness controller can be suppressed.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class GainRenderersFactory(
    context: Context,
    private val gainAudioProcessor: GainAudioProcessor,
) : DefaultRenderersFactory(context) {
    protected override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink =
        DefaultAudioSink.Builder(context)
            // Media3 1.8 omits the custom processor chain on its float-output path. Keep the
            // PCM16 path so the normalization processor/limiter always stays in the chain.
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf<AudioProcessor>(gainAudioProcessor))
            .build()

    protected override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        renderers: ArrayList<Renderer>,
    ) {
        val renderer =
            MediaCodecAudioRenderer(
                context,
                getCodecAdapterFactory(),
                mediaCodecSelector,
                enableDecoderFallback,
                eventHandler,
                eventListener,
                audioSink,
                // Suppress Media3's API 35+ LoudnessCodecController (CTA-2075) so platform
                // decoder loudness normalization never stacks with our GainAudioProcessor DSP.
                null,
            )
        renderers.add(renderer)
    }
}
