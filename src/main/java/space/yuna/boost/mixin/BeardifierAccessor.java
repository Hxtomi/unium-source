package space.yuna.boost.mixin;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.levelgen.Beardifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Beardifier.class)
public interface BeardifierAccessor {
    @Accessor("pieceIterator") ObjectListIterator<?> unium$pieces();
    @Accessor("junctionIterator") ObjectListIterator<?> unium$junctions();
}
