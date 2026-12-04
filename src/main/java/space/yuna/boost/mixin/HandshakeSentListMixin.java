package space.yuna.boost.mixin;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraftforge.network.HandshakeHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Server and network threads mutate this list.
@Mixin(value = HandshakeHandler.class, remap = false)
public abstract class HandshakeSentListMixin {
    @Shadow private List<Integer> sentMessages;

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void unium$bothThreads(CallbackInfo ci) {
        this.sentMessages = new CopyOnWriteArrayList<>(this.sentMessages);
    }
}
