package space.yuna.boost;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import space.yuna.boost.mixin.ChunkMapAccessor;

public final class StallWatch {
    static final long STALL_NANOS = Long.getLong("unium.stallSeconds", 8L) * 1_000_000_000L;
    private static volatile ServerLevel level;
    private static volatile long pos, since;
    private static volatile ChunkStatus status;
    private static volatile Thread server, watcher;
    private static long reported;

    private StallWatch() {
    }

    /** Server thread only. Records the outermost wait. */
    public static void begins(ServerLevel l, int x, int z, ChunkStatus s) {
        if (STALL_NANOS <= 0 || since != 0) return;
        level = l;
        pos = ChunkPos.asLong(x, z);
        status = s;
        server = Thread.currentThread();
        since = System.nanoTime();
        if (watcher == null) start();
    }

    /** Server thread only. */
    public static void ends(long p) {
        if (since != 0 && p == pos) since = 0;
    }

    private static synchronized void start() {
        if (watcher != null) return;
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
                long s = since;
                if (s == 0 || s == reported || System.nanoTime() - s < STALL_NANOS) continue;
                reported = s;
                try {
                    report(s);
                } catch (Throwable e) {
                    org.slf4j.LoggerFactory.getLogger("Unium").warn("Unium: the stall report failed", e);
                }
            }
        }, "Unium-StallWatch");
        t.setDaemon(true);
        t.start();
        watcher = t;
    }

    private static String holder(ServerLevel l, int x, int z) {
        ChunkHolder h = ((ChunkMapAccessor) l.getChunkSource().chunkMap).unium$visibleHolder(ChunkPos.asLong(x, z));
        if (h == null) return "no holder";
        StringBuilder b = new StringBuilder("level ").append(h.getTicketLevel()).append(", pending:");
        boolean any = false;
        for (ChunkStatus st : ChunkStatus.getStatusList()) {
            var f = h.getFutureIfPresentUnchecked(st);
            if (!f.isDone()) {
                b.append(' ').append(st);
                any = true;
            }
        }
        if (!any) b.append(" none");
        return b.append(", has ").append(h.getLastAvailableStatus()).toString();
    }

    private static void report(long s) {
        ServerLevel l = level;
        long p = pos;
        Thread t = server;
        if (l == null || t == null) return;
        int x = ChunkPos.getX(p), z = ChunkPos.getZ(p);
        StringBuilder b = new StringBuilder();
        b.append("Unium: the server thread has waited ").append((System.nanoTime() - s) / 1_000_000_000L).append(" s for chunk ").append(x).append(',').append(z)
                .append(" at ").append(status).append(" in ").append(l.dimension().location()).append(". The chunk: ").append(holder(l, x, z));
        for (int dx = -2; dx <= 2; dx++)
            for (int dz = -2; dz <= 2; dz++)
                if (dx != 0 || dz != 0) b.append("\n  ").append(x + dx).append(',').append(z + dz).append(": ").append(holder(l, x + dx, z + dz));
        b.append("\n  generation pool (queued/waiting for a release): ").append(PriorityPool.depth()).append(", running ").append(PriorityPool.running())
                .append("; waiting jobs: ").append(PriorityPool.waitingJobs()).append("\n  ").append(DirectMain.state())
                .append("\n  light work ").append(l.getChunkSource().getLightEngine().hasLightWork()).append(", chunk tasks waiting ").append(l.getChunkSource().getPendingTasksCount())
                .append("\n  server thread:");
        StackTraceElement[] st = t.getStackTrace();
        for (int i = 0; i < Math.min(st.length, 70); i++) b.append("\n    at ").append(st[i]);
        org.slf4j.LoggerFactory.getLogger("Unium").warn(b.toString());
    }
}
