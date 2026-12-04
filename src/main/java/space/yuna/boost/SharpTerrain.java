package space.yuna.boost;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;

/* Omits aquifers, surface rules and structure adjustment. Thin overhangs may be missed. */
final class SharpTerrain {

    static final boolean ENABLED = !"false".equals(System.getProperty("unium.lodSharp"));

    static final int ABOVE = Integer.getInteger("unium.lodSharpAbove", 24);
    static final LongAdder built = new LongAdder(), nanos = new LongAdder(), unsupported = new LongAdder();
    static volatile boolean failed;

    private SharpTerrain() {
    }

    private static final class Cell implements DensityFunction.FunctionContext {
        int x, y, z;
        double fx, fy, fz;

        @Override
        public int blockX() {
            return x;
        }

        @Override
        public int blockY() {
            return y;
        }

        @Override
        public int blockZ() {
            return z;
        }
    }

    private static final class Corner implements DensityFunction.FunctionContext {
        int x, y, z;

        @Override
        public int blockX() {
            return x;
        }

        @Override
        public int blockY() {
            return y;
        }

        @Override
        public int blockZ() {
            return z;
        }
    }

    private static final class Lerp implements DensityFunction {
        final DensityFunction inner;
        final Cell cell;
        double n000, n001, n100, n101, n010, n011, n110, n111;

        Lerp(DensityFunction inner, Cell cell) {
            this.inner = inner;
            this.cell = cell;
        }

        @Override
        public double compute(FunctionContext c) {
            if (c != cell) return inner.compute(c);
            // Keep vanilla's y, x, z interpolation order.
            double fy = cell.fy, fx = cell.fx, fz = cell.fz;
            double xz00 = n000 + fy * (n010 - n000), xz10 = n100 + fy * (n110 - n100);
            double xz01 = n001 + fy * (n011 - n001), xz11 = n101 + fy * (n111 - n101);
            double z0 = xz00 + fx * (xz10 - xz00), z1 = xz01 + fx * (xz11 - xz01);
            return z0 + fz * (z1 - z0);
        }

        @Override
        public void fillArray(double[] a, ContextProvider p) {
            p.fillAllDirectly(a, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            inner.mapAll(visitor);
            return visitor.apply(this);
        }

        @Override
        public double minValue() {
            return inner.minValue();
        }

        @Override
        public double maxValue() {
            return inner.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("Unium terrain preview interpolation");
        }
    }

    /* One evaluator per thread. */
    private static final class Eval {
        final NoiseRouter router;
        final Cell cell = new Cell();
        final Corner corner = new Corner();
        final DensityFunction density;
        final Lerp[] lerps;
        final boolean ok;

        double[][][] values = new double[0][][];
        boolean[][] known = new boolean[0][];
        int columns, levels;

        Eval(LodTerrain.Shape s) {
            this.router = s.router;
            List<Lerp> found = new ArrayList<>();
            Map<DensityFunction, DensityFunction> seen = new HashMap<>();
            DensityFunction.Visitor v = f -> {
                if (f instanceof DensityFunctions.HolderHolder h) return h.function().value();
                if (f instanceof DensityFunctions.Marker m) {
                    DensityFunctions.Marker.Type t = m.type();
                    if (t == DensityFunctions.Marker.Type.FlatCache || t == DensityFunctions.Marker.Type.Cache2D)
                        return seen.computeIfAbsent(m, k -> new LodTerrain.Col(m.wrapped(), t == DensityFunctions.Marker.Type.FlatCache));
                    if (t == DensityFunctions.Marker.Type.Interpolated)
                        return seen.computeIfAbsent(m, k -> {
                            Lerp l = new Lerp(m.wrapped(), cell);
                            found.add(l);
                            return l;
                        });
                    return m.wrapped(); // Single-point samples must recompute cache_once and cache_all_in_cell.
                }
                return f;
            };
            this.density = s.router.finalDensity().mapAll(v);
            this.lerps = found.toArray(new Lerp[0]);
            // Nested interpolation has no defined corner-fill value here.
            boolean[] nested = new boolean[1];
            for (Lerp l : lerps) l.inner.mapAll(f -> {
                if (f instanceof Lerp) nested[0] = true;
                return f;
            });
            // No interpolated markers means the cell interpolation is unknown.

            this.ok = !nested[0] && lerps.length > 0;
        }

        void reset(int columns, int levels) {
            if (values.length != lerps.length || this.columns != columns || this.levels != levels) {
                values = new double[lerps.length][columns][levels];
                known = new boolean[columns][levels];
                this.columns = columns;
                this.levels = levels;
            } else {
                for (boolean[] k : known) java.util.Arrays.fill(k, false);
            }
        }
    }

    private static final ThreadLocal<Eval> EVAL = new ThreadLocal<>();

    private static Eval eval(LodTerrain.Shape s) {
        Eval e = EVAL.get();
        if (e == null || e.router != s.router) {
            e = new Eval(s);
            EVAL.set(e);
        }
        return e;
    }

    /* Null means the caller must use another preview path. */
    static LodTerrain.Built build(LodTerrain.Shape s, int cx, int cz, LodTerrain.View view) {
        return build(s, cx, cz, view, null);
    }

    static LodTerrain.Built build(LodTerrain.Shape s, int cx, int cz, LodTerrain.View view, int[] range) {
        long t0 = System.nanoTime();
        int[] ground = ground(s, cx, cz, range);
        if (ground == null) return null;
        LodTerrain.Built b = LodTerrain.build(s, cx, cz, view, ground);
        built.increment();
        nanos.add(System.nanoTime() - t0);
        return b;
    }

    /* Top stone heights indexed by z * 16 + x. NONE marks missing ground. */
    static int[] ground(LodTerrain.Shape s, int cx, int cz) {
        return ground(s, cx, cz, null);
    }

    private static int[] ground(LodTerrain.Shape s, int cx, int cz, int[] range) {
        Eval e = eval(s);
        int cw = s.cellWidth, ch = s.cellHeight;
        if (!e.ok || 16 % cw != 0) {
            unsupported.increment();
            return null;
        }
        if (range == null) range = LodTerrain.preliminaryRange(s, cx, cz);
        if (range == null) return null;
        int n = 16 / cw, nc = n + 1;
        int minLevel = Mth.floorDiv(s.fullMinY, ch), maxLevel = Mth.floorDiv(s.fullTop, ch);
        int start = Mth.clamp(Mth.floorDiv(range[1] + ABOVE, ch) + 1, minLevel, maxLevel);
        e.reset(nc * nc, maxLevel - minLevel + 1);
        int bx0 = cx << 4, bz0 = cz << 4;
        int[] ground = new int[256];
        Cell cell = e.cell;
        for (int ci = 0; ci < n; ci++) {
            for (int cj = 0; cj < n; cj++) {
                for (int ix = 0; ix < cw; ix++) {
                    for (int iz = 0; iz < cw; iz++) {
                        int x = ci * cw + ix, z = cj * cw + iz;
                        cell.x = bx0 + x;
                        cell.z = bz0 + z;
                        cell.fx = (double) ix / (double) cw;
                        cell.fz = (double) iz / (double) cw;
                        ground[z * 16 + x] = column(e, s, bx0, bz0, ci, cj, nc, start, minLevel, maxLevel);
                    }
                }
            }
        }
        return ground;
    }

    private static int column(Eval e, LodTerrain.Shape s, int bx0, int bz0, int ci, int cj, int nc, int start, int minLevel, int maxLevel) {
        int ch = s.cellHeight;
        int level = start;
        if (level < maxLevel && boundary(e, s, bx0, bz0, ci, cj, nc, level, minLevel) > 0) {
            while (level + 1 < maxLevel && boundary(e, s, bx0, bz0, ci, cj, nc, level + 1, minLevel) > 0) level++;
        } else {
            do {
                level--;
            } while (level >= minLevel && boundary(e, s, bx0, bz0, ci, cj, nc, level, minLevel) <= 0);
            if (level < minLevel) return LodTerrain.NONE;
        }

        load(e, s, bx0, bz0, ci, cj, nc, level, level + 1, minLevel);
        Cell cell = e.cell;
        int y0 = level * ch;
        for (int y = y0 + ch - 1; y > y0; y--) {
            cell.y = y;
            cell.fy = (double) (y - y0) / (double) ch;
            if (e.density.compute(cell) > 0) return y;
        }
        return y0;
    }

    private static double boundary(Eval e, LodTerrain.Shape s, int bx0, int bz0, int ci, int cj, int nc, int level, int minLevel) {
        load(e, s, bx0, bz0, ci, cj, nc, level, level, minLevel); // At fy=0, upper corners do not contribute.
        Cell cell = e.cell;
        cell.y = level * s.cellHeight;
        cell.fy = 0;
        return e.density.compute(cell);
    }

    private static void load(Eval e, LodTerrain.Shape s, int bx0, int bz0, int ci, int cj, int nc, int lower, int upper, int minLevel) {
        int c00 = ci * nc + cj, c01 = c00 + 1, c10 = c00 + nc, c11 = c10 + 1;
        int l = lower - minLevel, u = upper - minLevel;
        need(e, s, bx0, bz0, ci, cj, c00, lower, l);
        need(e, s, bx0, bz0, ci, cj + 1, c01, lower, l);
        need(e, s, bx0, bz0, ci + 1, cj, c10, lower, l);
        need(e, s, bx0, bz0, ci + 1, cj + 1, c11, lower, l);
        if (u != l) {
            need(e, s, bx0, bz0, ci, cj, c00, upper, u);
            need(e, s, bx0, bz0, ci, cj + 1, c01, upper, u);
            need(e, s, bx0, bz0, ci + 1, cj, c10, upper, u);
            need(e, s, bx0, bz0, ci + 1, cj + 1, c11, upper, u);
        }
        Lerp[] lerps = e.lerps;
        for (int k = 0; k < lerps.length; k++) {
            Lerp p = lerps[k];
            double[][] v = e.values[k];
            p.n000 = v[c00][l];
            p.n001 = v[c01][l];
            p.n100 = v[c10][l];
            p.n101 = v[c11][l];
            p.n010 = v[c00][u];
            p.n011 = v[c01][u];
            p.n110 = v[c10][u];
            p.n111 = v[c11][u];
        }
    }

    private static void need(Eval e, LodTerrain.Shape s, int bx0, int bz0, int ci, int cj, int column, int level, int index) {
        if (e.known[column][index]) return;
        e.known[column][index] = true;
        Corner c = e.corner;
        c.x = bx0 + ci * s.cellWidth;
        c.y = level * s.cellHeight;
        c.z = bz0 + cj * s.cellWidth;
        Lerp[] lerps = e.lerps;
        for (int k = 0; k < lerps.length; k++) e.values[k][column][index] = lerps[k].inner.compute(c);
    }

    static String summary() {
        long n = built.sum();
        return n == 0 && unsupported.sum() == 0 ? "" : String.format(java.util.Locale.ROOT, ", %d at the generator's heights only (%.2f ms each)%s%s", n, n == 0 ? 0.0 : nanos.sum() / 1e6 / n,
                unsupported.sum() > 0 ? ", " + unsupported.sum() + " not possible with this noise router" : "", failed ? ", stopped after an error" : "");
    }
}
