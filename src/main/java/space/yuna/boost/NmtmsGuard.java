package space.yuna.boost;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

/** Placement winners remain generation-order dependent even with the shared lock. */
public final class NmtmsGuard {
    public static final String MOD = "ash_of_sin_no_more_too_many_structures";
    private static final String TESTED_VERSION = "1.0.13";
    private static final String CONFIG = "com.windrinn.ash_of_sin_no_more_too_many_structures.config.NoMoreTooManyStructuresConfig";
    static final String[] HOOKS = {"guardFeature", "copyOnWriteChunkList", "countOutsideLock"};

    private static final boolean ENABLED = !"false".equals(System.getProperty("unium.nmtmsGuard"));

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Unium");
    public static volatile boolean active;
    private static final ReentrantLock LOCK = StructureLocks.forNamespace("unium:nmtms");
    private static final LongAdder held = new LongAdder(), waitedNanos = new LongAdder(), outside = new LongAdder();

    private NmtmsGuard() {
    }

    /** Return null when activated, otherwise the reason for refusing. */
    static String activate() {
        if (!ENABLED) return "switched off";
        String version = ModList.get().getModContainerById(MOD).map(c -> c.getModInfo().getVersion().toString()).orElse("?");
        if (!TESTED_VERSION.equals(version)) return "version " + version + " not tested";
        List<String> missing = new java.util.ArrayList<>();
        for (String h : HOOKS) if (!Wiring.CALLED.contains(h)) missing.add(h);
        if (!missing.isEmpty()) return "hooks not applied: " + missing;
        try {
            if (ModConfig.IGNORED == null) return "no isFeatureIgnored";
        } catch (Throwable t) {
            return "isFeatureIgnored not usable: " + t;
        }
        active = true;
        return null;
    }

    /** Ignored feature types have no placement records to guard. */
    public static boolean needsLock(Feature<?> feature) {
        ResourceLocation key = ForgeRegistries.FEATURES.getKey(feature);
        if (key == null) return true;
        try {
            return !(boolean) ModConfig.IGNORED.invokeExact(key);
        } catch (Throwable t) {
            return true;
        }
    }

    public static void lock() {
        if (LOCK.isHeldByCurrentThread()) {
            LOCK.lock();
            return;
        }
        long t0 = System.nanoTime();
        StructureLocks.acquire(LOCK);
        waitedNanos.add(System.nanoTime() - t0);
        held.increment();
    }

    public static void unlock() {
        LOCK.unlock();
    }

    /** Server-thread calls may occur outside the lock. */
    public static void entered() {
        if (!active || LOCK.isHeldByCurrentThread()) return;
        outside.increment();
        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server != null && server.isSameThread()) return;
        if (BoostStats.asyncStructures || BoostStats.asyncFeatures) {
            BoostStats.asyncStructures = false;
            BoostStats.asyncFeatures = false;
            LOGGER.warn("Unium: {} checks outside the lock on {}: structure starts and features back on vanilla's lane",
                    MOD, Thread.currentThread().getName(), new Throwable("where"));
        }
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, String[]> SPLITS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Callers must not modify the cached arrays. */
    public static String[] split(String type, String regex) {
        if (!":".equals(regex)) return type.split(regex);
        String[] parts = SPLITS.get(type);
        if (parts == null) {
            parts = type.split(regex);
            if (SPLITS.size() < 4096) SPLITS.put(type, parts);
        }
        return parts;
    }

    public static String summary() {
        return active ? ", NMTMS guard " + held.sum() + " holds, " + waitedNanos.sum() / 1_000_000 + " ms waited, " + outside.sum() + " outside lock" : "";
    }

    /** Delay loading the optional mod's config until needed. */
    private static final class ModConfig {
        static final MethodHandle IGNORED = resolve();

        private static MethodHandle resolve() {
            try {
                return MethodHandles.publicLookup().findStatic(Class.forName(CONFIG, true, NmtmsGuard.class.getClassLoader()),
                        "isFeatureIgnored", MethodType.methodType(boolean.class, ResourceLocation.class));
            } catch (ReflectiveOperationException e) {
                return null;
            }
        }
    }
}
