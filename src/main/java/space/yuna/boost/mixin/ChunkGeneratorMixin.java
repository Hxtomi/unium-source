package space.yuna.boost.mixin;

import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.BoostStats;
import space.yuna.boost.JobTiming;
import space.yuna.boost.LockFreeStructures;
import space.yuna.boost.StructureLocks;

// Structure starts use separate locks from feature placement by default.
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
    @Redirect(method = "tryGenerateStructure", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/structure/Structure;generate(Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/world/level/biome/BiomeSource;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;JLnet/minecraft/world/level/ChunkPos;ILnet/minecraft/world/level/LevelHeightAccessor;Ljava/util/function/Predicate;)Lnet/minecraft/world/level/levelgen/structure/StructureStart;"))
    private StructureStart unium$generateUnderNamespaceLock(Structure structure, RegistryAccess access, ChunkGenerator generator,
                                                              BiomeSource biomes, RandomState random, StructureTemplateManager templates,
                                                              long seed, ChunkPos pos, int references, LevelHeightAccessor height,
                                                              Predicate<Holder<Biome>> validBiome) {
        boolean jigsaw = BoostStats.lockFreeJigsaw && structure.getClass() == JigsawStructure.class;
        if (jigsaw) BoostStats.jigsawUnlocked.incrementAndGet();
        if (jigsaw || LockFreeStructures.lockFree(structure)) {
            return unium$generateObserved(structure, access, generator, biomes, random, templates, seed, pos, references,
                    height, validBiome, null);
        }
        ResourceLocation key = access.registryOrThrow(Registries.STRUCTURE).getKey(structure);
        String ns = key == null ? "?" : key.getNamespace();
        java.util.concurrent.locks.ReentrantLock lock = StructureLocks.forStart(ns);
        java.util.concurrent.atomic.AtomicLongArray stats = StructureLocks.startStats(ns + ":" + structure.getClass().getSimpleName());
        long t0 = System.nanoTime();
        space.yuna.boost.StructureLocks.acquire(lock);
        long t1 = System.nanoTime();
        try {
            return unium$generateObserved(structure, access, generator, biomes, random, templates, seed, pos, references,
                    height, validBiome, key);
        } finally {
            lock.unlock();
            stats.incrementAndGet(0);
            stats.addAndGet(1, System.nanoTime() - t1);
            stats.addAndGet(2, t1 - t0);
        }
    }

    @Unique
    private static StructureStart unium$generateObserved(Structure structure, RegistryAccess access, ChunkGenerator generator,
            BiomeSource biomes, RandomState random, StructureTemplateManager templates, long seed, ChunkPos pos,
            int references, LevelHeightAccessor height, Predicate<Holder<Biome>> validBiome, ResourceLocation key) {
        if (JobTiming.SLOW_STRUCTURE_NS == 0) {
            return structure.generate(access, generator, biomes, random, templates, seed, pos, references, height, validBiome);
        }
        long began = System.nanoTime();
        long cpu = JobTiming.cpuNow();
        try {
            return structure.generate(access, generator, biomes, random, templates, seed, pos, references, height, validBiome);
        } finally {
            JobTiming.slowStructure(structure, access, pos, key, began, cpu);
        }
    }
}
