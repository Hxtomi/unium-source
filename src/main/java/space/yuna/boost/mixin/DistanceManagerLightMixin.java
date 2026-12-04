package space.yuna.boost.mixin;

import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.TicketGovernor;

@Mixin(DistanceManager.class)
public abstract class DistanceManagerLightMixin {
    @Inject(method = "addTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;)V", at = @At("HEAD"))
    private <T> void unium$lightAdded(TicketType<T> type, ChunkPos pos, int level, T key, CallbackInfo ci) {
        if (type == TicketType.LIGHT) TicketGovernor.lightAdded(this, pos.toLong());
    }

    @Inject(method = "removeTicket(Lnet/minecraft/server/level/TicketType;Lnet/minecraft/world/level/ChunkPos;ILjava/lang/Object;)V", at = @At("HEAD"))
    private <T> void unium$lightRemoved(TicketType<T> type, ChunkPos pos, int level, T key, CallbackInfo ci) {
        if (type == TicketType.LIGHT) TicketGovernor.lightRemoved(this, pos.toLong());
    }
}
