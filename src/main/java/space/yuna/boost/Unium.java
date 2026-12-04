package space.yuna.boost;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.NetworkConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(Unium.MOD_ID)
public final class Unium {
    public static final String MOD_ID = "unium";
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    public static final boolean SPAWN_DEBUG = Boolean.getBoolean("unium.spawnDebug");
    private static long debugCpu, debugWall;

    public static void debugSpawn(net.minecraft.server.MinecraftServer server, String label) {
        long now = System.nanoTime();
        if (now - debugWall < 500_000_000L) return;
        long cpu = java.lang.management.ManagementFactory.getThreadMXBean().getCurrentThreadCpuTime();
        double proc = ((com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean()).getProcessCpuLoad();
        LOGGER.info("Unium spawn debug {}: {} pool queued {} running {}, server thread cpu {}%, process cpu {}%", label,
                EarlyStart.histogram(server.overworld()), PriorityPool.queued(), PriorityPool.running(),
                debugWall == 0 ? -1 : (cpu - debugCpu) * 100 / Math.max(1, now - debugWall), Math.round(proc * 100));
        debugCpu = cpu;
        debugWall = now;
    }

    public Unium() {
        // Clients without Unium may join.
        ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class,
                () -> new IExtensionPoint.DisplayTest(() -> NetworkConstants.IGNORESERVERONLY, (remote, isServer) -> true));
        if (Companion.on()) {
            registerCompanion();
            return;
        }
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e) -> LOGGER.info("Unium at server start: {}", BoostStats.summary()));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TickEvent.ServerTickEvent e) -> {
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END && !BoostStats.spawnCompletionLogged && BoostStats.earlyStartTicking >= 0) {
                BoostStats.checkSpawnCompletion(EarlyStart.spawnReady(e.getServer().overworld()));
                if (SPAWN_DEBUG) debugSpawn(e.getServer(), "t" + e.getServer().getTickCount());
            }
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TickEvent.ServerTickEvent e) -> {
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END) PriorityPool.playersInGame(!e.getServer().getPlayerList().getPlayers().isEmpty());
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END && JobTiming.TRACE) JobTiming.countTick();
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END && JobTiming.TRACE && e.getServer().getTickCount() % 10 == 0) JobTiming.trace(e.getServer());
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END && StageClock.ON) StageClock.tick(e.getServer());
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END) ProtoMarks.run();
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TickEvent.LevelTickEvent e) -> {
            if (e.phase == net.minecraftforge.event.TickEvent.Phase.END && e.level instanceof net.minecraft.server.level.ServerLevel level) {
                Safety.run("prefetch", () -> Prefetch.tick(level));
                Safety.run("warm-up", () -> WarmUp.tick(level));
                Safety.run("focus order", () -> PlayerFocus.tick(level));
                Safety.run("distant terrain previews", () -> Lod.tick(level));
                Safety.run("flight zones", () -> FlightZone.update(level));
            }
        });
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> LOGGER.info("Unium at server stop: {}", BoostStats.summary()));
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> DirectMain.stopping(true));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerStoppedEvent e) -> {
            BiomeZoomFast.release();
            PlayerFocus.clear();
        });
        net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().addListener(
                (net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent e) -> VanillaLookupCache.precomputeInBackground());
        Config.register();
        ServerSupport.register();
        ServerSupport.registerPreviews();
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerAboutToStartEvent e) -> Wiring.check());
        if (net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT) {
            Safety.run("client setup", space.yuna.boost.client.ClientSide::init);
        }
        LOGGER.info("Unium loaded: fastBiomeSearch={} verify={}", BoostStats.fastBiomeSearch, BoostStats.verify);
    }

    private void registerCompanion() {
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerStoppedEvent e) -> BiomeZoomFast.release());
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e) -> LOGGER.info("Unium at server start: {}", Companion.summary()));
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> LOGGER.info("Unium at server stop: {}", Companion.summary()));
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerAboutToStartEvent e) -> {
            Wiring.check();
            BoostStats.newWorld();
            DirectMain.clear();
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerStoppedEvent e) -> DirectMain.clear());
        if (!Companion.fixesOnly())
            net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus().addListener(
                    (net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent e) -> VanillaLookupCache.precomputeInBackground());
        Config.register();
        ServerSupport.register();
        if (!Companion.fixesOnly()) {

            ServerSupport.registerPreviews();
            MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TickEvent.LevelTickEvent e) -> {
                if (e.phase == net.minecraftforge.event.TickEvent.Phase.END && e.level instanceof net.minecraft.server.level.ServerLevel level) {
                    Safety.run("distant terrain previews", () -> Lod.tick(level));
                    Safety.run("flight zones", () -> FlightZone.update(level));
                }
            });
            MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.server.ServerStoppedEvent e) -> Preview.clear());
            if (net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT) {
                Safety.run("client setup", space.yuna.boost.client.ClientSide::init);
            }
        }
        LOGGER.info(Companion.fixesOnly() ? "Unium loaded next to C2ME and Distant Horizons: fixes only" : "Unium loaded as C2ME's companion");
    }
}
