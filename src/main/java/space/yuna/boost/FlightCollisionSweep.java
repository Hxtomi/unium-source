package space.yuna.boost;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

public final class FlightCollisionSweep {
    private FlightCollisionSweep() {
    }

    public static Vec3 sweep(Entity entity, Vec3 movement, AABB box, Level level, List<VoxelShape> shapes, Entity mover) {
        if (entity == mover && entity instanceof ServerPlayer player && FlightZone.reading(player, level, FlightZone.Read.MOVE)) {
            return FlightZone.duringRead(player, FlightZone.Read.SWEEP,
                    () -> Entity.collideBoundingBox(player, movement, box, level, shapes));
        }
        return Entity.collideBoundingBox(entity, movement, box, level, shapes);
    }

    public static Iterable<VoxelShape> blockCollisions(Level level, Entity entity, AABB box) {
        if (entity instanceof ServerPlayer player && FlightZone.takeRead(player, level, FlightZone.Read.SWEEP)) {
            return FlightZone.movementCollisions(level.getBlockCollisions(entity, box), player, level);
        }
        return level.getBlockCollisions(entity, box);
    }

    /** Runs after other mixins, before Entity finishes transformation. */
    static final class Wiring {
        private static final String ENTITY = "net/minecraft/world/entity/Entity";
        private static final String LEVEL = "net/minecraft/world/level/Level";
        private static final String HELPER = "space/yuna/boost/FlightCollisionSweep";
        private static final String MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";
        private static final String ENTITY_ARG = "L" + ENTITY + ";";
        private static final String LEVEL_ARG = "L" + LEVEL + ";";
        private static final String VEC = "Lnet/minecraft/world/phys/Vec3;";
        private static final String BOX = "Lnet/minecraft/world/phys/AABB;";
        private static final String COLLIDE = "(" + VEC + ")" + VEC;
        private static final String SWEEP_ARGS = ENTITY_ARG + VEC + BOX + LEVEL_ARG + "Ljava/util/List;";
        private static final String SWEEP = "(" + SWEEP_ARGS + ")" + VEC;
        private static final String SHAPES_ARGS = ENTITY_ARG + BOX;
        private static final String SHAPES = "(" + SHAPES_ARGS + ")Ljava/lang/Iterable;";

        private Wiring() {
        }

        static boolean apply(ClassNode entity) {
            if (!entity.name.equals(ENTITY)) return false;
            boolean mapped = entity.methods.stream().anyMatch(method -> method.name.equals("collide") && method.desc.equals(COLLIDE));
            String outer = mapped ? "collide" : "m_20272_";
            String inner = mapped ? "collideBoundingBox" : "m_198894_";
            String read = mapped ? "getBlockCollisions" : "m_186434_";
            MethodNode movement = vanillaMethod(entity, outer, COLLIDE, false);
            MethodNode box = vanillaMethod(entity, inner, SWEEP, true);
            if (movement == null || box == null) return false;

            var sweeps = calls(movement, Opcodes.INVOKESTATIC, ENTITY, inner, SWEEP);
            var lookups = calls(box, Opcodes.INVOKEVIRTUAL, LEVEL, read, SHAPES);
            // Forge 1.20.1 call counts. Replacements keep their own collision path.
            if (sweeps.size() != 5 || lookups.size() != 1) return false;

            for (MethodInsnNode sweep : sweeps) {
                movement.instructions.insertBefore(sweep, new VarInsnNode(Opcodes.ALOAD, 0));
                movement.instructions.set(sweep, new MethodInsnNode(Opcodes.INVOKESTATIC, HELPER, "sweep",
                        "(" + SWEEP_ARGS + ENTITY_ARG + ")" + VEC, false));
            }
            movement.maxStack++;
            box.instructions.set(lookups.get(0), new MethodInsnNode(Opcodes.INVOKESTATIC, HELPER, "blockCollisions",
                    "(" + LEVEL_ARG + SHAPES_ARGS + ")Ljava/lang/Iterable;", false));
            return true;
        }

        private static MethodNode vanillaMethod(ClassNode entity, String name, String descriptor, boolean isStatic) {
            for (MethodNode method : entity.methods) {
                if (!method.name.equals(name) || !method.desc.equals(descriptor)
                        || ((method.access & Opcodes.ACC_STATIC) != 0) != isStatic) continue;
                return method.visibleAnnotations != null && method.visibleAnnotations.stream().anyMatch(a -> a.desc.equals(MERGED))
                        ? null : method;
            }
            return null;
        }

        private static List<MethodInsnNode> calls(MethodNode method, int opcode, String owner, String name, String descriptor) {
            List<MethodInsnNode> matches = new ArrayList<>();
            for (var instruction : method.instructions) {
                if (instruction instanceof MethodInsnNode call && call.getOpcode() == opcode && call.owner.equals(owner)
                        && call.name.equals(name) && call.desc.equals(descriptor)) matches.add(call);
            }
            return matches;
        }
    }
}
