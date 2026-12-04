package space.yuna.boost;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import space.yuna.boost.mixin.ChunkMapAccessor;

public final class WaitWatch {
    static final boolean FEATURE_NEIGHBORS = Boolean.getBoolean("unium.waitFeatureNeighbors");
    private static final boolean STRUCTURE_RING = Boolean.getBoolean("unium.waitStructureRing");
    static final boolean CARVERS_TAIL = Boolean.getBoolean("unium.waitCarversTail");
    private static final boolean FEATURE_RANGE = Boolean.getBoolean("unium.waitFeatureRange");
    private static final long RING_INTERVAL = 50_000_000L;
    private static final int STRUCTURE_RADIUS = 8;
    private static volatile Wait active;
    private static volatile RingTail ringTail;
    private static Thread thread;

    private record RingTail(long waitBegan, long pos) {
    }

    private record FeatureRange(ChunkPos pos, long attached) {
    }

    private record Wait(ChunkMap map, long pos, long began, StringBuffer timeline,
                        AtomicReferenceArray<FeatureRange> ranges) {
        void append(long now, String state) {
            timeline.append((now - began) / 1_000_000L + "ms:" + state + ' ');
        }
    }

    private WaitWatch() {
    }

    public static synchronized void begin(ChunkMap m, int x, int z) {
        active = new Wait(m, ChunkPos.asLong(x, z), System.nanoTime(), new StringBuffer(),
                FEATURE_RANGE ? new AtomicReferenceArray<>(9) : null);
        if (thread == null) {
            thread = new Thread(WaitWatch::run, "Unium-WaitWatch");
            thread.setDaemon(true);
            thread.start();
        }
    }

    public static String end() {
        Wait finished = active;
        active = null;
        return finished == null ? "" : finished.timeline().toString();
    }

    private static void run() {
        String lastKey = null;
        Wait lastWait = null;
        long nextRing = 0;
        String lastRing = null;
        long nextFeatureRange = 0;
        int featureParentsSeen = 0;
        String lastFeatureRange = null;
        while (true) {
            Wait wait = active;
            if (wait == null) lastWait = null;
            else try {
                if (wait != lastWait) {
                    lastWait = wait;
                    lastKey = null;
                    lastRing = null;
                    nextRing = wait.began();
                    nextFeatureRange = wait.began();
                    featureParentsSeen = 0;
                    lastFeatureRange = null;
                }
                ChunkMapAccessor map = (ChunkMapAccessor) wait.map();
                var h = map.unium$visibleHolder(wait.pos());
                ChunkStatus st = h == null ? null : h.getLastAvailableStatus();
                int px = ChunkPos.getX(wait.pos()), pz = ChunkPos.getZ(wait.pos());
                ChunkStatus nmin = ChunkStatus.FULL;
                scan:
                for (int dx = -1; dx <= 1; dx++)
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        var n = map.unium$visibleHolder(ChunkPos.asLong(px + dx, pz + dz));
                        ChunkStatus ns = n == null ? null : n.getLastAvailableStatus();
                        if (ns == null) { nmin = null; break scan; }
                        if (!ns.isOrAfter(nmin)) nmin = ns;
                    }
                String key = (st == null ? "none" : st.toString()) + "/n=" + (nmin == null ? "none" : nmin.toString());
                if (!key.equals(lastKey)) {
                    wait.append(System.nanoTime(), key);
                    lastKey = key;
                }
                if (wait.ranges() != null && System.nanoTime() >= nextFeatureRange) {
                    long now = System.nanoTime();
                    nextFeatureRange = now + RING_INTERVAL;
                    featureParentsSeen = observeFeatureParents(wait, map, px, pz, now, featureParentsSeen);
                    String sample = oldestFeatureRange(wait.ranges(), map);
                    if (sample != null && !sample.equals(lastFeatureRange)) wait.append(now, sample);
                    lastFeatureRange = sample;
                }
                if (STRUCTURE_RING && st == ChunkStatus.STRUCTURE_STARTS) {
                    long now = System.nanoTime();
                    if (now >= nextRing) {
                        nextRing = now + RING_INTERVAL;
                        String sample = structureRing(wait, map, px, pz);
                        if (!sample.equals(lastRing)) {
                            wait.append(now, sample);
                            lastRing = sample;
                        }
                    }
                }
            } catch (RuntimeException ignored) {
            }
            try {
                Thread.sleep(1);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static int observeFeatureParents(Wait wait, ChunkMapAccessor map, int x, int z, long now, int seen) {
        ChunkStatus parent = ChunkStatus.FEATURES.getParent();
        for (int i = 0; i < 9; i++) {
            int bit = 1 << i;
            if ((seen & bit) != 0) continue;
            int cx = x + i / 3 - 1, cz = z + i % 3 - 1;
            ChunkHolder holder = map.unium$visibleHolder(ChunkPos.asLong(cx, cz));
            if (holder == null) continue;
            var future = holder.getFutureIfPresentUnchecked(parent);
            if (!future.isDone() || future.isCompletedExceptionally()) continue;
            var result = future.getNow(null);
            if (result == null || result.left().isEmpty()) continue;
            wait.append(now, "featureParentReady=" + cx + "," + cz);
            seen |= bit;
        }
        return seen;
    }

    private static String structureRing(Wait wait, ChunkMapAccessor map, int x, int z) {
        int requested = 0, ready = 0;
        int pendingX = x, pendingZ = z;
        for (int dz = -STRUCTURE_RADIUS; dz <= STRUCTURE_RADIUS; dz++) {
            for (int dx = -STRUCTURE_RADIUS; dx <= STRUCTURE_RADIUS; dx++) {
                var holder = map.unium$visibleHolder(ChunkPos.asLong(x + dx, z + dz));
                var future = holder == null ? null : holder.getFutureIfPresentUnchecked(ChunkStatus.STRUCTURE_STARTS);
                boolean enqueued = future != null && future != ChunkHolder.UNLOADED_CHUNK_FUTURE;
                if (enqueued) requested++;
                var result = enqueued && future.isDone() && !future.isCompletedExceptionally() ? future.getNow(null) : null;
                if (result != null && result.left().isPresent()) {
                    ready++;
                } else {
                    pendingX = x + dx;
                    pendingZ = z + dz;
                }
            }
        }
        int width = 2 * STRUCTURE_RADIUS + 1;
        int total = width * width;
        if (ready < total) ringTail = new RingTail(wait.began(), ChunkPos.asLong(pendingX, pendingZ));
        return "startsRing=" + ready + "/" + total + "(requested=" + requested
                + (ready == total ? ")" : ",pending=" + pendingX + "," + pendingZ + ")");
    }

    private static String oldestFeatureRange(AtomicReferenceArray<FeatureRange> ranges, ChunkMapAccessor map) {
        FeatureRange oldest = null;
        for (int i = 0; i < ranges.length(); i++) {
            FeatureRange range = ranges.get(i);
            if (range != null && (oldest == null || range.attached() < oldest.attached())) oldest = range;
        }
        if (oldest == null) return null;
        int radius = ChunkStatus.FEATURES.getRange();
        int distance = ChunkStatus.getDistance(ChunkStatus.FEATURES);
        int pending = 0, absent = 0;
        StringBuilder tail = new StringBuilder();
        var byStatus = new java.util.LinkedHashMap<ChunkStatus, Integer>();
        ChunkPos p = oldest.pos();
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                int d = Math.max(Math.abs(dx), Math.abs(dz));
                ChunkStatus need = d == 0 ? ChunkStatus.FEATURES.getParent()
                        : ChunkStatus.getStatusAroundFullChunk(distance + d);
                var holder = map.unium$visibleHolder(ChunkPos.asLong(p.x + dx, p.z + dz));
                var future = holder == null ? null : holder.getFutureIfPresentUnchecked(need);
                if (future == null || future == ChunkHolder.UNLOADED_CHUNK_FUTURE) absent++;
                var result = future != null && future.isDone() && !future.isCompletedExceptionally()
                        ? future.getNow(null) : null;
                if (result == null || result.left().isEmpty()) {
                    pending++;
                    byStatus.merge(need, 1, Integer::sum);
                    if (pending <= 4) {
                        if (tail.length() > 0) tail.append('|');
                        tail.append(p.x + dx).append(',').append(p.z + dz).append(':').append(need);
                    }
                }
            }
        }
        return "featureRange=" + p.x + "," + p.z + "(pending=" + pending + ",absent=" + absent
                + ",status=" + byStatus.toString().replace(" ", "")
                + (pending > 0 && pending <= 4 ? ",tail=" + tail : "") + ")";
    }

    /** Range timing ends at execute; dispatch timing ends when the submitted task starts. */
    public static Executor observeGenerationDispatch(ChunkMap map, ChunkPos pos, ChunkStatus status, Executor dispatcher) {
        boolean features = status == ChunkStatus.FEATURES;
        if (!features && (!CARVERS_TAIL || status != ChunkStatus.CARVERS && status != ChunkStatus.SURFACE
                && status != ChunkStatus.NOISE && status != ChunkStatus.BIOMES)) return dispatcher;
        int radius = features ? 1 : 2;
        Wait wait = active;
        if (wait == null || wait.map() != map
                || Math.abs(ChunkPos.getX(wait.pos()) - pos.x) > radius
                || Math.abs(ChunkPos.getZ(wait.pos()) - pos.z) > radius) return dispatcher;
        long attached = System.nanoTime();
        int slot = (pos.x - ChunkPos.getX(wait.pos()) + 1) * 3 + pos.z - ChunkPos.getZ(wait.pos()) + 1;
        FeatureRange range = !features || wait.ranges() == null ? null : new FeatureRange(pos, attached);
        if (range != null) wait.ranges().set(slot, range);
        return task -> {
            long enqueued = System.nanoTime();
            if (range != null) wait.ranges().compareAndSet(slot, range, null);
            dispatcher.execute(() -> {
                if (active == wait) {
                    long started = System.nanoTime();
                    wait.append(started, (features ? "featureDispatch=" : "stageDispatch=" + status + '@') + pos.x + "," + pos.z
                            + "(rangeMs=" + (enqueued - attached) / 1_000_000L
                            + ",dispatchMs=" + (started - enqueued) / 1_000_000L + ")");
                }
                task.run();
            });
        };
    }

    static void finishCarvers(ChunkMap map, int x, int z, long submitted, long started, long finished, int priority) {
        Wait wait = active;
        if (wait == null || wait.map() != map
                || Math.abs(ChunkPos.getX(wait.pos()) - x) > 2
                || Math.abs(ChunkPos.getZ(wait.pos()) - z) > 2) return;
        wait.append(finished, "carversWork=" + x + "," + z + "(queueMs=" + (started - submitted) / 1_000_000L
                + ",runMs=" + (finished - started) / 1_000_000L + ",priority=" + priority + ")");
    }

    static void finishNeighborFeature(ChunkMap map, int x, int z, long submitted, long firstAttempt,
                                      long lastAttempt, long lockWait, long finished, long declines) {
        Wait wait = active;
        if (wait == null || wait.map() != map
                || Math.abs(ChunkPos.getX(wait.pos()) - x) > 1
                || Math.abs(ChunkPos.getZ(wait.pos()) - z) > 1) return;
        wait.append(finished, "featureWork=" + x + "," + z + "(queueMs=" + (firstAttempt - submitted) / 1_000_000L
                + ",retrySpanMs=" + (lastAttempt - firstAttempt) / 1_000_000L
                + ",runMs=" + (finished - lastAttempt) / 1_000_000L + ",lockMs=" + lockWait / 1_000_000L
                + ",declines=" + declines + ")");
    }

    static void finishStructureStart(ChunkMap map, int x, int z, long queued, long ran, long lockWait, long finished) {
        if (!STRUCTURE_RING) return;
        Wait wait = active;
        RingTail tail = ringTail;
        if (wait == null || wait.map() != map || tail == null || tail.waitBegan() != wait.began()
                || tail.pos() != ChunkPos.asLong(x, z)) return;
        wait.append(finished, "startWork=" + x + "," + z + "(queueMs=" + queued / 1_000_000L
                + ",runMs=" + ran / 1_000_000L + ",lockMs=" + lockWait / 1_000_000L + ")");
    }
}
