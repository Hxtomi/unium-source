package space.yuna.boost;

import com.mojang.math.OctahedralGroup;
import net.minecraft.core.Direction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** OctahedralGroup's unsynchronized lazy maps can otherwise be observed partially initialized. */
public final class VanillaRaces {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    private VanillaRaces() {
    }

    public static void prime() {
        for (OctahedralGroup group : OctahedralGroup.values()) {
            for (Direction direction : Direction.values()) group.rotate(direction);
        }
        LOGGER.info("Unium: vanilla lazy tables filled before world generation");
    }
}
