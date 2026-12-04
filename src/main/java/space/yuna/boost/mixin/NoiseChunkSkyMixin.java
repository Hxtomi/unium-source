package space.yuna.boost.mixin;

import java.util.List;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;
import space.yuna.boost.CellBounds;
import space.yuna.boost.CellDriver;
import space.yuna.boost.NoiseShare;
import space.yuna.boost.SkyCells;

// A density bound alone does not prove the absence of aquifer fluid.
@Mixin(NoiseChunk.class)
public abstract class NoiseChunkSkyMixin implements CellDriver.SkyFlag {
    @Shadow @Final List<?> cellCaches;
    @Shadow @Final private Aquifer aquifer;
    @Shadow @Final private NoiseChunk.BlockStateFiller blockStateRule;
    @Shadow @Final private Blender blender;
    @Shadow private int cellStartBlockX;
    @Shadow int cellStartBlockY;
    @Shadow private int cellStartBlockZ;
    @Shadow @Final int cellWidth;
    @Shadow @Final int cellHeight;
    @Shadow @Final private DensityFunctions.BeardifierOrMarker beardifier;
    @Shadow int inCellX;
    @Shadow int inCellY;
    @Shadow int inCellZ;
    @Shadow int arrayIndex;

    @Unique private int unium$eligible;
    @Unique private boolean unium$sky;
    @Unique private CellBounds.Node unium$plan;
    @Unique private CellBounds.Cell unium$cell;
    // Zero waits for the fill. One marks proven sky. Two marks a failed aquifer check.
    @Unique private int unium$early;
    // Zero is unchecked. One enables the zero-beardifier shortcut. Minus one disables it.
    @Unique private int unium$beard;
    @Unique private DensityFunction unium$beardFiller;
    @Unique private DensityFunction unium$beardFree;

    @Override
    public boolean unium$skyCell() {
        return this.unium$sky;
    }

    @Unique
    private boolean unium$findZeroBeard() {
        if (this.unium$beard == 0) {
            this.unium$beard = -1;
            if (CellDriver.beardSkip() && this.beardifier instanceof Beardifier && NoiseShare.beardifierZero(this.beardifier)) {
                for (Object cache : this.cellCaches) {
                    DensityFunction f = ((CacheAllInCellAccessor) cache).unium$filler();
                    if (f instanceof DensityFunctions.Ap2 ap && ap.type() == DensityFunctions.TwoArgumentSimpleFunction.Type.ADD && ap.argument2() == this.beardifier) {
                        this.unium$beardFiller = f;
                        this.unium$beardFree = ap.argument1();
                        this.unium$beard = 1;
                        break;
                    }
                }
            }
        }
        return this.unium$beard > 0;
    }

    @Unique
    private boolean unium$isEligible() {
        if (this.unium$eligible == 0) {
            boolean ok = SkyCells.eligible(this.cellCaches, this.aquifer, this.blockStateRule);
            if (ok && CellBounds.enabled) {
                this.unium$plan = CellBounds.plan(((CacheAllInCellAccessor) this.cellCaches.get(0)).unium$filler(), this.blender == Blender.empty());
                this.unium$cell = new CellBounds.Cell();
            }
            this.unium$eligible = ok ? 1 : -1;
        }
        return this.unium$eligible > 0;
    }

    @Redirect(method = "selectCellYZ", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/DensityFunction;fillArray([DLnet/minecraft/world/level/levelgen/DensityFunction$ContextProvider;)V"))
    private void unium$fillUnlessSky(DensityFunction filler, double[] values, DensityFunction.ContextProvider provider) {
        this.unium$early = 0;
        if (unium$isEligible() && this.unium$plan != null) {
            CellBounds.Cell c = this.unium$cell;
            c.y0 = this.cellStartBlockY;
            c.height = this.cellHeight;
            if (CellBounds.atMostZero(this.unium$plan, c)) {
                SkyCells.cells.increment();
                if (SkyCells.aquiferAndLavaAir(this.aquifer, this.cellStartBlockX, this.cellStartBlockY, this.cellStartBlockZ, this.cellWidth, this.cellHeight)) {
                    this.unium$early = 1;
                    if (!BoostStats.verify) {
                        CellBounds.fillsSkipped.increment();
                        return;
                    }
                } else {
                    this.unium$early = 2;
                }
            }
        }
        if (unium$findZeroBeard() && filler == this.unium$beardFiller) {
            // Preserve vanilla's ADD evaluation order.
            this.unium$beardFree.fillArray(values, provider);
            for (int i = 0; i < values.length; i++) values[i] += 0.0;
            // Restore the state left by the beardifier's cell walk.
            this.arrayIndex = values.length;
            this.inCellY = 0;
            this.inCellX = this.cellWidth - 1;
            this.inCellZ = this.cellWidth - 1;
            CellDriver.beardCells.increment();
        } else {
            filler.fillArray(values, provider);
        }
        if (this.unium$early != 0 && BoostStats.verify) {
            boolean ok = true;
            for (double d : values) if (d > 0.0) ok = false;
            CellBounds.verified(ok);
        }
    }

    @Inject(method = "selectCellYZ", at = @At("RETURN"))
    private void unium$proveCell(int cellY, int cellZ, CallbackInfo ci) {
        int early = this.unium$early;
        this.unium$early = 0;
        if (early != 0) {
            this.unium$sky = early == 1;
            return;
        }
        this.unium$sky = unium$isEligible() && SkyCells.provablyAir(this.cellCaches.get(0), this.aquifer,
                this.cellStartBlockX, this.cellStartBlockY, this.cellStartBlockZ, this.cellWidth, this.cellHeight);
    }

    @Inject(method = {"advanceCellX", "initializeForFirstCellX", "stopInterpolation"}, at = @At("HEAD"))
    private void unium$leaveCell(CallbackInfo ci) {
        this.unium$sky = false;
    }

    @Inject(method = "getInterpolatedState", at = @At("HEAD"), cancellable = true)
    private void unium$skyIsAir(CallbackInfoReturnable<BlockState> cir) {
        if (this.unium$sky) cir.setReturnValue(Blocks.AIR.defaultBlockState());
    }
}
