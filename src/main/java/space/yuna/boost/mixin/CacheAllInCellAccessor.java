package space.yuna.boost.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.levelgen.NoiseChunk$CacheAllInCell")
public interface CacheAllInCellAccessor {
    @Accessor("values")
    double[] unium$values();

    @Accessor("noiseFiller")
    net.minecraft.world.level.levelgen.DensityFunction unium$filler();
}
