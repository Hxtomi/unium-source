package space.yuna.boost.mixin;

import java.util.List;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseRouter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(NoiseChunk.class)
public interface NoiseChunkRawAccessor {
    @Invoker("cachedClimateSampler")
    Climate.Sampler unium$climate(NoiseRouter router, List<Climate.ParameterPoint> spawnTarget);
}
