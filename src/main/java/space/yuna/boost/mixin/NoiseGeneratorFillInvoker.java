package space.yuna.boost.mixin;

import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(NoiseBasedChunkGenerator.class)
public interface NoiseGeneratorFillInvoker {
    @Invoker("doFill")
    ChunkAccess unium$doFill(Blender blender, StructureManager structures, RandomState random, ChunkAccess chunk, int cellMinY, int cellCountY);
}
