package space.yuna.boost.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import org.apache.commons.lang3.mutable.MutableDouble;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import space.yuna.boost.AquiferFast;

@Mixin(Aquifer.NoiseBasedAquifer.class)
public abstract class NoiseBasedAquiferMixin implements AquiferFast.Fast {
    @Unique private static final double UNIUM_FLOWING_SIMILARITY = 1.0D - (double) (144 - 100) / 25.0D;

    @Shadow @Final private PositionalRandomFactory positionalRandomFactory;
    @Shadow @Final protected Aquifer.FluidStatus[] aquiferCache;
    @Shadow @Final protected long[] aquiferLocationCache;
    @Shadow @Final private Aquifer.FluidPicker globalFluidPicker;
    @Shadow protected boolean shouldScheduleFluidUpdate;

    @Shadow
    protected abstract int getIndex(int gx, int gy, int gz);

    @Shadow
    protected abstract Aquifer.FluidStatus getAquiferStatus(long packedPos);

    @Shadow
    protected abstract double calculatePressure(DensityFunction.FunctionContext ctx, MutableDouble barrier,
                                                Aquifer.FluidStatus first, Aquifer.FluidStatus second);

    @Unique private final MutableDouble unium$barrier = new MutableDouble();
    @Unique private int unium$lastGx = Integer.MIN_VALUE;
    @Unique private int unium$lastGy = Integer.MIN_VALUE;
    @Unique private int unium$lastGz = Integer.MIN_VALUE;
    @Unique private final int[] unium$cx = new int[12];
    @Unique private final int[] unium$cy = new int[12];
    @Unique private final int[] unium$cz = new int[12];
    @Unique private final long[] unium$pos = new long[12];
    @Unique private final int[] unium$idx = new int[12];

    @Override
    public BlockState unium$computeSubstance(DensityFunction.FunctionContext ctx, double substance) {
        if (substance > 0.0D) {
            this.shouldScheduleFluidUpdate = false;
            return null;
        }
        int x = ctx.blockX();
        int y = ctx.blockY();
        int z = ctx.blockZ();
        Aquifer.FluidStatus global = this.globalFluidPicker.computeFluid(x, y, z);
        if (global.at(y).is(Blocks.LAVA)) {
            this.shouldScheduleFluidUpdate = false;
            return Blocks.LAVA.defaultBlockState();
        }

        int gx = (x - 5) >> 4;
        int gy = Math.floorDiv(y + 1, 12);
        int gz = (z - 5) >> 4;

        int[] cx = this.unium$cx;
        int[] cy = this.unium$cy;
        int[] cz = this.unium$cz;
        long[] pos = this.unium$pos;
        int[] idx = this.unium$idx;

        if (gx != this.unium$lastGx || gy != this.unium$lastGy || gz != this.unium$lastGz) {
            this.unium$lastGx = gx;
            this.unium$lastGy = gy;
            this.unium$lastGz = gz;
            long[] locCache = this.aquiferLocationCache;
            int n = 0;
            for (int ix = 0; ix <= 1; ++ix) {
                int l3 = gx + ix;
                for (int iy = -1; iy <= 1; ++iy) {
                    int i4 = gy + iy;
                    for (int iz = 0; iz <= 1; ++iz) {
                        int j4 = gz + iz;
                        int k4 = this.getIndex(l3, i4, j4);
                        long p = locCache[k4];
                        if (p == Long.MAX_VALUE) {
                            RandomSource rnd = this.positionalRandomFactory.at(l3, i4, j4);
                            int px = l3 * 16 + rnd.nextInt(10);
                            int py = i4 * 12 + rnd.nextInt(9);
                            int pz = j4 * 16 + rnd.nextInt(10);
                            p = BlockPos.asLong(px, py, pz);
                            locCache[k4] = p;
                            cx[n] = px;
                            cy[n] = py;
                            cz[n] = pz;
                        } else {
                            cx[n] = BlockPos.getX(p);
                            cy[n] = BlockPos.getY(p);
                            cz[n] = BlockPos.getZ(p);
                        }
                        pos[n] = p;
                        idx[n] = k4;
                        ++n;
                    }
                }
            }
        }

        int d1 = Integer.MAX_VALUE;
        int d2 = Integer.MAX_VALUE;
        int d3 = Integer.MAX_VALUE;
        int n1 = 0;
        int n2 = 0;
        int n3 = 0;

        for (int n = 0; n < 12; ++n) {
            int dx = cx[n] - x;
            int dy = cy[n] - y;
            int dz = cz[n] - z;
            int dist = dx * dx + dy * dy + dz * dz;
            if (d1 >= dist) {
                n3 = n2;
                n2 = n1;
                n1 = n;
                d3 = d2;
                d2 = d1;
                d1 = dist;
            } else if (d2 >= dist) {
                n3 = n2;
                n2 = n;
                d3 = d2;
                d2 = dist;
            } else if (d3 >= dist) {
                n3 = n;
                d3 = dist;
            }
        }

        Aquifer.FluidStatus[] cache = this.aquiferCache;
        Aquifer.FluidStatus s1 = cache[idx[n1]];
        if (s1 == null) s1 = this.getAquiferStatus(pos[n1]);

        double sim12 = 1.0D - (double) (d2 - d1) / 25.0D;
        BlockState state = s1.at(y);
        if (sim12 <= 0.0D) {
            this.shouldScheduleFluidUpdate = sim12 >= UNIUM_FLOWING_SIMILARITY;
            return state;
        }
        if (state.is(Blocks.WATER) && this.globalFluidPicker.computeFluid(x, y - 1, z).at(y - 1).is(Blocks.LAVA)) {
            this.shouldScheduleFluidUpdate = true;
            return state;
        }

        MutableDouble barrier = this.unium$barrier;
        barrier.setValue(Double.NaN);

        Aquifer.FluidStatus s2 = cache[idx[n2]];
        if (s2 == null) s2 = this.getAquiferStatus(pos[n2]);
        double p12 = sim12 * this.calculatePressure(ctx, barrier, s1, s2);
        if (substance + p12 > 0.0D) {
            this.shouldScheduleFluidUpdate = false;
            return null;
        }

        Aquifer.FluidStatus s3 = cache[idx[n3]];
        if (s3 == null) s3 = this.getAquiferStatus(pos[n3]);
        double sim13 = 1.0D - (double) (d3 - d1) / 25.0D;
        if (sim13 > 0.0D) {
            double p13 = sim12 * sim13 * this.calculatePressure(ctx, barrier, s1, s3);
            if (substance + p13 > 0.0D) {
                this.shouldScheduleFluidUpdate = false;
                return null;
            }
        }

        double sim23 = 1.0D - (double) (d3 - d2) / 25.0D;
        if (sim23 > 0.0D) {
            double p23 = sim12 * sim23 * this.calculatePressure(ctx, barrier, s2, s3);
            if (substance + p23 > 0.0D) {
                this.shouldScheduleFluidUpdate = false;
                return null;
            }
        }

        this.shouldScheduleFluidUpdate = true;
        return state;
    }
}
