package space.yuna.boost.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Shutdown can run these updates on worldgen workers.
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Unique
    private static final Object unium$STRUCTURE_CHECK_LOCK = new Object();

    @Redirect(method = "onStructureStartsAvailable", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;execute(Ljava/lang/Runnable;)V"))
    private void unium$serializeInline(MinecraftServer server, Runnable task) {
        server.execute(() -> {
            synchronized (unium$STRUCTURE_CHECK_LOCK) {
                task.run();
            }
        });
    }
}
