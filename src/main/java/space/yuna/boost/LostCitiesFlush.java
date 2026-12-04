package space.yuna.boost;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Drain before shutdown because Lost Cities keeps these queues only in memory.
 * Time limits apply between Lost Cities calls.
 */
public final class LostCitiesFlush {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final long LIMIT_MS = 20_000;

    private LostCitiesFlush() {
    }

    public static void flush(MinecraftServer server) {
        if (!MixinFacts.lostCitiesGuarded || !BoostStats.lostCitiesTodo) return;
        Safety.run("Lost Cities flush at stop", () -> {
            Class<?> g;
            try {
                g = Class.forName("mcjty.lostcities.worldgen.GlobalTodo");
                Method get = g.getMethod("get", Level.class);
                Method exec = g.getMethod("executeAndClearTodo", ServerLevel.class);
                Field queues = g.getDeclaredField("todoQueues");
                queues.setAccessible(true);
                long t0 = System.currentTimeMillis();
                int before = 0;
                BoostStats.lostCitiesTodo = false;
                try {
                    for (ServerLevel level : server.getAllLevels()) {
                        Object todo = get.invoke(null, level);
                        Map<?, ?> q = (Map<?, ?>) queues.get(todo);
                        before += q.size();
                        for (int i = 0; i < 1000 && !q.isEmpty() && System.currentTimeMillis() - t0 < LIMIT_MS; i++) {
                            exec.invoke(todo, level);
                        }
                    }
                } finally {
                    BoostStats.lostCitiesTodo = true;
                }
                if (before > 0) LOGGER.info("Unium: ran Lost Cities work deferred for {} chunk areas before stopping ({} ms)",
                        before, System.currentTimeMillis() - t0);
            } catch (ReflectiveOperationException e) {
                throw new RuntimeException(e);
            }
        });
    }
}
