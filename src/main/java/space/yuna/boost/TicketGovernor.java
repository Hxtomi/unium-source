package space.yuna.boost;

public final class TicketGovernor {
    public static final int VANILLA = 4;

    public static volatile int traceInFlight, traceWaiting, tracePops;

    public static final boolean RELEASE_AT_ACCESSIBLE = "accessible".equals(System.getProperty("unium.ticketRelease"));
    public static final boolean RELEASE_AT_TICKING = !"entity".equals(System.getProperty("unium.ticketRelease"));

    public static volatile int MAX = Integer.getInteger("unium.playerTicketSlots", 0) == 0 ? auto()
            : Math.max(VANILLA, Integer.getInteger("unium.playerTicketSlots", 0));

    public static int auto() {
        return Math.max(16, Math.min(64, 4 * Runtime.getRuntime().availableProcessors()));
    }
    /** Milliseconds. SPIKE also scales the blocking-wait cutoff. */

    static final double GROW_BELOW = number("unium.ticketGrowBelow", 50), SHRINK_ABOVE = number("unium.ticketShrinkAbove", 55), SPIKE = 100;

    static double number(String key, double def) {
        String v = System.getProperty(key);
        if (v == null) return def;
        try {
            double d = Double.parseDouble(v.trim());
            if (Double.isFinite(d)) return d;
        } catch (NumberFormatException ignored) {
        }
        org.slf4j.LoggerFactory.getLogger("Unium").warn("Unium: -D{}={} is not a number, using {}", key, v, def);
        return def;
    }

    static final boolean TRACE = Boolean.getBoolean("unium.governorTrace");
    /** Timing cuts stop at spikeFloor; heap, light and holder pressure can reach VANILLA. */
    static final long HOLD_NANOS = Long.getLong("unium.spikeHoldMs", 1000L) * 1_000_000L;
    static final int SPIKE_FLOOR_SET = Integer.getInteger("unium.spikeFloor", 0);

    static int spikeFloor() {
        int f = SPIKE_FLOOR_SET > 0 ? SPIKE_FLOOR_SET : MAX / 4;
        return Math.max(VANILLA, Math.min(MAX, f));
    }
    static final int GROW_EVERY = 10;

    static final boolean ADAPTIVE = !"false".equals(System.getProperty("unium.ticketGovernor"));
    public static volatile int slots = ADAPTIVE ? spikeFloor() : MAX;
    private static long tickStart, holdUntil, blockedNanos, blockStart;
    private static double ema;
    private static long ticks, slotTicks, maxSlotsSeen, spikes, lightCuts, heapCuts;
    private static boolean heapPressure;
    /** Zero disables the light-ticket limit. */
    static final int LIGHT_HIGH = Integer.getInteger("unium.lightTicketCap", 96);
    static final int LIGHT_LOW = LIGHT_HIGH / 2;
    private static final java.util.Map<Object, it.unimi.dsi.fastutil.longs.LongOpenHashSet> LIGHT = new java.util.IdentityHashMap<>();
    private static int maxLight;

    /** Server-thread DistanceManager ticket hook. */
    public static synchronized void lightAdded(Object manager, long pos) {
        LIGHT.computeIfAbsent(manager, k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(pos);
    }

    public static synchronized void lightRemoved(Object manager, long pos) {
        var set = LIGHT.get(manager);
        if (set != null) set.remove(pos);
    }

    static synchronized int lightHeld() {
        int n = 0;
        for (var set : LIGHT.values()) n += set.size();
        return n;
    }

    private TicketGovernor() {}

    private static volatile boolean disabled;

    static void disable() {
        disabled = true;
        slots = VANILLA;
    }

    /** C2ME leading mode retains a reduced ceiling after heap pressure until reset. */
    static final boolean HEAP_CEILING = !"false".equals(System.getProperty("unium.heapCeiling"));
    private static int ceiling = Integer.MAX_VALUE;

    static void reset() {
        ceiling = Integer.MAX_VALUE;
        slots = disabled ? VANILLA : ADAPTIVE ? spikeFloor() : MAX;
        holdUntil = 0;
        ticks = slotTicks = maxSlotsSeen = spikes = 0;
        startCount = 0;
        tickStart = 0;
    }

    public static void tickStart() {
        long now = System.nanoTime();
        if (tickStart != 0) {
            STARTS[startIdx++ & 127] = now;
            startCount++;
        }
        tickStart = now;
    }

    /** Fast individual ticks can hide schedule drift, so use tick-start intervals too. */
    static final double BEHIND_MS = Double.parseDouble(System.getProperty("unium.ticketBehindMs", "52.5"));
    /** Longer tick window used only for trace output. */
    static final int BEHIND_WINDOW = 100;
    private static final long[] STARTS = new long[128];
    private static int startIdx;
    private static long startCount, behindCuts;

    /** Elapsed ms across n intervals, or zero without enough history. */
    private static double lastMs(int n) {
        if (startCount < n + 1) return 0;
        return (STARTS[(startIdx - 1) & 127] - STARTS[(startIdx - 1 - n) & 127]) / 1e6;
    }

    private static double last20Ms() {
        return lastMs(20);
    }

    /** Server thread only. */
    public static void blockBegins() {
        blockStart = System.nanoTime();
    }

    public static void blockEnds() {
        if (blockStart != 0) blockedNanos += System.nanoTime() - blockStart;
        blockStart = 0;
    }

    private static double lastMs;

    public static long lastTickMs() {
        return (long) lastMs;
    }

    /** Compare holders with the estimated resting footprint of player and spawn tickets. */
    static final double HOLDER_SLACK = Double.parseDouble(System.getProperty("unium.holderSlack", "1.15"));
    private static long holderCuts;
    private static int maxHolders, holdersNow, holdersRest;

    private static void countHolders(net.minecraft.server.MinecraftServer server) {
        int holders = 0;
        long rest = 0;
        int view = server.getPlayerList().getViewDistance();
        long perPlayer = (long) (2 * (view + 13) + 1) * (2 * (view + 13) + 1);
        for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
            holders += level.getChunkSource().getLoadedChunksCount();
            // Match the players whose view tickets load chunks.
            int players = 0;
            for (var set : ((space.yuna.boost.mixin.DistanceManagerAccessor) level.getChunkSource().chunkMap.getDistanceManager()).unium$playersPerChunk().values())
                players += set.size();
            rest += perPlayer * players;
            if (level == server.overworld()) rest += 45 * 45;
        }
        holdersNow = holders;
        holdersRest = (int) Math.min(Integer.MAX_VALUE, rest);
        maxHolders = Math.max(maxHolders, holders);
    }

    /** Server thread only. */
    public static void tickEnd(net.minecraft.server.MinecraftServer server) {
        if (HOLDER_SLACK > 0 && ticks % 20 == 0 && server != null) countHolders(server);
        tickEnd();
    }

    private static void tickEnd() {
        long now = System.nanoTime();
        double ms = (now - tickStart) / 1e6;
        lastMs = ms;
        if (MAX == VANILLA || tickStart == 0 || !ADAPTIVE || disabled) return;
        ema = ticks == 0 ? ms : ema * 0.8 + ms * 0.2;
        int s = slots;
        // Chunk waits include time between ticks; other work affects only the tick average.

        double blockedMs = blockedNanos / 1e6;
        blockedNanos = 0;
        int light = LIGHT_HIGH > 0 ? lightHeld() : 0;
        maxLight = Math.max(maxLight, light);
        boolean heap = ticks % 20 == 0 ? (heapPressure = HeapGuard.underPressure()) : heapPressure;
        if (heap && HEAP_CEILING && ceiling > MAX / 2 && Companion.leading()) ceiling = Math.max(spikeFloor(), MAX / 2);
        if (heap && ticks % 20 == 0 && s > VANILLA) {
            s = Math.max(VANILLA, s - Math.max(1, s / 4));
            heapCuts++;
        } else if (LIGHT_HIGH > 0 && light > LIGHT_HIGH && ticks % 20 == 0 && s > VANILLA) {
            s = Math.max(VANILLA, s - Math.max(1, s / 4));
            lightCuts++;
        } else if (blockedMs > SPIKE / 2) {
            s = Math.min(s, Math.max(spikeFloor(), s / 2));
            holdUntil = now + HOLD_NANOS;
            spikes++;
        } else if (HOLDER_SLACK > 0 && ticks % 20 == 0 && s > VANILLA && holdersRest > 0 && holdersNow > holdersRest * HOLDER_SLACK) {
            s = Math.max(VANILLA, s - Math.max(1, s / 4));
            holderCuts++;
        } else if (BEHIND_MS > 0 && ticks % 20 == 0 && s > spikeFloor() && last20Ms() > BEHIND_MS * 20) {
            s = Math.max(spikeFloor(), s - Math.max(1, s / 4));
            behindCuts++;
        } else if (ema > SHRINK_ABOVE) {
            s = Math.min(s, Math.max(spikeFloor(), s - 1));
        } else if (ema < GROW_BELOW && now > holdUntil && ticks % GROW_EVERY == 0 && (LIGHT_HIGH <= 0 || light <= LIGHT_LOW) && !heap && (BEHIND_MS <= 0 || last20Ms() <= BEHIND_MS * 20 - 20) && (HOLDER_SLACK <= 0 || holdersRest == 0 || holdersNow <= holdersRest * (HOLDER_SLACK - 0.05))) {
            s = Math.min(Math.min(MAX, ceiling), s + 1);
        }
        if (TRACE && ticks % 20 == 0)
            org.slf4j.LoggerFactory.getLogger("Unium").info("governor: slots {} -> {}, ema {} ms, last20 {} ms, window {} ms, holders {}/{}, light {}, heap {}, blocked {} ms, spikes {}",
                    slots, s, Math.round(ema), Math.round(last20Ms()), Math.round(lastMs(BEHIND_WINDOW)), holdersNow, holdersRest, light, heap, Math.round(blockedMs), spikes);
        slots = s;
        ticks++;
        slotTicks += s;
        maxSlotsSeen = Math.max(maxSlotsSeen, s);
    }

    public static String summary() {
        if (MAX == VANILLA) return "player ticket slots vanilla (4)";
        return String.format(java.util.Locale.ROOT, "player ticket slots mean %.1f max %d of %d over %d ticks (%d spikes > %.0f ms, %d cuts for light tickets, max %d held, %d cuts for heap: %s%s, %d cuts below 20 TPS, %d cuts for holders: max %d)",
                ticks == 0 ? 0.0 : (double) slotTicks / ticks, maxSlotsSeen, MAX, ticks, spikes, SPIKE, lightCuts, maxLight, heapCuts, HeapGuard.summary(),
                ceiling < MAX ? ", ceiling " + ceiling + " after heap pressure" : "", behindCuts, holderCuts, maxHolders);
    }
}
