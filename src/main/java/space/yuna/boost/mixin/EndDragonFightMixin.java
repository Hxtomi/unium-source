package space.yuna.boost.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.pattern.BlockPattern;
import net.minecraft.world.level.dimension.end.EndDragonFight;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.EndScan;
import space.yuna.boost.Safety;

@Mixin(EndDragonFight.class)
public abstract class EndDragonFightMixin {
    @Shadow @Final private ServerLevel level;
    @Shadow @Final private BlockPos origin;

    @Inject(method = "findExitPortal", at = @At("HEAD"), require = 0)
    private void unium$prefetchPortalScan(CallbackInfoReturnable<BlockPattern.BlockPatternMatch> cir) {
        Safety.run("End scan prefetch", () -> EndScan.request(this.level, new ChunkPos(this.origin)));
    }

    // Vanilla centers this scan on chunk 0,0.
    @Inject(method = "hasActiveExitPortal", at = @At("HEAD"), require = 0)
    private void unium$prefetchActivePortalScan(CallbackInfoReturnable<Boolean> cir) {
        Safety.run("End scan prefetch", () -> EndScan.request(this.level, new ChunkPos(0, 0)));
    }
}
