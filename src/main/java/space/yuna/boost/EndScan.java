package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;

public final class EndScan {
    static final boolean ENABLED = !"false".equals(System.getProperty("unium.endScanPrefetch"));
    public static final LongAdder scans = new LongAdder(), requested = new LongAdder();

    private EndScan() {
    }

    public static void request(ServerLevel level, ChunkPos center) {
        if (!ENABLED || !level.getServer().isSameThread()) return;
        ServerChunkCache cache = level.getChunkSource();
        int n = 0;
        for (int x = center.x - 8; x <= center.x + 8; x++)
            for (int z = center.z - 8; z <= center.z + 8; z++) {
                if (cache.getChunkNow(x, z) != null) continue;
                // getChunkFuture would block this thread on each chunk before requesting the next.
                ((space.yuna.boost.mixin.ServerChunkCacheInvoker) cache).unium$chunkFutureNoWait(x, z, ChunkStatus.FULL, true);
                n++;
            }
        scans.increment();
        requested.add(n);
    }

    public static String summary() {
        return ENABLED ? "End portal scans prefetched " + scans.sum() + "x (" + requested.sum() + " chunks asked for at once)" : "End scan prefetch off";
    }
}
