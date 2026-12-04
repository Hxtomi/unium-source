package space.yuna.boost;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidStructure;
import net.minecraft.world.level.levelgen.structure.structures.IglooStructure;
import net.minecraft.world.level.levelgen.structure.structures.JungleTempleStructure;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFossilStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentStructure;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinStructure;
import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalStructure;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckStructure;
import net.minecraft.world.level.levelgen.structure.structures.SwampHutStructure;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionStructure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.transformer.Config;

/** Only listed exact classes skip start locks. Piece placement can still use shared mutable selectors. */
public final class LockFreeStructures {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final String PKG = "net.minecraft.world.level.levelgen.structure.structures.";
    /** Foreign mixins targeting these prefixes keep the structure's start lock. */
    private static final Map<Class<?>, List<String>> AUDITED = Map.ofEntries(
            Map.entry(BuriedTreasureStructure.class, List.of("BuriedTreasureStructure", "BuriedTreasurePieces")),
            Map.entry(DesertPyramidStructure.class, List.of("DesertPyramidStructure", "DesertPyramidPiece")),
            Map.entry(IglooStructure.class, List.of("IglooStructure", "IglooPieces")),
            Map.entry(JungleTempleStructure.class, List.of("JungleTempleStructure", "JungleTemplePiece")),
            Map.entry(MineshaftStructure.class, List.of("MineshaftStructure", "MineshaftPieces")),
            Map.entry(NetherFossilStructure.class, List.of("NetherFossilStructure", "NetherFossilPieces")),
            Map.entry(OceanMonumentStructure.class, List.of("OceanMonumentStructure", "OceanMonumentPieces")),
            Map.entry(OceanRuinStructure.class, List.of("OceanRuinStructure", "OceanRuinPieces")),
            Map.entry(RuinedPortalStructure.class, List.of("RuinedPortalStructure", "RuinedPortalPiece")),
            Map.entry(ShipwreckStructure.class, List.of("ShipwreckStructure", "ShipwreckPieces")),
            Map.entry(SwampHutStructure.class, List.of("SwampHutStructure", "SwampHutPiece")),
            Map.entry(WoodlandMansionStructure.class, List.of("WoodlandMansionStructure", "WoodlandMansionPieces")));
    private static final String IAPI = "com.craisinlord.integrated_api.", VALHELSIA = "com.stal111.valhelsia_structures.",
            MOWZIE = "com.bobmowzie.mowziesmobs.server.world.feature.structure.";

    private record ModAudit(String mod, String modId, String version, List<String> classes, List<String> code, String needsHook) {

        boolean auditedVersionInstalled() {
            var file = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById(modId);
            if (file == null) return false;
            String v = file.getMods().stream().filter(i -> i.getModId().equals(modId)).map(i -> i.getVersion().toString()).findFirst().orElse("?");
            if (version.equals(v)) return true;
            LOGGER.info("Unium: {} {} not audited ({} was): its structures keep their lock", mod, v, version);
            return false;
        }
    }

    private static final List<ModAudit> AUDITED_MODS = List.of(
            // Per-call starts still require guarded shared piece-count caches.
            new ModAudit("Integrated API", "integrated_api", "1.5.3+1.20.1-forge", List.of(IAPI + "world.structures.JigsawStructure",
                    IAPI + "world.structures.ModAdaptiveStructure", IAPI + "world.structures.NetherJigsawStructure",
                    IAPI + "world.structures.OverLavaNetherStructure", IAPI + "world.structures.BiomeFacingStructure",
                    IAPI + "world.structures.OptionalDependencyStructure"),
                    List.of(IAPI + "world.", IAPI + "misc.structurepiececounter.", IAPI + "utils."), "lockPieceCountCaches"),
            // Assumes unchanged start pools. Invalid ranges touch UniformHeight's shared warning set.
            new ModAudit("Valhelsia Structures", "valhelsia_structures", "1.20.1-1.1.2", List.of(VALHELSIA + "common.world.structures.ValhelsiaJigsawStructure"),
                    List.of(VALHELSIA + "common.world.", VALHELSIA + "utils."), null),
            // Starts read static tables; the monastery's Placer is per call.
            new ModAudit("Mowzie's Mobs", "mowziesmobs", "1.8.2", List.of(MOWZIE + "WroughtnautChamberStructure",
                    MOWZIE + "UmvuthanaGroveStructure", MOWZIE + "MonasteryStructure", MOWZIE + "FrostmawStructure"),
                    List.of(MOWZIE), null));

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.lockFreeVanillaStructures"));
    public static final AtomicInteger unlocked = new AtomicInteger();
    private static volatile Set<Class<?>> allowed;

    private LockFreeStructures() {
    }

    public static boolean lockFree(Structure structure) {
        if (!enabled) return false;
        Set<Class<?>> a = allowed;
        if (a == null) a = init();
        if (!a.contains(structure.getClass())) return false;
        unlocked.incrementAndGet();
        return true;
    }

    private static synchronized Set<Class<?>> init() {
        if (allowed != null) return allowed;
        Set<Class<?>> ok = new HashSet<>(AUDITED.keySet());
        Map<ModAudit, Set<Class<?>>> mods = new java.util.LinkedHashMap<>();
        for (ModAudit m : AUDITED_MODS) {
            if (m.needsHook() != null && !Wiring.CALLED.contains(m.needsHook())) continue;
            if (!m.auditedVersionInstalled()) continue;
            Set<Class<?>> found = new HashSet<>();
            for (String name : m.classes()) {
                try {
                    found.add(Class.forName(name, false, LockFreeStructures.class.getClassLoader()));
                } catch (Throwable notInstalled) {

                }
            }
            if (!found.isEmpty()) mods.put(m, found);
        }
        try {
            for (Config config : Mixins.getConfigs()) {
                IMixinConfig c = config.getConfig();
                String pkg = c.getMixinPackage();
                if (pkg != null && pkg.startsWith("space.yuna.boost")) continue;
                for (String target : c.getTargets()) {
                    String t = target.replace('/', '.');
                    for (java.util.Iterator<ModAudit> it = mods.keySet().iterator(); it.hasNext(); ) {
                        ModAudit m = it.next();
                        if (m.code().stream().anyMatch(t::startsWith)) {
                            LOGGER.info("Unium: {}'s structures keep their lock ({} changes {})", m.mod(), c.getName(), t);
                            it.remove();
                        }
                    }
                    if (!t.startsWith(PKG)) continue;
                    for (Map.Entry<Class<?>, List<String>> e : AUDITED.entrySet()) {
                        for (String prefix : e.getValue()) {
                            if (t.startsWith(PKG + prefix) && ok.remove(e.getKey())) {
                                LOGGER.info("Unium: {} keeps its structure lock ({} changes {})",
                                        e.getKey().getSimpleName(), c.getName(), t);
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            ok.clear();
            mods.clear();
            LOGGER.warn("Unium: vanilla structures keep their lock, cannot inspect other mods' mixins ({})", t.toString());
        }
        for (Map.Entry<ModAudit, Set<Class<?>>> e : mods.entrySet()) {
            ok.addAll(e.getValue());
            LOGGER.info("Unium: {} of {}'s structure types start without a lock", e.getValue().size(), e.getKey().mod());
        }
        allowed = Set.copyOf(ok);
        return allowed;
    }

    public static String summary() {
        return "audited structure starts without lock (vanilla and audited mods): " + unlocked.get() + (enabled ? "" : " (off)");
    }
}
