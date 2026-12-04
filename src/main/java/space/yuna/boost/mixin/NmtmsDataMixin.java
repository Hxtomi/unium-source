package space.yuna.boost.mixin;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.NmtmsGuard;

// Readers can iterate outside the placement lock.
@Pseudo
@Mixin(targets = "com.windrinn.ash_of_sin_no_more_too_many_structures.util.NoMoreTooManyStructuresSavedData", remap = false)
public abstract class NmtmsDataMixin {
    @Inject(method = {"lambda$addPlacedObject$1", "lambda$load$0"}, at = @At("RETURN"), cancellable = true, remap = false)
    private static void unium$copyOnWriteChunkList(ChunkPos pos, CallbackInfoReturnable<List<Object>> cir) {
        cir.setReturnValue(new CopyOnWriteArrayList<>());
    }

    @Redirect(method = "lambda$checkPlacement$5", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Ljava/lang/String;split(Ljava/lang/String;)[Ljava/lang/String;", remap = false))
    private static String[] unium$splitOnce(String type, String regex) {
        return NmtmsGuard.split(type, regex);
    }

    @Inject(method = {"checkPlacement", "addPlacedObject"}, at = @At("HEAD"), remap = false)
    private void unium$countOutsideLock(CallbackInfo ci) {
        NmtmsGuard.entered();
    }
}
