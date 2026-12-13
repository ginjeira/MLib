package app.spotygram

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/** Shared, thread-safe switch that tells the load control whether radio is playing. */
class RadioBufferConfig {
    @Volatile var radioMode: Boolean = false
    @Volatile var radioBufferMs: Int = 30_000
}

/**
 * Default load control for music and podcasts that keeps filling the forward buffer for radio
 * until [RadioBufferConfig.radioBufferMs] is reached. Radio can then keep playing from the
 * buffer while the network is temporarily unavailable. Music/podcast decisions fall back to the
 * stock 15/30 defaults from the protected constructor.
 *
 * The explicit target buffer (512 segments) gives long, high-bitrate radio buffers enough room
 * ahead of playback instead of letting the allocator size only for the current track. The
 * 15/30 playback thresholds stay unchanged for music decisions.
 */
@UnstableApi
class RadioAwareLoadControl(
    private val config: RadioBufferConfig,
) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    15_000,
    30_000,
    1_000,
    2_000,
    512 * C.DEFAULT_BUFFER_SEGMENT_SIZE,
    false,
    0,
    false,
) {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (config.radioMode) {
            return parameters.bufferedDurationUs < config.radioBufferMs * 1_000L
        }
        return super.shouldContinueLoading(parameters)
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (config.radioMode) {
            val minimumMs = if (parameters.rebuffering) 2_000L else 1_000L
            return parameters.bufferedDurationUs >= minimumMs * 1_000L
        }
        return super.shouldStartPlayback(parameters)
    }
}

/**
 * Keeps the default retry delays but retries a radio stream long enough for the configured
 * forward buffer to survive a transient outage. Permanent HTTP failures (4xx except 408/425/429)
 * are not retried. Music and podcasts keep the stock counts and delays.
 */
@UnstableApi
class RadioAwareLoadErrorHandlingPolicy(
    private val config: RadioBufferConfig,
) : DefaultLoadErrorHandlingPolicy() {
    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        if (config.radioMode) {
            radioRetryCount(config.radioBufferMs / 1000)
        } else {
            super.getMinimumLoadableRetryCount(dataType)
        }

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val error = loadErrorInfo.exception
        if (
            config.radioMode &&
                error is HttpDataSource.InvalidResponseCodeException &&
                isPermanentRadioHttpStatus(error.responseCode)
        ) {
            // A permanent status will never recover on retry; fail fast instead of using the
            // retry budget meant for transient network losses.
            return C.TIME_UNSET
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
