package space.yuna.boost.mixin;

import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ChunkHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ChunkHolder.class)
public interface ChunkHolderSaveInvoker {
    @Invoker("addSaveDependency")
    void unium$addSaveDependency(String label, CompletableFuture<?> future);
}
