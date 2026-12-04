package space.yuna.boost;

import com.sun.management.GarbageCollectorMXBean;
import com.sun.management.GcInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;

public final class HeapGuard {
    static final boolean ENABLED = !"false".equals(System.getProperty("unium.heapGuard"));
    /** Separate thresholds avoid repeated throttling near one boundary. */
    static final double HIGH = Double.parseDouble(System.getProperty("unium.heapGuardHigh", "0.82")),
            LOW = Double.parseDouble(System.getProperty("unium.heapGuardLow", "0.75"));
    private static final long MAX = Runtime.getRuntime().maxMemory();
    private static GarbageCollectorMXBean young, zgcMinor, zgcMajor;
    private static final java.util.Set<String> HEAP_POOLS = new java.util.HashSet<>();
    private static boolean searched;
    private static long lastGcId = -1;
    private static long lastZgcEnd = -1;
    private static double last;
    private static boolean pressure;
    /** Pressure decision published to workers. */
    public static volatile boolean pressureNow;
    public static volatile double maxSeen;
    /** Last young-GC heap share, or zero if unavailable. */
    public static volatile double afterGc;
    public static volatile long pressureSeconds;

    private HeapGuard() {
    }

    private static void findCollectors() {
        if (searched) return;
        searched = true;
        for (java.lang.management.MemoryPoolMXBean p : ManagementFactory.getMemoryPoolMXBeans())
            if (p.getType() == java.lang.management.MemoryType.HEAP) HEAP_POOLS.add(p.getName());
        for (var bean : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (!(bean instanceof GarbageCollectorMXBean collector)) continue;
            String name = collector.getName();
            if (name.equals("ZGC Minor Cycles")) zgcMinor = collector;
            else if (name.equals("ZGC Major Cycles")) zgcMajor = collector;
            else if (young == null && (name.contains("Young") || name.equals("PS Scavenge")
                    || name.equals("ParNew") || name.equals("Copy"))) young = collector;
        }
    }

    private static double heapShare(GcInfo info) {
        long used = 0;
        var pools = info.getMemoryUsageAfterGc();
        if (!pools.keySet().containsAll(HEAP_POOLS)) return 0;
        for (String pool : HEAP_POOLS) {
            MemoryUsage usage = pools.get(pool);
            used += usage.getUsed();
        }
        return (double) used / MAX;
    }

    /** ZGC samples do not drive pressure thresholds. */
    private static void sampleZgc() {
        GcInfo minor = zgcMinor == null ? null : zgcMinor.getLastGcInfo();
        GcInfo major = zgcMajor == null ? null : zgcMajor.getLastGcInfo();
        GcInfo latest = major == null || (minor != null && minor.getEndTime() > major.getEndTime()) ? minor : major;
        if (latest == null || latest.getEndTime() <= lastZgcEnd) return;
        double share = heapShare(latest);
        if (share > 0) {
            lastZgcEnd = latest.getEndTime();
            maxSeen = Math.max(maxSeen, share);
        }
    }

    /** Server thread only. Zero means no supported young-GC sample. */
    static double sample() {
        if (!ENABLED || MAX == Long.MAX_VALUE) return 0;
        try {
            findCollectors();
            if (young == null) {
                sampleZgc();
                return 0;
            }
            GcInfo info = young.getLastGcInfo();
            if (info != null && info.getId() != lastGcId) {
                lastGcId = info.getId();
                last = heapShare(info);
                afterGc = last;
                maxSeen = Math.max(maxSeen, last);
            }
            return last;
        } catch (RuntimeException e) {
            young = zgcMinor = zgcMajor = null;
            last = afterGc = 0;
            return 0;
        }
    }

    /** Called every 20 active governor ticks on the server thread. */
    static boolean underPressure() {
        double h = sample();
        if (h == 0) {
            pressure = pressureNow = false;
            return false;
        }
        if (!pressure && h > HIGH) pressure = true;
        else if (pressure && h < LOW) pressure = false;
        if (pressure) pressureSeconds++;
        pressureNow = pressure;
        return pressure;
    }

    public static String summary() {
        if (!ENABLED) return "heap guard off";
        if (maxSeen == 0) return "heap after GC unavailable";
        if (lastZgcEnd >= 0) return String.format(java.util.Locale.ROOT,
                "heap after ZGC cycles max %.0f %% of %d MB (telemetry only)", maxSeen * 100, MAX / 1048576);
        return String.format(java.util.Locale.ROOT, "heap after young GC max %.0f %% of %d MB, %d s above %.0f %%", maxSeen * 100,
                MAX / 1048576, pressureSeconds, HIGH * 100);
    }
}
