package space.yuna.boost;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

public final class ForgeryLanding {
    private ForgeryLanding() {
    }

    public static BlockState blockState(Level level, BlockPos pos, Entity entity) {
        return FlightZone.movementBlockState(level, pos, entity, FlightZone.Read.MOVE);
    }

    public static Iterable<VoxelShape> blockCollisions(Level level, Entity entity, AABB box) {
        Iterable<VoxelShape> shapes = level.getBlockCollisions(entity, box);
        if (entity instanceof ServerPlayer player && FlightZone.reading(player, level, FlightZone.Read.MOVE)) {
            return FlightZone.movementCollisions(shapes, player, level);
        }
        return shapes;
    }

    /** Avoid loading game classes while Entity is being transformed. */
    static final class Wiring {
        private static final String LEVEL = "net/minecraft/world/level/Level";
        private static final String OWNER = "space/yuna/boost/ForgeryLanding";
        private static final String LANDING_MIXIN =
                "com.unascribed.fabrication.mixin.d_minor_mechanics.collision_based_landing_pos.MixinEntity";
        private static final String CALLBACK = "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V";
        private static final String BLOCK_READ =
                "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;";
        private static final String BLOCK_SHAPES =
                "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/lang/Iterable;";

        private Wiring() {
        }

        static boolean apply(ClassNode entity) {
            for (MethodNode method : entity.methods) {
                if (!method.name.endsWith("$fabrication$getLandingPos") || !method.desc.equals(CALLBACK)
                        || (method.access & Opcodes.ACC_STATIC) != 0
                        || !mergedByForgery(method.visibleAnnotations)) continue;

                MethodInsnNode block = null, shapes = null;
                for (var instruction : method.instructions) {
                    if (!(instruction instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL
                            || !call.owner.equals(LEVEL)) continue;
                    if (call.desc.equals(BLOCK_READ) && (call.name.equals("getBlockState") || call.name.equals("m_8055_"))) {
                        if (block != null) return false;
                        block = call;
                    }
                    if (call.desc.equals(BLOCK_SHAPES)
                            && (call.name.equals("getBlockCollisions") || call.name.equals("m_186434_"))) {
                        if (shapes != null) return false;
                        shapes = call;
                    }
                }
                if (block == null || shapes == null) return false;
                method.instructions.insertBefore(block, new VarInsnNode(Opcodes.ALOAD, 0));
                method.instructions.set(block, new MethodInsnNode(Opcodes.INVOKESTATIC, OWNER, "blockState",
                        "(L" + LEVEL + ";Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/Entity;)"
                                + "Lnet/minecraft/world/level/block/state/BlockState;", false));
                method.instructions.set(shapes, new MethodInsnNode(Opcodes.INVOKESTATIC, OWNER, "blockCollisions",
                        "(L" + LEVEL + ";" + BLOCK_SHAPES.substring(1), false));
                method.maxStack++;
                return true;
            }
            return false;
        }

        private static boolean mergedByForgery(List<AnnotationNode> annotations) {
            if (annotations == null) return false;
            for (AnnotationNode annotation : annotations) {
                if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;")
                        || annotation.values == null) continue;
                for (int i = 0; i < annotation.values.size(); i += 2) {
                    if ("mixin".equals(annotation.values.get(i)) && LANDING_MIXIN.equals(annotation.values.get(i + 1))) {
                        return true;
                    }
                }
            }
            return false;
        }
    }
}
