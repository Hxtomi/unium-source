package space.yuna.boost;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

/* Use indices only for interned keys in the matching registry and unchanged tag set. */
public final class TagKeyFast {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    public static final boolean REQUESTED = !"false".equals(System.getProperty("unium.fastTags"));
    public static final long[] EMPTY = new long[0];
    private static final ConcurrentHashMap<ResourceKey<?>, AtomicInteger> REGISTRY_IDS = new ConcurrentHashMap<>();
    public static final LongAdder verifyEqual = new LongAdder();
    public static final LongAdder verifyDifferent = new LongAdder();
    private static volatile Boolean foreignOk;
    public static volatile String blockedBy;

    private TagKeyFast() {
    }

    public interface Access {
        int unium$tagId();

        int unium$ensureTagId();
    }

    /* Check after transformation. Interface accessors do not alter tag behavior. */
    public static boolean enabled() {
        if (!REQUESTED) return false;
        Boolean ok = foreignOk;
        if (ok != null) return ok;
        synchronized (TagKeyFast.class) {
            if (foreignOk != null) return foreignOk;
            String by = null;
            try {
                for (String target : new String[] {"net/minecraft/tags/TagKey", "net/minecraft/core/Holder$Reference"}) {
                    ClassInfo info = ClassInfo.fromCache(target);
                    if (info == null) continue;
                    for (IMixinInfo mixin : info.getAppliedMixins()) {
                        String name = mixin.getClassName();
                        if (name.startsWith("space.yuna.boost.")) continue;
                        ClassInfo mi = ClassInfo.forName(name.replace('.', '/'));
                        if (mi != null && mi.isInterface()) continue;
                        by = name;
                        break;
                    }
                    if (by != null) break;
                }
            } catch (Throwable t) {
                by = "mixin info unavailable";
            }
            blockedBy = by;
            if (by != null) LOGGER.info("Unium: fast tags off, {} changes TagKey/Holder.Reference", by);
            foreignOk = by == null;
            return foreignOk;
        }
    }

    public static int nextId(ResourceKey<?> registry) {
        return REGISTRY_IDS.computeIfAbsent(registry, k -> new AtomicInteger()).incrementAndGet();
    }

    public static void verify(boolean got, boolean vanilla, TagKey<?> tag) {
        if (got == vanilla) {
            verifyEqual.increment();
        } else {
            long n = verifyDifferent.sum();
            verifyDifferent.increment();
            if (n < 10) {
                LOGGER.error("Unium verify: fast tag check {} differs from vanilla {} for {}", got, vanilla, tag);
            }
        }
    }

    public static String summary() {
        if (!REQUESTED) return "fast tags off";
        if (blockedBy != null) return "fast tags off (" + blockedBy + ")";
        int total = 0;
        for (AtomicInteger c : REGISTRY_IDS.values()) total += c.get();
        long eq = verifyEqual.sum(), diff = verifyDifferent.sum();
        return "fast tags on (" + total + " keys across " + REGISTRY_IDS.size() + " registries"
                + (eq + diff > 0 ? ", verify " + eq + " equal / " + diff + " different" : "") + ")";
    }
}
