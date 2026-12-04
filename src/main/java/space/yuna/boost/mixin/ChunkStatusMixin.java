package space.yuna.boost.mixin;

import com.mojang.datafixers.util.Either;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import net.minecraft.Util;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;

@Mixin(ChunkStatus.class)
public abstract class ChunkStatusMixin {
    @Unique
    private static final ThreadLocal<Boolean> unium$inline = new ThreadLocal<>();

    @Inject(method = "generate", at = @At("HEAD"), cancellable = true)
    private void unium$surfaceOffMailbox(Executor executor, ServerLevel level, ChunkGenerator generator,
                                             StructureTemplateManager templates, ThreadedLevelLightEngine light,
                                             Function<ChunkAccess, CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> toFull,
                                             List<ChunkAccess> chunks,
                                             CallbackInfoReturnable<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> cir) {
        ChunkStatus self = (ChunkStatus) (Object) this;
        boolean offload = (self == ChunkStatus.SURFACE && BoostStats.asyncSurface) || (self == ChunkStatus.CARVERS && BoostStats.asyncCarvers)
                || (self == ChunkStatus.STRUCTURE_STARTS && BoostStats.asyncStructures)
                || (self == ChunkStatus.FEATURES && BoostStats.asyncFeatures && space.yuna.boost.FeatureSafety.isSafe(generator));
        space.yuna.boost.PriorityPool.CONTEXT.remove();
        if ((self == ChunkStatus.NOISE || self == ChunkStatus.BIOMES) && BoostStats.priorityPool && BoostStats.prioritizedNoise) {
            // Vanilla already offloads these stages.
            net.minecraft.world.level.ChunkPos c = chunks.get(chunks.size() / 2).getPos();
            ChunkHolder holder = ((ChunkMapAccessor) level.getChunkSource().chunkMap).unium$visibleHolder(c.toLong());
            int reach = ChunkStatus.getDistance(self);
            space.yuna.boost.PriorityPool.CONTEXT.set(new space.yuna.boost.PriorityPool.Context(level, holder,
                    space.yuna.boost.PlayerFocus.priority(level, holder, c.x, c.z, reach), c.x, c.z, reach));
            return;
        }
        if (!offload || unium$inline.get() != null) return;
        (self == ChunkStatus.SURFACE ? BoostStats.surfaceAsync : self == ChunkStatus.CARVERS ? BoostStats.carversAsync
                : self == ChunkStatus.FEATURES ? BoostStats.featuresAsync : BoostStats.structuresAsync).incrementAndGet();
        cir.setReturnValue(BoostStats.priorityPool
                ? unium$prioritized(self, executor, level, generator, templates, light, toFull, chunks)
                : unium$offload(self, Util.backgroundExecutor(), executor, level, generator, templates, light, toFull, chunks));
        if (space.yuna.boost.StageClock.ON) space.yuna.boost.StageClock.watch(self, chunks, cir.getReturnValue());
    }

    @Inject(method = "generate", at = @At("RETURN"))
    private void unium$stageClock(Executor executor, ServerLevel level, ChunkGenerator generator,
                                  StructureTemplateManager templates, ThreadedLevelLightEngine light,
                                  Function<ChunkAccess, CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> toFull,
                                  List<ChunkAccess> chunks,
                                  CallbackInfoReturnable<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> cir) {
        if (space.yuna.boost.StageClock.ON) space.yuna.boost.StageClock.watch((ChunkStatus) (Object) this, chunks, cir.getReturnValue());
    }

    @Inject(method = "generate", at = @At("RETURN"))
    private void unium$clearContext(Executor executor, ServerLevel level, ChunkGenerator generator,
                                        StructureTemplateManager templates, ThreadedLevelLightEngine light,
                                        Function<ChunkAccess, CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> toFull,
                                        List<ChunkAccess> chunks,
                                        CallbackInfoReturnable<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> cir) {
        space.yuna.boost.PriorityPool.CONTEXT.remove();
    }

    @Unique
    private static CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> unium$prioritized(
            ChunkStatus self, Executor executor, ServerLevel level, ChunkGenerator generator, StructureTemplateManager templates,
            ThreadedLevelLightEngine light, Function<ChunkAccess, CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> toFull,
            List<ChunkAccess> chunks) {
        net.minecraft.world.level.ChunkPos c = chunks.get(chunks.size() / 2).getPos();
        ChunkHolder holder = ((ChunkMapAccessor) level.getChunkSource().chunkMap).unium$visibleHolder(c.toLong());
        int reach = ChunkStatus.getDistance(self);
        int priority = space.yuna.boost.PlayerFocus.priority(level, holder, c.x, c.z, reach);
        CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> result = new CompletableFuture<>();
        space.yuna.boost.PriorityPool.submit(level, holder, priority, c.x, c.z, reach, space.yuna.boost.JobTiming.kind(self), () -> {
            int[] area = null;
            if (self == ChunkStatus.FEATURES) {
                // Prevent overlapping writes to the 3x3 feature region.
                area = space.yuna.boost.RegionLocks.tryLockFeatures(c.x, c.z, space.yuna.boost.PriorityPool.currentPriority());
                if (area == null) {
                    BoostStats.featureRetries.incrementAndGet();
                    return false;
                }
            }
            CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> step;
            unium$inline.set(Boolean.TRUE);
            try {
                step = self.generate(executor, level, generator, templates, light, toFull, chunks);
                // SURFACE has finished and the next writer has not started.
                if (self == ChunkStatus.SURFACE && (space.yuna.boost.Preview.enabled || space.yuna.boost.Lod.enabled) && step.isDone() && !step.isCompletedExceptionally()) {
                    Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure> done = step.getNow(null);
                    if (done != null && done.left().isPresent()) space.yuna.boost.Preview.afterSurface(level, done.left().get());
                }
            } catch (Throwable t) {
                step = CompletableFuture.failedFuture(t);
            } finally {
                if (area != null) {
                    space.yuna.boost.RegionLocks.unlock(area);
                    space.yuna.boost.PriorityPool.released();
                }
                unium$inline.remove();
            }
            // Release locks and clear the inline marker before completing the future.
            step.whenComplete((value, error) -> {
                if (error != null) result.completeExceptionally(error);
                else result.complete(value);
            });
            return true;
        });
        return result;
    }

    @Unique
    private static final Executor unium$RETRY = CompletableFuture.delayedExecutor(1, java.util.concurrent.TimeUnit.MILLISECONDS, Util.backgroundExecutor());

    // Retry later so a region conflict does not block a worker.
    @Unique
    private static CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>> unium$offload(
            ChunkStatus self, Executor pool, Executor executor, ServerLevel level, ChunkGenerator generator, StructureTemplateManager templates,
            ThreadedLevelLightEngine light, Function<ChunkAccess, CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> toFull,
            List<ChunkAccess> chunks) {
        return CompletableFuture.supplyAsync(() -> {
            int[] area = null;
            if (self == ChunkStatus.FEATURES) {
                net.minecraft.world.level.ChunkPos c = chunks.get(chunks.size() / 2).getPos();
                area = space.yuna.boost.RegionLocks.tryLockFeatures(c.x, c.z, Integer.MAX_VALUE);
                if (area == null) {
                    BoostStats.featureRetries.incrementAndGet();
                    return null;
                }
            }
            unium$inline.set(Boolean.TRUE);
            try {
                return self.generate(executor, level, generator, templates, light, toFull, chunks);
            } finally {
                if (area != null) space.yuna.boost.RegionLocks.unlock(area);
                unium$inline.remove();
            }
        }, pool).thenCompose(f -> f != null ? f : unium$offload(self, unium$RETRY, executor, level, generator, templates, light, toFull, chunks));
    }
}
