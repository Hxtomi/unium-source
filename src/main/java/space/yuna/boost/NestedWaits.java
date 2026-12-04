package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;

/** Waiting inside runAllUpdates can re-enter it and mutate the holder set during iteration. */
public final class NestedWaits {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.nestedWaits"));
    public static final LongAdder answered = new LongAdder(), addedDuringWalk = new LongAdder();
    /** Nesting depth of runAllUpdates on the server thread. */
    private static int updates;

    private NestedWaits() {
    }

    public static void updatesBegin() {
        updates++;
    }

    public static void updatesEnd() {
        if (updates > 0) updates--;
    }

    /** Server thread only. A non-loading lookup may return absent instead of waiting. */
    public static boolean notThere() {
        if (!ENABLED || updates == 0) return false;
        answered.increment();
        return true;
    }

    static void clear() {
        updates = 0;
    }

    public static String summary() {
        return ENABLED ? "waits inside distance updates answered 'not there' " + answered.sum() + ", holders added during the walk left for the next update " + addedDuringWalk.sum() + "x" : "nested waits as vanilla";
    }
}
