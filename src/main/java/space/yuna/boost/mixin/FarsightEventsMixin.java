package space.yuna.boost.mixin;

import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.client.PreviewChunks;

// Suppress Forge events for previews while keeping Farsight's rendering callbacks.
@Pseudo
@Mixin(targets = "com.farsight.FarsightMod", remap = false)
public abstract class FarsightEventsMixin {
    @Redirect(method = "lambda$clientSetup$4", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraftforge/eventbus/api/IEventBus;post(Lnet/minecraftforge/eventbus/api/Event;)Z", remap = false))
    private static boolean unium$load(IEventBus bus, Event event) {
        return PreviewChunks.loading ? false : bus.post(event);
    }

    @Redirect(method = "lambda$clientSetup$3", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraftforge/eventbus/api/IEventBus;post(Lnet/minecraftforge/eventbus/api/Event;)Z", remap = false))
    private static boolean unium$unload(IEventBus bus, Event event) {
        return PreviewChunks.dropping ? false : bus.post(event);
    }
}
