package space.yuna.boost;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/* (4 - 1.25) * distance, minus 12 chunks for rounding and biome search. */
public final class RingBound {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final Map<Object, Boolean> WATCHED = new ConcurrentHashMap<>();

    static void forget() {
        WATCHED.clear();
    }
    public static final AtomicInteger shortcuts = new AtomicInteger();
    private static volatile boolean broken;

    private RingBound() {
    }

    public static double safeRadius(int distance) {
        return 2.75 * distance - 12.0;
    }

    public static boolean provablyOutside(Object placement, int distance, CompletableFuture<List<ChunkPos>> positions, int x, int z) {
        if (broken) return false;
        double r = safeRadius(distance);
        if (r <= 0 || (double) x * x + (double) z * z >= r * r) return false;
        if (WATCHED.putIfAbsent(placement, Boolean.TRUE) == null) positions.thenAccept(list -> check(distance, list));
        shortcuts.incrementAndGet();
        return true;
    }

    private static void check(int distance, List<ChunkPos> list) {
        double min = Double.MAX_VALUE;
        for (ChunkPos p : list) min = Math.min(min, Math.sqrt((double) p.x * p.x + (double) p.z * p.z));
        if (min < safeRadius(distance)) {
            broken = true;
            LOGGER.error("Unium: ring position at {} chunks, inside the bound {} (distance {}); ring shortcut disabled",
                    String.format("%.1f", min), String.format("%.1f", safeRadius(distance)), distance);
        } else {
            LOGGER.info("Unium: {} ring positions, nearest {} chunks, bound {} (distance {}): ring shortcut consistent",
                    list.size(), String.format("%.1f", min), String.format("%.1f", safeRadius(distance)), distance);
        }
    }
}
