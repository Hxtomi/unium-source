package space.yuna.boost.mixin;

import com.mojang.datafixers.util.Either;
import java.util.BitSet;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.ParallelSave;

@Mixin(IOWorker.class)
public abstract class IOWorkerParallelSaveMixin {
    @Shadow @Final private Map<ChunkPos, ?> pendingWrites;
    @Shadow @Final private RegionFileStorage storage;

    @Shadow
    protected abstract void tellStorePending();

    @Shadow
    protected abstract <T> CompletableFuture<T> submitTask(Supplier<Either<T, Exception>> task);

    @Shadow
    protected abstract boolean isOldChunk(CompoundTag tag);

    @Inject(method = "storePendingChunk", at = @At("HEAD"), cancellable = true)
    private void unium$parallelSave(CallbackInfo ci) {
        if (!ParallelSave.active(this.pendingWrites.size())) return;
        ParallelSave.storeBatch(this.pendingWrites, this.storage);
        this.tellStorePending();
        ci.cancel();
    }

    @Inject(method = "createOldDataForRegion", at = @At("HEAD"), cancellable = true, require = 0)
    private void unium$fastRegionScan(int rx, int rz, CallbackInfoReturnable<CompletableFuture<BitSet>> cir) {
        if (!ParallelSave.fastRegionScanActive()) return;
        cir.setReturnValue(this.submitTask(() -> Either.left(
                ParallelSave.scanOldRegion(rx, rz, this.pendingWrites, this.storage, this::isOldChunk))));
    }
}
