package space.yuna.boost;

import java.util.Set;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;

public final class Companion {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Unium");
    private static final Set<String> C2ME_IDS = Set.of("c2me", "c2meforge", "c2mef");
    private static final boolean FIX_ONLY = Boolean.getBoolean("unium.companionFixOnly");
    private static final String CELLPROOF_CONFIG = "c2me-opts-worldgen-cellproof.mixins.json", CELLPROOF_MIXIN = "MixinNoiseChunkCellProof";
    private static final DefaultArtifactVersion CELLPROOF_REDIRECT_INTRODUCED = new DefaultArtifactVersion("0.2.0-forge.7");
    private static final DefaultArtifactVersion CELLPROOF_REDIRECT_FIXED = new DefaultArtifactVersion("0.2.0-forge.9.9.6");
    /** Also suppress repeated bind failures when companionFixOnly is enabled. */
    private static final boolean FIX_MUTE = Boolean.getBoolean("unium.companionFixMute");
    private static final java.util.concurrent.atomic.LongAdder bindFailures = new java.util.concurrent.atomic.LongAdder();
    private static volatile Boolean on, c2me;
    /** Set by settleClash before selecting Unium mixins. */
    private static volatile boolean leading;
    private static final Set<String> LEAD_VERSIONS = Set.of("0.2.0-forge.9.9.5");
    /** An empty set removes the entire C2ME config in leading mode. */
    private static final java.util.Map<String, Set<String>> LEAD_DROPS = java.util.Map.of(
            "c2me-threading-worldgen.mixins.json", Set.of(),
            "c2me-notickvd.mixins.json", Set.of(),
            CELLPROOF_CONFIG, Set.of(),
            "c2me-opts-scheduling.mixins.json", Set.of(
                    "idle_tasks.autosave.disable_vanilla_mid_tick_autosave.MixinThreadedAnvilChunkStorage",
                    "idle_tasks.autosave.enhanced_autosave.MixinChunk", "idle_tasks.autosave.enhanced_autosave.MixinMinecraftServer",
                    "idle_tasks.autosave.enhanced_autosave.MixinThreadedAnvilChunkStorage", "idle_tasks.autosave.enhanced_autosave.MixinWorldChunk",
                    "mid_tick_chunk_tasks.MixinMinecraftServer", "mid_tick_chunk_tasks.MixinServerChunkManager",
                    "mid_tick_chunk_tasks.MixinServerWorld", "mid_tick_chunk_tasks.MixinWorld"),
            "c2me-opts-allocs.mixins.json", Set.of("object_pooling_caching.MixinConfiguredFeature",
                    "surfacebuilder.MixinMaterialRuleContext", "surfacebuilder.MixinMaterialRulesSequenceBlockStateRule"),
            "c2me-opts-chunk-access.mixins.json", Set.of("region_capture.MixinChunkStatus"));

    /** Unium mixins allowed when C2ME keeps scheduling. */
    static final Set<String> MIXINS = Set.of(
            "BiomeManagerAccessor", "BiomeManagerFastMixin", "ClimateRTreeFlatMixin", "ClimateSamplerMemoMixin", "SurfaceSystemBiomeMixin",
            "TagKeyMixin", "HolderReferenceTagMixin",
            "BeardifierAccessor", "BeardifierZeroMixin",
            "GameRulesMixin", "GameRulesKeyMixin", "FlowingFluidOcclusionMixin",
            "BiomeSourceMixin", "ConcentricRingsPlacementMixin", "ChunkGeneratorStructureStateAccessor",
            "VanillaRegistriesMixin", "CountOnEveryLayerPlacementMixin", "PalettedContainerPackMixin",
            "NmtmsDataMixin", "NoiseChunkBindLogMixin", "ZetaEventBusMixin", "BalmConfigMixin", "IntegratedApiPieceCountsMixin",
            "MoogsPieceCountsMixin", "EndDragonFightMixin", "ServerChunkCacheInvoker", "HandshakeSentListMixin", "ConnectionFaultLogMixin",

            "PlayerChunkPacketsMixin", "ChunkMapAccessor", "ClientChunkCachePreviewMixin", "ClientPacketListenerPreviewMixin",
            "LevelRendererFlightMixin", "FarsightPreviewMixin", "FarsightEventsMixin", "FarsightDiskPreviewMixin",
            "XaeroMapPreviewMixin", "JourneyMapPreviewMixin",
            "FtbChunksPreviewMixin", "BobbyPreviewMixin", "FlywheelPageBoundsMixin", "XenonInitialBuildMixin",

            "FlightNoWaitMixin", "MovePlayerZoneMixin", "FlightBlockCollisionsMixin", "FlightMovementStatisticsMixin",
            "FlightFallSupportMixin", "FlightQuarkLaddersMixin", "FlightAetherReduxMixin", "FlightAetherReduxClientMixin",
            "CompanionChunkWaitsMixin");
    private static final String BIND_LOG_MIXIN = "NoiseChunkBindLogMixin";

    public static final java.util.concurrent.atomic.LongAdder waitsSeen = new java.util.concurrent.atomic.LongAdder();
    static final Set<String> FIXES = Set.of(
            "ZetaEventBusMixin", "BalmConfigMixin", "IntegratedApiPieceCountsMixin", "MoogsPieceCountsMixin");

    private Companion() {
    }

    private static boolean dhFixesOnly() {
        Boolean v = dhFixes;
        if (v == null) {
            v = c2mePresent() && !Boolean.getBoolean("unium.leadWithDistantHorizons")
                    && !"companion".equals(System.getProperty("unium.distantHorizonsMode"))
                    && net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("distanthorizons") != null;
            dhFixes = v;
        }
        return v;
    }

    private static volatile Boolean dhFixes;

    public static boolean fixesOnly() {
        return on() && dhFixesOnly();
    }

    public static boolean on() {
        Boolean v = on;
        if (v == null) on = v = !leading && !"false".equals(System.getProperty("unium.companion")) && c2mePresent();
        return v;
    }

    public static boolean leading() {
        return leading;
    }

    private static boolean mayLead() {
        if (FIX_ONLY || "false".equals(System.getProperty("unium.companionLead"))) return false;
        var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
        if (mods.getModFileById("distanthorizons") != null && !Boolean.getBoolean("unium.leadWithDistantHorizons")) {
            LOGGER.info("Unium: Distant Horizons is installed: C2ME keeps the chunk scheduling, Unium {}",
                    dhFixesOnly() ? "only adds its fixes" : "runs as its companion");
            return false;
        }
        if (net.minecraftforge.fml.loading.FMLLoader.getDist().isClient()) {
            if (!Boolean.getBoolean("unium.leadInClient")) {
                LOGGER.info("Unium: client with C2ME: C2ME keeps the chunk scheduling of the integrated server, Unium runs as its companion");
                return false;
            }
        } else if (!Boolean.getBoolean("unium.leadOnServer")) {
            LOGGER.info("Unium: dedicated server with C2ME: C2ME keeps the chunk scheduling, Unium runs as its companion"
                    + " (-Dunium.leadOnServer=true: Unium schedules, more chunks per second, heavier server ticks in fast flights)");
            return false;
        }
        for (String id : C2ME_IDS) {
            var file = mods.getModFileById(id);
            if (file == null) continue;
            String version = file.getMods().stream().filter(m -> m.getModId().equals(id)).map(m -> m.getVersion().toString()).findFirst().orElse("?");
            if (LEAD_VERSIONS.contains(version)) return true;
            LOGGER.info("Unium: C2ME {} not tested for leading: Unium runs as its companion", version);
            return false;
        }
        return false;
    }

    /** Edit validated, loaded mixin lists because C2ME controls when config switches are read. */
    @SuppressWarnings("unchecked")
    private static boolean leaveOut(java.util.List<org.spongepowered.asm.mixin.extensibility.IMixinConfig> all) throws ReflectiveOperationException {
        java.util.Map<java.util.List<String>, Set<String>> lists = new java.util.IdentityHashMap<>();
        java.util.Set<String> found = new java.util.HashSet<>();
        for (org.spongepowered.asm.mixin.extensibility.IMixinConfig config : all) {
            Set<String> drop = LEAD_DROPS.get(config.getName());
            if (drop == null) continue;
            for (String field : new String[] {"mixinClasses", "mixinClassesClient", "mixinClassesServer"}) {
                java.lang.reflect.Field f = config.getClass().getDeclaredField(field);
                f.setAccessible(true);
                java.util.List<String> names = (java.util.List<String>) f.get(config);
                if (names != null) lists.put(names, drop);
                if (names != null) for (String n : drop) if (names.contains(n)) found.add(config.getName() + "/" + n);
            }
            if (drop.isEmpty()) found.add(config.getName());
        }
        int expected = 0;
        for (var e : LEAD_DROPS.entrySet()) expected += e.getValue().isEmpty() ? 1 : e.getValue().size();
        if (found.size() != expected) {
            LOGGER.warn("Unium: C2ME's mixin configs are not as expected ({} of {} found): Unium runs as its companion", found.size(), expected);
            return false;
        }
        int left = 0;
        for (var e : lists.entrySet()) {
            int before = e.getKey().size();
            if (e.getValue().isEmpty()) e.getKey().clear();
            else e.getKey().removeAll(e.getValue());
            left += before - e.getKey().size();
        }
        LOGGER.info("Unium schedules chunks next to C2ME: left out {} of C2ME's mixins (threaded generation, no-tick view distance, cell proofs, enhanced autosave, mid-tick tasks and {} that overwrite what Unium hooks)", left, 4);
        return true;
    }

    static boolean c2mePresent() {
        Boolean v = c2me;
        if (v == null) {
            boolean found = false;
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            for (String id : C2ME_IDS) found |= mods.getModFileById(id) != null;
            c2me = v = found;
        }
        return v;
    }

    static boolean applies(String mixinClassName) {
        String name = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        if (!on()) return !BIND_LOG_MIXIN.equals(name) || leading;
        if (FIX_ONLY) return FIX_MUTE && BIND_LOG_MIXIN.equals(name);
        if (dhFixesOnly()) return FIXES.contains(name);
        return MIXINS.contains(name);
    }

    /** Legacy C2ME Forge and ByePregen redirect the same call. Forge 9.9.6 uses a wrapper. */
    @SuppressWarnings("unchecked")
    static void settleClash() {
        try {
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            if (!c2mePresent() || "false".equals(System.getProperty("unium.companion"))) return;
            boolean lead = mayLead();
            var c2meForge = mods.getModFileById("c2meforge");
            boolean legacyClash = mods.getModFileById("byepregen") != null && c2meForge != null
                    && c2meForge.getMods().stream().filter(mod -> mod.getModId().equals("c2meforge"))
                    .map(mod -> mod.getVersion()).anyMatch(version -> version.toString().startsWith("0.2.0-forge.")
                            && version.compareTo(CELLPROOF_REDIRECT_INTRODUCED) >= 0
                            && version.compareTo(CELLPROOF_REDIRECT_FIXED) < 0);
            if (!legacyClash && !lead) return;
            java.util.List<org.spongepowered.asm.mixin.extensibility.IMixinConfig> all = new java.util.ArrayList<>();
            for (org.spongepowered.asm.mixin.transformer.Config config : org.spongepowered.asm.mixin.Mixins.getConfigs()) all.add(config.getConfig());
            Object transformer = org.spongepowered.asm.mixin.MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
            java.lang.reflect.Field processor = transformer.getClass().getDeclaredField("processor");
            processor.setAccessible(true);
            Object mixinProcessor = processor.get(transformer);
            java.lang.reflect.Field pending = mixinProcessor.getClass().getDeclaredField("pendingConfigs");
            pending.setAccessible(true);
            all.addAll((java.util.List<org.spongepowered.asm.mixin.extensibility.IMixinConfig>) pending.get(mixinProcessor));
            if (lead && leaveOut(all)) {
                leading = true;
                return; // Leading mode already removed the conflicting cell-proof redirect.
            }
            if (!legacyClash) return;
            for (org.spongepowered.asm.mixin.extensibility.IMixinConfig mixinConfig : all) {
                if (!CELLPROOF_CONFIG.equals(mixinConfig.getName())) continue;
                java.lang.reflect.Field list = mixinConfig.getClass().getDeclaredField("mixinClasses");
                list.setAccessible(true);
                java.util.List<String> names = (java.util.List<String>) list.get(mixinConfig);
                if (names != null && names.remove(CELLPROOF_MIXIN)) {
                    LOGGER.info("Unium: C2ME and ByePregen redirect the same call in NoiseChunk: left out C2ME's {} so that both work in any order", CELLPROOF_MIXIN);
                } else {
                    LOGGER.warn("Unium: C2ME's {} was not in its config, the C2ME / ByePregen clash is not settled", CELLPROOF_MIXIN);
                }
                return;
            }
            LOGGER.info("Unium: C2ME's {} not found ({} configs): nothing to settle with ByePregen", CELLPROOF_CONFIG, all.size());
        } catch (Throwable t) {
            LOGGER.warn("Unium: could not settle the C2ME / ByePregen clash", t);
        }
    }

    /** C2ME's density compiler can repeatedly prevent binding while fallback remains available. */
    public static void bindFailure(org.slf4j.Logger logger, String message, Throwable failure) {
        bindFailures.increment();
        if (bindFailures.sum() == 1L) logger.warn(message + " (Unium logs this only once: C2ME's density compiler is in use)", failure);
    }

    public static String summary() {
        return "companion of C2ME: " + Lod.summary() + ", server thread waits for chunks seen " + waitsSeen.sum() + ", " + FlightZone.summary() + ", " + TagKeyFast.summary() + ", " + BiomeZoomFast.summary() + ", " + BiomeZoomGrid.summary() + ", " + FlatClimate.summary() + ", " + ClimateMemo.summary() + ", " + BeardZero.summary()
                + ", " + SavePack.summary() + ", " + EndScan.summary() + ", column evaluator bind failures not logged " + bindFailures.sum();
    }
}
