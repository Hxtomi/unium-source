package space.yuna.boost.mixin;

import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.Preview;

@Pseudo
@Mixin(targets = "com.farsight.preview.PreviewRegionFileManager", remap = false)
public abstract class FarsightDiskPreviewMixin {
    @Inject(method = "saveChunkPacket(Lnet/minecraft/network/protocol/game/ClientboundLevelChunkWithLightPacket;)V",
            at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private static void unium$skipPreviewDiskWrite(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        if (packet.getChunkData().getHeightmaps().contains(Preview.MARK)) ci.cancel();
    }
}
