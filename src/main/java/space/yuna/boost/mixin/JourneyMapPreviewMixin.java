package space.yuna.boost.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import space.yuna.boost.client.PreviewChunks;

@Pseudo
@Mixin(targets = "journeymap.client.io.nbt.JMChunkLoader", remap = false)
public abstract class JourneyMapPreviewMixin {
    @WrapOperation(method = "getChunkMdFromMemory", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;m_6325_(II)Lnet/minecraft/world/level/chunk/LevelChunk;", remap = false))
    private static LevelChunk unium$noPreview(Level level, int x, int z, Operation<LevelChunk> original) {
        LevelChunk chunk = original.call(level, x, z);
        return chunk != null && PreviewChunks.isPreview(level.getChunkSource(), ChunkPos.asLong(x, z)) ? null : chunk;
    }
}
