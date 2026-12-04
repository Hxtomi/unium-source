package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;

/* Release caches after CARVERS. Later callers use getOrCreateNoiseChunk. */
public final class NoiseRelease {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.releaseNoiseChunk"));
    public static final LongAdder released = new LongAdder();

    private NoiseRelease() {
    }

    public static String summary() {
        return ENABLED ? "NoiseChunks released after carvers " + released.sum() : "NoiseChunk release off";
    }
}
