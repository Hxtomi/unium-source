package space.yuna.boost.mixin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import net.minecraft.server.level.ChunkHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.ProtoMarks;

// Run after ModernFix adds the optional proto-chunk release callback.
@Mixin(value = ChunkHolder.class, priority = 1500)
public abstract class ChunkHolderProtoMarksMixin {
    @Redirect(method = "mfix$markAsNeedingProtoChunkDrop", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Ljava/util/concurrent/CompletableFuture;whenCompleteAsync(Ljava/util/function/BiConsumer;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Object> unium$onePerTick(CompletableFuture<Object> future, BiConsumer<Object, Throwable> mark, Executor serverThread) {
        if (!ProtoMarks.ENABLED) return future.whenCompleteAsync(mark, serverThread);
        return future.whenComplete((value, error) -> ProtoMarks.offer(this, mark, value, error));
    }
}
