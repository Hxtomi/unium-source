package space.yuna.boost.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;
import space.yuna.boost.DensityMemo;

// Cached hashes assume unchanged component hashes.
@Mixin(targets = {
        "net.minecraft.world.level.levelgen.DensityFunctions$Ap2",
        "net.minecraft.world.level.levelgen.DensityFunctions$BlendDensity",
        "net.minecraft.world.level.levelgen.DensityFunctions$Clamp",
        "net.minecraft.world.level.levelgen.DensityFunctions$HolderHolder",
        "net.minecraft.world.level.levelgen.DensityFunctions$Mapped",
        "net.minecraft.world.level.levelgen.DensityFunctions$Marker",
        "net.minecraft.world.level.levelgen.DensityFunctions$MulOrAdd",
        "net.minecraft.world.level.levelgen.DensityFunctions$RangeChoice",
        "net.minecraft.world.level.levelgen.DensityFunctions$ShiftedNoise",
        "net.minecraft.world.level.levelgen.DensityFunctions$Spline",
        "net.minecraft.world.level.levelgen.DensityFunctions$Spline$Coordinate",
        "net.minecraft.world.level.levelgen.DensityFunctions$WeirdScaledSampler",
        "net.minecraft.util.CubicSpline$Multipoint"})
public abstract class DensityHashMixin {
    @Unique private int unium$hash;

    @Inject(method = "hashCode", at = @At("HEAD"), cancellable = true, remap = false)
    private void unium$cachedHash(CallbackInfoReturnable<Integer> cir) {
        int h = this.unium$hash;
        if (h != 0 && DensityMemo.hashCache && !BoostStats.verify) cir.setReturnValue(h);
    }

    @Inject(method = "hashCode", at = @At("RETURN"), remap = false)
    private void unium$storeHash(CallbackInfoReturnable<Integer> cir) {
        int h = cir.getReturnValueI();
        int old = this.unium$hash;
        if (BoostStats.verify && old != 0 && DensityMemo.hashCache) DensityMemo.verified(old == h, "record hash " + getClass().getSimpleName());
        this.unium$hash = h;
    }
}
