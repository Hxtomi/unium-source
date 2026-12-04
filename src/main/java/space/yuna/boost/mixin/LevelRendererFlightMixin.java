package space.yuna.boost.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.client.FastCamera;

// Keep solid sections opaque to avoid exposing caves through unfinished meshes.
@Mixin(LevelRenderer.class)
public abstract class LevelRendererFlightMixin {
    @Redirect(method = "updateRenderChunks", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkRenderDispatcher$RenderChunk;getCompiledChunk()Lnet/minecraft/client/renderer/chunk/ChunkRenderDispatcher$CompiledChunk;"))
    private ChunkRenderDispatcher.CompiledChunk unium$openAir(ChunkRenderDispatcher.RenderChunk section) {
        ChunkRenderDispatcher.CompiledChunk compiled = section.getCompiledChunk();
        if (compiled == ChunkRenderDispatcher.CompiledChunk.UNCOMPILED && FastCamera.fast && FastCamera.air(section.getOrigin())) return FastCamera.OPEN;
        return compiled;
    }
}
