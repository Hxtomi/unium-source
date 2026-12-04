package space.yuna.boost.mixin;

import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.FastNoise;

@Mixin(value = BlendedNoise.class, priority = 2000)
public abstract class BlendedNoiseFastMixin {
    @Redirect(method = "compute", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/synth/ImprovedNoise;noise(DDDDD)D"))
    private double unium$fastOctave(ImprovedNoise noise, double x, double y, double z, double yScale, double yMax) {
        return FastNoise.noise(noise, x, y, z, yScale, yMax);
    }
}
