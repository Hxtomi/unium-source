package space.yuna.boost.mixin;

import java.util.function.Consumer;
import net.minecraft.server.level.DistanceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import space.yuna.boost.DirectMain;

// Ticket updates must stay on the server thread.
@Mixin(DistanceManager.class)
public abstract class DistanceManagerDirectTicketsMixin {
    @ModifyArg(method = "<init>", require = 0, index = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/thread/ProcessorHandle;of(Ljava/lang/String;Ljava/util/function/Consumer;)Lnet/minecraft/util/thread/ProcessorHandle;"))
    private Consumer<Runnable> unium$directTickets(Consumer<Runnable> toServerThread) {
        return DirectMain.TICKETS ? DirectMain::ticket : toServerThread;
    }
}
