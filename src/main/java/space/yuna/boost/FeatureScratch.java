package space.yuna.boost;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** UniumMixinPlugin redirects BCLib's per-call seed counter to thread-local storage here. */
public final class FeatureScratch {
    /** FeatureSafety may skip fields whose accesses were rewritten. */
    public static final Set<String> REWRITTEN = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<int[]> INT = ThreadLocal.withInitial(() -> new int[1]);

    private FeatureScratch() {
    }

    public static int getInt(Object owner) {
        return INT.get()[0];
    }

    public static void setInt(Object owner, int value) {
        INT.get()[0] = value;
    }
}
