package space.yuna.boost.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.NmtmsGuard;

// Keep check and record under the same lock.
@Mixin(ConfiguredFeature.class)
public abstract class ConfiguredFeatureGuardMixin {
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Redirect(method = "place", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/feature/Feature;place(Lnet/minecraft/world/level/levelgen/feature/configurations/FeatureConfiguration;Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean unium$guardFeature(Feature feature, FeatureConfiguration config, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos) {
        if (!NmtmsGuard.active || !NmtmsGuard.needsLock(feature)) return feature.place(config, level, generator, random, pos);
        NmtmsGuard.lock();
        try {
            return feature.place(config, level, generator, random, pos);
        } finally {
            NmtmsGuard.unlock();
        }
    }
}
