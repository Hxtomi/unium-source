package space.yuna.boost.mixin;

import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ChunkMap.class)
public interface ChunkMapAccessor {
    // Read from the published holder-map snapshot.
    @Invoker("getVisibleChunkIfPresent")
    ChunkHolder unium$visibleHolder(long pos);

    // This executor also runs during blocking chunk waits.
    @org.spongepowered.asm.mixin.gen.Accessor("mainThreadExecutor")
    net.minecraft.util.thread.BlockableEventLoop<Runnable> unium$mainThreadExecutor();

    @org.spongepowered.asm.mixin.gen.Accessor("level")
    net.minecraft.server.level.ServerLevel unium$level();
}
