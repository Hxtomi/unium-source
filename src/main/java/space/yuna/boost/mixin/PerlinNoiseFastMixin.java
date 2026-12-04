package space.yuna.boost.mixin;

import com.mojang.datafixers.util.Pair;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.FastNoise;

// Preserve octave order and frequencies.
@Mixin(value = PerlinNoise.class, priority = 2000)
public abstract class PerlinNoiseFastMixin {
    @Shadow @Final private ImprovedNoise[] noiseLevels;
    @Shadow @Final private DoubleList amplitudes;
    @Shadow @Final private double lowestFreqValueFactor;
    @Shadow @Final private double lowestFreqInputFactor;

    @Unique private ImprovedNoise[] unium$octaves;
    @Unique private double[] unium$freqs;
    @Unique private double[] unium$amps;
    @Unique private double[] unium$vals;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void unium$packOctaves(RandomSource random, Pair<Integer, DoubleList> pair, boolean modern, CallbackInfo ci) {
        int count = 0;
        for (ImprovedNoise n : this.noiseLevels) if (n != null) count++;
        ImprovedNoise[] octs = new ImprovedNoise[count];
        double[] freqs = new double[count];
        double[] amps = new double[count];
        double[] vals = new double[count];
        double d1 = this.lowestFreqInputFactor;
        double d2 = this.lowestFreqValueFactor;
        int k = 0;
        for (int i = 0; i < this.noiseLevels.length; i++) {
            ImprovedNoise n = this.noiseLevels[i];
            if (n != null) {
                octs[k] = n;
                freqs[k] = d1;
                amps[k] = this.amplitudes.getDouble(i);
                vals[k] = d2;
                k++;
            }
            d1 *= 2.0D;
            d2 /= 2.0D;
        }
        this.unium$octaves = octs;
        this.unium$freqs = freqs;
        this.unium$amps = amps;
        this.unium$vals = vals;
    }

    @Redirect(method = "getValue(DDD)D", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/synth/PerlinNoise;getValue(DDDDDZ)D"))
    private double unium$fastGetValue3(PerlinNoise self, double x, double y, double z, double yScale, double yMax, boolean useOrigin) {
        if (!FastNoise.perlinEnabled() || ((Object) self).getClass() != PerlinNoise.class) {
            return self.getValue(x, y, z, yScale, yMax, useOrigin);
        }
        ImprovedNoise[] octs = this.unium$octaves;
        if (octs == null) return self.getValue(x, y, z, yScale, yMax, useOrigin);
        double[] freqs = this.unium$freqs;
        double[] amps = this.unium$amps;
        double[] vals = this.unium$vals;
        double sum = 0.0D;
        for (int i = 0; i < octs.length; i++) {
            double f = freqs[i];
            double sample = FastNoise.noiseNoYScale(octs[i], FastNoise.wrap(x * f), FastNoise.wrap(y * f), FastNoise.wrap(z * f));
            sum += amps[i] * sample * vals[i];
        }
        return sum;
    }

    @Redirect(method = "getValue(DDDDDZ)D", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/synth/ImprovedNoise;noise(DDDDD)D"))
    private double unium$fastOctave(ImprovedNoise noise, double x, double y, double z, double yScale, double yMax) {
        return FastNoise.noise(noise, x, y, z, yScale, yMax);
    }
}
