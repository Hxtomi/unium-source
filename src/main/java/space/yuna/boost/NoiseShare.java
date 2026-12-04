package space.yuna.boost;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.CubicSpline;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

/* Corner sharing rejects nested interpolation and cell caches inside interpolated functions. */
public final class NoiseShare {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static final boolean CORNERS = !"false".equals(System.getProperty("unium.cornerShare"));

    public static final boolean SURFACE = !"false".equals(System.getProperty("unium.surfaceShare"));

    static final int CORNER_SLOTS = Integer.highestOneBit(Math.max(1024, Integer.getInteger("unium.cornerShareSlots", 8192)));
    static final int SURFACE_SLOTS = 1 << 18;

    public static final int CHECK_EVERY = Integer.getInteger("unium.noiseShareCheck", 0);
    public static final boolean VERIFY_ACTIVE = BoostStats.verify;
    /* Disable sharing for scratch fills on this thread. */
    public static final ThreadLocal<boolean[]> OFF = ThreadLocal.withInitial(() -> new boolean[1]);
    private static final java.util.concurrent.atomic.AtomicInteger OFF_ACTIVE = new java.util.concurrent.atomic.AtomicInteger();

    public static final LongAdder cornerHits = new LongAdder();
    public static final LongAdder cornerFills = new LongAdder();
    public static final LongAdder surfaceHits = new LongAdder();
    public static final LongAdder surfaceFills = new LongAdder();
    public static final LongAdder verifyEqual = new LongAdder();
    public static final LongAdder verifyDifferent = new LongAdder();
    public static final LongAdder chunksChecked = new LongAdder();
    public static final LongAdder chunksDifferent = new LongAdder();
    public static final LongAdder blocksDifferent = new LongAdder();
    static final Map<String, String> OFF_REASONS = new ConcurrentHashMap<>();
    private static volatile Boolean foreignOk;

    public static final int MISS = Integer.MIN_VALUE;

    private NoiseShare() {
    }

    public interface Holder {
        Router unium$share();
    }

    private static final int UNKNOWN = 1, YDEP = 2, INTERP = 4, CELLCACHE = 8, BADCACHE2D = 16, CACHE_ONCE_OUTSIDE = 32, BAD_IN_INTERP = 64, BEARD = 128, BEARD_IN_INTERP = 256;

    public static final class Router {
        public final boolean corners;
        public final boolean surface;
        /* Require a zero beardifier before sharing dependent values. */
        public final boolean cornersNeedNoBeard, surfaceNeedsNoBeard;
        private volatile Tables[] tables = new Tables[0];

        Router(boolean corners, boolean surface, boolean cornersNeedNoBeard, boolean surfaceNeedsNoBeard) {
            this.corners = corners;
            this.surface = surface;
            this.cornersNeedNoBeard = cornersNeedNoBeard;
            this.surfaceNeedsNoBeard = surfaceNeedsNoBeard;
        }

        public Tables tables(int minY, int height, int cellWidth, int cellHeight) {
            if (!corners && !surface) return null;
            for (Tables t : tables) {
                if (t.minY == minY && t.height == height && t.cellWidth == cellWidth && t.cellHeight == cellHeight) return t;
            }
            synchronized (this) {
                for (Tables t : tables) {
                    if (t.minY == minY && t.height == height && t.cellWidth == cellWidth && t.cellHeight == cellHeight) return t;
                }
                if (tables.length >= 8 || height + 1 >= 0xFFFF) return null;
                Tables t = new Tables(this, minY, height, cellWidth, cellHeight);
                Tables[] n = java.util.Arrays.copyOf(tables, tables.length + 1);
                n[n.length - 1] = t;
                tables = n;
                return t;
            }
        }
    }

    public static String unknownTypes(NoiseRouter router) {
        Map<Object, Integer> memo = new IdentityHashMap<>();
        Map<String, Boolean> unknown = new java.util.TreeMap<>();
        for (DensityFunction f : routerFunctions(router)) flags(f, memo, unknown, 0);
        return unknown.isEmpty() ? null : String.join(", ", unknown.keySet());
    }

    public static Router analyze(NoiseRouter router) {
        Map<Object, Integer> memo = new IdentityHashMap<>();
        Map<String, Boolean> unknown = new java.util.TreeMap<>();
        int all = 0;
        for (DensityFunction f : List.of(router.barrierNoise(), router.fluidLevelFloodednessNoise(), router.fluidLevelSpreadNoise(), router.lavaNoise(),
                router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.depth(), router.ridges(),
                router.initialDensityWithoutJaggedness(), router.finalDensity(), router.veinToggle(), router.veinRidged(), router.veinGap())) {
            all |= flags(f, memo, unknown, 0);
        }
        int surfaceFlags = flags(router.initialDensityWithoutJaggedness(), memo, unknown, 0);
        String onceConflict = (all & BAD_IN_INTERP) == 0 ? cacheOnceConflict(router) : null;
        boolean corners = CORNERS && (all & BAD_IN_INTERP) == 0 && onceConflict == null;
        boolean surface = SURFACE && (surfaceFlags & (UNKNOWN | BADCACHE2D)) == 0;
        String detail = "corner columns " + (corners ? "shared" + ((all & BEARD_IN_INTERP) != 0 ? " where the beardifier is 0" : "") : CORNERS ? "not shared (" + (onceConflict != null ? onceConflict : describe(all & BAD_IN_INTERP)) + ")" : "off")
                + ", preliminary surface " + (surface ? "shared" + ((surfaceFlags & BEARD) != 0 ? " where the beardifier is 0" : "") : SURFACE ? "not shared (" + describe(surfaceFlags & (UNKNOWN | BADCACHE2D)) + ")" : "off")
                + (unknown.isEmpty() ? "" : ", unknown function types " + unknown.keySet());
        LOGGER.info("Unium noise sharing for a router: {}", detail);
        if (!corners || !surface) {
            OFF_REASONS.put(detail, detail);
            explain(router, memo);
        }
        return new Router(corners, surface, (all & BEARD_IN_INTERP) != 0, (surfaceFlags & BEARD) != 0);
    }

    private static void explain(NoiseRouter router, Map<Object, Integer> memo) {
        String[] names = {"barrier", "fluid_level_floodedness", "fluid_level_spread", "lava", "temperature", "vegetation", "continents", "erosion",
                "depth", "ridges", "initial_density_without_jaggedness", "final_density", "vein_toggle", "vein_ridged", "vein_gap"};
        DensityFunction[] fs = {router.barrierNoise(), router.fluidLevelFloodednessNoise(), router.fluidLevelSpreadNoise(), router.lavaNoise(),
                router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.depth(), router.ridges(),
                router.initialDensityWithoutJaggedness(), router.finalDensity(), router.veinToggle(), router.veinRidged(), router.veinGap()};
        List<String> out = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < fs.length && out.size() < 12; i++) {
            explainWalk(fs[i], names[i], false, memo, out, seen, new IdentityHashMap<>(), 0);
        }
        for (String s : out) LOGGER.info("Unium noise sharing obstacle: {}", s);
    }

    private static void explainWalk(DensityFunction f, String path, boolean inInterp, Map<Object, Integer> memo, List<String> out, java.util.Set<String> seen,
                                    Map<Object, Boolean> visited, int d) {
        if (out.size() >= 12 || d > 256 || visited.put(f, inInterp) == Boolean.valueOf(inInterp)) return;
        String name = f.getClass().getSimpleName();
        if (f instanceof DensityFunctions.Marker m) {
            name = "Marker(" + m.type() + ")";
            boolean bad = false;
            String what = null;
            if (inInterp && (m.type() == DensityFunctions.Marker.Type.Interpolated || m.type() == DensityFunctions.Marker.Type.CacheAllInCell)) what = "nested " + m.type();
            else if (inInterp && (m.type() == DensityFunctions.Marker.Type.FlatCache || m.type() == DensityFunctions.Marker.Type.Cache2D)
                    && (memo.getOrDefault(m.wrapped(), YDEP) & YDEP) != 0) what = m.type() + " of a y-dependent function";
            if (what != null && seen.add(what + path)) out.add(what + " at " + path);
            explainWalk(m.wrapped(), path + " > " + name, inInterp || m.type() == DensityFunctions.Marker.Type.Interpolated, memo, out, seen, visited, d + 1);
            return;
        }
        List<DensityFunction> children = new java.util.ArrayList<>();
        if (f instanceof DensityFunctions.Ap2 a) {
            name = "Ap2(" + a.type() + ")";
            children.add(a.argument1());
            children.add(a.argument2());
        } else if (f instanceof DensityFunctions.MulOrAdd m) children.add(m.input());
        else if (f instanceof DensityFunctions.Mapped m) children.add(m.input());
        else if (f instanceof DensityFunctions.Clamp c) children.add(c.input());
        else if (f instanceof DensityFunctions.RangeChoice r) {
            children.add(r.input());
            children.add(r.whenInRange());
            children.add(r.whenOutOfRange());
        } else if (f instanceof DensityFunctions.ShiftedNoise s) {
            children.add(s.shiftX());
            children.add(s.shiftY());
            children.add(s.shiftZ());
        } else if (f instanceof DensityFunctions.WeirdScaledSampler w) children.add(w.input());
        else if (f instanceof DensityFunctions.BlendDensity b) children.add(b.input());
        else if (f instanceof DensityFunctions.HolderHolder h) {
            name = "Holder(" + h.function().unwrapKey().map(k -> k.location().toString()).orElse("direct") + ")";
            children.add(h.function().value());
        } else if (f instanceof DensityFunctions.Spline s) splineChildren(s.spline(), children);
        else if (inInterp && (memo.getOrDefault(f, UNKNOWN) & UNKNOWN) != 0 && seen.add(name + path)) {
            out.add(f.getClass().getName() + " inside interpolated at " + path);
        }
        for (int i = 0; i < children.size(); i++) {
            explainWalk(children.get(i), path + " > " + name + (children.size() > 1 ? "." + (i + 1) : ""), inInterp, memo, out, seen, visited, d + 1);
        }
    }

    private static void splineChildren(CubicSpline<?, ?> spline, List<DensityFunction> children) {
        if (spline instanceof CubicSpline.Multipoint<?, ?> m) {
            if (m.coordinate() instanceof DensityFunctions.Spline.Coordinate c) children.add(c.function().value());
            for (CubicSpline<?, ?> v : m.values()) splineChildren(v, children);
        }
    }

    private static final int CTX_PLAIN = 1, CTX_CELL = 2, CTX_INTERP = 4;

    // Shared cache_once state can leak from reused columns into cell fills.
    // Use equality, as NoiseChunk.wrap merges equal nodes.
    static String cacheOnceConflict(NoiseRouter router) {
        java.util.Set<Object> inInterp = new java.util.HashSet<>(), inCell = new java.util.HashSet<>();
        Map<Object, Integer> visited = new IdentityHashMap<>();
        String[] unknownInCell = new String[1];
        for (DensityFunction f : routerFunctions(router)) {
            collectOnce(f, f == router.finalDensity() ? CTX_CELL : CTX_PLAIN, inInterp, inCell, visited, unknownInCell, 0);
        }
        if (unknownInCell[0] != null) return "unknown function " + unknownInCell[0] + " in the cell fill";
        int both = 0;
        for (Object o : inCell) if (inInterp.contains(o)) both++;
        return both == 0 ? null : both + " cache_once used both inside interpolated functions and by the cell fill";
    }

    private static void collectOnce(DensityFunction f, int ctx, java.util.Set<Object> inInterp, java.util.Set<Object> inCell, Map<Object, Integer> visited,
                                    String[] unknownInCell, int d) {
        Integer seen = visited.get(f);
        if (d > 256 || (seen != null && (seen & ctx) != 0)) return;
        visited.put(f, (seen == null ? 0 : seen) | ctx);
        if (f instanceof DensityFunctions.Marker m) {
            int child = ctx;
            switch (m.type()) {
                case Interpolated -> child = CTX_INTERP;
                case CacheAllInCell -> child = ctx == CTX_INTERP ? CTX_INTERP : CTX_CELL;
                case CacheOnce -> {
                    if (ctx == CTX_INTERP) inInterp.add(m);
                    else if (ctx == CTX_CELL) inCell.add(m);
                }
                default -> {
                }
            }
            collectOnce(m.wrapped(), child, inInterp, inCell, visited, unknownInCell, d + 1);
            return;
        }
        List<DensityFunction> children = new java.util.ArrayList<>();
        if (!children(f, children) && ctx == CTX_CELL && unknownInCell[0] == null) unknownInCell[0] = f.getClass().getName();
        for (DensityFunction c : children) collectOnce(c, ctx, inInterp, inCell, visited, unknownInCell, d + 1);
    }

    /* False means the function's children cannot be inspected. */
    private static boolean children(DensityFunction f, List<DensityFunction> children) {
        f = DensityCompiler.unwrap(f);
        if (f instanceof DensityFunctions.Ap2 a) {
            children.add(a.argument1());
            children.add(a.argument2());
        } else if (f instanceof DensityFunctions.MulOrAdd m) children.add(m.input());
        else if (f instanceof DensityFunctions.Mapped m) children.add(m.input());
        else if (f instanceof DensityFunctions.Clamp c) children.add(c.input());
        else if (f instanceof DensityFunctions.RangeChoice r) {
            children.add(r.input());
            children.add(r.whenInRange());
            children.add(r.whenOutOfRange());
        } else if (f instanceof DensityFunctions.ShiftedNoise s) {
            children.add(s.shiftX());
            children.add(s.shiftY());
            children.add(s.shiftZ());
        } else if (f instanceof DensityFunctions.WeirdScaledSampler w) children.add(w.input());
        else if (f instanceof DensityFunctions.BlendDensity b) children.add(b.input());
        else if (f instanceof DensityFunctions.HolderHolder h) children.add(h.function().value());
        else if (f instanceof DensityFunctions.Spline s) splineChildren(s.spline(), children);
        else return f instanceof DensityFunctions.Constant || f instanceof DensityFunctions.YClampedGradient || f instanceof DensityFunctions.Noise
                    || f instanceof BlendedNoise || f == DensityFunctions.BeardifierMarker.INSTANCE || f == DensityFunctions.BlendAlpha.INSTANCE
                    || f == DensityFunctions.BlendOffset.INSTANCE || f.getClass().getName().startsWith("net.minecraft.world.level.levelgen.DensityFunctions$Shift")
                    || f.getClass().getName().equals("net.minecraft.world.level.levelgen.DensityFunctions$EndIslandDensityFunction");
        return true;
    }

    private static List<DensityFunction> routerFunctions(NoiseRouter router) {
        return List.of(router.barrierNoise(), router.fluidLevelFloodednessNoise(), router.fluidLevelSpreadNoise(), router.lavaNoise(),
                router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.depth(), router.ridges(),
                router.initialDensityWithoutJaggedness(), router.finalDensity(), router.veinToggle(), router.veinRidged(), router.veinGap());
    }

    private static String describe(int f) {
        StringBuilder sb = new StringBuilder();
        if ((f & UNKNOWN) != 0) sb.append("unknown or chunk-specific function ");
        if ((f & BADCACHE2D) != 0) sb.append("y-dependent flat_cache/cache_2d ");
        if ((f & BAD_IN_INTERP) != 0) sb.append("interpolated function not position-only ");
        return sb.toString().trim();
    }

    /* Shared cache_2d values must be known to depend only on x and z. */
    static boolean readsNoY(DensityFunction f) {
        return (flags(f, new IdentityHashMap<>(), new java.util.HashMap<>(), 0) & (UNKNOWN | YDEP | BEARD | INTERP | CELLCACHE | CACHE_ONCE_OUTSIDE)) == 0;
    }

    private static int flags(DensityFunction f, Map<Object, Integer> memo, Map<String, Boolean> unknown, int depth) {
        Integer known = memo.get(f);
        if (known != null) return known;
        int r = depth > 256 ? UNKNOWN : compute(f, memo, unknown, depth);
        memo.put(f, r);
        return r;
    }

    private static int compute(DensityFunction f, Map<Object, Integer> memo, Map<String, Boolean> unknown, int d) {
        f = DensityCompiler.unwrap(f);
        if (f instanceof DensityFunctions.Marker m) {
            int c = flags(m.wrapped(), memo, unknown, d + 1);
            return switch (m.type()) {
                case Interpolated -> {
                    boolean bad = (c & (UNKNOWN | BADCACHE2D | INTERP | CELLCACHE | BAD_IN_INTERP)) != 0;
                    yield INTERP | (c & ~CACHE_ONCE_OUTSIDE) | (bad ? BAD_IN_INTERP : 0) | ((c & BEARD) != 0 ? BEARD_IN_INTERP : 0);
                }
                case FlatCache, Cache2D -> c | ((c & YDEP) != 0 ? BADCACHE2D : 0);
                case CacheOnce -> c | CACHE_ONCE_OUTSIDE;
                case CacheAllInCell -> c | CELLCACHE;
            };
        }
        if (f instanceof DensityFunctions.Ap2 a) return flags(a.argument1(), memo, unknown, d + 1) | flags(a.argument2(), memo, unknown, d + 1);
        if (f instanceof DensityFunctions.MulOrAdd m) return flags(m.input(), memo, unknown, d + 1);
        if (f instanceof DensityFunctions.Mapped m) return flags(m.input(), memo, unknown, d + 1);
        if (f instanceof DensityFunctions.Clamp c) return flags(c.input(), memo, unknown, d + 1);
        if (f instanceof DensityFunctions.RangeChoice r) {
            return flags(r.input(), memo, unknown, d + 1) | flags(r.whenInRange(), memo, unknown, d + 1) | flags(r.whenOutOfRange(), memo, unknown, d + 1);
        }
        if (f instanceof DensityFunctions.Constant) return 0;
        if (f instanceof DensityFunctions.YClampedGradient) return YDEP;
        if (f instanceof DensityFunctions.Noise n) return n.yScale() != 0.0 ? YDEP : 0;
        if (f instanceof DensityFunctions.ShiftedNoise s) {
            return (s.yScale() != 0.0 ? YDEP : 0) | flags(s.shiftX(), memo, unknown, d + 1) | flags(s.shiftY(), memo, unknown, d + 1) | flags(s.shiftZ(), memo, unknown, d + 1);
        }
        if (f instanceof DensityFunctions.WeirdScaledSampler w) return YDEP | flags(w.input(), memo, unknown, d + 1);
        if (f instanceof DensityFunctions.BlendDensity b) return flags(b.input(), memo, unknown, d + 1);
        if (f instanceof DensityFunctions.HolderHolder h) return flags(h.function().value(), memo, unknown, d + 1);
        if (f instanceof DensityFunctions.Spline s) return splineFlags(s.spline(), memo, unknown, d + 1);
        if (f instanceof BlendedNoise) return YDEP;

        if (f == DensityFunctions.BeardifierMarker.INSTANCE) return BEARD | YDEP;
        // Without blending, these markers are constant. ShiftA and ShiftB ignore y.
        String name = f.getClass().getName();
        if (f == DensityFunctions.BlendAlpha.INSTANCE || f == DensityFunctions.BlendOffset.INSTANCE) return 0;
        if (name.equals("net.minecraft.world.level.levelgen.DensityFunctions$ShiftA") || name.equals("net.minecraft.world.level.levelgen.DensityFunctions$ShiftB")
                || name.equals("net.minecraft.world.level.levelgen.DensityFunctions$EndIslandDensityFunction")) return 0;
        if (name.equals("net.minecraft.world.level.levelgen.DensityFunctions$Shift")) return YDEP;
        unknown.put(name, Boolean.TRUE);
        return UNKNOWN | YDEP;
    }

    private static int splineFlags(CubicSpline<?, ?> spline, Map<Object, Integer> memo, Map<String, Boolean> unknown, int d) {
        if (spline instanceof CubicSpline.Constant<?, ?>) return 0;
        if (spline instanceof CubicSpline.Multipoint<?, ?> m) {
            int r;
            if (m.coordinate() instanceof DensityFunctions.Spline.Coordinate c) r = flags(c.function().value(), memo, unknown, d + 1);
            else {
                unknown.put(m.coordinate().getClass().getName(), Boolean.TRUE);
                r = UNKNOWN | YDEP;
            }
            for (CubicSpline<?, ?> v : m.values()) r |= splineFlags(v, memo, unknown, d + 1);
            return r;
        }
        unknown.put(spline.getClass().getName(), Boolean.TRUE);
        return UNKNOWN | YDEP;
    }

    public static boolean foreignMixinsOk() {
        Boolean ok = foreignOk;
        if (ok == null) {
            synchronized (NoiseShare.class) {
                if (foreignOk == null) {
                    boolean r = true;
                    try {
                        ClassInfo info = ClassInfo.fromCache("net/minecraft/world/level/levelgen/NoiseChunk");
                        if (info != null) {
                            for (IMixinInfo mixin : info.getAppliedMixins()) {
                                if (mixin.getClassName().startsWith("space.yuna.boost.")) continue;
                                MixinFacts.noiseShareBlockedBy = mixin.getClassName();
                                LOGGER.warn("Unium: noise sharing off, {} changes NoiseChunk", mixin.getClassName());
                                r = false;
                                break;
                            }
                        }
                    } catch (Throwable t) {
                        MixinFacts.noiseShareBlockedBy = "mixin info unavailable";
                        r = false;
                    }
                    foreignOk = r;
                }
                ok = foreignOk;
            }
        }
        return ok;
    }

    public static boolean beardifierZero(DensityFunctions.BeardifierOrMarker b) {
        if (b == DensityFunctions.BeardifierMarker.INSTANCE) return true;
        return b instanceof net.minecraft.world.level.levelgen.Beardifier beard && CellBounds.beardifierZero(beard);
    }

    public static boolean off() {
        return OFF_ACTIVE.get() != 0 && OFF.get()[0];
    }

    public static boolean enterOff() {
        boolean[] off = OFF.get();
        boolean was = off[0];
        if (!was) {
            off[0] = true;
            OFF_ACTIVE.incrementAndGet();
        }
        return was;
    }

    public static void exitOff(boolean was) {
        if (!was) {
            OFF.get()[0] = false;
            OFF_ACTIVE.decrementAndGet();
        }
    }

    /* Cached columns remain readable while heap pressure blocks new stores. */
    static final boolean STORE_UNDER_PRESSURE = Boolean.getBoolean("unium.cornerShareUnderPressure");
    public static final LongAdder cornerStoresSkipped = new LongAdder();

    public static boolean cornersPaused() {
        if (STORE_UNDER_PRESSURE || !HeapGuard.pressureNow) return false;
        cornerStoresSkipped.increment();
        return true;
    }

    public static final class Tables {
        public final boolean corners, surface;
        final int minY, height, cellWidth, cellHeight;
        private final AtomicReferenceArray<Corner> cornerSlots;
        /* Quart x/z use 24 bits each. Low 16 bits hold level - minY + 1, or 0xFFFF for no surface. */
        private final AtomicLongArray surfaceSlots;

        Tables(Router r, int minY, int height, int cellWidth, int cellHeight) {
            this.corners = r.corners;
            this.surface = r.surface;
            this.minY = minY;
            this.height = height;
            this.cellWidth = cellWidth;
            this.cellHeight = cellHeight;
            this.cornerSlots = corners ? new AtomicReferenceArray<>(CORNER_SLOTS) : null;
            this.surfaceSlots = surface ? new AtomicLongArray(SURFACE_SLOTS) : null;
        }

        private static int slot(int a, int b, int mask) {
            long h = a * 0x9E3779B97F4A7C15L + b * 0xC2B2AE3D27D4EB4FL;
            return (int) (h ^ (h >>> 31)) & mask;
        }

        public double[][] corner(int cellX, int cellZ, int interpolators, int length) {
            Corner c = cornerSlots.get(slot(cellX, cellZ, CORNER_SLOTS - 1));
            if (c == null || c.cellX != cellX || c.cellZ != cellZ || c.values.length != interpolators || c.values[0].length != length) return null;
            return c.values;
        }

        /* Caller must copy mutable arrays before publishing them here. */
        public void putCorner(int cellX, int cellZ, double[][] values) {
            cornerSlots.set(slot(cellX, cellZ, CORNER_SLOTS - 1), new Corner(cellX, cellZ, values));
        }

        public int surface(int x, int z) {
            int qx = x >> 2, qz = z >> 2;
            long key = key(qx, qz);
            long v = surfaceSlots.get(slot(qx, qz, SURFACE_SLOTS - 1));
            if ((v & ~0xFFFFL) != key || (v & 0xFFFF) == 0) return MISS;
            int e = (int) (v & 0xFFFF);
            return e == 0xFFFF ? Integer.MAX_VALUE : e - 1 + minY;
        }

        public void putSurface(int x, int z, int level) {
            int e;
            if (level == Integer.MAX_VALUE) e = 0xFFFF;
            else {
                e = level - minY + 1;
                if (e <= 0 || e >= 0xFFFF) return;
            }
            int qx = x >> 2, qz = z >> 2;
            surfaceSlots.set(slot(qx, qz, SURFACE_SLOTS - 1), key(qx, qz) | e);
        }

        private static long key(int qx, int qz) {
            return ((long) (qx & 0xFFFFFF) << 40) | ((long) (qz & 0xFFFFFF) << 16);
        }
    }

    record Corner(int cellX, int cellZ, double[][] values) {
    }

    private static final java.util.concurrent.atomic.AtomicLong SEEN = new java.util.concurrent.atomic.AtomicLong();

    /* The comparison fill must disable sharing and the cell driver. */
    public static void check(net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator gen, net.minecraft.world.level.levelgen.blending.Blender blender,
                             net.minecraft.world.level.levelgen.RandomState random, net.minecraft.world.level.StructureManager structures,
                             net.minecraft.world.level.chunk.ChunkAccess done) {
        if (CHECK_EVERY <= 0 || SEEN.incrementAndGet() % CHECK_EVERY != 0) return;
        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        boolean wasOff = enterOff();
        boolean[] plain = DensityPure.PLAIN_MAPPING.get();
        plain[0] = true; // Keep the comparison independent of shared subtrees and column caches.
        try {
            var height = done.getHeightAccessorForGeneration();
            var ns = gen.generatorSettings().value().noiseSettings().clampToHeightAccessor(height);
            int cell = ns.getCellHeight();
            var biomes = server.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
            var scratch = new net.minecraft.world.level.chunk.ProtoChunk(done.getPos(), net.minecraft.world.level.chunk.UpgradeData.EMPTY, height, biomes, null);
            ((space.yuna.boost.mixin.NoiseGeneratorFillInvoker) gen).unium$doFill(blender, structures, random, scratch,
                    Math.floorDiv(ns.minY(), cell), Math.floorDiv(ns.height(), cell));
            long diff = 0;
            var p = new net.minecraft.core.BlockPos.MutableBlockPos();
            int minX = done.getPos().getMinBlockX(), minZ = done.getPos().getMinBlockZ();
            for (int y = ns.minY(); y < ns.minY() + ns.height(); y++)
                for (int x = 0; x < 16; x++)
                    for (int z = 0; z < 16; z++) {
                        p.set(minX + x, y, minZ + z);
                        if (scratch.getBlockState(p) != done.getBlockState(p)) diff++;
                    }
            var a = done.getPostProcessing();
            var b = scratch.getPostProcessing();
            for (int i = 0; i < Math.min(a.length, b.length); i++) {
                boolean ea = a[i] == null || a[i].isEmpty(), eb = b[i] == null || b[i].isEmpty();
                if (ea != eb || (!ea && !a[i].equals(b[i]))) diff++;
            }
            for (var type : new net.minecraft.world.level.levelgen.Heightmap.Types[] {net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG,
                    net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG}) {
                if (!java.util.Arrays.equals(done.getOrCreateHeightmapUnprimed(type).getRawData(), scratch.getOrCreateHeightmapUnprimed(type).getRawData())) diff++;
            }
            chunksChecked.increment();
            if (diff != 0) {
                chunksDifferent.increment();
                blocksDifferent.add(diff);
                LOGGER.error("Unium verify: chunk {} filled with noise sharing differs from a fill without it in {} blocks/marks", done.getPos(), diff);
            }
        } catch (Throwable t) {
            LOGGER.error("Unium: noise sharing check failed", t);
        } finally {
            exitOff(wasOff);
            plain[0] = false;
        }
    }

    public static void verified(boolean equal, String what) {
        if (equal) verifyEqual.increment();
        else {
            verifyDifferent.increment();
            LOGGER.error("Unium verify: shared {} differs from the computed value", what);
        }
    }

    public static String summary() {
        return "noise sharing: corner columns " + (CORNERS ? cornerHits.sum() + " shared / " + cornerFills.sum() + " filled (" + cornerStoresSkipped.sum() + " not stored under heap pressure)" : "off")
                + ", preliminary surface " + (SURFACE ? surfaceHits.sum() + " shared / " + surfaceFills.sum() + " searched" : "off")
                + (MixinFacts.noiseShareBlockedBy != null ? " (off: " + MixinFacts.noiseShareBlockedBy + ")" : "")
                + (OFF_REASONS.isEmpty() ? "" : " " + OFF_REASONS.keySet())
                + (verifyEqual.sum() + verifyDifferent.sum() > 0 ? " (verify " + verifyEqual.sum() + " equal / " + verifyDifferent.sum() + " different)" : "")
                + (chunksChecked.sum() > 0 ? " (chunks refilled without sharing: " + chunksChecked.sum() + ", different " + chunksDifferent.sum() + ", blocks " + blocksDifferent.sum() + ")" : "");
    }
}
