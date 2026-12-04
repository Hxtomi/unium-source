package space.yuna.boost.mixin;

import java.util.List;
import net.minecraft.network.Connection;
import net.minecraftforge.network.HandshakeHandler;
import net.minecraftforge.network.LoginWrapper;
import net.minecraftforge.network.NetworkRegistry;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;

@Mixin(value = HandshakeHandler.class, remap = false)
public abstract class HandshakeHandlerMixin {
    @Shadow private List<NetworkRegistry.LoginPayload> messageList;
    @Shadow private List<Integer> sentMessages;
    @Shadow @Final private Connection manager;
    @Shadow private int packetPosition;
    @Shadow private boolean negotiationStarted;
    @Shadow @Final private static LoginWrapper loginWrapper;

    @Inject(method = "tickServer", at = @At("HEAD"), remap = false)
    private void unium$sendAll(CallbackInfoReturnable<Boolean> cir) {
        if (!BoostStats.fastLogin || !this.negotiationStarted) return;
        // Wait for the mod-list reply before batching.
        if (this.sentMessages.contains(0)) return;
        int sent = 0;
        // Leave the final message to Forge's bookkeeping.
        while (this.packetPosition < this.messageList.size() - 1) {
            NetworkRegistry.LoginPayload message = this.messageList.get(this.packetPosition);
            if (message.needsResponse()) this.sentMessages.add(this.packetPosition);
            ((LoginWrapperAccessor) (Object) loginWrapper).unium$send(message.getChannelName(), message.getData(), this.packetPosition, this.manager);
            this.packetPosition++;
            sent++;
        }
        if (sent > 0) BoostStats.loginMessagesBatched.addAndGet(sent);
    }
}
