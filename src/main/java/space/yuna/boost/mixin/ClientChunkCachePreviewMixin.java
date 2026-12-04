package space.yuna.boost.mixin;

import java.util.function.Consumer;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.Preview;
import space.yuna.boost.client.PreviewChunks;

// Preview events can make other mods request unfinished server chunks.
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkCachePreviewMixin {
    @Inject(method = "replaceWithPacketData", at = @At("HEAD"))
    private void unium$previewIn(int x, int z, FriendlyByteBuf buf, CompoundTag heightmaps, Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> blockEntities,
                                 CallbackInfoReturnable<LevelChunk> cir) {
        PreviewChunks.loading(this, ChunkPos.asLong(x, z), heightmaps != null && heightmaps.contains(Preview.MARK));
    }

    @Inject(method = "replaceWithPacketData", at = @At("RETURN"))
    private void unium$previewInEnd(int x, int z, FriendlyByteBuf buf, CompoundTag heightmaps, Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> blockEntities,
                                    CallbackInfoReturnable<LevelChunk> cir) {
        PreviewChunks.loaded(this, ChunkPos.asLong(x, z), heightmaps != null && heightmaps.contains(Preview.MARK), cir.getReturnValue());
    }

    @Redirect(method = "replaceWithPacketData", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraftforge/eventbus/api/IEventBus;post(Lnet/minecraftforge/eventbus/api/Event;)Z", remap = false))
    private boolean unium$loadEvent(IEventBus bus, Event event) {
        if (PreviewChunks.loading && event instanceof ChunkEvent.Load) return false;
        return bus.post(event);
    }

    @Inject(method = "drop", at = @At("HEAD"))
    private void unium$dropHead(int x, int z, CallbackInfo ci) {
        PreviewChunks.dropping(this, ChunkPos.asLong(x, z));
    }

    @Inject(method = "drop", at = @At("RETURN"))
    private void unium$dropEnd(int x, int z, CallbackInfo ci) {
        PreviewChunks.dropping = false;
    }

    @Redirect(method = "drop", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraftforge/eventbus/api/IEventBus;post(Lnet/minecraftforge/eventbus/api/Event;)Z", remap = false))
    private boolean unium$unloadEvent(IEventBus bus, Event event) {
        if (PreviewChunks.dropping && event instanceof ChunkEvent.Unload) return false;
        return bus.post(event);
    }
}
