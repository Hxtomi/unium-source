package space.yuna.boost;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class EarlyStart {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    public static final int RADIUS = 3;
    static final long SLOW_FIRST_TICK_MS = Long.getLong("unium.slowFirstTickMs", 2000);

    static volatile String mode = System.getProperty("unium.earlyStart", "auto");
    static final Integer FORCED_RADIUS = Integer.getInteger("unium.spawnWaitRadius");
    /** Lost Cities needs the full spawn area unless its deferred-work hook is available. */
    static final Map<String, String> NEEDS_SPAWN_AREA = Map.of(
            "lostcities", "Lost Cities touches outer spawn chunks in its first tick (guard not applied)");

    private static volatile String decision;
    private static String modSetKey;

    private EarlyStart() {
    }

    static void reset() {
        center = null;
        if (!forcedOff) decision = null;
    }

    private static volatile boolean forcedOff;

    static void forceOff(String why) {
        forcedOff = true;
        decision = "off: " + why;
    }

    /** Spawn changes may leave the original ticket in place, so keep its center for completion checks. */
    private static volatile net.minecraft.world.level.ChunkPos center;

    public static void prepared(net.minecraft.server.level.ServerLevel level) {
        center = new net.minecraft.world.level.ChunkPos(level.getSharedSpawnPos());
    }

    private static net.minecraft.world.level.ChunkPos center(net.minecraft.server.level.ServerLevel level) {
        net.minecraft.world.level.ChunkPos c = center;
        return c != null ? c : new net.minecraft.world.level.ChunkPos(level.getSharedSpawnPos());
    }

    private static final int FULL_LEVEL = 33;

    /** Server thread only. Released spawn chunks count as ready. */
    public static int spawnReady(net.minecraft.server.level.ServerLevel level) {
        net.minecraft.world.level.ChunkPos c = center(level);
        var cache = level.getChunkSource();
        var map = (space.yuna.boost.mixin.ChunkMapAccessor) cache.chunkMap;
        int n = 0;
        for (int dx = -10; dx <= 10; dx++)
            for (int dz = -10; dz <= 10; dz++) {
                if (cache.getChunkNow(c.x + dx, c.z + dz) != null) {
                    n++;
                    continue;
                }
                var h = map.unium$visibleHolder(net.minecraft.world.level.ChunkPos.asLong(c.x + dx, c.z + dz));
                if (h == null || h.getTicketLevel() > FULL_LEVEL) n++;
            }
        return n;
    }

    public static String histogram(net.minecraft.server.level.ServerLevel level) {
        net.minecraft.world.level.ChunkPos c = center(level);
        var map = (space.yuna.boost.mixin.ChunkMapAccessor) level.getChunkSource().chunkMap;
        java.util.TreeMap<String, Integer> h = new java.util.TreeMap<>();
        for (int dx = -10; dx <= 10; dx++)
            for (int dz = -10; dz <= 10; dz++) {
                var holder = map.unium$visibleHolder(net.minecraft.world.level.ChunkPos.asLong(c.x + dx, c.z + dz));
                var last = holder == null ? null : holder.getLastAvailable();
                String k = last == null ? "none" : last.getStatus().getIndex() + "-" + last.getStatus();
                if (holder != null && holder.getTickingChunk() != null) k = "ticking";
                h.merge(k, 1, Integer::sum);
            }
        return h.toString();
    }

    public static String missing(net.minecraft.server.level.ServerLevel level) {
        net.minecraft.world.level.ChunkPos c = center(level);
        var cache = level.getChunkSource();
        StringBuilder sb = new StringBuilder("center " + c + ", spawn now " + new net.minecraft.world.level.ChunkPos(level.getSharedSpawnPos()) + ":");
        int shown = 0;
        for (int dx = -10; dx <= 10; dx++)
            for (int dz = -10; dz <= 10; dz++) {
                if (cache.getChunkNow(c.x + dx, c.z + dz) != null || shown++ >= 12) continue;
                var h = ((space.yuna.boost.mixin.ChunkMapAccessor) cache.chunkMap).unium$visibleHolder(net.minecraft.world.level.ChunkPos.asLong(c.x + dx, c.z + dz));
                var last = h == null ? null : h.getLastAvailable();
                sb.append(" [").append(dx).append(',').append(dz).append(' ')
                        .append(h == null ? "no holder" : "level " + h.getTicketLevel() + " " + (last == null ? "-" : last.getStatus())).append(']');
            }
        return sb.toString();
    }

    /** 11 selects vanilla loading. */
    public static int radius() {
        if (forcedOff) return 11;
        if (FORCED_RADIUS != null) {
            int r = Math.max(0, Math.min(11, FORCED_RADIUS)); // A negative radius could skip the entire wait.
            note("forced radius " + r);
            return r;
        }
        if (mode.equals("off")) return off("off (earlyStart = off)");
        if (mode.equals("on")) {
            note("on (forced)");
            return RADIUS;
        }
        for (var e : NEEDS_SPAWN_AREA.entrySet()) {
            if (!ModList.get().isLoaded(e.getKey())) continue;
            if (e.getKey().equals("lostcities") && lostCitiesGuarded()) continue;
            return off("off: " + e.getValue());
        }
        String learned = learned().getProperty(key());
        if (learned != null) return off("off: learned from an earlier start of this mod set (" + learned + ")");
        note("on (auto)");
        return RADIUS;
    }

    private static boolean lostCitiesGuarded() {
        try {
            Class.forName("mcjty.lostcities.worldgen.GlobalTodo"); // Apply mixins before checking the hooks.
        } catch (Throwable ignored) {
        }
        return MixinFacts.lostCitiesGuarded && BoostStats.lostCitiesTodo;
    }

    public static void firstTick(long ms, int readyBefore, int readyAfter) {
        if (ms >= SLOW_FIRST_TICK_MS) {
            LOGGER.info("Unium: first tick after the early start took {} ms, spawn chunks ticking {} -> {} of 441", ms, readyBefore, readyAfter);
        }
        if (ms < SLOW_FIRST_TICK_MS || readyBefore >= 441 || readyAfter < 441 || !mode.equals("auto") || FORCED_RADIUS != null) return;
        LOGGER.warn("Unium: the first tick after the early start waited {} ms until the whole spawn area was ready, so the early "
                + "start gained nothing; later worlds with this mod set will start the vanilla way", ms);
        Properties p = learned();
        p.setProperty(key(), "first tick waited " + ms + " ms for the whole spawn area");
        try (OutputStream out = Files.newOutputStream(file())) {
            p.store(out, "Unium: what earlier starts showed about this instance (delete to forget)");
        } catch (IOException e) {
            LOGGER.warn("Unium: cannot write {}", file(), e);
        }
    }

    public static String summary() {
        return "early start " + (decision == null ? "not decided" : decision);
    }

    private static int off(String why) {
        note(why);
        return 11;
    }

    private static void note(String d) {
        if (decision == null) LOGGER.info("Unium: early start {}", d);
        decision = d;
    }

    private static Path file() {
        LegacyNames.config("yunaboost-learned.properties", "unium-learned.properties");
        return FMLPaths.CONFIGDIR.get().resolve("unium-learned.properties");
    }

    private static Properties learned() {
        Properties p = new Properties();
        Path f = file();
        if (Files.isRegularFile(f)) {
            try (InputStream in = Files.newInputStream(f)) {
                p.load(in);
            } catch (IOException ignored) {
            }
        }
        return p;
    }

    /** A learned decision applies only to the same installed mod versions. */
    private static String key() {
        return "earlyStart.off." + modSet();
    }

    public static String modSet() {
        if (modSetKey == null) {
            String all = ModList.get().getMods().stream().map(m -> m.getModId() + "@" + m.getVersion())
                    .sorted().collect(Collectors.joining(","));
            modSetKey = Integer.toHexString(all.hashCode()) + Integer.toHexString(all.length());
        }
        return modSetKey;
    }
}
