package space.yuna.boost.mixin;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import net.minecraft.core.Holder;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import space.yuna.boost.BoostStats;
import space.yuna.boost.CellDriver;
import space.yuna.boost.ColumnCache;
import space.yuna.boost.NoiseShare;
import space.yuna.boost.PriorityPool;

@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseBasedChunkGeneratorMixin {
    @Shadow @Final private Holder<NoiseGeneratorSettings> settings;

    @Shadow
    private NoiseChunk createNoiseChunk(ChunkAccess chunk, StructureManager structures, Blender blender, RandomState random) {
        throw new AssertionError();
    }

    @Inject(method = "doFill", at = @At("HEAD"), cancellable = true, require = 0)
    private void unium$driveCells(Blender blender, StructureManager structures, RandomState random, ChunkAccess chunk, int cellMinY, int cellCountY,
                                      CallbackInfoReturnable<ChunkAccess> cir) {
        if (!CellDriver.active() || ((Object) this).getClass() != NoiseBasedChunkGenerator.class || !CellDriver.router(random.router())) return;
        NoiseChunk noise = chunk.getOrCreateNoiseChunk(c -> this.createNoiseChunk(c, structures, blender, random));
        if (noise.getClass() != NoiseChunk.class) return;
        Heightmap oceanFloor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap worldSurface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        ((CellDriver.Host) noise).unium$drive(chunk, cellMinY, cellCountY, this.settings.value().defaultBlock(), oceanFloor, worldSurface);
        cir.setReturnValue(chunk);
    }

    @Inject(method = "applyCarvers", at = @At("RETURN"), require = 0)
    private void unium$releaseNoise(net.minecraft.server.level.WorldGenRegion region, long seed, RandomState random, net.minecraft.world.level.biome.BiomeManager biomes,
                                        StructureManager structures, ChunkAccess chunk, net.minecraft.world.level.levelgen.GenerationStep.Carving step,
                                        org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (space.yuna.boost.NoiseRelease.ENABLED && chunk instanceof net.minecraft.world.level.chunk.ProtoChunk
                && ((ChunkAccessNoiseAccessor) chunk).unium$noiseChunk() != null) {
            ((ChunkAccessNoiseAccessor) chunk).unium$setNoiseChunk(null);
            space.yuna.boost.NoiseRelease.released.increment();
        }
    }

    @Redirect(method = {"fillFromNoise", "createBiomes"}, require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/Util;backgroundExecutor()Ljava/util/concurrent/ExecutorService;"))
    private ExecutorService unium$prioritizedPool() {
        return PriorityPool.contextExecutor();
    }

    @Inject(method = "getBaseHeight", at = @At("HEAD"), cancellable = true, require = 0)
    private void unium$cachedHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random,
                                        CallbackInfoReturnable<Integer> cir) {
        if (!ColumnCache.enabled || ((Object) this).getClass() != NoiseBasedChunkGenerator.class) return;
        int v = ColumnCache.get(this, random, x, z, type.ordinal(), level.getMinBuildHeight(), level.getHeight());
        if (v == ColumnCache.MISS) return;
        if (BoostStats.verify) {
            ColumnCache.PENDING.set(new int[] {v});
            return;
        }
        cir.setReturnValue(v);
    }

    @Inject(method = "getBaseHeight", at = @At("RETURN"), require = 0)
    private void unium$storeHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random,
                                       CallbackInfoReturnable<Integer> cir) {
        if (!ColumnCache.enabled || ((Object) this).getClass() != NoiseBasedChunkGenerator.class) return;
        int[] pending = ColumnCache.PENDING.get();
        if (pending != null) {
            ColumnCache.PENDING.remove();
            ColumnCache.verify(pending[0], cir.getReturnValueI(), x, z, type.ordinal());
            return;
        }
        ColumnCache.put(this, random, x, z, type.ordinal(), level.getMinBuildHeight(), level.getHeight(), cir.getReturnValueI());
    }

    @Inject(method = "fillFromNoise", at = @At("RETURN"), cancellable = true, require = 0)
    private void unium$checkSharing(Executor executor, Blender blender, RandomState random, StructureManager structures, ChunkAccess chunk,
                                        CallbackInfoReturnable<CompletableFuture<ChunkAccess>> cir) {
        if (NoiseShare.CHECK_EVERY <= 0 || ((Object) this).getClass() != NoiseBasedChunkGenerator.class) return;
        NoiseBasedChunkGenerator self = (NoiseBasedChunkGenerator) (Object) this;
        cir.setReturnValue(cir.getReturnValue().thenApply(done -> {
            NoiseShare.check(self, blender, random, structures, done);
            return done;
        }));
    }
}
