package space.yuna.boost;

import java.util.Queue;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

public final class UnloadPacing {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.unloadPacing"));
    public static final int SOFT = Integer.getInteger("unium.unloadPacingSoft", 256);
    public static final long MARGIN_MS = Long.getLong("unium.unloadPacingMargin", 3L);
    /** Age that starts batch-limited draining, not a deadline for each unload. */
    public static final long MAX_WAIT_MS = Long.getLong("unium.unloadPacingMaxWait", 2000L);
    /** Last observed empty time in ms per queue. Server thread only. */
    private static final java.util.Map<Queue<Runnable>, long[]> EMPTY_SINCE = new java.util.WeakHashMap<>();
    public static final LongAdder agedRuns = new LongAdder();
    /** Extra aged unloads per tick when no spare time remains. */
    static final int AGED_BATCH = Math.max(1, Integer.getInteger("unium.unloadPacingAgedBatch", 16));
    public static final LongAdder noSaveSkips = new LongAdder();

    /** Set during ChunkMap.tick for a running server. Server thread only. */
    public static boolean inTick;
    /** Set inside waitUntilNextTick. Server thread only. */
    public static boolean betweenTicks;
    private static boolean draining;

    public static final LongAdder deferredTicks = new LongAdder();
    public static final LongAdder idleRuns = new LongAdder();
    public static final LongAdder tickRuns = new LongAdder();
    public static volatile int maxQueued;
    public static final LongAdder idleMicros = new LongAdder();
    public static final LongAdder idleOverMargin = new LongAdder();
    public static volatile long maxIdleMicros;

    public interface Holder {
        Queue<Runnable> unium$unloadQueue();

        String unium$workState();
    }

    public static final boolean STOP_DIAG = Boolean.getBoolean("unium.stopDiag");
    private static long lastDiag;

    public static void stopDiag(MinecraftServer server) {
        if (!STOP_DIAG || server.isRunning()) return;
        long now = net.minecraft.Util.getMillis();
        if (now - lastDiag < 500) return;
        lastDiag = now;
        ServerLevel level = server.overworld();
        org.slf4j.LoggerFactory.getLogger("Unium").info("Unium stop: {}, pool queued {} running {}, ModernFix drop loop idled {}x",
                ((Holder) level.getChunkSource().chunkMap).unium$workState(), PriorityPool.queued(), PriorityPool.running(), ProtoDropMap.stopSkips);
    }

    private UnloadPacing() {
    }

    public static Runnable pollInTick(Queue<Runnable> queue) {
        if (ENABLED && inTick) {
            int size = queue.size();
            if (size > maxQueued) maxQueued = size;
            long now = net.minecraft.Util.getMillis();
            long[] since = EMPTY_SINCE.computeIfAbsent(queue, q -> new long[] {now});
            if (size == 0) {
                since[0] = now;
                return null;
            }
            boolean aged = now - since[0] >= MAX_WAIT_MS;
            if (size <= SOFT && !aged) {
                deferredTicks.increment();
                return null;
            }
            Runnable r = queue.poll();
            if (r != null) {
                tickRuns.increment();
                if (aged) agedRuns.increment();
            }
            if (queue.isEmpty()) since[0] = now;
            return r;
        }
        return queue.poll();
    }

    /** Called after processUnloads, only when saving is enabled during ticks. */
    public static void drainAged(Queue<Runnable> queue) {
        if (!ENABLED || !inTick || queue.isEmpty()) return;
        long[] since = EMPTY_SINCE.get(queue);
        long now = net.minecraft.Util.getMillis();
        if (since == null || now - since[0] < MAX_WAIT_MS) return;
        for (int i = 0; i < AGED_BATCH; i++) {
            Runnable r = queue.poll();
            if (r == null) break;
            tickRuns.increment();
            agedRuns.increment();
            r.run();
        }
        if (queue.isEmpty()) since[0] = now;
    }

    /** Only the outer managedBlock wait may drain, to avoid reentrant unload work. */
    public static boolean runIdle(MinecraftServer server, long nextTickTime, int nestingDepth) {
        if (!ENABLED || !betweenTicks || draining || nestingDepth != 1 || !server.isRunning()) return false;
        if (net.minecraft.Util.getMillis() >= nextTickTime - MARGIN_MS) return false;
        for (ServerLevel level : server.getAllLevels()) {
            Queue<Runnable> q = ((Holder) level.getChunkSource().chunkMap).unium$unloadQueue();
            if (level.noSave()) { // Match the tick's save-off behavior.
                if (!q.isEmpty()) noSaveSkips.increment();
                continue;
            }
            Runnable r = q.poll();
            if (r != null) {
                draining = true;
                long t0 = System.nanoTime();
                try {
                    r.run();
                } finally {
                    draining = false;
                }
                long us = (System.nanoTime() - t0) / 1000L;
                idleMicros.add(us);
                if (us > maxIdleMicros) maxIdleMicros = us;
                if (us > MARGIN_MS * 1000L) idleOverMargin.increment();
                idleRuns.increment();
                if (q.isEmpty()) {
                    long[] since = EMPTY_SINCE.get(q);
                    if (since != null) since[0] = net.minecraft.Util.getMillis();
                }
                return true;
            }
        }
        return false;
    }

    public static String summary() {
        return ENABLED ? "unloads between ticks " + idleRuns.sum() + " (" + idleMicros.sum() / 1000L + " ms, max " + maxIdleMicros / 1000L
                + " ms, over margin " + idleOverMargin.sum() + "x), in tick " + tickRuns.sum() + " (ticks that left " + deferredTicks.sum()
                + "x, queue max " + maxQueued + ", soft " + SOFT + ", drained after " + MAX_WAIT_MS + " ms waiting " + agedRuns.sum()
                + ", left alone while saving is off " + noSaveSkips.sum() + "x)" : "unload pacing off";
    }
}
