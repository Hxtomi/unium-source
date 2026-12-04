package space.yuna.boost;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import net.minecraft.world.level.ChunkPos;

/** FEATURES uses 3x3 writes plus a radius-two read ring, or all writes when RW is off. */
public final class RegionLocks {
    private static final int STRIPES = 16384;
    private static final ReentrantReadWriteLock[] LOCKS = new ReentrantReadWriteLock[STRIPES];

    static final boolean RW = !"false".equals(System.getProperty("unium.featureRw"));

    static final boolean RESERVE = !"false".equals(System.getProperty("unium.featureReserve"));
    /** Chunk center to priority and last-request nanoTime. */
    private static final ConcurrentHashMap<Key, long[]> RESERVED = new ConcurrentHashMap<>();

    static final long RESERVE_TTL = Long.getLong("unium.featureReserveMs", 2000L) * 1_000_000L;
    private static final long REFRESH_WINDOW = Math.max(50_000_000L, RESERVE_TTL / 8L);
    public static final LongAdder expired = new LongAdder();
    public static final LongAdder yielded = new LongAdder();

    static {
        for (int i = 0; i < STRIPES; i++) LOCKS[i] = new ReentrantReadWriteLock();
    }

    /** Probes reuse a thread-local key. Published keys are never mutated. */
    private static final class Key implements Comparable<Key> {
        long pos;

        Key(long pos) {
            this.pos = pos;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(this.pos);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && k.pos == this.pos;
        }

        @Override
        public int compareTo(Key o) {
            return Long.compare(this.pos, o.pos);
        }
    }

    public static final class Scratch {
        final Key probe = new Key(0L);
        final int[] stripes = new int[25];
    }

    public interface Carrier {
        Scratch unium$regionScratch();
    }

    private static final ThreadLocal<Scratch> LOCAL = ThreadLocal.withInitial(Scratch::new);

    private static Scratch scratch() {
        Thread t = Thread.currentThread();
        return t instanceof Carrier c ? c.unium$regionScratch() : LOCAL.get();
    }

    private RegionLocks() {
    }

    private static int stripe(int x, int z) {
        long h = (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL);
        return (int) ((h ^ (h >>> 29)) & (STRIPES - 1));
    }

    /** Ascending unique stripes, with write access in bit zero. */
    private static int fillStripes(int cx, int cz, int[] s) {
        int n = 0;
        for (int dx = -2; dx <= 2; dx++) {
            boolean wx = !RW || (dx >= -1 && dx <= 1);
            for (int dz = -2; dz <= 2; dz++) {
                boolean write = wx && (!RW || (dz >= -1 && dz <= 1));
                s[n++] = (stripe(cx + dx, cz + dz) << 1) | (write ? 1 : 0);
            }
        }
        Arrays.sort(s, 0, n);
        int m = 0;
        for (int i = 0; i < n; i++) {
            if (m > 0 && (s[m - 1] >>> 1) == (s[i] >>> 1)) s[m - 1] |= s[i];
            else s[m++] = s[i];
        }
        return m;
    }

    private static int conflictDistance() {
        return RW ? 3 : 4;
    }

    private static void publishReservation(Key probe, long self, int priority, long now) {
        probe.pos = self;
        long[] cur = RESERVED.get(probe);
        if (cur != null && cur[0] == priority && now - cur[1] < REFRESH_WINDOW) return;
        RESERVED.put(new Key(self), new long[] {priority, now});
    }

    /** Returns held stripes, or null with no locks held. */
    public static int[] tryLockFeatures(int cx, int cz, int priority) {
        long self = ChunkPos.asLong(cx, cz);
        long now = System.nanoTime();
        Scratch sc = scratch();
        Key probe = sc.probe;
        if (RESERVE && !RESERVED.isEmpty()) {
            int r = conflictDistance();
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    probe.pos = ChunkPos.asLong(cx + dx, cz + dz);
                    long[] p = RESERVED.get(probe);
                    if (p == null) continue;
                    if (now - p[1] > RESERVE_TTL) {
                        if (RESERVED.remove(probe, p)) expired.increment();
                        continue;
                    }
                    if (p[0] < priority) {
                        yielded.increment();
                        publishReservation(probe, self, priority, now);
                        return null;
                    }
                }
            }
        }
        int[] buf = sc.stripes;
        int m = fillStripes(cx, cz, buf);
        for (int i = 0; i < m; i++) {
            if (!tryLock(buf[i])) {
                for (int j = i - 1; j >= 0; j--) unlock(buf[j]);
                if (RESERVE) publishReservation(probe, self, priority, now);
                return null;
            }
        }
        if (RESERVE && !RESERVED.isEmpty()) {
            probe.pos = self;
            RESERVED.remove(probe);
        }
        return Arrays.copyOf(buf, m);
    }

    private static boolean tryLock(int entry) {
        ReentrantReadWriteLock l = LOCKS[entry >>> 1];
        return (entry & 1) != 0 ? l.writeLock().tryLock() : l.readLock().tryLock();
    }

    private static void unlock(int entry) {
        ReentrantReadWriteLock l = LOCKS[entry >>> 1];
        if ((entry & 1) != 0) l.writeLock().unlock();
        else l.readLock().unlock();
    }

    public static void unlock(int[] held) {
        for (int i = held.length - 1; i >= 0; i--) unlock(held[i]);
    }

    /** Clear reservations between worlds. */
    public static void clear() {
        RESERVED.clear();
    }

    public static String summary() {
        return "feature areas " + (RW ? "read/write" : "write-only") + (RESERVE ? ", " + yielded.sum() + " yielded to waiting tasks nearer the player, " + expired.sum() + " reservations expired" : ", no reservations");
    }
}
