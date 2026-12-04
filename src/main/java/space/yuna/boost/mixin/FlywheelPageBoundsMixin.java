package space.yuna.boost.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.backend.engine.indirect.IndirectInstancer", remap = false)
public abstract class FlywheelPageBoundsMixin {
}
