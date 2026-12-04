package space.yuna.boost;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.apache.commons.lang3.tuple.Pair;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class WroughtnautColumns {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    private static final int MARGIN = 16;
    private static final int WIDTH = 32;
    private static final ThreadLocal<Search> CURRENT = new ThreadLocal<>();

    private WroughtnautColumns() {
    }

    private static final class Search {
        private final ChunkGenerator generator;
        private final LevelHeightAccessor height;
        private final RandomState random;
        private final int x, z;
        // Mowzie's Mobs 1.8.2 scans -8..7, with rays up to eight blocks farther.
        private final NoiseColumn[] columns = new NoiseColumn[WIDTH * WIDTH];
        private int reuses;

        private Search(ChunkGenerator generator, LevelHeightAccessor height, RandomState random, int x, int z) {
            this.generator = generator;
            this.height = height;
            this.random = random;
            this.x = x;
            this.z = z;
        }

        private int slot(ChunkGenerator generator, LevelHeightAccessor height, RandomState random, int x, int z) {
            if (this.generator != generator || this.height != height || this.random != random) return -1;
            long relX = (long) x - this.x + MARGIN, relZ = (long) z - this.z + MARGIN;
            if (relX < 0 || relX >= WIDTH || relZ < 0 || relZ >= WIDTH) return -1;
            return (int) (relX * WIDTH + relZ);
        }
    }

    public static Pair<BlockPos, Rotation> search(ChunkGenerator generator, LevelHeightAccessor height,
                                                   int x, int y, int z, RandomState random,
                                                   Operation<Pair<BlockPos, Rotation>> original) {
        if (generator.getClass() != NoiseBasedChunkGenerator.class) {
            return original.call(generator, height, x, y, z, random);
        }
        Search parent = CURRENT.get();
        Search search = new Search(generator, height, random, x, z);
        CURRENT.set(search);
        try {
            Pair<BlockPos, Rotation> result = original.call(generator, height, x, y, z, random);
            if (search.reuses != 0) {
                LOGGER.info("Unium Wroughtnaut search at {},{} reused {} base columns", x, z, search.reuses);
            }
            return result;
        } finally {
            if (parent == null) CURRENT.remove();
            else CURRENT.set(parent);
        }
    }

    public static NoiseColumn column(ChunkGenerator generator, int x, int z, LevelHeightAccessor height,
                                     RandomState random, Operation<NoiseColumn> original) {
        Search search = CURRENT.get();
        int slot = search == null ? -1 : search.slot(generator, height, random, x, z);
        if (slot < 0) return original.call(generator, x, z, height, random);
        NoiseColumn cached = search.columns[slot];
        if (cached != null) {
            search.reuses++;
            return cached;
        }
        NoiseColumn result = original.call(generator, x, z, height, random);
        search.columns[slot] = result;
        return result;
    }
}
