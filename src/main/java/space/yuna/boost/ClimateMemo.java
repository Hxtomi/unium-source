package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.biome.Climate;

public final class ClimateMemo {
    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.climateMemo"));
    public static final LongAdder repeats = new LongAdder();
    private static volatile Boolean foreignOk;
    public static volatile String blockedBy;

    public static final class Last {
        Object sampler;
        int x, y, z;
        Climate.TargetPoint point;
        int pendingRepeats;
    }

    public interface Carrier {
        Last unium$climateLast();
    }

    private static final ThreadLocal<Last> LAST = ThreadLocal.withInitial(Last::new);

    private ClimateMemo() {
    }

    private static Last last() {
        Thread t = Thread.currentThread();
        return t instanceof Carrier c ? c.unium$climateLast() : LAST.get();
    }

    public static Climate.TargetPoint get(Object sampler, int x, int y, int z) {
        if (!enabled || !foreignMixinsOk()) return null;
        Last l = last();
        if (l.sampler != sampler || l.x != x || l.y != y || l.z != z || l.point == null) return null;
        if (++l.pendingRepeats == 64) {
            repeats.add(64L);
            l.pendingRepeats = 0;
        }
        return l.point;
    }

    public static void put(Object sampler, int x, int y, int z, Climate.TargetPoint point) {
        if (!enabled || !foreignMixinsOk()) return;
        Last l = last();
        l.sampler = sampler;
        l.x = x;
        l.y = y;
        l.z = z;
        l.point = point;
    }

    public static String summary() {
        if (!enabled) return "climate memo off";
        if (blockedBy != null) return "climate memo off (" + blockedBy + ")";
        return "climate samples repeated from memory " + repeats.sum() + ", searches " + FlatClimate.repeats.sum();
    }

    private static boolean foreignMixinsOk() {
        Boolean ok = foreignOk;
        if (ok != null) return ok;
        synchronized (ClimateMemo.class) {
            if (foreignOk != null) return foreignOk;
            String by = null;
            try {
                org.spongepowered.asm.mixin.transformer.ClassInfo info = org.spongepowered.asm.mixin.transformer.ClassInfo.fromCache("net/minecraft/world/level/biome/Climate$Sampler");
                if (info == null) {
                    by = "mixin info unavailable";
                } else {
                    for (org.spongepowered.asm.mixin.extensibility.IMixinInfo mixin : info.getAppliedMixins()) {
                        String name = mixin.getClassName();
                        if (name.startsWith("space.yuna.boost.")) continue;
                        org.spongepowered.asm.mixin.transformer.ClassInfo mi = org.spongepowered.asm.mixin.transformer.ClassInfo.forName(name.replace('.', '/'));
                        if (mi != null && mi.isInterface()) continue;
                        by = name;
                        break;
                    }
                }
            } catch (Throwable t) {
                by = "mixin info unavailable";
            }
            blockedBy = by;
            if (by != null) org.slf4j.LoggerFactory.getLogger("Unium").info("Unium: climate memo off, {} changes Climate.Sampler", by);
            foreignOk = by == null;
            return foreignOk;
        }
    }
}
