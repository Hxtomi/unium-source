package space.yuna.boost.mixin;

import java.util.function.Function;
import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ChunkTaskPriorityQueueSorter.Message.class)
public interface SorterMessageAccessor {
    @Accessor("task")
    Function<?, ?> unium$task();
}
