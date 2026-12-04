package space.yuna.boost.mixin;

import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;
import space.yuna.boost.DensityMemo;
import space.yuna.boost.DensityPure;
import space.yuna.boost.NoiseShare;

@Mixin(NoiseChunk.class)
public abstract class NoiseChunkMemoMixin implements space.yuna.boost.SharedColumn.Host {
    @Shadow protected abstract DensityFunction wrap(DensityFunction f);
    @Shadow @org.spongepowered.asm.mixin.Final int firstNoiseX;
    @Shadow @org.spongepowered.asm.mixin.Final int firstNoiseZ;
    @Shadow @org.spongepowered.asm.mixin.Final int noiseSizeXZ;

    @Unique private double[] unium$store;
    @Unique private space.yuna.boost.DensityPure.Columns unium$columns;

    @Override
    public double[] unium$columnStore() {
        double[] s = this.unium$store;
        if (s == null) {
            space.yuna.boost.DensityPure.Columns c = this.unium$columns;
            if (c == null || c.flat() == 0) return null;
            int side = this.noiseSizeXZ + 1;
            s = new double[c.flat() * side * side];
            java.util.Arrays.fill(s, Double.NaN);
            this.unium$store = s;
        }
        return s;
    }

    @Override
    public Object unium$columnOwner() {
        return this.unium$columns;
    }

    @Override
    public int unium$columnX0() {
        return this.firstNoiseX;
    }

    @Override
    public int unium$columnZ0() {
        return this.firstNoiseZ;
    }

    @Override
    public int unium$columnSide() {
        return this.noiseSizeXZ + 1;
    }

    @Unique private IdentityHashMap<Object, Object> unium$memo;
    @Unique private NoiseRouter unium$routerIn;
    // After construction only climate mappings remain.
    @Unique private boolean unium$built;

    @Unique private IdentityHashMap<Object, Object> unium$pure;

    @Unique
    private DensityFunction.Visitor unium$memoVisitor(DensityFunction.Visitor v) {
        if (!DensityMemo.enabled) return v;

        if (this.unium$memo == null) {
            int hint = this.unium$built ? DensityMemo.climateSize : DensityMemo.routerSize;
            this.unium$memo = new IdentityHashMap<>(hint > 0 ? hint + (hint >> 2) + 16 : this.unium$pure != null ? 256 : 1024);
        }
        return DensityMemo.wrap(v, this.unium$memo, this.unium$pure);
    }

    @ModifyArg(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/NoiseRouter;mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/NoiseRouter;"))
    private DensityFunction.Visitor unium$memoRouter(DensityFunction.Visitor v) {
        return unium$memoVisitor(v);
    }

    @ModifyArg(method = {"<init>", "cachedClimateSampler"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/DensityFunction;mapAll(Lnet/minecraft/world/level/levelgen/DensityFunction$Visitor;)Lnet/minecraft/world/level/levelgen/DensityFunction;"))
    private DensityFunction.Visitor unium$memoFunction(DensityFunction.Visitor v) {
        return unium$memoVisitor(v);
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void unium$dropMemo(CallbackInfo ci) {
        if (this.unium$memo != null) DensityMemo.routerSize = this.unium$memo.size();
        this.unium$built = true;
        this.unium$memo = null;
        if (this.unium$columns != null) space.yuna.boost.SharedColumn.anchor(this);  
        this.unium$routerIn = null;
    }

    @Inject(method = "cachedClimateSampler", at = @At("RETURN"))
    private void unium$dropClimateMemo(NoiseRouter router, List<Climate.ParameterPoint> spawnTarget, CallbackInfoReturnable<Climate.Sampler> cir) {
        if (this.unium$memo != null) DensityMemo.climateSize = this.unium$memo.size();
        this.unium$memo = null;
        if (this.unium$columns != null) space.yuna.boost.SharedColumn.anchor(this); // Biome sampling uses bare positions.
        if (BoostStats.verify && DensityMemo.enabled && !(DensityPure.enabled && space.yuna.boost.DensityCompiler.ENABLED)) {
            DensityFunction.Visitor v = this::wrap;
            Climate.Sampler vanilla = new Climate.Sampler(router.temperature().mapAll(v), router.vegetation().mapAll(v),
                    router.continents().mapAll(v), router.erosion().mapAll(v), router.depth().mapAll(v), router.ridges().mapAll(v), spawnTarget);
            DensityMemo.verified(vanilla.equals(cir.getReturnValue()), "climate sampler");
        }
    }

    @ModifyVariable(method = "<init>", at = @At("STORE"), ordinal = 0)
    private NoiseRouter unium$routerIn(NoiseRouter in) {
        if (BoostStats.verify) this.unium$routerIn = in;
        if (DensityPure.enabled && DensityMemo.enabled && in != null && NoiseShare.foreignMixinsOk() && !DensityPure.PLAIN_MAPPING.get()[0]) {
            this.unium$pure = DensityPure.forRouter(in);
            this.unium$columns = DensityPure.columns(this.unium$pure);
            // Bind shared flat caches before local table initialization.

            if (this.unium$columns != null) space.yuna.boost.SharedColumn.anchor(this);
        }
        return in;
    }

    @ModifyVariable(method = "<init>", at = @At("STORE"), ordinal = 1)
    private NoiseRouter unium$routerOut(NoiseRouter out) {
        NoiseRouter in = this.unium$routerIn;
        if (BoostStats.verify && DensityMemo.enabled && in != null && !(DensityPure.enabled && space.yuna.boost.DensityCompiler.ENABLED)) {
            DensityMemo.verified(out.equals(in.mapAll(this::wrap)), "noise router");
        }
        return out;
    }
}
