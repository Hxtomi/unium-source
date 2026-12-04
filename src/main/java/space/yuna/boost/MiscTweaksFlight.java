package space.yuna.boost;

import java.util.Arrays;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.fml.loading.FMLLoader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Creative abilities flight has no elytra flight for the liquid check to cancel. */
public final class MiscTweaksFlight {
    private MiscTweaksFlight() {
    }

    public static boolean skipLiquidCheck(Player entity) {
        return entity instanceof ServerPlayer player && player.isCreative() && !player.isSpectator()
                && FlightZone.qualifies(player, player.getX(), player.getY(), player.getZ())
                && !player.isFallFlying();
    }

    static final class Wiring implements Opcodes {
        private static final String PLAYER = "net/minecraft/world/entity/player/Player";
        private static final String MIXIN = "me.pajic.misctweaks.mixin.PlayerMixin";
        private static final String CALLBACK = "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V";
        private static final String SLOT = "net/minecraft/world/entity/EquipmentSlot";
        private static final String STACK = "net/minecraft/world/item/ItemStack";
        private static final int[] HANDLER_OPS = {
                GETSTATIC, IFEQ, ALOAD, INVOKEVIRTUAL, IFNE, ALOAD, INVOKEVIRTUAL, IFEQ,
                ALOAD, INVOKEVIRTUAL, IFEQ, ALOAD, GETSTATIC, INVOKEVIRTUAL, INVOKEVIRTUAL, INSTANCEOF,
                IFEQ, ALOAD, INVOKEVIRTUAL, ALOAD, ICONST_1, INVOKEVIRTUAL, RETURN
        };

        private Wiring() {
        }

        static boolean apply(ClassNode player) {
            if (!PLAYER.equals(player.name) || !supportedVersion()) return false;

            MethodNode handler = null;
            for (MethodNode method : player.methods) {
                if (!method.name.startsWith("handler$") || !method.name.endsWith("$misctweaks$cancelElytraFlyingInLiquid")
                        || !method.desc.equals(CALLBACK) || (method.access & ACC_STATIC) != 0 || !mergedByMiscTweaks(method)) continue;
                if (handler != null) return false;
                handler = method;
            }
            if (handler == null || !handler.tryCatchBlocks.isEmpty()) return false;

            var code = Arrays.stream(handler.instructions.toArray()).filter(insn -> insn.getOpcode() >= 0).toList();
            if (code.size() != HANDLER_OPS.length) return false;
            for (int i = 0; i < HANDLER_OPS.length; i++) {
                if (code.get(i).getOpcode() != HANDLER_OPS[i]) return false;
            }
            for (int i : new int[] {2, 5, 8, 11, 17, 19}) {
                if (!(code.get(i) instanceof VarInsnNode self) || self.var != 0) return false;
            }

            var configBranch = (JumpInsnNode) code.get(1);
            var done = code.get(22);
            if (!field(code.get(0), "me/pajic/misctweaks/config/ModServerConfig", "elytraSwimTweak", "Z")
                    || !call(code.get(3), PLAYER, "isInWaterOrBubble", "m_20072_", "()Z")
                    || nextCode(((JumpInsnNode) code.get(4)).label) != code.get(8)
                    || !call(code.get(6), PLAYER, "isInLava", "m_20077_", "()Z")
                    || !call(code.get(9), PLAYER, "isFallFlying", "m_21255_", "()Z")
                    || !field(code.get(12), SLOT, "CHEST", "L" + SLOT + ";")
                    || !call(code.get(13), PLAYER, "getItemBySlot", "m_6844_", "(L" + SLOT + ";)L" + STACK + ";")
                    || !call(code.get(14), STACK, "getItem", "m_41720_", "()Lnet/minecraft/world/item/Item;")
                    || !((TypeInsnNode) code.get(15)).desc.equals("net/minecraft/world/item/ElytraItem")
                    || !call(code.get(18), PLAYER, "stopFallFlying", "m_36321_", "()V")
                    || !call(code.get(21), PLAYER, "setSwimming", "m_20282_", "(Z)V")
                    || nextCode(configBranch.label) != done || nextCode(((JumpInsnNode) code.get(7)).label) != done
                    || nextCode(((JumpInsnNode) code.get(10)).label) != done
                    || nextCode(((JumpInsnNode) code.get(16)).label) != done) return false;

            // Reuse the existing framed exit after the config check.
            InsnList guard = new InsnList();
            guard.add(new VarInsnNode(ALOAD, 0));
            guard.add(new MethodInsnNode(INVOKESTATIC, "space/yuna/boost/MiscTweaksFlight", "skipLiquidCheck",
                    "(L" + PLAYER + ";)Z", false));
            guard.add(new JumpInsnNode(IFNE, configBranch.label));
            handler.instructions.insertBefore(code.get(2), guard);
            return true;
        }

        private static boolean supportedVersion() {
            var mods = FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById("misctweaks");
            return file != null && file.getMods().stream().anyMatch(mod ->
                    mod.getModId().equals("misctweaks") && mod.getVersion().toString().equals("1.1.4"));
        }

        private static boolean mergedByMiscTweaks(MethodNode method) {
            if (method.visibleAnnotations == null) return false;
            for (var annotation : method.visibleAnnotations) {
                if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;")
                        || annotation.values == null) continue;
                for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
                    if ("mixin".equals(annotation.values.get(i)) && MIXIN.equals(annotation.values.get(i + 1))) return true;
                }
            }
            return false;
        }

        private static boolean call(AbstractInsnNode instruction, String owner, String official, String srg, String desc) {
            return instruction instanceof MethodInsnNode call && call.owner.equals(owner) && call.desc.equals(desc)
                    && (call.name.equals(official) || call.name.equals(srg));
        }

        private static boolean field(AbstractInsnNode instruction, String owner, String name, String desc) {
            return instruction instanceof FieldInsnNode field && field.owner.equals(owner)
                    && field.name.equals(name) && field.desc.equals(desc);
        }

        private static AbstractInsnNode nextCode(AbstractInsnNode label) {
            AbstractInsnNode next = label.getNext();
            while (next != null && next.getOpcode() < 0) next = next.getNext();
            return next;
        }
    }
}
