package space.yuna.boost.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.apache.commons.lang3.tuple.Pair;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import space.yuna.boost.WroughtnautColumns;

@Pseudo
@Mixin(targets = "com.bobmowzie.mowziesmobs.server.world.feature.structure.WroughtnautChamberStructure", remap = false)
public abstract class WroughtnautColumnsMixin {
    @WrapOperation(method = "generatePieces", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lcom/bobmowzie/mowziesmobs/server/world/feature/structure/WroughtnautChamberStructure;"
                            + "tryWroughtChamber(Lnet/minecraft/world/level/chunk/ChunkGenerator;"
                            + "Lnet/minecraft/world/level/LevelHeightAccessor;IIILnet/minecraft/world/level/levelgen/RandomState;)"
                            + "Lorg/apache/commons/lang3/tuple/Pair;"))
    private Pair<BlockPos, Rotation> unium$scopeSearch(ChunkGenerator generator, LevelHeightAccessor height,
                                                      int x, int y, int z, RandomState random,
                                                      Operation<Pair<BlockPos, Rotation>> original) {
        return WroughtnautColumns.search(generator, height, x, y, z, random, original);
    }

    @WrapOperation(method = "tryWroughtChamber", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;m_214184_"
                            + "(IILnet/minecraft/world/level/LevelHeightAccessor;Lnet/minecraft/world/level/levelgen/RandomState;)"
                            + "Lnet/minecraft/world/level/NoiseColumn;"))
    private static NoiseColumn unium$reuseColumn(ChunkGenerator generator, int x, int z, LevelHeightAccessor height,
                                                RandomState random, Operation<NoiseColumn> original) {
        return WroughtnautColumns.column(generator, x, z, height, random, original);
    }
}
