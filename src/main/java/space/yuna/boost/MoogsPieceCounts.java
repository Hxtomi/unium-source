package space.yuna.boost;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Piece-count state is shared across structure namespaces. */
final class MoogsPieceCounts implements Opcodes {
    static final String MOD = "moogs_structures";
    static final String VERSION = "1.1.0-1.20-1.20.4";
    private static final String MANAGER =
            "com/finndog/moogs_structures/misc/structurepiececounter/StructurePieceCountsManager";
    private static final String LOCATION = "Lnet/minecraft/resources/ResourceLocation;";
    private static final String MAP = "Ljava/util/Map;";
    private static final String DEFINITIONS = "StructureToPieceCountsObjs";
    private static final String REQUIRED = "cachedRequirePiecesMap";
    private static final String PUBLISH = "unium$replaceMoogsDefinitions";
    private static final Set<String> SHARED_FIELDS = Set.of(DEFINITIONS, REQUIRED, "cachedMaxCountPiecesMap");
    private static final Map<String, String> METHODS = Map.of(
            "apply", "(" + MAP + "Lnet/minecraft/server/packs/resources/ResourceManager;"
                    + "Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            "parseAndAddCountsJSONObj", "(" + LOCATION + "Ljava/util/List;)V",
            "getRequirePieces", "(" + LOCATION + ")" + MAP,
            "getMaximumCountForPieces", "(" + LOCATION + ")" + MAP);

    private MoogsPieceCounts() {
    }

    static boolean protect(ClassNode target) {
        if (!MANAGER.equals(target.name)) return false;
        long fields = target.fields.stream().filter(field -> SHARED_FIELDS.contains(field.name)
                && MAP.equals(field.desc) && (field.access & (ACC_PRIVATE | ACC_STATIC)) == ACC_PRIVATE).count();
        if (fields != SHARED_FIELDS.size()) return false;

        MethodNode apply = null;
        var guarded = new ArrayList<MethodNode>(3);
        int invalid = ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE | ACC_BRIDGE;
        for (MethodNode method : target.methods) {
            if (method.name.equals(PUBLISH)) return false;
            if (method.desc.equals(METHODS.get(method.name))) {
                if ((method.access & invalid) != 0) return false;
                if (method.name.equals("apply")) apply = method;
                else guarded.add(method);
            } else if (!method.name.equals("<init>") && !isParseCallback(method)) {
                for (var instruction : method.instructions) {
                    if (instruction instanceof FieldInsnNode access && MANAGER.equals(access.owner)
                            && SHARED_FIELDS.contains(access.name)) return false;
                }
            }
        }
        if (guarded.size() != 3 || apply == null || !apply.tryCatchBlocks.isEmpty()) return false;

        List<AbstractInsnNode> code = Arrays.stream(apply.instructions.toArray())
                .filter(instruction -> instruction.getOpcode() >= 0).toList();
        int[] expected = {NEW, DUP, INVOKESPECIAL, ASTORE, ALOAD, ALOAD, ALOAD, INVOKEDYNAMIC, INVOKEINTERFACE,
                ALOAD, ALOAD, PUTFIELD, ALOAD, GETFIELD, INVOKEINTERFACE, ALOAD, INVOKESTATIC, RETURN};
        if (code.size() != expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if (code.get(i).getOpcode() != expected[i]) return false;
        }

        FieldInsnNode definitions = (FieldInsnNode) code.get(11);
        FieldInsnNode required = (FieldInsnNode) code.get(13);
        MethodInsnNode clear = (MethodInsnNode) code.get(14);
        if (((VarInsnNode) code.get(9)).var != 0 || ((VarInsnNode) code.get(10)).var != 4
                || ((VarInsnNode) code.get(12)).var != 0 || !field(definitions, DEFINITIONS) || !field(required, REQUIRED)
                || !clear.owner.equals("java/util/Map") || !clear.name.equals("clear") || !clear.desc.equals("()V")) return false;

        // Publish definitions and invalidate REQUIRED together; resource loading stays outside the monitor.
        MethodNode publish = new MethodNode(ASM9, ACC_PRIVATE | ACC_SYNTHETIC | ACC_SYNCHRONIZED, PUBLISH,
                "(" + MAP + ")V", null, null);
        publish.instructions.add(new VarInsnNode(ALOAD, 0));
        publish.instructions.add(new VarInsnNode(ALOAD, 1));
        publish.instructions.add(new FieldInsnNode(PUTFIELD, MANAGER, DEFINITIONS, MAP));
        publish.instructions.add(new VarInsnNode(ALOAD, 0));
        publish.instructions.add(new FieldInsnNode(GETFIELD, MANAGER, REQUIRED, MAP));
        publish.instructions.add(new MethodInsnNode(INVOKEINTERFACE, "java/util/Map", "clear", "()V", true));
        publish.instructions.add(new InsnNode(RETURN));
        publish.maxLocals = 2;
        publish.maxStack = 2;
        apply.instructions.insertBefore(definitions, new MethodInsnNode(INVOKESPECIAL, MANAGER, PUBLISH, publish.desc, false));
        for (int i = 11; i <= 14; i++) apply.instructions.remove(code.get(i));
        target.methods.add(publish);
        for (MethodNode method : guarded) method.access |= ACC_SYNCHRONIZED;
        return true;
    }

    private static boolean field(FieldInsnNode field, String name) {
        return MANAGER.equals(field.owner) && name.equals(field.name) && MAP.equals(field.desc);
    }

    private static boolean isParseCallback(MethodNode method) {
        // Invoked synchronously by List.forEach inside parseAndAddCountsJSONObj.
        return method.name.equals("lambda$parseAndAddCountsJSONObj$2")
                && method.desc.equals("(" + LOCATION + "Lcom/google/gson/JsonElement;)V")
                && (method.access & ACC_PRIVATE) != 0;
    }
}
