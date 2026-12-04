package space.yuna.boost.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

@Pseudo
@Mixin(targets = "com.finndog.moogs_structures.misc.structurepiececounter.StructurePieceCountsManager", remap = false)
public abstract class MoogsPieceCountsMixin {
}
