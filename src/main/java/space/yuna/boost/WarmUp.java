package space.yuna.boost;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

/** Warm-up generates ordinary world chunks with expiring FULL tickets. */
public final class WarmUp {
    public static final boolean ENABLED = Boolean.getBoolean("unium.warmUp");
    static final int RING = Math.max(1, Integer.getInteger("unium.warmUpRing", 2));
    static final int PER_ROUND = Math.max(1, Integer.getInteger("unium.warmUpPerRound", 4));
    static final int EVERY_TICKS = 5, IDLE_TICKS = 60, QUEUE_LIMIT = 24;
    static final double EASY_TICK_MS = 40;
    public static final LongAdder issued = new LongAdder();
    private static ServerLevel level;
    private static LongArrayList todo;
    private static int next, idle, cx, cz;
    private static boolean done;
    private static String ended = "not begun";

    private WarmUp() {
    }

    static void reset() {
        level = null;
        todo = null;
        next = idle = 0;
        done = false;
        ended = "not begun";
    }

    /** Server thread only. */
    public static void tick(ServerLevel l) {
        if (!ENABLED || done || !BoostStats.priorityPool || l.getServer().getTickCount() % EVERY_TICKS != 0) return;
        if (level != null && l != level) return;
        List<ServerPlayer> players = l.players();
        // Empty levels must not reset the active level's idle counter.
        if (level == null && players.isEmpty()) return;
        boolean easy = l.getServer().getAverageTickTime() < EASY_TICK_MS;
        if (todo == null) {
            if (!easy || !PriorityPool.idle()) {
                idle = 0;
                return;
            }
            if ((idle += EVERY_TICKS) < IDLE_TICKS) return;
            ServerPlayer p = players.get(0);
            cx = p.chunkPosition().x;
            cz = p.chunkPosition().z;
            int full = l.getServer().getPlayerList().getViewDistance() + 2; // FULL extends two chunks beyond the player view.
            todo = new LongArrayList();
            for (int r = full + 1; r <= full + RING; r++)
                for (int dx = -r; dx <= r; dx++)
                    for (int dz = -r; dz <= r; dz++)
                        if (Math.max(Math.abs(dx), Math.abs(dz)) == r) todo.add(ChunkPos.asLong(cx + dx, cz + dz));
            level = l;
            ended = "begun";
            return;
        }
        boolean near = false;
        for (ServerPlayer p : players)
            if (Math.max(Math.abs(p.chunkPosition().x - cx), Math.abs(p.chunkPosition().z - cz)) <= 4) near = true;
        if (!near) {
            done = true;
            ended = "stopped, the player moved away";
            return;
        }
        if (!easy || PriorityPool.queued() > QUEUE_LIMIT) return;
        DistanceManager dm = l.getChunkSource().chunkMap.getDistanceManager();
        for (int i = 0; i < PER_ROUND && next < todo.size(); i++) {
            ChunkPos cp = new ChunkPos(todo.getLong(next++));
            dm.addTicket(Prefetch.TICKET, cp, Prefetch.LEVEL, cp);
            issued.increment();
        }
        if (next >= todo.size()) {
            done = true;
            ended = "done";
        }
    }

    public static String summary() {
        return ENABLED ? "warm-up ring " + issued.sum() + (todo == null ? "" : " of " + todo.size()) + " chunks (" + ended + ")" : "warm-up off";
    }
}
