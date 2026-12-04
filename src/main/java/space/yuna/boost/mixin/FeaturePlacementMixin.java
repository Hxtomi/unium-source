package space.yuna.boost.mixin;

import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.BoostStats;
import space.yuna.boost.Lod;
import space.yuna.boost.StructureLocks;

// Inspect merged fields after other ChunkGenerator mixins.
@Mixin(value = ChunkGenerator.class, priority = 3000)
public abstract class FeaturePlacementMixin {
    @Redirect(method = "applyBiomeDecoration", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/placement/PlacedFeature;placeWithBiomeCheck(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean unium$placeUnderModLock(PlacedFeature feature, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos) {
        if (!BoostStats.asyncFeatures) return unium$place(feature, level, generator, random, pos);
        // Structure pieces share this lock. Starts use separate locks by default.
        String[] namespaces = space.yuna.boost.FeatureLocks.forFeature(feature, level.registryAccess());
        if (namespaces.length == 0) {
            space.yuna.boost.FeatureLocks.unlockedPlacements.increment();
            space.yuna.boost.GenRegion.enter(level);
            try {
                return unium$place(feature, level, generator, random, pos);
            } finally {
                space.yuna.boost.GenRegion.exit();
            }
        }
        space.yuna.boost.FeatureLocks.lockedPlacements.increment();
        ReentrantLock[] locks = new ReentrantLock[namespaces.length];
        int held = 0;
        try {
            for (; held < namespaces.length; held++) {
                locks[held] = StructureLocks.forNamespace(namespaces[held]);
                long t0 = System.nanoTime();
                space.yuna.boost.StructureLocks.acquire(locks[held]);
                space.yuna.boost.FeatureLocks.waited(namespaces[held], System.nanoTime() - t0);
            }
            space.yuna.boost.GenRegion.enter(level);
            return unium$place(feature, level, generator, random, pos);
        } finally {
            space.yuna.boost.GenRegion.exit();
            for (int i = held - 1; i >= 0; i--) locks[i].unlock();
        }
    }

    @Unique
    private boolean unium$place(PlacedFeature feature, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos) {
        boolean placed = feature.placeWithBiomeCheck(level, generator, random, pos);
        if (placed && Lod.WOODLAND_PROBE && level instanceof WorldGenRegion region) {
            try {
                Lod.woodlandReturned(region, feature);
            } catch (RuntimeException ignored) {
                Lod.woodlandProbeFault();
            }
        }
        return placed;
    }
}
