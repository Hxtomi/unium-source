package space.yuna.boost;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

public final class AquiferFast {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.fastAquifer"));
    public static volatile String blockedBy;
    private static volatile Boolean foreignOk;

    private AquiferFast() {
    }

    /* Direct mixin entry avoids per-block CallbackInfoReturnable allocation. */
    public interface Fast {
        net.minecraft.world.level.block.state.BlockState unium$computeSubstance(
                net.minecraft.world.level.levelgen.DensityFunction.FunctionContext ctx, double substance);
    }

    public static boolean active() {
        return ENABLED && !NoiseShare.off() && foreignMixinsOk();
    }

    private static boolean foreignMixinsOk() {
        Boolean ok = foreignOk;
        if (ok != null) return ok;
        synchronized (AquiferFast.class) {
            if (foreignOk != null) return foreignOk;
            String by = null;
            try {
                ClassInfo info = ClassInfo.fromCache("net/minecraft/world/level/levelgen/Aquifer$NoiseBasedAquifer");
                if (info != null) {
                    for (IMixinInfo mixin : info.getAppliedMixins()) {
                        String name = mixin.getClassName();
                        if (name.startsWith("space.yuna.boost.")) continue;
                        // YungsCaveBiomes hooks computeFluid through getAquiferStatus.
                        if (name.startsWith("com.yungnickyoung.minecraft.yungscavebiomes.")) continue;
                        ClassInfo mi = ClassInfo.forName(name.replace('.', '/'));
                        if (mi != null && mi.isInterface()) continue;
                        by = name;
                        break;
                    }
                }
            } catch (Throwable t) {
                by = "mixin info unavailable";
            }
            blockedBy = by;
            if (by != null) LOGGER.info("Unium: fast aquifer off, {} changes NoiseBasedAquifer", by);
            foreignOk = by == null;
            return foreignOk;
        }
    }

    public static String summary() {
        if (!ENABLED) return "fast aquifer off";
        if (blockedBy != null) return "fast aquifer off (" + blockedBy + ")";
        return "fast aquifer on";
    }
}
