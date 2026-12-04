package space.yuna.boost;

import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/* Reset the supplier for each block before its first biome read. */
public final class SurfaceAlloc {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.surfaceAlloc"));

    public interface FlatSequence {
        net.minecraft.world.level.levelgen.SurfaceRules.SurfaceRule[] unium$flatRules();
    }

    private SurfaceAlloc() {
    }

    public static final class BiomeSupplier implements Supplier<Holder<Biome>> {
        private final Function<BlockPos, Holder<Biome>> getter;
        private final BlockPos.MutableBlockPos pos;
        private int x, y, z;
        private Holder<Biome> value;

        public BiomeSupplier(Function<BlockPos, Holder<Biome>> getter, BlockPos.MutableBlockPos pos) {
            this.getter = getter;
            this.pos = pos;
        }

        public void reset(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.value = null;
        }

        @Override
        public Holder<Biome> get() {
            Holder<Biome> v = this.value;
            if (v == null) this.value = v = this.getter.apply(this.pos.set(this.x, this.y, this.z));
            return v;
        }
    }
}
