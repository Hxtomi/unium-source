package space.yuna.boost.mixin;

import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.VanillaLookupCache;

@Mixin(VanillaRegistries.class)
public abstract class VanillaRegistriesMixin {
    @Inject(method = "createLookup", at = @At("HEAD"), cancellable = true)
    private static void unium$cached(CallbackInfoReturnable<HolderLookup.Provider> cir) {
        HolderLookup.Provider cached = VanillaLookupCache.get();
        if (cached != null) cir.setReturnValue(cached);
    }

    @Inject(method = "createLookup", at = @At("RETURN"))
    private static void unium$store(CallbackInfoReturnable<HolderLookup.Provider> cir) {
        VanillaLookupCache.offer(cir.getReturnValue());
    }
}
