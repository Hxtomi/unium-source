package space.yuna.boost.mixin;

import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import space.yuna.boost.SurfaceAlloc;

@Mixin(targets = "net.minecraft.world.level.levelgen.SurfaceRules$Context")
public abstract class SurfaceContextMixin {
    @Shadow long lastUpdateY;
    @Shadow @Final BlockPos.MutableBlockPos pos;
    @Shadow Supplier<Holder<Biome>> biome;
    @Shadow int blockY;
    @Shadow int waterHeight;
    @Shadow int stoneDepthBelow;
    @Shadow int stoneDepthAbove;
    @Shadow @Final private Function<BlockPos, Holder<Biome>> biomeGetter;

    @Unique private SurfaceAlloc.BiomeSupplier unium$biome;

    /**
     * @author Unium
     * @reason Reuse the biome supplier while keeping lazy lookup
     */
    @Overwrite
    public void updateY(int stoneDepthAbove, int stoneDepthBelow, int waterHeight, int x, int y, int z) {
        ++this.lastUpdateY;
        if (SurfaceAlloc.ENABLED) {
            SurfaceAlloc.BiomeSupplier s = this.unium$biome;
            if (s == null) this.unium$biome = s = new SurfaceAlloc.BiomeSupplier(this.biomeGetter, this.pos);
            s.reset(x, y, z);
            this.biome = s;
        } else {
            this.biome = com.google.common.base.Suppliers.memoize(() -> this.biomeGetter.apply(this.pos.set(x, y, z)));
        }
        this.blockY = y;
        this.waterHeight = waterHeight;
        this.stoneDepthBelow = stoneDepthBelow;
        this.stoneDepthAbove = stoneDepthAbove;
    }
}
