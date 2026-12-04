package space.yuna.boost;

import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

final class FlywheelPageBounds implements Opcodes {
    static final String MOD = "flywheel";
    static final String VERSION = "1.0.4";
    private static final String INSTANCER = "dev/engine_room/flywheel/backend/engine/indirect/IndirectInstancer";
    private static final String PAGE = INSTANCER + "$InstancePage";
    private static final String BITS = "dev/engine_room/flywheel/backend/util/AtomicBitSet";
    private static final String REFERENCE = "java/util/concurrent/atomic/AtomicReference";

    private FlywheelPageBounds() {
    }

    static boolean apply(ClassNode target) {
        if (!INSTANCER.equals(target.name)) return false;
        var update = target.methods.stream()
                .filter(method -> method.name.equals("parallelUpdate") && method.desc.equals("()V"))
                .findFirst().orElse(null);
        if (update == null || (update.access & ACC_STATIC) != 0 || !update.tryCatchBlocks.isEmpty()) return false;

        List<AbstractInsnNode> code = new ArrayList<>();
        for (AbstractInsnNode node : update.instructions) {
            if (node.getOpcode() >= 0) code.add(node);
        }
        if (!snapshotsPages(code)) return false;

        int merge = -1;
        for (int index = 0; index < code.size(); index++) {
            if (!call(code.get(index), PAGE, "takeFrom", "(L" + PAGE + ";)V")) continue;
            if (merge != -1) return false;
            merge = index;
        }
        int load = merge - 6;
        if (load < 12 || !variable(code.get(load), ALOAD, 1) || !variable(code.get(load + 1), ILOAD, 2)
                || code.get(load + 2).getOpcode() != AALOAD || !variable(code.get(load + 3), ALOAD, 1)
                || !variable(code.get(load + 4), ILOAD, 3) || code.get(load + 5).getOpcode() != AALOAD) return false;
        if (!call(code.get(load - 5), BITS, "nextSetBit", "(I)I")
                || !variable(code.get(load - 4), ISTORE, 3) || !variable(code.get(load - 3), ILOAD, 3)
                || !(code.get(load - 2) instanceof JumpInsnNode next) || next.getOpcode() != IFGE
                || firstOpcode(next.label) != code.get(load)
                || !(code.get(load - 1) instanceof JumpInsnNode stop) || stop.getOpcode() != GOTO
                || firstOpcode(stop.label) != code.get(code.size() - 1)
                || code.get(code.size() - 1).getOpcode() != RETURN) return false;

        // The bit set can refer to a page absent from the captured array.
        InsnList bounds = new InsnList();
        addBound(bounds, 2, stop.label);
        addBound(bounds, 3, stop.label);
        update.instructions.insertBefore(code.get(load), bounds);
        return true;
    }

    private static boolean snapshotsPages(List<AbstractInsnNode> code) {
        return code.size() > 18 && variable(code.get(0), ALOAD, 0)
                && code.get(1) instanceof FieldInsnNode field && field.getOpcode() == GETFIELD
                && field.owner.equals(INSTANCER) && field.name.equals("pages") && field.desc.equals("L" + REFERENCE + ";")
                && call(code.get(2), REFERENCE, "get", "()Ljava/lang/Object;")
                && code.get(3) instanceof TypeInsnNode cast && cast.getOpcode() == CHECKCAST
                && cast.desc.equals("[L" + PAGE + ";") && variable(code.get(4), ASTORE, 1);
    }

    private static AbstractInsnNode firstOpcode(LabelNode label) {
        AbstractInsnNode next = label;
        while (next != null && next.getOpcode() < 0) next = next.getNext();
        return next;
    }

    private static boolean call(AbstractInsnNode node, String owner, String name, String descriptor) {
        return node instanceof MethodInsnNode method && method.getOpcode() == INVOKEVIRTUAL
                && method.owner.equals(owner) && method.name.equals(name) && method.desc.equals(descriptor);
    }

    private static boolean variable(AbstractInsnNode node, int opcode, int slot) {
        return node instanceof VarInsnNode variable && variable.getOpcode() == opcode && variable.var == slot;
    }

    private static void addBound(InsnList instructions, int slot, LabelNode stop) {
        instructions.add(new VarInsnNode(ILOAD, slot));
        instructions.add(new VarInsnNode(ALOAD, 1));
        instructions.add(new InsnNode(ARRAYLENGTH));
        instructions.add(new JumpInsnNode(IF_ICMPGE, stop));
    }
}
