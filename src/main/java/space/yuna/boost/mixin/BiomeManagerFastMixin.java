package space.yuna.boost.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BiomeZoomFast;

// Apply after default-priority overwrites.
@Mixin(value = BiomeManager.class, priority = 1100)
public abstract class BiomeManagerFastMixin {
    @Shadow @Final private BiomeManager.NoiseBiomeSource noiseBiomeSource;
    @Shadow @Final private long biomeZoomSeed;

    @Inject(method = "getBiome", at = @At("HEAD"), cancellable = true)
    private void unium$fastZoom(BlockPos pos, CallbackInfoReturnable<Holder<Biome>> cir) {
        if (BiomeZoomFast.on()) cir.setReturnValue(BiomeZoomFast.get(this.noiseBiomeSource, this.biomeZoomSeed, pos));
    }
}
