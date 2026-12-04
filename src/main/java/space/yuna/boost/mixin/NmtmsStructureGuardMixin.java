package space.yuna.boost.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.StructureAccess;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import space.yuna.boost.NmtmsGuard;

// Run as the outer wrapper around the mod's full check and record.
@Mixin(value = ChunkGenerator.class, priority = 3000)
public abstract class NmtmsStructureGuardMixin {
    @WrapOperation(method = "m_223104_", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lnet/minecraft/world/level/StructureManager;m_220516_(Lnet/minecraft/core/SectionPos;Lnet/minecraft/world/level/levelgen/structure/Structure;Lnet/minecraft/world/level/levelgen/structure/StructureStart;Lnet/minecraft/world/level/chunk/StructureAccess;)V"))
    private void unium$guardStructureStart(StructureManager manager, SectionPos section, Structure structure, StructureStart start, StructureAccess access, Operation<Void> original) {
        if (!NmtmsGuard.active) {
            original.call(manager, section, structure, start, access);
            return;
        }
        NmtmsGuard.lock();
        try {
            original.call(manager, section, structure, start, access);
        } finally {
            NmtmsGuard.unlock();
        }
    }
}
