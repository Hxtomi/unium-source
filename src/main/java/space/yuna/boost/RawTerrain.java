package space.yuna.boost;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.material.Fluids;
import space.yuna.boost.mixin.ChunkAccessNoiseAccessor;
import space.yuna.boost.mixin.NoiseChunkRawAccessor;
import space.yuna.boost.mixin.NoiseGeneratorFillInvoker;
import space.yuna.boost.mixin.NoiseGeneratorRawAccessor;

/* Previews omit carvers, features, structure adjustment and old-terrain blending. */
final class RawTerrain {

    static volatile boolean enabled = !"false".equals(System.getProperty("unium.lodRaw")) && !Companion.on();
    /* Queue-delay budget used by the height-only fallback. */
    static final double WAIT_MS = TicketGovernor.number("unium.lodRawWaitMs", 40);
    static final LongAdder coarseInstead = new LongAdder();

    static final java.util.concurrent.atomic.AtomicInteger running = new java.util.concurrent.atomic.AtomicInteger();

    private static volatile double recentMs = 6;

    static int backlogLimit() {
        return (int) Mth.clamp(Lod.THREADS * WAIT_MS / Math.max(1, recentMs), Lod.THREADS, Lod.MAX_PENDING / 2);
    }

    // Preliminary surface heights can lie below the final coast surface.

    static boolean nearWaterline(LodTerrain.Shape shape, int[] range) {
        return range != null && !shape.fluid.isAir()
                && range[0] <= shape.seaLevel + 4 && range[1] >= shape.seaLevel - 16;
    }

    static boolean tryAcquire(int limit) {
        int busy = running.get();
        while (busy < limit) {
            if (running.compareAndSet(busy, busy + 1)) return true;
            busy = running.get();
        }
        return false;
    }
    /* Negative margins use full height. Boundary hits get one wider retry. */
    static final int BELOW = Integer.getInteger("unium.lodRawBelow", 16), ABOVE = Integer.getInteger("unium.lodRawAbove", 24);
    /* Ore veins are omitted by default. */
    static final boolean VEINS = Boolean.getBoolean("unium.lodRawVeins");

    static final boolean TRIM = !"false".equals(System.getProperty("unium.lodRawTrim"));
    static final LongAdder tall = new LongAdder(), deep = new LongAdder(), banded = new LongAdder();
    /* Downward margin for unsampled neighboring columns. */
    static final int EDGE = Integer.getInteger("unium.lodRawEdge", 2);

    static int beyondEdge(int own, int inward) {
        int slope = inward == LodTerrain.NONE ? 0 : Math.max(0, Math.min(16, inward - own));  
        return own - slope - EDGE;
    }
    static final LongAdder built = new LongAdder(), nanos = new LongAdder();
    /* Setup, biomes, noise, surface, packet construction. */
    static final LongAdder[] STEP = {new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder(), new LongAdder()};
    /* Height estimate, then chunk allocation. */
    static final LongAdder[] PART = {new LongAdder(), new LongAdder()};
    static volatile boolean failed;

    private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();
    private static final boolean CPU_TIME = (Lod.DEBUG || Integer.getInteger("unium.rawBench", 0) > 0) && THREADS.isCurrentThreadCpuTimeSupported();
    static final LongAdder cpu = new LongAdder();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private RawTerrain() {
    }

    private record Made(ProtoChunk chunk, BiomeManager biomes, boolean tall, boolean deep, int[] from) {
    }

    private static Made make(LodTerrain.Shape s, ChunkPos pos, int lo, int hi) {
        long t0 = System.nanoTime();
        int ch = s.cellHeight;
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, s.level, s.registry, null);
        PART[1].add(System.nanoTime() - t0);
        Blender blender = Blender.empty();
        boolean band = lo > s.fullMinY || hi < s.fullTop;
        NoiseGeneratorSettings g = s.settings;
        // NoiseChunk sizes its corner columns from these settings.
        NoiseGeneratorSettings settings = !band && (VEINS || !g.oreVeinsEnabled()) ? g : new NoiseGeneratorSettings(new NoiseSettings(lo, hi - lo,
                g.noiseSettings().noiseSizeHorizontal(), g.noiseSettings().noiseSizeVertical()), g.defaultBlock(), g.defaultFluid(), g.noiseRouter(), g.surfaceRule(),
                g.spawnTarget(), g.seaLevel(), g.disableMobGeneration(), g.aquifersEnabled(), VEINS && g.oreVeinsEnabled(), g.useLegacyRandomSource());
        Aquifer.FluidPicker fluids = ((NoiseGeneratorRawAccessor) (Object) s.gen).unium$fluidPicker().get();
        // Banded surface searches can miss neighboring ground.
        // Keep their columns out of normal generation caches.

        boolean was = band && NoiseShare.enterOff();
        NoiseChunk noiseChunk;
        try {
            noiseChunk = chunk.getOrCreateNoiseChunk(c -> NoiseChunk.forChunk(c, s.random, DensityFunctions.BeardifierMarker.INSTANCE, settings, fluids, blender));
        } finally {
            if (band) NoiseShare.exitOff(was);
        }
        long t1 = System.nanoTime();

        StructureManager structures = s.level.structureManager(); // doFill reuses this chunk's NoiseChunk without its structure-based factory.
        ((NoiseGeneratorFillInvoker) (Object) s.gen).unium$doFill(blender, structures, s.random, chunk, Mth.floorDiv(lo, ch), (hi - lo) / ch);
        long t2 = System.nanoTime();
        /* This NOISE pass does not read stored biomes. Biome zoom needs a vertical margin. */

        Heightmap surfaceMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG), floorMap = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        int lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
        int[] ground = new int[256], from = new int[256];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int f = floorMap.getFirstAvailable(x, z);
                ground[z * 16 + x] = f - 1;
                lowest = Math.min(lowest, f);
                highest = Math.max(highest, surfaceMap.getFirstAvailable(x, z));
            }
        }
        /* Keep two blocks below the sent shell for surface rules that inspect support. */

        LevelChunkSection[] sections = chunk.getSections();
        int minY = chunk.getMinBuildHeight();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int c = z * 16 + x, own = ground[c], low = own;
                for (int k = 0; k < 4; k++) {
                    int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);

                    low = Math.min(low, (nx | nz) < 0 || nx > 15 || nz > 15 ? beyondEdge(own, ground[(2 * z - nz) * 16 + 2 * x - nx]) : ground[nz * 16 + nx]);
                }
                from[c] = Math.max(minY, low - LodTerrain.SHELL_EXACT);
                if (!TRIM) continue;
                for (int y = from[c] - 3; y >= lo; y--) {
                    LevelChunkSection section = sections[chunk.getSectionIndex(y)];
                    if (section.hasOnlyAir()) {
                        y &= ~15; // The loop decrement enters the section below.
                        continue;
                    }
                    section.setBlockState(x, y & 15, z, AIR, false);
                }
            }
        }
        Climate.Sampler climate = ((NoiseChunkRawAccessor) (Object) noiseChunk).unium$climate(s.random.router(), g.spawnTarget());
        int qx0 = QuartPos.fromBlock(pos.getMinBlockX()), qz0 = QuartPos.fromBlock(pos.getMinBlockZ());
        int first = Mth.clamp(chunk.getSectionIndex(lowest - 16 - EDGE - LodTerrain.SHELL - 20), 0, sections.length - 1);
        int last = Mth.clamp(chunk.getSectionIndex(highest + 18), 0, sections.length - 1);
        for (int i = first; i <= last; i++) sections[i].fillBiomesFromNoise(s.biomes, climate, qx0, QuartPos.fromSection(chunk.getSectionYFromSectionIndex(i)), qz0);
        chunk.setStatus(ChunkStatus.BIOMES); // Stored biomes become visible at BIOMES.
        long t3 = System.nanoTime();
        // Biome zoom can query quart cells outside the chunk.

        Long2ObjectOpenHashMap<Holder<Biome>> outside = new Long2ObjectOpenHashMap<>();
        BiomeManager biomes = s.level.getBiomeManager().withDifferentSource((x, y, z) -> {
            if (x >= qx0 && x < qx0 + 4 && z >= qz0 && z < qz0 + 4) return chunk.getNoiseBiome(x, y, z);
            long key = ((long) (y + 4096) << 16) | ((x - qx0 + 8) << 8) | (z - qz0 + 8);
            Holder<Biome> b = outside.get(key);
            if (b == null) outside.put(key, b = LodTerrain.noiseBiome(s, x, y, z));
            return b;
        });
        s.gen.buildSurface(chunk, new WorldGenerationContext(s.gen, s.level), s.random, structures, biomes, s.registry, blender);
        ((ChunkAccessNoiseAccessor) chunk).unium$setNoiseChunk(null);
        long t4 = System.nanoTime();
        STEP[0].add(t1 - t0);
        STEP[2].add(t2 - t1);
        STEP[1].add(t3 - t2);
        STEP[3].add(t4 - t3);
        boolean isTall = false, isDeep = false;
        if (band) {
            Heightmap surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
            Heightmap floor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
            for (int x = 0; x < 16 && !(isTall && isDeep); x++) {
                for (int z = 0; z < 16; z++) {
                    if (hi < s.fullTop && surface.getFirstAvailable(x, z) > hi - ch) isTall = true;
                    if (lo > s.fullMinY && floor.getFirstAvailable(x, z) <= lo + ch) isDeep = true;
                }
            }
        }
        return new Made(chunk, biomes, isTall, isDeep, from);
    }

    /* Null means no preview could be built. */
    static LodTerrain.Built build(LodTerrain.Shape s, int cx, int cz, LodTerrain.View view) {
        return build(s, cx, cz, view, null);
    }

    static LodTerrain.Built build(LodTerrain.Shape s, int cx, int cz, LodTerrain.View view, int[] range) {
        long t0 = System.nanoTime();
        long cpu0 = CPU_TIME ? THREADS.getCurrentThreadCpuTime() : 0;
        ChunkPos pos = new ChunkPos(cx, cz);
        int ch = s.cellHeight;
        if (s.fullTop - s.fullMinY < ch) return null;
        int lo = s.fullMinY, hi = s.fullTop;
        if (BELOW >= 0 && ABOVE >= 0) {
            if (range == null) range = LodTerrain.preliminaryRange(s, cx, cz);
            if (range != null) {
                lo = Math.max(lo, Mth.floorDiv(range[0] - BELOW, ch) * ch);
                hi = Math.min(hi, Mth.floorDiv(Math.max(range[1], s.seaLevel) + ABOVE + ch - 1, ch) * ch);
            }
        }
        long tBand = System.nanoTime() - t0;
        PART[0].add(tBand);
        Made made = make(s, pos, lo, hi);
        if (made.tall || made.deep) {
            if (made.tall) {
                tall.increment();
                hi = s.fullTop;
            }
            if (made.deep) {
                deep.increment();
                lo = Math.max(s.fullMinY, lo - 64);
            }
            made = make(s, pos, lo, hi);
        }
        if (lo > s.fullMinY || hi < s.fullTop) banded.increment();
        STEP[0].add(tBand);
        ProtoChunk chunk = made.chunk;
        BiomeManager biomes = made.biomes;
        long t4 = System.nanoTime();

        LevelChunkSection[] sections = chunk.getSections();
        Heightmap surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        Heightmap floor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        int minY = chunk.getMinBuildHeight(), maxY = chunk.getMaxBuildHeight();
        int bx0 = pos.getMinBlockX(), bz0 = pos.getMinBlockZ();
        int[] top = new int[256], bottom = new int[256], groundY = new int[256];
        boolean[] dryCol = new boolean[256];
        int highest = minY;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int c = z * 16 + x;
                int t = surface.getFirstAvailable(x, z), f = floor.getFirstAvailable(x, z);
                BlockState seen = AIR;
                if (t > minY) {
                    int y = t - 1;
                    LevelChunkSection section = sections[chunk.getSectionIndex(y)];
                    seen = section.getBlockState(x, y & 15, z);
                    // Approximate freeze_top_layer from biome temperature.
                    Holder<Biome> biome = biomes.getBiome(at.set(bx0 + x, y, bz0 + z));
                    if (seen.getFluidState().is(Fluids.WATER) && seen.getBlock() == Blocks.WATER) {
                        if (biome.value().coldEnoughToSnow(at)) {
                            seen = Blocks.ICE.defaultBlockState();
                            section.setBlockState(x, y & 15, z, seen, false);
                        }
                    } else if (t < maxY && biome.value().coldEnoughToSnow(at.set(bx0 + x, t, bz0 + z))
                            && seen.isFaceSturdy(EmptyBlockGetter.INSTANCE, at, Direction.UP)) {
                        if (seen.hasProperty(BlockStateProperties.SNOWY)) section.setBlockState(x, y & 15, z, seen.setValue(BlockStateProperties.SNOWY, true), false);
                        seen = Blocks.SNOW.defaultBlockState();
                        sections[chunk.getSectionIndex(t)].setBlockState(x, t & 15, z, seen, false);
                        t++;
                    }
                }
                top[c] = t;
                bottom[c] = Math.min(f, t);
                groundY[c] = f - 1;
                dryCol[c] = t > minY && f > minY && seen.getFluidState().isEmpty() && !seen.is(Blocks.ICE);
                highest = Math.max(highest, t - 1);
                if (view != null) {
                    view.ground[c] = f - 1;
                    view.top[c] = t - 1;
                    view.block[c] = seen;
                }
            }
        }
        // Send a surface shell to limit client meshing.

        @SuppressWarnings("unchecked")
        PalettedContainer<BlockState>[] states = new PalettedContainer[sections.length];
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int c = z * 16 + x, g = bottom[c] - 1;
                int t = top[c];
                for (int y = made.from[c]; y < t; y++) {
                    if (y == g + 1 && t - 1 - g > LodTerrain.FULL_WATER) y = t - 3;
                    int i = chunk.getSectionIndex(y);
                    BlockState state = sections[i].getBlockState(x, y & 15, z);
                    if (state.isAir()) continue;
                    PalettedContainer<BlockState> container = states[i];
                    if (container == null) states[i] = container = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES);
                    container.getAndSetUnchecked(x, y & 15, z, state);
                }
            }
        }
        highest = BiomePreview.paintCanopy(s, cx, cz, s.level.getSeed(), states, groundY, top, dryCol,
                (lx, ly, lz) -> biomes.getBiome(at.set(bx0 + lx, ly, bz0 + lz)), view, highest);
        LevelChunkSection[] sent = new LevelChunkSection[sections.length];
        for (int i = 0; i < sent.length; i++)
            sent[i] = new LevelChunkSection(states[i] != null ? states[i] : new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES),
                    sections[i].getBiomes());
        SimpleBitStorage heights = new SimpleBitStorage(s.heightBits, 256);
        for (int c = 0; c < 256; c++) heights.set(c, Math.max(0, top[c] - minY));
        LodTerrain.Built b = new LodTerrain.Built(Preview.packet(pos, sent, chunk.getMinSection(), heights.getRaw(), top, bottom, dryCol), highest);
        built.increment();
        long t5 = System.nanoTime();
        recentMs += ((t5 - t0) / 1e6 - recentMs) * 0.05;
        if (CPU_TIME) cpu.add(THREADS.getCurrentThreadCpuTime() - cpu0);
        STEP[4].add(t5 - t4);
        nanos.add(t5 - t0);
        return b;
    }

    static String summary() {
        long n = built.sum();
        return (n == 0 ? "" : String.format(java.util.Locale.ROOT, ", raw terrain %d (%.2f ms each, %.2f ms of processor time: band " + String.format(java.util.Locale.ROOT, "%.2f", PART[0].sum() / 1e6 / n)
                + ", chunk object " + String.format(java.util.Locale.ROOT, "%.2f", PART[1].sum() / 1e6 / n) + ", all of the first step %.2f, biomes %.2f, noise %.2f, surface %.2f, packet %.2f)%s", n,
                nanos.sum() / 1e6 / n, cpu.sum() / 1e6 / n, STEP[0].sum() / 1e6 / n, STEP[1].sum() / 1e6 / n, STEP[2].sum() / 1e6 / n, STEP[3].sum() / 1e6 / n, STEP[4].sum() / 1e6 / n,
                failed ? ", stopped after an error" : "") + (coarseInstead.sum() > 0 ? ", " + coarseInstead.sum() + " left to the quicker ways (builders behind)" : "") + ", " + banded.sum() + " made around the ground only (" + tall.sum() + " made again taller, " + deep.sum() + " deeper)")
                + comparison();
    }

    static final boolean COMPARE = Boolean.getBoolean("unium.lodCompare");
    private static final int COLUMNS = 0, ABS = 1, EXACT = 2, WITHIN1 = 3, WITHIN3 = 4, BLOCK = 5, LOOK = 6, FIELDS = 7;

    static final AtomicLongArray CMP = new AtomicLongArray(3 * FIELDS);
    private static final AtomicLongArray WATERLINE_CMP = new AtomicLongArray(3 * FIELDS);
    private static final String[] KINDS = {"raw", "coarse", "heights only"};
    static final LongAdder canopy = new LongAdder(), comparedChunks = new LongAdder();

    /* Visible matches allow map-color equality within two blocks of height. */
    static void compare(LodTerrain.Shape s, LevelChunk real) {
        ChunkPos pos = real.getPos();
        LodTerrain.View[] views = {new LodTerrain.View(), new LodTerrain.View(), new LodTerrain.View()};
        boolean raw = enabled && !failed && build(s, pos.x, pos.z, views[0]) != null; // Raw comparison is disabled in C2ME companion mode.
        LodTerrain.build(s, pos.x, pos.z, views[1]);
        int kinds = SharpTerrain.build(s, pos.x, pos.z, views[2]) != null ? 3 : 2;
        int minY = real.getMinBuildHeight();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        long[] sum = new long[3 * FIELDS];
        int trees = 0;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int c = z * 16 + x;
                int y = real.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                BlockState seen = AIR;
                for (; y >= minY; y--) {
                    seen = real.getBlockState(at.set(x, y, z));
                    if (!seen.isAir() && (seen.blocksMotion() || !seen.getFluidState().isEmpty() || seen.is(Blocks.SNOW))) break;
                }
                int seenY = y;
                boolean tree = seen.is(BlockTags.LEAVES) || seen.is(BlockTags.LOGS);
                if (tree) trees++;
                BlockState ground = seen;
                for (; y >= minY; y--) {
                    ground = real.getBlockState(at.set(x, y, z));
                    if (ground.blocksMotion() && !ground.is(BlockTags.LEAVES) && !ground.is(BlockTags.LOGS)) break;
                }
                int groundY = y;
                var colour = seen.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                for (int k = raw ? 0 : 1; k < kinds; k++) {
                    LodTerrain.View v = views[k];
                    int o = k * FIELDS, d = Math.abs(groundY - v.ground[c]);
                    sum[o + COLUMNS]++;
                    sum[o + ABS] += d;
                    if (d == 0) sum[o + EXACT]++;
                    if (d <= 1) sum[o + WITHIN1]++;
                    if (d <= 3) sum[o + WITHIN3]++;
                    if (d <= 1 && v.ground[c] >= minY) {
                        // Covered ground is counted as a match without comparing its block.
                        BlockState mine = v.top[c] == v.ground[c] ? v.block[c] : null;
                        if (mine == null || mine.getBlock() == ground.getBlock()) sum[o + BLOCK]++;
                    }
                    if (Math.abs(seenY - v.top[c]) <= 2 && v.block[c] != null && v.block[c].getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) == colour) sum[o + LOOK]++;
                }
            }
        }
        boolean waterline = nearWaterline(s, LodTerrain.preliminaryRange(s, pos.x, pos.z));
        for (int i = 0; i < sum.length; i++) {
            CMP.addAndGet(i, sum[i]);
            if (waterline) WATERLINE_CMP.addAndGet(i, sum[i]);
        }
        canopy.add(trees);
        comparedChunks.increment();
    }

    static String comparison() {
        long n = comparedChunks.sum();
        if (n == 0) return "";
        StringBuilder sb = new StringBuilder(", previews against " + n + " finished chunks (" + Math.round(100.0 * canopy.sum() / (n * 256)) + " % of columns under trees)");
        for (int k = 0; k < 3; k++) {
            int o = k * FIELDS;
            if (CMP.get(o + COLUMNS) == 0) continue;
            double cols = Math.max(1, CMP.get(o + COLUMNS));
            sb.append(String.format(java.util.Locale.ROOT, "; %s: same from above %.1f %%, ground equal %.1f %% / within 1 %.1f %% / within 3 %.1f %%, mean off %.2f, ground block %.1f %%",
                    KINDS[k], 100 * CMP.get(o + LOOK) / cols, 100 * CMP.get(o + EXACT) / cols, 100 * CMP.get(o + WITHIN1) / cols,
                    100 * CMP.get(o + WITHIN3) / cols, CMP.get(o + ABS) / cols, 100 * CMP.get(o + BLOCK) / cols));
        }
        for (int k = 0; k < 3; k++) {
            int o = k * FIELDS;
            long cols = WATERLINE_CMP.get(o + COLUMNS);
            if (cols > 0) sb.append(String.format(java.util.Locale.ROOT, "; %s: same from above near waterline %.1f %% (%d columns)",
                    KINDS[k], 100.0 * WATERLINE_CMP.get(o + LOOK) / cols, cols));
        }
        return sb.toString();
    }

    static void reset() {
        failed = false;
    }
}
