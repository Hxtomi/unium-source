package space.yuna.boost.mixin;

import net.minecraft.world.level.material.FlowingFluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.SavePack;

// Cached values belong to both a thread and a ThreadLocal.
@Mixin(FlowingFluid.class)
public abstract class FlowingFluidOcclusionMixin {
    @Redirect(method = "canPassThroughWall", require = 0,
            at = @At(value = "INVOKE", target = "Ljava/lang/ThreadLocal;get()Ljava/lang/Object;"))
    private Object unium$ownCache(ThreadLocal<?> cache) {
        return SavePack.occlusionCache(cache);
    }
}
