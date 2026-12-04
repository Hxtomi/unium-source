package space.yuna.boost.mixin;

import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Forge constructs mods in parallel.
@Pseudo
@Mixin(targets = "org.violetmoon.zetaimplforge.event.ForgeZetaEventBus", remap = false)
public abstract class ZetaEventBusMixin {
    @Redirect(method = "subscribeMethod", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", remap = false))
    private Object unium$putUnderLock(Map<Object, Object> map, Object key, Object value) {
        synchronized (map) {
            return map.put(key, value);
        }
    }
}
