package space.yuna.boost;

import it.unimi.dsi.fastutil.objects.ObjectSet;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import space.yuna.boost.mixin.DistanceManagerAccessor;

public final class PlayerFocus {

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.focusOrder"));
    static final double LEAD = Double.parseDouble(System.getProperty("unium.focusLead", "1.0"));
    static final int EVERY_TICKS = 5;
    /** Distance must fit below the ticket-level portion of the priority. */
    static final int MAX_DISTANCE = 1023;

    private static final class Track {
        final double[] x = new double[8], z = new double[8];
        final long[] t = new long[8];
        int n, head;
    }

    private static final Map<ServerLevel, Map<ServerPlayer, Track>> TRACKS = new IdentityHashMap<>();
    /** Worker snapshot of chunk x/z pairs per level, replaced rather than mutated. */
    private static volatile Map<ServerLevel, int[]> focus = Map.of();

    /** Current chunk x/z pairs per level. */
    private static volatile Map<ServerLevel, int[]> current = Map.of();

    /** Lead seconds for reordering existing tickets. */
    static final double TICKET_LEAD = Double.parseDouble(System.getProperty("unium.ticketLead", "1.5"));
    /** Horizontal blocks per second. */
    static final double TICKET_MIN_SPEED = 8;
    private static final boolean TICKET_LEAD_TIE_BREAK = Boolean.getBoolean("unium.ticketLeadTieBreak");
    private static final java.util.concurrent.atomic.LongAdder leadTieChanged = new java.util.concurrent.atomic.LongAdder();
    /** Chunk x/z pairs, or null if no sampled player is fast. */
    private static volatile int[] ticketPoints;
    private static final Map<ServerLevel, int[]> LEADS = new IdentityHashMap<>();
    private static final java.util.concurrent.atomic.LongAdder ticketPicks = new java.util.concurrent.atomic.LongAdder(),
            ticketMoved = new java.util.concurrent.atomic.LongAdder();

    private PlayerFocus() {
    }

    public static void clear() {
        TRACKS.clear();
        LEADS.clear();
        focus = Map.of();
        current = Map.of();
        views = Map.of();
        Preview.clear();
        FAST.clear();
        ticketPoints = null;
    }

    /** Sorter thread only. */
    public static <V> void ticketToFront(java.util.List<it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<java.util.List<V>>> queue, int first) {
        int[] points = ticketPoints;

        boolean byView = points == null && viewOrder && !views.isEmpty();
        if ((points == null && !byView) || first >= queue.size()) return;
        boolean breakTies = TICKET_LEAD_TIE_BREAK && points != null;
        long best = 0, firstClosest = 0;
        int bestDistance = Integer.MAX_VALUE, bestOtherAxis = Integer.MAX_VALUE, bestLevel = -1;
        for (int level = first; level < queue.size(); level++) {
            var map = queue.get(level);
            if (map.isEmpty()) continue;
            var keys = map.keySet().iterator();
            while (keys.hasNext()) {
                long key = keys.nextLong();
                int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
                int distance = Integer.MAX_VALUE, otherAxis = Integer.MAX_VALUE;
                if (byView) {
                    distance = viewDistanceAnyLevel(x, z);
                } else {
                    for (int i = 0; i + 1 < points.length; i += 2) {
                        int dx = Math.abs(x - points[i]), dz = Math.abs(z - points[i + 1]);
                        int candidate = Math.max(dx, dz);
                        if (candidate < distance) {
                            distance = candidate;
                            if (breakTies) otherAxis = Math.min(dx, dz);
                        } else if (breakTies && candidate == distance) {
                            otherAxis = Math.min(otherAxis, Math.min(dx, dz));
                        }
                    }
                }
                if (distance < bestDistance) {
                    bestDistance = distance;
                    firstClosest = best = key;
                    bestOtherAxis = otherAxis;
                    bestLevel = level;
                } else if (breakTies && distance == bestDistance && otherAxis < bestOtherAxis) {
                    bestOtherAxis = otherAxis;
                    best = key;
                    bestLevel = level;
                }
            }
        }
        if (bestLevel < 0 || (byView && bestDistance >= INF)) return;
        if (byView) viewPicks.increment();
        if (breakTies && best != firstClosest) leadTieChanged.increment();
        ticketPicks.increment();
        var head = queue.get(first);
        if (bestLevel == first) {
            if (head.firstLongKey() != best) {
                head.getAndMoveToFirst(best);
                ticketMoved.increment();
            }
            return;
        }
        // This pop consumes the promoted entry before resortChunkTasks can look for its old level.
        java.util.List<V> tasks = queue.get(bestLevel).remove(best);
        java.util.List<V> there = head.getAndMoveToFirst(best);
        if (there != null) there.addAll(tasks);
        else head.putAndMoveToFirst(best, tasks);
        ticketMoved.increment();
    }

    private static final java.util.concurrent.atomic.LongAdder viewPicks = new java.util.concurrent.atomic.LongAdder();

    public static String ticketSummary() {
        return (TICKET_LEAD <= 0 ? "ticket lead off" : "ticket lead " + TICKET_LEAD + " s: " + ticketMoved.sum() + " of " + ticketPicks.sum() + " picks moved")
                + (viewOrder ? ", view order (" + viewSamples.sum() + " samples, " + viewPicks.sum() + " ticket picks by view, " + pathViews.sum() + " with a fast player's path first)" : ", view order off")
                + ", players entering/leaving levels " + playerChanges.sum()
                + (TICKET_LEAD_TIE_BREAK ? ", ticket lead ties changed " + leadTieChanged.sum() : "");
    }

    /** Called at the end of a level tick on the server thread. */
    public static void tick(ServerLevel level) {
        if (!enabled || level.getServer().getTickCount() % EVERY_TICKS != 0) return;
        sample(level);
    }

    private static final java.util.concurrent.atomic.LongAdder playerChanges = new java.util.concurrent.atomic.LongAdder();

    /** A teleport can block before the next level tick refreshes focus. */
    public static void playersChanged(ServerLevel level) {
        if (!enabled) return;
        playerChanges.increment();
        sample(level);
    }

    /** Disabled sampling treats every level as occupied. */
    public static boolean occupied(ServerLevel level) {
        return !enabled || current.containsKey(level);
    }

    private static void sample(ServerLevel level) {
        Map<ServerPlayer, Track> tracks = TRACKS.computeIfAbsent(level, l -> new IdentityHashMap<>());
        IdentityHashMap<ServerPlayer, Boolean> present = new IdentityHashMap<>();
        for (ObjectSet<ServerPlayer> set : ((DistanceManagerAccessor) level.getChunkSource().chunkMap.getDistanceManager())
                .unium$playersPerChunk().values())
            for (ServerPlayer p : set) present.put(p, Boolean.TRUE);
        tracks.keySet().retainAll(present.keySet());
        long now = System.nanoTime();
        int[] points = new int[present.size() * 2];
        int[] now2 = new int[present.size() * 2];
        int[] leads = new int[present.size() * 2];
        boolean fast = false;
        int i = 0;
        IdentityHashMap<ServerPlayer, double[]> velocity = new IdentityHashMap<>();
        for (ServerPlayer p : present.keySet()) {
            Track tr = tracks.computeIfAbsent(p, k -> new Track());
            double x = p.getX(), z = p.getZ();
            int last = (tr.head + 7) & 7;
            if (tr.n > 0 && Math.hypot(x - tr.x[last], z - tr.z[last]) > 256) tr.n = 0; // Do not extrapolate teleport jumps.
            tr.x[tr.head] = x;
            tr.z[tr.head] = z;
            tr.t[tr.head] = now;
            tr.head = (tr.head + 1) & 7;
            tr.n = Math.min(8, tr.n + 1);
            now2[i] = ((int) Math.floor(x)) >> 4;
            now2[i + 1] = ((int) Math.floor(z)) >> 4;
            double fx = x, fz = z, lx = x, lz = z;
            if (tr.n >= 3) {
                int newest = (tr.head + 7) & 7, oldest = (tr.head - tr.n + 8) & 7;
                double dt = (tr.t[newest] - tr.t[oldest]) / 1e9;
                if (dt > 0.1) {
                    double vx = (tr.x[newest] - tr.x[oldest]) / dt, vz = (tr.z[newest] - tr.z[oldest]) / dt;
                    velocity.put(p, new double[] {vx, vz});
                    fx += vx * LEAD;
                    fz += vz * LEAD;
                    if (TICKET_LEAD > 0 && Math.hypot(vx, vz) >= TICKET_MIN_SPEED) {
                        lx += vx * TICKET_LEAD;
                        lz += vz * TICKET_LEAD;
                        fast = true;
                    }
                }
            }
            leads[i] = ((int) Math.floor(lx)) >> 4;
            leads[i + 1] = ((int) Math.floor(lz)) >> 4;
            points[i++] = ((int) Math.floor(fx)) >> 4;
            points[i++] = ((int) Math.floor(fz)) >> 4;
        }
        Map<ServerLevel, int[]> next = new IdentityHashMap<>(focus);
        if (points.length == 0) next.remove(level);
        else next.put(level, points);
        focus = next;
        Map<ServerLevel, int[]> cur = new IdentityHashMap<>(current);
        if (now2.length == 0) cur.remove(level);
        else cur.put(level, now2);
        current = cur;
        if (leads.length == 0) LEADS.remove(level);
        else LEADS.put(level, leads);
        if (TICKET_LEAD > 0) publishTicketPoints(fast, level);
        if (viewOrder) publishViews(level, present.keySet(), velocity);
        if (Preview.enabled && Preview.CORRIDOR) corridor(level, present.keySet(), velocity);
        PriorityPool.reprioritize();
    }

    public static volatile boolean viewOrder = "true".equals(System.getProperty("unium.viewOrder"));
    static final int VIEW_PENALTY = Integer.getInteger("unium.viewPenalty", 4);
    static final int VIEW_NEAR = 2;
    static final double VIEW_ANGLE = Math.toRadians(Double.parseDouble(System.getProperty("unium.viewAngle", "60")));
    static final int INF = 1 << 20;

    /** Each reach uses the minimum weighted distance among dependent chunks. */
    static final class View {
        final int px, pz, radius;
        final int[][] due;

        View(int px, int pz, int radius, int[][] due) {
            this.px = px;
            this.pz = pz;
            this.radius = radius;
            this.due = due;
        }

        /** INF means no chunk in the view depends on this task. */
        int due(int x, int z, int r) {
            if (r < 0) r = 0;
            if (r >= due.length) r = due.length - 1;
            int size = radius + r, dx = x - px, dz = z - pz;
            if (dx < -size || dx > size || dz < -size || dz > size) return INF;
            return due[r][(dx + size) * (2 * size + 1) + (dz + size)];
        }
    }

    /** Published view snapshots, read by workers and the ticket sorter. */
    private static volatile Map<ServerLevel, View[]> views = Map.of();
    public static final java.util.concurrent.atomic.LongAdder viewSamples = new java.util.concurrent.atomic.LongAdder();

    private static void publishViews(ServerLevel level, java.util.Set<ServerPlayer> players, Map<ServerPlayer, double[]> velocity) {
        int radius = Math.max(2, level.getServer().getPlayerList().getViewDistance());
        View[] vs = new View[players.size()];
        int i = 0;
        for (ServerPlayer p : players) vs[i++] = view(level, p, radius, velocity.get(p));
        Map<ServerLevel, View[]> next = new IdentityHashMap<>(views);
        if (vs.length == 0) next.remove(level);
        else next.put(level, vs);
        views = next;
        viewSamples.increment();
    }

    /** Velocity lead in seconds above VIEW_LEAD_SPEED. */
    static final double WORK_LEAD = Double.parseDouble(System.getProperty("unium.workLead", "0.6"));
    static final double VIEW_LEAD_SPEED = 20;
    /** Path seconds given distance zero, including dependencies. Zero disables it. */
    static final double PATH_SECONDS = Double.parseDouble(System.getProperty("unium.pathSeconds", "0"));
    static final int PATH_HALF = Integer.getInteger("unium.pathHalf", 1);
    public static final java.util.concurrent.atomic.LongAdder pathViews = new java.util.concurrent.atomic.LongAdder();

    private static View view(ServerLevel level, ServerPlayer p, int radius, double[] v) {
        double lead = v != null && Math.hypot(v[0], v[1]) >= VIEW_LEAD_SPEED ? WORK_LEAD : 0;
        double ex = p.getX() + (lead > 0 ? v[0] * lead : 0), ey = p.getEyeY(), ez = p.getZ() + (lead > 0 ? v[1] * lead : 0);
        int px = ((int) Math.floor(ex)) >> 4, pz = ((int) Math.floor(ez)) >> 4;
        net.minecraft.world.phys.Vec3 look = p.getViewVector(1.0F);
        double ground = ground(level, p);

        int side = 2 * radius + 1;
        int[] e = new int[side * side];
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int d = Math.max(Math.abs(dx), Math.abs(dz));
                e[(dx + radius) * side + (dz + radius)] = d <= VIEW_NEAR || visible(px + dx, pz + dz, ex, ey, ez, look, ground) ? d : d + VIEW_PENALTY;
            }
        }
        if (lead > 0 && PATH_SECONDS > 0) {

            double speed = Math.hypot(v[0], v[1]), ux = v[0] / speed, uz = v[1] / speed, length = speed * PATH_SECONDS;
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    double rx = ((px + dx) << 4) + 8 - p.getX(), rz = ((pz + dz) << 4) + 8 - p.getZ();
                    double along = rx * ux + rz * uz, across = Math.abs(rx * uz - rz * ux);
                    if (along >= -16 && along <= length && across <= PATH_HALF * 16 + 8) e[(dx + radius) * side + (dz + radius)] = 0;
                }
            }
            pathViews.increment();
        }
        int maxReach = net.minecraft.world.level.chunk.ChunkStatus.maxDistance() - 1;
        int[][] due = new int[maxReach + 1][];
        due[0] = e;
        for (int r = 1; r <= maxReach; r++) due[r] = grow(due[r - 1], radius + r - 1);
        return new View(px, pz, radius, due);
    }

    private static int[] grow(int[] t, int size) {
        int side = 2 * size + 1, nside = side + 2;
        int[] out = new int[nside * nside];
        for (int x = 0; x < nside; x++) {
            for (int z = 0; z < nside; z++) {
                int best = INF;
                for (int ux = -1; ux <= 1; ux++) {
                    int sx = x - 1 + ux;
                    if (sx < 0 || sx >= side) continue;
                    for (int uz = -1; uz <= 1; uz++) {
                        int sz = z - 1 + uz;
                        if (sz < 0 || sz >= side) continue;
                        best = Math.min(best, t[sx * side + sz]);
                    }
                }
                out[x * nside + z] = best;
            }
        }
        return out;
    }

    private static double ground(ServerLevel level, ServerPlayer p) {
        int bx = (int) Math.floor(p.getX()), bz = (int) Math.floor(p.getZ());
        double eye = p.getEyeY();
        net.minecraft.world.level.chunk.LevelChunk c = level.getChunkSource().getChunkNow(bx >> 4, bz >> 4);
        double g = c != null ? c.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, bx & 15, bz & 15) + 1 : level.getSeaLevel();
        return Math.min(eye - 1.62, g);
    }

    private static boolean visible(int x, int z, double ex, double ey, double ez, net.minecraft.world.phys.Vec3 look, double ground) {
        double vx = (x << 4) + 8 - ex, vy = ground - ey, vz = (z << 4) + 8 - ez;
        double len = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (len < 1e-6) return true;
        double cos = (vx * look.x + vy * look.y + vz * look.z) / len;
        double angle = Math.acos(Math.max(-1, Math.min(1, cos)));
        return angle <= VIEW_ANGLE + Math.atan(11.32 / len);
    }

    /** Temporary SURFACE tickets for the flight corridor. */
    public static final net.minecraft.server.level.TicketType<ChunkPos> PREVIEW_TICKET =
            net.minecraft.server.level.TicketType.create("unium_preview", java.util.Comparator.comparingLong(ChunkPos::toLong), 40);
    static final double CORRIDOR_MIN_SPEED = Double.parseDouble(System.getProperty("unium.corridorMinSpeed", "30"));
    static final double CORRIDOR_SECONDS = Double.parseDouble(System.getProperty("unium.corridorSeconds", "1.5"));
    static final int CORRIDOR_HALF = Integer.getInteger("unium.corridorHalf", 7);
    static final int CORRIDOR_MAX = Integer.getInteger("unium.corridorMax", 28);
    public static final java.util.concurrent.atomic.LongAdder corridorTickets = new java.util.concurrent.atomic.LongAdder();
    /** First corridor-ticket nanoTime per chunk. */
    public static final java.util.concurrent.ConcurrentHashMap<Long, Long> CORRIDOR_SINCE = new java.util.concurrent.ConcurrentHashMap<>();
    public static volatile double[] corridorHeading;

    private static void corridor(ServerLevel level, java.util.Set<ServerPlayer> players, Map<ServerPlayer, double[]> velocity) {
        var manager = level.getChunkSource().chunkMap.getDistanceManager();
        int ticketLevel = net.minecraft.server.level.ChunkLevel.byStatus(net.minecraft.world.level.chunk.ChunkStatus.SURFACE);
        for (ServerPlayer p : players) {
            double[] v = velocity.get(p);
            if (v == null) continue;
            double speed = Math.hypot(v[0], v[1]);
            if (speed < CORRIDOR_MIN_SPEED) continue;
            double dx = v[0] / speed, dz = v[1] / speed;
            corridorHeading = new double[] {p.getX() / 16.0, p.getZ() / 16.0, dx, dz, speed / 16.0};
            long nowNanos = System.nanoTime();
            if (CORRIDOR_SINCE.size() > 20000) CORRIDOR_SINCE.values().removeIf(t -> nowNanos - t > 10_000_000_000L);
            double length = Math.min(speed * CORRIDOR_SECONDS, CORRIDOR_MAX * 16.0);
            it.unimi.dsi.fastutil.longs.LongOpenHashSet seen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
            for (double s = 0; s <= length; s += 8) {
                double cx = p.getX() + dx * s, cz = p.getZ() + dz * s;
                for (int o = -CORRIDOR_HALF; o <= CORRIDOR_HALF; o++) {

                    int x = ((int) Math.floor(cx - dz * o * 16)) >> 4, z = ((int) Math.floor(cz + dx * o * 16)) >> 4;
                    long key = ChunkPos.asLong(x, z);
                    if (!seen.add(key)) continue;
                    ChunkPos pos = new ChunkPos(x, z);
                    CORRIDOR_SINCE.putIfAbsent(key, nowNanos);
                    manager.addTicket(PREVIEW_TICKET, pos, ticketLevel, pos);
                    corridorTickets.increment();
                }
            }
        }
    }

    static int viewDue(ServerLevel level, int x, int z, int r) {
        View[] vs = views.get(level);
        if (vs == null) return INF;
        int best = INF;
        for (View v : vs) best = Math.min(best, v.due(x, z, r));
        return best;
    }

    static int viewDistanceAnyLevel(int x, int z) {
        int best = INF;
        for (View[] vs : views.values())
            for (View v : vs) best = Math.min(best, v.due(x, z, 0));
        return best;
    }

    /** An idle level must not clear another level's fast-player state. */
    private static final Map<ServerLevel, Boolean> FAST = new IdentityHashMap<>();

    private static void publishTicketPoints(boolean fast, ServerLevel level) {
        if (fast) FAST.put(level, Boolean.TRUE);
        else FAST.remove(level);
        if (FAST.isEmpty()) {
            ticketPoints = null;
            return;
        }
        int n = 0;
        for (int[] p : LEADS.values()) n += p.length;
        int[] all = new int[n];
        n = 0;
        for (int[] p : LEADS.values()) {
            System.arraycopy(p, 0, all, n, p.length);
            n += p.length;
        }
        ticketPoints = all;
    }

    /** Chebyshev distance in chunks, capped at MAX_DISTANCE. */
    public static int distanceToPlayer(int x, int z) {
        int best = MAX_DISTANCE;
        for (int[] c : current.values())
            for (int i = 0; i + 1 < c.length; i += 2) best = Math.min(best, Math.max(Math.abs(x - c[i]), Math.abs(z - c[i + 1])));
        return best;
    }

    public static volatile boolean reachOrder = !"false".equals(System.getProperty("unium.reachOrder"));
    static final int NEAR = 64;

    /** Lower values run first. Reach is the dependency distance from FULL. */
    public static int priority(ServerLevel level, net.minecraft.server.level.ChunkHolder holder, int x, int z, int reach) {
        int queueLevel = holder != null ? holder.getQueueLevel() : Integer.MAX_VALUE;
        if (queueLevel == Integer.MAX_VALUE) return Integer.MAX_VALUE;
        if (!enabled) return queueLevel;
        if (reachOrder) {
            int[] cur = current.get(level);
            if (cur != null) {
                int d = MAX_DISTANCE;
                for (int i = 0; i + 1 < cur.length; i += 2) d = Math.min(d, Math.max(Math.abs(x - cur[i]), Math.abs(z - cur[i + 1])));
                if (d <= NEAR) {

                    int due = viewOrder ? viewDue(level, x, z, reach) : INF;
                    if (due < INF) return Math.min(due, NEAR) * (NEAR + 1) + d;
                    return Math.max(0, d - reach) * (NEAR + 1) + d;
                }
            }
            return (NEAR + 1) * (NEAR + 1) + queueLevel * (MAX_DISTANCE + 1) + focusDistance(level, x, z);
        }
        return queueLevel * (MAX_DISTANCE + 1) + focusDistance(level, x, z);
    }

    private static int focusDistance(ServerLevel level, int x, int z) {
        int[] points = focus.get(level);
        int best = MAX_DISTANCE;
        if (points != null) {
            for (int i = 0; i < points.length; i += 2) {
                best = Math.min(best, Math.max(Math.abs(x - points[i]), Math.abs(z - points[i + 1])));
            }
        }
        return best;
    }
}
