package space.yuna.boost.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.ServerWaits;

// The annotation processor cannot resolve this private inner class. Use its SRG name.
@Mixin(targets = "net.minecraft.server.level.ServerChunkCache$MainThreadExecutor")
public abstract class ChunkExecutorPumpMixin {
    @Inject(method = "m_7245_", remap = false, at = @At("RETURN"), cancellable = true, require = 0)
    private void unium$pumpOtherLevels(CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ() && ServerWaits.pumpOtherLevels()) cir.setReturnValue(true);
        if (!cir.getReturnValueZ() && space.yuna.boost.DirectMain.ENABLED && space.yuna.boost.DirectMain.leftover(this)) cir.setReturnValue(true);
    }
}
