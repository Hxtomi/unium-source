package space.yuna.boost.mixin;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.PriorityPool;

// Run after Lithium-style getChunkBlocking overwrites.
@Mixin(value = ServerChunkCache.class, priority = 1500)
public abstract class ServerChunkCacheMixin {
    @org.spongepowered.asm.mixin.Unique
    // Innermost wait last. MIN_VALUE marks an untracked wait.
    private final it.unimi.dsi.fastutil.longs.LongArrayList unium$waits = new it.unimi.dsi.fastutil.longs.LongArrayList();
    @org.spongepowered.asm.mixin.Unique
    private long unium$waitStart;
    @org.spongepowered.asm.mixin.Unique
    private String unium$waitFrom;
    @org.spongepowered.asm.mixin.Unique
    private static final org.slf4j.Logger UNIUM$LOG = org.slf4j.LoggerFactory.getLogger("Unium");

    @org.spongepowered.asm.mixin.Unique
    private static final boolean UNIUM$LOG_WAITS = Boolean.getBoolean("unium.logWaits");

    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache$MainThreadExecutor;managedBlock(Ljava/util/function/BooleanSupplier;)V"),
            require = 0, cancellable = true)
    private void unium$waitBegins(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
        long pos = ChunkPos.asLong(x, z);
        var holder = ((ChunkMapAccessor) ((ServerChunkCache) (Object) this).chunkMap).unium$visibleHolder(pos);
        if (holder != null && holder.getFutureIfPresentUnchecked(status).isDone()) {
            this.unium$waits.add(Long.MIN_VALUE);
            return;
        }
        // Do not block direct promotion on a non-loading lookup.
        if (!load && holder != null && space.yuna.boost.DirectMain.insideStep(((ChunkMapAccessor) ((ServerChunkCache) (Object) this).chunkMap).unium$mainThreadExecutor(),
                () -> holder.getFutureIfPresentUnchecked(status).isDone())) {
            cir.setReturnValue(null);
            return;
        }

        if (!load && holder != null && space.yuna.boost.NestedWaits.notThere()) {
            cir.setReturnValue(null);
            return;
        }
        this.unium$waits.add(pos);
        space.yuna.boost.StallWatch.begins((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), x, z, status);
        space.yuna.boost.Lod.serverWaits((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), x, z);
        unium$logBegin(x, z, status);
        PriorityPool.urgentBegin((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), pos, ChunkStatus.getDistance(status));
    }

    @Inject(method = "getChunk(IILnet/minecraft/world/level/chunk/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache$MainThreadExecutor;managedBlock(Ljava/util/function/BooleanSupplier;)V", shift = At.Shift.AFTER),
            require = 0)
    private void unium$waitEnds(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
        if (this.unium$waits.isEmpty()) return;
        long pos = this.unium$waits.removeLong(this.unium$waits.size() - 1);
        if (pos == Long.MIN_VALUE) return;
        space.yuna.boost.StallWatch.ends(pos);
        PriorityPool.urgentEnd((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), pos);
        unium$logEnd();
    }

    @org.spongepowered.asm.mixin.Unique
    private void unium$logBegin(int x, int z, ChunkStatus status) {
        if (!UNIUM$LOG_WAITS) return;
        this.unium$waitStart = System.nanoTime();
        var holder = ((ChunkMapAccessor) ((ServerChunkCache) (Object) this).chunkMap).unium$visibleHolder(ChunkPos.asLong(x, z));
        ChunkStatus last = holder == null ? null : holder.getLastAvailableStatus();
        int level = holder == null ? -1 : holder.getTicketLevel();
        int dist = Integer.MAX_VALUE;
        for (var pl : ((ServerChunkCache) (Object) this).getLevel().players()) {
            dist = Math.min(dist, Math.max(Math.abs(pl.chunkPosition().x - x), Math.abs(pl.chunkPosition().z - z)));
        }
        this.unium$waitFrom = "chunk " + x + "," + z + " for " + status + ": had " + last + ", ticket level " + level + ", " + dist + " chunks from the player";
        space.yuna.boost.WaitWatch.begin(((ServerChunkCache) (Object) this).chunkMap, x, z);
    }

    @org.spongepowered.asm.mixin.Unique
    private void unium$logEnd() {
        if (!UNIUM$LOG_WAITS || this.unium$waitFrom == null) return;
        long ms = (System.nanoTime() - this.unium$waitStart) / 1_000_000L;
        if (ms >= 50) {
            String caller = StackWalker.getInstance().walk(st -> st.map(f -> f.getClassName() + "." + f.getMethodName())
                    .filter(n -> !n.startsWith("net.minecraft.") && !n.startsWith("java.") && !n.startsWith("space.yuna.")).findFirst().orElse("?"));
            UNIUM$LOG.info("Unium wait: {} ms, {}, caller {}, timeline {}", ms, this.unium$waitFrom, caller, space.yuna.boost.WaitWatch.end());
        }
        else space.yuna.boost.WaitWatch.end();
        this.unium$waitFrom = null;
    }

    @Inject(method = "getChunkBlocking", remap = false, require = 0, cancellable = true,
            at = @At(value = "INVOKE", remap = false, target = "Lnet/minecraft/server/level/ServerChunkCache$MainThreadExecutor;m_18701_(Ljava/util/function/BooleanSupplier;)V"))
    private void unium$lithiumWaitBegins(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
        // Cancelled calls skip the matching end hook.
        if (!load) {
            var holder = ((ChunkMapAccessor) ((ServerChunkCache) (Object) this).chunkMap).unium$visibleHolder(ChunkPos.asLong(x, z));
            if (holder != null && !holder.getFutureIfPresentUnchecked(status).isDone()
                    && (space.yuna.boost.DirectMain.insideStep(((ChunkMapAccessor) ((ServerChunkCache) (Object) this).chunkMap).unium$mainThreadExecutor(),
                            () -> holder.getFutureIfPresentUnchecked(status).isDone()) || space.yuna.boost.NestedWaits.notThere())) {
                cir.setReturnValue(null);
                return;
            }
        }
        space.yuna.boost.StallWatch.begins((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), x, z, status);
        space.yuna.boost.Lod.serverWaits((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), x, z);
        unium$logBegin(x, z, status);
        PriorityPool.urgentBegin((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), ChunkPos.asLong(x, z), ChunkStatus.getDistance(status));
    }

    @Inject(method = "getChunkBlocking", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false, target = "Lnet/minecraft/server/level/ServerChunkCache$MainThreadExecutor;m_18701_(Ljava/util/function/BooleanSupplier;)V", shift = At.Shift.AFTER))
    private void unium$lithiumWaitEnds(int x, int z, ChunkStatus status, boolean load, CallbackInfoReturnable<ChunkAccess> cir) {
        space.yuna.boost.StallWatch.ends(ChunkPos.asLong(x, z));
        PriorityPool.urgentEnd((net.minecraft.server.level.ServerLevel) ((ServerChunkCache) (Object) this).getLevel(), ChunkPos.asLong(x, z));
        unium$logEnd();
    }
}
