package space.yuna.boost.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.FlightZone;

@Mixin(ServerPlayer.class)
public abstract class FlightFallSupportMixin {
    @Redirect(method = "doCheckFallDamage(DDDZ)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getOnPosLegacy()Lnet/minecraft/core/BlockPos;"))
    private BlockPos unium$flightFallPosition(ServerPlayer player) {
        if (FlightZone.reading(player, player.level(), FlightZone.Read.FALL)) {
            return FlightZone.duringRead(player, FlightZone.Read.MOVE, player::getOnPosLegacy);
        }
        return player.getOnPosLegacy();
    }

    @Redirect(method = "doCheckFallDamage(DDDZ)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState unium$flightFallBlock(Level level, BlockPos pos) {
        return FlightZone.movementBlockState(level, pos, (ServerPlayer) (Object) this, FlightZone.Read.FALL);
    }
}
