package space.yuna.boost.mixin;

import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.Preview;

@Pseudo
@Mixin(targets = "dev.ftb.mods.ftbchunks.client.FTBChunksClient", remap = false)
public abstract class FtbChunksPreviewMixin {
    @Inject(method = "handlePacket(Lnet/minecraft/network/protocol/game/ClientboundLevelChunkWithLightPacket;)V", at = @At("HEAD"), cancellable = true,
            remap = false, require = 0)
    private void unium$noPreview(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        if (packet.getChunkData().getHeightmaps().contains(Preview.MARK)) ci.cancel();
    }
}
