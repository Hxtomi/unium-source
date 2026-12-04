package space.yuna.boost.mixin;

import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkAccess.class)
public interface ChunkAccessNoiseAccessor {
    @Accessor("noiseChunk")
    NoiseChunk unium$noiseChunk();

    @Accessor("noiseChunk")
    void unium$setNoiseChunk(NoiseChunk noise);
}
