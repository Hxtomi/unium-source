package space.yuna.boost.mixin;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.BoostStats;

// Tree growth can cross chunk borders and force server-thread generation.
@Pseudo
@Mixin(targets = "mcjty.lostcities.worldgen.GlobalTodo", remap = false)
public abstract class LostCitiesTodoMixin {
    @Redirect(method = "executeAndClearTodo", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Ljava/util/Map;entrySet()Ljava/util/Set;", remap = false))
    private Set<Map.Entry<ChunkPos, Object>> unium$loadedOnly(Map<ChunkPos, Object> copy, ServerLevel level) {
        if (!BoostStats.lostCitiesTodo) return copy.entrySet();
        var cache = level.getChunkSource();
        return copy.entrySet().stream()
                .filter(e -> {
                    boolean loaded = unium$generatedAround(cache, e.getKey());
                    if (!loaded) BoostStats.todoDeferred.increment();
                    return loaded;
                })
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    private static boolean unium$generatedAround(net.minecraft.server.level.ServerChunkCache cache, ChunkPos c) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++)
                if (cache.getChunkNow(c.x + dx, c.z + dz) == null) return false;
        return true;
    }
}
