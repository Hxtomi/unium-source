package space.yuna.boost;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Only features in NEEDS are disabled for missing hooks; other checks may only warn. */
public final class Wiring {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    /** Called hook names after the unium$ prefix. */
    static final Set<String> CALLED = ConcurrentHashMap.newKeySet();
    private static final Set<String> TARGET_CALLS = ConcurrentHashMap.newKeySet();

    static void recordTargetCall(String target, String hook) {
        TARGET_CALLS.add(target.replace('/', '.') + '#' + hook);
    }

    static boolean hasTargetCalls(String target, String... hooks) {
        for (String hook : hooks)
            if (!TARGET_CALLS.contains(target + '#' + hook)) return false;
        return true;
    }
    private static volatile boolean checked;
    private static final List<String> off = new ArrayList<>();

    /** Load targets to apply their mixins before checking calls. */
    private static final String[] TARGETS = {
            "net.minecraft.world.level.chunk.ChunkStatus", "net.minecraft.world.level.chunk.ChunkGenerator",
            "net.minecraft.server.level.ServerLevel", "net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate$Palette",
            "net.minecraft.world.level.levelgen.structure.StructureStart", "net.minecraft.server.MinecraftServer",
            "net.minecraft.world.level.levelgen.NoiseChunk", "net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator",
            "net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement", "net.minecraft.server.level.ChunkTaskPriorityQueue",
            "net.minecraft.world.level.GameRules", "net.minecraftforge.network.HandshakeHandler",
            "net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement",
            "net.minecraft.world.level.biome.BiomeSource", "net.minecraft.data.registries.VanillaRegistries",
            "net.minecraft.world.level.levelgen.feature.ConfiguredFeature",
            "com.windrinn.ash_of_sin_no_more_too_many_structures.util.NoMoreTooManyStructuresSavedData",
            "net.minecraft.server.level.ServerChunkCache$MainThreadExecutor", "net.minecraft.world.level.Level",
            "net.minecraft.server.level.ChunkMap",
            "com.craisinlord.integrated_api.misc.structurepiececounter.StructurePieceCountsManager"};

    /** Each entry holds hook names and a disable action. */
    private static final Map<String, Object[]> NEEDS = new java.util.LinkedHashMap<>();

    static {
        need("parallel structure starts", new String[] {"surfaceOffMailbox", "serializeInline", "generateUnderNamespaceLock", "concurrentCache"},
                r -> BoostStats.asyncStructures = false);
        need("parallel features", new String[] {"surfaceOffMailbox", "placeUnderModLock", "concurrentCache", "lock", "unlock"},
                r -> BoostStats.asyncFeatures = false);
        need("early start", new String[] {"earlyStart", "finishSpawnAreaBeforeStop", "newWorld"}, EarlyStart::forceOff);
        need("sky cells", new String[] {"proveCell", "leaveCell", "skyIsAir"}, r -> BoostStats.skyCells = false);
        need("NOISE/BIOMES priority order", new String[] {"surfaceOffMailbox", "clearContext", "prioritizedPool"},
                r -> BoostStats.prioritizedNoise = false);
        need("player ticket governor", new String[] {"tickStart", "tickEnd", "maxTasks"}, r -> TicketGovernor.disable());
        need("layer cache", new String[] {"beginCall", "endCall", "cachedScan"}, r -> BoostStats.layerCache = false);
    }

    private Wiring() {
    }

    private static void need(String feature, String[] hooks, Consumer<String> switchOff) {
        NEEDS.put(feature, new Object[] {hooks, switchOff});
    }

    /** Called before world preparation, including integrated servers. */
    @SuppressWarnings("unchecked")
    public static synchronized void check() {
        if (checked) return;
        checked = true;
        ClassLoader cl = Wiring.class.getClassLoader();
        for (String t : TARGETS) {
            try {
                Class.forName(t, false, cl);
            } catch (Throwable ignored) {
            }
        }
        String pretend = System.getProperty("unium.testMissingHook");  
        if (pretend != null) CALLED.remove(pretend);
        for (var e : NEEDS.entrySet()) {
            List<String> missing = new ArrayList<>();
            for (String h : (String[]) e.getValue()[0]) if (!CALLED.contains(h)) missing.add(h);
            if (missing.isEmpty()) continue;
            String why = "hooks not applied (another mod changed the method?): " + missing;
            off.add(e.getKey());
            ((Consumer<String>) e.getValue()[1]).accept(why);
            if (!Companion.on()) LOGGER.warn("Unium: {} switched back to vanilla - {}", e.getKey(), why);
        }
        if (Companion.fixesOnly()) LOGGER.info("Unium: C2ME and Distant Horizons are installed: chunk scheduling and generation stay with C2ME, Unium adds only its fixes");
        else if (Companion.on()) LOGGER.info("Unium: C2ME is installed, Unium runs as its companion: chunk scheduling and generation order stay with C2ME");
        else if (off.isEmpty()) LOGGER.info("Unium: all {} hooked features verified in place", NEEDS.size());
        for (var e : SERIAL_PLACEMENT.entrySet()) {
            if (!net.minecraftforge.fml.ModList.get().isLoaded(e.getKey())) continue;
            if (Companion.on()) break;
            if (BoostStats.asyncStructures || BoostStats.asyncFeatures) {
                String refused = NmtmsGuard.MOD.equals(e.getKey()) ? NmtmsGuard.activate() : "no guard";
                if (refused == null) {
                    LOGGER.info("Unium: structure starts and features stay parallel, {} guarded", e.getKey());
                    continue;
                }
                LOGGER.warn("Unium: no guard for {}: {}", e.getKey(), refused);
                BoostStats.asyncStructures = false;
                BoostStats.asyncFeatures = false;
                off.add("parallel structure starts and features (" + e.getKey() + ")");
                LOGGER.warn("Unium: structure starts and features stay serial as in vanilla - {} ({})", e.getValue(), e.getKey());
            }
        }
        if (!Companion.on() && !CALLED.contains("chunkFromRegion")) {
            LOGGER.warn("Unium: features' chunk reads through the level cannot be answered from their region (hook not applied)");
        }
        if (!Companion.on() && !CALLED.contains("pumpOtherLevels")) {

            LOGGER.warn("Unium: chunk waits cannot run other dimensions' tasks (hook not applied): a mod reading chunks off-thread under a lock could stall the server");
        }
        if (!Companion.on() && !CALLED.contains("playersChanged")) {
            LOGGER.warn("Unium: the work order follows a dimension change only at the next level tick (hook not applied)");
        }
        if (net.minecraftforge.fml.ModList.get().isLoaded("zeta"))
            LOGGER.info("Unium: Zeta's event bus {}", CALLED.contains("putUnderLock")
                    ? "fills its handler map under a lock (the Quark load race)" : "is not guarded (hook not applied)");
        if (net.minecraftforge.fml.ModList.get().isLoaded("integrated_api"))
            LOGGER.info("Unium: Integrated API's piece-count caches {}", CALLED.contains("lockPieceCountCaches")
                    ? "are filled under a lock (parallel structure starts)" : "are not guarded (hook not applied)");
        Safety.run("vanilla lazy tables", VanillaRaces::prime);
        if (!Companion.on()) Safety.run("Chunky in flight", ChunkyInFlight::apply);
    }

    /** These mods can mutate placement state across namespaces, requiring a guard or serial dispatch. */
    static final Map<String, String> SERIAL_PLACEMENT = Map.of(
            "ash_of_sin_no_more_too_many_structures",
            "No More Too Many Structures checks and records every placed structure/feature in shared lists (not thread-safe)");

    public static String summary() {
        return off.isEmpty() ? "all hooks in place" : "vanilla because of missing hooks: " + off;
    }
}
