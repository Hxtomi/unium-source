package space.yuna.boost;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraftforge.common.Tags;

/* Previews send only a surface shell to limit client meshing. */
final class LodTerrain {
    /* Vanilla's preliminary surface threshold is 0.390625. */
    static final double THRESHOLD = TicketGovernor.number("unium.lodThreshold", 0.0);

    static final boolean ADAPT = !"false".equals(System.getProperty("unium.lodAdapt"));
    /* Depth below the lowest neighboring column. */
    static final int SHELL = 3;
    /* Shell depth for supplied column heights. */
    static final int SHELL_EXACT = Integer.getInteger("unium.lodShellExact", 1);
    /* Water deeper than this sends only its top three blocks. */
    static final int FULL_WATER = 6;

    private LodTerrain() {
    }

    /* Column arrays use z * 16 + x. */
    static final class View {

        final int[] ground = new int[256], top = new int[256];
        final BlockState[] block = new BlockState[256];
    }

    record Built(ClientboundLevelChunkWithLightPacket packet, int top) {
    }

    static final class Shape {
        final ServerLevel level;
        final NoiseBasedChunkGenerator gen;
        final net.minecraft.world.level.levelgen.RandomState random;
        final NoiseGeneratorSettings settings;
        final NoiseRouter router;
        final List<Climate.ParameterPoint> spawnTarget;
        final BiomeSource biomes;
        final Registry<Biome> registry;
        final int noiseMinY, noiseTop, cellHeight, cellWidth, seaLevel, minY, maxY, minSection, sections, heightBits;
        /* Noise range clamped to the level's build height. */
        final int fullMinY, fullTop;
        final BlockState stone, fluid;
        final ConcurrentHashMap<Holder<Biome>, Mat> mats = new ConcurrentHashMap<>();

        Shape(ServerLevel level, NoiseBasedChunkGenerator gen) {
            NoiseGeneratorSettings settings = gen.generatorSettings().value();
            this.level = level;
            this.gen = gen;
            this.random = level.getChunkSource().randomState();
            this.settings = settings;
            this.router = this.random.router();
            this.spawnTarget = settings.spawnTarget();
            this.biomes = gen.getBiomeSource();
            this.registry = level.registryAccess().registryOrThrow(Registries.BIOME);
            var noise = settings.noiseSettings();
            this.cellHeight = Math.max(1, noise.getCellHeight());
            this.cellWidth = Math.max(1, noise.getCellWidth());
            this.minY = level.getMinBuildHeight();
            this.maxY = level.getMaxBuildHeight() - 1;
            this.noiseMinY = Math.max(noise.minY(), minY);
            this.noiseTop = Math.min(noise.minY() + noise.height(), maxY);
            var clamped = noise.clampToHeightAccessor(level);
            this.fullMinY = clamped.minY();
            this.fullTop = clamped.minY() + Mth.floorDiv(clamped.height(), this.cellHeight) * this.cellHeight;
            this.seaLevel = settings.seaLevel();
            this.minSection = level.getMinSection();
            this.sections = level.getSectionsCount();
            this.heightBits = Mth.ceillog2(level.getHeight() + 1);
            this.stone = settings.defaultBlock();
            this.fluid = settings.defaultFluid();
        }
    }

    /* Noise settings may misrepresent custom generators or ceiling dimensions. */
    static Shape shape(ServerLevel level) {
        var generator = level.getChunkSource().getGenerator();
        if (level.dimensionType().hasCeiling() || generator.getClass() != NoiseBasedChunkGenerator.class) {
            org.slf4j.LoggerFactory.getLogger("Unium").info("Unium: no distant terrain previews in {} ({})", level.dimension().location(),
                    level.dimensionType().hasCeiling() ? "it has a ceiling" : "its generator is " + generator.getClass().getName());
            return null;
        }
        return new Shape(level, (NoiseBasedChunkGenerator) generator);
    }

    /* Mapped functions and column caches belong to one thread. */
    private static final class Mapped {
        final NoiseRouter router;
        final DensityFunction initial;
        final Climate.Sampler sampler;
        final Point at = new Point();

        Mapped(Shape s) {
            this.router = s.router;
            ColumnVisitor v = new ColumnVisitor();
            NoiseRouter r = s.router;
            this.initial = r.initialDensityWithoutJaggedness().mapAll(v);
            this.sampler = new Climate.Sampler(r.temperature().mapAll(v), r.vegetation().mapAll(v), r.continents().mapAll(v), r.erosion().mapAll(v),
                    r.depth().mapAll(v), r.ridges().mapAll(v), s.spawnTarget);
        }
    }

    private static final ThreadLocal<Mapped> MAPPED = new ThreadLocal<>();

    private static Mapped mapped(Shape s) {
        Mapped m = MAPPED.get();
        if (m == null || m.router != s.router) {
            m = new Mapped(s);
            MAPPED.set(m);
        }
        return m;
    }

    private static final class ColumnVisitor implements DensityFunction.Visitor {
        private final Map<DensityFunction, DensityFunction> seen = new HashMap<>();

        @Override
        public DensityFunction apply(DensityFunction f) {
            if (f instanceof DensityFunctions.HolderHolder h) return h.function().value();
            if (f instanceof DensityFunctions.Marker m) {
                DensityFunctions.Marker.Type t = m.type();
                if (t == DensityFunctions.Marker.Type.FlatCache || t == DensityFunctions.Marker.Type.Cache2D)
                    return seen.computeIfAbsent(m, k -> new Col(m.wrapped(), t == DensityFunctions.Marker.Type.FlatCache));
                return m.wrapped(); // Single-point samples do not use interpolation or cell caches.
            }
            return f;
        }
    }

    /* Extra slots cover biome zoom beyond chunk edges. Flat caches sample quart corners at y=0. */
    static final class Col implements DensityFunction {
        private final DensityFunction f;
        private final boolean flat;
        private int x = Integer.MIN_VALUE, z = Integer.MIN_VALUE;
        private double v;
        private final int[] xs = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE}, zs = new int[3];
        private final double[] vs = new double[3];
        private final Point colAt = new Point();
        private int next;

        Col(DensityFunction f, boolean flat) {
            this.f = f;
            this.flat = flat;
        }

        @Override
        public double compute(FunctionContext c) {
            int bx = c.blockX(), bz = c.blockZ();
            if (flat) {
                bx &= ~3;
                bz &= ~3;
            }
            if (bx == x && bz == z) return v;
            double r = 0;
            boolean found = false;
            for (int i = 0; i < 3; i++) {
                if (xs[i] == bx && zs[i] == bz) {
                    r = vs[i];
                    found = true;

                    xs[i] = x;
                    zs[i] = z;
                    vs[i] = v;
                    break;
                }
            }
            if (!found) {
                if (flat) {
                    colAt.x = bx;
                    colAt.y = 0;
                    colAt.z = bz;
                    r = f.compute(colAt);
                } else {
                    r = f.compute(c);
                }
                xs[next] = x;
                zs[next] = z;
                vs[next] = v;
                next = (next + 1) % 3;
            }
            x = bx;
            z = bz;
            v = r;
            return r;
        }

        @Override
        public void fillArray(double[] a, ContextProvider p) {
            p.fillAllDirectly(a, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return visitor.apply(new Col(f.mapAll(visitor), flat));
        }

        @Override
        public double minValue() {
            return f.minValue();
        }

        @Override
        public double maxValue() {
            return f.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("Unium terrain preview cache");
        }
    }

    private static final class Point implements DensityFunction.FunctionContext {
        int x, y, z;

        @Override
        public int blockX() {
            return x;
        }

        @Override
        public int blockY() {
            return y;
        }

        @Override
        public int blockZ() {
            return z;
        }
    }

    /* Old-terrain blending is omitted. */
    static Holder<Biome> noiseBiome(Shape s, int qx, int qy, int qz) {
        return s.biomes.getNoiseBiome(qx, qy, qz, mapped(s).sampler);
    }

    /* Null means no preliminary surface was found. */
    static int[] preliminaryRange(Shape s, int cx, int cz) {
        Mapped m = mapped(s);
        Point p = m.at;
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int i = -1; i <= 5; i++) {
            for (int j = -1; j <= 5; j++) {
                p.x = (cx << 4) + i * 4;
                p.z = (cz << 4) + j * 4;
                for (int y = s.fullTop; y >= s.fullMinY; y -= s.cellHeight) {
                    p.y = y;
                    if (m.initial.compute(p) > 0.390625) {
                        lo = Math.min(lo, y);
                        hi = Math.max(hi, y);
                        break;
                    }
                }
            }
        }
        return hi == Integer.MIN_VALUE ? null : new int[] {lo, hi};
    }

    /* NaN means no density crossing was found. */
    private static double ground(Mapped m, Shape s, int x, int z, double threshold) {
        Point p = m.at;
        p.x = x;
        p.z = z;
        int step = s.cellHeight;
        int y = s.noiseTop;
        p.y = y;
        double prev = m.initial.compute(p);
        if (prev > threshold) return y;
        for (y -= step; y >= s.noiseMinY; y -= step) {
            p.y = y;
            double d = m.initial.compute(p);
            if (d > threshold) return y + step * (d - threshold) / (d - prev);
            prev = d;
        }
        return Double.NaN;
    }

    /* Height correction in blocks, learned from generated chunks. */
    static volatile int offset;
    /* Each threshold stores count, signed error sum and absolute error sum. */
    static final double[] CANDIDATES = {0.390625, 0.0};
    static final AtomicLongArray CAL = new AtomicLongArray(CANDIDATES.length * 3);
    private static final java.util.concurrent.atomic.AtomicLong calChunks = new java.util.concurrent.atomic.AtomicLong();

    /* Read heights after SURFACE. */
    static void calibrate(ServerLevel level, Shape s, ChunkAccess chunk) {
        if (s == null || (calChunks.incrementAndGet() & 7) != 0 || !chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR_WG)) return;
        Mapped m = mapped(s);
        ChunkPos pos = chunk.getPos();
        Heightmap floor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        for (int k = 0; k < 4; k++) {
            int lx = (k & 1) * 8 + 4, lz = (k >> 1) * 8 + 4;
            int real = floor.getFirstAvailable(lx, lz) - 1;
            if (real <= s.minY) continue;
            for (int c = 0; c < CANDIDATES.length; c++) {
                double g = ground(m, s, pos.getMinBlockX() + lx, pos.getMinBlockZ() + lz, CANDIDATES[c]);
                if (Double.isNaN(g)) continue;
                int d = real - (int) Math.floor(g);
                CAL.incrementAndGet(c * 3);
                CAL.addAndGet(c * 3 + 1, d);
                CAL.addAndGet(c * 3 + 2, Math.abs(d));
                if (ADAPT && CANDIDATES[c] == THRESHOLD) {
                    long n = CAL.get(c * 3);
                    if (n >= 32) offset = (int) Mth.clamp(Math.round((double) CAL.get(c * 3 + 1) / n), -24, 24);
                }
            }
        }
    }

    static void reset() {
        offset = 0;
        for (int i = 0; i < CAL.length(); i++) CAL.set(i, 0);
    }

    static String calibration() {
        StringBuilder sb = new StringBuilder("ground vs generated (real - preview, mean/mean abs) ");
        for (int c = 0; c < CANDIDATES.length; c++) {
            long n = CAL.get(c * 3);
            if (n == 0) continue;
            sb.append(String.format(java.util.Locale.ROOT, "%s%.3f: %.1f/%.1f", c == 0 ? "" : ", ", CANDIDATES[c], (double) CAL.get(c * 3 + 1) / n,
                    (double) CAL.get(c * 3 + 2) / n));
        }
        return sb.append(" over ").append(CAL.get(0)).append(" columns, offset ").append(offset).toString();
    }

    record Mat(BlockState top, BlockState under, BlockState floor, BlockState steep, boolean mountain) {
    }

    private static Mat mat(Shape s, Holder<Biome> b) {
        Mat m = s.mats.get(b);
        if (m == null) {
            m = classify(b);
            s.mats.put(b, m);
        }
        return m;
    }

    private static Mat classify(Holder<Biome> b) {
        BlockState grass = Blocks.GRASS_BLOCK.defaultBlockState(), dirt = Blocks.DIRT.defaultBlockState(), sand = Blocks.SAND.defaultBlockState(),
                stone = Blocks.STONE.defaultBlockState(), gravel = Blocks.GRAVEL.defaultBlockState();
        boolean mountain = b.is(BiomeTags.IS_MOUNTAIN) || b.is(Tags.Biomes.IS_PEAK) || b.is(Tags.Biomes.IS_SLOPE) || b.is(Tags.Biomes.IS_MOUNTAIN);
        boolean sea = b.is(BiomeTags.IS_OCEAN) || b.is(BiomeTags.IS_DEEP_OCEAN);
        BlockState floor = sea ? (b.is(BiomeTags.IS_DEEP_OCEAN) || b.value().getBaseTemperature() < 0.5f ? gravel : sand) : b.is(BiomeTags.IS_RIVER) ? sand : dirt;
        if (b.is(BiomeTags.IS_BADLANDS))
            return new Mat(Blocks.RED_SAND.defaultBlockState(), Blocks.TERRACOTTA.defaultBlockState(), Blocks.RED_SAND.defaultBlockState(), Blocks.TERRACOTTA.defaultBlockState(), true);
        if (b.is(Biomes.DESERT) || b.is(Tags.Biomes.IS_DESERT) || b.is(Tags.Biomes.IS_SANDY))
            return new Mat(sand, Blocks.SANDSTONE.defaultBlockState(), sand, Blocks.SANDSTONE.defaultBlockState(), mountain);
        if (b.is(BiomeTags.IS_BEACH)) return new Mat(sand, sand, sand, stone, mountain);
        if (b.is(Biomes.MUSHROOM_FIELDS) || b.is(Tags.Biomes.IS_MUSHROOM)) return new Mat(Blocks.MYCELIUM.defaultBlockState(), dirt, dirt, stone, mountain);
        if (b.is(Biomes.STONY_PEAKS) || b.is(Biomes.STONY_SHORE)) return new Mat(stone, stone, gravel, stone, true);
        if (b.is(Biomes.WINDSWEPT_GRAVELLY_HILLS)) return new Mat(gravel, gravel, gravel, stone, true);
        if (b.is(Biomes.MANGROVE_SWAMP)) return new Mat(Blocks.MUD.defaultBlockState(), Blocks.MUD.defaultBlockState(), Blocks.MUD.defaultBlockState(), stone, mountain);
        if (sea || b.is(BiomeTags.IS_RIVER)) return new Mat(sand, sand, floor, stone, mountain);
        return new Mat(grass, dirt, floor, stone, mountain);
    }

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    static final int NONE = Integer.MIN_VALUE;

    @SuppressWarnings("unchecked")
    static Built build(Shape s, int cx, int cz) {
        return build(s, cx, cz, null);
    }

    static Built build(Shape s, int cx, int cz, View view) {
        return build(s, cx, cz, view, null);
    }

    /* Supplied heights use z * 16 + x and NONE for missing ground. */
    @SuppressWarnings("unchecked")
    static Built build(Shape s, int cx, int cz, View view, int[] exact) {
        Mapped m = mapped(s);
        int bx0 = cx << 4, bz0 = cz << 4;
        int off = ADAPT ? offset : 0;
        // A 7 x 7 grid at four-block spacing includes a border around the chunk.
        double[] g = new double[49];
        if (exact == null)
            for (int i = 0; i < 7; i++)
                for (int j = 0; j < 7; j++) g[i * 7 + j] = ground(m, s, bx0 + (i - 1) * 4, bz0 + (j - 1) * 4, THRESHOLD);

        int[] h = new int[18 * 18];
        for (int x = -1; x <= 16; x++)
            for (int z = -1; z <= 16; z++)
                h[(x + 1) * 18 + z + 1] = exact == null ? interpolate(g, x, z, off, s) : (x | z) < 0 || x > 15 || z > 15 ? NONE : exact[z * 16 + x];

        Holder<Biome>[] biome = new Holder[16];
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                double gy = exact == null ? g[(i + 1) * 7 + j + 1] : exact[j * 64 + i * 4] == NONE ? Double.NaN : exact[j * 64 + i * 4];
                int y = Double.isNaN(gy) ? s.seaLevel : Mth.clamp((int) Math.floor(gy) + (exact == null ? off : 0), s.minY, s.maxY);
                biome[i * 4 + j] = s.biomes.getNoiseBiome(QuartPos.fromBlock(bx0) + i, QuartPos.fromBlock(y), QuartPos.fromBlock(bz0) + j, m.sampler);
            }
        }
        PalettedContainer<Holder<Biome>> biomes = new PalettedContainer<>(s.registry.asHolderIdMap(), biome[0], PalettedContainer.Strategy.SECTION_BIOMES);
        for (int qx = 0; qx < 4; qx++)
            for (int qz = 0; qz < 4; qz++)
                for (int qy = 0; qy < 4; qy++) biomes.getAndSetUnchecked(qx, qy, qz, biome[qx * 4 + qz]);

        PalettedContainer<BlockState>[] states = new PalettedContainer[s.sections];
        int[] top = new int[256], bottom = new int[256], groundY = new int[256];
        boolean[] dryCol = new boolean[256];
        int highest = s.minY;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        int water = s.seaLevel - 1;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int c = z * 16 + x;
                int y0 = h[(x + 1) * 18 + z + 1];
                if (y0 == NONE) {
                    top[c] = bottom[c] = s.minY;
                    groundY[c] = s.minY - 1;
                    if (view != null) {
                        view.ground[c] = view.top[c] = s.minY - 1;
                        view.block[c] = AIR;
                    }
                    continue;
                }
                int low = y0, slope = 0;
                for (int k = 0; k < 4; k++) {
                    int nx = x + (k == 0 ? -1 : k == 1 ? 1 : 0), nz = z + (k == 2 ? -1 : k == 3 ? 1 : 0);
                    int n = h[(nx + 1) * 18 + nz + 1];
                    // Supplied heights stop at the chunk edge, so extrapolate the slope.
                    if (n == NONE && exact != null && ((nx | nz) < 0 || nx > 15 || nz > 15))
                        low = Math.min(low, RawTerrain.beyondEdge(y0, h[(2 * x - nx + 1) * 18 + 2 * z - nz + 1]));
                    if (n == NONE) continue;
                    low = Math.min(low, n);
                    slope = Math.max(slope, Math.abs(n - y0));
                }
                Holder<Biome> b = biome[(x >> 2) * 4 + (z >> 2)];
                Mat mat = mat(s, b);
                boolean wet = y0 < water && s.fluid.getBlock() != Blocks.AIR;
                BlockState first, under = mat.under;
                if (wet) {
                    BlockState learnedFloor = BiomePreview.learnedFloor(b);
                    first = learnedFloor != null ? learnedFloor : mat.floor;
                    under = first;
                } else if (slope >= 3 && (mat.mountain || y0 >= s.seaLevel + 48)) {
                    first = mat.steep;
                    under = mat.steep;
                } else {
                    BlockState learned = BiomePreview.learnedGround(b);
                    first = learned != null ? learned : mat.top;
                    if (y0 >= s.seaLevel && first.is(Blocks.SAND)
                            && (b.is(BiomeTags.IS_OCEAN) || b.is(BiomeTags.IS_DEEP_OCEAN) || b.is(BiomeTags.IS_RIVER))) {
                        first = Blocks.GRASS_BLOCK.defaultBlockState();
                        under = Blocks.DIRT.defaultBlockState();
                    }
                    if (b.value().coldEnoughToSnow(at.set(bx0 + x, y0 + 1, bz0 + z))) first = Blocks.SNOW_BLOCK.defaultBlockState();
                }
                int from = Math.max(s.minY, low - (exact == null ? SHELL : SHELL_EXACT));
                for (int y = from; y <= y0; y++) set(states, s, x, y, z, y == y0 ? first : y >= y0 - 3 ? under : s.stone);
                int columnTop = y0;
                BlockState seen = first;
                if (wet) {
                    BlockState fluid = s.fluid;
                    boolean frozen = fluid.is(Blocks.WATER) && b.value().coldEnoughToSnow(at.set(bx0 + x, water, bz0 + z));
                    seen = frozen ? Blocks.ICE.defaultBlockState() : fluid;
                    for (int y = water - y0 <= FULL_WATER ? y0 + 1 : water - 2; y <= water; y++)
                        set(states, s, x, y, z, y == water && frozen ? Blocks.ICE.defaultBlockState() : fluid);
                    columnTop = water;
                }
                top[c] = columnTop + 1;
                bottom[c] = y0 + 1;
                groundY[c] = y0;
                dryCol[c] = !wet;
                highest = Math.max(highest, columnTop);
                if (view != null) {
                    view.ground[c] = y0;
                    view.top[c] = columnTop;
                    view.block[c] = seen;
                }
            }
        }
        highest = BiomePreview.paintCanopy(s, cx, cz, s.level.getSeed(), states, groundY, top, dryCol,
                (lx, ly, lz) -> biome[(lx >> 2) * 4 + (lz >> 2)], view, highest);
        LevelChunkSection[] sections = new LevelChunkSection[s.sections];
        LevelChunkSection empty = null;
        int kind = exact == null ? 0 : 3;
        SENT[kind].increment();
        SENT[kind + 2].add(BLOCKS.get()[0]);
        BLOCKS.get()[0] = 0;
        for (int i = 0; i < sections.length; i++) {
            if (states[i] != null) SENT[kind + 1].increment();
            if (states[i] != null) sections[i] = new LevelChunkSection(states[i], biomes);
            else sections[i] = empty != null ? empty : (empty = new LevelChunkSection(new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES), biomes));
        }
        SimpleBitStorage heights = new SimpleBitStorage(s.heightBits, 256);
        for (int c = 0; c < 256; c++) heights.set(c, Math.max(0, top[c] - s.minY));
        ClientboundLevelChunkWithLightPacket packet = Preview.packet(new ChunkPos(cx, cz), sections, s.minSection, heights.getRaw(), top, bottom, dryCol);
        return new Built(packet, highest);
    }

    /* Chunk, section and block counts for coarse heights, then supplied heights. */
    static final java.util.concurrent.atomic.LongAdder[] SENT = {new java.util.concurrent.atomic.LongAdder(), new java.util.concurrent.atomic.LongAdder(), new java.util.concurrent.atomic.LongAdder(),
            new java.util.concurrent.atomic.LongAdder(), new java.util.concurrent.atomic.LongAdder(), new java.util.concurrent.atomic.LongAdder()};
    private static final ThreadLocal<int[]> BLOCKS = ThreadLocal.withInitial(() -> new int[1]);

    private static void set(PalettedContainer<BlockState>[] states, Shape s, int x, int y, int z, BlockState state) {
        int i = (y >> 4) - s.minSection;
        if (i < 0 || i >= states.length) return;
        BLOCKS.get()[0]++;
        PalettedContainer<BlockState> c = states[i];
        if (c == null) states[i] = c = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY, AIR, PalettedContainer.Strategy.SECTION_STATES);
        c.getAndSetUnchecked(x, y & 15, z, state);
    }

    /* NONE denotes missing ground. */
    private static int interpolate(double[] g, int x, int z, int off, Shape s) {
        double gx = (x + 4) / 4.0, gz = (z + 4) / 4.0;
        int i = Math.min(5, (int) Math.floor(gx)), j = Math.min(5, (int) Math.floor(gz));
        double tx = gx - i, tz = gz - j;
        double a = g[i * 7 + j], b = g[(i + 1) * 7 + j], c = g[i * 7 + j + 1], d = g[(i + 1) * 7 + j + 1];
        double v;
        if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(c) || Double.isNaN(d)) {
            v = g[(tx < 0.5 ? i : i + 1) * 7 + (tz < 0.5 ? j : j + 1)];
            if (Double.isNaN(v)) return NONE;
        } else {
            v = Mth.lerp(tz, Mth.lerp(tx, a, b), Mth.lerp(tx, c, d));
        }
        return Mth.clamp((int) Math.floor(v) + off, s.minY, s.maxY);
    }
}
