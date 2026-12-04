package space.yuna.boost.mixin;

import java.util.Collections;
import java.util.Map;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Namespace locks do not cover all users of these maps.
@Pseudo
@Mixin(targets = "com.craisinlord.integrated_api.misc.structurepiececounter.StructurePieceCountsManager", remap = false)
public abstract class IntegratedApiPieceCountsMixin {
    @Shadow(remap = false) @Final @Mutable private Map<Object, Object> cachedRequirePiecesMap;
    @Shadow(remap = false) @Final @Mutable private Map<Object, Object> cachedMaxCountPiecesMap;

    @Inject(method = "<init>", at = @At("RETURN"), remap = false, require = 0)
    private void unium$lockPieceCountCaches(CallbackInfo ci) {
        this.cachedRequirePiecesMap = Collections.synchronizedMap(this.cachedRequirePiecesMap);
        this.cachedMaxCountPiecesMap = Collections.synchronizedMap(this.cachedMaxCountPiecesMap);
    }
}
