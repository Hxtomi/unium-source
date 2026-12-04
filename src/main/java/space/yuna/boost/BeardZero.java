package space.yuna.boost;

import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.Beardifier;

public final class BeardZero {
    public static final LongAdder zero = new LongAdder(), other = new LongAdder();

    private BeardZero() {
    }

    /* 1 means zero everywhere. 2 requires evaluation. */
    public static byte decide(Beardifier b) {
        if (CellDriver.BEARD_SKIP && CellBounds.beardifierZero(b)) {
            zero.increment();
            return 1;
        }
        other.increment();
        return 2;
    }

    public static String summary() {
        return "beardifiers answering 0 at once " + zero.sum() + " of " + (zero.sum() + other.sum());
    }
}
