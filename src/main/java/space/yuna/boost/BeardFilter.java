package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import space.yuna.boost.mixin.BeardifierInvoker;

/* Skip only zero terms and preserve the remaining summation order. */
public final class BeardFilter {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.beardFilter"));
    public static final boolean CHECK = Boolean.getBoolean("unium.beardFilterCheck");
    public static final LongAdder regions = new LongAdder(), kept = new LongAdder(), dropped = new LongAdder(), checkedTerms = new LongAdder(), checkFailed = new LongAdder();

    private BeardFilter() {
    }

    /* Regions span 4 x 8 x 4 blocks. */
    public static long region(int x, int y, int z) {
        return ((long) (x >> 2) & 0x3FFFFFL) << 42 | ((long) (y >> 3) & 0xFFFFFL) << 22 | (long) (z >> 2) & 0x3FFFFFL;
    }

    public static boolean keep(Beardifier.Rigid r, int bx, int by, int bz) {
        TerrainAdjustment a = r.terrainAdjustment();
        if (a == TerrainAdjustment.NONE) return false;
        BoundingBox b = r.box();
        int i1 = Math.max(0, Math.max(b.minX() - (bx + 3), bx - b.maxX()));
        int j1 = Math.max(0, Math.max(b.minZ() - (bz + 3), bz - b.maxZ()));
        int k1 = b.minY() + r.groundLevelDelta();
        int lo = by - k1, hi = by + 7 - k1;
        if (a == TerrainAdjustment.BURY) return i1 < 6 && j1 < 6 && lo <= 12 && hi >= -12;
        if (a == TerrainAdjustment.BEARD_THIN) return i1 <= 11 && j1 <= 11 && lo <= 11 && hi >= -12;
        if (a == TerrainAdjustment.BEARD_BOX) return i1 <= 11 && j1 <= 11 && Math.max(0, Math.max(k1 - (by + 7), by - b.maxY())) <= 11;
        return true; // Keep unknown terrain adjustments for vanilla to evaluate.
    }

    public static boolean keep(JigsawJunction j, int bx, int by, int bz) {
        int sx = j.getSourceX(), sy = j.getSourceGroundY(), sz = j.getSourceZ();
        return bx - sx <= 11 && bx + 3 - sx >= -12 && by - sy <= 11 && by + 7 - sy >= -12 && bz - sz <= 11 && bz + 3 - sz >= -12;
    }

    public static void checkDropped(Beardifier.Rigid r, int bx, int by, int bz) {
        BoundingBox b = r.box();
        TerrainAdjustment a = r.terrainAdjustment();
        for (int x = bx; x < bx + 4; x++)
            for (int y = by; y < by + 8; y++)
                for (int z = bz; z < bz + 4; z++) {
                    int i1 = Math.max(0, Math.max(b.minX() - x, x - b.maxX()));
                    int j1 = Math.max(0, Math.max(b.minZ() - z, z - b.maxZ()));
                    int k1 = b.minY() + r.groundLevelDelta();
                    int l1 = y - k1;
                    double term;
                    if (a == TerrainAdjustment.NONE) term = 0.0D;
                    else if (a == TerrainAdjustment.BURY) term = BeardifierInvoker.unium$bury(i1, l1, j1);
                    else if (a == TerrainAdjustment.BEARD_THIN) term = BeardifierInvoker.unium$beard(i1, l1, j1, l1) * 0.8D;
                    else term = BeardifierInvoker.unium$beard(i1, Math.max(0, Math.max(k1 - y, y - b.maxY())), j1, l1) * 0.8D;
                    checkedTerms.increment();
                    if (term != 0.0D && checkFailed.sum() < 5)
                        org.slf4j.LoggerFactory.getLogger("Unium").warn("Unium beard filter check: piece {} {} left out but adds {} at {},{},{}", b, a, term, x, y, z);
                    if (term != 0.0D) checkFailed.increment();
                }
    }

    public static void checkDropped(JigsawJunction j, int bx, int by, int bz) {
        for (int x = bx; x < bx + 4; x++)
            for (int y = by; y < by + 8; y++)
                for (int z = bz; z < bz + 4; z++) {
                    int dy = y - j.getSourceGroundY();
                    double term = BeardifierInvoker.unium$beard(x - j.getSourceX(), dy, z - j.getSourceZ(), dy) * 0.4D;
                    checkedTerms.increment();
                    if (term != 0.0D) checkFailed.increment();
                }
    }

    public static String summary() {
        if (!ENABLED) return "beard filter off";
        long k = kept.sum(), d = dropped.sum();
        return "beard filter: " + regions.sum() + " regions, " + k + " terms kept, " + d + " left out"
                + (CHECK ? " (checked " + checkedTerms.sum() + " left-out terms, " + checkFailed.sum() + " not 0)" : "");
    }
}
