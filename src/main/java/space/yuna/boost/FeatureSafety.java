package space.yuna.boost;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Mutable-field screening is a compatibility heuristic, not a thread-safety proof. */
public final class FeatureSafety {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final Pattern VANILLA_FIELD = Pattern.compile("f_\\d+_");
    private static final Map<Class<?>, Boolean> SAFE = new ConcurrentHashMap<>();
    private static final boolean PRODUCTION = net.minecraftforge.fml.loading.FMLEnvironment.production;
    /** Forge fields that lack SRG names in production. */
    private static final java.util.Set<String> FORGE_FIELDS = java.util.Set.of();
    /** Citadel 2.6.1 uses mergedSurfaceRules in surface and carver passes, outside FEATURES. */
    private static final java.util.Set<String> NOT_IN_FEATURES = java.util.Set.of("mergedSurfaceRules");

    private FeatureSafety() {
    }

    public static boolean isSafe(Object generator) {
        return SAFE.computeIfAbsent(generator.getClass(), FeatureSafety::check);
    }

    private static boolean check(Class<?> cls) {
        List<String> foreign = new ArrayList<>();
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                int m = f.getModifiers();
                if (Modifier.isStatic(m) || Modifier.isFinal(m)) continue;
                String n = f.getName();
                if (VANILLA_FIELD.matcher(n).matches()) continue;
                if (FeatureScratch.REWRITTEN.contains(n)) continue;
                if (FORGE_FIELDS.contains(n) || NOT_IN_FEATURES.contains(n)) continue;

                Class<?> t = f.getType();
                if (t.getName().startsWith("java.util.concurrent.") || ThreadLocal.class.isAssignableFrom(t)) continue;
                // In development, plain fields in vanilla classes use official names.
                if (!PRODUCTION && !n.contains("$") && !n.contains("_") && c.getName().startsWith("net.minecraft.")) continue;
                foreign.add(c.getSimpleName() + "." + n);
            }
        }
        if (foreign.isEmpty()) {
            LOGGER.info("Unium: parallel FEATURES enabled for {}", cls.getName());
            return true;
        }
        LOGGER.warn("Unium: FEATURES stays serial for {}: another mod keeps mutable state on the generator ({})",
                cls.getName(), String.join(", ", foreign));
        return false;
    }
}
