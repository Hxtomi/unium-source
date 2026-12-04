package space.yuna.boost.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.ParallelSave;

// Reads must not create missing region files.
@Mixin(RegionFileStorage.class)
public abstract class RegionFileStorageFastReadMixin {
    @Shadow @Final private Long2ObjectLinkedOpenHashMap<RegionFile> regionCache;
    @Shadow @Final private Path folder;

    @Unique private final LongOpenHashSet unium$missingRegions = new LongOpenHashSet();

    @Unique
    private boolean unium$isRegionMissing(ChunkPos pos) {
        int rx = pos.getRegionX();
        int rz = pos.getRegionZ();
        long key = ChunkPos.asLong(rx, rz);
        if (this.regionCache.containsKey(key)) return false;
        if (this.unium$missingRegions.contains(key)) {
            ParallelSave.missingReadsSkipped.incrementAndGet();
            return true;
        }
        Path path = this.folder.resolve("r." + rx + "." + rz + ".mca");
        if (!Files.exists(path)) {
            if (this.unium$missingRegions.size() >= 1024) this.unium$missingRegions.clear();
            this.unium$missingRegions.add(key);
            ParallelSave.missingReadsSkipped.incrementAndGet();
            return true;
        }
        return false;
    }

    @Inject(method = "getRegionFile", at = @At("HEAD"), require = 0)
    private void unium$clearMissing(ChunkPos pos, CallbackInfoReturnable<RegionFile> cir) {
        if (!this.unium$missingRegions.isEmpty()) {
            this.unium$missingRegions.remove(ChunkPos.asLong(pos.getRegionX(), pos.getRegionZ()));
        }
    }

    @Inject(method = "read", at = @At("HEAD"), cancellable = true, require = 0)
    private void unium$skipMissingRead(ChunkPos pos, CallbackInfoReturnable<CompoundTag> cir) {
        if (ParallelSave.fastRegionScanActive() && this.unium$isRegionMissing(pos)) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "scanChunk", at = @At("HEAD"), cancellable = true, require = 0)
    private void unium$skipMissingScan(ChunkPos pos, StreamTagVisitor visitor, CallbackInfo ci) {
        if (ParallelSave.fastRegionScanActive() && this.unium$isRegionMissing(pos)) {
            ci.cancel();
        }
    }
}
