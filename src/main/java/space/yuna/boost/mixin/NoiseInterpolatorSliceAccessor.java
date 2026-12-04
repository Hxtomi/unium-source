package space.yuna.boost.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.levelgen.NoiseChunk$NoiseInterpolator")
public interface NoiseInterpolatorSliceAccessor {
    @Accessor("slice0") double[][] unium$slice0();
    @Accessor("slice1") double[][] unium$slice1();
}
