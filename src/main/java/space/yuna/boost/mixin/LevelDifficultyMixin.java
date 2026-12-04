package space.yuna.boost.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;
import space.yuna.boost.ServerWaits;

@Mixin(Level.class)
public abstract class LevelDifficultyMixin {
    @Inject(method = "getCurrentDifficultyAt", at = @At("HEAD"), cancellable = true)
    private void unium$difficultyNoWait(BlockPos pos, CallbackInfoReturnable<DifficultyInstance> cir) {
        if (!(((Object) this) instanceof ServerLevel level)) return;
        long inhabited = ServerWaits.inhabitedWithoutWait(level, pos);
        if (inhabited == ServerWaits.NONE) return;
        if (BoostStats.verify) {
            ServerWaits.PENDING.set(new long[] {inhabited});
            return;
        }
        ServerWaits.difficultyAnswered.increment();
        Level self = (Level) (Object) this;
        cir.setReturnValue(new DifficultyInstance(self.getDifficulty(), self.getDayTime(), inhabited, self.getMoonBrightness()));
    }

    @Inject(method = "getCurrentDifficultyAt", at = @At("RETURN"))
    private void unium$verifyDifficulty(BlockPos pos, CallbackInfoReturnable<DifficultyInstance> cir) {
        long[] pending = ServerWaits.PENDING.get();
        if (pending == null) return;
        ServerWaits.PENDING.remove();
        Level self = (Level) (Object) this;
        ServerWaits.verified(pending[0], self.getChunkAt(pos).getInhabitedTime(), pos);
    }
}
