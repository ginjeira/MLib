package app.spotygram;

import androidx.media3.exoplayer.ExoPlaybackException;
import androidx.media3.test.utils.StubExoPlayer;

/**
 * Java bridge around Media3's StubExoPlayer so the scripted test engine can return a nullable
 * player error without fighting Kotlin's platform-nullability view of the stub.
 */
public class TestExoPlayerBase extends StubExoPlayer {
    @Override
    public ExoPlaybackException getPlayerError() {
        return null;
    }
}
