package space.yuna.boost.mixin;

import net.minecraft.world.level.levelgen.DensityFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.DensityMemo;

@Mixin(targets = {
        "net.minecraft.world.level.levelgen.DensityFunctions$Ap2",
        "net.minecraft.world.level.levelgen.DensityFunctions$BlendDensity",
        "net.minecraft.world.level.levelgen.DensityFunctions$Clamp",
        "net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder",
        "net.minecraft.world.level.levelgen.DensityFunctions$MulOrAdd",
        "net.minecraft.world.level.levelgen.DensityFunctions$RangeChoice",
        "net.minecraft.world.level.levelgen.DensityFunctions$ShiftedNoise",
        "net.minecraft.world.level.levelgen.DensityFunctions$Spline",
        "net.minecraft.world.level.levelgen.DensityFunctions$WeirdScaledSampler"})
public abstract class DensityMapAllMemoMixin {
    @Inject(method = "mapAll", at = @At("HEAD"), cancellable = true)
    private void unium$memoHead(DensityFunction.Visitor v, CallbackInfoReturnable<DensityFunction> cir) {
        Object r = DensityMemo.lookup(v, this);
        if (r != null) cir.setReturnValue((DensityFunction) r);
    }

    @Inject(method = "mapAll", at = @At("RETURN"))
    private void unium$memoReturn(DensityFunction.Visitor v, CallbackInfoReturnable<DensityFunction> cir) {
        DensityMemo.remember(v, this, cir.getReturnValue());
    }
}
