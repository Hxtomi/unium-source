package space.yuna.boost;

import com.mojang.logging.LogUtils;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.slf4j.Logger;
import space.yuna.boost.mixin.IOWorkerPendingStoreAccessor;
import space.yuna.boost.mixin.RegionFileAccessor;
import space.yuna.boost.mixin.RegionFileStorageAccessor;

/**
 * Writes stay ordered on the IO mailbox, keeping later reads behind the batch.
 * parallelSaveCheck reruns the same encoder without independently verifying encoding or the final header.
 */
public final class ParallelSave {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.parallelSave"));
    static final boolean ALWAYS = !"false".equals(System.getProperty("unium.parallelSaveAlways"));
    static final boolean CHECK = Boolean.getBoolean("unium.parallelSaveCheck");
    /** A zero batch would stall the shutdown loop. */
    static final int BATCH = Math.max(1, Integer.getInteger("unium.parallelSaveBatch", 128));
    static final int RUN_BATCH = Math.max(1, Integer.getInteger("unium.parallelSaveRunBatch", 32));
    /** Smaller batches put fewer fsyncs ahead of foreground reads. */
    static final int SYNC_RUN_BATCH = Math.max(1, Integer.getInteger("unium.parallelSaveSyncBatch", 6));

    public static final boolean FAST_REGION_SCAN = !"false".equals(System.getProperty("unium.fastRegionScan"));
    static final int HELPERS = Math.max(0, Integer.getInteger("unium.parallelSaveThreads",
            Math.min(7, Runtime.getRuntime().availableProcessors() - 1)));

    public static final AtomicLong batches = new AtomicLong();
    public static final AtomicLong chunks = new AtomicLong();
    public static final AtomicLong vanillaWrites = new AtomicLong();
    public static final AtomicLong checked = new AtomicLong();
    public static final AtomicLong different = new AtomicLong();
    public static final AtomicLong nanos = new AtomicLong();
    public static final AtomicLong regionScansFast = new AtomicLong();
    public static final AtomicLong regionScansEmpty = new AtomicLong();
    public static final AtomicLong missingReadsSkipped = new AtomicLong();

    private static volatile Boolean foreignOk;
    public static volatile String blockedBy;

    private ParallelSave() {
    }

    public static boolean active(int pending) {
        return ENABLED && pending >= 2 && (ALWAYS || ProtoDropMap.stopping) && foreignMixinsOk();
    }

    public static boolean fastRegionScanActive() {
        return FAST_REGION_SCAN && foreignMixinsOk();
    }

    /** The stored length includes the version byte and excludes its own four bytes. */
    static final class Buf extends ByteArrayOutputStream {
        Buf(int versionId) {
            super(8096);
            super.write(0);
            super.write(0);
            super.write(0);
            super.write(0);
            super.write(versionId);
        }

        ByteBuffer bytes() {
            ByteBuffer b = ByteBuffer.wrap(this.buf, 0, this.count);
            b.putInt(0, this.count - 5 + 1);
            return b;
        }

        byte[] raw() {
            return Arrays.copyOf(this.buf, this.count);
        }
    }

    static Buf encode(CompoundTag tag, RegionFileVersion version) throws Exception {
        Buf b = new Buf(version.getId());
        try (DataOutputStream out = new DataOutputStream(version.wrap(b))) {
            NbtIo.write(tag, out);
        }
        return b;
    }

    /** IO thread only. */
    @SuppressWarnings("unchecked")
    public static void storeBatch(Map<ChunkPos, ?> pendingWrites, RegionFileStorage storage) {
        long t0 = System.nanoTime();
        RegionFileStorageAccessor sa0 = (RegionFileStorageAccessor) (Object) storage;
        int limit = ProtoDropMap.stopping ? BATCH : (sa0.unium$sync() ? Math.min(RUN_BATCH, SYNC_RUN_BATCH) : RUN_BATCH);
        int n = Math.min(limit, pendingWrites.size());
        ChunkPos[] pos = new ChunkPos[n];
        IOWorkerPendingStoreAccessor[] ps = new IOWorkerPendingStoreAccessor[n];
        Iterator<? extends Map.Entry<ChunkPos, ?>> it = pendingWrites.entrySet().iterator();
        for (int i = 0; i < n; i++) {
            Map.Entry<ChunkPos, ?> e = it.next();
            it.remove();
            pos[i] = e.getKey();
            ps[i] = (IOWorkerPendingStoreAccessor) e.getValue();
        }
        CompoundTag[] data = new CompoundTag[n];
        for (int i = 0; i < n; i++) data[i] = ps[i].unium$data();
        RegionFileVersion version = RegionFileVersion.VERSION_DEFLATE;
        Buf[] out = new Buf[n];
        Throwable[] err = new Throwable[n];
        AtomicInteger next = new AtomicInteger();
        AtomicIntegerArray done = new AtomicIntegerArray(n);
        Runnable work = () -> {
            int i;
            while ((i = next.getAndIncrement()) < n) {
                try {
                    if (data[i] != null) out[i] = encode(data[i], version);
                } catch (Throwable t) {
                    err[i] = t;
                } finally {
                    done.set(i, 1);
                }
            }
        };
        int helpers = Math.min(HELPERS, n - 1);
        for (int h = 0; h < helpers; h++) {
            try {
                ForkJoinPool.commonPool().execute(work);
            } catch (Throwable t) {
                break;
            }
        }
        work.run();
        for (int i = 0; i < n; i++) {
            while (done.get(i) == 0) LockSupport.parkNanos(20_000L);
            CompletableFuture<Void> result = ps[i].unium$result();
            try {
                RegionFileStorageAccessor sa = (RegionFileStorageAccessor) (Object) storage;
                if (data[i] == null || out[i] == null) {
                    vanillaWrites.incrementAndGet();
                    sa.unium$write(pos[i], data[i]);
                } else {
                    RegionFile file = sa.unium$regionFile(pos[i]);
                    if (((RegionFileAccessor) file).unium$version() != version) {
                        vanillaWrites.incrementAndGet();
                        sa.unium$write(pos[i], data[i]);
                    } else {
                        if (CHECK) check(pos[i], data[i], version, out[i]);
                        ((RegionFileAccessor) file).unium$writeBuffer(pos[i], out[i].bytes());
                    }
                }
                result.complete(null);
            } catch (Exception e) {
                LOGGER.error("Failed to store chunk {}", pos[i], e);
                result.completeExceptionally(e);
            }
            out[i] = null;
        }
        batches.incrementAndGet();
        chunks.addAndGet(n);
        nanos.addAndGet(System.nanoTime() - t0);
    }

    private static void check(ChunkPos pos, CompoundTag tag, RegionFileVersion version, Buf got) throws Exception {
        byte[] want = encode(tag, version).raw();
        checked.incrementAndGet();
        if (!Arrays.equals(want, got.raw())) {
            long d = different.incrementAndGet();
            if (d <= 5) LOGGER.warn("Unium parallel save check: chunk {} bytes differ ({} vs {})", pos, got.size(), want.length);
        }
    }

    /** Pending writes shadow disk data. Must run as one foreground IOWorker task. */
    public static BitSet scanOldRegion(int rx, int rz, Map<ChunkPos, ?> pendingWrites,
                                       RegionFileStorage storage, Predicate<CompoundTag> isOldChunk) {
        regionScansFast.incrementAndGet();
        BitSet bitset = new BitSet();
        BitSet shadowed = null;
        if (!pendingWrites.isEmpty()) {
            for (Map.Entry<ChunkPos, ?> e : pendingWrites.entrySet()) {
                ChunkPos p = e.getKey();
                if (p.getRegionX() != rx || p.getRegionZ() != rz) continue;
                int idx = (p.getRegionLocalZ() << 5) | p.getRegionLocalX();
                if (shadowed == null) shadowed = new BitSet(1024);
                shadowed.set(idx);
                CompoundTag data = ((IOWorkerPendingStoreAccessor) e.getValue()).unium$data();
                if (data != null && isOldChunk.test(data)) bitset.set(idx);
            }
        }
        RegionFileStorageAccessor sa = (RegionFileStorageAccessor) (Object) storage;
        long regionKey = ChunkPos.asLong(rx, rz);
        RegionFile file = sa.unium$regionCache().getAndMoveToFirst(regionKey);
        if (file == null) {
            Path path = sa.unium$folder().resolve("r." + rx + "." + rz + ".mca");
            if (!Files.exists(path)) {
                regionScansEmpty.incrementAndGet();
                return bitset;
            }
            try {
                file = sa.unium$regionFile(ChunkPos.minFromRegion(rx, rz));
            } catch (Exception e) {
                LOGGER.warn("Failed to open region ({}, {}) for old-chunk scan", rx, rz, e);
                return bitset;
            }
        }
        int baseX = rx << 5;
        int baseZ = rz << 5;
        for (int lz = 0; lz < 32; lz++) {
            for (int lx = 0; lx < 32; lx++) {
                int idx = (lz << 5) | lx;
                if (shadowed != null && shadowed.get(idx)) continue;
                ChunkPos cp = new ChunkPos(baseX + lx, baseZ + lz);
                if (!file.doesChunkExist(cp)) continue;
                CollectFields collect = new CollectFields(
                        new FieldSelector(IntTag.TYPE, "DataVersion"),
                        new FieldSelector(CompoundTag.TYPE, "blending_data"));
                try (DataInputStream in = file.getChunkDataInputStream(cp)) {
                    if (in != null) {
                        NbtIo.parse(in, collect);
                        Tag result = collect.getResult();
                        if (result instanceof CompoundTag tag && isOldChunk.test(tag)) {
                            bitset.set(idx);
                        }
                    }
                } catch (Exception e) {
                    LOGGER.warn("Failed to scan chunk {}", cp, e);
                }
            }
        }
        return bitset;
    }

    public static String summary() {
        if (!ENABLED) return "parallel save off";
        if (blockedBy != null) return "parallel save off (" + blockedBy + ")";
        return "parallel save " + chunks.get() + " chunks in " + batches.get() + " batches (" + nanos.get() / 1_000_000L
                + " ms, " + vanillaWrites.get() + " vanilla writes"
                + (CHECK ? ", checked " + checked.get() + ", different " + different.get() : "")
                + "), fast region scans " + regionScansFast.get() + " (" + regionScansEmpty.get() + " empty), missing region reads skipped " + missingReadsSkipped.get();
    }

    private static boolean foreignMixinsOk() {
        Boolean ok = foreignOk;
        if (ok != null) return ok;
        synchronized (ParallelSave.class) {
            if (foreignOk != null) return foreignOk;
            String by = null;
            try {
                for (String target : new String[] {"net/minecraft/world/level/chunk/storage/IOWorker",
                        "net/minecraft/world/level/chunk/storage/RegionFileStorage", "net/minecraft/world/level/chunk/storage/RegionFile"}) {
                    org.spongepowered.asm.mixin.transformer.ClassInfo info = org.spongepowered.asm.mixin.transformer.ClassInfo.fromCache(target);
                    if (info == null) info = org.spongepowered.asm.mixin.transformer.ClassInfo.forName(target);
                    if (info == null) {
                        by = "mixin info unavailable for " + target;
                        break;
                    }
                    for (org.spongepowered.asm.mixin.extensibility.IMixinInfo mixin : info.getAppliedMixins()) {
                        String name = mixin.getClassName();
                        if (name.startsWith("space.yuna.boost.")) continue;
                        org.spongepowered.asm.mixin.transformer.ClassInfo mi = org.spongepowered.asm.mixin.transformer.ClassInfo.forName(name.replace('.', '/'));
                        if (mi != null && mi.isInterface()) continue;  
                        by = name;
                        break;
                    }
                    if (by != null) break;
                }
            } catch (Throwable t) {
                by = "mixin info unavailable";
            }
            blockedBy = by;
            if (by != null) LOGGER.info("Unium: parallel save off, {} changes chunk storage", by);
            foreignOk = by == null;
            return foreignOk;
        }
    }
}
