package space.yuna.boost.mixin;

import java.util.Queue;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.UnloadPacing;

@Mixin(ChunkMap.class)
public abstract class ChunkMapUnloadMixin implements UnloadPacing.Holder {
    @Shadow
    @Final
    private Queue<Runnable> unloadQueue;

    @Shadow
    @Final
    ServerLevel level;

    @Shadow @Final private it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<net.minecraft.server.level.ChunkHolder> pendingUnloads;
    @Shadow @Final private it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<net.minecraft.server.level.ChunkHolder> updatingChunkMap;
    @Shadow @Final it.unimi.dsi.fastutil.longs.LongSet toDrop;
    @Shadow @Final private net.minecraft.server.level.ThreadedLevelLightEngine lightEngine;
    @Shadow @Final private net.minecraft.server.level.ChunkTaskPriorityQueueSorter queueSorter;
    @Shadow @Final private net.minecraft.world.entity.ai.village.poi.PoiManager poiManager;

    @Override
    public Queue<Runnable> unium$unloadQueue() {
        return this.unloadQueue;
    }

    @Override
    public String unium$workState() {
        int notDone = 0;
        for (net.minecraft.server.level.ChunkHolder h : this.pendingUnloads.values()) if (!h.getChunkToSave().isDone()) notDone++;
        return "pendingUnloads " + this.pendingUnloads.size() + " (save not ready " + notDone + "), updating " + this.updatingChunkMap.size()
                + ", toDrop " + this.toDrop.size() + ", unloadQueue " + this.unloadQueue.size() + ", light " + this.lightEngine.hasLightWork()
                + ", sorter " + this.queueSorter.hasWork() + ", poi " + this.poiManager.hasWork();
    }

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"))
    private void unium$unloadTickStart(BooleanSupplier hasTime, CallbackInfo ci) {
        UnloadPacing.inTick = this.level.getServer().isRunning();
    }

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("RETURN"))
    private void unium$unloadTickEnd(BooleanSupplier hasTime, CallbackInfo ci) {
        UnloadPacing.inTick = false;
    }

    @Redirect(method = "processUnloads", at = @At(value = "INVOKE", target = "Ljava/util/Queue;poll()Ljava/lang/Object;"))
    private Object unium$pollUnload(Queue<Runnable> queue) {
        return UnloadPacing.pollInTick(queue);
    }

    @Inject(method = "processUnloads", at = @At("TAIL"))
    private void unium$agedUnloads(BooleanSupplier hasTime, CallbackInfo ci) {
        UnloadPacing.drainAged(this.unloadQueue);
    }
}
