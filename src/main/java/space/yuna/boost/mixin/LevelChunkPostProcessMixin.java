package space.yuna.boost.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.InertWater;

@Mixin(LevelChunk.class)
public abstract class LevelChunkPostProcessMixin {
    @Redirect(method = "postProcessGeneration", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/material/FluidState;tick(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V"))
    private void unium$inertWater(FluidState fluid, Level level, BlockPos pos) {
        InertWater.tick(fluid, level, pos, (LevelChunk) (Object) this);
    }
}
