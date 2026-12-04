package space.yuna.boost;

import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BoostStats {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static volatile boolean fastBiomeSearch = !"false".equals(System.getProperty("unium.fastBiomeSearch"));

    public static volatile boolean ringShortcut = !"false".equals(System.getProperty("unium.ringShortcut"));

    public static volatile boolean skyCells = !"false".equals(System.getProperty("unium.skyCells"));

    public static volatile boolean lockFreeJigsaw = !"false".equals(System.getProperty("unium.lockFreeJigsaw"));

    public static volatile boolean priorityPool = !"false".equals(System.getProperty("unium.priorityPool"));

    public static volatile boolean prioritizedNoise = !"false".equals(System.getProperty("unium.prioritizedNoise"));
    public static final AtomicInteger jigsawUnlocked = new AtomicInteger();

    public static volatile boolean fastLogin = !"false".equals(System.getProperty("unium.fastLogin"));
    public static final AtomicInteger loginMessagesBatched = new AtomicInteger();

    public static volatile boolean gameRuleCache = !"false".equals(System.getProperty("unium.gameRuleCache"));

    public static volatile boolean lostCitiesTodo = !"false".equals(System.getProperty("unium.lostCitiesTodo"));
    public static final java.util.concurrent.atomic.LongAdder todoDeferred = new java.util.concurrent.atomic.LongAdder();
    /** Optional vanilla comparisons where supported. */
    public static volatile boolean verify = "true".equals(System.getProperty("unium.verify"));

    private static final java.util.concurrent.atomic.AtomicBoolean rejectedLogged = new java.util.concurrent.atomic.AtomicBoolean();

    public static void reportRejected(java.util.Set<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>> possible,
                                      java.util.function.Predicate<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>> predicate) {
        if (!rejectedLogged.compareAndSet(false, true)) return;
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (var h : possible) {
            if (!predicate.test(h)) {
                n++;
                if (sb.length() < 2000) sb.append(h.unwrapKey().map(k -> k.location().toString()).orElse("?")).append(' ');
            }
        }
        LOGGER.info("Unium: {} of {} possible biomes are rejected by the search predicate: {}", n, possible.size(), sb);
    }

    public static volatile boolean asyncSurface = !"false".equals(System.getProperty("unium.asyncSurface"));
    public static final AtomicInteger surfaceAsync = new AtomicInteger();
    /** 11 selects vanilla loading. -1 means undecided for this world. */
    public static volatile int spawnWaitRadius = -1;
    public static volatile long earlyStartNanos;
    public static volatile int earlyStartTicking = -1;
    public static volatile boolean spawnCompletionLogged;

    public static void newWorld() {
        spawnWaitRadius = -1;
        earlyStartTicking = -1;
        spawnCompletionLogged = false;
        EarlyStart.reset();
        TicketGovernor.reset();
        StructureLocks.NAMESPACES.clear();
        FeatureLocks.LOCKS.clear();
        RegionLocks.clear();
        RingBound.forget();
        ColumnCache.clear();
        DensityPure.clear();
        FlatClimate.reset();
        ProtoMarks.clear();
        WarmUp.reset();
        NestedWaits.clear();
    }

    public static void markEarlyStart(int ticking) {
        if (earlyStartTicking < 0) {
            earlyStartTicking = ticking;
            earlyStartNanos = System.nanoTime();
            LOGGER.info("Unium: spawn area core (radius {}) ready with {}/441 ticking chunks; remaining spawn chunks keep generating in the background",
                    spawnWaitRadius, ticking);
        }
    }

    public static void checkSpawnCompletion(int ticking) {
        if (earlyStartTicking < 0 || spawnCompletionLogged || ticking < 441) return;
        spawnCompletionLogged = true;
        LOGGER.info("Unium: all 441 spawn chunks ticking {} ms after the early start", (System.nanoTime() - earlyStartNanos) / 1_000_000);
    }

    public static volatile boolean layerCache = !"false".equals(System.getProperty("unium.layerCache"));
    public static final java.util.concurrent.atomic.AtomicLong layerScansReused = new java.util.concurrent.atomic.AtomicLong();

    public static volatile boolean asyncCarvers = !"false".equals(System.getProperty("unium.asyncCarvers"));
    public static final AtomicInteger carversAsync = new AtomicInteger();

    public static volatile boolean asyncStructures = !"false".equals(System.getProperty("unium.asyncStructures"));
    public static final AtomicInteger structuresAsync = new AtomicInteger();

    public static volatile boolean asyncFeatures = !"false".equals(System.getProperty("unium.asyncFeatures"));
    public static final AtomicInteger featuresAsync = new AtomicInteger();
    public static final AtomicInteger featureRetries = new AtomicInteger();

    public static final AtomicInteger biomeSearchFast = new AtomicInteger();
    public static final AtomicInteger biomeSearchVanilla = new AtomicInteger();
    public static final AtomicInteger verifyEqual = new AtomicInteger();
    public static final AtomicInteger verifyDifferent = new AtomicInteger();
    public static final ThreadLocal<Object[]> pendingFast = new ThreadLocal<>();

    private BoostStats() {
    }

    public static void recordVerify(boolean equal, String detail) {
        if (equal) {
            verifyEqual.incrementAndGet();
        } else {
            verifyDifferent.incrementAndGet();
            LOGGER.error("Unium verify: fast biome search differs from vanilla: {}", detail);
        }
    }

    public static String summary() {
        return "surface/carvers/structure-starts/features tasks off-mailbox: " + surfaceAsync.get() + "/" + carversAsync.get() + "/" + structuresAsync.get() + "/" + featuresAsync.get() + " (" + featureRetries.get() + " area retries), layer scans reused: " + layerScansReused.get() + ", biome searches: " + biomeSearchFast.get() + " shortcut, " + biomeSearchVanilla.get() + " vanilla (predicate not universal)" + ", ring checks answered early: " + RingBound.shortcuts.get() + ", jigsaw starts without lock: " + jigsawUnlocked.get() + ", " + LockFreeStructures.summary() + ", " + ChunkyInFlight.summary() + ", pool jobs " + PriorityPool.ran.sum() + "/" + PriorityPool.submitted.sum() + " (" + PriorityPool.declined.sum() + " waited, " + PriorityPool.wakeups.sum() + " woken without a release, " + PriorityPool.urgentJobs.sum() + " moved up for " + PriorityPool.urgentRequests.sum() + " blocking requests, " + PriorityPool.noiseJobs.sum() + " noise/biome steps queued, " + PriorityPool.aged.sum() + " moved up by age, " + PriorityPool.unwantedRuns.sum() + " run for chunks no longer needed at that status, " + PriorityPool.unwantedNanos.sum() / 1_000_000_000L + " s)" + ", sky cells: " + SkyCells.skipped.sum() + "/" + SkyCells.cells.sum() + (MixinFacts.skyCellsBlockedBy != null ? " (off: " + MixinFacts.skyCellsBlockedBy + ")" : "")
                + ", " + ColumnCache.summary() + ", " + EarlyStart.summary() + ", " + TicketGovernor.summary() + ", " + PlayerFocus.ticketSummary() + ", " + Prefetch.summary() + ", ModernFix drop maps adjusted " + ProtoDropMap.installed + " (compacted " + ProtoDropMap.trims + "x), " + SavePack.summary() + ", " + InertWater.summary() + ", " + DensityMemo.summary() + ", " + DensityPure.summary() + ", " + DensityCompiler.summary() + ", " + AquiferFast.summary() + ", " + Preview.summary() + ", " + Lod.summary() + ", " + FlightZone.summary() + ", " + FastNoise.summary() + ", " + NoiseShare.summary() + ", " + CellDriver.summary() + ", " + ServerWaits.summary() + ", " + TickPacing.summary() + ", " + ProtoMarks.summary() + ", " + RangeFuture.summary() + ", " + TagKeyFast.summary() + ", lock-wait slots lent " + PriorityPool.lockWaitLent.sum() + ", " + DirectMain.summary() + ", " + NestedWaits.summary() + ", " + TickPump.summary() + ", " + WarmUp.summary() + ", " + UnloadPacing.summary() + ", " + NoiseRelease.summary() + ", " + BiomeZoomGrid.summary() + ", " + FlatClimate.summary() + ", " + ClimateMemo.summary() + ", " + BeardFilter.summary() + ", " + EarlySend.summary() + ", " + CellBounds.summary() + ", " + StructureLocks.startSummary() + ", " + FeatureLocks.summary() + ", " + RegionLocks.summary() + ", mod locks " + (StructureLocks.PRIORITY ? "by priority (" + StructureLocks.handOffs.sum() + " hand-offs)" : "in arrival order") + ", pool " + (PriorityPool.DYNAMIC ? "re-sorted " + PriorityPool.resorts.sum() + "x" : "priorities fixed at submit") + (PlayerFocus.reachOrder ? ", reach order" : "") + ", Lost Cities todo deferred " + todoDeferred.sum() + "x, login messages sent without waiting a tick " + loginMessagesBatched.get() + ", " + Safety.summary() + ", " + Wiring.summary()
                + NmtmsGuard.summary() + ", " + BeardZero.summary() + ", other dimensions' tasks run during chunk waits " + ServerWaits.otherLevelTasks.sum() + ", features' chunk reads answered from their region " + GenRegion.answered.sum() + " (not in region " + GenRegion.notInRegion.sum() + "), " + EndScan.summary() + (verify ? ", verify " + verifyEqual.get() + " equal / " + verifyDifferent.get() + " different" : "");
    }
}
