package space.yuna.boost;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.QuartPos;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraftforge.common.Tags;

final class BiomePreview {
    static final boolean LEARN_SURFACE = !"false".equals(System.getProperty("unium.lodSurfaceLearn"));
    static final boolean CANOPY = !"false".equals(System.getProperty("unium.lodCanopy"));

    private static final int MAX_BIOMES = 512;
    private static final int MAX_SCAN = 24;
    private static final int OBSERVE_MIN_DRY = 24;
    private static final float CANOPY_MIN_FRAC = 0.18f;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    private static final ConcurrentHashMap<Holder<Biome>, Profile> PROFILES = new ConcurrentHashMap<>();
    private static final AtomicInteger OBSERVE_SEQ = new AtomicInteger();

    static final LongAdder observedChunks = new LongAdder();
    static final LongAdder canopyChunks = new LongAdder();
    static final LongAdder canopyTrees = new LongAdder();

    private BiomePreview() {
    }

    static final class Profile {

        final BlockState seedLeaf1;
        final BlockState seedLeaf2;
        final BlockState seedLeaf3;
        final BlockState seedLog;
        final float seedFrac;
        final int seedHeight;
        final boolean conifer;

        // Guarded by the profile monitor.
        private int obsDry;
        private int obsLeaves;
        private long obsRiseSum;
        private final StateCounter groundCounts = new StateCounter();
        private final StateCounter floorCounts = new StateCounter();
        private final StateCounter leafCounts = new StateCounter();
        private final StateCounter logCounts = new StateCounter();

        // These volatile fields do not form an atomic snapshot.
        volatile BlockState learnedGround;
        volatile BlockState learnedFloor;
        volatile BlockState leaf1;
        volatile BlockState leaf2;
        volatile BlockState leaf3;
        volatile float leaf2Cutoff;
        volatile float leaf3Cutoff;
        volatile BlockState log;
        volatile float canopyFrac;
        volatile int crownHeight;

        Profile(BlockState seedLeaf1, BlockState seedLeaf2, BlockState seedLeaf3, BlockState seedLog, float seedFrac, int seedHeight, boolean conifer) {
            this.seedLeaf1 = seedLeaf1;
            this.seedLeaf2 = seedLeaf2;
            this.seedLeaf3 = seedLeaf3;
            this.seedLog = seedLog;
            this.seedFrac = seedFrac;
            this.seedHeight = seedHeight;
            this.conifer = conifer;
            this.leaf1 = seedLeaf1;
            this.leaf2 = seedLeaf2;
            this.leaf3 = seedLeaf3;
            if (seedLeaf3 != null) {
                this.leaf2Cutoff = 0.36f;
                this.leaf3Cutoff = 0.68f;
            } else if (seedLeaf2 != null) {
                this.leaf2Cutoff = 0.60f;
                this.leaf3Cutoff = 1.0f;
            } else {
                this.leaf2Cutoff = 1.0f;
                this.leaf3Cutoff = 1.0f;
            }
            this.log = seedLog;
            this.canopyFrac = seedLeaf1 != null ? seedFrac : 0.0f;
            this.crownHeight = seedHeight;
        }

        boolean canopyActive() {
            return CANOPY && this.leaf1 != null && this.canopyFrac >= CANOPY_MIN_FRAC;
        }

        synchronized void recordDry(BlockState ground, BlockState leaf, BlockState trunk, int rise) {
            this.obsDry++;
            if (ground != null) this.groundCounts.add(ground);
            if (leaf != null && rise > 0) {
                this.obsLeaves++;
                this.obsRiseSum += rise;
                this.leafCounts.add(leaf);
                if (trunk != null) this.logCounts.add(trunk);
            }
            if (this.obsDry >= OBSERVE_MIN_DRY && (this.obsDry <= 64 || (this.obsDry & 15) == 0)) {
                publish();
            }
        }

        synchronized void recordWet(BlockState floor) {
            if (floor == null) return;
            this.floorCounts.add(floor);
            if (this.floorCounts.total >= 16 && (this.floorCounts.total & 15) == 0) {
                BlockState top = this.floorCounts.top1();
                if (top != null) this.learnedFloor = top;
            }
        }

        private void publish() {
            BlockState g = this.groundCounts.top1();
            if (g != null && this.groundCounts.top1Count() * 3 >= this.groundCounts.total) {
                this.learnedGround = g;
            }
            float frac = (float) this.obsLeaves / (float) Math.max(1, this.obsDry);
            this.canopyFrac = frac;
            if (this.obsLeaves >= 8) {
                this.crownHeight = Mth.clamp(Math.round((float) this.obsRiseSum / (float) this.obsLeaves), 4, 15);
                BlockState l1 = this.leafCounts.top1();
                BlockState l2 = this.leafCounts.top2();
                BlockState l3 = this.leafCounts.top3();
                if (l1 != null) {
                    int c1 = this.leafCounts.top1Count();
                    int c2 = l2 != null && this.leafCounts.top2Count() * 6 >= this.leafCounts.total ? this.leafCounts.top2Count() : 0;
                    int c3 = c2 > 0 && l3 != null && this.leafCounts.top3Count() * 8 >= this.leafCounts.total ? this.leafCounts.top3Count() : 0;
                    float tot = Math.max(1, c1 + c2 + c3);
                    this.leaf1 = l1;
                    this.leaf2 = c2 > 0 ? l2 : null;
                    this.leaf3 = c3 > 0 ? l3 : null;
                    this.leaf2Cutoff = c1 / tot;
                    this.leaf3Cutoff = (c1 + c2) / tot;
                }
                BlockState lg = this.logCounts.top1();
                if (lg != null) this.log = lg;
            }
        }
    }

    private static final class StateCounter {
        private static final int CAP = 8;
        private final BlockState[] states = new BlockState[CAP];
        private final int[] counts = new int[CAP];
        private int size;
        int total;

        void add(BlockState s) {
            total++;
            for (int i = 0; i < size; i++) {
                if (states[i] == s) {
                    counts[i]++;
                    return;
                }
            }
            if (size < CAP) {
                states[size] = s;
                counts[size] = 1;
                size++;
            }
        }

        BlockState top1() {
            int best = -1, bc = 0;
            for (int i = 0; i < size; i++) {
                if (counts[i] > bc) {
                    bc = counts[i];
                    best = i;
                }
            }
            return best >= 0 ? states[best] : null;
        }

        int top1Count() {
            int bc = 0;
            for (int i = 0; i < size; i++) if (counts[i] > bc) bc = counts[i];
            return bc;
        }

        BlockState top2() {
            int b1 = -1, c1 = 0, b2 = -1, c2 = 0;
            for (int i = 0; i < size; i++) {
                if (counts[i] > c1) {
                    b2 = b1; c2 = c1;
                    b1 = i; c1 = counts[i];
                } else if (counts[i] > c2) {
                    b2 = i; c2 = counts[i];
                }
            }
            return b2 >= 0 ? states[b2] : null;
        }

        int top2Count() {
            int c1 = 0, c2 = 0;
            for (int i = 0; i < size; i++) {
                if (counts[i] > c1) {
                    c2 = c1;
                    c1 = counts[i];
                } else if (counts[i] > c2) {
                    c2 = counts[i];
                }
            }
            return c2;
        }

        BlockState top3() {
            int b1 = -1, c1 = 0, b2 = -1, c2 = 0, b3 = -1, c3 = 0;
            for (int i = 0; i < size; i++) {
                int c = counts[i];
                if (c > c1) { b3 = b2; c3 = c2; b2 = b1; c2 = c1; b1 = i; c1 = c; }
                else if (c > c2) { b3 = b2; c3 = c2; b2 = i; c2 = c; }
                else if (c > c3) { b3 = i; c3 = c; }
            }
            return b3 >= 0 ? states[b3] : null;
        }

        int top3Count() {
            int c1 = 0, c2 = 0, c3 = 0;
            for (int i = 0; i < size; i++) {
                int c = counts[i];
                if (c > c1) { c3 = c2; c2 = c1; c1 = c; }
                else if (c > c2) { c3 = c2; c2 = c; }
                else if (c > c3) { c3 = c; }
            }
            return c3;
        }
    }

    static Profile profile(Holder<Biome> biome) {
        if (biome == null) return null;
        Profile p = PROFILES.get(biome);
        if (p != null) return p;
        if (PROFILES.size() >= MAX_BIOMES) return null;
        return PROFILES.computeIfAbsent(biome, BiomePreview::seedFromBiome);
    }

    static BlockState learnedGround(Holder<Biome> biome) {
        if (!LEARN_SURFACE) return null;
        Profile p = PROFILES.get(biome);
        return p != null ? p.learnedGround : null;
    }

    static BlockState learnedFloor(Holder<Biome> biome) {
        if (!LEARN_SURFACE) return null;
        Profile p = PROFILES.get(biome);
        return p != null ? p.learnedFloor : null;
    }

    private static BlockState persistLeaf(BlockState state) {
        if (state == null || !state.is(BlockTags.LEAVES)) return null;
        if (state.hasProperty(BlockStateProperties.PERSISTENT)) {
            state = state.setValue(BlockStateProperties.PERSISTENT, Boolean.TRUE);
        }
        if (state.hasProperty(LeavesBlock.DISTANCE)) {
            state = state.setValue(LeavesBlock.DISTANCE, 1);
        }
        return state;
    }

    private static Profile seedFromBiome(Holder<Biome> biome) {
        List<BlockState> leaves = new ArrayList<>(4);
        BlockState log = null;
        int heightSum = 0, heightN = 0;
        try {
            List<HolderSet<PlacedFeature>> steps = biome.value().getGenerationSettings().features();
            int vegIdx = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
            if (vegIdx < steps.size()) {
                RandomSource rnd = RandomSource.create(20261202L);
                for (Holder<PlacedFeature> pfHolder : steps.get(vegIdx)) {
                    PlacedFeature pf = pfHolder.value();
                    pf.getFeatures().forEach(cf -> {
                        if (cf.config() instanceof TreeConfiguration tc) {
                            for (int s = 0; s < 3; s++) {
                                try {
                                    BlockState lf = persistLeaf(tc.foliageProvider.getState(rnd, BlockPos.ZERO));
                                    if (lf != null && !leaves.contains(lf) && leaves.size() < 4) leaves.add(lf);
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    });

                    for (ConfiguredFeature<?, ?> cf : pf.getFeatures().toList()) {
                        if (cf.config() instanceof TreeConfiguration tc) {
                            if (log == null) {
                                try {
                                    BlockState tr = tc.trunkProvider.getState(rnd, BlockPos.ZERO);
                                    if (tr != null && (tr.is(BlockTags.LOGS) || tr.blocksMotion())) log = tr;
                                } catch (Throwable ignored) {
                                }
                            }
                            try {
                                if (tc.trunkPlacer != null) {
                                    int h = tc.trunkPlacer.getTreeHeight(rnd);
                                    if (h >= 3 && h <= 24) {
                                        heightSum += h + 2;
                                        heightN++;
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        String id = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");
        boolean isOpenNonForest = biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN)
                || biome.is(BiomeTags.IS_RIVER) || biome.is(BiomeTags.IS_BEACH) || biome.is(BiomeTags.IS_BADLANDS)
                || biome.is(Tags.Biomes.IS_PLAINS) || biome.is(Tags.Biomes.IS_DESERT) || biome.is(Tags.Biomes.IS_SANDY)
                || biome.is(Tags.Biomes.IS_MUSHROOM) || id.contains("plains") || id.contains("meadow")
                || id.contains("field") || id.contains("prairie") || id.contains("steppe") || id.contains("tundra");
        boolean isConifer = biome.is(BiomeTags.IS_TAIGA) || biome.is(Tags.Biomes.IS_CONIFEROUS)
                || id.contains("conifer") || id.contains("taiga") || id.contains("pine") || id.contains("spruce") || id.contains("redwood") || id.contains("fir");
        boolean isDense = biome.is(BiomeTags.IS_JUNGLE) || biome.is(Tags.Biomes.IS_DENSE)
                || id.contains("dark_forest") || id.contains("coniferous") || id.contains("seasonal") || id.contains("redwood")
                || id.contains("rainforest") || id.contains("old_growth") || id.contains("thicket") || id.contains("woodland")
                || id.contains("bayou") || id.contains("wetland");
        boolean isForest = isDense || isConifer || biome.is(BiomeTags.IS_FOREST)
                || id.contains("forest") || id.contains("woods") || id.contains("grove") || id.contains("orchard")
                || id.contains("maple") || id.contains("aspen") || id.contains("birch") || id.contains("glade")
                || id.contains("autumn") || id.contains("cherry") || id.contains("swamp") || id.contains("bog");

        float seedFrac = leaves.isEmpty() || isOpenNonForest ? 0.0f
                : (isDense ? 0.64f : (isForest ? 0.46f : (heightN >= 2 ? 0.28f : 0.0f)));
        int seedHeight = heightN > 0 ? Mth.clamp(Math.round((float) heightSum / heightN), 5, 13) : (isConifer ? 9 : 6);
        BlockState leaf1 = leaves.isEmpty() ? null : leaves.get(0);
        BlockState leaf2 = leaves.size() >= 2 ? leaves.get(1) : null;
        BlockState leaf3 = leaves.size() >= 3 ? leaves.get(2) : null;
        return new Profile(leaf1, leaf2, leaf3, log, seedFrac, seedHeight, isConifer);
    }

    static void observe(LevelChunk chunk) {
        if ((!LEARN_SURFACE && !CANOPY) || chunk == null) return;
        if ((OBSERVE_SEQ.getAndIncrement() & 1) != 0) return;
        int minY = chunk.getMinBuildHeight();
        int bx0 = chunk.getPos().getMinBlockX();
        int bz0 = chunk.getPos().getMinBlockZ();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int x = 2; x < 16; x += 4) {
            for (int z = 2; z < 16; z += 4) {
                int topY = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                if (topY <= minY) continue;
                BlockState seen = AIR;
                int seenY = topY;
                for (; seenY >= Math.max(minY, topY - 4); seenY--) {
                    seen = chunk.getBlockState(at.set(x, seenY, z));
                    if (!seen.isAir() && (seen.blocksMotion() || !seen.getFluidState().isEmpty() || seen.is(Blocks.SNOW))) break;
                }
                if (seen.isAir()) continue;
                if (!seen.getFluidState().isEmpty()) {

                    int floorY = seenY - 1;
                    BlockState floor = null;
                    for (int lim = Math.max(minY, seenY - 16); floorY >= lim; floorY--) {
                        BlockState s = chunk.getBlockState(at.set(x, floorY, z));
                        if (s.blocksMotion() && s.getFluidState().isEmpty() && !s.is(BlockTags.LEAVES) && !s.is(BlockTags.LOGS)) {
                            floor = s;
                            break;
                        }
                    }
                    if (floor != null && !floor.hasBlockEntity()) {
                        Holder<Biome> b = chunk.getNoiseBiome(QuartPos.fromBlock(bx0 + x), QuartPos.fromBlock(floorY), QuartPos.fromBlock(bz0 + z));
                        Profile p = profile(b);
                        if (p != null) p.recordWet(floor);
                    }
                    continue;
                }
                BlockState leaf = persistLeaf(seen);
                BlockState trunk = null;
                BlockState ground = null;
                int groundY = seenY;
                boolean wetBelow = false;
                int scanFloor = Math.max(minY, seenY - MAX_SCAN);
                for (int y = seenY; y >= scanFloor; y--) {
                    BlockState s = y == seenY ? seen : chunk.getBlockState(at.set(x, y, z));
                    if (!s.getFluidState().isEmpty()) {
                        wetBelow = true;
                        break;
                    }
                    if (s.is(BlockTags.LOGS)) {
                        if (trunk == null) trunk = s;
                        continue;
                    }
                    if (s.is(BlockTags.LEAVES)) {
                        if (leaf == null) leaf = persistLeaf(s);
                        continue;
                    }
                    if (s.is(Blocks.SNOW)) continue;
                    if (s.blocksMotion()) {
                        ground = s;
                        groundY = y;
                        break;
                    }
                }
                if (wetBelow || ground == null || ground.hasBlockEntity()) continue;
                Holder<Biome> b = chunk.getNoiseBiome(QuartPos.fromBlock(bx0 + x), QuartPos.fromBlock(groundY), QuartPos.fromBlock(bz0 + z));
                Profile p = profile(b);
                if (p != null) {
                    int rise = leaf != null ? Math.max(0, seenY - groundY) : 0;
                    p.recordDry(ground, leaf, trunk, rise);
                }
            }
        }
        observedChunks.increment();
    }

    @FunctionalInterface
    interface BiomeLookup {
        Holder<Biome> at(int lx, int ly, int lz);
    }

    static int paintCanopy(LodTerrain.Shape shape, int cx, int cz, long seed,
                           PalettedContainer<BlockState>[] states, int[] groundY, int[] topY,
                           boolean[] dryCol, BiomeLookup biomes, LodTerrain.View view, int highest) {
        if (!CANOPY) return highest;
        int bx0 = cx << 4, bz0 = cz << 4;
        int minY = shape.minY, maxY = shape.maxY;

        boolean anyForest = false;
        int maxGrid = 6;
        for (int qx = 2; qx < 16; qx += 4) {
            for (int qz = 2; qz < 16; qz += 4) {
                int c = qz * 16 + qx;
                if (!dryCol[c]) continue;
                Profile p = profile(biomes.at(qx, groundY[c], qz));
                if (p != null && p.canopyActive()) {
                    anyForest = true;
                    if (p.canopyFrac >= 0.58f && maxGrid > 4) maxGrid = 4;
                    else if (p.canopyFrac >= 0.34f && maxGrid > 5) maxGrid = 5;
                }
            }
        }
        if (!anyForest) return highest;

        int cell = maxGrid;  
        int gxMin = Math.floorDiv(bx0 - 2, cell);
        int gxMax = Math.floorDiv(bx0 + 17, cell);
        int gzMin = Math.floorDiv(bz0 - 2, cell);
        int gzMax = Math.floorDiv(bz0 + 17, cell);
        int placedHere = 0;

        for (int gx = gxMin; gx <= gxMax; gx++) {
            for (int gz = gzMin; gz <= gzMax; gz++) {
                long h = mix64(seed ^ (gx * 0x9E3779B97F4A7C15L) ^ (gz * 0xBF58476D1CE4E5B9L));
                int tx = gx * cell + (int) Math.floorMod(h, cell);
                int tz = gz * cell + (int) Math.floorMod(h >>> 8, cell);
                int clx = Mth.clamp(tx - bx0, 0, 15);
                int clz = Mth.clamp(tz - bz0, 0, 15);
                int cc = clz * 16 + clx;
                if (!dryCol[cc]) continue;
                int gy = groundY[cc];
                if (gy < shape.seaLevel || gy >= maxY - 4) continue;

                // Avoid crowns on steep slopes.
                if (clx > 0 && Math.abs(groundY[cc - 1] - gy) > 2) continue;
                if (clx < 15 && Math.abs(groundY[cc + 1] - gy) > 2) continue;
                if (clz > 0 && Math.abs(groundY[cc - 16] - gy) > 2) continue;
                if (clz < 15 && Math.abs(groundY[cc + 16] - gy) > 2) continue;

                Profile prof = profile(biomes.at(clx, gy, clz));
                if (prof == null || !prof.canopyActive()) continue;

                boolean slender = !prof.conifer && prof.canopyFrac < 0.34f;
                float targetCov = prof.canopyFrac * 0.85f;
                float crownFootprint = prof.conifer ? 11.0f : (slender ? 11.0f : 15.0f);
                float prob = Math.min(0.95f, targetCov * (cell * cell) / crownFootprint);
                float roll = ((h >>> 16) & 0xFFFF) / 65536.0f;
                if (roll >= prob) continue;

                float colorRoll = ((h >>> 32) & 0xFF) / 256.0f;
                BlockState leaf = prof.leaf1;
                if (colorRoll >= prof.leaf3Cutoff && prof.leaf3 != null) {
                    leaf = prof.leaf3;
                } else if (colorRoll >= prof.leaf2Cutoff && prof.leaf2 != null) {
                    leaf = prof.leaf2;
                }
                int jitter = (int) ((h >>> 40) % 5L) - 2;
                int totalH = Mth.clamp(prof.crownHeight + jitter, 4, 13);
                int crownTopY = Math.min(maxY, gy + totalH);
                int crownBaseY = Math.max(gy + 2, crownTopY - (prof.conifer ? 3 : (slender ? 2 : 1)));
                placedHere++;

                int centerLx = tx - bx0, centerLz = tz - bz0;
                if (prof.log != null && (centerLx | centerLz) >= 0 && centerLx < 16 && centerLz < 16) {
                    int trunkStart = Math.max(gy + 1, crownBaseY - 3);
                    for (int y = trunkStart; y < crownBaseY; y++) {
                        setPreviewBlock(states, shape, centerLx, y, centerLz, prof.log);
                    }
                }

                for (int y = crownBaseY; y <= crownTopY; y++) {
                    int distFromTop = crownTopY - y;
                    int rad;
                    boolean cutCorners;
                    if (prof.conifer) {
                        if (distFromTop == 0) { rad = 0; cutCorners = false; }
                        else if (distFromTop == 1) { rad = 1; cutCorners = true; }
                        else if (distFromTop == 2) { rad = 1; cutCorners = false; }
                        else { rad = 2; cutCorners = true; }
                    } else if (slender) {
                        if (distFromTop == 0) { rad = 0; cutCorners = false; }
                        else if (distFromTop == 1) { rad = 1; cutCorners = true; }
                        else { rad = 1; cutCorners = false; }
                    } else {
                        if (distFromTop == 0) { rad = 1; cutCorners = false; }
                        else { rad = 2; cutCorners = true; }
                    }
                    for (int dx = -rad; dx <= rad; dx++) {
                        int lx = centerLx + dx;
                        if (lx < 0 || lx >= 16) continue;
                        int adx = Math.abs(dx);
                        for (int dz = -rad; dz <= rad; dz++) {
                            int lz = centerLz + dz;
                            if (lz < 0 || lz >= 16) continue;
                            int adz = Math.abs(dz);
                            if (cutCorners && rad > 0 && adx == rad && adz == rad) continue;
                            int col = lz * 16 + lx;
                            if (!dryCol[col] || y <= groundY[col]) continue;
                            setPreviewBlock(states, shape, lx, y, lz, leaf);
                            if (y + 1 > topY[col]) {
                                topY[col] = y + 1;
                                if (y > highest) highest = y;
                                if (view != null) {
                                    view.top[col] = y;
                                    view.block[col] = leaf;
                                }
                            }
                        }
                    }
                }
            }
        }
        if (placedHere > 0) {
            canopyChunks.increment();
            canopyTrees.add(placedHere);
        }
        return highest;
    }

    private static void setPreviewBlock(PalettedContainer<BlockState>[] states, LodTerrain.Shape s, int x, int y, int z, BlockState state) {
        int i = (y >> 4) - s.minSection;
        if (i < 0 || i >= states.length) return;
        PalettedContainer<BlockState> c = states[i];
        if (c == null) states[i] = c = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES);
        c.getAndSetUnchecked(x, y & 15, z, state);
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    static void reset() {
        PROFILES.clear();
        OBSERVE_SEQ.set(0);
    }

    static String summary() {
        if (!LEARN_SURFACE && !CANOPY) return "biome preview off";
        return "biome preview: " + PROFILES.size() + " profiles, " + observedChunks.sum()
                + " chunks observed, canopy painted in " + canopyChunks.sum() + " chunks (" + canopyTrees.sum() + " trees)";
    }
}
