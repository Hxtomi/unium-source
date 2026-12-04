package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

public final class FastNoise {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    static final boolean REQUESTED = !"false".equals(System.getProperty("unium.fastNoise"));
    /* Check after ImprovedNoise has been loaded and transformed. */
    private static final boolean ENABLED = REQUESTED && foreignMixinsOk();
    private static final boolean PERLIN_ENABLED = ENABLED && perlinForeignMixinsOk();
    private static final boolean VERIFY = BoostStats.verify;
    public static final LongAdder verifyEqual = new LongAdder();
    public static final LongAdder verifyDifferent = new LongAdder();

    /* SimplexNoise gradients in x, y, z, padding order. */
    private static final double[] G = {
            1, 1, 0, 0, -1, 1, 0, 0, 1, -1, 0, 0, -1, -1, 0, 0,
            1, 0, 1, 0, -1, 0, 1, 0, 1, 0, -1, 0, -1, 0, -1, 0,
            0, 1, 1, 0, 0, -1, 1, 0, 0, 1, -1, 0, 0, -1, -1, 0,
            1, 1, 0, 0, 0, -1, 1, 0, -1, 1, 0, 0, 0, -1, -1, 0};

    private FastNoise() {
    }

    /* Low byte stores perm[i]. The upper nibble stores perm[(i + 1) & 255] & 15. */
    public interface Access {
        int[] unium$perm();
    }

    public static boolean perlinEnabled() {
        return PERLIN_ENABLED;
    }

    private static boolean foreignMixinsOk() {
        try {
            ClassInfo info = ClassInfo.fromCache("net/minecraft/world/level/levelgen/synth/ImprovedNoise");
            if (info == null) return true;
            for (IMixinInfo mixin : info.getAppliedMixins()) {
                if (mixin.getClassName().startsWith("space.yuna.boost.")) continue;
                ClassInfo mi = ClassInfo.forName(mixin.getClassName().replace('.', '/'));
                if (mi != null && mi.isInterface()) continue;
                MixinFacts.fastNoiseBlockedBy = mixin.getClassName();
                LOGGER.warn("Unium: fast noise off, {} changes ImprovedNoise", mixin.getClassName());
                return false;
            }
            return true;
        } catch (Throwable t) {
            MixinFacts.fastNoiseBlockedBy = "mixin info unavailable";
            return false;
        }
    }

    private static boolean perlinForeignMixinsOk() {
        try {
            ClassInfo info = ClassInfo.fromCache("net/minecraft/world/level/levelgen/synth/PerlinNoise");
            if (info == null) return true;
            for (IMixinInfo mixin : info.getAppliedMixins()) {
                if (mixin.getClassName().startsWith("space.yuna.boost.")) continue;
                ClassInfo mi = ClassInfo.forName(mixin.getClassName().replace('.', '/'));
                if (mi != null && mi.isInterface()) continue;
                LOGGER.info("Unium: fast Perlin octave loop off, {} changes PerlinNoise", mixin.getClassName());
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static double wrap(double v) {
        return v >= -16777216.0D && v < 16777216.0D ? v
                : net.minecraft.world.level.levelgen.synth.PerlinNoise.wrap(v);
    }

    public static double noise(ImprovedNoise noise, double x, double y, double z, double yScale, double yMax) {
        if (!ENABLED) return noise.noise(x, y, z, yScale, yMax);
        double r = yScale == 0.0D ? sampleNoYScale(noise, x, y, z) : sample(noise, x, y, z, yScale, yMax);
        if (VERIFY) verify(noise, x, y, z, yScale, yMax, r);
        return r;
    }

    public static double noiseNoYScale(ImprovedNoise noise, double x, double y, double z) {
        if (!ENABLED) return noise.noise(x, y, z, 0.0D, 0.0D);
        double r = sampleNoYScale(noise, x, y, z);
        if (VERIFY) verify(noise, x, y, z, 0.0D, 0.0D, r);
        return r;
    }

    private static void verify(ImprovedNoise noise, double x, double y, double z, double yScale, double yMax, double r) {
        double v = noise.noise(x, y, z, yScale, yMax);
        if (Double.doubleToRawLongBits(v) == Double.doubleToRawLongBits(r)) verifyEqual.increment();
        else {
            verifyDifferent.increment();
            LOGGER.error("Unium verify: fast noise {} differs from vanilla {} at {} {} {} {} {}", r, v, x, y, z, yScale, yMax);
        }
    }

    private static double sampleNoYScale(ImprovedNoise noise, double x, double y, double z) {
        double d0 = x + noise.xo, d1 = y + noise.yo, d2 = z + noise.zo;
        int i = (int) d0;
        if (d0 < (double) i) i--;
        int j = (int) d1;
        if (d1 < (double) j) j--;
        int k = (int) d2;
        if (d2 < (double) k) k--;
        double dx = d0 - (double) i, dy = d1 - (double) j, dz = d2 - (double) k;
        final int[] p = ((Access) (Object) noise).unium$perm();
        final double[] g = G;
        int ii = i & 255, jj = j & 255, kk = k & 255;
        int a = p[ii] & 255, b = p[ii + 1] & 255;
        int aa = p[a + jj] & 255, ab = p[a + jj + 1] & 255;
        int ba = p[b + jj] & 255, bb = p[b + jj + 1] & 255;
        double dx1 = dx - 1.0D, dy1 = dy - 1.0D, dz1 = dz - 1.0D;
        int g00 = p[aa + kk], g10 = p[ba + kk];
        int g01 = p[ab + kk], g11 = p[bb + kk];
        int h;
        h = (g00 & 15) << 2;
        double v0 = g[h] * dx + g[h + 1] * dy + g[h + 2] * dz;
        h = (g10 & 15) << 2;
        double v1 = g[h] * dx1 + g[h + 1] * dy + g[h + 2] * dz;
        h = (g01 & 15) << 2;
        double v2 = g[h] * dx + g[h + 1] * dy1 + g[h + 2] * dz;
        h = (g11 & 15) << 2;
        double v3 = g[h] * dx1 + g[h + 1] * dy1 + g[h + 2] * dz;
        h = (g00 >>> 6) & 60;
        double v4 = g[h] * dx + g[h + 1] * dy + g[h + 2] * dz1;
        h = (g10 >>> 6) & 60;
        double v5 = g[h] * dx1 + g[h + 1] * dy + g[h + 2] * dz1;
        h = (g01 >>> 6) & 60;
        double v6 = g[h] * dx + g[h + 1] * dy1 + g[h + 2] * dz1;
        h = (g11 >>> 6) & 60;
        double v7 = g[h] * dx1 + g[h + 1] * dy1 + g[h + 2] * dz1;
        double sx = dx * dx * dx * (dx * (dx * 6.0D - 15.0D) + 10.0D);
        double sy = dy * dy * dy * (dy * (dy * 6.0D - 15.0D) + 10.0D);
        double sz = dz * dz * dz * (dz * (dz * 6.0D - 15.0D) + 10.0D);
        double x00 = v0 + sx * (v1 - v0), x10 = v2 + sx * (v3 - v2), x01 = v4 + sx * (v5 - v4), x11 = v6 + sx * (v7 - v6);
        double y0 = x00 + sy * (x10 - x00), y1 = x01 + sy * (x11 - x01);
        return y0 + sz * (y1 - y0);
    }

    private static double sample(ImprovedNoise noise, double x, double y, double z, double yScale, double yMax) {
        double d0 = x + noise.xo, d1 = y + noise.yo, d2 = z + noise.zo;
        int i = (int) d0;
        if (d0 < (double) i) i--;
        int j = (int) d1;
        if (d1 < (double) j) j--;
        int k = (int) d2;
        if (d2 < (double) k) k--;
        double dx = d0 - (double) i, dyOrig = d1 - (double) j, dz = d2 - (double) k;
        double limit = yMax >= 0.0D && yMax < dyOrig ? yMax : dyOrig;
        double q = limit / yScale + (double) 1.0E-7F;
        int f = (int) q;
        if (q < (double) f) f--;
        double dy = dyOrig - (double) f * yScale;
        final int[] p = ((Access) (Object) noise).unium$perm();
        final double[] g = G;
        int ii = i & 255, jj = j & 255, kk = k & 255;
        int a = p[ii] & 255, b = p[ii + 1] & 255;
        int aa = p[a + jj] & 255, ab = p[a + jj + 1] & 255;
        int ba = p[b + jj] & 255, bb = p[b + jj + 1] & 255;
        double dx1 = dx - 1.0D, dy1 = dy - 1.0D, dz1 = dz - 1.0D;
        int g00 = p[aa + kk], g10 = p[ba + kk];
        int g01 = p[ab + kk], g11 = p[bb + kk];
        int h;
        h = (g00 & 15) << 2;
        double v0 = g[h] * dx + g[h + 1] * dy + g[h + 2] * dz;
        h = (g10 & 15) << 2;
        double v1 = g[h] * dx1 + g[h + 1] * dy + g[h + 2] * dz;
        h = (g01 & 15) << 2;
        double v2 = g[h] * dx + g[h + 1] * dy1 + g[h + 2] * dz;
        h = (g11 & 15) << 2;
        double v3 = g[h] * dx1 + g[h + 1] * dy1 + g[h + 2] * dz;
        h = (g00 >>> 6) & 60;
        double v4 = g[h] * dx + g[h + 1] * dy + g[h + 2] * dz1;
        h = (g10 >>> 6) & 60;
        double v5 = g[h] * dx1 + g[h + 1] * dy + g[h + 2] * dz1;
        h = (g01 >>> 6) & 60;
        double v6 = g[h] * dx + g[h + 1] * dy1 + g[h + 2] * dz1;
        h = (g11 >>> 6) & 60;
        double v7 = g[h] * dx1 + g[h + 1] * dy1 + g[h + 2] * dz1;
        double sx = dx * dx * dx * (dx * (dx * 6.0D - 15.0D) + 10.0D);
        double sy = dyOrig * dyOrig * dyOrig * (dyOrig * (dyOrig * 6.0D - 15.0D) + 10.0D);
        double sz = dz * dz * dz * (dz * (dz * 6.0D - 15.0D) + 10.0D);
        // Keep the nested lerp order of Mth.lerp3.
        double x00 = v0 + sx * (v1 - v0), x10 = v2 + sx * (v3 - v2), x01 = v4 + sx * (v5 - v4), x11 = v6 + sx * (v7 - v6);
        double y0 = x00 + sy * (x10 - x00), y1 = x01 + sy * (x11 - x01);
        return y0 + sz * (y1 - y0);
    }

    public static String summary() {
        return "fast noise " + (ENABLED ? "on" : "off" + (MixinFacts.fastNoiseBlockedBy != null ? " (" + MixinFacts.fastNoiseBlockedBy + ")" : ""))
                + (verifyEqual.sum() + verifyDifferent.sum() > 0 ? " (verify " + verifyEqual.sum() + " equal / " + verifyDifferent.sum() + " different)" : "");
    }
}
