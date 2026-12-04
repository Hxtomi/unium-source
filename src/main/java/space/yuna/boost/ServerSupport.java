package space.yuna.boost;

import io.netty.util.AttributeKey;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;
import space.yuna.boost.client.ClientSide;

public final class ServerSupport {
    static final String VERSION = "1";
    private static SimpleChannel channel;
    private static volatile SimpleChannel previewChannel;
    private static volatile Boolean present;

    private ServerSupport() {
    }

    public static void register() {
        Safety.run("server presence check", () -> channel = NetworkRegistry.newSimpleChannel(
                new ResourceLocation(Unium.MOD_ID, "presence"), () -> VERSION,
                NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION)));
    }

    /** Joining permits absent or mismatched channels; preview sends require matching protocol and readiness. */
    static final ResourceLocation PREVIEWS = new ResourceLocation(Unium.MOD_ID, "previews");
    static final String PREVIEWS_VERSION = "4";
    private static final AttributeKey<ResourceLocation> PREVIEW_READY = AttributeKey.valueOf("unium:preview_ready");

    public static void registerPreviews() {
        Safety.run("preview channel", () -> {
            SimpleChannel previews = NetworkRegistry.newSimpleChannel(PREVIEWS, () -> PREVIEWS_VERSION, v -> true, v -> true);
            previews.messageBuilder(PreviewRetract.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                    .encoder(PreviewRetract::encode)
                    .decoder(PreviewRetract::decode)
                    .consumerMainThread((message, context) -> {
                        Connection connection = context.get().getNetworkManager();
                        if (FMLEnvironment.dist.isClient() && matchesPreviewVersion(connection))
                            ClientSide.retractPreview(connection, message.dimension(), message.pos());
                    })
                    .add();
            previews.messageBuilder(PreviewReady.class, 1, NetworkDirection.PLAY_TO_SERVER)
                    .encoder(PreviewReady::encode)
                    .decoder(PreviewReady::decode)
                    .consumerMainThread((message, context) -> {
                        var ctx = context.get();
                        ServerPlayer player = ctx.getSender();
                        Connection connection = ctx.getNetworkManager();
                        if (player == null || player.connection.connection != connection || !matchesPreviewVersion(connection)) return;
                        // Validate the dimension at send time because transitions may still be in progress.
                        var ready = connection.channel().attr(PREVIEW_READY);
                        ResourceLocation previous = ready.getAndSet(message.dimension());
                        if (!java.util.Objects.equals(previous, message.dimension())) Lod.previewCacheChanged(player);
                    })
                    .add();
            previewChannel = previews;
        });
    }

    private static boolean matchesPreviewVersion(Connection connection) {
        if (previewChannel == null || !connection.isConnected()) return false;
        // Forge exchanges channel versions for socket and integrated-server connections.
        var data = NetworkHooks.getConnectionData(connection);
        return data != null && PREVIEWS_VERSION.equals(data.getChannels().get(PREVIEWS));
    }

    /** Protocol compatibility is available at PLAY login, before the client has a world. */
    static boolean hasPreviewProtocol(ServerPlayer p) {
        try {
            return matchesPreviewVersion(p.connection.connection);
        } catch (Throwable t) {
            return false; // Fake players may have no usable connection.
        }
    }

    static boolean previewReady(ServerPlayer p) {
        return p.serverLevel().dimension().location().equals(p.connection.connection.channel().attr(PREVIEW_READY).get());
    }

    public static boolean takesPreviews(ServerPlayer p) {
        return hasPreviewProtocol(p) && previewReady(p);
    }

    /** Client thread only. */
    public static boolean announcePreviewReadiness(Connection connection, ResourceLocation dimension, String listener,
                                                   String cache, boolean stockCache) {
        if (!matchesPreviewVersion(connection)
                || !Wiring.hasTargetCalls(listener, "keepRealChunk", "queuePreviewLight", "dropPreviewOnForget"))
            return false;
        boolean wired = stockCache
                ? Wiring.hasTargetCalls(cache, "previewIn", "previewInEnd", "loadEvent", "dropHead", "dropEnd", "unloadEvent")
                : cache.equals("com.farsight.FarsightClientChunkManager")
                    && Wiring.hasTargetCalls(cache, "loadHead", "loadEnd", "dropHead", "dropEnd")
                    && Wiring.hasTargetCalls("com.farsight.FarsightMod", "load", "unload");
        if (!wired) return false;
        previewChannel.sendTo(new PreviewReady(dimension), connection, NetworkDirection.PLAY_TO_SERVER);
        return true;
    }

    public static void revokePreviewReadiness(Connection connection) {
        if (matchesPreviewVersion(connection))
            previewChannel.sendTo(new PreviewReady(null), connection, NetworkDirection.PLAY_TO_SERVER);
    }

    /** A null dimension revokes readiness on this connection. */
    private record PreviewReady(ResourceLocation dimension) {
        void encode(FriendlyByteBuf buf) {
            buf.writeBoolean(dimension != null);
            if (dimension != null) buf.writeResourceLocation(dimension);
        }

        static PreviewReady decode(FriendlyByteBuf buf) {
            return new PreviewReady(buf.readBoolean() ? buf.readResourceLocation() : null);
        }
    }

    /** Server thread only. */
    static boolean retractPreview(ServerPlayer player, ServerLevel level, long pos) {
        if (player.serverLevel() != level || !takesPreviews(player)) return false;
        previewChannel.sendTo(new PreviewRetract(level.dimension().location(), pos), player.connection.connection,
                NetworkDirection.PLAY_TO_CLIENT);
        return true;
    }

    private record PreviewRetract(ResourceLocation dimension, long pos) {
        void encode(FriendlyByteBuf buf) {
            buf.writeResourceLocation(dimension);
            buf.writeLong(pos);
        }

        static PreviewRetract decode(FriendlyByteBuf buf) {
            return new PreviewRetract(buf.readResourceLocation(), buf.readLong());
        }
    }

    public static void connected(Connection connection) {
        Safety.run("server presence check", () -> present = channel != null && channel.isRemotePresent(connection));
    }

    public static void disconnected() {
        present = null;
    }

    /** Null while disconnected or when presence is unknown. */
    public static Boolean present() {
        return present;
    }
}
