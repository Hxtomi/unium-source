package space.yuna.boost;

import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LegacyNames {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final String OLD = "yunaboost.", NEW = "unium.";
    private static boolean propertiesDone;

    private LegacyNames() {
    }

    /** Must run before feature classes read their static switches. */
    public static synchronized void properties() {
        if (propertiesDone) return;
        propertiesDone = true;
        int n = 0;
        for (String key : System.getProperties().stringPropertyNames()) {
            if (!key.startsWith(OLD)) continue;
            String now = NEW + key.substring(OLD.length());
            if (System.getProperty(now) != null) continue;
            System.setProperty(now, System.getProperty(key));
            n++;
        }
        if (n > 0) LOGGER.info("Unium: {} -Dyunaboost.* properties read as -Dunium.* (Yuna Boost's old name; please rename them)", n);
    }

    public static void config(String oldName, String newName) {
        try {
            Path dir = net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get();
            Path from = dir.resolve(oldName), to = dir.resolve(newName);
            if (Files.exists(from) && !Files.exists(to)) {
                Files.copy(from, to);
                LOGGER.info("Unium: config/{} copied to config/{} (Yuna Boost's old file name)", oldName, newName);
            }
        } catch (Exception e) {
            LOGGER.warn("Unium: could not copy config/{} to config/{}", oldName, newName, e);
        }
    }
}
