package space.yuna.boost;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.lang.reflect.Field;
import net.minecraft.server.level.ChunkMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Iteration order can differ from ModernFix's original map. */
public final class ProtoDropMap extends Long2IntOpenHashMap {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.protoDropMap"));
    public static volatile int installed;
    private static volatile boolean logged;

    ProtoDropMap(Long2IntOpenHashMap from) {
        super(Math.max(4096, from.size() * 2));
        defaultReturnValue(from.defaultReturnValue());
        putAll(from);
    }

    /** Exposing a collection view invalidates the recent-write cache. */
    private static final int RECENT = 4096;
    private final long[] recentKey = new long[RECENT];
    private final int[] recentValue = new int[RECENT];
    private final int[] recentGen = new int[RECENT];
    private int gen = 1;
    private long puts, skipped;
    private static final boolean DEBUG = Boolean.getBoolean("unium.protoDropDebug");

    @Override
    public int put(long k, int v) {
        int h = (int) it.unimi.dsi.fastutil.HashCommon.mix(k) & (RECENT - 1);
        if (recentGen[h] == gen && recentKey[h] == k && recentValue[h] == v) {
            if (DEBUG) skipped++;
            if (BoostStats.verify) {
                // A default return value does not establish key presence.
                boolean same = containsKey(k) && super.get(k) == v;
                if (same) BoostStats.verifyEqual.incrementAndGet();
                else BoostStats.verifyDifferent.incrementAndGet();
                if (!same) LOGGER.warn("Unium verify: proto-drop record disagrees for {}", k);
            }
            return v;
        }
        int r = super.put(k, v);
        recentKey[h] = k;
        recentValue[h] = v;
        recentGen[h] = gen;
        if (DEBUG && (++puts & 0xFFFF) == 0) LOGGER.info("Unium proto-drop map: {} table puts, {} answered from the record, size {}, table {}", puts, skipped, size, n);
        return r;
    }

    private void forget() {
        if (++gen == 0) {
            java.util.Arrays.fill(recentGen, 0);
            gen = 1;
        }
    }

    @Override public int remove(long k) { forget(); return super.remove(k); }
    @Override public boolean remove(long k, int v) { forget(); return super.remove(k, v); }
    @Override public void clear() { forget(); super.clear(); }
    @Override public int addTo(long k, int incr) { forget(); return super.addTo(k, incr); }
    @Override public int replace(long k, int v) { forget(); return super.replace(k, v); }
    @Override public boolean replace(long k, int oldValue, int v) { forget(); return super.replace(k, oldValue, v); }
    @Override public void putAll(java.util.Map<? extends Long, ? extends Integer> m) { forget(); super.putAll(m); }
    @Override public int computeIfAbsent(long k, java.util.function.LongToIntFunction f) { forget(); return super.computeIfAbsent(k, f); }
    @Override public int computeIfAbsent(long k, it.unimi.dsi.fastutil.longs.Long2IntFunction f) { forget(); return super.computeIfAbsent(k, f); }
    @Override public int computeIfPresent(long k, java.util.function.BiFunction<? super Long, ? super Integer, ? extends Integer> f) { forget(); return super.computeIfPresent(k, f); }
    @Override public int compute(long k, java.util.function.BiFunction<? super Long, ? super Integer, ? extends Integer> f) { forget(); return super.compute(k, f); }
    @Override public int merge(long k, int v, java.util.function.BiFunction<? super Integer, ? super Integer, ? extends Integer> f) { forget(); return super.merge(k, v, f); }
    /** Iterator removals do not shrink the table, so compact before exposing the iterator. */
    @Override public FastEntrySet long2IntEntrySet() {
        forget();
        if (stopping && STOP_IDLE) {
            stopSkips++;
            return EMPTY.long2IntEntrySet();
        }
        if ((long) size * 16 < n && n > 8192) {
            trim(Math.max(1024, size * 4));
            trims++;
        }
        return super.long2IntEntrySet();
    }

    public static volatile long trims;

    /** STOP_IDLE hides entries from ModernFix during shutdown while vanilla still unloads them. */
    public static volatile boolean stopping;
    static final boolean STOP_IDLE = !"false".equals(System.getProperty("unium.protoDropStopIdle"));
    public static volatile long stopSkips;
    private static final Long2IntOpenHashMap EMPTY = new Long2IntOpenHashMap(0);
    @Override public it.unimi.dsi.fastutil.longs.LongSet keySet() { forget(); return super.keySet(); }
    @Override public it.unimi.dsi.fastutil.ints.IntCollection values() { forget(); return super.values(); }

    /** Delay shrinking to avoid repeated growth and shrinkage. */
    @Override
    protected void rehash(int newN) {
        if (newN >= n || (long) size * 16 < n) super.rehash(newN);
    }

    public static void install(ChunkMap map) {
        if (!enabled) return;
        try {
            Field f = ChunkMap.class.getDeclaredField("mfix$protoChunksToDrop");
            f.setAccessible(true);
            Object old = f.get(map);
            if (old == null || old.getClass() != Long2IntOpenHashMap.class) return;
            f.set(map, new ProtoDropMap((Long2IntOpenHashMap) old));
            installed++;
            if (!logged) {
                logged = true;
                LOGGER.info("Unium: ModernFix proto-chunk drop map no longer shrinks (no rebuilds on the server thread)");
            }
        } catch (NoSuchFieldException e) {
            // ModernFix is absent or this option is disabled.
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("Unium: could not adjust ModernFix's proto-chunk drop map; left unchanged", e);
        }
    }
}
