package space.yuna.boost.mixin;

import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.TickPump;

@Mixin(ServerLevel.class)
public abstract class ServerLevelTickPumpMixin {
    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"), require = 0)
    private void unium$pumpAtStart(BooleanSupplier hasTime, CallbackInfo ci) {
        TickPump.pump((ServerLevel) (Object) this);
    }

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;)V", at = @At("RETURN"), require = 0)
    private void unium$pumpAtEnd(BooleanSupplier hasTime, CallbackInfo ci) {
        TickPump.pump((ServerLevel) (Object) this);
    }
}
