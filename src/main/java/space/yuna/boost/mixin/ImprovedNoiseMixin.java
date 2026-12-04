package space.yuna.boost.mixin;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.FastNoise;

@Mixin(ImprovedNoise.class)
public abstract class ImprovedNoiseMixin implements FastNoise.Access {
    @Shadow
    @Final
    private byte[] p;
    @Unique
    private int[] unium$perm;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void unium$buildPerm(RandomSource random, CallbackInfo ci) {
        int[] perm = new int[512];
        for (int i = 0; i < 256; i++) {
            int v = (this.p[i] & 255) | ((this.p[(i + 1) & 255] & 15) << 8);
            perm[i] = v;
            perm[i + 256] = v;
        }
        this.unium$perm = perm;
    }

    @Override
    public int[] unium$perm() {
        return this.unium$perm;
    }
}
