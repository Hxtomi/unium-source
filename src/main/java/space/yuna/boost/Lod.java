package space.yuna.boost;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import space.yuna.boost.mixin.ChunkMapAccessor;

public final class Lod {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.distantPreviews"));

    static final double FAST_SPEED = TicketGovernor.number("unium.lodSpeed", 15);

    static final long ARRIVE_NANOS = Long.getLong("unium.lodArriveMs", 8000) * 1_000_000L;
    /* Negative disables slow-movement previews. */
    static final long SLOW_DELAY_NANOS = Long.getLong("unium.lodDelayMs", 2000) * 1_000_000L;
    /* Give disk loads time to finish before sending arrival previews. */
    static final long ARRIVE_DELAY_NANOS = Long.getLong("unium.lodArriveDelayMs", 400) * 1_000_000L;

    static final double LEAD_SECONDS = TicketGovernor.number("unium.lodLead", 0.4);
    static final int NEAR = Integer.getInteger("unium.lodNear", 2);
    static final int CLEAR = Integer.getInteger("unium.lodClear", 24);
    static final int RETRACT = CLEAR - 8;
    static final int MAX_SUBMIT = Integer.getInteger("unium.lodPerTick", 96);
    static final int MAX_PENDING = Integer.getInteger("unium.lodPending", 384);
    static final int CACHE = 256;
    /* Separate workers avoid structure and feature lock queues. */
    static final int THREADS = Math.max(1, Integer.getInteger("unium.lodThreads", Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() * 3 / 8))));
    private static final java.util.concurrent.atomic.AtomicInteger BUILDER_IDS = new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.ThreadPoolExecutor BUILDERS = new java.util.concurrent.ThreadPoolExecutor(THREADS, THREADS, 30,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "Unium-Terrain-Preview-" + BUILDER_IDS.incrementAndGet());
                t.setDaemon(true);
                return t;
            });

    static {
        BUILDERS.allowCoreThreadTimeOut(true);
    }

    static final boolean DEBUG = Boolean.getBoolean("unium.lodDebug");

    private static final boolean STAGE_PROBE = Boolean.getBoolean("unium.lodStageProbe");
    private static final long[] requestStages = new long[3], sendStages = new long[3];
    public static final boolean WOODLAND_PROBE = STAGE_PROBE && Boolean.getBoolean("unium.lodWoodlandProbe");
    private static final Map<ServerLevel, LongOpenHashSet> WOODLAND_RETURNS = new WeakHashMap<>();
    private static final LongAdder woodlandFaults = new LongAdder();
    // Keep diagnostics outside ChunkGenerator because its fields are checked for parallel FEATURES.
    private static volatile WoodlandRoots woodlandRoots;
    private static long woodlandAtRequest, woodlandAtSend, woodlandDropped;
    private static long debugAt;
    private static long debugSent, debugBuilt, debugSubmitted;
    static final LongAdder submitted = new LongAdder(), cacheHits = new LongAdder();

    /* FULL chunks may still be waiting for send and mesh work. */
    static final boolean SKIP_READY = Boolean.getBoolean("unium.lodSkipReady");
    public static final LongAdder built = new LongAdder(), buildNanos = new LongAdder(), sent = new LongAdder(), exactSent = new LongAdder(),
            replaced = new LongAdder(), retracted = new LongAdder(), heldNear = new LongAdder(), failures = new LongAdder(), heldForHeap = new LongAdder(),
            withoutClientSide = new LongAdder(), skippedStale = new LongAdder(), skippedReady = new LongAdder();

    private Lod() {
    }

    /* Server thread only. */
    static final class Seen {
        final ServerLevel level;
        final LongOpenHashSet real = new LongOpenHashSet();
        /* Preview positions mapped to their highest block. */
        final Long2IntOpenHashMap shown = new Long2IntOpenHashMap();
        final LongOpenHashSet exact = new LongOpenHashSet();
        final LongOpenHashSet pending = new LongOpenHashSet();
        final Long2LongOpenHashMap missing = new Long2LongOpenHashMap();
        long arrived;
        /* Login support does not imply PLAY readiness. */
        Boolean previewProtocol;
        /* Zero means no plan yet. */
        long planned;
        double x = Double.NaN, z, vx, vz;
        long t;

        Seen(ServerLevel level, long now) {
            this.level = level;
            this.arrived = now;
        }

        double speed() {
            return Math.hypot(vx, vz);
        }

        boolean tracks(ServerPlayer p) {
            if (previewProtocol == null) {
                previewProtocol = ServerSupport.hasPreviewProtocol(p);
                if (!previewProtocol) withoutClientSide.increment();
            }
            return previewProtocol;
        }

        boolean takes(ServerPlayer p) {
            return tracks(p) && ServerSupport.previewReady(p);
        }

        void observe(ServerPlayer p, long now) {
            double px = p.getX(), pz = p.getZ();
            if (!Double.isNaN(x)) {
                double dt = (now - t) / 1e9;
                double dx = px - x, dz = pz - z;
                if (dx * dx + dz * dz > 256 * 256) {
                    arrived = now;
                    vx = vz = 0;
                } else if (dt > 0.02) {
                    double a = Math.min(1, dt / 0.4);
                    vx += (dx / dt - vx) * a;
                    vz += (dz / dt - vz) * a;
                } else {
                    return;  
                }
            }
            x = px;
            z = pz;
            t = now;
        }
    }

    /* Server thread owns caches. Builders read views and update inFlight. */
    private static final class Area {
        final Long2ObjectLinkedOpenHashMap<LodTerrain.Built> cache = new Long2ObjectLinkedOpenHashMap<>();
        final LongOpenHashSet building = new LongOpenHashSet();
        /* Entries hold x, z, lookX, lookZ and view distance. Zero look accepts any direction. */
        volatile double[] views;
        /* Finished builds leave inFlight before server-thread delivery clears building. */
        final java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();
    }

    // The connection and client cache survive a respawn in the same level.
    private static final Map<ServerGamePacketListenerImpl, Seen> SEEN = new WeakHashMap<>();
    private static final Map<ServerLevel, Area> AREAS = new IdentityHashMap<>();
    private static final ConcurrentHashMap<ServerLevel, SurfaceCoverage> SURFACE_COVERAGE = new ConcurrentHashMap<>();
    private static final long SURFACE_COVERAGE_NANOS = 150_000_000L;

    private record SurfaceCoverage(long sampledAt, LongOpenHashSet shown) {
    }

    /* Stale samples can cause redundant builds. Delivery rechecks admission. */
    static boolean surfaceAlreadyShown(ServerLevel level, long key) {
        SurfaceCoverage coverage = SURFACE_COVERAGE.get(level);
        return coverage != null && System.nanoTime() - coverage.sampledAt() < SURFACE_COVERAGE_NANOS
                && coverage.shown().contains(key);
    }

    private static void publishSurfaceCoverage(ServerLevel level, List<ServerPlayer> players, long now) {
        if (players.size() == 1 && coarseActive() && Preview.enabled) {
            Seen seen = seen(players.get(0), level);
            if (!seen.shown.isEmpty()) {
                SURFACE_COVERAGE.put(level, new SurfaceCoverage(now, new LongOpenHashSet(seen.shown.keySet())));
                return;
            }
        }
        SURFACE_COVERAGE.remove(level);
    }
    private static final ConcurrentHashMap<ServerLevel, Optional<LodTerrain.Shape>> SHAPES = new ConcurrentHashMap<>();
    private record Done(ServerLevel level, Area area, long pos, LodTerrain.Built built) {
    }
    private static final ConcurrentLinkedQueue<Done> DONE = new ConcurrentLinkedQueue<>();
    private static final AtomicBoolean DRAIN = new AtomicBoolean();
    private static volatile boolean failed;

    static LodTerrain.Shape shape(ServerLevel level) {
        return SHAPES.computeIfAbsent(level, l -> Optional.ofNullable(LodTerrain.shape(l))).orElse(null);
    }

    /* Call after SURFACE. */
    public static void calibrate(ServerLevel level, ChunkAccess chunk) {
        if (!coarseActive() || !LodTerrain.ADAPT) return;
        try {
            LodTerrain.calibrate(level, shape(level), chunk);
        } catch (Throwable t) {
            fail("the ground of a generated chunk could not be compared", t);
        }
    }

    private static Seen seen(ServerPlayer p, ServerLevel level) {
        ServerGamePacketListenerImpl connection = p.connection;
        Seen s = SEEN.get(connection);
        if (s == null || s.level != level) {
            s = new Seen(level, System.nanoTime());
            if (connection != null) SEEN.put(connection, s);
        }
        return s;
    }

    private static int viewDistance(ServerLevel level) {
        return Mth.clamp(level.getServer().getPlayerList().getViewDistance(), 2, 32);
    }

    private static boolean clearOf(ServerPlayer p, int x, int z, int top, int margin) {
        int px = SectionPos.blockToSectionCoord(p.getBlockX()), pz = SectionPos.blockToSectionCoord(p.getBlockZ());
        if (Math.max(Math.abs(px - x), Math.abs(pz - z)) > NEAR) return true;
        return p.getY() - top >= margin;
    }

    /* Send guard used only on the server thread. */
    private static boolean own;
    /* Off-thread packet tracking runs on the server thread. */
    private static final ConcurrentLinkedQueue<Runnable> LATER = new ConcurrentLinkedQueue<>();
    public static final LongAdder realSeen = new LongAdder(), forgetSeen = new LongAdder();

    private static void sendOwn(ServerPlayer p, net.minecraft.network.protocol.Packet<?> packet) {
        own = true;
        try {
            p.connection.send(packet);
        } finally {
            own = false;
        }
    }

    /* Call before queuing. Foreign chunk packets count as real terrain. */
    public static void outgoing(ServerPlayer p, net.minecraft.network.protocol.Packet<?> packet) {
        boolean chunk = packet instanceof net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
        if (chunk && StageClock.ON) {
            var c = (net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket) packet;
            StageClock.sent(c.getX(), c.getZ());
        }
        if (!chunk && !(packet instanceof ClientboundForgetLevelChunkPacket)) return;
        boolean main = p.server.isSameThread();
        if (main && own) return;  
        ServerLevel level = p.serverLevel();
        int x, z;
        if (chunk) {
            var c = (net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket) packet;
            x = c.getX();
            z = c.getZ();
        } else {
            var f = (ClientboundForgetLevelChunkPacket) packet;
            x = f.getX();
            z = f.getZ();
        }
        ServerGamePacketListenerImpl listener = p.connection;
        if (!main) {
            LATER.add(() -> trackOutgoing(listener, level, x, z, chunk));
            return;
        }
        drainLater();
        trackOutgoing(listener, level, x, z, chunk);
    }

    private static void trackOutgoing(ServerGamePacketListenerImpl listener, ServerLevel level, int x, int z, boolean chunk) {
        // Discard bookkeeping from old connections or levels.
        ServerPlayer p = listener.player;
        if (p.connection != listener || p.serverLevel() != level || p.hasDisconnected()) return;
        if (chunk) realChunk(p, level, x, z);
        else forgot(p, level, x, z);
    }

    private static void drainLater() {
        Runnable r;
        while ((r = LATER.poll()) != null) r.run();
    }

    private static void realChunk(ServerPlayer p, ServerLevel level, int x, int z) {
        realSeen.increment();
        if (coarseActive() && (BiomePreview.LEARN_SURFACE || BiomePreview.CANOPY)) {
            net.minecraft.world.level.chunk.LevelChunk lc = level.getChunkSource().getChunkNow(x, z);
            if (lc != null) BiomePreview.observe(lc);
        }
        if (RawTerrain.COMPARE && coarseActive() && (realSeen.sum() & 7) == 0) compare(level, x, z);
        Seen s = seen(p, level);
        if (!s.tracks(p)) return;
        long key = ChunkPos.asLong(x, z);
        s.real.add(key);
        s.pending.remove(key);
        s.missing.remove(key);
        if (s.shown.containsKey(key)) {
            s.shown.remove(key);
            s.exact.remove(key);
            /* Leave replacement in place to keep the old mesh visible during rebuilding. */

            replaced.increment();
        }
    }

    private static void compare(ServerLevel level, int x, int z) {
        LodTerrain.Shape shape = shape(level);
        net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
        if (shape == null || chunk == null) return;
        BUILDERS.execute(() -> {
            try {
                RawTerrain.compare(shape, chunk);
            } catch (Throwable t) {
                LOGGER.warn("Unium: a preview could not be compared with its chunk ({})", t.toString(), t);
            }
        });
    }

    private static void forgot(ServerPlayer p, ServerLevel level, int x, int z) {
        forgetSeen.increment();
        Seen s = SEEN.get(p.connection);
        if (s == null || s.level != level) return;
        long key = ChunkPos.asLong(x, z);
        s.real.remove(key);
        s.shown.remove(key);
        s.exact.remove(key);
        s.missing.remove(key);
    }

    static void previewCacheChanged(ServerPlayer player) {
        Seen s = SEEN.get(player.connection);
        if (s == null || s.level != player.serverLevel()) return;
        s.shown.clear();
        s.exact.clear();
    }

    /* Server thread only. */
    public static boolean offerExact(ServerLevel level, ServerPlayer p, long pos, LodTerrain.Built b) {

        if (!Preview.enabled || stopped() || p.serverLevel() != level || p.hasDisconnected()) return false;
        Seen s = seen(p, level);
        if (!s.takes(p) || s.real.contains(pos) || s.exact.contains(pos)) return false;
        // Avoid another mesh rebuild while a fast player leaves the chunk.
        if (enabled && s.speed() >= FAST_SPEED) return false;
        int x = ChunkPos.getX(pos), z = ChunkPos.getZ(pos);
        if (!clearOf(p, x, z, b.top(), CLEAR)) {
            heldNear.increment();
            return false;
        }
        if (heapFull() || stopped() || !Preview.enabled) return false;
        if (Preview.FIRST_ONLY && s.shown.containsKey(pos)) {
            Preview.upgradesSkipped.increment();
            return false;
        }
        try {

            sendOwn(p, b.packet());
            s.shown.put(pos, b.top());
            s.exact.add(pos);
            exactSent.increment();
            return true;
        } catch (Throwable t) {
            fail("an exact terrain preview could not be sent", t);
            restorePoolShare();
            return false;
        }
    }

    private static final int[] ORDER;

    static {
        int r = 48;
        List<int[]> all = new ArrayList<>();
        for (int dx = -r; dx <= r; dx++)
            for (int dz = -r; dz <= r; dz++) all.add(new int[] {dx, dz, dx * dx + dz * dz});
        all.sort((a, b) -> Integer.compare(a[2], b[2]));
        ORDER = new int[all.size() * 3];
        for (int i = 0; i < all.size(); i++) System.arraycopy(all.get(i), 0, ORDER, i * 3, 3);
    }

    /* Distant waits may come from mods treating previews as real chunks. */
    static final int WAITS_LIMIT = 6;
    private static volatile boolean suspended;
    private static final long[] PREVIEW_WAITS = new long[WAITS_LIMIT];
    private static int previewWaitIndex;
    public static final LongAdder previewWaits = new LongAdder();

    private static boolean stopped() {
        return failed || suspended;
    }

    private static boolean coarseActive() {
        return enabled && !stopped();
    }

    /* Call before a server-thread chunk wait. */
    public static void serverWaits(ServerLevel level, int x, int z) {
        if (stopped() || (!enabled && !Preview.enabled) || SEEN.isEmpty()) return;
        // Nearby waits can be ordinary player movement.

        for (ServerPlayer p : level.players()) {
            int px = SectionPos.blockToSectionCoord(p.getBlockX()), pz = SectionPos.blockToSectionCoord(p.getBlockZ());
            if (Math.max(Math.abs(px - x), Math.abs(pz - z)) <= NEAR + 1) return;
        }
        long key = ChunkPos.asLong(x, z);
        boolean shown = false;
        for (Seen s : SEEN.values()) {
            if (s.level == level && s.shown.containsKey(key)) {
                shown = true;
                break;
            }
        }
        if (!shown) return;
        // Ignore waits inside ticks, which can load chunks independently of previews.

        java.util.List<String> frames = StackWalker.getInstance().walk(st -> st.map(f -> f.getClassName() + "." + f.getMethodName()).toList());
        for (String f : frames)
            if (f.equals("net.minecraft.server.MinecraftServer.m_5705_") || f.equals("net.minecraft.server.MinecraftServer.tickServer")) return;
        String caller = frames.stream().filter(n -> !n.startsWith("net.minecraft.") && !n.startsWith("java.") && !n.startsWith("space.yuna.")
                && !n.startsWith("net.minecraftforge.") && !n.startsWith("jdk.") && !n.startsWith("com.mojang.") && !n.startsWith("org.spongepowered.")
                && !n.startsWith("it.unimi.") && !n.startsWith("com.google.") // Vanilla also calls these libraries.
                && !n.startsWith("com.llamalad7.")).findFirst().orElse(null);
        if (caller == null) return;
        previewWaits.increment();
        long now = System.nanoTime();
        long oldest = PREVIEW_WAITS[previewWaitIndex];
        PREVIEW_WAITS[previewWaitIndex] = now;
        previewWaitIndex = (previewWaitIndex + 1) % WAITS_LIMIT;
        if (oldest != 0 && now - oldest < 60_000_000_000L) {
            suspended = true;
            restorePoolShare();
            LOGGER.warn("Unium: distant terrain previews off for this session: {} loads chunks that a client shows as previews, and the server "
                    + "had to make them while everyone waited", caller);
        }
    }

    /* Call at the end of a level tick on the server thread. */
    public static void tick(ServerLevel level) {
        try {
            drainLater();
            List<ServerPlayer> players = level.players();
            long now = System.nanoTime();
            for (ServerPlayer p : players) {
                Seen s = seen(p, level);
                s.observe(p, now);
                retract(p, s);
            }
            drain(); // Drain even when new previews are paused.
            if (coarseActive() && !players.isEmpty()) planPreviews(level, players, now);
            if (Preview.SKIP_COVERED_BUILD) publishSurfaceCoverage(level, players, now);
            if (!coarseActive() || heapHeld) restorePoolShare();
            else if (level == level.getServer().overworld()) poolShare(level);
        } catch (Throwable t) {
            fail("terrain previews could not be updated", t);
            restorePoolShare();
        }
    }

    private static void planPreviews(ServerLevel level, List<ServerPlayer> players, long now) {
        LodTerrain.Shape shape = shape(level);
        if (shape == null) return;
        Area area = AREAS.computeIfAbsent(level, l -> new Area());
        int vd = viewDistance(level);
        double[] views = new double[players.size() * 5];
        int nv = 0;
        for (ServerPlayer p : players) {
            if (!coarseActive()) return;
            Seen s = seen(p, level);
            if (!s.takes(p)) continue;
            boolean fastNow = s.speed() >= FAST_SPEED;
            float yawNow = p.getYRot() * Mth.DEG_TO_RAD;
            views[nv++] = p.getX();
            views[nv++] = p.getZ();
            views[nv++] = fastNow ? -Mth.sin(yawNow) : 0;
            views[nv++] = fastNow ? Mth.cos(yawNow) : 0;
            views[nv++] = (vd + 1) * 16.0;
            if (heapFull()) heldForHeap.increment();
            else plan(level, shape, area, p, s, vd, now);
            area.views = java.util.Arrays.copyOf(views, nv);
            if (DEBUG && now - debugAt > 1_000_000_000L) {
                debugAt = now;
                long se = sent.sum(), bu = built.sum(), su = submitted.sum();
                LOGGER.info("Unium lod: speed {} b/s, server chunk {},{}, sent {}/s, built {}/s, submitted {}/s, building {}, pending {}, shown {}, real {}, pool {}",
                        (int) s.speed(), p.getLastSectionPos().x(), p.getLastSectionPos().z(), se - debugSent, bu - debugBuilt, su - debugSubmitted,
                        area.building.size(), s.pending.size(), s.shown.size(), s.real.size(), PriorityPool.depth());
                debugSent = se;
                debugBuilt = bu;
                debugSubmitted = su;
            }
        }
    }

    static final double POOL_SHARE = TicketGovernor.number("unium.lodPoolShare", defaultPoolShare());

    /* Leave CPU time for preview workers and the integrated client. */
    private static double defaultPoolShare() {
        int cpus = Runtime.getRuntime().availableProcessors();
        int client = net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT ? 4 : 0;
        return Mth.clamp((cpus - THREADS - client) / (double) cpus, 0.25, 1.0);
    }

    static final double SHARE_SPEED = TicketGovernor.number("unium.lodPoolShareSpeed", 80);
    private static boolean poolLimited;

    private static void poolShare(ServerLevel level) {
        if (POOL_SHARE >= 1 || Companion.on()) return; // C2ME owns its pool in companion mode.
        // Use all dimensions so the pool recovers after the last flier leaves.
        List<ServerPlayer> players = level.getServer().getPlayerList().getPlayers();
        if (players.isEmpty()) {
            restorePoolShare();
            return;
        }
        for (ServerPlayer p : players) {
            Seen s = SEEN.get(p.connection);
            if (s == null || s.level != p.serverLevel() || !AREAS.containsKey(s.level)
                    || s.speed() < SHARE_SPEED || !s.takes(p)) {
                restorePoolShare();
                return;
            }
        }
        poolLimited = true;
        PriorityPool.share(POOL_SHARE);
    }

    private static void restorePoolShare() {
        if (!poolLimited) return;
        PriorityPool.share(1);
        poolLimited = false;
    }

    static final double HEAP_HIGH = TicketGovernor.number("unium.lodHeapHigh", 0.92), HEAP_LOW = TicketGovernor.number("unium.lodHeapLow", 0.85);
    private static boolean heapHeld;
    private static long heapSampledAt;

    static boolean heapFull() {
        long now = System.nanoTime();
        if (now - heapSampledAt >= 1_000_000_000L) { // The ticket governor may be disabled, so sample heap pressure here too.
            heapSampledAt = now;
            HeapGuard.sample();
        }
        double h = HeapGuard.afterGc;
        if (h <= 0) return heapHeld = false;
        if (!heapHeld && h >= HEAP_HIGH) heapHeld = true;
        else if (heapHeld && h < HEAP_LOW) heapHeld = false;
        return heapHeld;
    }

    private static void retract(ServerPlayer p, Seen s) {
        if (s.shown.isEmpty() || p.hasDisconnected()) return;
        int px = SectionPos.blockToSectionCoord(p.getBlockX()), pz = SectionPos.blockToSectionCoord(p.getBlockZ());
        for (int dx = -NEAR; dx <= NEAR; dx++) {
            for (int dz = -NEAR; dz <= NEAR; dz++) {
                long key = ChunkPos.asLong(px + dx, pz + dz);
                if (!s.shown.containsKey(key) || p.getY() - s.shown.get(key) >= RETRACT) continue;
                try {
                    /* A real packet may be in transit. The client checks that this is still a preview. */
                    if (!ServerSupport.retractPreview(p, s.level, key)) continue;
                    s.shown.remove(key);
                    s.exact.remove(key);
                    retracted.increment();
                } catch (Throwable t) {
                    fail("a terrain preview could not be retracted", t);
                    return; // Keep tracking for a retry or real replacement.
                }
            }
        }
    }

    private static void plan(ServerLevel level, LodTerrain.Shape shape, Area area, ServerPlayer p, Seen s, int vd, long now) {
        boolean fast = s.speed() >= FAST_SPEED;

        long delay = fast ? 0 : now - s.arrived < ARRIVE_NANOS ? ARRIVE_DELAY_NANOS : SLOW_DELAY_NANOS;
        if (delay < 0) return;
        SectionPos sp = p.getLastSectionPos();
        int cx = sp.x(), cz = sp.z();
        int ox = cx, oz = cz, lead = 0;
        if (s.speed() >= FAST_SPEED) {
            int lx = (int) Math.round(s.vx * LEAD_SECONDS / 16), lz = (int) Math.round(s.vz * LEAD_SECONDS / 16);
            int cap = Math.max(1, vd / 2);
            lx = Mth.clamp(lx, -cap, cap);
            lz = Mth.clamp(lz, -cap, cap);
            ox += lx;
            oz += lz;
            lead = Math.max(Math.abs(lx), Math.abs(lz));
        }
        int reach = vd + lead + 2;
        int limit = reach * reach;
        float yaw = p.getYRot() * Mth.DEG_TO_RAD;
        double lookX = -Mth.sin(yaw), lookZ = Mth.cos(yaw);
        // Allow slow ticks to catch up without an unbounded submission burst.

        double ticks = s.planned == 0 || !BUDGET_SCALE ? 1 : Math.min(4, Math.max(1, (now - s.planned) / 50_000_000.0));
        s.planned = now;
        int budget = (int) Math.round(MAX_SUBMIT * ticks);
        if (s.missing.size() > 8192) s.missing.clear();
        for (int i = 0; i < ORDER.length; i += 3) {
            if (ORDER[i + 2] > limit) break;
            int x = ox + ORDER[i], z = oz + ORDER[i + 1];
            if (!ChunkMap.isChunkInRange(x, z, cx, cz, vd)) continue;
            long key = ChunkPos.asLong(x, z);
            if (s.real.contains(key) || s.shown.containsKey(key) || s.pending.contains(key)) continue;
            if (SKIP_READY && level.getChunkSource().chunkMap instanceof ChunkMapAccessor map) {
                ChunkHolder holder = map.unium$visibleHolder(key);
                if (holder != null && completed(holder, ChunkStatus.FULL)) {
                    skippedReady.increment();
                    continue;
                }
            }
            if (fast && !ahead(p, x, z, lookX, lookZ)) continue;
            if (delay > 0) {
                long since = s.missing.get(key);
                if (since == 0) {
                    s.missing.put(key, now);
                    continue;
                }
                if (now - since < delay) continue;
            }
            LodTerrain.Built b = area.cache.getAndMoveToFirst(key);
            if (b != null) {
                cacheHits.increment();
                trySend(level, p, s, key, b);
                continue;
            }
            if (area.inFlight.get() >= MAX_PENDING) break;
            s.pending.add(key);
            if (area.building.add(key)) {
                submitted.increment();
                area.inFlight.incrementAndGet();
                if (STAGE_PROBE && s.speed() >= SHARE_SPEED) sampleStage(level, key, requestStages);
                submit(level, shape, area, key);
            }
            if (--budget <= 0) break;
        }
    }

    static final double AHEAD_COS = Math.cos(Math.toRadians(TicketGovernor.number("unium.lodAhead", 100)));
    static final int AROUND = 4;

    private static boolean ahead(ServerPlayer p, int x, int z, double lookX, double lookZ) {
        double dx = (x << 4) + 8 - p.getX(), dz = (z << 4) + 8 - p.getZ();
        double d = Math.sqrt(dx * dx + dz * dz);
        if (d <= AROUND * 16) return true;
        return (dx * lookX + dz * lookZ) / d >= AHEAD_COS;
    }

    /* Reject builds from previous server sessions. */
    private static final java.util.concurrent.atomic.AtomicInteger GENERATION = new java.util.concurrent.atomic.AtomicInteger();

    /* Retain edge requests while the queue is short to avoid preview gaps. */
    static final boolean STALE_SKIP = !"false".equals(System.getProperty("unium.lodStaleSkip"));
    static final boolean BUDGET_SCALE = !"false".equals(System.getProperty("unium.lodBudgetScale"));
    static final boolean COASTAL_DETAIL = Boolean.getBoolean("unium.lodCoastalDetail");
    static final LongAdder coastalDetail = new LongAdder();

    private static boolean stale(Area area, int x, int z) {
        if (!STALE_SKIP || area.inFlight.get() < MAX_PENDING / 2) return false;
        double[] v = area.views;
        if (v == null || v.length == 0) return false;
        double cx = (x << 4) + 8, cz = (z << 4) + 8;
        for (int i = 0; i + 4 < v.length; i += 5) {
            double dx = cx - v[i], dz = cz - v[i + 1], range = v[i + 4];
            if (Math.abs(dx) > range || Math.abs(dz) > range) continue;
            double lx = v[i + 2], lz = v[i + 3];
            if (lx == 0 && lz == 0) return false;
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d <= AROUND * 16 || (dx * lx + dz * lz) / d >= AHEAD_COS) return false;
        }
        return true;
    }

    private static void submit(ServerLevel level, LodTerrain.Shape shape, Area area, long key) {
        int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
        int generation = GENERATION.get();
        BUILDERS.execute(() -> {
            if (generation != GENERATION.get()) return;
            LodTerrain.Built b = null;
            try {
                boolean active = coarseActive();
                if (active && stale(area, x, z)) {
                    skippedStale.increment();
                } else if (active) {
                    long t0 = System.nanoTime();
                    try {

                        int[] range = null;
                        if (RawTerrain.enabled && !RawTerrain.failed) {
                            int waiting = area.inFlight.get();
                            boolean behind = waiting >= RawTerrain.backlogLimit();
                            boolean coast = behind && COASTAL_DETAIL && THREADS >= 4 && waiting <= MAX_PENDING / 2
                                    && RawTerrain.nearWaterline(shape, range = LodTerrain.preliminaryRange(shape, x, z));
                            int limit = behind ? 1 : Math.max(1, THREADS / 2);
                            if ((!behind || coast) && RawTerrain.tryAcquire(limit)) {
                                try {
                                    if (coast) {
                                        b = RawTerrain.build(shape, x, z, null, range);
                                        if (b != null) coastalDetail.increment();
                                    } else {
                                        b = RawTerrain.build(shape, x, z, null);
                                    }
                                } catch (Throwable t) {
                                    RawTerrain.failed = true;
                                    LOGGER.warn("Unium: the generator's own terrain could not be made outside the world, distant previews show its heights only ({})", t.toString(), t);
                                } finally {
                                    RawTerrain.running.decrementAndGet();
                                }
                            } else {
                                RawTerrain.coarseInstead.increment();
                            }
                        }
                        if (b == null && SharpTerrain.ENABLED && !SharpTerrain.failed) {
                            try {
                                b = SharpTerrain.build(shape, x, z, null, range);
                            } catch (Throwable t) {
                                SharpTerrain.failed = true;
                                LOGGER.warn("Unium: distant previews stay coarse, the generator's heights could not be worked out ({})", t.toString(), t);
                            }
                        }
                        if (b == null) b = LodTerrain.build(shape, x, z);
                        built.increment();
                        buildNanos.add(System.nanoTime() - t0);
                    } catch (Throwable t) {
                        fail("a terrain preview could not be built", t);
                    }
                }
            } finally {
                area.inFlight.decrementAndGet();  
            }
            if (generation != GENERATION.get()) return;
            DONE.add(new Done(level, area, key, b));
            if (DRAIN.compareAndSet(false, true))
                ((space.yuna.boost.mixin.ChunkMapAccessor) level.getChunkSource().chunkMap).unium$mainThreadExecutor().execute(Lod::drain);
        });
    }

    /* Server thread only. */
    private static void drain() {
        DRAIN.set(false);
        drainLater();
        if (!coarseActive()) restorePoolShare();
        Done d;
        while ((d = DONE.poll()) != null) {
            Area area = AREAS.get(d.level);
            if (area != d.area) continue;
            area.building.remove(d.pos);
            if (d.built != null && coarseActive()) {
                area.cache.putAndMoveToFirst(d.pos, d.built);
                while (area.cache.size() > CACHE) area.cache.removeLast();
            }
            for (ServerPlayer p : d.level.players()) {
                Seen s = SEEN.get(p.connection);
                if (s == null || s.level != d.level || !s.pending.remove(d.pos) || d.built == null) continue;
                trySend(d.level, p, s, d.pos, d.built);
            }
        }
    }

    private static void trySend(ServerLevel level, ServerPlayer p, Seen s, long key, LodTerrain.Built b) {
        try {
            if (!coarseActive() || p.level() != level || p.hasDisconnected() || s.real.contains(key) || s.shown.containsKey(key)) return;
            if (SKIP_READY && level.getChunkSource().chunkMap instanceof ChunkMapAccessor map) {
                ChunkHolder holder = map.unium$visibleHolder(key);
                if (holder != null && completed(holder, ChunkStatus.FULL)) {
                    skippedReady.increment();
                    return;
                }
            }
            int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
            SectionPos sp = p.getLastSectionPos();
            if (!ChunkMap.isChunkInRange(x, z, sp.x(), sp.z(), viewDistance(level))) return;
            if (!clearOf(p, x, z, b.top(), CLEAR)) {
                heldNear.increment();
                return;
            }
            if (heapFull() || !coarseActive() || !s.takes(p)) return;
            if (STAGE_PROBE && s.speed() >= SHARE_SPEED) sampleStage(level, key, sendStages);
            sendOwn(p, b.packet());
            s.shown.put(key, b.top());
            sent.increment();
        } catch (Throwable t) {
            fail("a terrain preview could not be sent", t);
            restorePoolShare();
        }
    }

    private record WoodlandRoots(RegistryAccess registryAccess, PlacedFeature coniferous, PlacedFeature seasonal) {
    }

    public static void woodlandReturned(WorldGenRegion region, PlacedFeature feature) {
        ServerLevel level = region.getLevel();
        if (level.dimension() != net.minecraft.world.level.Level.OVERWORLD || !level.getServer().isRunning()) return;
        var access = region.registryAccess();
        WoodlandRoots roots = woodlandRoots;
        if (roots == null || roots.registryAccess() != access) {
            var registry = access.registryOrThrow(Registries.PLACED_FEATURE);
            roots = new WoodlandRoots(access,
                    registry.get(new ResourceLocation("biomesoplenty", "trees_coniferous_forest")),
                    registry.get(new ResourceLocation("biomesoplenty", "trees_seasonal_forest")));
            synchronized (WOODLAND_RETURNS) {
                if (!level.getServer().isRunning()) return;
                woodlandRoots = roots;
            }
        }
        if (feature != roots.coniferous() && feature != roots.seasonal()) return;
        long key = region.getCenter().toLong();
        synchronized (WOODLAND_RETURNS) {
            if (!level.getServer().isRunning()) return;
            var returned = WOODLAND_RETURNS.computeIfAbsent(level, ignored -> new LongOpenHashSet());
            if (returned.size() < 16384 || returned.contains(key)) returned.add(key);
            else woodlandDropped++;
        }
    }

    public static void woodlandProbeFault() {
        woodlandFaults.increment();
    }

    private static void sampleStage(ServerLevel level, long key, long[] counts) {
        if (!(level.getChunkSource().chunkMap instanceof ChunkMapAccessor map)) return;
        ChunkHolder holder = map.unium$visibleHolder(key);
        int stage = holder != null && completed(holder, ChunkStatus.FEATURES) ? 2
                : holder != null && completed(holder, ChunkStatus.SURFACE) ? 1 : 0;
        counts[stage]++;
        if (!WOODLAND_PROBE || stage == 2) return;
        synchronized (WOODLAND_RETURNS) {
            var returned = WOODLAND_RETURNS.get(level);
            if (returned == null || !returned.contains(key)) return;
            if (counts == requestStages) woodlandAtRequest++;
            else woodlandAtSend++;
        }
    }

    private static String woodlandSummary() {
        synchronized (WOODLAND_RETURNS) {
            int centers = WOODLAND_RETURNS.values().stream().mapToInt(LongOpenHashSet::size).sum();
            return ", woodland returns with no observed completed FEATURES at " + woodlandAtRequest
                    + " build submissions and " + woodlandAtSend + " send attempts, " + centers
                    + " source centers, " + woodlandDropped + " over the limit, " + woodlandFaults.sum() + " probe errors";
        }
    }

    private static boolean completed(ChunkHolder holder, ChunkStatus status) {
        var future = holder.getFutureIfPresentUnchecked(status);
        if (future.isCompletedExceptionally()) return false;
        var result = future.getNow(null);
        return result != null && result.left().isPresent();
    }

    private static void fail(String what, Throwable t) {
        failures.increment();
        if (!failed) {
            failed = true;
            LOGGER.warn("Unium: distant terrain previews off, {} ({})", what, t.toString(), t);
        }
    }

    /* Release level and player references on server stop. */
    public static void clear() {
        GENERATION.incrementAndGet();
        LodTerrain.reset();
        RawTerrain.reset();
        BiomePreview.reset();
        restorePoolShare();
        suspended = false;
        java.util.Arrays.fill(PREVIEW_WAITS, 0);
        SEEN.clear();
        LATER.clear();
        AREAS.clear();
        SURFACE_COVERAGE.clear();
        SHAPES.clear();
        DONE.clear();
        DRAIN.set(false);
        java.util.Arrays.fill(requestStages, 0);
        java.util.Arrays.fill(sendStages, 0);
        if (WOODLAND_PROBE) {
            synchronized (WOODLAND_RETURNS) {
                WOODLAND_RETURNS.clear();
                woodlandRoots = null;
                woodlandAtRequest = woodlandAtSend = woodlandDropped = 0;
                woodlandFaults.reset();
            }
        }
    }

    public static String summary() {
        if (!enabled) return "distant terrain previews off";
        long n = built.sum();
        return "distant terrain previews: " + n + " built" + (n > 0 ? String.format(java.util.Locale.ROOT, " (%.2f ms each)", buildNanos.sum() / 1e6 / n) : "")
                + ", " + sent.sum() + " sent, " + exactSent.sum() + " exact sent, " + replaced.sum() + " replaced by the real chunk (" + realSeen.sum()
                + " real chunks and " + forgetSeen.sum() + " forgets seen going out), " + skippedStale.sum() + " not built (passed by), " + skippedReady.sum() + " not built (chunk ready), " + retracted.sum()
                + " taken back near a player, " + heldNear.sum() + " held back near a player" + RawTerrain.summary() + SharpTerrain.summary() + (COASTAL_DETAIL ? ", " + coastalDetail.sum() + " shoreline previews made by the generator under load" : "") + "; " + LodTerrain.calibration() + "; " + BiomePreview.summary()
                + (PriorityPool.limitedTicks.sum() > 0 ? "; generation on " + Math.round(POOL_SHARE * 100) + " % of its threads for " + PriorityPool.limitedTicks.sum() / 20 + " s of fast flight" : "")
                + (heldForHeap.sum() > 0 ? "; paused " + heldForHeap.sum() / 20 + " s for a full heap" : "")
                + (withoutClientSide.sum() > 0 ? "; " + withoutClientSide.sum() + "x a player without Unium's client side (real chunks only)" : "")
                + (previewWaits.sum() > 0 ? "; server waited " + previewWaits.sum() + "x for chunks shown as previews" : "")
                + (STAGE_PROBE ? "; available stage (before surface / surface / features), at request "
                    + java.util.Arrays.toString(requestStages) + ", at send " + java.util.Arrays.toString(sendStages) : "")
                + (WOODLAND_PROBE ? woodlandSummary() : "")
                + (suspended ? "; suspended (a mod loaded previewed chunks)" : "") + (failed ? "; stopped after an error" : "");
    }
}
