package space.yuna.boost.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import space.yuna.boost.client.PreviewChunks;

@Pseudo
@Mixin(targets = "xaero.map.MapWriter", remap = false)
public abstract class XaeroMapPreviewMixin {
    // Xaero uses a separate FULL lookup for the center chunk.
    @WrapOperation(method = "writeChunk", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;m_6522_(IILnet/minecraft/world/level/chunk/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;", remap = false))
    private ChunkAccess unium$noCenterPreview(Level level, int x, int z, ChunkStatus status, boolean create,
                                             Operation<ChunkAccess> original) {
        ChunkAccess chunk = original.call(level, x, z, status, create);
        return chunk != null && !create && status == ChunkStatus.FULL
                && PreviewChunks.isPreview(level.getChunkSource(), ChunkPos.asLong(x, z)) ? null : chunk;
    }

    @WrapOperation(method = "writeChunk", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;m_6325_(II)Lnet/minecraft/world/level/chunk/LevelChunk;", remap = false))
    private LevelChunk unium$noPreview(Level level, int x, int z, Operation<LevelChunk> original) {
        LevelChunk chunk = original.call(level, x, z);
        return chunk != null && PreviewChunks.isPreview(level.getChunkSource(), ChunkPos.asLong(x, z)) ? null : chunk;
    }
}
