package space.yuna.boost;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ChunkyInFlight {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final String PROPERTY = "chunky.maxWorkingCount";
    public static volatile int value = Integer.getInteger("unium.chunkyInFlight", 200);
    private static volatile String state = "not set";

    private ChunkyInFlight() {
    }

    static void apply() {
        if (value <= 0) {
            state = "off";
            return;
        }
        if (!net.minecraftforge.fml.ModList.get().isLoaded("chunky")) return;
        String own = System.getProperty(PROPERTY);
        if (own != null) {
            state = "left at " + own + " (set by the server owner)";
            return;
        }
        System.setProperty(PROPERTY, Integer.toString(value));
        state = Integer.toString(value);
        LOGGER.info("Unium: Chunky works on up to {} chunks at once (its default 50; config chunkyInFlight)", value);
    }

    public static String summary() {
        return "Chunky in flight " + state;
    }
}
