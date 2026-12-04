package space.yuna.boost.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.List;
import java.util.Optional;
import net.minecraft.server.level.ChunkTaskPriorityQueue;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.PlayerFocus;
import space.yuna.boost.TicketGovernor;

@Mixin(ChunkTaskPriorityQueue.class)
public abstract class ChunkTaskPriorityQueueMixin<T> {
    private static final String UNIUM$THROTTLER = "player ticket throttler_queue";

    @Shadow @Final private String name;
    @Shadow @Final private List<Long2ObjectLinkedOpenHashMap<List<Optional<T>>>> taskQueue;
    @Shadow @Final private LongSet acquired;
    @Shadow private volatile int firstQueue;

    @Redirect(method = "pop", at = @At(value = "FIELD", target = "Lnet/minecraft/server/level/ChunkTaskPriorityQueue;maxTasks:I"))
    private int unium$maxTasks(ChunkTaskPriorityQueue<?> self) {
        int vanilla = ((ChunkTaskPriorityQueueAccessor) self).unium$vanillaMaxTasks();
        return vanilla == TicketGovernor.VANILLA && UNIUM$THROTTLER.equals(this.name) ? TicketGovernor.slots : vanilla;
    }

    @Inject(method = "pop", at = @At("HEAD"))
    private void unium$nextTicket(CallbackInfoReturnable<?> cir) {
        if (space.yuna.boost.JobTiming.TRACE && UNIUM$THROTTLER.equals(this.name)) {
            TicketGovernor.traceInFlight = this.acquired.size();
            int waiting = 0;
            for (var q : this.taskQueue) waiting += q.size();
            TicketGovernor.traceWaiting = waiting;
            TicketGovernor.tracePops++;
        }
        if (UNIUM$THROTTLER.equals(this.name) && this.acquired.size() < TicketGovernor.slots) {
            PlayerFocus.ticketToFront(this.taskQueue, this.firstQueue);
        }
    }
}
