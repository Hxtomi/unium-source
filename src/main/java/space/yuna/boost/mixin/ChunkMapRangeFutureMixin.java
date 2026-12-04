package space.yuna.boost.mixin;

import com.mojang.datafixers.util.Either;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntFunction;
import javax.annotation.Nullable;
import net.minecraft.ReportedException;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.RangeFuture;

@Mixin(ChunkMap.class)
public abstract class ChunkMapRangeFutureMixin implements RangeFuture.Host {
    @Shadow
    @Nullable
    protected abstract ChunkHolder getUpdatingChunkIfPresent(long pos);

    @Shadow
    public abstract ReportedException debugFuturesAndCreateReportedException(IllegalStateException ex, String info);

    @Override
    public ChunkHolder unium$updatingHolder(long pos) {
        return this.getUpdatingChunkIfPresent(pos);
    }

    @Override
    public ReportedException unium$debugNullFuture() {
        return this.debugFuturesAndCreateReportedException(new IllegalStateException("At least one of the chunk futures were null"), "n/a");
    }

    @Inject(method = "getChunkRangeFuture", at = @At("HEAD"), cancellable = true, require = 0)
    private void unium$flatRangeFuture(ChunkHolder center, int range, IntFunction<ChunkStatus> statusByDist,
                                       CallbackInfoReturnable<CompletableFuture<Either<List<ChunkAccess>, ChunkHolder.ChunkLoadingFailure>>> cir) {
        if (!RangeFuture.ENABLED) return;
        cir.setReturnValue(RangeFuture.build((ChunkMap) (Object) this, this, center, range, statusByDist));
    }
}
