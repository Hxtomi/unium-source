package space.yuna.boost.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.levelgen.NoiseChunk$NoiseInterpolator")
public interface NoiseInterpolatorAccessor {
    @Accessor("noise000") double unium$n000();
    @Accessor("noise001") double unium$n001();
    @Accessor("noise100") double unium$n100();
    @Accessor("noise101") double unium$n101();
    @Accessor("noise010") double unium$n010();
    @Accessor("noise011") double unium$n011();
    @Accessor("noise110") double unium$n110();
    @Accessor("noise111") double unium$n111();
}
