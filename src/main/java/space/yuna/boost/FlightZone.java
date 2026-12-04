package space.yuna.boost;

import com.google.common.base.Predicates;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.injection.InjectionPoint;
import org.spongepowered.asm.mixin.injection.points.BeforeInvoke;
import org.spongepowered.asm.mixin.injection.struct.InjectionPointData;
import space.yuna.boost.mixin.ChunkMapAccessor;

public final class FlightZone {
    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.flightNoWait"));
    public static final LongAdder skipped = new LongAdder(), heldForHeap = new LongAdder();
    public static final LongAdder skippedCollisions = new LongAdder(), skippedMoveReads = new LongAdder(), skippedClimbReads = new LongAdder();
    private static final LongAdder skippedFluidReads = new LongAdder();
    // Sustained heap pressure restores blocking movement.
    static final long HELD_AFTER_NANOS = 10_000_000_000L;
    private static boolean held;
    private static long fullSince;
    private static final ThreadLocal<PositionUpdate> POSITION_UPDATE = new ThreadLocal<>();
    private static final ThreadLocal<ReadScope> READ_SCOPE = new ThreadLocal<>();
    private static final ThreadLocal<WaterScan> WATER_SCAN = new ThreadLocal<>();

    public enum Read {
        MOVE, SWEEP, VALIDATION, CONTACT, STATISTICS, FALL
    }

    public interface MovementCollisionIterator {
        void unium$allowMovementLookup(ServerPlayer player, Level level);
    }

    private record PositionUpdate(ServerPlayer player, ServerLevel level, double x, double y, double z, boolean packetMove) {
    }

    private record ReadScope(ServerPlayer player, ServerLevel level, Read read) {
    }

    private record WaterScan(ServerPlayer player, Level level) implements com.google.common.base.Predicate<FluidState> {
        @Override
        public boolean apply(FluidState state) {
            return Predicates.<FluidState>alwaysTrue().test(state);
        }
    }

    private FlightZone() {
    }

    public static boolean qualifies(ServerPlayer player, double x, double y, double z) {
        return enabled && !held && player.server.isSameThread() && !player.isChangingDimension()
                && !player.isPassenger() && !player.isSleeping()
                && (player.isSpectator()
                    ? player.serverLevel().getGameRules().getBoolean(GameRules.RULE_SPECTATORSGENERATECHUNKS)
                    : player.isCreative() && player.getAbilities().mayfly && player.getAbilities().flying)
                && Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    public static boolean changesPosition(ServerPlayer player, double x, double y, double z) {
        return x != player.getX() || y != player.getY() || z != player.getZ();
    }

    /** Server thread, end of each level tick. */
    public static void update(ServerLevel level) {
        if (!enabled) return;
        long now = System.nanoTime();
        if (!Lod.heapFull()) fullSince = 0;
        else if (fullSince == 0) fullSince = now;
        held = fullSince != 0 && now - fullSince >= HELD_AFTER_NANOS;
        if (held && !level.players().isEmpty()) heldForHeap.increment();
    }

    public static void duringPositionUpdate(ServerPlayer player, double x, double y, double z, Runnable update) {
        duringPositionUpdate(player, x, y, z, false, update);
    }

    public static void duringPacketPositionUpdate(ServerPlayer player, double x, double y, double z, Runnable update) {
        duringPositionUpdate(player, x, y, z, true, update);
    }

    private static void duringPositionUpdate(ServerPlayer player, double x, double y, double z, boolean packetMove, Runnable update) {
        PositionUpdate previous = POSITION_UPDATE.get();
        POSITION_UPDATE.set(new PositionUpdate(player, player.serverLevel(), x, y, z, packetMove));
        try {
            update.run();
        } finally {
            if (previous == null) POSITION_UPDATE.remove();
            else POSITION_UPDATE.set(previous);
        }
    }

    public static boolean skipChunkLoad(ServerPlayer player, Level level, int chunkX, int chunkZ, double x, double y, double z) {
        if (!enabled) return false;
        PositionUpdate update = POSITION_UPDATE.get();
        if (update == null || update.player != player || update.level != level
                || update.x != x || update.y != y || update.z != z
                || SectionPos.blockToSectionCoord(x) != chunkX || SectionPos.blockToSectionCoord(z) != chunkZ) return false;
        POSITION_UPDATE.remove();
        if (!qualifies(player, x, y, z)) return false;
        if (update.packetMove ? !missingForRead(level, chunkX, chunkZ)
                : update.level.getChunkSource().getChunkNow(chunkX, chunkZ) != null) return false;
        skipped.increment();
        return true;
    }

    public static <T> T duringRead(ServerPlayer player, Read read, Supplier<T> action) {
        ReadScope previous = READ_SCOPE.get();
        READ_SCOPE.set(new ReadScope(player, player.serverLevel(), read));
        try {
            return action.get();
        } finally {
            if (previous == null) READ_SCOPE.remove();
            else READ_SCOPE.set(previous);
        }
    }

    public static boolean reading(Entity entity, Level level, Read read) {
        if (!enabled || held || !(entity instanceof ServerPlayer player)) return false;
        ReadScope scope = READ_SCOPE.get();
        return scope != null && scope.player == player && scope.level == level && scope.read == read
                && player.level() == level && qualifies(player, player.getX(), player.getY(), player.getZ());
    }

    public static boolean takeRead(Entity entity, Level level, Read read) {
        if (!reading(entity, level, read)) return false;
        READ_SCOPE.remove();
        return true;
    }

    public static Iterable<VoxelShape> movementCollisions(Iterable<VoxelShape> blocks, ServerPlayer player, Level level) {
        if (level.getClass() != ServerLevel.class) return blocks;
        return () -> {
            Iterator<VoxelShape> iterator = withoutReadScope(blocks::iterator);
            if (iterator instanceof MovementCollisionIterator movement) movement.unium$allowMovementLookup(player, level);
            return new Iterator<VoxelShape>() {
                @Override
                public boolean hasNext() {
                    return withoutReadScope(iterator::hasNext);
                }

                @Override
                public VoxelShape next() {
                    return withoutReadScope(iterator::next);
                }
            };
        };
    }

    private static <T> T withoutReadScope(Supplier<T> action) {
        ReadScope previous = READ_SCOPE.get();
        if (previous == null) return action.get();
        READ_SCOPE.remove();
        try {
            return action.get();
        } finally {
            READ_SCOPE.set(previous);
        }
    }

    public static BlockState movementBlockState(Level level, BlockPos pos, Entity entity, Read read) {
        if (reading(entity, level, read) && missingForRead(level, pos)) {
            skippedMoveReads.increment();
            return Blocks.AIR.defaultBlockState();
        }
        return level.getBlockState(pos);
    }

    public static boolean allowsWaterCurrent(ServerPlayer player) {
        return player.level().getClass() == ServerLevel.class
                && qualifies(player, player.getX(), player.getY(), player.getZ())
                && Wiring.CALLED.contains("flightWaterCell") && Wiring.CALLED.contains("markFlightWaterScan");
    }

    public static boolean duringWaterCurrent(ServerPlayer player, BooleanSupplier action) {
        WaterScan previous = WATER_SCAN.get();
        WATER_SCAN.set(new WaterScan(player, player.level()));
        try {
            return action.getAsBoolean();
        } finally {
            if (previous == null) WATER_SCAN.remove();
            else WATER_SCAN.set(previous);
        }
    }

    /** Detach the water-scan marker before fluid effects run. */
    public static Predicate<FluidState> markWaterScan(Entity entity, Predicate<FluidState> predicate) {
        if (!(entity instanceof ServerPlayer player) || predicate != Predicates.<FluidState>alwaysTrue()) return predicate;
        WaterScan scan = WATER_SCAN.get();
        if (scan == null || scan.player != player || scan.level != player.level()) return predicate;
        WATER_SCAN.remove();
        return scan;
    }

    public static FluidState waterCellState(Level level, BlockPos pos, Entity entity, Predicate<FluidState> scan) {
        if (scan instanceof WaterScan water && water.player == entity && water.level == level) {
            return flightFluidState(level, pos, entity);
        }
        return level.getFluidState(pos);
    }

    public static FluidState flightFluidState(Level level, BlockPos pos, Entity entity) {
        if (entity instanceof ServerPlayer player && player.level() == level
                && qualifies(player, player.getX(), player.getY(), player.getZ()) && missingForRead(level, pos)) {
            skippedFluidReads.increment();
            return Fluids.EMPTY.defaultFluidState();
        }
        return level.getFluidState(pos);
    }

    public static boolean missingForRead(Level level, BlockPos pos) {
        return !level.isOutsideBuildHeight(pos)
                && missingForRead(level, SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
    }

    public static boolean missingForRead(Level level, int x, int z) {
        if (level.getClass() != ServerLevel.class) return false;
        var chunks = ((ServerLevel) level).getChunkSource();
        if (!(chunks.chunkMap instanceof ChunkMapAccessor map) || chunks.getChunkNow(x, z) != null) return false;
        // A cached null from getChunkNow can predate completion of the holder's FULL future.
        var holder = map.unium$visibleHolder(ChunkPos.asLong(x, z));
        if (holder == null) return true;
        var full = holder.getFutureIfPresentUnchecked(ChunkStatus.FULL);
        if (full.isDone()) {
            if (full.isCompletedExceptionally()) return false;
            var result = full.getNow(null);
            if (result == null || result.left().isPresent()) return false;
        }
        // Forge wraps the FULL parent before publishing currentlyLoading during ChunkEvent.Load.
        // getChunkNow checks its cache first, so a cached null can hide that publication.
        var parent = holder.getFutureIfPresentUnchecked(ChunkStatus.FULL.getParent());
        if (!parent.isDone()) return true;
        if (parent.isCompletedExceptionally()) return false;
        var beforeFull = parent.getNow(null);
        var chunk = beforeFull == null ? null : beforeFull.left().orElse(null);
        return !(chunk instanceof ImposterProtoChunk) && !(chunk instanceof LevelChunk);
    }

    public static void clear() {
        fullSince = 0;
        held = false;
    }

    public static String summary() {
        return enabled ? "Forge movement chunk loads skipped " + skipped.sum()
                + ", movement collision lookups skipped " + skippedCollisions.sum()
                + ", movement block reads skipped " + skippedMoveReads.sum()
                + ", movement ladder reads skipped " + skippedClimbReads.sum()
                + ", flight fluid reads skipped " + skippedFluidReads.sum()
                + (heldForHeap.sum() > 0 ? " (waited as in vanilla for a full heap " + heldForHeap.sum() / 20 + " s)" : "")
                : "Forge movement chunk loads as in vanilla";
    }

    /** Floor and movement-emission reads following getOnPosLegacy and getOnPos. */
    public static final class MovementBlockStateRead extends InjectionPoint {
        public MovementBlockStateRead(InjectionPointData data) {
            super(data);
        }

        @Override
        public boolean find(String desc, InsnList instructions, Collection<AbstractInsnNode> nodes) {
            boolean found = false;
            for (AbstractInsnNode instruction : instructions) {
                if (!invokes(instruction, "net/minecraft/world/entity/Entity", "()Lnet/minecraft/core/BlockPos;",
                        "getOnPosLegacy", "m_216999_")
                        && !invokes(instruction, "net/minecraft/world/entity/Entity", "()Lnet/minecraft/core/BlockPos;",
                        "getOnPos", "m_20097_")) continue;
                AbstractInsnNode store = nextOpcode(instruction);
                if (!(store instanceof VarInsnNode pos) || pos.getOpcode() != Opcodes.ASTORE) continue;
                AbstractInsnNode self = nextOpcode(pos);
                if (!(self instanceof VarInsnNode receiver) || receiver.getOpcode() != Opcodes.ALOAD || receiver.var != 0) continue;
                AbstractInsnNode level = nextOpcode(self);
                if (!invokes(level, "net/minecraft/world/entity/Entity", "()Lnet/minecraft/world/level/Level;",
                        "level", "m_9236_")) continue;
                AbstractInsnNode load = nextOpcode(level);
                if (!(load instanceof VarInsnNode arg) || arg.getOpcode() != Opcodes.ALOAD || arg.var != pos.var) continue;
                AbstractInsnNode read = nextOpcode(load);
                if (!invokes(read, "net/minecraft/world/level/Level",
                        "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;",
                        "getBlockState", "m_8055_")) continue;
                AbstractInsnNode state = nextOpcode(read);
                if (state != null && state.getOpcode() == Opcodes.ASTORE) found |= nodes.add(read);
            }
            return found;
        }
        private static boolean invokes(AbstractInsnNode instruction, String owner, String desc, String official, String srg) {
            return instruction instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEVIRTUAL
                    && call.owner.equals(owner) && call.desc.equals(desc) && (call.name.equals(official) || call.name.equals(srg));
        }

        private static AbstractInsnNode nextOpcode(AbstractInsnNode instruction) {
            AbstractInsnNode next = instruction.getNext();
            while (next != null && next.getOpcode() < 0) next = next.getNext();
            return next;
        }
    }

    /** Forge's body and eye probes each store one direct level fluid-state read. */
    public static final class FluidStateRead extends BeforeInvoke {
        public FluidStateRead(InjectionPointData data) {
            super(data);
        }

        @Override
        public boolean find(String desc, InsnList instructions, Collection<AbstractInsnNode> nodes) {
            var matches = new ArrayList<AbstractInsnNode>(1);
            if (!super.find(desc, instructions, matches) || matches.size() != 1) return false;

            AbstractInsnNode read = matches.get(0);
            AbstractInsnNode arg = previousOpcode(read);
            AbstractInsnNode receiver = previousOpcode(arg);
            AbstractInsnNode self = previousOpcode(receiver);
            AbstractInsnNode result = read.getNext();
            while (result != null && result.getOpcode() < 0) result = result.getNext();
            if (!(read instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL
                    || !call.owner.equals("net/minecraft/world/level/Level")
                    || !call.desc.equals("(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;")
                    || !(arg instanceof VarInsnNode pos) || pos.getOpcode() != Opcodes.ALOAD
                    || !(receiver instanceof MethodInsnNode level) || level.getOpcode() != Opcodes.INVOKEVIRTUAL
                    || !level.desc.equals("()Lnet/minecraft/world/level/Level;")
                    || !(self instanceof VarInsnNode load) || load.getOpcode() != Opcodes.ALOAD || load.var != 0
                    || result == null || result.getOpcode() != Opcodes.ASTORE) return false;

            AbstractInsnNode prepared = previousOpcode(self);
            AbstractInsnNode maker = previousOpcode(prepared);
            if (!(maker instanceof MethodInsnNode make)) return false;
            if (desc.equals("()V")) {
                if (!(prepared instanceof VarInsnNode store) || store.getOpcode() != Opcodes.ASTORE || store.var != pos.var
                        || make.getOpcode() != Opcodes.INVOKESTATIC || !make.desc.equals("(DDD)Lnet/minecraft/core/BlockPos;")) return false;
            } else if (!desc.equals("(Ljava/util/function/Predicate;)V") || prepared.getOpcode() != Opcodes.POP
                    || make.getOpcode() != Opcodes.INVOKEVIRTUAL
                    || !make.desc.equals("(III)Lnet/minecraft/core/BlockPos$MutableBlockPos;")) return false;
            return nodes.add(read);
        }

        private static AbstractInsnNode previousOpcode(AbstractInsnNode instruction) {
            AbstractInsnNode previous = instruction == null ? null : instruction.getPrevious();
            while (previous != null && previous.getOpcode() < 0) previous = previous.getPrevious();
            return previous;
        }
    }

    /** The Forge 47.4.0 tail calls Level.getChunk(II), discards its result, and returns. */
    public static final class DiscardedChunkLoad extends InjectionPoint {
        public DiscardedChunkLoad(InjectionPointData data) {
            super(data);
        }

        @Override
        public boolean find(String desc, InsnList instructions, Collection<AbstractInsnNode> nodes) {
            MethodInsnNode match = null;
            for (AbstractInsnNode instruction : instructions) {
                if (!(instruction instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL
                        || !call.owner.equals("net/minecraft/world/level/Level")
                        || !(call.name.equals("getChunk") || call.name.equals("m_6325_"))
                        || !call.desc.equals("(II)Lnet/minecraft/world/level/chunk/LevelChunk;")) continue;

                AbstractInsnNode pop = nextOpcode(call);
                if (match != null || pop == null || pop.getOpcode() != Opcodes.POP) return false;
                AbstractInsnNode end = nextOpcode(pop);
                if (end == null || end.getOpcode() != Opcodes.RETURN) return false;
                match = call;
            }
            return match != null && nodes.add(match);
        }

        private static AbstractInsnNode nextOpcode(AbstractInsnNode instruction) {
            AbstractInsnNode next = instruction.getNext();
            while (next != null && next.getOpcode() < 0) next = next.getNext();
            return next;
        }
    }
}
