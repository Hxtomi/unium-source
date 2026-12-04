package space.yuna.boost.mixin;

import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.ClimateMemo;

@Mixin(Climate.Sampler.class)
public abstract class ClimateSamplerMemoMixin {
    @Inject(method = "sample(III)Lnet/minecraft/world/level/biome/Climate$TargetPoint;", at = @At("HEAD"), cancellable = true, require = 0)
    private void unium$remembered(int x, int y, int z, CallbackInfoReturnable<Climate.TargetPoint> cir) {
        Climate.TargetPoint p = ClimateMemo.get(this, x, y, z);
        if (p != null) cir.setReturnValue(p);
    }

    @Inject(method = "sample(III)Lnet/minecraft/world/level/biome/Climate$TargetPoint;", at = @At("RETURN"), require = 0)
    private void unium$remember(int x, int y, int z, CallbackInfoReturnable<Climate.TargetPoint> cir) {
        ClimateMemo.put(this, x, y, z, cir.getReturnValue());
    }
}
