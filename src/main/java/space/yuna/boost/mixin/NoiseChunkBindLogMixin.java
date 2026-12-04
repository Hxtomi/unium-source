package space.yuna.boost.mixin;

import net.minecraft.world.level.levelgen.NoiseChunk;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.Companion;

// ByePregen adds this optional method during mixin application.
@Mixin(value = NoiseChunk.class, priority = 1100)
public abstract class NoiseChunkBindLogMixin {
    @Redirect(method = "byepregen$bindFinalDensityColumn", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false, target = "Lorg/slf4j/Logger;warn(Ljava/lang/String;Ljava/lang/Throwable;)V"))
    private void unium$logOnce(Logger logger, String message, Throwable failure) {
        Companion.bindFailure(logger, message, failure);
    }
}
