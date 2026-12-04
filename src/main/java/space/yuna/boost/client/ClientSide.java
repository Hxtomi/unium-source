package space.yuna.boost.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import space.yuna.boost.Safety;
import space.yuna.boost.ServerSupport;
import space.yuna.boost.UniumMixinPlugin;

/* Physical client only. */
public final class ClientSide {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final double XENON_FIRST_BUILD_SPEED =
            Math.max(1, Integer.getInteger("unium.xenonInitialBuildSpeed", 24)) / 20.0;
    private record PreviewSession(Connection connection, ClientLevel level, ClientChunkCache cache) {
    }

    private static PreviewSession previewSession;
    private static int lastXenonCx = Integer.MIN_VALUE, lastXenonCz;
    private static long xenonBurstUntil;

    private ClientSide() {
    }

    public static void init() {
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn e) -> Safety.run("server presence check", () -> {
            ServerSupport.connected(e.getConnection());
            boolean local = e.getConnection().isMemoryConnection();
            LOGGER.info("Unium: joined {} - {}", local ? "a singleplayer world" : "a server",
                    local ? "world generation sped up here (integrated server)"
                            : Boolean.TRUE.equals(ServerSupport.present()) ? "the server runs Unium (world generation sped up there)"
                            : "the server does not run Unium: only the client-side part is active (vanilla registry lookup cache)");
        }));
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            previewSession = null;
            lastXenonCx = Integer.MIN_VALUE;
            xenonBurstUntil = 0L;
            ServerSupport.disconnected();
        });
        MinecraftForge.EVENT_BUS.addListener((LevelEvent.Unload e) -> {
            if (e.getLevel() instanceof ClientLevel level) {
                if (previewSession != null && previewSession.level() == level)
                    Safety.run("preview readiness", ClientSide::revokePreviewReadiness);
                PreviewChunks.unload(level.getChunkSource());
            }
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.TickEvent.ClientTickEvent e) -> {
            if (e.phase != net.minecraftforge.event.TickEvent.Phase.END) return;
            Minecraft client = Minecraft.getInstance();
            Safety.run("preview readiness", () -> announcePreviewReadiness(client));
            FastCamera.tick(client);
        });
    }

    /* Give new sections a turn during preview rebuild traffic. Zero keeps ordinary ordering. */
    public static int nextXenonBuildTurn(int previous) {
        var player = Minecraft.getInstance().player;
        if (player == null) return 0;
        long now = System.nanoTime();
        int cx = player.chunkPosition().x, cz = player.chunkPosition().z;
        if (lastXenonCx == Integer.MIN_VALUE || Math.abs(cx - lastXenonCx) + Math.abs(cz - lastXenonCz) >= 4) {
            xenonBurstUntil = now + 5_000_000_000L;
        }
        lastXenonCx = cx;
        lastXenonCz = cz;
        boolean active = PreviewChunks.hasAny() || now < xenonBurstUntil;
        if (!active) {
            boolean flying = (player.isCreative() && player.getAbilities().mayfly && player.getAbilities().flying)
                    || player.isFallFlying() || player.isSpectator();
            active = flying && player.getDeltaMovement().horizontalDistanceSqr() >= XENON_FIRST_BUILD_SPEED * XENON_FIRST_BUILD_SPEED;
        }
        if (!active) return 0;
        return (previous + 1) & 3;
    }

    public static Object xenonBuildKind(Object ordinary, Object alternate, int turn) {
        return turn == 0 ? ordinary : alternate;
    }

    private static void announcePreviewReadiness(Minecraft client) {
        ClientPacketListener listener = client.getConnection();
        ClientLevel level = client.level;
        if (listener == null || level == null || listener.getLevel() != level) return;
        Connection connection = listener.getConnection();
        ClientChunkCache cache = level.getChunkSource();
        if (previewSession != null) {
            if (previewSession.connection() != connection) previewSession = null;
            else if (previewSession.level() == level && previewSession.cache() == cache) return;
            else revokePreviewReadiness();
        }
        if (listener.getClass() == ClientPacketListener.class && farsightPreviewSafe(cache) && mapPreviewSafe()
                && ServerSupport.announcePreviewReadiness(
                        connection, level.dimension().location(), listener.getClass().getName(), cache.getClass().getName(),
                        cache.getClass() == ClientChunkCache.class))
            previewSession = new PreviewSession(connection, level, cache);
    }

    private static boolean mapPreviewSafe() {
        if (ModList.get().isLoaded("xaeroworldmap")) {
            if (!verifyMapGuard("xaero.map.MapWriter", "noPreview", "noCenterPreview")) return false;
        }
        if (ModList.get().isLoaded("journeymap")) {
            if (!verifyMapGuard("journeymap.client.io.nbt.JMChunkLoader", "noPreview")) return false;
        }
        return true;
    }

    private static boolean verifyMapGuard(String className, String... hooks) {
        ClassLoader cl = ClientSide.class.getClassLoader();
        Class<?> target;
        try {
            Class.forName("com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation", false, cl);
            target = Class.forName(className, false, cl);
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
        java.lang.reflect.Method[] methods = target.getDeclaredMethods();
        for (String hook : hooks) {
            String suffix = "unium$" + hook;
            boolean found = false;
            for (java.lang.reflect.Method m : methods) {
                if (m.getName().contains(suffix)) {
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    private static boolean farsightPreviewSafe(ClientChunkCache cache) {
        var mod = ModList.get().getModContainerById("farsight_view");
        if (mod.isEmpty()) return true;
        // The packet constructor's disk writer is independent of the active chunk cache.
        if (!"1.20.1-5.1".equals(mod.get().getModInfo().getVersion().toString())) return false;
        String diskManager = "com.farsight.preview.PreviewRegionFileManager";
        try {
            Class.forName(diskManager, false, ClientSide.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
        return UniumMixinPlugin.hasFarsightPreviewGuards(cache.getClass().getName(), diskManager);
    }

    private static void revokePreviewReadiness() {
        Connection connection = previewSession.connection();
        previewSession = null;
        ServerSupport.revokePreviewReadiness(connection);
    }

    /* Client thread, before the marked packet reaches the active cache. */
    public static boolean acceptsPreview(ClientLevel level) {
        PreviewSession session = previewSession;
        return session != null && session.level() == level && session.cache() == level.getChunkSource();
    }

    /* Run on the client thread in order with chunk and respawn packets. */
    public static void retractPreview(Connection connection, ResourceLocation dimension, long pos) {
        Minecraft client = Minecraft.getInstance();
        ClientPacketListener listener = client.getConnection();
        ClientLevel level = client.level;
        if (listener == null || listener.getConnection() != connection || level == null || listener.getLevel() != level
                || !level.dimension().location().equals(dimension)) return;
        PreviewChunks.retract(level, pos);
    }
}
