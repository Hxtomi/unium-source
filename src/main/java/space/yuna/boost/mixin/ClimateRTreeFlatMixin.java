package space.yuna.boost.mixin;

import net.minecraft.world.level.biome.Climate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.FlatClimate;

// TerraBlender bypasses ParameterList. Apply after default-priority overwrites.
@Mixin(targets = "net.minecraft.world.level.biome.Climate$RTree", priority = 1100)
public abstract class ClimateRTreeFlatMixin {
    @Unique private volatile FlatClimate unium$flat;
    @Unique private volatile boolean unium$tried;

    @Inject(method = "search", at = @At("HEAD"), cancellable = true)
    private void unium$flatSearch(Climate.TargetPoint target, @Coerce Object metric, CallbackInfoReturnable<Object> cir) {
        FlatClimate f = this.unium$flat;
        if (f == null) {
            if (this.unium$tried) return;
            synchronized (this) {
                if (!this.unium$tried) {
                    this.unium$flat = FlatClimate.of(this);
                    this.unium$tried = true;
                }
            }
            f = this.unium$flat;
            if (f == null) return;
        }
        if (f.accepts(metric)) cir.setReturnValue(f.find(target));
    }
}
