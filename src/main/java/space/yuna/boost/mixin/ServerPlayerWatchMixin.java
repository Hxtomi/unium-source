package space.yuna.boost.mixin;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.EarlySend;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerWatchMixin implements EarlySend.Watched {
    @Unique
    private final LongOpenHashSet unium$watched = new LongOpenHashSet();

    @Override
    public LongOpenHashSet unium$watched() {
        return this.unium$watched;
    }

    @Inject(method = "untrackChunk", at = @At("HEAD"))
    private void unium$forget(ChunkPos pos, CallbackInfo ci) {
        this.unium$watched.remove(pos.toLong());
    }
}
