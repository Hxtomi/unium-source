package space.yuna.boost.mixin;

import net.minecraft.client.multiplayer.ClientChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.client.PreviewChunks;

// Run after Bobby adds saveRealChunk.
@Mixin(value = ClientChunkCache.class, priority = 2000)
public abstract class BobbyPreviewMixin {
    @Inject(method = "saveRealChunk(J)V", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void unium$noPreviewSave(long pos, CallbackInfo ci) {
        if (PreviewChunks.dropping || PreviewChunks.isPreview(this, pos)) ci.cancel();
    }
}
