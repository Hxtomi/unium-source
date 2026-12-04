package space.yuna.boost.mixin;

import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.Preview;

@Mixin(ChunkMap.class)
public abstract class ChunkMapPreviewMixin {
    @Shadow @Final ServerLevel level;

    @Inject(method = "updateChunkTracking", at = @At("TAIL"), require = 0)
    private void unium$previewOnEnter(ServerPlayer player, ChunkPos pos, MutableObject<ClientboundLevelChunkWithLightPacket> packet, boolean wasLoaded, boolean load,
                                      CallbackInfo ci) {
        if (load && !wasLoaded && player.level() == this.level) Preview.entered(this.level, player, pos);
    }
}
