package space.yuna.boost.mixin;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.GenRegion;

@Mixin(Level.class)
public abstract class LevelChunkFromRegionMixin {
    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At("HEAD"), cancellable = true)
    private void unium$chunkFromRegion(int x, int z, ChunkStatus status, boolean nonNull, CallbackInfoReturnable<ChunkAccess> cir) {
        ChunkAccess chunk = GenRegion.answer((Level) (Object) this, x, z, status);
        if (chunk != null) cir.setReturnValue(chunk);
    }
}
