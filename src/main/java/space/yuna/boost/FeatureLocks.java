package space.yuna.boost;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

/** Encoding failure adds the feature's namespace to the implementation namespaces found so far. */
public final class FeatureLocks {

    public static final boolean BY_CODE = !"false".equals(System.getProperty("unium.featureLockByCode"));
    /** Sorted lock order per feature, cleared with each world registry. Empty means unlocked. */
    public static final ConcurrentHashMap<Object, String[]> LOCKS = new ConcurrentHashMap<>();
    public static final LongAdder unlockedPlacements = new LongAdder();
    public static final LongAdder lockedPlacements = new LongAdder();
    /** Placement count and wait time in nanoseconds for each namespace. */
    static final ConcurrentHashMap<String, AtomicLongArray> WAITS = new ConcurrentHashMap<>();
    private static final String[] NONE = new String[0];

    private FeatureLocks() {
    }

    private static final List<Registry<?>> CODE = List.of(BuiltInRegistries.FEATURE, BuiltInRegistries.PLACEMENT_MODIFIER_TYPE,
            BuiltInRegistries.TRUNK_PLACER_TYPE, BuiltInRegistries.FOLIAGE_PLACER_TYPE, BuiltInRegistries.ROOT_PLACER_TYPE,
            BuiltInRegistries.TREE_DECORATOR_TYPE, BuiltInRegistries.BLOCKSTATE_PROVIDER_TYPE, BuiltInRegistries.BLOCK_PREDICATE_TYPE,
            BuiltInRegistries.INT_PROVIDER_TYPE, BuiltInRegistries.FLOAT_PROVIDER_TYPE, BuiltInRegistries.HEIGHT_PROVIDER_TYPE,
            BuiltInRegistries.FEATURE_SIZE_TYPE, BuiltInRegistries.RULE_TEST, BuiltInRegistries.POS_RULE_TEST,
            BuiltInRegistries.RULE_BLOCK_ENTITY_MODIFIER, BuiltInRegistries.STRUCTURE_PROCESSOR, BuiltInRegistries.CARVER,
            BuiltInRegistries.MATERIAL_CONDITION, BuiltInRegistries.MATERIAL_RULE, BuiltInRegistries.DENSITY_FUNCTION_TYPE);

    static final boolean DUMP = "true".equals(System.getProperty("unium.featureLockDump"));
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Unium");

    public static String[] forFeature(PlacedFeature feature, RegistryAccess access) {
        return LOCKS.computeIfAbsent(feature, f -> {
            String[] r = compute((PlacedFeature) f, access);
            if (DUMP) LOGGER.info("Unium feature locks: {} -> {}", access.registryOrThrow(Registries.PLACED_FEATURE).getKey((PlacedFeature) f), java.util.Arrays.toString(r));
            return r;
        });
    }

    private static String ownNamespace(PlacedFeature feature, RegistryAccess access) {
        ResourceLocation key = access.registryOrThrow(Registries.PLACED_FEATURE).getKey(feature);
        return key == null ? "?" : key.getNamespace();
    }

    static String[] compute(PlacedFeature feature, RegistryAccess access) {
        String own = ownNamespace(feature, access);
        if (!BY_CODE) return own.equals("minecraft") ? NONE : new String[] {own};
        Set<String> found = new TreeSet<>();
        try {
            RegistryOps<JsonElement> ops = RegistryOps.create(JsonOps.INSTANCE, access);
            Registry<PlacedFeature> placed = access.registryOrThrow(Registries.PLACED_FEATURE);
            Registry<ConfiguredFeature<?, ?>> configured = access.registryOrThrow(Registries.CONFIGURED_FEATURE);
            Set<String> seen = new HashSet<>();
            ArrayDeque<JsonElement> todo = new ArrayDeque<>();
            todo.add(PlacedFeature.DIRECT_CODEC.encodeStart(ops, feature).getOrThrow(false, e -> {}));
            while (!todo.isEmpty()) {
                JsonElement e = todo.poll();
                if (e.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> en : e.getAsJsonObject().entrySet()) {
                        JsonElement v = en.getValue();
                        if (en.getKey().toLowerCase(java.util.Locale.ROOT).contains("type") && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()) {
                            addNamespace(found, v.getAsString());
                        }
                        todo.add(v);
                    }
                } else if (e.isJsonArray()) {
                    e.getAsJsonArray().forEach(todo::add);
                } else if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
                    ResourceLocation rl = ResourceLocation.tryParse(e.getAsString());
                    if (rl == null) continue;
                    if (placed.containsKey(rl) && seen.add("p" + rl)) {
                        todo.add(PlacedFeature.DIRECT_CODEC.encodeStart(ops, placed.get(rl)).getOrThrow(false, x -> {}));
                    } else if (configured.containsKey(rl) && seen.add("c" + rl)) {
                        todo.add(ConfiguredFeature.DIRECT_CODEC.encodeStart(ops, configured.get(rl)).getOrThrow(false, x -> {}));
                    } else if (!rl.getNamespace().equals("minecraft")) {
                        for (Registry<?> r : CODE) {
                            if (r.containsKey(rl)) {
                                found.add(rl.getNamespace());
                                break;
                            }
                        }
                    }
                }
            }
            // Include nested feature types even when the config codec omits them.
            feature.getFeatures().forEach(c -> {
                ResourceLocation k = BuiltInRegistries.FEATURE.getKey(c.feature());
                found.add(k == null ? own : k.getNamespace());
            });
            feature.placement().forEach(m -> {
                ResourceLocation k = BuiltInRegistries.PLACEMENT_MODIFIER_TYPE.getKey(m.type());
                found.add(k == null ? own : k.getNamespace());
            });
        } catch (Throwable t) {
            found.add(own);
        }
        found.remove("minecraft");
        return found.isEmpty() ? NONE : found.toArray(String[]::new);
    }

    private static void addNamespace(Set<String> found, String value) {
        ResourceLocation rl = ResourceLocation.tryParse(value);
        if (rl != null) found.add(rl.getNamespace());
    }

    public static void waited(String ns, long nanos) {
        AtomicLongArray a = WAITS.computeIfAbsent(ns, k -> new AtomicLongArray(2));
        a.incrementAndGet(0);
        a.addAndGet(1, nanos);
    }

    public static String summary() {
        List<Map.Entry<String, AtomicLongArray>> l = new java.util.ArrayList<>(WAITS.entrySet());
        l.sort((a, b) -> Long.compare(b.getValue().get(1), a.getValue().get(1)));
        StringBuilder sb = new StringBuilder("feature locks ").append(BY_CODE ? "by code" : "by placed feature namespace").append(": ")
                .append(unlockedPlacements.sum()).append(" placements unlocked, ").append(lockedPlacements.sum()).append(" locked (n / s waited):");
        for (int i = 0; i < Math.min(6, l.size()); i++) {
            sb.append(' ').append(l.get(i).getKey()).append(' ').append(l.get(i).getValue().get(0)).append('/')
                    .append(String.format(java.util.Locale.ROOT, "%.1f", l.get(i).getValue().get(1) / 1e9));
        }
        return sb.toString();
    }
}
