package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;

/** Time checks occur between tasks and cannot bound an individual task's duration. */
public final class TickPump {
    public static final boolean ENABLED = Boolean.getBoolean("unium.tickPump");
    static final long BUDGET_NANOS = (long) (TicketGovernor.number("unium.tickPumpMs", 3) * 1_000_000);
    public static final LongAdder pumps = new LongAdder(), tasks = new LongAdder(), nanos = new LongAdder();
    private static boolean pumping;

    private TickPump() {
    }

    /** Server thread only, inside a level tick. */
    public static void pump(ServerLevel level) {
        if (!ENABLED || pumping || !level.getServer().isSameThread()) return;
        ServerChunkCache cache = level.getChunkSource();
        if (cache.getPendingTasksCount() == 0) return;
        pumping = true;
        long t0 = System.nanoTime(), end = t0 + BUDGET_NANOS;
        int n = 0;
        try {
            while (cache.pollTask()) {
                if ((++n & 3) == 0 && System.nanoTime() >= end) break;
            }
        } finally {
            pumping = false;
        }
        pumps.increment();
        tasks.add(n);
        nanos.add(System.nanoTime() - t0);
    }

    public static String summary() {
        return ENABLED ? "chunk tasks inside ticks " + tasks.sum() + " (" + pumps.sum() + " times, " + nanos.sum() / 1_000_000 + " ms)" : "chunk tasks only between ticks";
    }
}
