package space.yuna.boost;

import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ColumnCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.columnCache"));
    public static final int MISS = Integer.MIN_VALUE;
    public static final LongAdder hits = new LongAdder();
    public static final LongAdder misses = new LongAdder();
    public static final LongAdder verifyDiffer = new LongAdder();
    /* Cached answer awaiting vanilla's return for comparison. */
    public static final ThreadLocal<int[]> PENDING = new ThreadLocal<>();
    private static final int SIZE = 1 << 16;
    private static final AtomicReferenceArray<Entry> TABLE = new AtomicReferenceArray<>(SIZE);

    private record Entry(Object generator, Object random, int x, int z, int type, int minY, int height, int value) {
    }

    private ColumnCache() {
    }

    private static int slot(Object generator, Object random, int x, int z, int type, int minY, int height) {
        long h = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL ^ (long) type * 0x165667B19E3779F9L
                ^ (long) minY * 0x27D4EB2F165667C5L ^ (long) height * 0x94D049BB133111EBL
                ^ System.identityHashCode(random) ^ (long) System.identityHashCode(generator) << 32;
        h ^= h >>> 29;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 32;
        return (int) h & (SIZE - 1);
    }

    public static int get(Object generator, Object random, int x, int z, int type, int minY, int height) {
        Entry e = TABLE.get(slot(generator, random, x, z, type, minY, height));
        if (e != null && e.generator == generator && e.random == random && e.x == x && e.z == z && e.type == type
                && e.minY == minY && e.height == height) {
            hits.increment();
            return e.value;
        }
        misses.increment();
        return MISS;
    }

    public static void put(Object generator, Object random, int x, int z, int type, int minY, int height, int value) {
        TABLE.set(slot(generator, random, x, z, type, minY, height), new Entry(generator, random, x, z, type, minY, height, value));
    }

    public static void verify(int cached, int vanilla, int x, int z, int type) {
        if (cached == vanilla) return;
        verifyDiffer.increment();
        LOGGER.error("Unium verify: cached column height differs from vanilla at {} {} (type {}): {} vs {}", x, z, type, cached, vanilla);
    }

    static void clear() {
        for (int i = 0; i < SIZE; i++) TABLE.set(i, null);
    }

    public static String summary() {
        long h = hits.sum(), m = misses.sum();
        return "column heights reused " + h + "/" + (h + m) + (BoostStats.verify ? " (" + verifyDiffer.sum() + " differ)" : "");
    }
}
