package space.yuna.boost;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

final class XenonInitialBuild {
    private static final String BASE = "me/jellysquid/mods/sodium/client/render/chunk/";
    private static final String UPDATE_TYPE = BASE + "ChunkUpdateType";
    private static final String COLLECTOR = BASE + "compile/executor/ChunkJobCollector";
    private static final String CLIENT = "space/yuna/boost/client/ClientSide";
    private static final String TURN = "unium$xenonBuildTurn";

    private XenonInitialBuild() {
    }

    static boolean apply(ClassNode target) {
        if (!target.name.equals(BASE + "RenderSectionManager")
                || target.fields.stream().anyMatch(field -> field.name.equals(TURN))) return false;
        for (var method : target.methods) {
            if (!method.name.equals("updateChunks") || !method.desc.equals("(Z)V")) continue;
            FieldInsnNode rebuild = null;
            FieldInsnNode initial = null;
            for (AbstractInsnNode insn : method.instructions) {
                if (!(insn instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.GETSTATIC
                        || !field.owner.equals(UPDATE_TYPE) || !field.desc.equals("L" + UPDATE_TYPE + ";")) continue;
                if (!field.name.equals("REBUILD") && !field.name.equals("INITIAL_BUILD")) continue;
                AbstractInsnNode next = insn.getNext();
                while (next != null && next.getOpcode() < 0) next = next.getNext();
                if (!(next instanceof MethodInsnNode call) || !call.owner.equals(target.name)
                        || !call.name.equals("submitRebuildTasks") || !call.desc.equals("(L" + COLLECTOR + ";L" + UPDATE_TYPE + ";)V")) {
                    return false;
                }
                if (field.name.equals("REBUILD")) {
                    if (rebuild != null || initial != null) return false;
                    rebuild = field;
                } else {
                    if (initial != null || rebuild == null) return false;
                    initial = field;
                }
            }
            if (rebuild == null || initial == null) return false;
            target.fields.add(new FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC, TURN, "I", null, null));
            InsnList advance = new InsnList();
            advance.add(new VarInsnNode(Opcodes.ALOAD, 0));
            advance.add(new InsnNode(Opcodes.DUP));
            advance.add(new FieldInsnNode(Opcodes.GETFIELD, target.name, TURN, "I"));
            advance.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CLIENT, "nextXenonBuildTurn", "(I)I", false));
            advance.add(new FieldInsnNode(Opcodes.PUTFIELD, target.name, TURN, "I"));
            method.instructions.insert(advance);
            method.instructions.insert(rebuild, select(target.name, "INITIAL_BUILD"));
            method.instructions.insert(initial, select(target.name, "REBUILD"));
            method.maxStack = Math.max(method.maxStack, 5);
            return true;
        }
        return false;
    }

    private static InsnList select(String owner, String alternate) {
        InsnList select = new InsnList();
        select.add(new FieldInsnNode(Opcodes.GETSTATIC, UPDATE_TYPE, alternate, "L" + UPDATE_TYPE + ";"));
        select.add(new VarInsnNode(Opcodes.ALOAD, 0));
        select.add(new FieldInsnNode(Opcodes.GETFIELD, owner, TURN, "I"));
        select.add(new MethodInsnNode(Opcodes.INVOKESTATIC, CLIENT, "xenonBuildKind",
                "(Ljava/lang/Object;Ljava/lang/Object;I)Ljava/lang/Object;", false));
        select.add(new TypeInsnNode(Opcodes.CHECKCAST, UPDATE_TYPE));
        return select;
    }
}
