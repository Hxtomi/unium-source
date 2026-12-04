package space.yuna.boost.mixin;

import com.mojang.datafixers.util.Pair;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.BoostStats;

@Mixin(BiomeSource.class)
public abstract class BiomeSourceMixin {
    @Shadow
    public abstract Set<Holder<Biome>> possibleBiomes();

    @Shadow
    public abstract Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler);

    @Inject(method = "findBiomeHorizontal(IIIIILjava/util/function/Predicate;Lnet/minecraft/util/RandomSource;ZLnet/minecraft/world/level/biome/Climate$Sampler;)Lcom/mojang/datafixers/util/Pair;",
            at = @At("HEAD"), cancellable = true)
    private void unium$skipLookupsWhenAllMatch(int x, int y, int z, int radius, int step, Predicate<Holder<Biome>> predicate,
                                                   RandomSource random, boolean findClosest, Climate.Sampler sampler,
                                                   CallbackInfoReturnable<Pair<BlockPos, Holder<Biome>>> cir) {
        if (!BoostStats.fastBiomeSearch) return;
        // The vanilla parameter list also defines possibleBiomes.

        if (((Object) this).getClass() != MultiNoiseBiomeSource.class || step <= 0) return;
        Set<Holder<Biome>> possible = this.possibleBiomes();
        if (possible.isEmpty()) return;
        for (Holder<Biome> h : possible) {
            if (!predicate.test(h)) {
                BoostStats.biomeSearchVanilla.incrementAndGet();
                BoostStats.reportRejected(possible, predicate);
                return;
            }
        }
        if (BoostStats.verify && random instanceof LegacyRandomSource legacy) {
            long saved = ((LegacyRandomSourceAccessor) legacy).unium$seed().get();
            Pair<BlockPos, Holder<Biome>> fast = unium$walk(x, y, z, radius, step, random, findClosest, sampler);
            long afterFast = ((LegacyRandomSourceAccessor) legacy).unium$seed().get();
            ((LegacyRandomSourceAccessor) legacy).unium$seed().set(saved);
            // Restore the random state before the vanilla comparison.
            BoostStats.pendingFast.set(new Object[]{fast, afterFast});
            return;
        }
        cir.setReturnValue(unium$walk(x, y, z, radius, step, random, findClosest, sampler));
        BoostStats.biomeSearchFast.incrementAndGet();
    }

    @Inject(method = "findBiomeHorizontal(IIIIILjava/util/function/Predicate;Lnet/minecraft/util/RandomSource;ZLnet/minecraft/world/level/biome/Climate$Sampler;)Lcom/mojang/datafixers/util/Pair;",
            at = @At("RETURN"))
    private void unium$compareInVerifyMode(int x, int y, int z, int radius, int step, Predicate<Holder<Biome>> predicate,
                                               RandomSource random, boolean findClosest, Climate.Sampler sampler,
                                               CallbackInfoReturnable<Pair<BlockPos, Holder<Biome>>> cir) {
        Object[] pending = BoostStats.pendingFast.get();
        if (pending == null) return;
        BoostStats.pendingFast.remove();
        @SuppressWarnings("unchecked")
        Pair<BlockPos, Holder<Biome>> fast = (Pair<BlockPos, Holder<Biome>>) pending[0];
        Pair<BlockPos, Holder<Biome>> vanilla = cir.getReturnValue();
        long afterVanilla = ((LegacyRandomSourceAccessor) random).unium$seed().get();
        boolean samePos = fast == null ? vanilla == null : vanilla != null && fast.getFirst().equals(vanilla.getFirst());
        boolean sameBiome = fast == null ? vanilla == null : vanilla != null && fast.getSecond().equals(vanilla.getSecond());
        boolean sameRandom = afterVanilla == (Long) pending[1];
        BoostStats.recordVerify(samePos && sameBiome && sameRandom,
                "pos " + (fast == null ? null : fast.getFirst()) + " vs " + (vanilla == null ? null : vanilla.getFirst())
                        + ", biome equal=" + sameBiome + ", random state equal=" + sameRandom);
    }

    @Unique
    private Pair<BlockPos, Holder<Biome>> unium$walk(int x, int y, int z, int radius, int step, RandomSource random,
                                                        boolean findClosest, Climate.Sampler sampler) {
        int qx = QuartPos.fromBlock(x);
        int qz = QuartPos.fromBlock(z);
        int qr = QuartPos.fromBlock(radius);
        int qy = QuartPos.fromBlock(y);
        boolean found = false;
        int bestX = 0, bestZ = 0;
        int matches = 0;
        for (int ring = findClosest ? 0 : qr; ring <= qr; ring += step) {
            for (int dz = -ring; dz <= ring; dz += step) {
                boolean edgeZ = Math.abs(dz) == ring;
                for (int dx = -ring; dx <= ring; dx += step) {
                    if (findClosest && Math.abs(dx) != ring && !edgeZ) continue;
                    int px = qx + dx;
                    int pz = qz + dz;
                    if (!found || random.nextInt(matches + 1) == 0) {
                        bestX = px;
                        bestZ = pz;
                        found = true;
                        if (findClosest) return unium$result(bestX, qy, bestZ, y, sampler);
                    }
                    ++matches;
                }
            }
        }
        return found ? unium$result(bestX, qy, bestZ, y, sampler) : null;
    }

    @Unique
    private Pair<BlockPos, Holder<Biome>> unium$result(int qx, int qy, int qz, int y, Climate.Sampler sampler) {
        return Pair.of(new BlockPos(QuartPos.toBlock(qx), y, QuartPos.toBlock(qz)), this.getNoiseBiome(qx, qy, qz, sampler));
    }
}
