package space.yuna.boost.mixin;

import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.BiomeZoomGrid;

@Mixin(SurfaceSystem.class)
public abstract class SurfaceSystemBiomeMixin {
    private static final ThreadLocal<BiomeManager> unium$MANAGER = new ThreadLocal<>();

    @Inject(method = "buildSurface(Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/biome/BiomeManager;Lnet/minecraft/core/Registry;ZLnet/minecraft/world/level/levelgen/WorldGenerationContext;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/NoiseChunk;Lnet/minecraft/world/level/levelgen/SurfaceRules$RuleSource;)V",
            at = @At("HEAD"))
    private void unium$rememberManager(RandomState random, BiomeManager manager, Registry<Biome> biomes, boolean legacy, WorldGenerationContext ctx,
            ChunkAccess chunk, NoiseChunk noise, SurfaceRules.RuleSource rules, CallbackInfo ci) {
        unium$MANAGER.set(manager);
    }

    @ModifyArg(method = "buildSurface(Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/biome/BiomeManager;Lnet/minecraft/core/Registry;ZLnet/minecraft/world/level/levelgen/WorldGenerationContext;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/NoiseChunk;Lnet/minecraft/world/level/levelgen/SurfaceRules$RuleSource;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/SurfaceRules$Context;<init>(Lnet/minecraft/world/level/levelgen/SurfaceSystem;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/levelgen/NoiseChunk;Ljava/util/function/Function;Lnet/minecraft/core/Registry;Lnet/minecraft/world/level/levelgen/WorldGenerationContext;)V"),
            index = 4)
    private Function<BlockPos, Holder<Biome>> unium$grid(SurfaceSystem system, RandomState random, ChunkAccess chunk, NoiseChunk noise,
            Function<BlockPos, Holder<Biome>> getter, Registry<Biome> biomes, WorldGenerationContext ctx) {
        BiomeManager manager = unium$MANAGER.get();
        unium$MANAGER.remove();
        return BiomeZoomGrid.wrap(manager, getter, chunk);
    }
}
