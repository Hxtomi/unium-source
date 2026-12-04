package space.yuna.boost.mixin;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import it.unimi.dsi.fastutil.objects.ObjectLists;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.BeardFilter;

// YUNG's extra terms keep separate lists. Iterators stay local to this beardifier.
@Mixin(Beardifier.class)
public abstract class BeardifierFilterMixin {
    @Shadow @Final protected ObjectListIterator<Beardifier.Rigid> pieceIterator;
    @Shadow @Final protected ObjectListIterator<JigsawJunction> junctionIterator;

    @Unique private Beardifier.Rigid[] unium$rigids;
    @Unique private JigsawJunction[] unium$junctions;
    @Unique private long unium$pieceRegion = Long.MIN_VALUE, unium$junctionRegion = Long.MIN_VALUE;
    @Unique private ObjectListIterator<Beardifier.Rigid> unium$pieceIt;
    @Unique private ObjectListIterator<JigsawJunction> unium$junctionIt;
    @Unique private ObjectArrayList<Beardifier.Rigid> unium$keptRigids;
    @Unique private ObjectArrayList<JigsawJunction> unium$keptJunctions;
    @Unique private int unium$pendingRegions, unium$pendingKept, unium$pendingDropped;

    @Redirect(method = "compute", require = 0,
            at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, target = "Lnet/minecraft/world/level/levelgen/Beardifier;pieceIterator:Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
    private ObjectListIterator<Beardifier.Rigid> unium$regionPieces(Beardifier self, DensityFunction.FunctionContext context) {
        ObjectListIterator<Beardifier.Rigid> read = this.pieceIterator;
        if (!BeardFilter.ENABLED) return read;
        Beardifier.Rigid[] rigids = this.unium$rigids;
        if (rigids == null) {
            ObjectArrayList<Beardifier.Rigid> all = new ObjectArrayList<>();
            while (read.hasNext()) all.add(read.next());
            read.back(Integer.MAX_VALUE);
            this.unium$rigids = rigids = all.toArray(new Beardifier.Rigid[0]);
        }
        if (rigids.length == 0) return ObjectLists.<Beardifier.Rigid>emptyList().iterator();
        int x = context.blockX(), y = context.blockY(), z = context.blockZ();
        long region = BeardFilter.region(x, y, z);
        if (region == this.unium$pieceRegion) return this.unium$pieceIt;
        int bx = x & ~3, by = y & ~7, bz = z & ~3;
        ObjectArrayList<Beardifier.Rigid> kept = this.unium$keptRigids;
        if (kept == null) this.unium$keptRigids = kept = new ObjectArrayList<>(Math.min(8, rigids.length));
        else kept.clear();
        for (Beardifier.Rigid r : rigids) {
            if (BeardFilter.keep(r, bx, by, bz)) kept.add(r);
            else if (BeardFilter.CHECK) BeardFilter.checkDropped(r, bx, by, bz);
        }
        int ks = kept.size();
        this.unium$pendingRegions++;
        this.unium$pendingKept += ks;
        this.unium$pendingDropped += rigids.length - ks;
        if (this.unium$pendingRegions >= 64) {
            BeardFilter.regions.add(this.unium$pendingRegions);
            BeardFilter.kept.add(this.unium$pendingKept);
            BeardFilter.dropped.add(this.unium$pendingDropped);
            this.unium$pendingRegions = this.unium$pendingKept = this.unium$pendingDropped = 0;
        }
        this.unium$pieceRegion = region;
        return this.unium$pieceIt = ks == 0 ? ObjectLists.<Beardifier.Rigid>emptyList().iterator() : kept.iterator();
    }

    @Redirect(method = "compute", require = 0,
            at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, target = "Lnet/minecraft/world/level/levelgen/Beardifier;junctionIterator:Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"))
    private ObjectListIterator<JigsawJunction> unium$regionJunctions(Beardifier self, DensityFunction.FunctionContext context) {
        ObjectListIterator<JigsawJunction> read = this.junctionIterator;
        if (!BeardFilter.ENABLED) return read;
        JigsawJunction[] junctions = this.unium$junctions;
        if (junctions == null) {
            ObjectArrayList<JigsawJunction> all = new ObjectArrayList<>();
            while (read.hasNext()) all.add(read.next());
            read.back(Integer.MAX_VALUE);
            this.unium$junctions = junctions = all.toArray(new JigsawJunction[0]);
        }
        if (junctions.length == 0) return ObjectLists.<JigsawJunction>emptyList().iterator();
        int x = context.blockX(), y = context.blockY(), z = context.blockZ();
        long region = BeardFilter.region(x, y, z);
        if (region == this.unium$junctionRegion) return this.unium$junctionIt;
        int bx = x & ~3, by = y & ~7, bz = z & ~3;
        ObjectArrayList<JigsawJunction> kept = this.unium$keptJunctions;
        if (kept == null) this.unium$keptJunctions = kept = new ObjectArrayList<>(Math.min(8, junctions.length));
        else kept.clear();
        for (JigsawJunction j : junctions) {
            if (BeardFilter.keep(j, bx, by, bz)) kept.add(j);
            else if (BeardFilter.CHECK) BeardFilter.checkDropped(j, bx, by, bz);
        }
        int ks = kept.size();
        this.unium$pendingKept += ks;
        this.unium$pendingDropped += junctions.length - ks;
        this.unium$junctionRegion = region;
        return this.unium$junctionIt = ks == 0 ? ObjectLists.<JigsawJunction>emptyList().iterator() : kept.iterator();
    }
}
