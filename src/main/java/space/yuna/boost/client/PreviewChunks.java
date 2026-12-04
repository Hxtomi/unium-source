package space.yuna.boost.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;

/* Client thread only. Previews must suppress normal chunk load/unload events. */
public final class PreviewChunks {
    private static Object owner;
    private static final ReferenceQueue<LevelChunk> EVICTED = new ReferenceQueue<>();
    private static final Long2ObjectOpenHashMap<PreviewRef> SHOWN = new Long2ObjectOpenHashMap<>();
    private static long loadingPos;
    public static boolean loading, dropping;

    public static long replacedInPlace, latePreviewsDropped;

    private PreviewChunks() {
    }

    private static final class PreviewRef extends WeakReference<LevelChunk> {
        final long pos;

        PreviewRef(long pos, LevelChunk chunk) {
            super(chunk, EVICTED);
            this.pos = pos;
        }
    }

    private static void use(Object manager) {
        if (owner != manager) {
            SHOWN.clear();
            owner = manager;
        }
    }

    public static void unload(Object manager) {
        if (owner != manager) return;
        owner = null;
        SHOWN.clear();
        loading = dropping = false;
    }

    public static void loading(Object manager, long pos, boolean preview) {
        use(manager);
        loading = preview;
        loadingPos = pos;
        if (SHOWN.remove(pos) != null) {
            if (!preview) replacedInPlace++;
            ClientLevel level = Minecraft.getInstance().level;
            if (level != null && level.getChunkSource() == manager) clearLight(level, level.getChunkSource(), pos, false);
        }
    }

    public static void loaded(Object manager, long pos, boolean preview, LevelChunk chunk) {
        if (preview && chunk != null) {
            use(manager);
            // View changes can evict chunks without calling drop.
            PreviewRef evicted;
            while ((evicted = (PreviewRef) EVICTED.poll()) != null) SHOWN.remove(evicted.pos, evicted);
            SHOWN.put(pos, new PreviewRef(pos, chunk));
        }
        loading = false;
    }

    public static boolean retract(ClientLevel level, long pos) {
        var cache = level.getChunkSource();
        int x = ChunkPos.getX(pos), z = ChunkPos.getZ(pos);
        if (!isPreview(cache, cache.getChunk(x, z, false))) return false;
        cache.drop(x, z);
        if (owner == cache) SHOWN.remove(pos);
        clearLight(level, cache, pos, true);
        return true;
    }

    /* Clear light before replacement. Null layers can retain preview data within the same batch. */
    private static void clearLight(ClientLevel level, ClientChunkCache cache, long pos, boolean retracted) {
        ChunkPos chunk = new ChunkPos(pos);
        queueLight(level, cache, () -> {
            LevelLightEngine engine = cache.getLightEngine();
            engine.setLightEnabled(chunk, false);
            /* A retracted column may already have been reloaded when this task runs. */

            boolean reset = !retracted || cache.getChunk(chunk.x, chunk.z, false) != null;
            for (int y = engine.getMinLightSection(); y < engine.getMaxLightSection(); y++) {
                SectionPos section = SectionPos.of(chunk, y);
                engine.queueSectionData(LightLayer.BLOCK, section, reset ? new DataLayer() : null);
                engine.queueSectionData(LightLayer.SKY, section, reset ? new DataLayer(15) : null);
            }
            for (int y = level.getMinSection(); y < level.getMaxSection(); y++) engine.updateSectionStatus(SectionPos.of(chunk, y), true);
        });
    }

    /* Discard light updates from an old level or chunk cache. */
    public static void queueLight(ClientLevel level, ClientChunkCache cache, Runnable update) {
        level.queueLightUpdate(() -> {
            if (Minecraft.getInstance().level == level && level.getChunkSource() == cache) update.run();
        });
    }

    public static void dropping(Object manager, long pos) {
        dropping = owner == manager && SHOWN.remove(pos) != null;
    }

    public static boolean hasAny() {
        return !SHOWN.isEmpty();
    }

    public static boolean isPreview(Object manager, long pos) {
        return owner == manager && ((loading && loadingPos == pos) || SHOWN.containsKey(pos));
    }

    /* A real replacement can occupy the same position as a tracked preview. */
    public static boolean isPreview(Object manager, LevelChunk chunk) {
        if (owner != manager || chunk == null) return false;
        PreviewRef ref = SHOWN.get(chunk.getPos().toLong());
        return ref != null && ref.get() == chunk;
    }
}
