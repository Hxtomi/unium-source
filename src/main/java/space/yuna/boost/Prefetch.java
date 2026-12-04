package space.yuna.boost;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import space.yuna.boost.mixin.DistanceManagerAccessor;

/** Extra generation competes with foreground work, so prefetching is opt-in. */
public final class Prefetch {

    public static volatile boolean enabled = "true".equals(System.getProperty("unium.prefetch"));

    public static volatile int seconds = Integer.getInteger("unium.prefetchSeconds", 4);
    /** Horizontal blocks per second. */
    public static volatile int minSpeed = Integer.getInteger("unium.prefetchMinSpeed", 10);
    /** Tickets per player per sampling round, including refreshes. */
    static final int BUDGET = Integer.getInteger("unium.prefetchBudget", 160);
    static final int EVERY_TICKS = 5;
    static final int LEVEL = 33;
    static final int QUEUE_LIMIT = Integer.getInteger("unium.prefetchQueueLimit", 64);
    static final int LIFESPAN_TICKS = 20 * 12;
    public static final TicketType<ChunkPos> TICKET = TicketType.create("unium_prefetch",
            Comparator.comparingLong(ChunkPos::toLong), LIFESPAN_TICKS);
    public static final LongAdder issued = new LongAdder();
    public static final LongAdder refreshed = new LongAdder();
    public static final LongAdder skippedBusy = new LongAdder();

    private static final class Track {
        final double[] x = new double[8], z = new double[8];
        final long[] t = new long[8];
        int n, head;
        final Long2LongOpenHashMap expiry = new Long2LongOpenHashMap();
    }

    private static final Map<ServerLevel, Map<ServerPlayer, Track>> TRACKS = new IdentityHashMap<>();

    private Prefetch() {
    }

    /** Called at the end of a level tick on the server thread. */
    public static void tick(ServerLevel level) {
        if (!enabled || level.getServer().getTickCount() % EVERY_TICKS != 0) return;
        DistanceManager dm = level.getChunkSource().chunkMap.getDistanceManager();
        Map<ServerPlayer, Track> tracks = TRACKS.computeIfAbsent(level, l -> new IdentityHashMap<>());
        IdentityHashMap<ServerPlayer, Boolean> present = new IdentityHashMap<>();
        for (ObjectSet<ServerPlayer> set : ((DistanceManagerAccessor) dm).unium$playersPerChunk().values())
            for (ServerPlayer p : set) present.put(p, Boolean.TRUE);
        tracks.keySet().retainAll(present.keySet());
        if (present.isEmpty()) return;
        long tick = level.getServer().getTickCount();
        long now = System.nanoTime();
        int view = level.getServer().getPlayerList().getViewDistance();
        for (ServerPlayer p : present.keySet()) {
            Track tr = tracks.computeIfAbsent(p, k -> new Track());
            tr.expiry.long2LongEntrySet().removeIf(e -> e.getLongValue() <= tick);
            observe(tr, p.getX(), p.getZ(), now);
            double[] v = velocity(tr);
            if (v == null) continue;
            double speed = Math.hypot(v[0], v[1]);
            if (speed < minSpeed) continue;
            plan(dm, tr, p.getX(), p.getZ(), v[0] / speed, v[1] / speed, speed, view, tick);
        }
    }

    private static void observe(Track tr, double x, double z, long now) {
        int last = (tr.head + 7) & 7;
        if (tr.n > 0 && Math.hypot(x - tr.x[last], z - tr.z[last]) > 256) tr.n = 0; // Do not extrapolate teleport jumps.
        tr.x[tr.head] = x;
        tr.z[tr.head] = z;
        tr.t[tr.head] = now;
        tr.head = (tr.head + 1) & 7;
        tr.n = Math.min(8, tr.n + 1);
    }

    /** Blocks per second, or null without enough history. */
    private static double[] velocity(Track tr) {
        if (tr.n < 4) return null;
        int newest = (tr.head + 7) & 7, oldest = (tr.head - tr.n + 8) & 7;
        double dt = (tr.t[newest] - tr.t[oldest]) / 1e9;
        if (dt <= 0.1) return null;
        return new double[] {(tr.x[newest] - tr.x[oldest]) / dt, (tr.z[newest] - tr.z[oldest]) / dt};
    }

    private static void plan(DistanceManager dm, Track tr, double x, double z, double ux, double uz, double speed, int view,
                             long tick) {
        int outer = view + 2; // FULL extends two chunks beyond the player view.
        int pcx = ((int) Math.floor(x)) >> 4, pcz = ((int) Math.floor(z)) >> 4;
        double ahead = Math.min(speed * seconds, 16.0 * 48);
        LongOpenHashSet seen = new LongOpenHashSet();
        LongArrayList order = new LongArrayList();
        for (double s = 16; s <= ahead + 1e-6; s += 16) {
            int cx = ((int) Math.floor(x + ux * s)) >> 4, cz = ((int) Math.floor(z + uz * s)) >> 4;
            for (int dx = -outer; dx <= outer; dx++)
                for (int dz = -outer; dz <= outer; dz++) {
                    int qx = cx + dx, qz = cz + dz;
                    if (Math.abs(qx - pcx) <= outer && Math.abs(qz - pcz) <= outer) continue; // Already covered by the player's own tickets.
                    long pos = ChunkPos.asLong(qx, qz);
                    if (seen.add(pos)) order.add(pos);
                }
        }
        boolean busy = PriorityPool.queued() > QUEUE_LIMIT;
        int budget = BUDGET;
        long refreshBefore = tick + LIFESPAN_TICKS / 2;
        for (int i = 0; i < order.size() && budget > 0; i++) {
            long pos = order.getLong(i);
            long exp = tr.expiry.get(pos);
            boolean known = exp > tick;
            if (known && exp > refreshBefore) continue;
            if (!known && busy) {
                skippedBusy.increment();
                break;  
            }
            ChunkPos cp = new ChunkPos(pos);
            dm.addTicket(TICKET, cp, LEVEL, cp);
            tr.expiry.put(pos, tick + LIFESPAN_TICKS);
            (known ? refreshed : issued).increment();
            budget--;
        }
    }

    public static String summary() {
        return "prefetch " + (enabled ? "on (" + seconds + " s ahead)" : "off") + ", tickets " + issued.sum() + " new / "
                + refreshed.sum() + " refreshed, paused for busy pool " + skippedBusy.sum();
    }
}
