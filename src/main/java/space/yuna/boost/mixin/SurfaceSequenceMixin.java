package space.yuna.boost.mixin;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.SurfaceAlloc;

@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$SequenceRule")
public abstract class SurfaceSequenceMixin implements SurfaceAlloc.FlatSequence {
    @Shadow @Final private List<SurfaceRules.SurfaceRule> rules;

    @Unique private SurfaceRules.SurfaceRule[] unium$flat;

    @Override
    public SurfaceRules.SurfaceRule[] unium$flatRules() {
        return this.unium$flat;
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void unium$flatten(List<SurfaceRules.SurfaceRule> list, CallbackInfo ci) {
        if (!SurfaceAlloc.ENABLED || list == null) return;
        ArrayList<SurfaceRules.SurfaceRule> out = new ArrayList<>(list.size());
        unium$collect(list, out);
        this.unium$flat = out.toArray(new SurfaceRules.SurfaceRule[0]);
    }

    @Unique
    private static void unium$collect(List<SurfaceRules.SurfaceRule> list, ArrayList<SurfaceRules.SurfaceRule> out) {
        for (int i = 0, n = list.size(); i < n; i++) {
            SurfaceRules.SurfaceRule r = list.get(i);
            if (r instanceof SurfaceAlloc.FlatSequence nested) {
                SurfaceRules.SurfaceRule[] inner = nested.unium$flatRules();
                if (inner != null) {
                    for (SurfaceRules.SurfaceRule ir : inner) out.add(ir);
                    continue;
                }
            }
            out.add(r);
        }
    }

    /**
     * @author Unium
     * @reason Keep rule order when flattening the sequence
     */
    @Overwrite
    public BlockState tryApply(int x, int y, int z) {
        SurfaceRules.SurfaceRule[] flat = this.unium$flat;
        if (flat != null) {
            for (int i = 0, n = flat.length; i < n; i++) {
                BlockState s = flat[i].tryApply(x, y, z);
                if (s != null) return s;
            }
            return null;
        }
        List<SurfaceRules.SurfaceRule> list = this.rules;
        for (SurfaceRules.SurfaceRule r : list) {
            BlockState s = r.tryApply(x, y, z);
            if (s != null) return s;
        }
        return null;
    }
}
