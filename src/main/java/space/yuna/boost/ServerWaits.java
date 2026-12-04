package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import space.yuna.boost.mixin.ChunkMapAccessor;

/** LevelChunk inherits proto-chunk inhabited time before tick-based updates can begin. */
public final class ServerWaits {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static final boolean DIFFICULTY = !"false".equals(System.getProperty("unium.difficultyNoWait"));
    public static final LongAdder difficultyAnswered = new LongAdder();
    public static final LongAdder verifyEqual = new LongAdder();
    public static final LongAdder verifyDifferent = new LongAdder();
    public static final long NONE = Long.MIN_VALUE;
    /** Early inhabited time for comparison after the vanilla wait. */
    public static final ThreadLocal<long[]> PENDING = new ThreadLocal<>();

    private ServerWaits() {
    }

    /** Nesting depth of chunk waits on the server thread. */
    private static int blocked;
    private static boolean pumping;
    public static final LongAdder otherLevelTasks = new LongAdder();

    public static void waitBegins() {
        blocked++;
    }

    public static void waitEnds() {
        if (blocked > 0) blocked--;
    }

    /** Another dimension's worker can hold a needed mod lock while waiting for its own server-thread queue. */
    public static boolean pumpOtherLevels() {
        if (blocked == 0 || pumping || !PUMP) return false;
        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null || !server.isSameThread()) return false;
        pumping = true;
        try {
            for (ServerLevel level : server.getAllLevels()) {
                if (level.getChunkSource().pollTask()) {
                    otherLevelTasks.increment();
                    return true;
                }
            }
            return false;
        } finally {
            pumping = false;
        }
    }

    private static final boolean PUMP = !"false".equals(System.getProperty("unium.pumpOtherLevels"));

    /** NONE leaves the lookup to vanilla. */
    public static long inhabitedWithoutWait(ServerLevel level, BlockPos pos) {
        if (!DIFFICULTY || !level.getServer().isSameThread() || !level.hasChunkAt(pos)) return NONE;
        ChunkHolder holder = ((ChunkMapAccessor) level.getChunkSource().chunkMap).unium$visibleHolder(ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4));
        if (holder == null || holder.getFutureIfPresentUnchecked(ChunkStatus.FULL).isDone()) return NONE;
        ChunkAccess chunk = holder.getLastAvailable();
        if (chunk == null) return NONE;
        if (chunk instanceof ImposterProtoChunk imposter) chunk = imposter.getWrapped();
        return chunk.getInhabitedTime();
    }

    public static void verified(long early, long vanilla, BlockPos pos) {
        if (early == vanilla) verifyEqual.increment();
        else {
            verifyDifferent.increment();
            LOGGER.error("Unium verify: inhabited time at {} answered early {} differs from vanilla's {}", pos, early, vanilla);
        }
    }

    public static String summary() {
        return "other levels' jobs held back during chunk waits " + (PriorityPool.WAITED_LEVEL_FIRST ? PriorityPool.heldBack.sum() : "off")
                + ", difficulty queries answered without waiting " + (DIFFICULTY ? difficultyAnswered.sum() : "off")
                + (verifyEqual.sum() + verifyDifferent.sum() > 0 ? " (verify " + verifyEqual.sum() + " equal / " + verifyDifferent.sum() + " different)" : "");
    }
}
