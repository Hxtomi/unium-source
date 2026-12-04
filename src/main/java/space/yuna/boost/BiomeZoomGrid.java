package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import space.yuna.boost.mixin.BiomeManagerAccessor;

public final class BiomeZoomGrid implements Function<BlockPos, Holder<Biome>> {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.biomeZoomGrid"));
    private static volatile boolean broken;

    private static final boolean CHECK_ALL = Boolean.getBoolean("unium.biomeZoomGridCheckAll") || BoostStats.verify;
    public static final LongAdder answers = new LongAdder(), uniform = new LongAdder(), checked = new LongAdder();

    /* Includes biome zoom's extra quart column at each edge. */
    private static final int W = 6;
    private static final int WW = W * W;
    /* Matches BiomeZoomFast.corner. Bits 2, 1 and 0 select the next x, y and z cells. */
    private static final int[] CORNER_OFFSET = {0, W, WW, WW + W, 1, 1 + W, 1 + WW, 1 + WW + W};

    private final BiomeManager manager;
    private final BiomeManager.NoiseBiomeSource source;
    private final Function<BlockPos, Holder<Biome>> vanilla;
    private final long seed;
    private final int qx0, qz0, qy0, ny;
    private final Holder<Biome>[] cells;
    private final BlockPos.MutableBlockPos check = new BlockPos.MutableBlockPos();
    private int lastIdx = -1;
    private Holder<Biome> lastUniform;
    private int calls;
    private int localUniform;

    @SuppressWarnings("unchecked")
    private BiomeZoomGrid(BiomeManager manager, Function<BlockPos, Holder<Biome>> vanilla, ChunkAccess chunk) {
        this.manager = manager;
        this.source = ((BiomeManagerAccessor) manager).unium$source();
        this.vanilla = vanilla;
        this.seed = ((BiomeManagerAccessor) manager).unium$zoomSeed();
        this.qx0 = (chunk.getPos().getMinBlockX() - 2) >> 2;
        this.qz0 = (chunk.getPos().getMinBlockZ() - 2) >> 2;
        // Include the quart cell above the highest sampled block.
        this.qy0 = (chunk.getMinBuildHeight() - 2) >> 2;
        this.ny = ((chunk.getMaxBuildHeight() - 1 - 2) >> 2) + 1 - this.qy0 + 1;
        this.cells = (Holder<Biome>[]) new Holder[WW * this.ny];
    }

    public static Function<BlockPos, Holder<Biome>> wrap(BiomeManager manager, Function<BlockPos, Holder<Biome>> vanilla, ChunkAccess chunk) {
        if (!ENABLED || broken || manager == null || chunk == null) return vanilla;
        Class<?> type = manager.getClass();
        if (type == BiomeManager.class ? !foreignMixinsOk() : !(BYE_PREGEN.equals(type.getName()) && foreignMixinsOkWithByePregen())) return vanilla;
        return new BiomeZoomGrid(manager, vanilla, chunk);
    }

    private static final String BYE_PREGEN = "com.moepus.byepregen.worldgen.biome.SurfaceBiomeManager";
    private static volatile Boolean foreignOk, foreignOkByePregen;
    public static volatile String blockedBy;

    private static boolean foreignMixinsOk() {
        Boolean ok = foreignOk;
        if (ok != null) return ok;
        synchronized (BiomeZoomGrid.class) {
            if (foreignOk != null) return foreignOk;
            String by = null;
            try {
                for (String target : new String[] {"net/minecraft/world/level/levelgen/SurfaceSystem", "net/minecraft/world/level/biome/BiomeManager"}) {
                    org.spongepowered.asm.mixin.transformer.ClassInfo info = org.spongepowered.asm.mixin.transformer.ClassInfo.fromCache(target);
                    if (info == null) continue;
                    for (org.spongepowered.asm.mixin.extensibility.IMixinInfo mixin : info.getAppliedMixins()) {
                        String name = mixin.getClassName();
                        if (name.startsWith("space.yuna.boost.")) continue;
                        org.spongepowered.asm.mixin.transformer.ClassInfo mi = org.spongepowered.asm.mixin.transformer.ClassInfo.forName(name.replace('.', '/'));
                        if (target.endsWith("BiomeManager") && mi != null && mi.isInterface()) continue;
                        by = name;
                        break;
                    }
                    if (by != null) break;
                }
            } catch (Throwable t) {
                by = "mixin info unavailable";
            }
            blockedBy = by;
            if (by != null) LOGGER.info("Unium: surface biome grid off, {} changes surface biome lookups", by);
            foreignOk = by == null;
            return foreignOk;
        }
    }

    private static boolean foreignMixinsOkWithByePregen() {
        Boolean ok = foreignOkByePregen;
        if (ok != null) return ok;
        synchronized (BiomeZoomGrid.class) {
            if (foreignOkByePregen != null) return foreignOkByePregen;
            String by = null;
            try {
                org.spongepowered.asm.mixin.transformer.ClassInfo info = org.spongepowered.asm.mixin.transformer.ClassInfo.fromCache("net/minecraft/world/level/levelgen/SurfaceSystem");
                if (info != null) {
                    for (org.spongepowered.asm.mixin.extensibility.IMixinInfo mixin : info.getAppliedMixins()) {
                        String name = mixin.getClassName();
                        if (name.startsWith("space.yuna.boost.") || name.startsWith("com.moepus.byepregen.") || name.startsWith("org.embeddedt.modernfix.")) continue;
                        by = name;
                        break;
                    }
                }
            } catch (Throwable t) {
                by = "mixin info unavailable";
            }
            if (by != null) {
                blockedBy = by;
                LOGGER.info("Unium: surface biome grid off, {} changes surface biome lookups", by);
            }
            foreignOkByePregen = by == null;
            return foreignOkByePregen;
        }
    }

    private Holder<Biome> fetch(int index, int qx, int qy, int qz) {
        Holder<Biome> h = this.cells[index];
        if (h == null) this.cells[index] = h = this.source.getNoiseBiome(qx, qy, qz);
        return h;
    }

    @Override
    public Holder<Biome> apply(BlockPos pos) {
        if (broken) return this.vanilla.apply(pos);
        int i = pos.getX() - 2, j = pos.getY() - 2, k = pos.getZ() - 2;
        int l = i >> 2, i1 = j >> 2, j1 = k >> 2;
        int dx = l - this.qx0, dy = i1 - this.qy0, dz = j1 - this.qz0;
        if (dx < 0 || dx + 1 >= W || dz < 0 || dz + 1 >= W || dy < 0 || dy + 1 >= this.ny) {
            return this.vanilla.apply(pos);
        }
        int idx = (dy * W + dz) * W + dx;
        Holder<Biome> result;
        if (idx == this.lastIdx) {
            Holder<Biome> u = this.lastUniform;
            if (u != null) {
                this.localUniform++;
                result = u;
            } else {
                result = this.cells[idx + CORNER_OFFSET[BiomeZoomFast.corner(this.seed, i, j, k)]];
            }
        } else {
            Holder<Biome>[] c = this.cells;
            Holder<Biome> c0 = c[idx];
            if (c0 == null) c0 = fetch(idx, l, i1, j1);
            Holder<Biome> c1 = c[idx + 1];
            if (c1 == null) c1 = fetch(idx + 1, l + 1, i1, j1);
            Holder<Biome> c2 = c[idx + W];
            if (c2 == null) c2 = fetch(idx + W, l, i1, j1 + 1);
            Holder<Biome> c3 = c[idx + 1 + W];
            if (c3 == null) c3 = fetch(idx + 1 + W, l + 1, i1, j1 + 1);
            Holder<Biome> c4 = c[idx + WW];
            if (c4 == null) c4 = fetch(idx + WW, l, i1 + 1, j1);
            Holder<Biome> c5 = c[idx + 1 + WW];
            if (c5 == null) c5 = fetch(idx + 1 + WW, l + 1, i1 + 1, j1);
            Holder<Biome> c6 = c[idx + WW + W];
            if (c6 == null) c6 = fetch(idx + WW + W, l, i1 + 1, j1 + 1);
            Holder<Biome> c7 = c[idx + 1 + WW + W];
            if (c7 == null) c7 = fetch(idx + 1 + WW + W, l + 1, i1 + 1, j1 + 1);
            this.lastIdx = idx;
            if (c1 == c0 && c2 == c0 && c3 == c0 && c4 == c0 && c5 == c0 && c6 == c0 && c7 == c0) {
                this.lastUniform = c0;
                this.localUniform++;
                result = c0;
            } else {
                this.lastUniform = null;
                result = c[idx + CORNER_OFFSET[BiomeZoomFast.corner(this.seed, i, j, k)]];
            }
        }
        int n = ++this.calls;
        if ((n & 255) == 0) {
            answers.add(256L);
            int lu = this.localUniform;
            if (lu != 0) {
                uniform.add(lu);
                this.localUniform = 0;
            }
        }
        if (CHECK_ALL || n <= 64 || (n & 4095) == 0) {
            checked.increment();
            Holder<Biome> v = this.manager.getBiome(this.check.set(pos));
            if (v != result) {
                broken = true;
                LOGGER.warn("Unium: surface biome grid disagrees with BiomeManager at {} ({} vs {}); switched off", pos, result, v);
                return v;
            }
        }
        return result;
    }

    public static String summary() {
        if (!ENABLED) return "surface biome grid off";
        if (blockedBy != null) return "surface biome grid off (" + blockedBy + ")";
        long a = answers.sum();
        return "surface biome grid " + (broken ? "switched off (disagreed), " : "") + a + " answers (" + (a == 0 ? 0 : uniform.sum() * 100 / a) + " % uniform, " + checked.sum() + " checked)";
    }
}
