package space.yuna.boost.mixin;

import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Aquifer.NoiseBasedAquifer.class)
public interface NoiseBasedAquiferAccessor {
    @Accessor("aquiferLocationCache")
    long[] unium$locationCache();

    @Accessor("positionalRandomFactory")
    PositionalRandomFactory unium$positionalRandom();

    @Accessor("globalFluidPicker")
    Aquifer.FluidPicker unium$globalFluidPicker();

    @Invoker("getIndex")
    int unium$getIndex(int x, int y, int z);

    @Invoker("getAquiferStatus")
    Aquifer.FluidStatus unium$getAquiferStatus(long location);
}
