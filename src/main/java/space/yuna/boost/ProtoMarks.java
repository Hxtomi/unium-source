package space.yuna.boost;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;

/** Coalesced marks still let ModernFix decide whether the holder needs a release check. */
public final class ProtoMarks {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.protoMarks"));
    private static final ConcurrentHashMap<Object, Runnable> PENDING = new ConcurrentHashMap<>();
    public static final LongAdder offered = new LongAdder(), made = new LongAdder();

    private ProtoMarks() {
    }

    /** Completed-future callback on any thread. */
    public static void offer(Object holder, BiConsumer<Object, Throwable> mark, Object value, Throwable error) {
        offered.increment();
        PENDING.put(holder, () -> mark.accept(value, error));
    }

    /** Server thread only, at tick end. */
    public static void run() {
        if (PENDING.isEmpty()) return;
        Iterator<Map.Entry<Object, Runnable>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            Runnable mark = it.next().getValue();
            it.remove();
            mark.run();
            made.increment();
        }
    }

    static void clear() {
        PENDING.clear();
    }

    public static String summary() {
        return ENABLED ? "ModernFix proto chunk marks " + offered.sum() + " made as " + made.sum() : "proto chunk marks as ModernFix makes them";
    }
}
