package space.yuna.boost.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.BoostStats;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {
    @Shadow
    public abstract ServerLevel overworld();

    @Shadow
    protected long nextTickTime;

    @Shadow
    protected abstract void waitUntilNextTick();

    @Shadow
    private long delayedTasksMaxNextTickTime;

    @org.spongepowered.asm.mixin.Unique
    private long unium$tickStartMs;

    @Inject(method = "pollTaskInternal", at = @At("RETURN"), cancellable = true)
    private void unium$idleUnload(org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && space.yuna.boost.UnloadPacing.runIdle((MinecraftServer) (Object) this, this.nextTickTime,
                ((BlockableEventLoopAccessor) (Object) this).unium$blockingCount())) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void unium$stopping(CallbackInfo ci) {
        space.yuna.boost.ProtoDropMap.stopping = true;
    }

    @Inject(method = "stopServer", at = @At("RETURN"))
    private void unium$stopped(CallbackInfo ci) {
        if (space.yuna.boost.ParallelSave.ENABLED) org.slf4j.LoggerFactory.getLogger("Unium").info("Unium after stop: {}", space.yuna.boost.ParallelSave.summary());
    }

    @Inject(method = "runServer", at = @At("HEAD"))
    private void unium$running(CallbackInfo ci) {
        space.yuna.boost.ProtoDropMap.stopping = false;
    }

    @Inject(method = "waitUntilNextTick", at = @At("RETURN"))
    private void unium$waitEnd(CallbackInfo ci) {
        space.yuna.boost.UnloadPacing.betweenTicks = false;
        if (space.yuna.boost.JobTiming.TRACE) space.yuna.boost.JobTiming.betweenEnds();
    }

    @Inject(method = "waitUntilNextTick", at = @At("HEAD"))
    private void unium$paceTasks(CallbackInfo ci) {
        space.yuna.boost.UnloadPacing.betweenTicks = true;
        if (space.yuna.boost.JobTiming.TRACE) space.yuna.boost.JobTiming.betweenBegins();
        // This loop also runs while singleplayer is paused and during shutdown waits.
        if (space.yuna.boost.DirectMain.ENABLED) space.yuna.boost.DirectMain.tickEnd();
        space.yuna.boost.UnloadPacing.stopDiag((MinecraftServer) (Object) this);
        if (!space.yuna.boost.TickPacing.ENABLED || this.unium$tickStartMs == 0) return;
        long now = net.minecraft.Util.getMillis();
        long vanilla = this.delayedTasksMaxNextTickTime;
        long paced = Math.max(this.nextTickTime, Math.max(now + space.yuna.boost.TickPacing.MIN_MS,
                Math.min(now + 50L, this.unium$tickStartMs + space.yuna.boost.TickPacing.CAP_MS)));
        if (paced < vanilla) {
            this.delayedTasksMaxNextTickTime = paced;
            space.yuna.boost.TickPacing.paced.increment();
        }
        this.unium$tickStartMs = 0;
    }

    // Wait up to 60 seconds for spawn work before shutdown.
    // POI and structure updates may otherwise run on worldgen workers.
    @Inject(method = "runServer", at = @At(value = "INVOKE", remap = false,
            target = "Lnet/minecraftforge/server/ServerLifecycleHooks;handleServerStopping(Lnet/minecraft/server/MinecraftServer;)V"))
    private void unium$finishSpawnAreaBeforeStop(CallbackInfo ci) {
        if (BoostStats.earlyStartTicking < 0 || BoostStats.spawnCompletionLogged) {
            space.yuna.boost.LostCitiesFlush.flush((MinecraftServer) (Object) this);
            return;
        }
        ServerChunkCache cache = this.overworld().getChunkSource();
        space.yuna.boost.DirectMain.stopping(true);
        long deadline = net.minecraft.Util.getMillis() + 60_000L;
        while (space.yuna.boost.EarlyStart.spawnReady(this.overworld()) < 441 && net.minecraft.Util.getMillis() < deadline) {
            this.nextTickTime = net.minecraft.Util.getMillis() + 10L;
            this.waitUntilNextTick();
        }
        int ready = space.yuna.boost.EarlyStart.spawnReady(this.overworld());
        if (ready < 441) org.slf4j.LoggerFactory.getLogger("Unium").warn("Unium: spawn area {}/441 at stop: {}",
                ready, space.yuna.boost.EarlyStart.missing(this.overworld()));
        BoostStats.checkSpawnCompletion(ready);

        space.yuna.boost.LostCitiesFlush.flush((MinecraftServer) (Object) this);
    }

    @Inject(method = "tickServer", at = @At("HEAD"))
    private void unium$tickStart(java.util.function.BooleanSupplier hasTime, CallbackInfo ci) {
        this.unium$tickStartMs = net.minecraft.Util.getMillis();
        space.yuna.boost.DirectMain.tick(true);
        if (space.yuna.boost.JobTiming.TRACE) space.yuna.boost.JobTiming.tickBegins();
        space.yuna.boost.TicketGovernor.tickStart();
        if (BoostStats.earlyStartTicking >= 0 && !this.unium$firstTickSeen) {
            this.unium$readyBeforeFirstTick = space.yuna.boost.EarlyStart.spawnReady(this.overworld());
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private int unium$readyBeforeFirstTick;

    @Inject(method = "tickServer", at = @At("RETURN"))
    private void unium$tickEnd(java.util.function.BooleanSupplier hasTime, CallbackInfo ci) {
        space.yuna.boost.TicketGovernor.tickEnd((MinecraftServer) (Object) this);
        space.yuna.boost.DirectMain.tick(false);
        if (space.yuna.boost.JobTiming.TRACE) space.yuna.boost.JobTiming.tickEnds();
        if (BoostStats.earlyStartTicking >= 0 && !this.unium$firstTickSeen) {
            this.unium$firstTickSeen = true;
            space.yuna.boost.EarlyStart.firstTick(space.yuna.boost.TicketGovernor.lastTickMs(), this.unium$readyBeforeFirstTick,
                    space.yuna.boost.EarlyStart.spawnReady(this.overworld()));
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private boolean unium$firstTickSeen;

    @Inject(method = "prepareLevels", at = @At("HEAD"))
    private void unium$newWorld(CallbackInfo ci) {
        BoostStats.newWorld();
        space.yuna.boost.EarlyStart.prepared(this.overworld());
        this.unium$firstTickSeen = false;
    }

    @Redirect(method = "prepareLevels", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;getTickingGenerated()I"))
    private int unium$earlyStart(ServerChunkCache cache) {
        int ticking = cache.getTickingGenerated();
        if (space.yuna.boost.Unium.SPAWN_DEBUG) space.yuna.boost.Unium.debugSpawn((MinecraftServer) (Object) this, "prepare");
        if (BoostStats.spawnWaitRadius < 0) BoostStats.spawnWaitRadius = space.yuna.boost.EarlyStart.radius();
        int r = BoostStats.spawnWaitRadius;
        if (r >= 11 || ticking == 441) return ticking;
        ChunkPos center = new ChunkPos(this.overworld().getSharedSpawnPos());
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (cache.getChunkNow(center.x + dx, center.z + dz) == null) return ticking;
            }
        }
        BoostStats.markEarlyStart(ticking);
        return 441;
    }
}
