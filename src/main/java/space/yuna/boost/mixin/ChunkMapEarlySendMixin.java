package space.yuna.boost.mixin;

import com.mojang.datafixers.util.Either;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.EarlySend;

@Mixin(ChunkMap.class)
public abstract class ChunkMapEarlySendMixin {
    @Shadow @Final private BlockableEventLoop<Runnable> mainThreadExecutor;
    @Shadow @Final ServerLevel level;

    @Shadow
    protected abstract void playerLoadedChunk(ServerPlayer player, MutableObject<ClientboundLevelChunkWithLightPacket> packet, LevelChunk chunk);

    @Shadow
    public abstract List<ServerPlayer> getPlayers(ChunkPos pos, boolean onlyOnBorder);

    @Inject(method = "prepareAccessibleChunk", at = @At("RETURN"))
    private void unium$sendWhenAccessible(ChunkHolder holder, CallbackInfoReturnable<CompletableFuture<Either<LevelChunk, ChunkHolder.ChunkLoadingFailure>>> cir) {
        if (!EarlySend.ENABLED) return;
        // Run outside the sorter because packet builders may request neighboring chunks.

        cir.getReturnValue().thenAccept(either -> either.ifLeft(chunk -> this.mainThreadExecutor.execute(() -> this.unium$send(holder, chunk))));
    }

    private void unium$send(ChunkHolder holder, LevelChunk chunk) {

        if (holder.getFullChunk() != chunk || holder.getTickingChunk() != null) return;
        List<ServerPlayer> players = this.getPlayers(chunk.getPos(), false);
        if (players.isEmpty()) return;
        MutableObject<ClientboundLevelChunkWithLightPacket> packet = new MutableObject<>();
        for (ServerPlayer player : players) {
            this.playerLoadedChunk(player, packet, chunk);
            EarlySend.early.increment();
        }
    }

    @Redirect(method = "playerLoadedChunk", at = @At(value = "INVOKE", target = "Lnet/minecraftforge/event/ForgeEventFactory;fireChunkWatch(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/chunk/LevelChunk;Lnet/minecraft/server/level/ServerLevel;)V", remap = false))
    private void unium$watchOnce(ServerPlayer player, LevelChunk chunk, ServerLevel level) {
        if (((EarlySend.Watched) player).unium$watched().add(chunk.getPos().toLong())) {
            net.minecraftforge.event.ForgeEventFactory.fireChunkWatch(player, chunk, level);
        } else {
            EarlySend.watchSkipped.increment();
        }
    }
}
