package space.yuna.boost;

import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class VanillaLookupCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static volatile HolderLookup.Provider value;
    private static final Object LOCK = new Object();
    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.cacheVanillaLookup"));

    private VanillaLookupCache() {
    }

    public static HolderLookup.Provider get() {
        if (!enabled) return null;
        HolderLookup.Provider v = value;
        if (v != null) return v;

        synchronized (LOCK) {
            return value;
        }
    }

    public static void offer(HolderLookup.Provider v) {
        if (enabled && value == null) value = v;
    }

    /* Keep the build under LOCK so readers can wait for its result. */
    public static void precomputeInBackground() {
        if (!enabled || value != null) return;
        Thread t = new Thread(() -> {
            synchronized (LOCK) {
                if (value != null) return;
                long t0 = System.nanoTime();
                try {
                    HolderLookup.Provider v = VanillaRegistries.createLookup();
                    offer(v);
                    LOGGER.info("Unium: vanilla registry lookup precomputed in {} ms", (System.nanoTime() - t0) / 1_000_000);
                } catch (Throwable e) {
                    LOGGER.warn("Unium: vanilla registry lookup precompute failed; callers build it themselves", e);
                }
            }
        }, "Unium-VanillaLookup");
        t.setDaemon(true);
        t.start();
    }
}
