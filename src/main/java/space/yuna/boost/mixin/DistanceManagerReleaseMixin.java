package space.yuna.boost.mixin;

import com.mojang.datafixers.util.Either;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.TicketGovernor;

@Mixin(DistanceManager.class)
public abstract class DistanceManagerReleaseMixin {
    @Redirect(method = "runAllUpdates", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ChunkHolder;getEntityTickingChunkFuture()Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Either<LevelChunk, ChunkHolder.ChunkLoadingFailure>> unium$releaseWhenTicking(ChunkHolder holder) {
        if (TicketGovernor.RELEASE_AT_ACCESSIBLE) return holder.getFullChunkFuture();
        return TicketGovernor.RELEASE_AT_TICKING ? holder.getTickingChunkFuture() : holder.getEntityTickingChunkFuture();
    }
}
