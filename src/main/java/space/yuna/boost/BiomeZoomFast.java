package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.LinearCongruentialGenerator;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/* Keep vanilla's arithmetic order for corner selection. */
public final class BiomeZoomFast {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final boolean REQUESTED = !"false".equals(System.getProperty("unium.biomeZoomFast"));
    private static final boolean CHECK = Boolean.getBoolean("unium.biomeZoomFastCheck");
    private static final int SETS = 8192;
    private static final double[] FIDDLE = new double[1024];
    public static final LongAdder checked = new LongAdder();
    private static volatile boolean broken;
    private static volatile int state; // 0 unknown, 1 enabled, 2 disabled.
    private static volatile String blockedBy;

    static {
        for (int n = 0; n < 1024; n++) FIDDLE[n] = ((double) n / 1024.0D - 0.5D) * 0.9D;
    }

    private BiomeZoomFast() {
    }

    public static final class Cache {
        final Thread owner;
        final long[] keys = new long[SETS];
        /* Keep several seeds because one thread may alternate between biome managers. */
        final long[] seeds = new long[SETS];
        final int[] corners = new int[SETS * 8];

        public Cache(Thread owner) {
            this.owner = owner;
        }
    }

    public interface Carrier {
        Cache unium$zoomCache();
    }

    private static final ThreadLocal<Cache> LOCAL = ThreadLocal.withInitial(() -> new Cache(Thread.currentThread()));
    /* Cache slots may be reused only by their owning thread. */
    private static final Cache[] FAST = new Cache[256];

    private static Cache cache() {
        Thread t = Thread.currentThread();
        if (t instanceof Carrier car) return car.unium$zoomCache();
        int i = (int) t.getId() & 255;
        Cache c = FAST[i];
        if (c != null && c.owner == t) return c;
        c = LOCAL.get();
        FAST[i] = c;
        return c;
    }

    /* Drop references to ended threads. */
    public static void release() {
        java.util.Arrays.fill(FAST, null);
    }

    public static boolean on() {
        int s = state;
        if (s == 0) s = decide();
        return s == 1 && !broken;
    }

    private static synchronized int decide() {
        if (state != 0) return state;
        String by = null;
        if (REQUESTED) {
            try {
                org.spongepowered.asm.mixin.transformer.ClassInfo info = org.spongepowered.asm.mixin.transformer.ClassInfo.fromCache("net/minecraft/world/level/biome/BiomeManager");
                if (info != null) {
                    for (org.spongepowered.asm.mixin.extensibility.IMixinInfo mixin : info.getAppliedMixins()) {
                        String name = mixin.getClassName();
                        if (name.startsWith("space.yuna.boost.")) continue;
                        org.spongepowered.asm.mixin.transformer.ClassInfo mi = org.spongepowered.asm.mixin.transformer.ClassInfo.forName(name.replace('.', '/'));
                        if (mi != null && mi.isInterface()) continue;
                        by = name;
                        break;
                    }
                }
            } catch (Throwable t) {
                by = "mixin info unavailable";
            }
        }
        blockedBy = by;
        if (by != null) LOGGER.info("Unium: fast biome zoom off, {} changes it", by);
        state = REQUESTED && by == null ? 1 : 2;
        return state;
    }

    public static Holder<Biome> get(BiomeManager.NoiseBiomeSource source, long seed, BlockPos pos) {
        int i = pos.getX() - 2, j = pos.getY() - 2, k = pos.getZ() - 2;
        int l = i >> 2, i1 = j >> 2, j1 = k >> 2;
        int k1 = corner(seed, i, j, k);
        if (CHECK) verify(seed, l, i1, j1, (double) (i & 3) / 4.0D, (double) (j & 3) / 4.0D, (double) (k & 3) / 4.0D, k1, pos);
        return source.getNoiseBiome((k1 & 4) == 0 ? l : l + 1, (k1 & 2) == 0 ? i1 : i1 + 1, (k1 & 1) == 0 ? j1 : j1 + 1);
    }

    /* Coordinates are the block position minus two, as in BiomeManager.getBiome. */
    public static int corner(long seed, int i, int j, int k) {
        int l = i >> 2, i1 = j >> 2, j1 = k >> 2;
        Cache c = cache();
        int set = (l & 7) | (j1 & 7) << 3 | (i1 & 127) << 6;
        long key = ((long) (l & 0xFFFFFF) << 36 | (long) (j1 & 0xFFFFFF) << 12 | (long) (i1 & 0xFFF)) + 1L;
        int base = set * 8;
        int[] corners = c.corners;
        if (c.keys[set] != key || c.seeds[set] != seed) {
            for (int n = 0; n < 8; n++) corners[base + n] = fill(seed, (n & 4) == 0 ? l : l + 1, (n & 2) == 0 ? i1 : i1 + 1, (n & 1) == 0 ? j1 : j1 + 1);
            c.keys[set] = key;
            c.seeds[set] = seed;
        }
        double d0 = (double) (i & 3) / 4.0D, d1 = (double) (j & 3) / 4.0D, d2 = (double) (k & 3) / 4.0D;
        int k1 = 0;
        double d3 = Double.POSITIVE_INFINITY;
        for (int n = 0; n < 8; n++) {
            int p = corners[base + n];
            double d4 = (n & 4) == 0 ? d0 : d0 - 1.0D, d5 = (n & 2) == 0 ? d1 : d1 - 1.0D, d6 = (n & 1) == 0 ? d2 : d2 - 1.0D;
            double fx = FIDDLE[p & 1023], fy = FIDDLE[p >>> 10 & 1023], fz = FIDDLE[p >>> 20 & 1023];
            double d7 = square(d6 + fz) + square(d5 + fy) + square(d4 + fx);
            if (d3 > d7) {
                k1 = n;
                d3 = d7;
            }
        }
        return k1;
    }

    /* Packs the three seeded offsets into ten bits each. */
    private static int fill(long seed, int x, int y, int z) {
        long s = LinearCongruentialGenerator.next(seed, x);
        s = LinearCongruentialGenerator.next(s, y);
        s = LinearCongruentialGenerator.next(s, z);
        s = LinearCongruentialGenerator.next(s, x);
        s = LinearCongruentialGenerator.next(s, y);
        s = LinearCongruentialGenerator.next(s, z);
        int fx = (int) ((s >> 24) & 1023L);
        s = LinearCongruentialGenerator.next(s, seed);
        int fy = (int) ((s >> 24) & 1023L);
        s = LinearCongruentialGenerator.next(s, seed);
        int fz = (int) ((s >> 24) & 1023L);
        return fx | fy << 10 | fz << 20;
    }

    private static double square(double d) {
        return d * d;
    }

    private static void verify(long seed, int l, int i1, int j1, double d0, double d1, double d2, int got, BlockPos pos) {
        checked.increment();
        int k1 = 0;
        double d3 = Double.POSITIVE_INFINITY;
        for (int l1 = 0; l1 < 8; ++l1) {
            boolean flag = (l1 & 4) == 0, flag1 = (l1 & 2) == 0, flag2 = (l1 & 1) == 0;
            double d7 = vanillaDistance(seed, flag ? l : l + 1, flag1 ? i1 : i1 + 1, flag2 ? j1 : j1 + 1, flag ? d0 : d0 - 1.0D, flag1 ? d1 : d1 - 1.0D, flag2 ? d2 : d2 - 1.0D);
            if (d3 > d7) {
                k1 = l1;
                d3 = d7;
            }
        }
        if (k1 != got) {
            broken = true;
            LOGGER.warn("Unium: fast biome zoom disagrees with vanilla at {} (corner {} vs {}); switched off", pos, got, k1);
        }
    }

    private static double vanillaDistance(long seed, int x, int y, int z, double dx, double dy, double dz) {
        long s = LinearCongruentialGenerator.next(seed, x);
        s = LinearCongruentialGenerator.next(s, y);
        s = LinearCongruentialGenerator.next(s, z);
        s = LinearCongruentialGenerator.next(s, x);
        s = LinearCongruentialGenerator.next(s, y);
        s = LinearCongruentialGenerator.next(s, z);
        double fx = vanillaFiddle(s);
        s = LinearCongruentialGenerator.next(s, seed);
        double fy = vanillaFiddle(s);
        s = LinearCongruentialGenerator.next(s, seed);
        double fz = vanillaFiddle(s);
        return square(dz + fz) + square(dy + fy) + square(dx + fx);
    }

    private static double vanillaFiddle(long s) {
        double d = (double) Math.floorMod(s >> 24, 1024) / 1024.0D;
        return (d - 0.5D) * 0.9D;
    }

    public static String summary() {
        if (!REQUESTED) return "fast biome zoom off";
        if (blockedBy != null) return "fast biome zoom off (" + blockedBy + ")";
        return "fast biome zoom " + (broken ? "switched off (disagreed)" : "on") + (CHECK ? " (checked " + checked.sum() + ")" : "");
    }
}
