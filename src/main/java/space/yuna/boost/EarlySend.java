package space.yuna.boost;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.atomic.LongAdder;

/** The ticking-chunk packet replaces the early snapshot after post-processing and lighting. */
public final class EarlySend {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.earlySend"));
    public static final LongAdder early = new LongAdder(), watchSkipped = new LongAdder();

    /** Watch events remain recorded until UnWatch to avoid duplicate events. */
    public interface Watched {
        LongOpenHashSet unium$watched();
    }

    private EarlySend() {
    }

    public static String summary() {
        return ENABLED ? "chunks sent when generated " + early.sum() + " (repeat watch events skipped " + watchSkipped.sum() + ")" : "early send off";
    }
}
