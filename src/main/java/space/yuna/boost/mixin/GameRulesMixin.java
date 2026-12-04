package space.yuna.boost.mixin;

import java.util.Arrays;
import java.util.Map;
import net.minecraft.world.level.GameRules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.BoostStats;
import space.yuna.boost.GameRuleIndex;

// Cache the rule object so later value changes remain visible.
@Mixin(GameRules.class)
public abstract class GameRulesMixin {
    @Unique
    private volatile Object[] unium$values = new Object[0];
    @Unique
    private volatile Map<?, ?> unium$of;

    @Redirect(method = "getRule", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object unium$cachedRule(Map<?, ?> rules, Object key) {
        if (!BoostStats.gameRuleCache || !(key instanceof GameRuleIndex k)) return rules.get(key);
        int i = k.unium$slot();
        Object[] a = this.unium$values;
        if (this.unium$of == rules && i < a.length && a[i] != null) return a[i];
        Object v = rules.get(key);
        if (v != null) {
            if (this.unium$of != rules) {
                a = new Object[0];
                this.unium$of = rules;
            }
            if (i >= a.length) a = Arrays.copyOf(a, Math.max(i + 1, a.length * 2 + 16));
            a[i] = v;
            this.unium$values = a;
        }
        return v;
    }
}
