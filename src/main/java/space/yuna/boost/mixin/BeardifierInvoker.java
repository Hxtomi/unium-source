package space.yuna.boost.mixin;

import net.minecraft.world.level.levelgen.Beardifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Beardifier.class)
public interface BeardifierInvoker {
    @Invoker("getBeardContribution")
    static double unium$beard(int x, int y, int z, int yy) {
        throw new AssertionError();
    }

    @Invoker("getBuryContribution")
    static double unium$bury(int x, int y, int z) {
        throw new AssertionError();
    }
}
