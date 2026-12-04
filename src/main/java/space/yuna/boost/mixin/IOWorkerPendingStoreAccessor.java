package space.yuna.boost.mixin;

import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.world.level.chunk.storage.IOWorker$PendingStore")
public interface IOWorkerPendingStoreAccessor {
    @Accessor("data")
    CompoundTag unium$data();

    @Accessor("result")
    CompletableFuture<Void> unium$result();
}
