package space.yuna.boost.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.FlightZone;

@Mixin(BlockCollisions.class)
public abstract class FlightBlockCollisionsMixin implements FlightZone.MovementCollisionIterator {
    @Shadow @Final private CollisionContext context;
    @Shadow @Final private boolean onlySuffocatingBlocks;
    @Unique private ServerPlayer unium$movementPlayer;
    @Unique private Level unium$movementLevel;

    @Override
    public void unium$allowMovementLookup(ServerPlayer player, Level level) {
        if (!this.onlySuffocatingBlocks && this.context instanceof EntityCollisionContext entityContext
                && entityContext.getEntity() == player) {
            this.unium$movementPlayer = player;
            this.unium$movementLevel = level;
        }
    }

    @Redirect(method = "getChunk(II)Lnet/minecraft/world/level/BlockGetter;", require = 0,
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/CollisionGetter;getChunkForCollisions(II)Lnet/minecraft/world/level/BlockGetter;"))
    private BlockGetter unium$flightCollisionChunk(CollisionGetter getter, int x, int z) {
        ServerPlayer player = this.unium$movementPlayer;
        Level level = this.unium$movementLevel;
        if (player != null && getter == level && player.level() == level
                && FlightZone.qualifies(player, player.getX(), player.getY(), player.getZ())
                && FlightZone.missingForRead(level, x, z)) {
            FlightZone.skippedCollisions.increment();
            return null; // A null chunk makes BlockCollisions skip this chunk.
        }
        return getter.getChunkForCollisions(x, z);
    }
}
