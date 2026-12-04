package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/* Skipped cells must leave positions, fractions and cache_once as the block loop would. */
public final class CellDriver {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.cellDriver"));

    public static final boolean BEARD_SKIP = !"false".equals(System.getProperty("unium.beardSkip"));

    public static final LongAdder chunks = new LongAdder();
    public static final LongAdder skyCellsSkipped = new LongAdder();
    public static final LongAdder beardCells = new LongAdder();
    public static volatile String blockedBy;
    private static volatile Boolean foreignOk;

    private CellDriver() {
    }

    public interface Host {

        void unium$drive(ChunkAccess chunk, int cellMinY, int cellCountY, BlockState defaultBlock, Heightmap oceanFloor, Heightmap worldSurface);

        /* Returns false when the caller must use vanilla's cell fill. */
        boolean unium$fillInterpolatorCell(double[] values, double n000, double n100, double n010, double n110,
                                           double n001, double n101, double n011, double n111);

        /* Zero selects stored vanilla values. Nonzero stamps identify the current block. */
        long unium$lazyStamp();

        double unium$fy();

        double unium$fx();

        double unium$fz();

        boolean unium$isFillingCell();

        /* Upper 16 bits hold inCellY, lower 16 hold inCellX. */
        int unium$fillYXKey();

        double unium$fillDx();

        double unium$fillDy();

        double unium$fillDz();
    }

    public interface Lazy {
        void unium$bind(Host host);
    }

    public interface SkyFlag {
        boolean unium$skyCell();
    }

    public static boolean active() {
        return ENABLED && !NoiseShare.off() && foreignOk() && !c2me();
    }

    private static volatile Boolean c2me;

    /* C2ME's compiler can read interpolator values before lazy updates. */
    private static boolean c2me() {
        Boolean v = c2me;
        if (v == null) {
            v = Companion.c2mePresent();
            if (v) LOGGER.info("Unium: cell driver off next to C2ME (its compiled density functions read the interpolators themselves)");
            c2me = v;
        }
        return v;
    }

    private static final java.util.Map<net.minecraft.world.level.levelgen.NoiseRouter, Boolean> KNOWN =
            java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());
    public static volatile String unknownRouter;

    private static final java.util.regex.Pattern COMPILED = java.util.regex.Pattern.compile("(?i)compiled|[.]dfc[.]|c2me|byepregen");

    /* Compiler detection is name-based and permits other unknown function types. */
    public static boolean router(net.minecraft.world.level.levelgen.NoiseRouter router) {
        Boolean ok = KNOWN.get(router);
        if (ok == null) {
            String unknown = NoiseShare.unknownTypes(router);
            ok = unknown == null || !COMPILED.matcher(unknown).find();
            KNOWN.put(router, ok);
            if (!ok && unknownRouter == null) {
                unknownRouter = unknown;
                LOGGER.info("Unium: cell driver off for a router with compiled density functions ({}): vanilla's NOISE walk", unknown);
            }
        }
        return ok;
    }

    public static boolean beardSkip() {
        return BEARD_SKIP && !NoiseShare.off() && foreignOk();
    }

    public static final boolean FAST_CELL_FILL = !"false".equals(System.getProperty("unium.fastCellFill"));

    public static boolean fastCellFill() {
        return FAST_CELL_FILL && !NoiseShare.off() && foreignOk();
    }

    private static boolean foreignOk() {
        Boolean ok = foreignOk;
        if (ok == null) {
            synchronized (CellDriver.class) {
                if (foreignOk == null) {
                    String by = null;
                    try {
                        for (String c : new String[] {"net/minecraft/world/level/levelgen/NoiseChunk", "net/minecraft/world/level/levelgen/NoiseChunk$NoiseInterpolator",
                                "net/minecraft/world/level/levelgen/NoiseBasedChunkGenerator"}) {
                            ClassInfo info = ClassInfo.fromCache(c);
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
                    if (by != null) LOGGER.warn("Unium: cell driver off, {} changes the NOISE walk", by);
                    blockedBy = by;
                    foreignOk = by == null;
                }
                ok = foreignOk;
            }
        }
        return ok;
    }

    public static String summary() {
        return "cell driver " + (ENABLED ? chunks.sum() + " chunks, " + skyCellsSkipped.sum() + " sky cells not walked" : "off")
                + ", zero beardifier " + (BEARD_SKIP ? "skipped in " + beardCells.sum() + " cells" : "evaluated")
                + (blockedBy != null ? " (off: " + blockedBy + ")" : "")
                + (unknownRouter != null ? " (vanilla walk for routers with compiled functions: " + unknownRouter + ")" : "");
    }
}
