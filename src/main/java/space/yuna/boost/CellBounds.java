package space.yuna.boost;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import space.yuna.boost.mixin.BeardifierAccessor;
import space.yuna.boost.mixin.NoiseInterpolatorAccessor;

public final class CellBounds {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static volatile boolean enabled = "true".equals(System.getProperty("unium.cellBounds"));
    public static final LongAdder plans = new LongAdder();
    public static final LongAdder tried = new LongAdder();
    public static final LongAdder proven = new LongAdder();
    public static final LongAdder fillsSkipped = new LongAdder();
    public static final LongAdder verifyEqual = new LongAdder();
    public static final LongAdder verifyDifferent = new LongAdder();
    private static final Map<String, LongAdder> UNSUPPORTED = new ConcurrentHashMap<>();
    private static final String YUNG_MIXIN = "com.yungnickyoung.minecraft.yungsapi.mixin.BeardifierMixin";
    /* C2ME stores a snapshot of the same structure pieces. */
    private static final String C2ME_MIXIN = "com.ishland.c2me.opts.worldgen.vanilla.mixin.structure_weight.MixinBeardifierBounds";
    private static volatile Boolean beardifierMixinsOk;
    private static volatile java.lang.reflect.Method yungRigid, yungJunction;

    private CellBounds() {
    }

    public static final class Cell {
        public int y0;
        public int height;
    }

    /* A true eval result makes lo and hi valid for the whole cell. */
    public abstract static class Node {
        double lo, hi;

        abstract boolean eval(Cell c);
    }

    /* Null means the root cannot be bounded. */
    public static Node plan(DensityFunction filler, boolean blenderEmpty) {
        plans.increment();
        Node n = build(filler, blenderEmpty, 0);
        return n instanceof Unknown ? null : n;
    }

    public static boolean atMostZero(Node plan, Cell c) {
        tried.increment();
        if (plan.eval(c) && plan.hi <= 0.0) {
            proven.increment();
            return true;
        }
        return false;
    }

    private static Node build(DensityFunction f, boolean blenderEmpty, int depth) {
        if (depth > 64) return unknown("depth");
        f = DensityCompiler.unwrap(f);
        if (f instanceof DensityFunctions.Ap2 a) {
            Node x = build(a.argument1(), blenderEmpty, depth + 1), y = build(a.argument2(), blenderEmpty, depth + 1);
            return switch (a.type()) {
                case ADD -> new Add(x, y);
                case MUL -> new Mul(x, y);
                case MIN -> new Min(x, y, a.argument2().minValue());
                case MAX -> new Max(x, y, a.argument2().maxValue());
            };
        }
        if (f instanceof DensityFunctions.MulOrAdd m) {
            Node x = build(m.input(), blenderEmpty, depth + 1);
            return m.specificType() == DensityFunctions.MulOrAdd.Type.MUL ? new MulConst(x, m.argument()) : new AddConst(x, m.argument());
        }
        if (f instanceof DensityFunctions.Mapped m) return new Mapped(build(m.input(), blenderEmpty, depth + 1), m.type());
        if (f instanceof DensityFunctions.Clamp c) return new Clamp(build(c.input(), blenderEmpty, depth + 1), c.minValue(), c.maxValue());
        if (f instanceof DensityFunctions.RangeChoice r) {
            return new Range(build(r.input(), blenderEmpty, depth + 1), r.minInclusive(), r.maxExclusive(),
                    build(r.whenInRange(), blenderEmpty, depth + 1), build(r.whenOutOfRange(), blenderEmpty, depth + 1));
        }
        if (f instanceof DensityFunctions.Constant k) return new Const(k.value());
        if (f instanceof DensityFunctions.YClampedGradient g) return new YOnly(g);
        if (f instanceof DensityFunctions.BlendDensity b) return blenderEmpty ? build(b.input(), true, depth + 1) : unknown("BlendDensity (blending)");
        if (f instanceof DensityFunctions.BlendAlpha) return new Const(1.0);
        if (f instanceof DensityFunctions.BlendOffset) return new Const(0.0);
        if (f instanceof DensityFunctions.BeardifierMarker) return new Const(0.0);
        if (f instanceof DensityFunctions.HolderHolder h) return build(h.function().value(), blenderEmpty, depth + 1);
        if (f instanceof NoiseChunk.NoiseInterpolator) return new Interp((NoiseInterpolatorAccessor) f);
        if (f instanceof Beardifier b) return beardifierZero(b) ? new Const(0.0) : unknown("Beardifier (pieces nearby)");
        return unknown(f.getClass().getName());
    }

    private static Node unknown(String what) {
        UNSUPPORTED.computeIfAbsent(what, k -> new LongAdder()).increment();
        return Unknown.INSTANCE;
    }

    static boolean beardifierZero(Beardifier b) {
        if (b.getClass() != Beardifier.class || !beardifierMixinsOk()) return false;
        BeardifierAccessor acc = (BeardifierAccessor) b;
        if (acc.unium$pieces().hasNext() || acc.unium$junctions().hasNext()) return false;
        java.lang.reflect.Method r = yungRigid, j = yungJunction;
        if (r == null) return true;
        try {
            Object ri = r.invoke(b), ji = j.invoke(b);
            return (ri == null || !((java.util.ListIterator<?>) ri).hasNext()) && (ji == null || !((java.util.ListIterator<?>) ji).hasNext());
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private static boolean beardifierMixinsOk() {
        Boolean ok = beardifierMixinsOk;
        if (ok == null) {
            synchronized (CellBounds.class) {
                if (beardifierMixinsOk == null) beardifierMixinsOk = checkBeardifierMixins();
                ok = beardifierMixinsOk;
            }
        }
        return ok;
    }

    private static boolean checkBeardifierMixins() {
        try {
            ClassInfo info = ClassInfo.fromCache("net/minecraft/world/level/levelgen/Beardifier");
            if (info != null) {
                for (IMixinInfo mixin : info.getAppliedMixins()) {
                    String name = mixin.getClassName();
                    if (name.startsWith("space.yuna.boost.") || name.equals(C2ME_MIXIN)) continue;
                    if (name.equals(YUNG_MIXIN)) {
                        yungRigid = Beardifier.class.getMethod("getEnhancedRigidIterator");
                        yungJunction = Beardifier.class.getMethod("getEnhancedJunctionIterator");
                        continue;
                    }
                    LOGGER.warn("Unium: cell bounds treat every beardifier as unknown, {} changes Beardifier", name);
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            LOGGER.warn("Unium: cell bounds treat every beardifier as unknown ({})", t.toString());
            return false;
        }
    }

    private static double up(double x) {
        return x + (Math.abs(x) * 0x1p-48 + 0x1p-1000);
    }

    private static double down(double x) {
        return x - (Math.abs(x) * 0x1p-48 + 0x1p-1000);
    }

    private static boolean finite(Node n) {
        return !Double.isNaN(n.lo) && !Double.isNaN(n.hi) && !Double.isInfinite(n.lo) && !Double.isInfinite(n.hi);
    }

    static final class Unknown extends Node {
        static final Unknown INSTANCE = new Unknown();

        @Override boolean eval(Cell c) { return false; }
    }

    static final class Const extends Node {
        Const(double v) { lo = v; hi = v; }

        @Override boolean eval(Cell c) { return !Double.isNaN(lo) && !Double.isInfinite(lo); }
    }

    static final class YOnly extends Node {
        final DensityFunction f;
        int lastY0 = Integer.MIN_VALUE, lastHeight;

        YOnly(DensityFunction f) { this.f = f; }

        @Override boolean eval(Cell c) {
            if (c.y0 != lastY0 || c.height != lastHeight) {
                double l = Double.POSITIVE_INFINITY, h = Double.NEGATIVE_INFINITY;
                for (int y = c.y0; y < c.y0 + c.height; y++) {
                    double v = f.compute(new DensityFunction.SinglePointContext(0, y, 0));
                    l = Math.min(l, v);
                    h = Math.max(h, v);
                }
                lo = l;
                hi = h;
                lastY0 = c.y0;
                lastHeight = c.height;
            }
            return finite(this);
        }
    }

    /* Allow rounding error from three nested lerps. */
    static final class Interp extends Node {
        final NoiseInterpolatorAccessor i;

        Interp(NoiseInterpolatorAccessor i) { this.i = i; }

        @Override boolean eval(Cell c) {
            double a = i.unium$n000(), b = i.unium$n001(), d = i.unium$n100(), e = i.unium$n101();
            double f = i.unium$n010(), g = i.unium$n011(), h = i.unium$n110(), k = i.unium$n111();
            double l = Math.min(Math.min(Math.min(a, b), Math.min(d, e)), Math.min(Math.min(f, g), Math.min(h, k)));
            double u = Math.max(Math.max(Math.max(a, b), Math.max(d, e)), Math.max(Math.max(f, g), Math.max(h, k)));
            double margin = (Math.abs(l) + Math.abs(u)) * 0x1p-40 + 0x1p-1000;
            lo = l - margin;
            hi = u + margin;
            return finite(this);
        }
    }

    static final class Add extends Node {
        final Node x, y;

        Add(Node x, Node y) { this.x = x; this.y = y; }

        @Override boolean eval(Cell c) {
            if (!x.eval(c) || !y.eval(c)) return false;
            lo = down(x.lo + y.lo);
            hi = up(x.hi + y.hi);
            return finite(this);
        }
    }

    static final class Mul extends Node {
        final Node x, y;

        Mul(Node x, Node y) { this.x = x; this.y = y; }

        @Override boolean eval(Cell c) {
            if (!x.eval(c)) return false;
            if (x.lo == 0.0 && x.hi == 0.0) { lo = 0.0; hi = 0.0; return true; } // Keep vanilla's zero short circuit.
            if (!y.eval(c)) return false;
            double p = x.lo * y.lo, q = x.lo * y.hi, r = x.hi * y.lo, s = x.hi * y.hi;
            lo = down(Math.min(Math.min(p, q), Math.min(r, s)));
            hi = up(Math.max(Math.max(p, q), Math.max(r, s)));
            if (x.lo <= 0.0 && x.hi >= 0.0) { lo = Math.min(lo, 0.0); hi = Math.max(hi, 0.0); }
            return finite(this);
        }
    }

    /* Match vanilla's short circuit using the declared minimum. */
    static final class Min extends Node {
        final Node x, y;
        final double minB;

        Min(Node x, Node y, double minB) { this.x = x; this.y = y; this.minB = minB; }

        @Override boolean eval(Cell c) {
            if (!x.eval(c)) return false;
            if (x.hi < minB) { lo = x.lo; hi = x.hi; return true; }
            if (!y.eval(c)) {

                lo = Double.NEGATIVE_INFINITY;
                hi = x.hi;
                return false;
            }
            lo = Math.min(x.lo, y.lo);
            hi = Math.min(x.hi, Math.max(y.hi, minB));
            return finite(this);
        }
    }

    /* Match vanilla's short circuit using the declared maximum. */
    static final class Max extends Node {
        final Node x, y;
        final double maxB;

        Max(Node x, Node y, double maxB) { this.x = x; this.y = y; this.maxB = maxB; }

        @Override boolean eval(Cell c) {
            if (!x.eval(c)) return false;
            if (x.lo > maxB) { lo = x.lo; hi = x.hi; return true; }
            if (!y.eval(c)) return false;
            lo = Math.max(x.lo, Math.min(y.lo, maxB));
            hi = Math.max(x.hi, y.hi);
            return finite(this);
        }
    }

    static final class MulConst extends Node {
        final Node x;
        final double k;

        MulConst(Node x, double k) { this.x = x; this.k = k; }

        @Override boolean eval(Cell c) {
            if (!x.eval(c)) return false;
            double p = x.lo * k, q = x.hi * k;
            lo = down(Math.min(p, q));
            hi = up(Math.max(p, q));
            return finite(this);
        }
    }

    static final class AddConst extends Node {
        final Node x;
        final double k;

        AddConst(Node x, double k) { this.x = x; this.k = k; }

        @Override boolean eval(Cell c) {
            if (!x.eval(c)) return false;
            lo = down(x.lo + k);
            hi = up(x.hi + k);
            return finite(this);
        }
    }

    static final class Clamp extends Node {
        final Node x;
        final double min, max;

        Clamp(Node x, double min, double max) { this.x = x; this.min = min; this.max = max; }

        @Override boolean eval(Cell c) {
            if (!x.eval(c)) return false;
            lo = Math.min(Math.max(x.lo, min), max);
            hi = Math.min(Math.max(x.hi, min), max);
            return finite(this);
        }
    }

    static final class Mapped extends Node {
        final Node x;
        final DensityFunctions.Mapped.Type type;

        Mapped(Node x, DensityFunctions.Mapped.Type type) { this.x = x; this.type = type; }

        @Override boolean eval(Cell c) {
            if (!x.eval(c)) return false;
            double l = x.lo, h = x.hi;
            switch (type) {
                case ABS, SQUARE -> {
                    double al = Math.abs(l), ah = Math.abs(h);
                    double mn = l <= 0.0 && h >= 0.0 ? 0.0 : Math.min(al, ah), mx = Math.max(al, ah);
                    if (type == DensityFunctions.Mapped.Type.SQUARE) { mn = mn * mn; mx = mx * mx; }
                    lo = down(mn);
                    hi = up(mx);
                }
                case CUBE -> { lo = down(l * l * l); hi = up(h * h * h); }
                case HALF_NEGATIVE -> { lo = down(l > 0.0 ? l : l * 0.5); hi = up(h > 0.0 ? h : h * 0.5); }
                case QUARTER_NEGATIVE -> { lo = down(l > 0.0 ? l : l * 0.25); hi = up(h > 0.0 ? h : h * 0.25); }
                case SQUEEZE -> {
                    double a = Math.min(Math.max(l, -1.0), 1.0), b = Math.min(Math.max(h, -1.0), 1.0);
                    lo = down(down(a / 2.0 - a * a * a / 24.0));
                    hi = up(up(b / 2.0 - b * b * b / 24.0));
                }
            }
            return finite(this);
        }
    }

    /* Range endpoints follow [min, max). */
    static final class Range extends Node {
        final Node in, whenIn, whenOut;
        final double min, max;

        Range(Node in, double min, double max, Node whenIn, Node whenOut) {
            this.in = in; this.min = min; this.max = max; this.whenIn = whenIn; this.whenOut = whenOut;
        }

        @Override boolean eval(Cell c) {
            if (!in.eval(c)) return false;
            boolean allIn = in.lo >= min && in.hi < max;
            boolean allOut = in.hi < min || in.lo >= max;
            if (allIn) return copy(whenIn, c);
            if (allOut) return copy(whenOut, c);
            if (!whenIn.eval(c)) return false;
            double l = whenIn.lo, h = whenIn.hi;
            if (!whenOut.eval(c)) return false;
            lo = Math.min(l, whenOut.lo);
            hi = Math.max(h, whenOut.hi);
            return finite(this);
        }

        private boolean copy(Node n, Cell c) {
            if (!n.eval(c)) return false;
            lo = n.lo;
            hi = n.hi;
            return true;
        }
    }

    public static void verified(boolean same) {
        (same ? verifyEqual : verifyDifferent).increment();
        if (same) BoostStats.verifyEqual.incrementAndGet();
        else {
            BoostStats.verifyDifferent.incrementAndGet();
            LOGGER.error("Unium verify: a cell proven <= 0 by its bounds has a positive density");
        }
    }

    public static String summary() {
        StringBuilder sb = new StringBuilder("cell bounds: ").append(proven.sum()).append('/').append(tried.sum())
                .append(" cells proven <= 0 before filling, ").append(fillsSkipped.sum()).append(" fills skipped, ")
                .append(plans.sum()).append(" plans");
        if (!enabled) sb.append(" (off)");
        if (!UNSUPPORTED.isEmpty()) {
            sb.append(", unknown nodes ");
            List<Map.Entry<String, LongAdder>> l = new java.util.ArrayList<>(UNSUPPORTED.entrySet());
            l.sort((p, q) -> Long.compare(q.getValue().sum(), p.getValue().sum()));
            for (int i = 0; i < Math.min(6, l.size()); i++) sb.append(i == 0 ? "" : "; ").append(l.get(i).getKey()).append(' ').append(l.get(i).getValue().sum());
        }
        if (verifyEqual.sum() + verifyDifferent.sum() > 0) sb.append(" (verify ").append(verifyEqual.sum()).append(" equal / ").append(verifyDifferent.sum()).append(" different)");
        return sb.toString();
    }
}
