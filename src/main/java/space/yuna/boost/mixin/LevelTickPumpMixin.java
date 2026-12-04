package space.yuna.boost.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.TickPump;

@Mixin(Level.class)
public abstract class LevelTickPumpMixin {
    @Inject(method = "tickBlockEntities", at = @At("HEAD"), require = 0)
    private void unium$pumpBeforeBlockEntities(CallbackInfo ci) {
        if ((Object) this instanceof ServerLevel level) TickPump.pump(level);
    }
}
