package space.yuna.boost;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.CubicSpline;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/* Unknown or chunk-dependent subtrees must stay local to each NoiseChunk. */
public final class DensityPure {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.densityPure"));
    public static final LongAdder hits = new LongAdder();
    public static final LongAdder tables = new LongAdder();
    private static volatile String lastReport;

    /* Both lookup tables use copy-on-write publication. */
    private static volatile IdentityHashMap<Object, IdentityHashMap<Object, Object>> byRouter = new IdentityHashMap<>();
    private static final Object BUILD = new Object();

    private static volatile IdentityHashMap<Object, Columns> columnsByTable = new IdentityHashMap<>();
    public static final LongAdder columnHits = new LongAdder();

    /* Per mapped function, slot 0 is flat_cache and slot 1 is cache_2d. */
    public static final class Columns {
        final IdentityHashMap<Object, SharedColumn[]> byInner = new IdentityHashMap<>();
        /* Flat-cache rows per NoiseChunk. */
        int flat;

        public int flat() {
            return flat;
        }
    }

    public static Columns columns(IdentityHashMap<Object, Object> table) {
        return table == null ? null : columnsByTable.get(table);
    }

    private static int columnIndex(DensityFunctions.Marker.Type type) {
        return type == DensityFunctions.Marker.Type.FlatCache ? 0 : type == DensityFunctions.Marker.Type.Cache2D ? 1 : -1;
    }

    public static DensityFunction column(Columns columns, DensityFunctions.Marker m) {
        int i = columnIndex(m.type());
        if (i < 0) return null;
        SharedColumn[] c = columns.byInner.get(m.wrapped());
        if (c == null || c[i] == null) return null;
        columnHits.increment();
        return c[i];
    }

    private static SharedColumn column(Columns columns, DensityFunctions.Marker.Type type, DensityFunction mappedInner,
                                       Map<DensityFunction, DensityFunction> compiled) {
        SharedColumn[] c = columns.byInner.computeIfAbsent(mappedInner, k -> new SharedColumn[2]);
        int i = columnIndex(type);
        if (c[i] == null) {
            DensityFunction fn = compiled != null ? compiled.computeIfAbsent(mappedInner, DensityCompiler::compile) : DensityCompiler.compile(mappedInner);
            c[i] = new SharedColumn(fn, i == 0, i == 0 ? columns.flat++ : 0, columns);
        }
        return c[i];
    }

    /* Comparison fills must build independent mappings. */
    public static final ThreadLocal<boolean[]> PLAIN_MAPPING = ThreadLocal.withInitial(() -> new boolean[1]);

    private DensityPure() {
    }

    /* Null means sharing is unavailable for this router. */
    public static IdentityHashMap<Object, Object> forRouter(NoiseRouter router) {
        IdentityHashMap<Object, IdentityHashMap<Object, Object>> m = byRouter;
        IdentityHashMap<Object, Object> t = m.get(router);
        if (t != null || m.containsKey(router)) return t;
        synchronized (BUILD) {
            m = byRouter;
            if (m.containsKey(router)) return m.get(router);
            try {
                t = build(router);
            } catch (RuntimeException | StackOverflowError e) {
                t = null;
                LOGGER.warn("Unium: density functions are not shared for a router ({}); every NoiseChunk maps its own", e.toString());
            }
            IdentityHashMap<Object, IdentityHashMap<Object, Object>> next = new IdentityHashMap<>(m);
            next.put(router, t);
            byRouter = next;
            return t;
        }
    }

    static void clear() {
        synchronized (BUILD) {
            byRouter = new IdentityHashMap<>();
            columnsByTable = new IdentityHashMap<>();
            SharedColumn.reset();
        }
    }

    private static final DensityFunction.Visitor PLAIN = f -> f instanceof DensityFunctions.HolderHolder h ? h.function().value() : f;

    /* The returned table must remain read-only. */
    public static IdentityHashMap<Object, Object> build(NoiseRouter router) {
        long t0 = System.nanoTime();
        IdentityHashMap<Object, Boolean> pure = new IdentityHashMap<>(4096);
        List<DensityFunction> roots = List.of(router.barrierNoise(), router.fluidLevelFloodednessNoise(), router.fluidLevelSpreadNoise(), router.lavaNoise(),
                router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.depth(), router.ridges(),
                router.initialDensityWithoutJaggedness(), router.finalDensity(), router.veinToggle(), router.veinRidged(), router.veinGap());
        for (DensityFunction f : roots) pure(f, pure, 0);
        /* Cache only a marker's pure child so the marker still passes through NoiseChunk.wrap. */

        IdentityHashMap<Object, Boolean> entries = new IdentityHashMap<>();
        List<DensityFunctions.Marker> markers = new java.util.ArrayList<>();
        for (DensityFunction f : roots) if (pure.get(f) == Boolean.TRUE) entry(f, entries, markers);
        IdentityHashMap<Object, Boolean> walked = new IdentityHashMap<>();
        for (DensityFunction f : roots) entryPoints(f, pure, entries, markers, walked, 0);

        IdentityHashMap<Object, Object> memo = new IdentityHashMap<>(Math.max(64, pure.size() * 2));
        Columns columns = new Columns();
        // Match NoiseChunk.wrap's equality merging so equal nodes share caches.

        Map<DensityFunction, DensityFunction> first = new java.util.HashMap<>();
        Map<DensityFunction, DensityFunction> compiled = new java.util.HashMap<>();
        DensityFunction.Visitor plain = f -> {
            if (f instanceof DensityFunctions.HolderHolder h) return h.function().value();

            if (f instanceof DensityFunctions.Marker m && columnIndex(m.type()) >= 0) return column(columns, m.type(), m.wrapped(), compiled);
            if (!SharedColumn.enabled || BoostStats.verify) return f;
            DensityFunction known = first.putIfAbsent(f, f);
            return known != null ? known : f;
        };
        DensityFunction.Visitor v = DensityMemo.visitor(plain, memo);
        IdentityHashMap<Object, Object> table = new IdentityHashMap<>(Math.max(64, entries.size() * 2));
        int pureNodes = 0;
        for (Map.Entry<Object, Boolean> e : pure.entrySet()) if (e.getValue()) pureNodes++;
        for (Object f : entries.keySet()) {
            DensityFunction mapped = ((DensityFunction) f).mapAll(v);
            DensityFunction c = compiled.computeIfAbsent(mapped, DensityCompiler::compile);
            table.put(f, c);
        }
        for (DensityFunctions.Marker m : markers) column(columns, m.type(), (DensityFunction) table.get(m.wrapped()), compiled);
        if (!columns.byInner.isEmpty()) {
            IdentityHashMap<Object, Columns> next = new IdentityHashMap<>(columnsByTable);
            next.put(table, columns);
            columnsByTable = next;
        }
        int caches = 0;
        for (SharedColumn[] c : columns.byInner.values()) caches += (c[0] != null ? 1 : 0) + (c[1] != null ? 1 : 0);
        tables.increment();
        String report = String.format(java.util.Locale.ROOT, "%d of %d router nodes are shared between NoiseChunks (%d entry points, %d shared column caches), built in %.1f ms",
                pureNodes, pure.size(), table.size(), caches, (System.nanoTime() - t0) / 1e6);
        if (!report.equals(lastReport)) {
            lastReport = report;
            LOGGER.info("Unium: density functions: {}", report);
        }
        return table;
    }

    private static boolean pure(DensityFunction f, IdentityHashMap<Object, Boolean> memo, int depth) {
        Boolean known = memo.get(f);
        if (known != null) return known;
        boolean r = depth <= 256 && compute(f, memo, depth);
        memo.put(f, r);
        return r;
    }

    private static boolean compute(DensityFunction f, IdentityHashMap<Object, Boolean> memo, int d) {
        if (f instanceof DensityFunctions.Marker m) {
            boolean inside = pure(m.wrapped(), memo, d + 1); // A stateful parent may still have pure children.
            // Verification requires vanilla cache objects.

            if (!inside || !SharedColumn.enabled || BoostStats.verify) return false;
            return m.type() == DensityFunctions.Marker.Type.FlatCache || m.type() == DensityFunctions.Marker.Type.Cache2D && NoiseShare.readsNoY(m.wrapped());
        }
        if (f == DensityFunctions.BeardifierMarker.INSTANCE || f == DensityFunctions.BlendAlpha.INSTANCE || f == DensityFunctions.BlendOffset.INSTANCE) return false;
        if (f instanceof DensityFunctions.Ap2 a) return pure(a.argument1(), memo, d + 1) & pure(a.argument2(), memo, d + 1);
        if (f instanceof DensityFunctions.MulOrAdd m) return pure(m.input(), memo, d + 1);
        if (f instanceof DensityFunctions.Mapped m) return pure(m.input(), memo, d + 1);
        if (f instanceof DensityFunctions.Clamp c) return pure(c.input(), memo, d + 1);
        if (f instanceof DensityFunctions.RangeChoice r) {
            return pure(r.input(), memo, d + 1) & pure(r.whenInRange(), memo, d + 1) & pure(r.whenOutOfRange(), memo, d + 1);
        }
        if (f instanceof DensityFunctions.ShiftedNoise s) {
            return pure(s.shiftX(), memo, d + 1) & pure(s.shiftY(), memo, d + 1) & pure(s.shiftZ(), memo, d + 1);
        }
        if (f instanceof DensityFunctions.WeirdScaledSampler w) return pure(w.input(), memo, d + 1);
        if (f instanceof DensityFunctions.BlendDensity b) return pure(b.input(), memo, d + 1);
        if (f instanceof DensityFunctions.HolderHolder h) return pure(h.function().value(), memo, d + 1);
        if (f instanceof DensityFunctions.Spline s) return splinePure(s.spline(), memo, d + 1);
        if (f instanceof DensityFunctions.Constant || f instanceof DensityFunctions.YClampedGradient || f instanceof DensityFunctions.Noise
                || f instanceof BlendedNoise) return true;
        String name = f.getClass().getName();
        return name.equals("net.minecraft.world.level.levelgen.DensityFunctions$ShiftA") || name.equals("net.minecraft.world.level.levelgen.DensityFunctions$ShiftB")
                || name.equals("net.minecraft.world.level.levelgen.DensityFunctions$Shift")
                || name.equals("net.minecraft.world.level.levelgen.DensityFunctions$EndIslandDensityFunction");
    }

    private static boolean splinePure(CubicSpline<?, ?> spline, IdentityHashMap<Object, Boolean> memo, int d) {
        if (spline instanceof CubicSpline.Constant<?, ?>) return true;
        if (spline instanceof CubicSpline.Multipoint<?, ?> m) {
            boolean r = m.coordinate() instanceof DensityFunctions.Spline.Coordinate c && pure(c.function().value(), memo, d + 1);
            for (CubicSpline<?, ?> v : m.values()) r &= splinePure(v, memo, d + 1);
            return r;
        }
        return false;
    }

    private static void entryPoints(DensityFunction f, IdentityHashMap<Object, Boolean> pure, IdentityHashMap<Object, Boolean> entries,
                                    List<DensityFunctions.Marker> markers, IdentityHashMap<Object, Boolean> walked, int d) {
        if (d > 256 || pure.get(f) != Boolean.FALSE || walked.put(f, Boolean.TRUE) != null) return;
        for (DensityFunction c : children(f)) {
            if (pure.get(c) == Boolean.TRUE) entry(c, entries, markers);
            else entryPoints(c, pure, entries, markers, walked, d + 1);
        }
    }

    private static void entry(DensityFunction f, IdentityHashMap<Object, Boolean> entries, List<DensityFunctions.Marker> markers) {
        if (f instanceof DensityFunctions.Marker m) {
            entries.put(m.wrapped(), Boolean.TRUE);
            markers.add(m);
        } else {
            entries.put(f, Boolean.TRUE);
        }
    }

    private static List<DensityFunction> children(DensityFunction f) {
        if (f instanceof DensityFunctions.Marker m) return List.of(m.wrapped());
        if (f instanceof DensityFunctions.Ap2 a) return List.of(a.argument1(), a.argument2());
        if (f instanceof DensityFunctions.MulOrAdd m) return List.of(m.input());
        if (f instanceof DensityFunctions.Mapped m) return List.of(m.input());
        if (f instanceof DensityFunctions.Clamp c) return List.of(c.input());
        if (f instanceof DensityFunctions.RangeChoice r) return List.of(r.input(), r.whenInRange(), r.whenOutOfRange());
        if (f instanceof DensityFunctions.ShiftedNoise s) return List.of(s.shiftX(), s.shiftY(), s.shiftZ());
        if (f instanceof DensityFunctions.WeirdScaledSampler w) return List.of(w.input());
        if (f instanceof DensityFunctions.BlendDensity b) return List.of(b.input());
        if (f instanceof DensityFunctions.HolderHolder h) return List.of(h.function().value());
        if (f instanceof DensityFunctions.Spline s) {
            List<DensityFunction> out = new java.util.ArrayList<>();
            splineCoordinates(s.spline(), out);
            return out;
        }
        return List.of();
    }

    private static void splineCoordinates(CubicSpline<?, ?> spline, List<DensityFunction> out) {
        if (spline instanceof CubicSpline.Multipoint<?, ?> m) {
            if (m.coordinate() instanceof DensityFunctions.Spline.Coordinate c) out.add(c.function().value());
            for (CubicSpline<?, ?> v : m.values()) splineCoordinates(v, out);
        }
    }

    public static String summary() {
        return "shared density subtrees " + (enabled ? hits.sum() + " reused, " + columnHits.sum() + " markers answered with a shared column cache, the last NoiseChunk rebuilt "
                + DensityMemo.routerSize + " nodes" : "off") + (lastReport != null ? " (" + lastReport + ")" : "");
    }
}
