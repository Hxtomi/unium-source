package space.yuna.boost.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.common.ForgeConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.FlightZone;

@Mixin(Player.class)
public abstract class FlightMovementStatisticsMixin {
    @Redirect(method = "checkMovementStatistics(DDD)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Player;onClimbable()Z"))
    private boolean unium$flightClimbStatistic(Player player) {
        if (player.getClass() == ServerPlayer.class && !player.isSpectator()
                && FlightZone.reading(player, player.level(), FlightZone.Read.STATISTICS)
                && !ForgeConfig.SERVER.fullBoundingBoxLadders.get()
                && FlightZone.missingForRead(player.level(), player.blockPosition())) {
            FlightZone.skippedClimbReads.increment();
            return false;
        }
        return player.onClimbable();
    }
}
