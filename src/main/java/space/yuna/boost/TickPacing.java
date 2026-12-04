package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;

public final class TickPacing {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.tickPacing"));
    public static final long CAP_MS = Long.getLong("unium.tickPacingCap", 70L);
    public static final long MIN_MS = Long.getLong("unium.tickPacingMin", 15L);
    public static final LongAdder paced = new LongAdder();

    private TickPacing() {
    }

    public static String summary() {
        return ENABLED ? "chunk tasks after a tick capped " + paced.sum() + "x (tick + tasks <= " + CAP_MS + " ms, tasks >= " + MIN_MS + " ms)" : "tick pacing off";
    }
}
