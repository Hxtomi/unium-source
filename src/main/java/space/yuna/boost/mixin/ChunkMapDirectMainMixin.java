package space.yuna.boost.mixin;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.util.thread.ProcessorHandle;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.DirectMain;

@Mixin(ChunkMap.class)
public abstract class ChunkMapDirectMainMixin {
    @Mutable @Shadow @Final private ProcessorHandle<ChunkTaskPriorityQueueSorter.Message<Runnable>> mainThreadMailbox;
    @Shadow @Final private BlockableEventLoop<Runnable> mainThreadExecutor;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void unium$directMain(CallbackInfo ci) {
        if (DirectMain.ENABLED) this.mainThreadMailbox = DirectMain.handle(this.mainThreadMailbox, this.mainThreadExecutor);
    }
}
