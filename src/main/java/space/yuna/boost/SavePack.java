package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;

public final class SavePack {

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.savePack"));

    public static volatile boolean fluidCache = !"false".equals(System.getProperty("unium.fluidCache"));
    public static final LongAdder single = new LongAdder();

    private record Owner(Thread thread, ThreadLocal<?> local, Object value) {}

    private static volatile Owner owner;

    private SavePack() {
    }

    public static Object occlusionCache(ThreadLocal<?> local) {
        if (!fluidCache) return local.get();
        Thread t = Thread.currentThread();
        Owner o = owner;
        if (o != null && o.thread == t && o.local == local) return o.value;
        Object v = local.get();
        owner = new Owner(t, local, v);
        return v;
    }

    public static final LongAdder verifyEqual = new LongAdder();
    public static final LongAdder verifyDifferent = new LongAdder();

    public static void verified(boolean same) {
        (same ? verifyEqual : verifyDifferent).increment();
        if (same) BoostStats.verifyEqual.incrementAndGet();
        else BoostStats.verifyDifferent.incrementAndGet();
    }

    public static String summary() {
        return "single-value sections saved without repacking " + single.sum()
                + (verifyEqual.sum() + verifyDifferent.sum() > 0 ? " (verify " + verifyEqual.sum() + " equal / " + verifyDifferent.sum() + " different)" : "");
    }
}
