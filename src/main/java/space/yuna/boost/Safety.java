package space.yuna.boost;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Failures disable the named action for this process. Callers must clean up partial state. */
public final class Safety {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final Set<String> OFF = ConcurrentHashMap.newKeySet();

    private Safety() {
    }

    public static boolean on(String feature) {
        return !OFF.contains(feature);
    }

    public static void run(String feature, Runnable action) {
        if (OFF.contains(feature)) return;
        try {
            action.run();
        } catch (Throwable t) {
            off(feature, t);
        }
    }

    public static void off(String feature, Throwable why) {
        if (OFF.add(feature)) LOGGER.warn("Unium: {} switched itself off after an error (the game continues without it)", feature, why);
    }

    public static String summary() {
        return OFF.isEmpty() ? "no feature switched off" : "switched off after errors: " + OFF;
    }
}
