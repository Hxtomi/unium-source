package space.yuna.boost.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.FlightZone;

@Pseudo
@Mixin(targets = "net.zepalesque.redux.client.event.listener.ClientQuicksoilListener", remap = false)
public abstract class FlightAetherReduxClientMixin {
    @Inject(method = "movementHandling(Lnet/minecraftforge/event/entity/living/LivingEvent$LivingTickEvent;)V",
            at = @At(value = "space.yuna.boost.UniumMixinPlugin$AetherBeforeTerrain", remap = false),
            cancellable = true, require = 0, remap = false)
    private static void unium$aetherClientAirborneExit(LivingTickEvent event, CallbackInfo ci) {
        if (event.getEntity() instanceof ServerPlayer player && player.getClass() == ServerPlayer.class
                && player.isCreative() && !player.isSpectator()
                && FlightZone.qualifies(player, player.getX(), player.getY(), player.getZ()) && !player.onGround()) {
            ci.cancel();
        }
    }
}
