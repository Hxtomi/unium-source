package space.yuna.boost.mixin;

import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.GameRules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import space.yuna.boost.GameRuleIndex;

@Mixin(GameRules.Key.class)
public abstract class GameRulesKeyMixin implements GameRuleIndex {
    @Unique
    private static final AtomicInteger unium$NEXT = new AtomicInteger();
    @Unique
    private int unium$slot = -1;

    @Override
    public int unium$slot() {
        int s = this.unium$slot;
        if (s < 0) {
            // Racing assignments may leave two valid slots for one key.
            s = unium$NEXT.getAndIncrement();
            this.unium$slot = s;
        }
        return s;
    }
}
