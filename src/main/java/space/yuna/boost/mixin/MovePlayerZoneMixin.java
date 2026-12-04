package space.yuna.boost.mixin;

import com.google.common.collect.Iterables;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.FlightZone;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class MovePlayerZoneMixin {
    @Shadow public ServerPlayer player;
    @Shadow private double lastGoodX;
    @Shadow private double lastGoodY;
    @Shadow private double lastGoodZ;

    @Shadow
    private boolean isPlayerCollidingWithAnythingNew(LevelReader level, AABB before, double x, double y, double z) {
        throw new AssertionError();
    }

    @Redirect(method = "handleMovePlayer(Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V"))
    private void unium$moveFlightPlayer(ServerPlayer player, MoverType type, Vec3 movement, ServerboundMovePlayerPacket packet) {
        double x = player.getX(), y = player.getY(), z = player.getZ();
        if (player == this.player && type == MoverType.PLAYER && packet.hasPosition()
                && FlightZone.qualifies(player, x + movement.x, y + movement.y, z + movement.z)
                && (movement.x != 0 || movement.y != 0 || movement.z != 0)
                && (packet.getX(x) != x || packet.getY(y) != y || packet.getZ(z) != z)) {
            FlightZone.duringRead(player, FlightZone.Read.MOVE, () -> {
                player.move(type, movement);
                return null;
            });
            return;
        }
        player.move(type, movement);
    }

    @Redirect(method = "handleMovePlayer(Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;isPlayerCollidingWithAnythingNew(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/world/phys/AABB;DDD)Z"))
    private boolean unium$checkFlightCollisions(ServerGamePacketListenerImpl listener, LevelReader level, AABB before,
                                                double x, double y, double z, ServerboundMovePlayerPacket packet) {
        ServerPlayer player = this.player;
        if (listener == (Object) this && level == player.level() && packet.hasPosition() && FlightZone.qualifies(player, x, y, z)
                && (x != this.lastGoodX || y != this.lastGoodY || z != this.lastGoodZ)) {
            return FlightZone.duringRead(player, FlightZone.Read.VALIDATION,
                    () -> this.isPlayerCollidingWithAnythingNew(level, before, x, y, z));
        }
        return ((MovePlayerZoneMixin) (Object) listener).isPlayerCollidingWithAnythingNew(level, before, x, y, z);
    }

    @Redirect(method = "isPlayerCollidingWithAnythingNew(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/world/phys/AABB;DDD)Z", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/LevelReader;getCollisions(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/lang/Iterable;"))
    private Iterable<VoxelShape> unium$validationCollisions(LevelReader reader, Entity entity, AABB box) {
        if (reader instanceof ServerLevel level && level.getClass() == ServerLevel.class
                && entity instanceof ServerPlayer player && FlightZone.takeRead(player, level, FlightZone.Read.VALIDATION)) {
            // Grant access only to the block iterator used by CollisionGetter.getCollisions.
            List<VoxelShape> entities = level.getEntityCollisions(entity, box);
            Iterable<VoxelShape> blocks = FlightZone.movementCollisions(level.getBlockCollisions(entity, box), player, level);
            return entities.isEmpty() ? blocks : Iterables.concat(entities, blocks);
        }
        return reader.getCollisions(entity, box);
    }

    // A FULL ticket can still have unfinished terrain.
    @Redirect(method = "handleMovePlayer(Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;doCheckFallDamage(DDDZ)V", ordinal = 0))
    private void unium$flightFallSupport(ServerPlayer player, double dx, double dy, double dz, boolean onGround,
                                        ServerboundMovePlayerPacket packet) {
        if (player == this.player && !onGround && packet.hasPosition() && (dx != 0 || dy != 0 || dz != 0)
                && FlightZone.qualifies(player, player.getX(), player.getY(), player.getZ())) {
            FlightZone.duringRead(player, FlightZone.Read.FALL, () -> {
                player.doCheckFallDamage(dx, dy, dz, false);
                return null;
            });
            return;
        }
        player.doCheckFallDamage(dx, dy, dz, onGround);
    }

    @Redirect(method = "handleMovePlayer(Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;checkMovementStatistics(DDD)V"))
    private void unium$flightStatistics(ServerPlayer player, double dx, double dy, double dz, ServerboundMovePlayerPacket packet) {
        if (player == this.player && packet.hasPosition() && (dx != 0 || dy != 0 || dz != 0)
                && FlightZone.qualifies(player, dx, dy, dz)) {
            FlightZone.duringRead(player, FlightZone.Read.STATISTICS, () -> {
                player.checkMovementStatistics(dx, dy, dz);
                return null;
            });
            return;
        }
        player.checkMovementStatistics(dx, dy, dz);
    }

    // The second call applies the accepted move.
    @Redirect(method = "handleMovePlayer(Lnet/minecraft/network/protocol/game/ServerboundMovePlayerPacket;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;absMoveTo(DDDFF)V", ordinal = 1))
    private void unium$acceptFlightMove(ServerPlayer player, double x, double y, double z, float yaw, float pitch,
                                        ServerboundMovePlayerPacket packet) {
        // Entity.move can reach this position before lastGood is updated.
        if (player == this.player && packet.hasPosition() && FlightZone.qualifies(player, x, y, z)
                && (x != this.lastGoodX || y != this.lastGoodY || z != this.lastGoodZ)) {
            FlightZone.duringPacketPositionUpdate(player, x, y, z, () -> player.absMoveTo(x, y, z, yaw, pitch));
            return;
        }
        player.absMoveTo(x, y, z, yaw, pitch);
    }

    @Redirect(method = "teleport(DDDFFLjava/util/Set;)V", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;absMoveTo(DDDFF)V"))
    private void unium$teleportFlight(ServerPlayer player, double x, double y, double z, float yaw, float pitch) {
        // Positions are absolute here even for relative outgoing packets.
        if (player == this.player && FlightZone.qualifies(player, x, y, z) && FlightZone.changesPosition(player, x, y, z)
                && Float.isFinite(yaw) && Float.isFinite(pitch)
                && Level.isInSpawnableBounds(BlockPos.containing(x, y, z))) {
            FlightZone.duringPositionUpdate(player, x, y, z, () -> player.absMoveTo(x, y, z, yaw, pitch));
            return;
        }
        player.absMoveTo(x, y, z, yaw, pitch);
    }
}
