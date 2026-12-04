package space.yuna.boost.mixin;

import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.AquiferFast;
import space.yuna.boost.CellDriver;

@Mixin(NoiseChunk.class)
public abstract class NoiseChunkDriverMixin implements CellDriver.Host {
    @Shadow @Final List<NoiseChunk.NoiseInterpolator> interpolators;
    @Shadow @Final private Aquifer aquifer;
    @Shadow @Final private NoiseChunk.BlockStateFiller blockStateRule;
    @Shadow @Final int cellWidth;
    @Shadow @Final int cellHeight;
    @Shadow private int cellStartBlockX;
    @Shadow int cellStartBlockY;
    @Shadow private int cellStartBlockZ;
    @Shadow int inCellX;
    @Shadow int inCellY;
    @Shadow int inCellZ;
    @Shadow long interpolationCounter;
    @Shadow int arrayIndex;
    @Shadow boolean interpolating;
    @Shadow boolean fillingCell;

    @Unique private long unium$stamp;
    @Unique private double unium$fy, unium$fx, unium$fz;
    @Unique private boolean unium$fastAquifer;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void unium$cacheFastAquifer(CallbackInfo ci) {
        this.unium$fastAquifer = AquiferFast.active();
    }

    @Redirect(method = {"lambda$new$0(Lnet/minecraft/world/level/levelgen/DensityFunction;Lnet/minecraft/world/level/levelgen/DensityFunction$FunctionContext;)Lnet/minecraft/world/level/block/state/BlockState;", "m_209215_"},
            require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/Aquifer;computeSubstance(Lnet/minecraft/world/level/levelgen/DensityFunction$FunctionContext;D)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState unium$fastAquiferCall(Aquifer aquifer, net.minecraft.world.level.levelgen.DensityFunction.FunctionContext ctx, double substance) {
        if (this.unium$fastAquifer && aquifer instanceof AquiferFast.Fast fast) {
            return fast.unium$computeSubstance(ctx, substance);
        }
        return aquifer.computeSubstance(ctx, substance);
    }

    @Redirect(method = "forIndex(I)Lnet/minecraft/world/level/levelgen/DensityFunction$FunctionContext;", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseChunk;forIndex(I)Lnet/minecraft/world/level/levelgen/NoiseChunk;"))
    private NoiseChunk unium$fastForIndex(NoiseChunk self, int index) {
        if (this.cellWidth == 4) {
            this.inCellZ = index & 3;
            this.inCellX = (index >> 2) & 3;
            this.inCellY = this.cellHeight - 1 - (index >> 4);
            this.arrayIndex = index;
            return self;
        }
        return self.forIndex(index);
    }

    @Override
    public boolean unium$fillInterpolatorCell(double[] values, double n000, double n100, double n010, double n110,
                                              double n001, double n101, double n011, double n111) {
        if (!this.interpolating) return false;
        int cw = this.cellWidth;
        int ch = this.cellHeight;
        int total = cw * cw * ch;
        if (cw <= 0 || ch <= 0 || values.length < total) return false;
        if (cw == 4) {
            double d00 = n100 - n000, d10 = n110 - n010, d01 = n101 - n001, d11 = n111 - n011;
            double x00_0 = n000 + 0.0D * d00, x00_1 = n000 + 0.25D * d00, x00_2 = n000 + 0.5D * d00, x00_3 = n000 + 0.75D * d00;
            double x10_0 = n010 + 0.0D * d10, x10_1 = n010 + 0.25D * d10, x10_2 = n010 + 0.5D * d10, x10_3 = n010 + 0.75D * d10;
            double x01_0 = n001 + 0.0D * d01, x01_1 = n001 + 0.25D * d01, x01_2 = n001 + 0.5D * d01, x01_3 = n001 + 0.75D * d01;
            double x11_0 = n011 + 0.0D * d11, x11_1 = n011 + 0.25D * d11, x11_2 = n011 + 0.5D * d11, x11_3 = n011 + 0.75D * d11;
            double y0d0 = x10_0 - x00_0, y0d1 = x10_1 - x00_1, y0d2 = x10_2 - x00_2, y0d3 = x10_3 - x00_3;
            double y1d0 = x11_0 - x01_0, y1d1 = x11_1 - x01_1, y1d2 = x11_2 - x01_2, y1d3 = x11_3 - x01_3;
            double chD = (double) ch;
            int idx = 0;
            for (int iy = ch - 1; iy >= 0; --iy) {
                double fy = (double) iy / chD;
                double a, b, dz;
                a = x00_0 + fy * y0d0; b = x01_0 + fy * y1d0; dz = b - a;
                values[idx] = a + 0.0D * dz; values[idx + 1] = a + 0.25D * dz; values[idx + 2] = a + 0.5D * dz; values[idx + 3] = a + 0.75D * dz;
                a = x00_1 + fy * y0d1; b = x01_1 + fy * y1d1; dz = b - a;
                values[idx + 4] = a + 0.0D * dz; values[idx + 5] = a + 0.25D * dz; values[idx + 6] = a + 0.5D * dz; values[idx + 7] = a + 0.75D * dz;
                a = x00_2 + fy * y0d2; b = x01_2 + fy * y1d2; dz = b - a;
                values[idx + 8] = a + 0.0D * dz; values[idx + 9] = a + 0.25D * dz; values[idx + 10] = a + 0.5D * dz; values[idx + 11] = a + 0.75D * dz;
                a = x00_3 + fy * y0d3; b = x01_3 + fy * y1d3; dz = b - a;
                values[idx + 12] = a + 0.0D * dz; values[idx + 13] = a + 0.25D * dz; values[idx + 14] = a + 0.5D * dz; values[idx + 15] = a + 0.75D * dz;
                idx += 16;
            }
        } else {
            double cwD = (double) cw;
            double chD = (double) ch;
            double[] fx = new double[cw];
            double[] x00 = new double[cw], y0d = new double[cw], x01 = new double[cw], y1d = new double[cw];
            double d00 = n100 - n000, d10 = n110 - n010, d01 = n101 - n001, d11 = n111 - n011;
            for (int ix = 0; ix < cw; ++ix) {
                double f = (double) ix / cwD;
                fx[ix] = f;
                double v00 = n000 + f * d00;
                double v10 = n010 + f * d10;
                double v01 = n001 + f * d01;
                double v11 = n011 + f * d11;
                x00[ix] = v00;
                y0d[ix] = v10 - v00;
                x01[ix] = v01;
                y1d[ix] = v11 - v01;
            }
            int idx = 0;
            for (int iy = ch - 1; iy >= 0; --iy) {
                double fy = (double) iy / chD;
                for (int ix = 0; ix < cw; ++ix) {
                    double a = x00[ix] + fy * y0d[ix];
                    double b = x01[ix] + fy * y1d[ix];
                    double dz = b - a;
                    for (int iz = 0; iz < cw; ++iz) {
                        values[idx++] = a + fx[iz] * dz;
                    }
                }
            }
        }
        this.inCellY = 0;
        this.inCellX = cw - 1;
        this.inCellZ = cw - 1;
        this.arrayIndex = total;
        return true;
    }

    @Override
    public long unium$lazyStamp() {
        return this.unium$stamp;
    }

    @Override
    public double unium$fy() {
        return this.unium$fy;
    }

    @Override
    public double unium$fx() {
        return this.unium$fx;
    }

    @Override
    public double unium$fz() {
        return this.unium$fz;
    }

    @Override
    public boolean unium$isFillingCell() {
        return this.interpolating && this.fillingCell;
    }

    @Override
    public int unium$fillYXKey() {
        return (this.inCellY << 16) | (this.inCellX & 0xFFFF);
    }

    @Override
    public double unium$fillDx() {
        return this.cellWidth == 4 ? (double) this.inCellX * 0.25D : (double) this.inCellX / (double) this.cellWidth;
    }

    @Override
    public double unium$fillDy() {
        return this.cellHeight == 8 ? (double) this.inCellY * 0.125D : (double) this.inCellY / (double) this.cellHeight;
    }

    @Override
    public double unium$fillDz() {
        return this.cellWidth == 4 ? (double) this.inCellZ * 0.25D : (double) this.inCellZ / (double) this.cellWidth;
    }

    @Override
    public void unium$drive(ChunkAccess chunk, int cellMinY, int cellCountY, BlockState defaultBlock, Heightmap oceanFloor, Heightmap worldSurface) {
        NoiseChunk self = (NoiseChunk) (Object) this;
        ChunkPos chunkPos = chunk.getPos();
        int minX = chunkPos.getMinBlockX();
        int minZ = chunkPos.getMinBlockZ();
        Aquifer aquifer = this.aquifer;
        NoiseChunk.BlockStateFiller rule = this.blockStateRule;
        CellDriver.SkyFlag sky = (CellDriver.SkyFlag) this;
        BlockState air = Blocks.AIR.defaultBlockState();
        boolean voidTerrain = SharedConstants.debugVoidTerrain(chunkPos);
        self.initializeForFirstCellX();
        for (NoiseChunk.NoiseInterpolator interp : this.interpolators) ((CellDriver.Lazy) interp).unium$bind(this);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int cw = this.cellWidth;
        int ch = this.cellHeight;
        int cells = 16 / cw;
        long blocksPerCell = (long) cw * cw * ch;
        double lastXZ = (double) (cw - 1) / (double) cw;
        long skipped = 0;
        try {
            for (int cx = 0; cx < cells; ++cx) {
                self.advanceCellX(cx);
                for (int cz = 0; cz < cells; ++cz) {
                    int sectionIndex = chunk.getSectionsCount() - 1;
                    LevelChunkSection section = chunk.getSection(sectionIndex);
                    for (int cy = cellCountY - 1; cy >= 0; --cy) {
                        self.selectCellYZ(cy, cz);
                        if (sky.unium$skyCell()) {
                            // Restore the state expected after vanilla's cell walk.
                            this.interpolationCounter += blocksPerCell;
                            this.inCellY = (cellMinY + cy) * ch - this.cellStartBlockY;
                            this.inCellX = minX + cx * cw + cw - 1 - this.cellStartBlockX;
                            this.inCellZ = minZ + cz * cw + cw - 1 - this.cellStartBlockZ;
                            this.unium$fy = 0.0 / (double) ch;
                            this.unium$fx = lastXZ;
                            this.unium$fz = lastXZ;
                            ++this.unium$stamp;
                            ++skipped;
                            continue;
                        }
                        for (int iy = ch - 1; iy >= 0; --iy) {
                            int y = (cellMinY + cy) * ch + iy;
                            int ly = y & 15;
                            int index = chunk.getSectionIndex(y);
                            if (sectionIndex != index) {
                                sectionIndex = index;
                                section = chunk.getSection(index);
                            }
                            this.unium$fy = (double) iy / (double) ch;
                            this.inCellY = y - this.cellStartBlockY;
                            for (int ix = 0; ix < cw; ++ix) {
                                int x = minX + cx * cw + ix;
                                int lx = x & 15;
                                this.unium$fx = (double) ix / (double) cw;
                                this.inCellX = x - this.cellStartBlockX;
                                for (int iz = 0; iz < cw; ++iz) {
                                    int z = minZ + cz * cw + iz;
                                    int lz = z & 15;
                                    this.unium$fz = (double) iz / (double) cw;
                                    this.inCellZ = z - this.cellStartBlockZ;
                                    ++this.interpolationCounter;
                                    ++this.unium$stamp;
                                    BlockState state = rule.calculate(self);
                                    if (state == null) state = defaultBlock;
                                    if (state != air && !voidTerrain) {
                                        section.setBlockState(lx, ly, lz, state, false);
                                        oceanFloor.update(lx, y, lz, state);
                                        worldSurface.update(lx, y, lz, state);
                                        if (aquifer.shouldScheduleFluidUpdate() && !state.getFluidState().isEmpty()) {
                                            pos.set(x, y, z);
                                            chunk.markPosForPostprocessing(pos);
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                self.swapSlices();
            }
            self.stopInterpolation();
        } finally {
            this.unium$stamp = 0;
            CellDriver.skyCellsSkipped.add(skipped);
        }
        CellDriver.chunks.increment();
    }
}
