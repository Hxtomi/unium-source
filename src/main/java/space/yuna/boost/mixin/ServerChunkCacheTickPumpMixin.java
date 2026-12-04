package space.yuna.boost.mixin;

import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.TickPump;

@Mixin(ServerChunkCache.class)
public abstract class ServerChunkCacheTickPumpMixin {
    @Shadow @Final ServerLevel level;

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;Z)V", at = @At("HEAD"), require = 0)
    private void unium$pumpBefore(BooleanSupplier hasTime, boolean tickChunks, CallbackInfo ci) {
        TickPump.pump(this.level);
    }

    @Inject(method = "tick(Ljava/util/function/BooleanSupplier;Z)V", at = @At("RETURN"), require = 0)
    private void unium$pumpAfter(BooleanSupplier hasTime, boolean tickChunks, CallbackInfo ci) {
        TickPump.pump(this.level);
    }
}
