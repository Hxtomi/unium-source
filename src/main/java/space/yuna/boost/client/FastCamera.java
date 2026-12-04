package space.yuna.boost.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

/* Client ticks publish fast for culling threads. */
public final class FastCamera {
    public static volatile boolean fast;
    private static double lastX = Double.NaN, lastY, lastZ;
    private static long fastUntil;
    /* Allow visibility through uncompiled air sections. */
    public static final ChunkRenderDispatcher.CompiledChunk OPEN = new ChunkRenderDispatcher.CompiledChunk() {
        @Override
        public boolean facesCanSeeEachother(Direction from, Direction to) {
            return true;
        }
    };

    private FastCamera() {
    }

    public static void tick(Minecraft mc) {
        Entity camera = mc.getCameraEntity();
        if (camera == null || mc.level == null) {
            lastX = Double.NaN;
            fast = false;
            return;
        }
        double x = camera.getX(), y = camera.getY(), z = camera.getZ();
        long now = System.nanoTime();
        if (!Double.isNaN(lastX)) {
            double dx = x - lastX, dy = y - lastY, dz = z - lastZ;
            if (dx * dx + dy * dy + dz * dz >= 0.75 * 0.75) fastUntil = now + 1_000_000_000L;
        }
        fast = now < fastUntil;
        lastX = x;
        lastY = y;
        lastZ = z;
    }

    /* Missing chunks count as empty during visibility search. */
    public static boolean air(BlockPos origin) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return false;
        LevelChunk chunk = level.getChunkSource().getChunk(origin.getX() >> 4, origin.getZ() >> 4, false);
        if (chunk == null) return true;
        int index = level.getSectionIndex(origin.getY());
        LevelChunkSection[] sections = chunk.getSections();
        return index < 0 || index >= sections.length || sections[index].hasOnlyAir();
    }
}
