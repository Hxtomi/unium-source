package space.yuna.boost.mixin;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.PlayerFocus;
import space.yuna.boost.Safety;

@Mixin(ChunkMap.class)
public abstract class ChunkMapPlayersMixin {
    @Shadow
    @Final
    ServerLevel level;

    @Inject(method = "updatePlayerStatus", at = @At("TAIL"))
    private void unium$playersChanged(ServerPlayer player, boolean added, CallbackInfo ci) {
        Safety.run("focus order", () -> PlayerFocus.playersChanged(this.level));
    }
}
