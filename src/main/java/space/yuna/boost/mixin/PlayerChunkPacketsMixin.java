package space.yuna.boost.mixin;

import net.minecraft.network.PacketSendListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.Lod;

@Mixin(value = ServerGamePacketListenerImpl.class, priority = 900)
public abstract class PlayerChunkPacketsMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketSendListener;)V", at = @At("HEAD"), require = 0)
    private void unium$chunkPackets(Packet<?> packet, PacketSendListener listener, CallbackInfo ci) {
        Lod.outgoing(this.player, packet);
    }
}
