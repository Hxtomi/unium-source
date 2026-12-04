package space.yuna.boost.mixin;

import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.FlightZone;

@Mixin(Entity.class)
public abstract class FlightNoWaitMixin {
    @Shadow protected abstract void tryCheckInsideBlocks();

    @Redirect(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V", require = 0,
            at = @At(value = "space.yuna.boost.FlightZone$MovementBlockStateRead", remap = false))
    private BlockState unium$movementBlockState(Level level, BlockPos pos, MoverType type) {
        return type == MoverType.PLAYER
                ? FlightZone.movementBlockState(level, pos, (Entity) (Object) this, FlightZone.Read.MOVE)
                : level.getBlockState(pos);
    }

    @Redirect(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;tryCheckInsideBlocks()V"))
    private void unium$movementContacts(Entity entity) {
        if (entity == (Object) this && entity instanceof ServerPlayer player
                && FlightZone.reading(player, player.level(), FlightZone.Read.MOVE)) {
            FlightZone.duringRead(player, FlightZone.Read.CONTACT, () -> {
                this.tryCheckInsideBlocks();
                return null;
            });
            return;
        }
        ((FlightNoWaitMixin) (Object) entity).tryCheckInsideBlocks();
    }

    @Redirect(method = "checkInsideBlocks()V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState unium$movementContactState(Level level, BlockPos pos) {
        return FlightZone.movementBlockState(level, pos, (Entity) (Object) this, FlightZone.Read.CONTACT);
    }

    @Redirect(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getBlockStatesIfLoaded(Lnet/minecraft/world/phys/AABB;)Ljava/util/stream/Stream;"))
    private Stream<BlockState> unium$movementFireScan(Level level, AABB box) {
        if (FlightZone.reading((Entity) (Object) this, level, FlightZone.Read.MOVE)) {
            BlockPos min = BlockPos.containing(box.minX, box.minY, box.minZ);
            BlockPos max = BlockPos.containing(box.maxX, box.maxY, box.maxZ);
            // Forge's loaded check also accepts pending FULL chunks.

            if (!level.hasChunksAt(min, max)) return Stream.empty();
            for (int x = SectionPos.blockToSectionCoord(min.getX()); x <= SectionPos.blockToSectionCoord(max.getX()); x++) {
                for (int z = SectionPos.blockToSectionCoord(min.getZ()); z <= SectionPos.blockToSectionCoord(max.getZ()); z++) {
                    if (FlightZone.missingForRead(level, x, z)) {
                        return BlockPos.betweenClosedStream(box)
                                .filter(pos -> !FlightZone.missingForRead(level, pos))
                                .map(level::getBlockState);
                    }
                }
            }
        }
        return level.getBlockStatesIfLoaded(box);
    }

    // Also used by the accepted move's fall check.
    @SuppressWarnings("deprecation")
    @Redirect(method = "lambda$updateInWaterStateAndDoWaterCurrentPushing$8()Z", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = true,
                    target = "Lnet/minecraft/world/entity/Entity;updateFluidHeightAndDoFluidPushing(Lnet/minecraft/tags/TagKey;D)Z"))
    private boolean unium$flightWaterCurrent(Entity entity, TagKey<Fluid> tag, double scale) {
        if (entity == (Object) this && entity instanceof ServerPlayer player && tag == FluidTags.WATER
                && FlightZone.allowsWaterCurrent(player)) {
            return FlightZone.duringWaterCurrent(player,
                    () -> player.updateFluidHeightAndDoFluidPushing(tag, scale));
        }
        return entity.updateFluidHeightAndDoFluidPushing(tag, scale);
    }

    @ModifyArg(method = "updateFluidHeightAndDoFluidPushing()V", remap = false, require = 0, index = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lnet/minecraft/world/entity/Entity;updateFluidHeightAndDoFluidPushing(Ljava/util/function/Predicate;)V"))
    private Predicate<FluidState> unium$markFlightWaterScan(Predicate<FluidState> predicate) {
        return FlightZone.markWaterScan((Entity) (Object) this, predicate);
    }

    @Redirect(method = "updateFluidHeightAndDoFluidPushing(Ljava/util/function/Predicate;)V", remap = false, require = 0,
            at = @At(value = "space.yuna.boost.FlightZone$FluidStateRead", remap = true,
                    target = "Lnet/minecraft/world/level/Level;getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;"))
    private FluidState unium$flightWaterCell(Level level, BlockPos pos, Predicate<FluidState> scan) {
        return FlightZone.waterCellState(level, pos, (Entity) (Object) this, scan);
    }

    // The eye probe runs outside the water-current scan.
    @Redirect(method = "updateFluidOnEyes()V", require = 0,
            at = @At(value = "space.yuna.boost.FlightZone$FluidStateRead",
                    target = "Lnet/minecraft/world/level/Level;getFluidState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/material/FluidState;"))
    private FluidState unium$flightEyeFluid(Level level, BlockPos pos) {
        return FlightZone.flightFluidState(level, pos, (Entity) (Object) this);
    }

    @Redirect(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;setPos(DDD)V"))
    private void unium$positionAfterMove(Entity entity, double x, double y, double z, MoverType type) {
        if (type == MoverType.PLAYER && entity == (Object) this && entity instanceof ServerPlayer player
                && FlightZone.reading(player, player.level(), FlightZone.Read.MOVE) && FlightZone.qualifies(player, x, y, z)
                && FlightZone.changesPosition(player, x, y, z)) {
            FlightZone.duringPacketPositionUpdate(player, x, y, z, () -> entity.setPos(x, y, z));
            return;
        }
        entity.setPos(x, y, z);
    }

    @Redirect(method = "setPosRaw(DDD)V", require = 0,
            at = @At(value = "space.yuna.boost.FlightZone$DiscardedChunkLoad", remap = false))
    private LevelChunk unium$loadPositionChunk(Level level, int chunkX, int chunkZ, double x, double y, double z) {
        if ((Object) this instanceof ServerPlayer player && FlightZone.skipChunkLoad(player, level, chunkX, chunkZ, x, y, z)) {
            return null; // The matched POP consumes this value inside setPosRaw.
        }
        return level.getChunk(chunkX, chunkZ);
    }
}
