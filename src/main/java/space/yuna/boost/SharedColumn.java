package space.yuna.boost;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/* Table reuse requires values independent of chunk-local context. */
public final class SharedColumn implements DensityFunction {

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.sharedColumns"));
    private static final AtomicInteger IDS = new AtomicInteger();
    public static final LongAdder created = new LongAdder();
    private static final int EMPTY = Integer.MIN_VALUE;

    private final DensityFunction f;
    private final boolean flat;
    /* Row index in the NoiseChunk's flat-cache table. */
    private final int index;
    /* Index in the thread's column cache. */
    private final int id;
    /* Reject tables belonging to a different mapped router. */
    private final Object owner;

    SharedColumn(DensityFunction f, boolean flat, int flatIndex, Object owner) {
        this.f = f;
        this.flat = flat;
        this.index = flatIndex;
        this.id = IDS.getAndIncrement();
        this.owner = owner;
        created.increment();
    }

    /* IDs may repeat after reset. Validate cache identity before reuse. */
    static void reset() {
        IDS.set(0);
    }

    public interface Host {
        /* NaN marks uncomputed values. Null means no shared caches. */
        double[] unium$columnStore();

        Object unium$columnOwner();

        int unium$columnX0();

        int unium$columnZ0();

        int unium$columnSide();
    }

    /* Tables belong to one thread. */
    public static final class Tables {
        double[] store;
        Object owner;
        int x0, z0, side;
        Last[] byId = new Last[64];
    }

    private static final class Last {
        final SharedColumn of;
        final int[] xs = {EMPTY, EMPTY, EMPTY, EMPTY}, zs = new int[4];
        final double[] values = new double[4];

        Last(SharedColumn of) {
            this.of = of;
        }
    }

    public interface Carrier {
        Tables unium$columns();
    }

    private static final ThreadLocal<Tables> LOCAL = ThreadLocal.withInitial(Tables::new);

    private static Tables tables() {
        Thread thread = Thread.currentThread();
        if (thread instanceof Carrier c) return c.unium$columns();
        return LOCAL.get();
    }

    /* Bare-position calls use the last table bound to this thread. */
    public static void anchor(Host host) {
        anchor(tables(), host);
    }

    private static void anchor(Tables t, Host host) {
        double[] store = host.unium$columnStore();
        if (store == t.store) return;
        t.store = store;
        t.owner = host.unium$columnOwner();
        t.x0 = host.unium$columnX0();
        t.z0 = host.unium$columnZ0();
        t.side = host.unium$columnSide();
    }

    @Override
    public double compute(FunctionContext c) {
        Tables t = tables();
        if (!flat) return column(t, c);
        int qx = c.blockX() >> 2, qz = c.blockZ() >> 2;
        if (c instanceof Host host) anchor(t, host);
        double[] store = t.store;
        if (store != null && t.owner == owner) {
            int side = t.side, i = qx - t.x0, j = qz - t.z0;
            if ((i | j) >= 0 && i < side && j < side) {
                int k = (index * side + i) * side + j;
                double v = store[k];
                if (v == v) return v;
                v = f.compute(new SinglePointContext(qx << 2, 0, qz << 2));
                store[k] = v;
                return v;
            }
        }
        /* Bare-position queries can cross chunk boundaries before the table is rebound. */

        return column(t, qx, qz, null);
    }

    private double column(Tables t, FunctionContext c) {
        return column(t, c.blockX(), c.blockZ(), c);
    }

    /* Flat columns sample quart corners at y=0. Block columns retain their context. */
    private double column(Tables t, int x, int z, FunctionContext c) {
        Last[] all = t.byId;
        if (id >= all.length) t.byId = all = java.util.Arrays.copyOf(all, Math.max(id + 1, all.length * 2));
        Last last = all[id];
        if (last == null || last.of != this) all[id] = last = new Last(this);
        int slot = (x & 1) << 1 | (z & 1);
        if (last.xs[slot] == x && last.zs[slot] == z) return last.values[slot];
        double v = c != null ? f.compute(c) : f.compute(new SinglePointContext(x << 2, 0, z << 2));
        last.xs[slot] = x;
        last.zs[slot] = z;
        last.values[slot] = v;
        return v;
    }

    @Override
    public void fillArray(double[] array, ContextProvider provider) {
        provider.fillAllDirectly(array, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        // Keep the mapped child. Traversal still lets visitors inspect its subtree.
        f.mapAll(visitor);
        return visitor.apply(this);
    }

    @Override
    public double minValue() {
        return f.minValue();
    }

    @Override
    public double maxValue() {
        return f.maxValue();
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        throw new UnsupportedOperationException("Unium shared column cache");
    }
}
