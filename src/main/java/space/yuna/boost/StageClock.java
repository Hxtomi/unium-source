package space.yuna.boost;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;

public final class StageClock {
    public static final boolean ON = Boolean.getBoolean("unium.stageClock");
    private static final int RADIUS = 8;

    private static final class Session {
        final int cx, cz, number;
        final long t0;
        /** Request/completion nanoTime pairs per status, then send time. Zero means unrecorded. */
        final ConcurrentHashMap<Long, long[]> times = new ConcurrentHashMap<>();
        boolean printed;

        Session(int cx, int cz, long t0, int number) {
            this.cx = cx;
            this.cz = cz;
            this.t0 = t0;
            this.number = number;
        }
    }

    private static volatile Session session;
    private static final Map<ServerPlayer, double[]> PLACES = new WeakHashMap<>();
    private static int sessions;

    private StageClock() {
    }

    private static long[] slot(int x, int z) {
        Session s = session;
        if (s == null || Math.max(Math.abs(x - s.cx), Math.abs(z - s.cz)) > RADIUS) return null;
        return s.times.computeIfAbsent(ChunkPos.asLong(x, z), k -> new long[ChunkStatus.getStatusList().size() * 2 + 1]);
    }

    public static void watch(ChunkStatus status, List<ChunkAccess> chunks, CompletableFuture<?> future) {
        if (!ON || session == null || chunks.isEmpty() || future == null) return;
        ChunkPos pos = chunks.get(chunks.size() / 2).getPos();
        long[] t = slot(pos.x, pos.z);
        if (t == null) return;
        int i = status.getIndex() * 2;
        if (t[i] == 0) t[i] = System.nanoTime();
        future.whenComplete((r, e) -> {
            if (t[i + 1] == 0) t[i + 1] = System.nanoTime();
        });
    }

    public static void sent(int x, int z) {
        if (!ON) return;
        long[] t = slot(x, z);
        if (t != null && t[t.length - 1] == 0) t[t.length - 1] = System.nanoTime();
    }

    /** Server thread only. */
    public static void tick(MinecraftServer server) {
        long now = System.nanoTime();
        Session s = session;
        if (s != null && !s.printed && now - s.t0 > 25_000_000_000L) print(s, now);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            double[] last = PLACES.get(p);
            double x = p.getX(), z = p.getZ();
            if (last == null) {
                PLACES.put(p, new double[] {x, z});
                continue;
            }
            double dx = x - last[0], dz = z - last[1];
            last[0] = x;
            last[1] = z;
            if (dx * dx + dz * dz <= 128 * 128) continue;
            if (s != null && !s.printed) print(s, now);
            session = new Session(p.chunkPosition().x, p.chunkPosition().z, now, ++sessions);
        }
    }

    private static void print(Session s, long now) {
        s.printed = true;
        org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger("Unium");
        List<ChunkStatus> statuses = ChunkStatus.getStatusList();
        int fields = statuses.size() * 2 + 1, total = (2 * RADIUS + 1) * (2 * RADIUS + 1);
        log.info("stage clock, teleport {} to chunk {},{} ({} s watched): seconds since the teleport by which 25 / 50 / 90 % of the {} chunks around it had each step",
                s.number, s.cx, s.cz, String.format(java.util.Locale.ROOT, "%.1f", (now - s.t0) / 1e9), total);
        for (int f = 0; f < fields; f++) {
            double[] v = new double[total];
            int n = 0;
            for (long[] t : s.times.values()) if (t[f] != 0 && n < total) v[n++] = (t[f] - s.t0) / 1e9;
            if (n == 0) continue;
            Arrays.sort(v, 0, n);
            String name = f == fields - 1 ? "sent to the player" : statuses.get(f / 2).toString() + (f % 2 == 0 ? " asked" : " done");
            log.info(String.format(java.util.Locale.ROOT, "stage clock %d: %-28s n %3d   %5.2f / %5.2f / %5.2f", s.number, name, n,
                    q(v, n, total, 0.25), q(v, n, total, 0.5), q(v, n, total, 0.9)));
        }
    }

    /** Quantile of all expected chunks. NaN means too few completed. */
    private static double q(double[] sorted, int n, int total, double share) {
        int k = (int) Math.ceil(total * share) - 1;
        return k < n ? sorted[k] : Double.NaN;
    }
}
