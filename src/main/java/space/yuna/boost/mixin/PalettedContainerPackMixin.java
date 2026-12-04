package space.yuna.boost.mixin;

import java.util.List;
import java.util.Optional;
import net.minecraft.core.IdMap;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.SavePack;

// Packed single-entry palettes omit the data array.
@Mixin(PalettedContainer.class)
public abstract class PalettedContainerPackMixin<T> {
    @Shadow public volatile PalettedContainer.Data<T> data;

    @Inject(method = "pack", at = @At("HEAD"), cancellable = true)
    private void unium$singleValue(IdMap<T> ids, PalettedContainer.Strategy strategy,
                                       CallbackInfoReturnable<PalettedContainerRO.PackedData<T>> cir) {
        if (!SavePack.enabled || space.yuna.boost.BoostStats.verify) return;
        PalettedContainer.Data<T> d = this.data;

        if (d.palette().getSize() != 1) return;
        SavePack.single.increment();
        cir.setReturnValue(new PalettedContainerRO.PackedData<>(List.of(d.palette().valueFor(0)), Optional.empty()));
    }

    @Inject(method = "pack", at = @At("RETURN"))
    private void unium$verifySingleValue(IdMap<T> ids, PalettedContainer.Strategy strategy,
                                             CallbackInfoReturnable<PalettedContainerRO.PackedData<T>> cir) {
        if (!SavePack.enabled || !space.yuna.boost.BoostStats.verify) return;
        PalettedContainer.Data<T> d = this.data;
        if (d.palette().getSize() != 1) return;
        PalettedContainerRO.PackedData<T> vanilla = cir.getReturnValue();
        SavePack.verified(vanilla.storage().isEmpty() && vanilla.paletteEntries().equals(List.of(d.palette().valueFor(0))));
    }
}
