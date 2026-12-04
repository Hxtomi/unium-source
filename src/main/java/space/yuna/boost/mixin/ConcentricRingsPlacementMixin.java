package space.yuna.boost.mixin;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;
import space.yuna.boost.RingBound;

@Mixin(ConcentricRingsStructurePlacement.class)
public abstract class ConcentricRingsPlacementMixin {
    @Inject(method = "isPlacementChunk", at = @At("HEAD"), cancellable = true)
    private void unium$farFromRings(ChunkGeneratorStructureState state, int x, int z, CallbackInfoReturnable<Boolean> cir) {
        if (!BoostStats.ringShortcut) return;
        ConcentricRingsStructurePlacement self = (ConcentricRingsStructurePlacement) (Object) this;
        CompletableFuture<List<ChunkPos>> positions = ((ChunkGeneratorStructureStateAccessor) state).unium$ringPositions().get(self);
        if (positions == null || positions.isDone()) return;
        if (RingBound.provablyOutside(self, self.distance(), positions, x, z)) cir.setReturnValue(false);
    }
}
