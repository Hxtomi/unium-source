package space.yuna.boost.mixin;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.Companion;
import space.yuna.boost.Lod;

// Run after Lithium-style getChunkBlocking overwrites.
@Mixin(value = ServerChunkCache.class, priority = 1500)
public abstract class CompanionChunkWaitsMixin {
    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache$MainThreadExecutor;managedBlock(Ljava/util/function/BooleanSupplier;)V"),
            require = 0)
    private void unium$companionWaitBegins(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
        unium$companionWait(x, z, status);
    }

    @Inject(method = "getChunkBlocking", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false, target = "Lnet/minecraft/server/level/ServerChunkCache$MainThreadExecutor;m_18701_(Ljava/util/function/BooleanSupplier;)V"))
    private void unium$companionLithiumWaitBegins(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
        unium$companionWait(x, z, status);
    }

    private void unium$companionWait(int x, int z, ChunkStatus status) {
        if (!Companion.on()) return;  
        // Skip futures already known to be complete.
        var holder = ((ChunkMapAccessor) ((ServerChunkCache) (Object) this).chunkMap).unium$visibleHolder(net.minecraft.world.level.ChunkPos.asLong(x, z));
        if (holder != null && holder.getFutureIfPresentUnchecked(status).isDone()) return;
        Companion.waitsSeen.increment();
        Lod.serverWaits((ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), x, z);
    }
}
