package space.yuna.boost.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(RegionFileStorage.class)
public interface RegionFileStorageAccessor {
    @Invoker("getRegionFile")
    RegionFile unium$regionFile(ChunkPos pos) throws IOException;

    @Invoker("write")
    void unium$write(ChunkPos pos, CompoundTag tag) throws IOException;

    @Accessor("regionCache")
    Long2ObjectLinkedOpenHashMap<RegionFile> unium$regionCache();

    @Accessor("folder")
    Path unium$folder();

    @Accessor("sync")
    boolean unium$sync();
}
