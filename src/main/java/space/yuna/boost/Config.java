package space.yuna.boost;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class Config {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final List<Runnable> APPLY = new ArrayList<>();
    private static final ForgeConfigSpec SPEC;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.comment("Changes apply after a restart. JVM options and compatibility checks may override settings.").push("general");
        string(b, "earlyStart", "auto", "Enter the world once the central spawn area is ready while the rest keeps loading.",
                "auto uses compatibility checks and past startup results. on and off select the mode manually.",
                v -> EarlyStart.mode = v.equals("on") || v.equals("off") ? v : "auto");
        bool(b, "fastLogin", true, "Batch queued Forge login messages.",
                v -> BoostStats.fastLogin = v);
        integer(b, "chunkyInFlight", 200, 0, 1000, "Maximum concurrent Chunky requests unless chunky.maxWorkingCount is set. 0 leaves Chunky's setting unchanged.",
                v -> ChunkyInFlight.value = v);
        integer(b, "playerTicketSlots", 0, 0, 128, "Upper limit for player chunk requests with reductions under load. 0 and 64 select auto and other values have a minimum of 4.",
                v -> TicketGovernor.MAX = v == 0 || v == 64 ? TicketGovernor.auto() : Math.max(TicketGovernor.VANILLA, v)); // 64 was the default in 0.12 and 0.13 configs.
        bool(b, "prefetch", false, "Generate chunks ahead during fast travel.",
                v -> Prefetch.enabled = v);
        integer(b, "prefetchSeconds", 4, 1, 12, "Seconds of travel to prepare ahead with the path capped at 48 chunks.", v -> Prefetch.seconds = v);
        bool(b, "distantPreviews", true, "Show temporary terrain previews while chunks load. Requires Unium on the client.",
                v -> Lod.enabled = v);
        bool(b, "exactPreviews", true, "Prefer terrain generation over height estimates for previews. Results may differ from the final terrain.",
                v -> RawTerrain.enabled = v && !"false".equals(System.getProperty("unium.lodRaw")) && !Companion.on()); // C2ME companion mode uses estimated heights.
        bool(b, "flightNoWait", true, "Avoid waiting for unfinished terrain during supported creative flight and spectator movement or teleportation. Ready chunks retain their normal collision checks.",
                v -> FlightZone.enabled = v);
        b.pop().comment("World generation scheduling and shortcuts.").push("worldgen");
        bool(b, "asyncSurface", true, "Surface pass on worker threads.", v -> BoostStats.asyncSurface = v);
        bool(b, "asyncCarvers", true, "Caves/ravines pass on worker threads.", v -> BoostStats.asyncCarvers = v);
        bool(b, "asyncStructures", true, "Structure starts on worker threads.", v -> BoostStats.asyncStructures = v);
        bool(b, "asyncFeatures", true, "Place features and structure pieces on worker threads.", v -> BoostStats.asyncFeatures = v);
        bool(b, "priorityPool", true, "Prioritize world generation around players and chunks the server is waiting for.", v -> BoostStats.priorityPool = v);
        bool(b, "prioritizedNoise", true, "Prioritize noise and biome generation when priorityPool is enabled.", v -> BoostStats.prioritizedNoise = v);
        bool(b, "skyCells", true, "Skip per-block work in cells classified as air.", v -> BoostStats.skyCells = v);
        bool(b, "ringShortcut", true, "Skip waiting for ring placements inside the calculated exclusion radius around the world origin.", v -> BoostStats.ringShortcut = v);
        bool(b, "lockFreeJigsaw", true, "Allow vanilla jigsaw structures such as villages to start generating in parallel.", v -> BoostStats.lockFreeJigsaw = v);
        bool(b, "lockFreeVanillaStructures", true, "Skip start locks for selected vanilla and mod structures after compatibility checks.",
                v -> LockFreeStructures.enabled = v);
        bool(b, "layerCache", true, "Reuse column scans when placing features across terrain layers.", v -> BoostStats.layerCache = v);
        bool(b, "columnCache", true, "Cache repeated base-height queries to the vanilla noise generator.", v -> ColumnCache.enabled = v);
        bool(b, "fastBiomeSearch", true, "Skip intermediate biome lookups when the filter accepts every possible biome.", v -> BoostStats.fastBiomeSearch = v);
        b.pop().comment("Compatibility and small caches.").push("compat");
        bool(b, "lostCitiesTodo", true, "Delay Lost Cities follow-up work during ticks until the chunk and all eight neighbors are loaded.", v -> BoostStats.lostCitiesTodo = v);
        bool(b, "gameRuleCache", true, "Remember game-rule objects per world (values stay live).", v -> BoostStats.gameRuleCache = v);
        bool(b, "cacheVanillaLookup", true, "Reuse the vanilla registry lookup across requests.",
                v -> VanillaLookupCache.enabled = v);
        b.pop();
        SPEC = b.build();
    }

    private Config() {
    }

    public static void register() {
        LegacyNames.config("yunaboost-common.toml", "unium-common.toml");
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, SPEC, "unium-common.toml");
        FMLJavaModLoadingContext.get().getModEventBus().addListener((ModConfigEvent.Loading e) -> {
            if (e.getConfig().getSpec() != SPEC) return;
            Safety.run("config", () -> {
                APPLY.forEach(Runnable::run);
                LOGGER.info("Unium: config loaded (earlyStart={}, playerTicketSlots={}, asyncFeatures={})",
                        EarlyStart.mode, TicketGovernor.MAX, BoostStats.asyncFeatures);
            });
        });
    }

    private static boolean overridden(String key) {
        return System.getProperty("unium." + key) != null;
    }

    private static void bool(ForgeConfigSpec.Builder b, String key, boolean def, String comment, Consumer<Boolean> to) {
        ForgeConfigSpec.BooleanValue v = b.comment(comment).define(key, def);
        APPLY.add(() -> {
            if (!overridden(key)) to.accept(v.get());
        });
    }

    private static void integer(ForgeConfigSpec.Builder b, String key, int def, int min, int max, String comment, Consumer<Integer> to) {
        ForgeConfigSpec.IntValue v = b.comment(comment).defineInRange(key, def, min, max);
        APPLY.add(() -> {
            if (!overridden(key)) to.accept(v.get());
        });
    }

    private static void string(ForgeConfigSpec.Builder b, String key, String def, String comment, String values, Consumer<String> to) {
        ForgeConfigSpec.ConfigValue<String> v = b.comment(comment, values).define(key, def);
        APPLY.add(() -> {
            if (!overridden(key)) to.accept(v.get());
        });
    }
}
