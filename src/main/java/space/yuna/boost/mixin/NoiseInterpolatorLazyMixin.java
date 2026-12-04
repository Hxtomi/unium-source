package space.yuna.boost.mixin;

import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.CellDriver;

// Keep vanilla's floating-point evaluation order.
@Mixin(NoiseChunk.NoiseInterpolator.class)
public abstract class NoiseInterpolatorLazyMixin implements CellDriver.Lazy {
    @Shadow private double noise000;
    @Shadow private double noise001;
    @Shadow private double noise100;
    @Shadow private double noise101;
    @Shadow private double noise010;
    @Shadow private double noise011;
    @Shadow private double noise110;
    @Shadow private double noise111;
    @Shadow private double valueXZ00;
    @Shadow private double valueXZ10;
    @Shadow private double valueXZ01;
    @Shadow private double valueXZ11;
    @Shadow private double valueZ0;
    @Shadow private double valueZ1;
    @Shadow private double value;

    @Unique private NoiseChunk unium$owner;
    @Unique private CellDriver.Host unium$host;
    @Unique private long unium$stamp;
    @Unique private int unium$fillYX = Integer.MIN_VALUE;
    @Unique private double unium$fillZ0;
    @Unique private double unium$fillZ1;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void unium$captureOwner(NoiseChunk owner, DensityFunction filler, CallbackInfo ci) {
        this.unium$owner = owner;
    }

    @Inject(method = "selectCellYZ", at = @At("TAIL"))
    private void unium$resetFillYX(int cellY, int cellZ, CallbackInfo ci) {
        this.unium$fillYX = Integer.MIN_VALUE;
    }

    @Override
    public void unium$bind(CellDriver.Host host) {
        this.unium$host = host;
        this.unium$stamp = 0;
        this.unium$fillYX = Integer.MIN_VALUE;
    }

    @Redirect(method = "compute", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/util/Mth;lerp3(DDDDDDDDDDD)D"))
    private double unium$fastComputeLerp3(double dx, double dy, double dz,
                                          double n000, double n100, double n010, double n110,
                                          double n001, double n101, double n011, double n111) {
        if (!CellDriver.FAST_CELL_FILL) {
            return Mth.lerp3(dx, dy, dz, n000, n100, n010, n110, n001, n101, n011, n111);
        }
        int key = ((CellDriver.Host) this.unium$owner).unium$fillYXKey();
        if (key != this.unium$fillYX) {
            this.unium$fillYX = key;
            double x00 = Mth.lerp(dx, n000, n100);
            double x10 = Mth.lerp(dx, n010, n110);
            double x01 = Mth.lerp(dx, n001, n101);
            double x11 = Mth.lerp(dx, n011, n111);
            this.unium$fillZ0 = Mth.lerp(dy, x00, x10);
            this.unium$fillZ1 = Mth.lerp(dy, x01, x11);
        }
        return Mth.lerp(dz, this.unium$fillZ0, this.unium$fillZ1);
    }

    @Redirect(method = "fillArray", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/DensityFunction$ContextProvider;fillAllDirectly([DLnet/minecraft/world/level/levelgen/DensityFunction;)V"))
    private void unium$fastFillCell(DensityFunction.ContextProvider provider, double[] values, DensityFunction self) {
        if (provider == this.unium$owner && self == (Object) this && CellDriver.fastCellFill()
                && ((CellDriver.Host) provider).unium$fillInterpolatorCell(values,
                        this.noise000, this.noise100, this.noise010, this.noise110,
                        this.noise001, this.noise101, this.noise011, this.noise111)) {
            return;
        }
        provider.fillAllDirectly(values, self);
    }

    @Redirect(method = "compute", at = @At(value = "FIELD", target = "Lnet/minecraft/world/level/levelgen/NoiseChunk$NoiseInterpolator;value:D", opcode = Opcodes.GETFIELD))
    private double unium$lazyValue(NoiseChunk.NoiseInterpolator self) {
        CellDriver.Host h = this.unium$host;
        if (h == null) return this.value;
        long stamp = h.unium$lazyStamp();
        if (stamp == 0 || stamp == this.unium$stamp) return this.value;
        this.unium$stamp = stamp;
        double fy = h.unium$fy();
        this.valueXZ00 = Mth.lerp(fy, this.noise000, this.noise010);
        this.valueXZ10 = Mth.lerp(fy, this.noise100, this.noise110);
        this.valueXZ01 = Mth.lerp(fy, this.noise001, this.noise011);
        this.valueXZ11 = Mth.lerp(fy, this.noise101, this.noise111);
        double fx = h.unium$fx();
        this.valueZ0 = Mth.lerp(fx, this.valueXZ00, this.valueXZ10);
        this.valueZ1 = Mth.lerp(fx, this.valueXZ01, this.valueXZ11);
        return this.value = Mth.lerp(h.unium$fz(), this.valueZ0, this.valueZ1);
    }
}
