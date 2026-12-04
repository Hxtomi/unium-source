package space.yuna.boost;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.injection.InjectionPoint;
import org.spongepowered.asm.mixin.injection.struct.InjectionPointData;

public final class UniumMixinPlugin implements IMixinConfigPlugin {
    static {
        LegacyNames.properties(); // Feature classes must see property aliases at initialization.
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final String GENERATOR = "net.minecraft.world.level.chunk.ChunkGenerator";
    /** BCLib resets this seed counter per applyBiomeDecoration call. */
    private static final Map<String, String> SCRATCH = Map.of("bclib_featureIteratorSeed", "I");
    private static final String HOLDER = "space/yuna/boost/FeatureScratch";
    /** Avoid loading NmtmsGuard and game classes during transformation. */
    private static final String NMTMS = "ash_of_sin_no_more_too_many_structures";

    @Override
    public void onLoad(String mixinPackage) {
        Companion.settleClash();
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!Companion.applies(mixinClassName)) return false;
        if (mixinClassName.endsWith(".FlywheelPageBoundsMixin")) {
            if ("false".equals(System.getProperty("unium.flywheelPageBounds"))) return false;
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById(FlywheelPageBounds.MOD);
            return file != null && file.getMods().stream().anyMatch(mod -> mod.getModId().equals(FlywheelPageBounds.MOD)
                    && mod.getVersion().toString().equals(FlywheelPageBounds.VERSION));
        }
        if (mixinClassName.endsWith(".XenonInitialBuildMixin")) {
            if ("false".equals(System.getProperty("unium.xenonInitialBuildFirst"))) return false;
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById("xenon");
            return file != null && file.getMods().stream().anyMatch(mod ->
                    mod.getModId().equals("xenon") && mod.getVersion().toString().equals("0.3.31"));
        }
        if (mixinClassName.endsWith(".ChunkMapFeatureDispatchMixin")) {
            return Boolean.getBoolean("unium.logWaits") && Boolean.getBoolean("unium.waitFeatureDispatch");
        }
        // StructBlend owns this redirect; the missing hook keeps starts serial in Wiring.

        if (mixinClassName.equals("space.yuna.boost.mixin.ChunkGeneratorMixin")
                && net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("structblend") != null) {
            LOGGER.info("Unium: leaving the structure generation hook to StructBlend");
            return false;
        }
        if (mixinClassName.endsWith(".WroughtnautColumnsMixin")) {
            if (!Boolean.getBoolean("unium.wroughtColumnReuse") || Companion.c2mePresent()) return false;
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById("mowziesmobs");
            return file != null && file.getMods().stream().anyMatch(mod ->
                    mod.getModId().equals("mowziesmobs") && mod.getVersion().toString().equals("1.8.2"));
        }
        if (mixinClassName.endsWith(".StructureTemplateCacheMixin")) {
            if (!Boolean.getBoolean("unium.templateCacheHits")) return false;
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById("modernfix");
            return file != null && file.getMods().stream().anyMatch(mod ->
                    mod.getModId().equals("modernfix") && mod.getVersion().toString().equals("5.27.51+mc1.20.1"));
        }
        if (mixinClassName.endsWith(".NmtmsStructureGuardMixin") || mixinClassName.endsWith(".NmtmsDataMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById(NMTMS) != null;
        if (mixinClassName.endsWith(".FarsightPreviewMixin") || mixinClassName.endsWith(".FarsightEventsMixin")
                || mixinClassName.endsWith(".FarsightDiskPreviewMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("farsight_view") != null;
        if (mixinClassName.endsWith(".XaeroMapPreviewMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("xaeroworldmap") != null;
        if (mixinClassName.endsWith(".JourneyMapPreviewMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("journeymap") != null;
        if (mixinClassName.endsWith(".FtbChunksPreviewMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("ftbchunks") != null;
        if (mixinClassName.endsWith(".BobbyPreviewMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("bobby") != null;
        if (mixinClassName.endsWith(".BalmConfigMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("balm") != null;
        if (mixinClassName.equals("space.yuna.boost.mixin.FlightAetherReduxMixin")
                || mixinClassName.equals("space.yuna.boost.mixin.FlightAetherReduxClientMixin")) {
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById("aether_redux");
            return file != null && file.getMods().stream().anyMatch(mod ->
                    mod.getModId().equals("aether_redux") && mod.getVersion().toString().equals("2.0.19"));
        }
        if (mixinClassName.equals("space.yuna.boost.mixin.FlightQuarkLaddersMixin")) {
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById("quark");
            return file != null && file.getMods().stream().anyMatch(mod ->
                    mod.getModId().equals("quark") && mod.getVersion().toString().equals("4.0-462"));
        }
        if (mixinClassName.endsWith(".ZetaEventBusMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("zeta") != null;
        if (mixinClassName.endsWith(".IntegratedApiPieceCountsMixin"))
            return net.minecraftforge.fml.loading.FMLLoader.getLoadingModList().getModFileById("integrated_api") != null;
        if (mixinClassName.endsWith(".MoogsPieceCountsMixin")) {
            if ("false".equals(System.getProperty("unium.moogsPieceCounts"))) return false;
            var mods = net.minecraftforge.fml.loading.FMLLoader.getLoadingModList();
            var file = mods == null ? null : mods.getModFileById(MoogsPieceCounts.MOD);
            return file != null && file.getMods().stream().anyMatch(mod -> mod.getModId().equals(MoogsPieceCounts.MOD)
                    && mod.getVersion().toString().equals(MoogsPieceCounts.VERSION));
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    public static boolean hasFarsightPreviewGuards(String cache, String diskManager) {
        return Wiring.hasTargetCalls(diskManager, "skipPreviewDiskWrite")
                && (!cache.equals("com.farsight.FarsightClientChunkManager")
                    || Wiring.hasTargetCalls(cache, "forgetPreviewNow"));
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (mixinClassName.endsWith(".MoogsPieceCountsMixin") && MoogsPieceCounts.protect(targetClass)) {
            LOGGER.info("Unium: synchronized Moog's shared structure piece counts");
        }
        if (mixinClassName.endsWith(".FlywheelPageBoundsMixin") && FlywheelPageBounds.apply(targetClass)) {
            LOGGER.info("Unium: bounded Flywheel 1.0.4 indirect page compaction");
        }
        if (mixinClassName.endsWith(".XenonInitialBuildMixin") && XenonInitialBuild.apply(targetClass)) {
            LOGGER.info("Unium: Xenon 0.3.31 alternates first-mesh priority during fast creative flight");
        }
        if (mixinClassName.endsWith(".FlightNoWaitMixin") && FlightCollisionSweep.Wiring.apply(targetClass)) {
            LOGGER.info("Unium: vanilla movement sweeps use ready terrain during creative flight");
        }
        if (mixinClassName.endsWith(".FlightNoWaitMixin") && ForgeryLanding.Wiring.apply(targetClass)) {
            LOGGER.info("Unium: Forgery's landing checks use ready terrain during creative flight");
        }
        if (mixinClassName.equals("space.yuna.boost.mixin.FlightNoWaitMixin") && LionfishFluid.Wiring.apply(targetClass)) {
            LOGGER.info("Unium: Lionfish API 3.0 fluid collision uses ready terrain during flight movement");
        }
        if (mixinClassName.equals("space.yuna.boost.mixin.FlightMovementStatisticsMixin")
                && MiscTweaksFlight.Wiring.apply(targetClass)) {
            LOGGER.info("Unium: MiscTweaks 1.1.4 skips liquid checks during creative flight without elytra flight");
        }
        // Optional injections can merge handlers without adding calls.
        for (MethodNode m : targetClass.methods)
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext())
                if (insn instanceof MethodInsnNode call) {
                    int i = call.name.lastIndexOf("unium$");
                    if (i >= 0) {
                        String hook = call.name.substring(i + "unium$".length());
                        Wiring.CALLED.add(hook);
                        if (call.owner.equals(targetClass.name)) Wiring.recordTargetCall(targetClassName, hook);
                    }
                }
        if (mixinClassName.endsWith(".LostCitiesTodoMixin")) {

            for (MethodNode m : targetClass.methods)
                for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; insn = insn.getNext())
                    if (insn instanceof MethodInsnNode call && call.name.contains("unium$loadedOnly")) MixinFacts.lostCitiesGuarded = true;
            return;
        }
        if (!GENERATOR.equals(targetClassName) || "false".equals(System.getProperty("unium.asyncFeatures"))) return;
        int n = 0;
        for (MethodNode m : targetClass.methods) {
            for (AbstractInsnNode insn = m.instructions.getFirst(); insn != null; ) {
                AbstractInsnNode next = insn.getNext();
                if (insn instanceof FieldInsnNode f && f.owner.equals(targetClass.name) && f.desc.equals(SCRATCH.get(f.name))) {
                    if (f.getOpcode() == Opcodes.GETFIELD) {
                        m.instructions.set(f, new MethodInsnNode(Opcodes.INVOKESTATIC, HOLDER, "getInt", "(Ljava/lang/Object;)I", false));
                        FeatureScratch.REWRITTEN.add(f.name);
                        n++;
                    } else if (f.getOpcode() == Opcodes.PUTFIELD) {
                        m.instructions.set(f, new MethodInsnNode(Opcodes.INVOKESTATIC, HOLDER, "setInt", "(Ljava/lang/Object;I)V", false));
                        FeatureScratch.REWRITTEN.add(f.name);
                        n++;
                    }
                }
                insn = next;
            }
        }
        if (n > 0) LOGGER.info("Unium: moved {} accesses of {} to thread-local scratch", n, FeatureScratch.REWRITTEN);
    }
    /** Aether Redux 2.0.19 checks isLoaded before returning for airborne entities. */
    public static final class AetherBeforeTerrain extends InjectionPoint {
        private static final String EVENT = "net/minecraftforge/event/entity/living/LivingEvent$LivingTickEvent";
        private static final String LIVING = "net/minecraft/world/entity/LivingEntity";
        private static final String LEVEL = "net/minecraft/world/level/Level";
        private static final String POS = "Lnet/minecraft/core/BlockPos;";

        public AetherBeforeTerrain(InjectionPointData data) {
            super(data);
        }

        @Override
        public boolean find(String desc, InsnList instructions, java.util.Collection<AbstractInsnNode> matches) {
            var code = java.util.Arrays.stream(instructions.toArray()).filter(node -> node.getOpcode() >= 0).toList();
            if (code.size() < 20
                    || !field(code.get(3), "net/zepalesque/redux/config/enums/QuicksoilSetting", "highlands")
                    || !(code.get(4) instanceof JumpInsnNode config) || config.getOpcode() != Opcodes.IF_ACMPNE
                    || !local(code.get(5), Opcodes.ALOAD, 0)
                    || !call(code.get(6), EVENT, "getEntity", "()L" + LIVING + ";")
                    || !local(code.get(7), Opcodes.ASTORE, 1)
                    || !local(code.get(8), Opcodes.ALOAD, 1)
                    || !call(code.get(9), LIVING, "m_9236_", "()L" + LEVEL + ";")
                    || !local(code.get(10), Opcodes.ALOAD, 1)
                    || !call(code.get(11), LIVING, "m_20099_", "()" + POS)
                    || !call(code.get(12), LEVEL, "m_46749_", "(" + POS + ")Z")
                    || !branchTo(code.get(13), code.get(15)) || code.get(14).getOpcode() != Opcodes.RETURN
                    || !local(code.get(15), Opcodes.ALOAD, 1)
                    || !call(code.get(16), LIVING, "m_20096_", "()Z")
                    || !branchTo(code.get(17), code.get(19)) || code.get(18).getOpcode() != Opcodes.RETURN
                    || nextCode(config.label) != code.get(code.size() - 1)
                    || code.get(code.size() - 1).getOpcode() != Opcodes.RETURN) return false;
            return matches.add(code.get(8));
        }

        private static boolean field(AbstractInsnNode node, String owner, String name) {
            return node instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                    && field.owner.equals(owner) && field.name.equals(name) && field.desc.equals("L" + owner + ";");
        }

        private static boolean local(AbstractInsnNode node, int opcode, int slot) {
            return node instanceof VarInsnNode var && var.getOpcode() == opcode && var.var == slot;
        }

        private static boolean call(AbstractInsnNode node, String owner, String name, String desc) {
            return node instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                    && call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(desc);
        }

        private static boolean branchTo(AbstractInsnNode node, AbstractInsnNode destination) {
            return node instanceof JumpInsnNode branch && branch.getOpcode() == Opcodes.IFNE
                    && nextCode(branch.label) == destination;
        }

        private static AbstractInsnNode nextCode(AbstractInsnNode node) {
            do {
                node = node.getNext();
            } while (node != null && node.getOpcode() < 0);
            return node;
        }
    }

}
