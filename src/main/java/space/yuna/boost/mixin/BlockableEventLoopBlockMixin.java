package space.yuna.boost.mixin;

import java.util.function.BooleanSupplier;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.DirectMain;

@Mixin(BlockableEventLoop.class)
public abstract class BlockableEventLoopBlockMixin {
    @Inject(method = "managedBlock", at = @At("HEAD"))
    private void unium$blockBegins(BooleanSupplier done, CallbackInfo ci) {
        if (DirectMain.ENABLED) DirectMain.blockBegins(this);
        if (space.yuna.boost.JobTiming.TRACE && DirectMain.chunkExecutor(this)) space.yuna.boost.JobTiming.blockBegins();
    }

    @Inject(method = "managedBlock", at = @At("RETURN"))
    private void unium$blockEnds(BooleanSupplier done, CallbackInfo ci) {
        if (DirectMain.ENABLED) DirectMain.blockEnds(this);
        if (space.yuna.boost.JobTiming.TRACE && DirectMain.chunkExecutor(this)) space.yuna.boost.JobTiming.blockEnds();
    }

    @Inject(method = "waitForTasks", at = @At("HEAD"), require = 0)
    private void unium$parkBegins(CallbackInfo ci) {
        if (space.yuna.boost.JobTiming.TRACE) space.yuna.boost.JobTiming.parkBegins();
    }

    @Inject(method = "waitForTasks", at = @At("RETURN"), require = 0)
    private void unium$parkEnds(CallbackInfo ci) {
        if (space.yuna.boost.JobTiming.TRACE) space.yuna.boost.JobTiming.parkEnds();
    }
}
