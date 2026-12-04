package space.yuna.boost.mixin;

import net.minecraft.server.TickTask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TickTask.class)
public interface TickTaskAccessor {
    @Accessor("runnable")
    Runnable unium$runnable();
}
