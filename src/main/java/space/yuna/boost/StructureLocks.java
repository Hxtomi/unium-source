package space.yuna.boost;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.locks.ReentrantLock;

/** Separate start and placement locks assume those phases do not share mutable state. */
public final class StructureLocks {
    private static final ConcurrentHashMap<String, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    /** Feature namespace cache, cleared with each world registry. */
    public static final ConcurrentHashMap<Object, String> NAMESPACES = new ConcurrentHashMap<>();

    private StructureLocks() {
    }

    /** Start count, held nanoseconds and waited nanoseconds per lock name. */
    public static final ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLongArray> STARTS = new ConcurrentHashMap<>();

    public static java.util.concurrent.atomic.AtomicLongArray startStats(String key) {
        return STARTS.computeIfAbsent(key, k -> new java.util.concurrent.atomic.AtomicLongArray(3));
    }

    private static final java.util.concurrent.atomic.LongAdder templateCacheHits = new java.util.concurrent.atomic.LongAdder();
    private static final java.util.concurrent.atomic.LongAdder templateCacheMisses = new java.util.concurrent.atomic.LongAdder();

    public static void recordTemplateCacheHit(boolean hit) {
        (hit ? templateCacheHits : templateCacheMisses).increment();
    }

    public static String startSummary() {
        java.util.List<java.util.Map.Entry<String, java.util.concurrent.atomic.AtomicLongArray>> l = new java.util.ArrayList<>(STARTS.entrySet());
        l.sort((a, b) -> Long.compare(b.getValue().get(1) + b.getValue().get(2), a.getValue().get(1) + a.getValue().get(2)));
        StringBuilder sb = new StringBuilder("locked structure starts (n / s held / s waited):");
        for (int i = 0; i < Math.min(8, l.size()); i++) {
            var v = l.get(i).getValue();
            sb.append(' ').append(l.get(i).getKey()).append(' ').append(v.get(0)).append('/').append(v.get(1) / 1_000_000_000L).append('/').append(v.get(2) / 1_000_000_000L);
        }
        long hits = templateCacheHits.sum(), misses = templateCacheMisses.sum();
        if (hits != 0 || misses != 0) sb.append(", template cache hits/misses ").append(hits).append('/').append(misses);
        return sb.toString();
    }

    public static ReentrantLock forNamespace(String namespace) {
        return LOCKS.computeIfAbsent(namespace, n -> new PriorityLock());
    }

    static final boolean OWN_START_LOCKS = !"shared".equals(System.getProperty("unium.startLocks"));
    private static final ConcurrentHashMap<String, ReentrantLock> START_LOCKS = new ConcurrentHashMap<>();

    public static ReentrantLock forStart(String namespace) {
        return OWN_START_LOCKS ? START_LOCKS.computeIfAbsent(namespace, n -> new PriorityLock()) : forNamespace(namespace);
    }

    static final boolean PRIORITY = !"false".equals(System.getProperty("unium.priorityLocks"));
    /** Priority gap allowed when taking a free lock ahead of waiters. */
    static final int BARGE_MARGIN = Integer.getInteger("unium.bargeMargin", 3 * 65);
    public static final java.util.concurrent.atomic.LongAdder handOffs = new java.util.concurrent.atomic.LongAdder();

    /** Acquire through StructureLocks.acquire to honor priority and wakeups. */
    static final class PriorityLock extends ReentrantLock {
        private static final java.util.concurrent.atomic.AtomicLong SEQ = new java.util.concurrent.atomic.AtomicLong();
        final java.util.concurrent.ConcurrentSkipListSet<Waiter> waiters = new java.util.concurrent.ConcurrentSkipListSet<>();

        record Waiter(int priority, long seq, Thread thread) implements Comparable<Waiter> {
            @Override
            public int compareTo(Waiter o) {
                return priority != o.priority ? Integer.compare(priority, o.priority) : Long.compare(seq, o.seq);
            }
        }

        /** Concurrent removals can empty the set after isEmpty. */
        Waiter first() {
            if (waiters.isEmpty()) return null;
            java.util.Iterator<Waiter> it = waiters.iterator();
            return it.hasNext() ? it.next() : null;
        }

        boolean mayBarge(int priority) {
            Waiter f = first();
            return f == null || priority < f.priority() + BARGE_MARGIN;
        }

        Waiter enlist() {
            Waiter w = new Waiter(PriorityPool.currentPriority(), SEQ.incrementAndGet(), Thread.currentThread());
            waiters.add(w);
            return w;
        }

        boolean tryAs(Waiter w) {
            if (first() != w || !super.tryLock()) return false;
            waiters.remove(w);

            return true;
        }

        @Override
        public void unlock() {
            super.unlock();
            if (!isLocked()) {
                Waiter first = first();
                if (first != null) {
                    handOffs.increment();
                    java.util.concurrent.locks.LockSupport.unpark(first.thread());
                }
            }
        }
    }

    /** A lock holder can depend on server-thread work that itself needs another pool task. */
    public static void acquire(ReentrantLock lock) {
        if (lock.isHeldByCurrentThread()) {
            lock.lock();
            return;
        }
        boolean prio = PRIORITY && lock instanceof PriorityLock;
        if (prio ? ((PriorityLock) lock).mayBarge(PriorityPool.currentPriority()) && lock.tryLock() : lock.tryLock()) return;
        long t0 = JobTiming.ENABLED ? System.nanoTime() : 0;
        boolean lent = PriorityPool.enterLockWait();
        try {
            if (prio) acquireByPriority((PriorityLock) lock);
            else acquireContended(lock);
        } finally {
            PriorityPool.exitLockWait(lent);
            if (JobTiming.ENABLED) JobTiming.lockWaited(System.nanoTime() - t0);
        }
    }

    private static void acquireByPriority(PriorityLock lock) {
        PriorityLock.Waiter w = lock.enlist();
        PriorityBlocker b = new PriorityBlocker(lock, w);
        boolean interrupted = false;
        try {
            while (!b.acquired) {
                if (Thread.currentThread() instanceof ForkJoinWorkerThread) {
                    try {
                        ForkJoinPool.managedBlock(b);
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                } else {
                    if (!b.isReleasable()) b.block();
                }
            }
        } finally {
            if (!b.acquired) lock.waiters.remove(w);
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static final class PriorityBlocker implements ForkJoinPool.ManagedBlocker {
        private final PriorityLock lock;
        private final PriorityLock.Waiter waiter;
        boolean acquired;

        PriorityBlocker(PriorityLock lock, PriorityLock.Waiter waiter) {
            this.lock = lock;
            this.waiter = waiter;
        }

        @Override
        public boolean isReleasable() {
            if (!this.acquired) this.acquired = this.lock.tryAs(this.waiter);
            return this.acquired;
        }

        @Override
        public boolean block() {
            // The timeout covers a missed unlock wakeup.
            while (!isReleasable()) java.util.concurrent.locks.LockSupport.parkNanos(this, 2_000_000L);
            return true;
        }
    }

    private static void acquireContended(ReentrantLock lock) {
        if (!(Thread.currentThread() instanceof ForkJoinWorkerThread)) {
            lock.lock();
            return;
        }
        Blocker b = new Blocker(lock);
        boolean interrupted = false;
        while (!b.acquired) {
            try {
                ForkJoinPool.managedBlock(b);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private static final class Blocker implements ForkJoinPool.ManagedBlocker {
        private final ReentrantLock lock;
        boolean acquired;

        Blocker(ReentrantLock lock) {
            this.lock = lock;
        }

        @Override
        public boolean isReleasable() {
            if (!this.acquired) this.acquired = this.lock.tryLock();
            return this.acquired;
        }

        @Override
        public boolean block() {
            if (!this.acquired) {
                this.lock.lock();
                this.acquired = true;
            }
            return true;
        }
    }
}
