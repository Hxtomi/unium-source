package space.yuna.boost;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FluidState;
import net.minecraftforge.fml.loading.FMLLoader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/* Lionfish API 3.0 can observe a FULL ticket before its fluid cell is available. */
public final class LionfishFluid {
    private LionfishFluid() {
    }

    public static FluidState fluidState(Level level, BlockPos pos, Entity entity) {
        if (FlightZone.reading(entity, level, FlightZone.Read.MOVE)) {
            return FlightZone.flightFluidState(level, pos, entity);
        }
        return level.getFluidState(pos);
    }

    /* Do not resolve game classes while Entity is being transformed. */
    static final class Wiring {
        private static final String ENTITY = "net/minecraft/world/entity/Entity";
        private static final String LEVEL = "net/minecraft/world/level/Level";
        private static final String FLUID = "net/minecraft/world/level/material/FluidState";
        private static final String POS = "net/minecraft/core/BlockPos";
        private static final String GET_FLUID = "(L" + POS + ";)L" + FLUID + ";";
        private static final String VECTOR = "Lnet/minecraft/world/phys/Vec3;";
        private static final String MIXIN = "com.github.L_Ender.lionfishapi.mixin.EntityMixin";

        private Wiring() {
        }

        static boolean apply(ClassNode entity) {
            if (!ENTITY.equals(entity.name) || !supportedVersion()) return false;

            MethodNode handler = null;
            for (MethodNode method : entity.methods) {
                if (!method.name.startsWith("localvar$") || !method.name.endsWith("$lionfishapi$fluidCollision")
                        || !method.desc.equals("(" + VECTOR + ")" + VECTOR)
                        || (method.access & Opcodes.ACC_STATIC) != 0 || !mergedByLionfish(method)) continue;
                if (handler != null) return false;
                handler = method;
            }
            if (handler == null) return false;

            MethodInsnNode read = null;
            for (AbstractInsnNode instruction : handler.instructions) {
                if (!invokes(instruction, Opcodes.INVOKEVIRTUAL, LEVEL, GET_FLUID, "getFluidState", "m_6425_")) continue;
                if (read != null) return false;
                read = (MethodInsnNode) instruction;
            }
            if (read == null || !isLoopProbe(read)) return false;

            handler.instructions.insertBefore(read, new VarInsnNode(Opcodes.ALOAD, 0));
            handler.instructions.set(read, new MethodInsnNode(Opcodes.INVOKESTATIC, "space/yuna/boost/LionfishFluid",
                    "fluidState", "(L" + LEVEL + ";L" + POS + ";L" + ENTITY + ";)L" + FLUID + ";", false));
            handler.maxStack++;
            return true;
        }

        private static boolean supportedVersion() {
            var mods = FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById("lionfishapi");
            return file != null && file.getMods().stream().anyMatch(mod ->
                    mod.getModId().equals("lionfishapi") && mod.getVersion().toString().equals("3.0"));
        }

        private static boolean mergedByLionfish(MethodNode method) {
            if (method.visibleAnnotations == null) return false;
            for (var annotation : method.visibleAnnotations) {
                if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;")
                        || annotation.values == null) continue;
                int index = annotation.values.indexOf("mixin");
                if (index >= 0 && index % 2 == 0 && index + 1 < annotation.values.size()
                        && MIXIN.equals(annotation.values.get(index + 1))) return true;
            }
            return false;
        }

        private static boolean isLoopProbe(MethodInsnNode read) {
            // In 3.0 the position is in slot 13 and the level is in slot 3.
            AbstractInsnNode pos = adjacent(read, false);
            AbstractInsnNode level = adjacent(pos, false);
            AbstractInsnNode prepared = adjacent(level, false);
            AbstractInsnNode stored = adjacent(read, true);
            AbstractInsnNode state = adjacent(stored, true);
            AbstractInsnNode empty = adjacent(state, true);
            AbstractInsnNode nonEmpty = adjacent(empty, true);
            AbstractInsnNode skip = adjacent(nonEmpty, true);
            return local(pos, Opcodes.ALOAD, 13) && local(level, Opcodes.ALOAD, 3)
                    && local(prepared, Opcodes.ASTORE, 13)
                    && invokes(adjacent(prepared, false), Opcodes.INVOKESTATIC, POS,
                            "(DDD)L" + POS + ";", "containing", "m_274561_")
                    && local(stored, Opcodes.ASTORE, 14) && local(state, Opcodes.ALOAD, 14)
                    && invokes(empty, Opcodes.INVOKEVIRTUAL, FLUID, "()Z", "isEmpty", "m_76178_")
                    && nonEmpty instanceof JumpInsnNode branch && branch.getOpcode() == Opcodes.IFEQ
                    && skip instanceof JumpInsnNode jump && jump.getOpcode() == Opcodes.GOTO
                    && adjacent(branch.label, true) == adjacent(jump, true)
                    && adjacent(jump.label, true) instanceof IincInsnNode increment
                    && increment.var == 10 && increment.incr == 1;
        }

        private static boolean local(AbstractInsnNode instruction, int opcode, int slot) {
            return instruction instanceof VarInsnNode var && var.getOpcode() == opcode && var.var == slot;
        }

        private static boolean invokes(AbstractInsnNode instruction, int opcode, String owner, String desc,
                                       String official, String srg) {
            return instruction instanceof MethodInsnNode call && call.getOpcode() == opcode
                    && call.owner.equals(owner) && call.desc.equals(desc) && (call.name.equals(official) || call.name.equals(srg));
        }

        private static AbstractInsnNode adjacent(AbstractInsnNode instruction, boolean forward) {
            AbstractInsnNode next = instruction;
            do {
                if (next == null) return null;
                next = forward ? next.getNext() : next.getPrevious();
            } while (next != null && next.getOpcode() < 0);
            return next;
        }
    }
}
