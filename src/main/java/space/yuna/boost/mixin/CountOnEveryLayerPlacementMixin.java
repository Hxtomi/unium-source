package space.yuna.boost.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.placement.CountOnEveryLayerPlacement;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;
import space.yuna.boost.LayerColumn;

// Positions are collected before placement so each scan can continue across layers.
@Mixin(CountOnEveryLayerPlacement.class)
public abstract class CountOnEveryLayerPlacementMixin {
    @Unique
    private static final ThreadLocal<Long2ObjectOpenHashMap<LayerColumn>> unium$columns = new ThreadLocal<>();

    @Inject(method = "getPositions", at = @At("HEAD"))
    private void unium$beginCall(PlacementContext ctx, RandomSource random, BlockPos origin, CallbackInfoReturnable<Stream<BlockPos>> cir) {
        if (BoostStats.layerCache) unium$columns.set(new Long2ObjectOpenHashMap<>());
    }

    @Inject(method = "getPositions", at = @At("RETURN"))
    private void unium$endCall(PlacementContext ctx, RandomSource random, BlockPos origin, CallbackInfoReturnable<Stream<BlockPos>> cir) {
        unium$columns.remove();
    }

    @Inject(method = "findOnGroundYPosition", at = @At("HEAD"), cancellable = true)
    private static void unium$cachedScan(PlacementContext ctx, int x, int y, int z, int layer, CallbackInfoReturnable<Integer> cir) {
        Long2ObjectOpenHashMap<LayerColumn> columns = unium$columns.get();
        if (columns == null) return;
        long key = ((long) x << 32) ^ (z & 0xFFFFFFFFL);
        LayerColumn c = columns.get(key);
        if (c == null || c.startY != y) {
            c = new LayerColumn(y, ctx.getBlockState(new BlockPos(x, y, z)));
            columns.put(key, c);
        } else {
            BoostStats.layerScansReused.incrementAndGet();
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, y, z);
        int bottom = ctx.getMinBuildHeight() + 1;

        while (c.ground.size() <= layer && !c.exhausted) {
            if (c.nextY < bottom) {
                c.exhausted = true;
                break;
            }
            pos.setY(c.nextY - 1);
            BlockState below = ctx.getBlockState(pos);
            if (!unium$isEmpty(below) && unium$isEmpty(c.above) && !below.is(Blocks.BEDROCK)) {
                c.ground.add(c.nextY);
            }
            c.above = below;
            c.nextY--;
        }
        cir.setReturnValue(layer < c.ground.size() ? c.ground.getInt(layer) : Integer.MAX_VALUE);
    }

    @Unique
    private static boolean unium$isEmpty(BlockState state) {
        return state.isAir() || state.is(Blocks.WATER) || state.is(Blocks.LAVA);
    }
}
