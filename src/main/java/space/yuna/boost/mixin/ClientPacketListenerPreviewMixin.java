package space.yuna.boost.mixin;

import java.util.WeakHashMap;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.Preview;
import space.yuna.boost.client.ClientSide;
import space.yuna.boost.client.PreviewChunks;

// Check after the packet reaches the client thread.
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerPreviewMixin {
    @Shadow
    private ClientLevel level;
    // The load callback can replace the active cache.
    @Unique private final WeakHashMap<ClientboundLevelChunkWithLightPacket, ClientChunkCache> unium$origins = new WeakHashMap<>();

    @Inject(method = "handleLevelChunkWithLight", cancellable = true, require = 0,
            at = @At(value = "INVOKE", shift = At.Shift.AFTER,
                    target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/util/thread/BlockableEventLoop;)V"))
    private void unium$keepRealChunk(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        CompoundTag heightmaps = packet.getChunkData().getHeightmaps();
        if (heightmaps == null || !heightmaps.contains(Preview.MARK)) return;
        if (!ClientSide.acceptsPreview(this.level)) {
            ci.cancel();
            return;
        }
        var source = this.level.getChunkSource();
        int x = packet.getX(), z = packet.getZ();
        LevelChunk loaded = source.getChunk(x, z, false);
        if (loaded != null && !PreviewChunks.isPreview(source, loaded)) {
            PreviewChunks.latePreviewsDropped++;
            ci.cancel();
        } else {
            unium$origins.put(packet, source);
        }
    }

    @Inject(method = "handleForgetLevelChunk", cancellable = true, require = 0,
            at = @At(value = "INVOKE", shift = At.Shift.AFTER,
                    target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/util/thread/BlockableEventLoop;)V"))
    private void unium$dropPreviewOnForget(ClientboundForgetLevelChunkPacket packet, CallbackInfo ci) {
        if (this.level != null && PreviewChunks.retract(this.level, ChunkPos.asLong(packet.getX(), packet.getZ())))
            ci.cancel();
    }

    @Redirect(method = "handleLevelChunkWithLight", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;queueLightUpdate(Ljava/lang/Runnable;)V"))
    private void unium$queuePreviewLight(ClientLevel level, Runnable light, ClientboundLevelChunkWithLightPacket packet) {
        CompoundTag heightmaps = packet.getChunkData().getHeightmaps();
        if (heightmaps == null || !heightmaps.contains(Preview.MARK)) {
            level.queueLightUpdate(light);
            return;
        }
        ClientChunkCache origin = unium$origins.remove(packet);
        if (origin != null) PreviewChunks.queueLight(level, origin, light);
    }
}
