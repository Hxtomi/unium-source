package space.yuna.boost.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.common.ForgeConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.FlightZone;

@Pseudo
@Mixin(targets = "org.violetmoon.quark.content.tweaks.module.EnhancedLaddersModule$Client", remap = false)
public abstract class FlightQuarkLaddersMixin {
    // Quark 4.0-462 reaches this before its logical-client check on the sliding branch.
    @Redirect(method = "onPlayerTick(Lorg/violetmoon/zeta/event/play/entity/player/ZPlayerTick$Start;)V",
            require = 0, remap = false,
            at = @At(value = "INVOKE", remap = false, ordinal = 0,
                    target = "Lnet/minecraft/world/entity/player/Player;m_6147_()Z"))
    private boolean unium$quarkSlideClimbable(Player entity) {
        if (entity.getClass() == ServerPlayer.class && entity instanceof ServerPlayer player && !player.isSpectator()
                && FlightZone.qualifies(player, player.getX(), player.getY(), player.getZ())
                && !ForgeConfig.SERVER.fullBoundingBoxLadders.get()
                && FlightZone.missingForRead(player.level(), player.blockPosition())) {
            FlightZone.skippedClimbReads.increment();
            return false;
        }
        return entity.onClimbable();
    }
}
