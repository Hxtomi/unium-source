package space.yuna.boost.mixin;

import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.BoostStats;
import space.yuna.boost.StructureLocks;

// Use the namespace feature lock for piece placement and afterPlace.
@Mixin(StructureStart.class)
public abstract class StructureStartPlacementMixin {
    @Shadow @Final private Structure structure;

    @Unique
    private ReentrantLock unium$lockFor(WorldGenLevel level) {
        if (!BoostStats.asyncFeatures) return null;
        ResourceLocation key = level.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(this.structure);
        return StructureLocks.forNamespace(key == null ? "?" : key.getNamespace());
    }

    @Redirect(method = "placeInChunk", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/structure/StructurePiece;postProcess(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/BlockPos;)V"))
    private void unium$lock(StructurePiece piece, WorldGenLevel level, StructureManager manager, ChunkGenerator generator,
                                RandomSource random, BoundingBox box, ChunkPos pos, BlockPos origin) {
        ReentrantLock lock = this.unium$lockFor(level);
        if (lock == null) {
            piece.postProcess(level, manager, generator, random, box, pos, origin);
            return;
        }
        space.yuna.boost.StructureLocks.acquire(lock);
        try {
            piece.postProcess(level, manager, generator, random, box, pos, origin);
        } finally {
            lock.unlock();
        }
    }

    @Redirect(method = "placeInChunk", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/levelgen/structure/Structure;afterPlace(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/world/level/levelgen/structure/pieces/PiecesContainer;)V"))
    private void unium$unlock(Structure s, WorldGenLevel level, StructureManager manager, ChunkGenerator generator,
                                  RandomSource random, BoundingBox box, ChunkPos pos, PiecesContainer pieces) {
        ReentrantLock lock = this.unium$lockFor(level);
        if (lock == null) {
            s.afterPlace(level, manager, generator, random, box, pos, pieces);
            return;
        }
        space.yuna.boost.StructureLocks.acquire(lock);
        try {
            s.afterPlace(level, manager, generator, random, box, pos, pieces);
        } finally {
            lock.unlock();
        }
    }
}
