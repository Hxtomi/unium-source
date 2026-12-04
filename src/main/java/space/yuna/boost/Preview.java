package space.yuna.boost;

import io.netty.buffer.Unpooled;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/* SURFACE snapshots omit later carving, features and structure placement. */
public final class Preview {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    /* Opt-in because each SURFACE preview adds a client mesh rebuild. */
    public static volatile boolean enabled = "true".equals(System.getProperty("unium.preview"));

    static final boolean FIRST_ONLY = Boolean.getBoolean("unium.previewFirstOnly");
    static final LongAdder upgradesSkipped = new LongAdder();
    static final boolean SKIP_COVERED_BUILD = FIRST_ONLY && Boolean.getBoolean("unium.previewSkipCoveredBuild");
    private static final LongAdder coveredBuildsSkipped = new LongAdder();
    static final int MIN_DISTANCE = Integer.getInteger("unium.previewMinDistance", 2);
    /* Client marker for suppressing normal chunk events. */
    public static final String MARK = "unium_preview";

    public static final boolean CORRIDOR = "true".equals(System.getProperty("unium.previewCorridor"));
    /* Stored previews are owned by the server thread. */
    static final int STORE_MAX = Integer.getInteger("unium.previewStore", 1024);
    static final long STORE_NANOS = 20_000_000_000L;
    private static final java.util.Map<ServerLevel, it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<Stored>> STORE = new java.util.IdentityHashMap<>();
    public static final LongAdder built = new LongAdder(), sent = new LongAdder(), late = new LongAdder(), bytes = new LongAdder(), stored = new LongAdder(), storedSent = new LongAdder();

    private record Stored(LodTerrain.Built built, long since) {
    }
    private static volatile boolean failed;

    private Preview() {
    }

    static final java.util.concurrent.atomic.AtomicLongArray LATENCY = new java.util.concurrent.atomic.AtomicLongArray(7), AHEAD = new java.util.concurrent.atomic.AtomicLongArray(8);
    static final double[] LATENCY_MAX = {0.25, 0.5, 1, 1.5, 2, 3, Double.MAX_VALUE};
    static final double[] AHEAD_MAX = {-4, 0, 4, 8, 12, 16, 24, Double.MAX_VALUE};

    /* Capture after SURFACE, before the next stage can write. */
    public static void afterSurface(ServerLevel level, ChunkAccess chunk) {
        Lod.calibrate(level, chunk);
        if (!enabled || failed) return;
        ChunkPos pos = chunk.getPos();
        Long since = PlayerFocus.CORRIDOR_SINCE.remove(pos.toLong());
        double[] h = PlayerFocus.corridorHeading;
        if (since != null && h != null) {
            double s = (System.nanoTime() - since) / 1e9;
            int i = 0;
            while (s > LATENCY_MAX[i]) i++;
            LATENCY.incrementAndGet(i);
            double a = (pos.x + 0.5 - h[0]) * h[2] + (pos.z + 0.5 - h[1]) * h[3];
            int j = 0;
            while (a > AHEAD_MAX[j]) j++;
            AHEAD.incrementAndGet(j);
        }
        int d = PlayerFocus.distanceToPlayer(pos.x, pos.z);
        int view = level.getServer().getPlayerList().getViewDistance();
        if (d > view + (CORRIDOR ? PlayerFocus.CORRIDOR_MAX : 1)) return;
        if (SKIP_COVERED_BUILD && !CORRIDOR && Lod.surfaceAlreadyShown(level, pos.toLong())) {
            coveredBuildsSkipped.increment();
            return;
        }
        LodTerrain.Built packet;
        try {
            packet = build(level, chunk);
        } catch (Throwable t) {
            failed = true;
            LOGGER.warn("Unium: terrain previews off, a preview could not be built ({})", t.toString());
            return;
        }
        if (packet == null) return;
        built.increment();
        // This executor also progresses during server-thread chunk waits.
        ((space.yuna.boost.mixin.ChunkMapAccessor) level.getChunkSource().chunkMap).unium$mainThreadExecutor().execute(() -> send(level, pos, packet));
    }

    /* Server thread only. */
    private static void send(ServerLevel level, ChunkPos pos, LodTerrain.Built packet) {
        try {
            var map = level.getChunkSource().chunkMap;
            ChunkHolder holder = ((space.yuna.boost.mixin.ChunkMapAccessor) map).unium$visibleHolder(pos.toLong());
            if (holder != null && holder.getTickingChunk() != null) {
                late.increment();
                return;
            }
            boolean any = false;
            for (ServerPlayer p : map.getPlayers(pos, false)) {
                any = true;
                if (Lod.offerExact(level, p, pos.toLong(), packet)) sent.increment();
            }
            if (!any && CORRIDOR) {

                var store = STORE.computeIfAbsent(level, l -> new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<>());
                store.put(pos.toLong(), new Stored(packet, System.nanoTime()));
                stored.increment();
                while (store.size() > STORE_MAX) store.removeFirst();
            }
        } catch (Throwable t) {
            failed = true;
            LOGGER.warn("Unium: terrain previews off, a preview could not be sent ({})", t.toString());
        }
    }

    public static final LongAdder enteredCalls = new LongAdder(), enteredMisses = new LongAdder(), enteredDropped = new LongAdder(), enteredNear = new LongAdder();

    public static void entered(ServerLevel level, ServerPlayer player, ChunkPos pos) {
        if (!enabled || failed || !CORRIDOR) return;
        enteredCalls.increment();
        var store = STORE.get(level);
        if (store == null || store.isEmpty()) {
            enteredMisses.increment();
            return;
        }
        Stored s = store.get(pos.toLong());
        if (s == null) {
            enteredMisses.increment();
            return;
        }
        try {
            ChunkHolder holder = ((space.yuna.boost.mixin.ChunkMapAccessor) level.getChunkSource().chunkMap).unium$visibleHolder(pos.toLong());
            if ((holder != null && holder.getTickingChunk() != null) || System.nanoTime() - s.since > STORE_NANOS) {
                store.remove(pos.toLong());
                enteredDropped.increment();
                return;
            }
            if (Lod.offerExact(level, player, pos.toLong(), s.built)) storedSent.increment();
            else enteredNear.increment();
        } catch (Throwable t) {
            failed = true;
            LOGGER.warn("Unium: terrain previews off, a stored preview could not be sent ({})", t.toString());
        }
    }

    /* Clear on server stop to release level references. */
    public static void clear() {
        STORE.clear();
        Lod.clear();
        FlightZone.clear();
    }

    static LodTerrain.Built build(ServerLevel level, ChunkAccess chunk) {
        ChunkPos pos = chunk.getPos();
        LevelChunkSection[] sections = chunk.getSections();
        int minY = chunk.getMinBuildHeight();
        /* Reuse primed heightmaps so snapshotting does not mutate the chunk. */

        if (!chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE_WG) || !chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR_WG)) return null;
        Heightmap surface = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        Heightmap floor = chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        int[] top = new int[256], bottom = new int[256];
        int highest = Integer.MIN_VALUE;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                int i = z * 16 + x;
                top[i] = surface.getFirstAvailable(x, z);
                bottom[i] = floor.getFirstAvailable(x, z);
                highest = Math.max(highest, top[i]);
            }
        }
        return new LodTerrain.Built(packet(pos, sections, chunk.getMinSection(), surface.getRawData(), top, bottom), highest - 1);
    }

    /* Sky light is approximated. Previews contain no block light. */
    static ClientboundLevelChunkWithLightPacket packet(ChunkPos pos, LevelChunkSection[] sections, int minSection, long[] heights, int[] top, int[] bottom) {
        return packet(pos, sections, minSection, heights, top, bottom, null);
    }

    static ClientboundLevelChunkWithLightPacket packet(ChunkPos pos, LevelChunkSection[] sections, int minSection, long[] heights, int[] top, int[] bottom, boolean[] dry) {
        int highest = Integer.MIN_VALUE, lowestLit = Integer.MAX_VALUE;
        for (int c = 0; c < top.length; c++) {
            highest = Math.max(highest, top[c]);

            lowestLit = Math.min(lowestLit, Math.min(top[c], dry != null && dry[c] ? bottom[c] : Math.max(bottom[c], top[c] - 14)));
        }
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer(16384));
        buf.writeInt(pos.x);
        buf.writeInt(pos.z);
        CompoundTag heightmaps = new CompoundTag();
        heightmaps.put(Heightmap.Types.MOTION_BLOCKING.getSerializationKey(), new LongArrayTag(heights.clone()));
        heightmaps.put(Heightmap.Types.WORLD_SURFACE.getSerializationKey(), new LongArrayTag(heights.clone()));
        heightmaps.putByte(MARK, (byte) 1);
        buf.writeNbt(heightmaps);
        int size = 0;
        for (LevelChunkSection s : sections) size += s.getSerializedSize();
        buf.writeVarInt(size);
        int start = buf.writerIndex();
        for (LevelChunkSection s : sections) s.write(buf);
        // Vanilla's section size is an upper bound. Zero-fill unused bytes.
        int written = buf.writerIndex() - start;
        if (written > size) throw new IllegalStateException("sections took " + written + " bytes, more than their size " + size);
        buf.writeZero(size - written);
        buf.writeVarInt(0); // No block entities.
        /* Omitting light at the surface can leave stale dark sections. */

        int lightSections = sections.length + 2, minLightSection = minSection - 1;
        BitSet skyMask = new BitSet(), emptySky = new BitSet(), emptyBlock = new BitSet();
        List<byte[]> sky = new java.util.ArrayList<>();
        for (int i = 0; i < lightSections; i++) {
            int y0 = (minLightSection + i) << 4;

            if (y0 >= highest || y0 + 15 < lowestLit) continue;
            byte[] data = new byte[2048];
            boolean any = false;
            for (int y = 0; y < 16; y++) {
                int wy = y0 + y;
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        int c = z * 16 + x, v;
                        if (wy >= top[c]) v = 15;
                        else if (wy >= bottom[c]) v = (dry != null && dry[c]) ? 13 : Math.max(0, 15 - (top[c] - wy));
                        else v = 0;
                        if (v == 0) continue;
                        any = true;
                        int index = y << 8 | z << 4 | x;
                        data[index >> 1] |= (byte) (v << ((index & 1) * 4));
                    }
                }
            }
            if (any) {
                skyMask.set(i);
                sky.add(data);
            }
        }
        buf.writeBitSet(skyMask);
        buf.writeBitSet(new BitSet());
        buf.writeBitSet(emptySky);
        buf.writeBitSet(emptyBlock);
        buf.writeCollection(sky, FriendlyByteBuf::writeByteArray);
        buf.writeCollection(List.<byte[]>of(), FriendlyByteBuf::writeByteArray);
        bytes.add(buf.writerIndex());
        ClientboundLevelChunkWithLightPacket packet = new ClientboundLevelChunkWithLightPacket(buf);
        buf.release();
        return packet;
    }

    public static String summary() {
        return enabled ? "terrain previews " + built.sum() + " built, " + sent.sum() + " sent, " + late.sum() + " not needed (finished first), "
                + stored.sum() + " made ahead (" + storedSent.sum() + " sent on entering a view, " + PlayerFocus.corridorTickets.sum() + " corridor tickets; entered "
                + enteredCalls.sum() + ", " + enteredMisses.sum() + " without a preview, " + enteredDropped.sum() + " dropped, " + enteredNear.sum() + " too near; corridor SURFACE after "
                + LATENCY + " (<=0.25/0.5/1/1.5/2/3/more s), chunks ahead of the player's last sample " + AHEAD + " (<=-4/0/4/8/12/16/24/more))"
                + (built.sum() > 0 ? String.format(java.util.Locale.ROOT, ", %.1f KB each", bytes.sum() / 1024.0 / built.sum()) : "") + (failed ? ", stopped after an error" : "")
                + (FIRST_ONLY ? ", " + upgradesSkipped.sum() + " exact upgrades skipped" : "")
                + (SKIP_COVERED_BUILD ? ", " + coveredBuildsSkipped.sum() + " exact builds skipped from coverage" : "")
                : "terrain previews off";
    }
}
