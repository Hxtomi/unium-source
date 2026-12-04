package space.yuna.boost.mixin;

import java.util.List;
import net.minecraft.server.level.ColumnPos;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.NoiseShare;

@Mixin(NoiseChunk.class)
public abstract class NoiseChunkShareMixin {
    @Shadow @Final int cellCountXZ;
    @Shadow @Final int cellCountY;
    @Shadow @Final private int firstCellX;
    @Shadow @Final private int firstCellZ;
    @Shadow @Final List<NoiseChunk.NoiseInterpolator> interpolators;
    @Shadow @Final int cellWidth;
    @Shadow @Final int cellHeight;
    @Shadow private int cellStartBlockX;
    @Shadow private int cellStartBlockZ;
    @Shadow int inCellX;
    @Shadow int inCellZ;
    @Shadow long arrayInterpolationCounter;
    @Shadow @Final private DensityFunction.ContextProvider sliceFillingContextProvider;

    @Unique private NoiseShare.Tables unium$tables;
    @Unique private boolean unium$corners, unium$surface;
    @Unique private int unium$pendingSurface = NoiseShare.MISS;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void unium$shareTables(int cellCountXZ, RandomState random, int x, int z, NoiseSettings settings, DensityFunctions.BeardifierOrMarker beardifier,
                                       NoiseGeneratorSettings generatorSettings, Aquifer.FluidPicker fluids, Blender blender, CallbackInfo ci) {
        if (blender != Blender.empty() || NoiseShare.off() || !(((Object) random) instanceof NoiseShare.Holder h) || !NoiseShare.foreignMixinsOk()) return;
        NoiseShare.Router r = h.unium$share();
        boolean noBeard = (!r.cornersNeedNoBeard && !r.surfaceNeedsNoBeard) || NoiseShare.beardifierZero(beardifier);
        this.unium$corners = r.corners && (!r.cornersNeedNoBeard || noBeard);
        this.unium$surface = r.surface && (!r.surfaceNeedsNoBeard || noBeard);
        if (this.unium$corners || this.unium$surface) {
            this.unium$tables = r.tables(settings.minY(), settings.height(), this.cellWidth, this.cellHeight);
        }
    }

    @Inject(method = "fillSlice", at = @At("HEAD"), cancellable = true)
    private void unium$sharedSlice(boolean first, int x, CallbackInfo ci) {
        NoiseShare.Tables t = this.unium$tables;
        int n = this.interpolators.size();
        if (t == null || !this.unium$corners || n == 0) return;
        ci.cancel();
        this.cellStartBlockX = x * this.cellWidth;
        this.inCellX = 0;
        int length = this.cellCountY + 1;
        // Height queries also reuse inner columns.
        boolean chunk = this.cellCountXZ == 16 / this.cellWidth && this.cellCountXZ > 1;
        boolean edgeX = x == this.firstCellX || x == this.firstCellX + this.cellCountXZ;
        for (int i = 0; i < this.cellCountXZ + 1; ++i) {
            int j = this.firstCellZ + i;
            this.cellStartBlockZ = j * this.cellWidth;
            this.inCellZ = 0;
            ++this.arrayInterpolationCounter;
            double[][] shared = t.corner(x, j, n, length);
            if (shared != null && !NoiseShare.VERIFY_ACTIVE) {
                for (int k = 0; k < n; k++) {
                    NoiseChunk.NoiseInterpolator interp = this.interpolators.get(k);
                    double[] target = (first ? ((NoiseInterpolatorSliceAccessor) interp).unium$slice0() : ((NoiseInterpolatorSliceAccessor) interp).unium$slice1())[i];
                    System.arraycopy(shared[k], 0, target, 0, length);
                }
                NoiseShare.cornerHits.increment();
                continue;
            }
            double[][] filled = shared == null && (!chunk || edgeX || i == 0 || i == this.cellCountXZ) && !NoiseShare.cornersPaused() ? new double[n][] : null;
            for (int k = 0; k < n; k++) {
                NoiseChunk.NoiseInterpolator interp = this.interpolators.get(k);
                double[] target = (first ? ((NoiseInterpolatorSliceAccessor) interp).unium$slice0() : ((NoiseInterpolatorSliceAccessor) interp).unium$slice1())[i];
                interp.fillArray(target, this.sliceFillingContextProvider);
                if (filled != null) filled[k] = target.clone();
                if (shared != null) {
                    boolean same = true;
                    for (int y = 0; y < length; y++) {
                        if (Double.doubleToRawLongBits(shared[k][y]) != Double.doubleToRawLongBits(target[y])) same = false;
                    }
                    NoiseShare.verified(same, "corner column " + x + "/" + j + " interpolator " + k);
                }
            }
            NoiseShare.cornerFills.increment();
            if (filled != null) t.putCorner(x, j, filled);
        }
        ++this.arrayInterpolationCounter;
    }

    @Inject(method = "computePreliminarySurfaceLevel", at = @At("HEAD"), cancellable = true)
    private void unium$sharedSurface(long packed, CallbackInfoReturnable<Integer> cir) {
        // Bare-position reads need this chunk's flat-cache table.
        if ((Object) this instanceof space.yuna.boost.SharedColumn.Host host && host.unium$columnOwner() != null) space.yuna.boost.SharedColumn.anchor(host);
        this.unium$pendingSurface = NoiseShare.MISS;
        NoiseShare.Tables t = this.unium$tables;
        if (t == null || !this.unium$surface) return;
        int v = t.surface(ColumnPos.getX(packed), ColumnPos.getZ(packed));
        if (v == NoiseShare.MISS) return;
        if (NoiseShare.VERIFY_ACTIVE) {
            this.unium$pendingSurface = v;
            return;
        }
        NoiseShare.surfaceHits.increment();
        cir.setReturnValue(v);
    }

    @Inject(method = "computePreliminarySurfaceLevel", at = @At("RETURN"))
    private void unium$storeSurface(long packed, CallbackInfoReturnable<Integer> cir) {
        NoiseShare.Tables t = this.unium$tables;
        if (t == null || !this.unium$surface) return;
        int pending = this.unium$pendingSurface;
        this.unium$pendingSurface = NoiseShare.MISS;
        if (pending != NoiseShare.MISS) {
            NoiseShare.verified(pending == cir.getReturnValueI(), "preliminary surface level");
            return;
        }
        NoiseShare.surfaceFills.increment();
        t.putSurface(ColumnPos.getX(packed), ColumnPos.getZ(packed), cir.getReturnValueI());
    }
}
