package space.yuna.boost.mixin;

import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.ProtoDropMap;

// Run after ModernFix installs its proto-chunk drop map.
@Mixin(value = ChunkMap.class, priority = 1500)
public abstract class ChunkMapProtoDropMixin {
    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void unium$noShrinkProtoDropMap(CallbackInfo ci) {
        ProtoDropMap.install((ChunkMap) (Object) this);
    }
}
