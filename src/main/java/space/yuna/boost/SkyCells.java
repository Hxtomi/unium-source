package space.yuna.boost;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.material.MaterialRuleList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;
import space.yuna.boost.mixin.CacheAllInCellAccessor;
import space.yuna.boost.mixin.FluidStatusAccessor;
import space.yuna.boost.mixin.NoiseBasedAquiferAccessor;

/* Air from the first material rule ends the rule list. */
public final class SkyCells {
    public static final LongAdder cells = new LongAdder();
    public static final LongAdder skipped = new LongAdder();
    private static final String RULE_LAMBDA = "net.minecraft.world.level.levelgen.NoiseChunk$$Lambda";
    private static final String ORE_LAMBDA = "net.minecraft.world.level.levelgen.OreVeinifier$$Lambda";
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final Set<String> SAME_BEHAVIOUR = Set.of(
            "org.embeddedt.modernfix.common.mixin.perf.worldgen_allocation.MaterialRuleListMixin");
    private static volatile Boolean foreignOk;

    private SkyCells() {
    }

    public static boolean eligible(List<?> cellCaches, Aquifer aquifer, NoiseChunk.BlockStateFiller rule) {
        if (!BoostStats.skyCells || !foreignMixinsOk()) return false;
        if (aquifer == null || aquifer.getClass() != Aquifer.NoiseBasedAquifer.class || cellCaches.size() != 1) return false;
        if (!(rule instanceof MaterialRuleList list)) return false;
        var rules = list.materialRuleList();
        /* The air-cell test supports only the aquifer and optional ore-vein rules. */

        if (rules.isEmpty() || rules.size() > 2 || !rules.get(0).getClass().getName().startsWith(RULE_LAMBDA)) return false;
        return rules.size() == 1 || rules.get(1).getClass().getName().startsWith(ORE_LAMBDA);
    }

    private static boolean foreignMixinsOk() {
        Boolean ok = foreignOk;
        if (ok == null) {
            synchronized (SkyCells.class) {
                if (foreignOk == null) foreignOk = checkForeignMixins();
                ok = foreignOk;
            }
        }
        return ok;
    }

    private static boolean checkForeignMixins() {
        try {
            for (String cls : List.of("net/minecraft/world/level/levelgen/Aquifer$NoiseBasedAquifer", "net/minecraft/world/level/levelgen/material/MaterialRuleList")) {
                ClassInfo info = ClassInfo.fromCache(cls);
                if (info == null) continue;
                for (IMixinInfo mixin : info.getAppliedMixins()) {
                    String name = mixin.getClassName();
                    if (name.startsWith("space.yuna.boost.") || SAME_BEHAVIOUR.contains(name)) continue;
                    MixinFacts.skyCellsBlockedBy = name;
                    LOGGER.warn("Unium: sky cells off, {} changes {}", name, cls.replace('/', '.'));
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            MixinFacts.skyCellsBlockedBy = "mixin info unavailable";
            LOGGER.warn("Unium: sky cells off, cannot inspect other mods' mixins ({})", t.toString());
            return false;
        }
    }

    public static boolean provablyAir(Object cellCache, Aquifer aquifer, int x0, int y0, int z0, int width, int height) {
        cells.increment();
        for (double d : ((CacheAllInCellAccessor) cellCache).unium$values()) {
            if (d > 0.0) return false;
        }
        return aquiferAndLavaAir(aquifer, x0, y0, z0, width, height);
    }

    /* Requires nonpositive density and checks all candidates for the three nearest aquifers. */
    public static boolean aquiferAndLavaAir(Aquifer aquifer, int x0, int y0, int z0, int width, int height) {
        NoiseBasedAquiferAccessor acc = (NoiseBasedAquiferAccessor) aquifer;
        int x1 = x0 + width - 1, y1 = y0 + height - 1, z1 = z0 + width - 1;
        long[] locations = acc.unium$locationCache();
        int maxLevel = Integer.MIN_VALUE;
        for (int gx = Math.floorDiv(x0 - 5, 16), gxEnd = Math.floorDiv(x1 - 5, 16) + 1; gx <= gxEnd; gx++) {
            for (int gy = Math.floorDiv(y0 + 1, 12) - 1, gyEnd = Math.floorDiv(y1 + 1, 12) + 1; gy <= gyEnd; gy++) {
                for (int gz = Math.floorDiv(z0 - 5, 16), gzEnd = Math.floorDiv(z1 - 5, 16) + 1; gz <= gzEnd; gz++) {
                    int index = acc.unium$getIndex(gx, gy, gz);
                    long location = locations[index];
                    if (location == Long.MAX_VALUE) {
                        // Match vanilla's aquifer-cell positions.
                        RandomSource random = acc.unium$positionalRandom().at(gx, gy, gz);
                        location = BlockPos.asLong(gx * 16 + random.nextInt(10), gy * 12 + random.nextInt(9), gz * 16 + random.nextInt(10));
                        locations[index] = location;
                    }
                    maxLevel = Math.max(maxLevel, ((FluidStatusAccessor) (Object) acc.unium$getAquiferStatus(location)).unium$fluidLevel());
                    if (y0 < maxLevel + 6) return false;
                }
            }
        }
        Aquifer.FluidPicker picker = acc.unium$globalFluidPicker();
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    if (picker.computeFluid(x, y, z).at(y).is(Blocks.LAVA)) return false;
                }
            }
        }
        skipped.increment();
        return true;
    }
}
