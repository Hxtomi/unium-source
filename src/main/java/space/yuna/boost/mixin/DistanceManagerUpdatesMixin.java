package space.yuna.boost.mixin;

import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.DistanceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.NestedWaits;

// Nested updates may change the holder set during this walk.
@Mixin(DistanceManager.class)
public abstract class DistanceManagerUpdatesMixin {
    @Unique
    private boolean unium$emptied;

    @Inject(method = "runAllUpdates", at = @At("HEAD"), require = 0)
    private void unium$updatesBegin(ChunkMap chunkMap, CallbackInfoReturnable<Boolean> cir) {
        NestedWaits.updatesBegin();
    }

    @Inject(method = "runAllUpdates", at = @At("RETURN"), require = 0)
    private void unium$updatesEnd(ChunkMap chunkMap, CallbackInfoReturnable<Boolean> cir) {
        NestedWaits.updatesEnd();
    }

    @Redirect(method = "runAllUpdates", require = 0,
            at = @At(value = "INVOKE", target = "Ljava/util/Set;forEach(Ljava/util/function/Consumer;)V"))
    private void unium$walkSnapshot(Set<ChunkHolder> set, Consumer<? super ChunkHolder> update) {
        if (!NestedWaits.ENABLED) {
            set.forEach(update);
            return;
        }
        ChunkHolder[] snapshot = set.toArray(new ChunkHolder[0]);
        set.clear();
        for (ChunkHolder holder : snapshot) {
            update.accept(holder);
        }
        if (!set.isEmpty()) NestedWaits.addedDuringWalk.increment();
        this.unium$emptied = true; // A nested update may reset the flag.
    }

    @Redirect(method = "runAllUpdates", require = 0, at = @At(value = "INVOKE", target = "Ljava/util/Set;clear()V"))
    private void unium$clearAfterWalk(Set<ChunkHolder> set) {
        if (this.unium$emptied) {
            this.unium$emptied = false;
            return; // Leave newly added holders for the next pass.
        }
        set.clear();
    }
}
