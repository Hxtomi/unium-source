package space.yuna.boost.mixin;

import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public abstract class ConnectionFaultLogMixin {
    private static final boolean UNIUM$ON = Boolean.getBoolean("unium.logNetFaults");

    @Inject(method = "exceptionCaught", at = @At("HEAD"), require = 0, remap = false)
    private void unium$logFault(ChannelHandlerContext context, Throwable fault, CallbackInfo ci) {
        if (UNIUM$ON) org.slf4j.LoggerFactory.getLogger("Unium").warn("Unium diagnostics: a connection ends with an exception (thread " + Thread.currentThread().getName() + ")", fault);
    }
}
