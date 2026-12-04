package space.yuna.boost.mixin;

import java.util.Map;
import java.util.function.Function;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Parallel structure placement can create the same Balm config.
@Pseudo
@Mixin(targets = "net.blay09.mods.balm.common.config.AbstractBalmConfig", remap = false)
public abstract class BalmConfigMixin {
    @Redirect(method = "getActiveConfig(Ljava/lang/Class;)Ljava/lang/Object;", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;", remap = false))
    private Object unium$makeOnce(Map<Object, Object> map, Object key, Function<Object, Object> make) {
        Object value = map.get(key);
        if (value != null) return value;
        synchronized (map) {
            if (!unium$logged) {
                unium$logged = true;
                org.slf4j.LoggerFactory.getLogger("Unium").info("Unium: Balm's active configs are made under a lock (structure starts run in parallel)");
            }
            return map.computeIfAbsent(key, make);
        }
    }

    private static boolean unium$logged;
}
