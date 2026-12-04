package space.yuna.boost.mixin;

import java.util.function.Consumer;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.Preview;
import space.yuna.boost.client.PreviewChunks;

@Pseudo
@Mixin(targets = "com.farsight.FarsightClientChunkManager", remap = false)
public abstract class FarsightPreviewMixin {
    @Inject(method = "delayUnload(Lnet/minecraft/network/protocol/game/ClientboundForgetLevelChunkPacket;)Z",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void unium$forgetPreviewNow(ClientboundForgetLevelChunkPacket packet, CallbackInfoReturnable<Boolean> cir) {
        ClientChunkCache cache = (ClientChunkCache) (Object) this;
        if (PreviewChunks.isPreview(cache, cache.getChunk(packet.getX(), packet.getZ(), false))) cir.setReturnValue(false);
    }

    @Inject(method = "m_194116_", at = @At("HEAD"), remap = false, require = 0)
    private void unium$loadHead(int x, int z, FriendlyByteBuf buf, CompoundTag heightmaps, Consumer<?> blockEntities, CallbackInfoReturnable<?> cir) {
        PreviewChunks.loading(this, ChunkPos.asLong(x, z), heightmaps != null && heightmaps.contains(Preview.MARK));
    }

    @Inject(method = "m_194116_", at = @At("RETURN"), remap = false, require = 0)
    private void unium$loadEnd(int x, int z, FriendlyByteBuf buf, CompoundTag heightmaps, Consumer<?> blockEntities, CallbackInfoReturnable<LevelChunk> cir) {
        PreviewChunks.loaded(this, ChunkPos.asLong(x, z), heightmaps != null && heightmaps.contains(Preview.MARK), cir.getReturnValue());
    }

    @Inject(method = "m_104455_", at = @At("HEAD"), remap = false, require = 0)
    private void unium$dropHead(int x, int z, CallbackInfo ci) {
        PreviewChunks.dropping(this, ChunkPos.asLong(x, z));
    }

    @Inject(method = "m_104455_", at = @At("RETURN"), remap = false, require = 0)
    private void unium$dropEnd(int x, int z, CallbackInfo ci) {
        PreviewChunks.dropping = false;
    }
}
