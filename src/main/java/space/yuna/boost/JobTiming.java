package space.yuna.boost;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;

public final class JobTiming {
    public static final boolean ENABLED = "true".equals(System.getProperty("unium.jobTiming"));

    static final String[] KINDS = {"structure_starts", "surface", "carvers", "features", "noise_step", "other"};
    static final int[] BUCKET_MAX = {1, 3, 7, 12, Integer.MAX_VALUE};
    /**
     * Per kind/bucket, count, queue/wait/run/lock ns, declines and submit-distance sum.
     * Queue ends at the first attempt; wait ends at the successful attempt.
     */
    private static final int FIELDS = 7;
    private static volatile AtomicLongArray data = new AtomicLongArray(KINDS.length * BUCKET_MAX.length * FIELDS);
    /** Same fields grouped by kind for urgent jobs. */
    private static volatile AtomicLongArray urgent = new AtomicLongArray(KINDS.length * FIELDS);
    /** Mod-lock wait nanoseconds for the current job. */
    static final ThreadLocal<long[]> LOCK_WAIT = ThreadLocal.withInitial(() -> new long[1]);

    public static final boolean TRACE = ENABLED && Boolean.getBoolean("unium.stageTrace");
    static final java.util.concurrent.atomic.LongAdder[] DONE = new java.util.concurrent.atomic.LongAdder[KINDS.length];

    static {
        for (int i = 0; i < DONE.length; i++) DONE[i] = new java.util.concurrent.atomic.LongAdder();
    }

    public static void trace(net.minecraft.server.MinecraftServer server) {
        var level = server.overworld();
        var map = level.getChunkSource().chunkMap;
        taskKinds(((space.yuna.boost.mixin.ChunkMapAccessor) map).unium$mainThreadExecutor(), "chunks");
        taskKinds(server, "server");
        org.slf4j.LoggerFactory.getLogger("Unium").info("stages: starts {} noise {} surface {} carvers {} features {} ticking {} holders {} light {} pool {} slots {} inflight {} waiting {} pops {} tick {} maintasks {} servertasks {} full {} ticks {} ms {} wall/cpu{}",
                DONE[0].sum(), DONE[4].sum(), DONE[1].sum(), DONE[2].sum(), DONE[3].sum(), map.getTickingGenerated(), level.getChunkSource().getLoadedChunksCount(),
                level.getChunkSource().getLightEngine().hasLightWork(), PriorityPool.depth() + "/" + PriorityPool.running(), TicketGovernor.slots,
                TicketGovernor.traceInFlight, TicketGovernor.traceWaiting, TicketGovernor.tracePops, TicketGovernor.lastTickMs(),
                ((space.yuna.boost.mixin.ChunkMapAccessor) map).unium$mainThreadExecutor().getPendingTasksCount(), server.getPendingTasksCount(), fullChunks, traceTicks, clock(), cpuLine());
    }

    /** Server-thread nanoseconds since the last trace. Nested waits are counted once. */
    private static long tTick, tBlock, tParkTick, tBetween, tParkBetween, tickAt, blockAt, parkAt, betweenAt, lastTrace, lastPump, lastDirect;
    private static boolean inTick;
    private static int blockDepth;
    private static Thread serverThread;

    public static void tickBegins() {
        serverThread = Thread.currentThread();
        inTick = true;
        tickAt = System.nanoTime();
    }

    public static void tickEnds() {
        if (inTick) tTick += System.nanoTime() - tickAt;
        inTick = false;
    }

    public static void betweenBegins() {
        betweenAt = System.nanoTime();
    }

    public static void betweenEnds() {
        if (betweenAt != 0) tBetween += System.nanoTime() - betweenAt;
        betweenAt = 0;
    }

    public static void blockBegins() {
        if (Thread.currentThread() == serverThread && inTick && blockDepth++ == 0) blockAt = System.nanoTime();
    }

    public static void blockEnds() {
        if (Thread.currentThread() == serverThread && inTick && blockDepth > 0 && --blockDepth == 0) tBlock += System.nanoTime() - blockAt;
    }

    public static void parkBegins() {
        if (Thread.currentThread() == serverThread) parkAt = System.nanoTime();
    }

    public static void parkEnds() {
        if (Thread.currentThread() != serverThread || parkAt == 0) return;
        long d = System.nanoTime() - parkAt;
        parkAt = 0;
        if (inTick) tParkTick += d;
        else tParkBetween += d;
    }

    private static String clock() {
        long now = System.nanoTime(), pump = TickPump.nanos.sum(), direct = DirectMain.nanos.sum();
        String s = String.format(java.util.Locale.ROOT, "wall %d: ticks %d (waits for chunks %d, parked %d, pump %d) between %d (parked %d) direct %d",
                (now - lastTrace) / 1_000_000, tTick / 1_000_000, tBlock / 1_000_000, tParkTick / 1_000_000, (pump - lastPump) / 1_000_000,
                tBetween / 1_000_000, tParkBetween / 1_000_000, (direct - lastDirect) / 1_000_000);
        lastTrace = now;
        lastPump = pump;
        lastDirect = direct;
        tTick = tBlock = tParkTick = tBetween = tParkBetween = 0;
        return s;
    }

    private static final java.lang.management.ThreadMXBean THREAD_BEAN = java.lang.management.ManagementFactory.getThreadMXBean();
    /** Wall and CPU nanoseconds of completed jobs, grouped by kind. */
    private static final java.util.concurrent.atomic.LongAdder[] WALL = new java.util.concurrent.atomic.LongAdder[KINDS.length], CPU = new java.util.concurrent.atomic.LongAdder[KINDS.length];

    static {
        for (int i = 0; i < KINDS.length; i++) {
            WALL[i] = new java.util.concurrent.atomic.LongAdder();
            CPU[i] = new java.util.concurrent.atomic.LongAdder();
        }
    }

    public static long cpuNow() {
        return THREAD_BEAN.getCurrentThreadCpuTime();
    }

    /** Opt-in structure-start timing, excluding namespace lock acquisition. */
    public static final long SLOW_STRUCTURE_NS = Math.max(0, Integer.getInteger("unium.slowStructureMs", 0)) * 1_000_000L;
    private static final AtomicInteger slowStructures = new AtomicInteger();

    public static void slowStructure(Structure structure, RegistryAccess access, ChunkPos pos,
                                     ResourceLocation key, long began, long cpu) {
        long wall = System.nanoTime() - began;
        if (wall < SLOW_STRUCTURE_NS || slowStructures.incrementAndGet() > 96) return;
        long cpuEnd = cpuNow();
        long cpuMs = cpu < 0 || cpuEnd < 0 ? -1 : (cpuEnd - cpu) / 1_000_000L;
        try {
            ResourceLocation name = key != null ? key : access.registryOrThrow(Registries.STRUCTURE).getKey(structure);
            org.slf4j.LoggerFactory.getLogger("Unium").info(
                    "Unium slow STARTS at {},{}: {} ({}) wall={} ms cpu={} ms",
                    pos.x, pos.z, name, structure.getClass().getName(), wall / 1_000_000L, cpuMs);
        } catch (RuntimeException ignored) {
            // Missing registry data must not change the structure result.
        }
    }

    static void cpu(int kind, long wall, long cpu) {
        if (kind < 0 || kind >= KINDS.length || cpu < 0) return;
        WALL[kind].add(wall);
        CPU[kind].add(cpu);
    }

    private static String cpuLine() {
        StringBuilder b = new StringBuilder();
        for (int k : new int[] {NOISE_STEP, 3, 1, 0}) {
            long w = WALL[k].sumThenReset(), c = CPU[k].sumThenReset();
            b.append(' ').append(KINDS[k]).append(' ').append(w / 1_000_000).append('/').append(c / 1_000_000);
        }
        return b.toString();
    }

    private static long lastKinds;

    static long fullChunks, traceTicks;
    private static boolean listening;

    public static void countTick() {
        traceTicks++;
        if (!listening) {
            listening = true;
            net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.level.ChunkEvent.Load e) -> {
                if (!e.getLevel().isClientSide()) fullChunks++;
            });
        }
    }

    private static void taskKinds(net.minecraft.util.thread.BlockableEventLoop<? extends Runnable> loop, String which) {
        int n = loop.getPendingTasksCount();
        long now = System.nanoTime();
        if (n < 1000 || now - lastKinds < 2_000_000_000L) return;
        lastKinds = now;
        java.util.Map<String, Integer> kinds = new java.util.HashMap<>();
        try {
            for (Object r : (java.util.Queue<?>) ((space.yuna.boost.mixin.BlockableEventLoopAccessor) (Object) loop).unium$pending()) {
                Object o = r;
                if (o instanceof net.minecraft.server.TickTask t) o = ((space.yuna.boost.mixin.TickTaskAccessor) t).unium$runnable();
                String name = o.getClass().getName();
                int cut = name.indexOf("$$Lambda");
                kinds.merge(cut > 0 ? name.substring(0, cut) + " lambda" : name, 1, Integer::sum);
            }
        } catch (RuntimeException e) {
            return; // Another thread can change the queue during this diagnostic scan.
        }
        StringBuilder sb = new StringBuilder();
        kinds.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(6).forEach(e -> sb.append(e.getValue()).append(" x ").append(e.getKey()).append("; "));
        org.slf4j.LoggerFactory.getLogger("Unium").info("stages: {} tasks waiting for the server thread ({}): {}", n, which, sb);
    }

    private JobTiming() {
    }

    public static int kind(net.minecraft.world.level.chunk.ChunkStatus s) {
        if (s == net.minecraft.world.level.chunk.ChunkStatus.STRUCTURE_STARTS) return STRUCTURE_STARTS;
        if (s == net.minecraft.world.level.chunk.ChunkStatus.SURFACE) return 1;
        if (s == net.minecraft.world.level.chunk.ChunkStatus.CARVERS) return CARVERS;
        if (s == net.minecraft.world.level.chunk.ChunkStatus.FEATURES) return FEATURES;
        return 5;
    }

    static final int STRUCTURE_STARTS = 0;
    static final int CARVERS = 2;
    static final int FEATURES = 3;
    public static final int NOISE_STEP = 4;

    static void lockWaited(long nanos) {
        if (ENABLED) LOCK_WAIT.get()[0] += nanos;
    }

    static void record(int kind, int x, int z, int submitDistance, long submitted, long firstTry, long started, long ended, long lockNs, int declines, boolean wasUrgent) {
        DONE[kind].increment();
        if (wasUrgent) {
            AtomicLongArray u = urgent;
            int i = kind * FIELDS;
            u.incrementAndGet(i);
            u.addAndGet(i + 1, firstTry - submitted);
            u.addAndGet(i + 2, started - submitted);
            u.addAndGet(i + 3, ended - started);
            u.addAndGet(i + 4, lockNs);
            u.addAndGet(i + 5, declines);
        }
        int d = PlayerFocus.distanceToPlayer(x, z);
        int b = 0;
        while (d > BUCKET_MAX[b]) b++;
        AtomicLongArray a = data;
        int i = (kind * BUCKET_MAX.length + b) * FIELDS;
        a.incrementAndGet(i);
        a.addAndGet(i + 1, firstTry - submitted);
        a.addAndGet(i + 2, started - submitted);
        a.addAndGet(i + 3, ended - started);
        a.addAndGet(i + 4, lockNs);
        a.addAndGet(i + 5, declines);
        a.addAndGet(i + 6, Math.min(submitDistance, 64));
    }

    public static String drain() {
        AtomicLongArray a = data;
        data = new AtomicLongArray(a.length());
        AtomicLongArray u = urgent;
        urgent = new AtomicLongArray(u.length());
        StringBuilder sb = new StringBuilder("{");
        for (int k = 0; k < KINDS.length; k++) {
            int i = k * FIELDS;
            long n = u.get(i);
            if (n == 0) continue;
            sb.append(sb.length() == 1 ? "" : ",").append(String.format(java.util.Locale.ROOT,
                    "\"urgent %s\":{\"n\":%d,\"queue_ms\":%.1f,\"wait_ms\":%.1f,\"run_ms\":%.1f,\"lock_ms\":%.1f,\"declines\":%.2f}",
                    KINDS[k], n, u.get(i + 1) / 1e6 / n, u.get(i + 2) / 1e6 / n, u.get(i + 3) / 1e6 / n, u.get(i + 4) / 1e6 / n, (double) u.get(i + 5) / n));
        }
        for (int k = 0; k < KINDS.length; k++) {
            StringBuilder row = new StringBuilder();
            for (int b = 0; b < BUCKET_MAX.length; b++) {
                int i = (k * BUCKET_MAX.length + b) * FIELDS;
                long n = a.get(i);
                if (n == 0) continue;
                row.append(row.length() == 0 ? "" : ",").append(String.format(java.util.Locale.ROOT,
                        "\"d<=%s\":{\"n\":%d,\"queue_ms\":%.1f,\"wait_ms\":%.1f,\"run_ms\":%.1f,\"lock_ms\":%.1f,\"declines\":%.2f,\"submit_d\":%.1f}",
                        BUCKET_MAX[b] == Integer.MAX_VALUE ? "inf" : String.valueOf(BUCKET_MAX[b]), n, a.get(i + 1) / 1e6 / n, a.get(i + 2) / 1e6 / n,
                        a.get(i + 3) / 1e6 / n, a.get(i + 4) / 1e6 / n, (double) a.get(i + 5) / n, (double) a.get(i + 6) / n));
            }
            if (row.length() > 0) sb.append(sb.length() == 1 ? "" : ",").append('"').append(KINDS[k]).append("\":{").append(row).append('}');
        }
        return sb.append('}').toString();
    }
}
