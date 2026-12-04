package space.yuna.boost;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.EventBus;
import net.minecraftforge.eventbus.ListenerList;
import net.minecraftforge.eventbus.api.EventListenerHelper;
import net.minecraftforge.eventbus.api.IEventListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

public final class InertWater {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");

    public static volatile boolean enabled = !"false".equals(System.getProperty("unium.inertWater"));

    private static final boolean COUNT = Boolean.getBoolean("unium.inertWaterCount");
    /* With SHORE off, every checked neighbor must be plain source water. */
    static final boolean SHORE = !"false".equals(System.getProperty("unium.inertShore"));

    static final boolean INTERIOR_ONLY = Boolean.getBoolean("unium.inertInteriorOnly");
    public static final LongAdder fluidTicks = new LongAdder();
    public static final LongAdder skipped = new LongAdder();
    public static final LongAdder eventBlocked = new LongAdder();
    public static final LongAdder verifyMismatch = new LongAdder();
    private static volatile Boolean foreignOk;
    private static final Direction[] AROUND = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};

    private static final int FORGE_BUS_ID;
    private static final ListenerList CREATE_SOURCE_LISTENERS;

    static {
        int busId = -1;
        ListenerList list = null;
        try {
            if (MinecraftForge.EVENT_BUS instanceof EventBus eb) {
                Field f = EventBus.class.getDeclaredField("busID");
                f.setAccessible(true);
                busId = f.getInt(eb);
                list = EventListenerHelper.getListenerList(BlockEvent.CreateFluidSourceEvent.class);
            }
        } catch (Throwable t) {
            LOGGER.warn("Unium: could not inspect Forge EventBus for CreateFluidSourceEvent listeners; inert water elision disabled", t);
            busId = -1;
            list = null;
        }
        FORGE_BUS_ID = busId;
        CREATE_SOURCE_LISTENERS = list;
    }

    private InertWater() {
    }

    /* Includes listeners registered for parent event types. */
    public static boolean noSourceEventListeners() {
        if (FORGE_BUS_ID < 0 || CREATE_SOURCE_LISTENERS == null) return false;
        IEventListener[] ls = CREATE_SOURCE_LISTENERS.getListeners(FORGE_BUS_ID);
        return ls != null && ls.length == 0;
    }

    public static void tick(FluidState fluid, Level level, BlockPos pos, net.minecraft.world.level.chunk.LevelChunk chunk) {
        boolean elide = enabled;
        if (elide || COUNT) fluidTicks.increment();
        if (!elide || fluid != Fluids.WATER.getSource(false) || !foreignMixinsOk()) {
            fluid.tick(level, pos);
            return;
        }
        if (INTERIOR_ONLY) {
            int lx = pos.getX() & 15, lz = pos.getZ() & 15;
            if (lx < 2 || lx > 13 || lz < 2 || lz > 13) {
                fluid.tick(level, pos);
                return;
            }
        }
        if (!noSourceEventListeners()) {
            eventBlocked.increment();
            fluid.tick(level, pos);
            return;
        }
        if (!inert(level, pos, chunk)) {
            fluid.tick(level, pos);
            return;
        }
        if (BoostStats.verify && level instanceof ServerLevel server) {
            verify(fluid, server, pos, chunk);
            return;
        }
        skipped.increment();
    }

    private static boolean inert(Level level, BlockPos pos) {
        return inert(level, pos, null);
    }

    private static BlockState state(Level level, net.minecraft.world.level.chunk.LevelChunk chunk, BlockPos p) {
        if (chunk != null && (p.getX() >> 4) == chunk.getPos().x && (p.getZ() >> 4) == chunk.getPos().z) return chunk.getBlockState(p);
        return level.getBlockState(p);
    }

    private static boolean inert(Level level, BlockPos pos, net.minecraft.world.level.chunk.LevelChunk chunk) {
        BlockState water = Blocks.WATER.defaultBlockState();
        if (state(level, chunk, pos) != water) return false;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (Direction d : AROUND) {
            BlockState s = state(level, chunk, m.setWithOffset(pos, d));
            if (s == water) continue;
            if (!SHORE) return false;
            FluidState f = s.getFluidState();
            if (d == Direction.DOWN ? f.getType() == Fluids.WATER || f.getType() == Fluids.FLOWING_WATER : f.getType() == Fluids.WATER) continue;
            if (f.isEmpty() && !(s.getBlock() instanceof net.minecraft.world.level.block.LiquidBlockContainer) && s.blocksMotion()) continue;
            return false;
        }
        return true;
    }

    /* Compare local tick counts because unrelated chunk loads can change the world-wide total. */
    private static void verify(FluidState fluid, ServerLevel level, BlockPos pos, net.minecraft.world.level.chunk.LevelChunk chunk) {
        BlockState beforeCenter = level.getBlockState(pos);
        BlockState[] beforeAround = new BlockState[AROUND.length];
        for (int i = 0; i < AROUND.length; i++) beforeAround[i] = level.getBlockState(pos.relative(AROUND[i]));
        net.minecraft.world.level.chunk.LevelChunk[] area = new net.minecraft.world.level.chunk.LevelChunk[9];
        int[] beforeFluid = new int[9], beforeBlock = new int[9];
        int cx = chunk != null ? chunk.getPos().x : (pos.getX() >> 4);
        int cz = chunk != null ? chunk.getPos().z : (pos.getZ() >> 4);
        int k = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                net.minecraft.world.level.chunk.LevelChunk c = level.getChunkSource().getChunkNow(cx + dx, cz + dz);
                area[k] = c;
                if (c != null) {
                    beforeFluid[k] = c.getFluidTicks().count();
                    beforeBlock[k] = c.getBlockTicks().count();
                }
                k++;
            }
        }
        fluid.tick(level, pos);
        boolean same = level.getBlockState(pos) == beforeCenter && inert(level, pos);
        for (int i = 0; i < AROUND.length && same; i++) {
            if (level.getBlockState(pos.relative(AROUND[i])) != beforeAround[i]) same = false;
        }
        int fluidDelta = 0, blockDelta = 0;
        for (int i = 0; i < 9; i++) {
            if (area[i] != null) {
                int fd = area[i].getFluidTicks().count() - beforeFluid[i];
                int bd = area[i].getBlockTicks().count() - beforeBlock[i];
                fluidDelta += fd;
                blockDelta += bd;
                if (fd != 0 || bd != 0) same = false;
            }
        }
        if (same) {
            BoostStats.verifyEqual.incrementAndGet();
        } else {
            long n = verifyMismatch.sum();
            verifyMismatch.increment();
            BoostStats.verifyDifferent.incrementAndGet();
            if (n < 15) {
                LOGGER.warn("Unium verify: water post-processing at {} (local {},{}) was not inert: areaFluidDelta={}, areaBlockDelta={}, stillInert={}, below={}, N={}, S={}, W={}, E={}",
                        pos, pos.getX() & 15, pos.getZ() & 15, fluidDelta, blockDelta, inert(level, pos),
                        level.getBlockState(pos.below()), level.getBlockState(pos.north()), level.getBlockState(pos.south()),
                        level.getBlockState(pos.west()), level.getBlockState(pos.east()));
            }
        }
    }

    private static boolean foreignMixinsOk() {
        Boolean ok = foreignOk;
        if (ok == null) {
            synchronized (InertWater.class) {
                if (foreignOk == null) foreignOk = checkForeignMixins();
                ok = foreignOk;
            }
        }
        return ok;
    }

    private static boolean checkForeignMixins() {
        try {
            for (String cls : List.of("net/minecraft/world/level/material/FlowingFluid", "net/minecraft/world/level/material/WaterFluid",
                    "net/minecraft/world/level/material/WaterFluid$Source", "net/minecraft/world/level/material/FluidState",
                    "net/minecraft/world/level/block/LiquidBlock")) {
                ClassInfo info = ClassInfo.fromCache(cls);
                if (info == null) continue;
                for (IMixinInfo mixin : info.getAppliedMixins()) {
                    String name = mixin.getClassName();
                    if (name.startsWith("space.yuna.boost.")) continue;
                    ClassInfo mi = ClassInfo.forName(name.replace('.', '/'));
                    if (mi != null && mi.isInterface()) continue;
                    MixinFacts.inertWaterBlockedBy = name;
                    LOGGER.warn("Unium: inert water shortcut off, {} changes {}", name, cls.replace('/', '.'));
                    return false;
                }
            }
            return true;
        } catch (Throwable t) {
            MixinFacts.inertWaterBlockedBy = "mixin info unavailable";
            return false;
        }
    }

    public static String summary() {
        long total = fluidTicks.sum();
        if (!COUNT && !enabled && total == 0) return "water post-processing uses ordinary ticks (unmeasured)";
        return "post-processed water ticks skipped as inert " + skipped.sum() + "/" + total
                + (eventBlocked.sum() > 0 ? " (event listeners blocked " + eventBlocked.sum() + ")" : "")
                + (MixinFacts.inertWaterBlockedBy != null ? " (off: " + MixinFacts.inertWaterBlockedBy + ")" : "")
                + (verifyMismatch.sum() > 0 ? " VERIFY MISMATCHES " + verifyMismatch.sum() : "");
    }
}
