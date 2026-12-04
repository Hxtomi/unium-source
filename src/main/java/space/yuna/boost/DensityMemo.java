package space.yuna.boost;

import java.util.IdentityHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/* Hash caching requires stable component hashes. */
public final class DensityMemo {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.densityMemo"));

    public static volatile boolean hashCache = !"false".equals(System.getProperty("unium.densityHash"));
    /* Previous mapping sizes guide allocation. */
    public static volatile int routerSize, climateSize;
    public static final LongAdder mappings = new LongAdder();
    public static final LongAdder hits = new LongAdder();
    public static final LongAdder verifyEqual = new LongAdder();
    public static final LongAdder verifyDifferent = new LongAdder();

    public static final LongAdder verifyStructures = new LongAdder();

    private DensityMemo() {
    }

    public static final class Visitor implements DensityFunction.Visitor {
        final DensityFunction.Visitor inner;
        final IdentityHashMap<Object, Object> memo;
        /* Read-only shared subtrees from DensityPure, or null. */
        final IdentityHashMap<Object, Object> pure;
        /* Read-only shared column caches from DensityPure, or null. */
        final DensityPure.Columns columns;

        Visitor(DensityFunction.Visitor inner, IdentityHashMap<Object, Object> memo, IdentityHashMap<Object, Object> pure) {
            this.inner = inner;
            this.memo = memo;
            this.pure = pure;
            this.columns = DensityPure.columns(pure);
        }

        @Override
        public DensityFunction apply(DensityFunction f) {
            if (columns != null && f instanceof net.minecraft.world.level.levelgen.DensityFunctions.Marker m) {
                DensityFunction shared = DensityPure.column(columns, m);
                if (shared != null) return shared;
            }
            return inner.apply(f);
        }

        @Override
        public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder noise) {
            return inner.visitNoise(noise);
        }
    }

    public static DensityFunction.Visitor wrap(DensityFunction.Visitor v, IdentityHashMap<Object, Object> memo) {
        return wrap(v, memo, null);
    }

    public static DensityFunction.Visitor wrap(DensityFunction.Visitor v, IdentityHashMap<Object, Object> memo, IdentityHashMap<Object, Object> pure) {
        if (!enabled || memo == null || v instanceof Visitor) return v;
        mappings.increment();
        return new Visitor(v, memo, pure);
    }

    /* Shared-copy construction needs memoization even when disabled for normal mapping. */
    static DensityFunction.Visitor visitor(DensityFunction.Visitor v, IdentityHashMap<Object, Object> memo) {
        return new Visitor(v, memo, null);
    }

    /* Null requires the original mapAll path. */
    public static Object lookup(DensityFunction.Visitor v, Object node) {
        if (!(v instanceof Visitor m)) return null;
        if (m.pure != null) {
            Object p = m.pure.get(node);
            if (p != null) {
                DensityPure.hits.increment();
                return p;
            }
        }
        Object r = m.memo.get(node);
        if (r != null) hits.increment();
        return r;
    }

    public static void remember(DensityFunction.Visitor v, Object node, Object result) {
        if (v instanceof Visitor m && result != null) m.memo.put(node, result);
    }

    public static void verified(boolean same, String what) {
        (same ? verifyEqual : verifyDifferent).increment();
        if (!what.startsWith("record hash")) verifyStructures.increment();
        if (same) BoostStats.verifyEqual.incrementAndGet();
        else {
            BoostStats.verifyDifferent.incrementAndGet();
            LOGGER.error("Unium verify: memoised density mapping differs from vanilla ({})", what);
        }
    }

    public static String summary() {
        return "density mappings memoised " + mappings.sum() + " (" + hits.sum() + " revisits answered)"
                + (enabled ? "" : " off") + (hashCache ? "" : ", record hash cache off")
                + (verifyEqual.sum() + verifyDifferent.sum() > 0 ? " (verify " + verifyEqual.sum() + " equal / " + verifyDifferent.sum() + " different, " + verifyStructures.sum() + " of them whole routers/samplers)" : "");
    }
}
