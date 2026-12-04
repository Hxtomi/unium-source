package space.yuna.boost.mixin;

import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BeardZero;

// Piece and junction lists are fixed at construction.
@Mixin(value = Beardifier.class, priority = 1100)
public abstract class BeardifierZeroMixin {
    @Unique private byte unium$zero;

    @Inject(method = "compute", at = @At("HEAD"), cancellable = true)
    private void unium$zeroAtOnce(DensityFunction.FunctionContext context, CallbackInfoReturnable<Double> cir) {
        byte z = this.unium$zero;
        if (z == 0) this.unium$zero = z = BeardZero.decide((Beardifier) (Object) this);
        if (z == 1) cir.setReturnValue(0.0D);
    }
}
