package space.yuna.boost.mixin;

import net.minecraft.world.level.levelgen.DensityFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.DensityMemo;

@Mixin(targets = "net.minecraft.world.level.levelgen.DensityFunctions$Mapped")
public abstract class DensityMappedMemoMixin {
    @Inject(method = "mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/DensityFunctions$Mapped;",
            at = @At("HEAD"), cancellable = true)
    private void unium$memoHead(DensityFunction.Visitor v, CallbackInfoReturnable<Object> cir) {
        Object r = DensityMemo.lookup(v, this);
        if (r != null) cir.setReturnValue(r);
    }

    @Inject(method = "mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/DensityFunctions$Mapped;",
            at = @At("RETURN"))
    private void unium$memoReturn(DensityFunction.Visitor v, CallbackInfoReturnable<Object> cir) {
        DensityMemo.remember(v, this, cir.getReturnValue());
    }
}
