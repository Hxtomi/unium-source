package space.yuna.boost.mixin;

import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(BiomeManager.class)
public interface BiomeManagerAccessor {
    @Accessor("biomeZoomSeed")
    long unium$zoomSeed();

    @Accessor("noiseBiomeSource")
    BiomeManager.NoiseBiomeSource unium$source();
}
