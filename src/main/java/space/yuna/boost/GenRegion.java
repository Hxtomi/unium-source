package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ImposterProtoChunk;

public final class GenRegion {
    private static final boolean ON = !"false".equals(System.getProperty("unium.chunkFromRegion"));
    private static final ThreadLocal<WorldGenRegion> CURRENT = new ThreadLocal<>();
    public static final LongAdder answered = new LongAdder(), notInRegion = new LongAdder();
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Unium");

    private GenRegion() {
    }

    public static void enter(Object level) {
        if (ON && level instanceof WorldGenRegion region) CURRENT.set(region);
    }

    public static void exit() {
        if (ON) CURRENT.remove();
    }

    public static ChunkAccess answer(Level level, int x, int z, ChunkStatus status) {
        WorldGenRegion region = CURRENT.get();
        if (region == null || region.getLevel() != level) return null;
        ChunkAccess chunk = region.hasChunk(x, z) ? region.getChunk(x, z, status, false) : null;
        if (chunk == null) {
            // Falling back can deadlock on server-thread work while this task holds locks.
            notInRegion.increment();
            if (notInRegion.sum() <= 8) {
                var center = region.getCenter();
                LOGGER.warn("Unium: a feature at chunk {},{} reads chunk {},{} at {} through the level, outside what its region has", center.x, center.z, x, z, status,
                        new Throwable("where"));
            }
            return null;
        }
        answered.increment();
        return chunk instanceof ImposterProtoChunk imposter ? imposter.getWrapped() : chunk;
    }
}
