package space.yuna.boost.mixin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Function;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.WaitWatch;

@Mixin(value = ChunkMap.class, priority = 1100)
abstract class ChunkMapFeatureDispatchMixin {
    @Redirect(method = "scheduleChunkGeneration", require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Ljava/util/concurrent/CompletableFuture;thenComposeAsync(Ljava/util/function/Function;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
    private <T, R> CompletableFuture<R> unium$observeFeatureDispatch(
            CompletableFuture<T> dependencies, Function<? super T, ? extends CompletionStage<R>> continuation,
            Executor dispatcher, ChunkHolder holder, ChunkStatus status) {
        dispatcher = WaitWatch.observeGenerationDispatch((ChunkMap) (Object) this, holder.getPos(), status, dispatcher);
        return dependencies.thenComposeAsync(continuation, dispatcher);
    }
}
