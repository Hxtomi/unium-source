package space.yuna.boost;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.Util;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PriorityPool {
    private static final PriorityBlockingQueue<Job> QUEUE = new PriorityBlockingQueue<>();
    private static final AtomicLong SEQ = new AtomicLong();
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    /** This monitor guards declined jobs and the release counter. */
    private static final List<Job> WAITING = new ArrayList<>();
    private static long releases;
    public static final LongAdder submitted = new LongAdder();
    public static final LongAdder ran = new LongAdder();
    public static final LongAdder declined = new LongAdder();
    public static final LongAdder slots = new LongAdder();
    public static final LongAdder urgentRequests = new LongAdder();
    public static final LongAdder urgentJobs = new LongAdder();
    public static final LongAdder noiseJobs = new LongAdder();
    /** Work started after the chunk's tickets stopped requiring its status. */
    public static final LongAdder unwantedRuns = new LongAdder(), unwantedNanos = new LongAdder();
    private record WaitKey(ServerLevel level, long pos) {
        @Override
        public boolean equals(Object other) {
            return other instanceof WaitKey key && key.level == level && key.pos == pos;
        }

        @Override
        public int hashCode() {
            return 31 * System.identityHashCode(level) + Long.hashCode(pos);
        }
    }

    private record UrgentWait(int reach, long since, int depth) {
    }

    /** Active server-thread waits. Level keys use identity. */
    private static final java.util.concurrent.ConcurrentHashMap<WaitKey, UrgentWait> URGENT =
            new java.util.concurrent.ConcurrentHashMap<>();

    static {
        if ("true".equals(System.getProperty("unium.poolDebug"))) {
            Thread t = new Thread(() -> {
                long last = -1;
                while (true) {
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    long r = ran.sum();
                    int waiting;
                    synchronized (WAITING) {
                        waiting = WAITING.size();
                    }
                    if (r == last && (!QUEUE.isEmpty() || waiting > 0)) {
                        LOGGER.warn("Unium pool stalled: queued {}, waiting {}, submitted {}, ran {}, slots pending {}",
                                QUEUE.size(), waiting, submitted.sum(), r, slots.sum());
                    }
                    last = r;
                }
            }, "Unium-PoolWatch");
            t.setDaemon(true);
            t.start();
        }
    }

    private PriorityPool() {
    }

    public static String waitingJobs() {
        StringBuilder b = new StringBuilder();
        synchronized (WAITING) {
            int n = 0;
            for (Job j : WAITING) {
                if (n++ == 12) {
                    b.append(" ...");
                    break;
                }
                b.append(' ').append(j.kind()).append('@').append(j.x()).append(',').append(j.z());
            }
        }
        return b.length() == 0 ? "none" : b.toString();
    }

    public static String depth() {
        int waiting;
        synchronized (WAITING) {
            waiting = WAITING.size();
        }
        return QUEUE.size() + "/" + waiting;
    }

    /** Return false to defer this attempt until a release or periodic wakeup. */
    public interface Step {
        boolean run();
    }

    /** Reach is the status dependency distance from FULL. */
    private record Job(int priority, long seq, int x, int z, int reach, Step step, int kind, long submitted, long[] timing,
                       ServerLevel level, ChunkHolder holder, int initial) implements Comparable<Job> {
        Job withPriority(int p) {
            return p == priority ? this : new Job(p, seq, x, z, reach, step, kind, submitted, timing, level, holder, initial);
        }

        int currentPriority() {
            int p = level != null ? PlayerFocus.priority(level, holder, x, z, reach) : priority;

            if (NO_DEMOTION && initial >= 0 && p > initial && holder != null && holder.getTicketLevel() <= net.minecraft.server.level.ChunkLevel.MAX_LEVEL
                    && PlayerFocus.occupied(level)) p = initial;
            return aged(p, submitted);
        }

        /** Skip aging by default so old distant jobs do not take locks ahead of awaited chunks. */
        int lockPriority() {
            if (LOCK_AGING) return currentPriority();
            int p = level != null ? PlayerFocus.priority(level, holder, x, z, reach) : priority;
            if (!URGENT.isEmpty()) {
                int u = urgency(this);
                if (u < 0) return u;
            }
            return p;
        }

        @Override
        public int compareTo(Job o) {
            return this.priority != o.priority ? Integer.compare(this.priority, o.priority) : Long.compare(this.seq, o.seq);
        }
    }

    public static void submit(ServerLevel level, ChunkHolder holder, int priority, int x, int z, int reach, int kind, Step step) {
        submitted.increment();
        long[] timing = JobTiming.ENABLED ? new long[] {0, 0, PlayerFocus.distanceToPlayer(x, z)} : null; // First attempt, decline count and distance at submission.
        enqueue(new Job(priority, SEQ.incrementAndGet(), x, z, reach, step, kind, System.nanoTime(), timing, level, holder, priority));
    }

    static final boolean NO_DEMOTION = !"false".equals(System.getProperty("unium.noDemotion"));

    /** Age boosts stop at zero so negative urgent priorities stay ahead. */
    static final boolean AGING = !"false".equals(System.getProperty("unium.jobAging"));
    static final long AGE_AFTER = 2_000_000_000L;
    static final int AGE_STEP = 2 * (PlayerFocus.NEAR + 1);
    public static final LongAdder aged = new LongAdder();

    static int aged(int p, long submittedNanos) {
        if (!AGING || p < 0 || submittedNanos == 0) return p;
        long waited = System.nanoTime() - submittedNanos - AGE_AFTER;
        if (waited <= 0) return p;
        long boost = (waited / 1_000_000_000L + 1) * AGE_STEP;
        int q = (int) Math.max(0, p - boost);
        if (q != p) aged.increment();
        return q;
    }

    /** Context captured when dispatching a NOISE or BIOMES step. */
    public record Context(ServerLevel level, ChunkHolder holder, int priority, int x, int z, int reach) {
    }

    public static final ThreadLocal<Context> CONTEXT = new ThreadLocal<>();

    private static final ThreadLocal<Job> CURRENT = new ThreadLocal<>();

    static final boolean LOCK_AGING = Boolean.getBoolean("unium.lockAging");

    /** Callers outside pool jobs take precedence. */
    public static int currentPriority() {
        Job job = CURRENT.get();
        return job == null ? Integer.MIN_VALUE : job.lockPriority();
    }

    public static java.util.concurrent.ExecutorService contextExecutor() {
        Context c = CONTEXT.get();
        if (c == null) return Util.backgroundExecutor();
        noiseJobs.increment();
        return new Queued(c);
    }

    /** Only execute is used by the CompletableFuture dispatch path. */
    private static final class Queued extends java.util.concurrent.AbstractExecutorService {
        private final Context c;

        Queued(Context c) {
            this.c = c;
        }

        @Override
        public void execute(Runnable r) {
            PriorityPool.submit(c.level(), c.holder(), c.priority(), c.x(), c.z(), c.reach(), JobTiming.NOISE_STEP, () -> {
                r.run();
                return true;
            });
        }

        @Override public void shutdown() {}
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long t, java.util.concurrent.TimeUnit u) { return false; }
    }

    private static int urgency(Job job) {
        int best = Integer.MAX_VALUE;
        long now = System.nanoTime();
        for (var entry : URGENT.entrySet()) {
            WaitKey key = entry.getKey();
            UrgentWait wait = entry.getValue();
            if (now - wait.since() > 60_000_000_000L) {
                URGENT.remove(key, wait);
                continue;
            }
            if (job.level != key.level()) continue;
            long pos = key.pos();
            int d = Math.max(Math.abs(job.x - net.minecraft.world.level.ChunkPos.getX(pos)),
                    Math.abs(job.z - net.minecraft.world.level.ChunkPos.getZ(pos)));
            if (d <= job.reach - wait.reach()) best = Math.min(best, d);
        }
        return best == Integer.MAX_VALUE ? job.priority : -1000 + best;
    }

    /** Expiry limits stale priority after a missed urgentEnd call. */
    public static void urgentBegin(ServerLevel level, long pos, int reach) {
        ServerWaits.waitBegins();
        TicketGovernor.blockBegins();
        waitedBegins(level);
        if (!BoostStats.priorityPool) return;
        // An inner wait must not remove its outer wait's priority.

        WaitKey key = new WaitKey(level, pos);
        UrgentWait start = new UrgentWait(reach, System.nanoTime(), 1);
        UrgentWait active = URGENT.merge(key, start,
                (held, next) -> new UrgentWait(Math.min(held.reach(), next.reach()), held.since(), held.depth() + 1));
        if (active != start) return;
        urgentRequests.increment();
        List<Job> all = new ArrayList<>();
        QUEUE.drainTo(all);
        // Polling during the drain can consume slots, so requeued jobs need new slots.

        for (Job job : all) enqueue(job);
    }

    public static void urgentEnd(ServerLevel level, long pos) {
        ServerWaits.waitEnds();
        TicketGovernor.blockEnds();
        waitedEnds(level);
        URGENT.computeIfPresent(new WaitKey(level, pos), (key, held) -> held.depth() <= 1
                ? null : new UrgentWait(held.reach(), held.since(), held.depth() - 1));
    }

    public static final boolean DYNAMIC = !"false".equals(System.getProperty("unium.dynamicPriority"));
    public static final LongAdder resorts = new LongAdder();
    /** Guard queue replacement so workers can recheck an apparently empty queue. */
    private static final Object RESORT = new Object();

    /** Server thread only. */
    public static void reprioritize() {
        if (!DYNAMIC || QUEUE.isEmpty()) return;
        resorts.increment();
        synchronized (RESORT) {
            List<Job> all = new ArrayList<>(QUEUE.size() + 16);
            QUEUE.drainTo(all);
            for (Job job : all) QUEUE.add(prioritized(job));
        }
    }

    private static Job prioritized(Job job) {
        if (DYNAMIC) job = job.withPriority(job.currentPriority());
        if (!URGENT.isEmpty()) {
            int u = urgency(job);
            if (u < 0) {
                urgentJobs.increment();
                job = job.withPriority(u);
            }
        }
        return behindWaitedLevel(job);
    }

    /** Each queued job needs a slot, but a slot can run a different job. */
    private static void enqueue(Job job) {
        if (DYNAMIC) job = job.withPriority(job.currentPriority());
        if (!URGENT.isEmpty()) {
            int u = urgency(job);
            if (u < 0) {
                urgentJobs.increment();
                job = job.withPriority(u);
            }
        }
        job = behindWaitedLevel(job);
        QUEUE.add(job);
        slots.increment();
        executor().execute(PriorityPool::runOne);
    }

    /** A separate pool leaves vanilla's shared pool available for sorter and lighting work. */
    private static final int THREADS = Util.backgroundExecutor() instanceof java.util.concurrent.ForkJoinPool p
            ? Math.max(1, p.getParallelism()) : Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
    private static final java.util.concurrent.atomic.AtomicInteger THREAD_IDS = new java.util.concurrent.atomic.AtomicInteger();
    /** Client worlds lower worker priority to favor rendering unless explicitly overridden. */
    static final boolean PRIORITY_SET = System.getProperty("unium.workerPriority") != null;
    static final int WORKER_PRIORITY = Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, Integer.getInteger("unium.workerPriority", Thread.NORM_PRIORITY)));
    private static final boolean CLIENT_JVM = net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT;
    private static volatile int livePriority = WORKER_PRIORITY;
    private static final java.util.List<Thread> WORKERS = new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void playersInGame(boolean any) {
        if (PRIORITY_SET) return;
        int want = any && CLIENT_JVM ? Thread.NORM_PRIORITY - 1 : Thread.NORM_PRIORITY;
        if (want == livePriority) return;
        livePriority = want;
        WORKERS.removeIf(t -> !t.isAlive());
        for (Thread t : WORKERS) t.setPriority(want);
    }
    private static final ClassLoader LOADER = Thread.currentThread().getContextClassLoader() != null
            ? Thread.currentThread().getContextClassLoader() : PriorityPool.class.getClassLoader();
    private static final java.util.concurrent.ForkJoinPool POOL = new java.util.concurrent.ForkJoinPool(THREADS, pool -> {
        java.util.concurrent.ForkJoinWorkerThread t = new Worker(pool);
        t.setName("Unium-Worker-" + THREAD_IDS.incrementAndGet());
        t.setContextClassLoader(LOADER);
        if (livePriority != Thread.NORM_PRIORITY) t.setPriority(livePriority);
        WORKERS.add(t);
        return t;
    }, (t, e) -> LOGGER.error("Unium: uncaught exception on {}", t.getName(), e), true);

    private static final class Worker extends java.util.concurrent.ForkJoinWorkerThread
            implements SharedColumn.Carrier, FlatClimate.Carrier, ClimateMemo.Carrier, RegionLocks.Carrier, BiomeZoomFast.Carrier {
        private final SharedColumn.Tables columns = new SharedColumn.Tables();
        private final FlatClimate.Scratch climateScratch = new FlatClimate.Scratch();
        private final ClimateMemo.Last climateLast = new ClimateMemo.Last();
        private final RegionLocks.Scratch regionScratch = new RegionLocks.Scratch();
        private final BiomeZoomFast.Cache zoomCache;

        Worker(java.util.concurrent.ForkJoinPool pool) {
            super(pool);
            this.zoomCache = new BiomeZoomFast.Cache(this);
        }

        @Override
        public SharedColumn.Tables unium$columns() {
            return columns;
        }

        @Override
        public FlatClimate.Scratch unium$climateScratch() {
            return climateScratch;
        }

        @Override
        public ClimateMemo.Last unium$climateLast() {
            return climateLast;
        }

        @Override
        public RegionLocks.Scratch unium$regionScratch() {
            return regionScratch;
        }

        @Override
        public BiomeZoomFast.Cache unium$zoomCache() {
            return zoomCache;
        }
    }

    private static final boolean OWN_POOL = !"false".equals(System.getProperty("unium.ownPool"));

    private static java.util.concurrent.Executor executor() {
        return OWN_POOL ? POOL : Util.backgroundExecutor();
    }

    /** Active jobs exclude workers that lent their slots while parked on mod locks. */
    private static final java.util.concurrent.atomic.AtomicInteger RUNNING = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger PARKED = new java.util.concurrent.atomic.AtomicInteger();

    static final boolean LOCK_WAIT_YIELD = !"false".equals(System.getProperty("unium.lockWaitYield"));
    static final int MAX_PARKED = Math.max(0, Integer.getInteger("unium.maxParkedLocks", Math.max(1, Math.min(2, THREADS / 2))));
    public static final LongAdder lockWaitLent = new LongAdder();
    /** Slots deferred by the active-job limit. */
    private static final java.util.concurrent.atomic.AtomicInteger DEFERRED = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile int MAX_RUNNING = THREADS;
    public static final LongAdder limitedTicks = new LongAdder();

    /** Lend the active slot while parked on a mod lock. Pair with exitLockWait. */
    public static boolean enterLockWait() {
        if (!LOCK_WAIT_YIELD || MAX_PARKED <= 0 || !(Thread.currentThread() instanceof Worker) || CURRENT.get() == null) return false;
        while (true) {
            int p = PARKED.get();
            if (p >= MAX_PARKED) return false;
            if (PARKED.compareAndSet(p, p + 1)) {
                RUNNING.decrementAndGet();
                lockWaitLent.increment();
                resubmitDeferred();
                return true;
            }
        }
    }

    public static void exitLockWait(boolean lent) {
        if (!lent) return;
        RUNNING.incrementAndGet();
        PARKED.decrementAndGet();
    }

    /** Server thread only. Reserve capacity for preview builders. */
    public static void share(double share) {
        int max = share >= 1 ? THREADS : Math.max(2, (int) Math.round(THREADS * share));
        if (max < THREADS) limitedTicks.increment();
        if (max == MAX_RUNNING) return;
        boolean more = max > MAX_RUNNING;
        MAX_RUNNING = max;
        if (more) for (int i = 0; i < THREADS; i++) resubmitDeferred();
    }

    static final boolean WAITED_LEVEL_FIRST = DYNAMIC && !"false".equals(System.getProperty("unium.waitedLevelFirst"));
    /** Priority penalty outside the level being waited on. */
    static final int OTHER_LEVEL = 1 << 24;
    static final int OTHER_CAP = Math.max(1, THREADS / 2);
    /** Wait count and start nanoTime per level. Replace arrays rather than mutating them. */
    private static final java.util.concurrent.ConcurrentHashMap<ServerLevel, long[]> WAITED = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.atomic.AtomicInteger OTHER_RUNNING = new java.util.concurrent.atomic.AtomicInteger();
    /** Executor slots owed to jobs held back for another level's wait. */
    private static final java.util.concurrent.atomic.AtomicInteger HELD = new java.util.concurrent.atomic.AtomicInteger();
    public static final LongAdder heldBack = new LongAdder();
    private static final java.util.concurrent.Executor RELEASE_LATER =
            java.util.concurrent.CompletableFuture.delayedExecutor(100, java.util.concurrent.TimeUnit.MILLISECONDS, Runnable::run);

    private static void waitedBegins(ServerLevel level) {
        if (level == null) return;
        long now = System.nanoTime();
        WAITED.compute(level, (l, w) -> w == null ? new long[] {1, now} : new long[] {w[0] + 1, w[1]});
    }

    private static void waitedEnds(ServerLevel level) {
        if (level == null) return;
        WAITED.computeIfPresent(level, (l, w) -> w[0] > 1 ? new long[] {w[0] - 1, w[1]} : null);
        if (!anyFreshWait()) RELEASE_LATER.execute(PriorityPool::releaseHeldIfNoWait);
    }

    private static boolean anyFreshWait() {
        if (WAITED.isEmpty()) return false;
        long now = System.nanoTime();
        for (long[] w : WAITED.values()) if (now - w[1] < 60_000_000_000L) return true;
        return false;
    }

    private static boolean otherLevel(Job job) {
        if (!WAITED_LEVEL_FIRST || job.level == null || WAITED.isEmpty() || WAITED.containsKey(job.level)) return false;
        return anyFreshWait();
    }

    private static Job behindWaitedLevel(Job job) {
        if (job.priority >= 0 && job.priority < OTHER_LEVEL && otherLevel(job)) return job.withPriority(job.priority + OTHER_LEVEL);
        return job;
    }

    private static boolean reserveOther() {
        while (true) {
            int n = OTHER_RUNNING.get();
            if (n >= OTHER_CAP) return false;
            if (OTHER_RUNNING.compareAndSet(n, n + 1)) return true;
        }
    }

    private static void releaseOneHeld() {
        while (true) {
            int h = HELD.get();
            if (h <= 0) return;
            if (HELD.compareAndSet(h, h - 1)) {
                slots.increment();
                executor().execute(PriorityPool::runOne);
                return;
            }
        }
    }

    private static void releaseHeldIfNoWait() {
        if (anyFreshWait()) return;
        int h = HELD.getAndSet(0);
        for (int i = 0; i < h; i++) {
            slots.increment();
            executor().execute(PriorityPool::runOne);
        }
    }

    public static int queued() {
        return QUEUE.size();
    }

    public static int running() {
        return RUNNING.get() + PARKED.get();
    }

    public static boolean idle() {
        if (RUNNING.get() != 0 || PARKED.get() != 0 || !QUEUE.isEmpty()) return false;
        synchronized (WAITING) {
            return WAITING.isEmpty();
        }
    }

    private static void runOne() {
        slots.decrement();
        if (RUNNING.incrementAndGet() > MAX_RUNNING) {
            RUNNING.decrementAndGet();
            DEFERRED.incrementAndGet();
            resubmitDeferred();
            return;
        }
        try {
            runQueued();
        } finally {
            RUNNING.decrementAndGet();
            resubmitDeferred();
        }
    }

    /** Recheck both counters after either changes so deferred slots are not stranded. */
    private static void resubmitDeferred() {
        while (RUNNING.get() < MAX_RUNNING) {
            int d = DEFERRED.get();
            if (d <= 0) return;
            if (DEFERRED.compareAndSet(d, d - 1)) {
                slots.increment();
                executor().execute(PriorityPool::runOne);
                return;
            }
        }
    }

    private static void runQueued() {
        Job job = QUEUE.poll();
        if (job == null) {
            synchronized (RESORT) {
                job = QUEUE.poll();
            }
            if (job == null) return;
        }
        boolean other = job.priority >= 0 && otherLevel(job);
        if (!other && HELD.get() > 0 && !anyFreshWait()) releaseHeldIfNoWait();  
        if (other && !reserveOther()) {
            QUEUE.add(job);
            HELD.incrementAndGet();
            heldBack.increment();
            if (!anyFreshWait()) releaseHeldIfNoWait(); // The wait may have ended after the earlier check.
            return;
        }
        try {
            runJob(job);
        } finally {
            if (other) {
                OTHER_RUNNING.decrementAndGet();
                releaseOneHeld();
            }
        }
    }

    private static void runJob(Job job) {
        long seen;
        synchronized (WAITING) {
            seen = releases;
        }
        long t0 = 0, cpu0 = 0;
        if (job.timing != null) {
            t0 = System.nanoTime();
            if (JobTiming.TRACE) cpu0 = JobTiming.cpuNow();
            if (job.timing[0] == 0) job.timing[0] = t0;
            JobTiming.LOCK_WAIT.get()[0] = 0;
        }
        boolean done;
        Job outer = CURRENT.get(); // Joining a future may run another job inside the current one.
        CURRENT.set(job);
        // FULL is level 33; this dependency remains needed through 33 + reach.

        long unwanted = job.holder != null && job.holder.getTicketLevel() > 33 + job.reach ? System.nanoTime() : 0;
        try {
            done = job.step.run();
        } finally {
            CURRENT.set(outer);
            if (unwanted != 0) {
                unwantedRuns.increment();
                unwantedNanos.add(System.nanoTime() - unwanted);
            }
        }
        if (done) {
            ran.increment();
            if (job.timing != null) {
                if (JobTiming.TRACE) JobTiming.cpu(job.kind, System.nanoTime() - t0, JobTiming.cpuNow() - cpu0);
                long finished = System.nanoTime();
                long lockWait = JobTiming.LOCK_WAIT.get()[0];
                if (job.kind == JobTiming.STRUCTURE_STARTS && job.level != null) {
                    WaitWatch.finishStructureStart(job.level.getChunkSource().chunkMap, job.x, job.z,
                            job.timing[0] - job.submitted, finished - t0, lockWait, finished);
                }
                if (WaitWatch.FEATURE_NEIGHBORS && job.kind == JobTiming.FEATURES && job.level != null) {
                    WaitWatch.finishNeighborFeature(job.level.getChunkSource().chunkMap, job.x, job.z,
                            job.submitted, job.timing[0], t0, lockWait, finished, job.timing[1]);
                }
                if (WaitWatch.CARVERS_TAIL && job.kind == JobTiming.CARVERS && job.level != null) {
                    WaitWatch.finishCarvers(job.level.getChunkSource().chunkMap, job.x, job.z,
                            job.submitted, t0, finished, job.priority);
                }
                JobTiming.record(job.kind, job.x, job.z, (int) job.timing[2], job.submitted, job.timing[0], t0, finished,
                        lockWait, (int) job.timing[1], job.priority < 0);
            }
            return;
        }
        if (job.timing != null) job.timing[1]++;
        declined.increment();
        boolean retry;
        synchronized (WAITING) {
            retry = releases != seen;  
            if (!retry) WAITING.add(job);
        }
        if (retry) enqueue(job);
        else ensureWaker();
    }

    /** Reservations and server-thread locks can become available without calling released(). */
    static final long WAKE_MS = Math.max(5L, Long.getLong("unium.waitingWakeMs", 50L));
    public static final LongAdder wakeups = new LongAdder();
    private static volatile Thread waker;

    private static void ensureWaker() {
        if (waker != null) return;
        synchronized (PriorityPool.class) {
            if (waker != null) return;
            Thread t = new Thread(() -> {
                long last = -1;
                while (true) {
                    try {
                        Thread.sleep(WAKE_MS);
                    } catch (InterruptedException e) {
                        return;
                    }
                    long r;
                    boolean any;
                    synchronized (WAITING) {
                        r = releases;
                        any = !WAITING.isEmpty();
                    }
                    if (any && r == last) {
                        wakeups.increment();
                        released();
                    }
                    last = r;
                }
            }, "Unium-PoolWake");
            t.setDaemon(true);
            t.start();
            waker = t;
        }
    }

    public static void released() {
        List<Job> back;
        synchronized (WAITING) {
            releases++;
            if (WAITING.isEmpty()) return;
            back = new ArrayList<>(WAITING);
            WAITING.clear();
        }
        for (Job job : back) enqueue(job);
    }
}
