package space.yuna.boost.mixin;

import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import space.yuna.boost.NoiseShare;

@Mixin(RandomState.class)
public abstract class RandomStateShareMixin implements NoiseShare.Holder {
    @Shadow @Final private NoiseRouter router;

    @Unique private volatile NoiseShare.Router unium$share;

    @Override
    public NoiseShare.Router unium$share() {
        NoiseShare.Router r = this.unium$share;
        if (r == null) {
            synchronized (this) {
                r = this.unium$share;
                if (r == null) this.unium$share = r = NoiseShare.analyze(this.router);
            }
        }
        return r;
    }
}
