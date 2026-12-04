package space.yuna.boost;

import com.mojang.datafixers.util.Either;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.IntFunction;
import net.minecraft.ReportedException;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import space.yuna.boost.mixin.ChunkHolderSaveInvoker;

/**
 * Publish each result before decrementing the countdown.
 * Multi-chunk ranges attach the aggregate as every holder's save dependency.
 */
public final class RangeFuture {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.flatRangeFuture"));
    public static final LongAdder calls = new LongAdder();
    public static final LongAdder immediate = new LongAdder();
    public static final LongAdder skippedListeners = new LongAdder();
    public static final LongAdder attachedListeners = new LongAdder();

    private RangeFuture() {
    }

    public interface Host {
        ChunkHolder unium$updatingHolder(long pos);

        ReportedException unium$debugNullFuture();
    }

    @SuppressWarnings("unchecked")
    public static CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> build(
            ChunkMap map, Host host, ChunkHolder center, int range, IntFunction<ChunkStatus> statusByDist) {
        if (range == 0) {
            calls.increment();
            ChunkStatus status = statusByDist.apply(0);
            CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> f = center.getOrScheduleFuture(status, map);
            if (f.isDone() && !f.isCompletedExceptionally()) {
                Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> e = f.getNow(null);
                if (e != null) {
                    immediate.increment();
                    skippedListeners.increment();
                    return CompletableFuture.completedFuture(e.mapLeft(List::of));
                }
            }
            attachedListeners.increment();
            return f.thenApply(either -> either.mapLeft(List::of));
        }

        calls.increment();
        int side = range * 2 + 1;
        int total = side * side;
        ChunkPos centerPos = center.getPos();
        int cx = centerPos.x;
        int cz = centerPos.z;

        ChunkHolder[] holders = new ChunkHolder[total];
        ChunkAccess[] results = new ChunkAccess[total];
        CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>[] pending = null;
        int[] pendingIdx = null;
        int pendingCount = 0;
        int idx = 0;

        for (int dz = -range; dz <= range; ++dz) {
            int az = dz < 0 ? -dz : dz;
            for (int dx = -range; dx <= range; ++dx) {
                int ax = dx < 0 ? -dx : dx;
                int dist = ax > az ? ax : az;
                long key = ChunkPos.asLong(cx + dx, cz + dz);
                ChunkHolder holder = host.unium$updatingHolder(key);
                if (holder == null) {
                    final ChunkPos missing = new ChunkPos(cx + dx, cz + dz);
                    return CompletableFuture.completedFuture(Either.right(new ChunkHolder.ChunkLoadingFailure() {
                        @Override
                        public String toString() {
                            return "Unloaded " + missing;
                        }
                    }));
                }
                ChunkStatus status = statusByDist.apply(dist);
                CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> future = holder.getOrScheduleFuture(status, map);
                holders[idx] = holder;
                boolean resolved = false;
                if (future.isDone() && !future.isCompletedExceptionally()) {
                    Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> either = future.getNow(null);
                    if (either != null) {
                        Optional<ChunkAccess> left = either.left();
                        if (left.isPresent()) {
                            results[idx] = left.get();
                            resolved = true;
                        }
                    }
                }
                if (!resolved) {
                    if (pending == null) {
                        pending = (CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>[]) new CompletableFuture[total - idx];
                        pendingIdx = new int[total - idx];
                    }
                    pending[pendingCount] = future;
                    pendingIdx[pendingCount] = idx;
                    ++pendingCount;
                }
                ++idx;
            }
        }

        CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> out;
        if (pendingCount == 0) {
            immediate.increment();
            skippedListeners.add(total);
            out = CompletableFuture.completedFuture(Either.left(new ArrayList<>(Arrays.asList(results))));
        } else {
            skippedListeners.add(total - pendingCount);
            attachedListeners.add(pendingCount);
            Batch batch = new Batch(host, results, pendingCount, cx - range, cz - range, side);
            out = batch.out;
            for (int i = 0; i < pendingCount; ++i) {
                final int slot = pendingIdx[i];
                pending[i].whenComplete((either, ex) -> batch.onDone(slot, either, ex));
            }
        }

        String label = "getChunkRangeFuture " + centerPos + " " + range;
        for (int i = 0; i < total; ++i) {
            ((ChunkHolderSaveInvoker) holders[i]).unium$addSaveDependency(label, out);
        }
        return out;
    }

    private static final class Batch {
        private final Host host;
        private final ChunkAccess[] results;
        private final AtomicInteger remaining;
        final CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>> out = new CompletableFuture<>();
        private final int cx, cz, side;

        private volatile boolean hadProblem;
        private Throwable error;
        private int minNullIdx = Integer.MAX_VALUE;
        private int minFailIdx = Integer.MAX_VALUE;
        private ChunkHolder.ChunkLoadingFailure minFail;

        Batch(Host host, ChunkAccess[] results, int pendingCount, int cx, int cz, int side) {
            this.host = host;
            this.results = results;
            this.remaining = new AtomicInteger(pendingCount);
            this.cx = cx;
            this.cz = cz;
            this.side = side;
        }

        void onDone(int slot, Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> either, Throwable ex) {
            if (ex != null) {
                synchronized (this) {
                    if (this.error == null) this.error = ex;
                    this.hadProblem = true;
                }
            } else if (either == null) {
                synchronized (this) {
                    if (slot < this.minNullIdx) this.minNullIdx = slot;
                    this.hadProblem = true;
                }
            } else {
                Optional<ChunkAccess> left = either.left();
                if (left.isPresent()) {
                    this.results[slot] = left.get();
                } else {
                    ChunkHolder.ChunkLoadingFailure failure = either.right().orElse(null);
                    synchronized (this) {
                        if (slot < this.minFailIdx) {
                            this.minFailIdx = slot;
                            this.minFail = failure;
                        }
                        this.hadProblem = true;
                    }
                }
            }
            if (this.remaining.decrementAndGet() == 0) {
                finish();
            }
        }

        private void finish() {
            if (!this.hadProblem) {
                this.out.complete(Either.left(new ArrayList<>(Arrays.asList(this.results))));
                return;
            }
            Throwable err;
            int nullIdx;
            int failIdx;
            ChunkHolder.ChunkLoadingFailure fail;
            synchronized (this) {
                err = this.error;
                nullIdx = this.minNullIdx;
                failIdx = this.minFailIdx;
                fail = this.minFail;
            }
            if (err != null) {
                this.out.completeExceptionally(err instanceof CompletionException ? err : new CompletionException(err));
                return;
            }
            if (nullIdx < failIdx) {
                try {
                    this.out.completeExceptionally(new CompletionException(this.host.unium$debugNullFuture()));
                } catch (Throwable t) {
                    this.out.completeExceptionally(new CompletionException(t));
                }
                return;
            }
            if (failIdx < Integer.MAX_VALUE) {
                final int l1 = failIdx;
                final ChunkHolder.ChunkLoadingFailure reason = fail;
                this.out.complete(Either.right(new ChunkHolder.ChunkLoadingFailure() {
                    @Override
                    public String toString() {
                        return "Unloaded " + new ChunkPos(Batch.this.cx + l1 % Batch.this.side, Batch.this.cz + l1 / Batch.this.side) + " " + reason;
                    }
                }));
                return;
            }
            this.out.complete(Either.left(new ArrayList<>(Arrays.asList(this.results))));
        }
    }

    public static String summary() {
        if (!ENABLED) return "flat range futures off";
        return "flat range futures " + calls.sum() + " batches (" + immediate.sum() + " immediate, "
                + skippedListeners.sum() + " done neighbours skipped / " + attachedListeners.sum() + " awaited)";
    }
}
