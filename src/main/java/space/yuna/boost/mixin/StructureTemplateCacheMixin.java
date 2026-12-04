package space.yuna.boost.mixin;

import java.util.Map;
import java.util.function.Function;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import space.yuna.boost.StructureLocks;

// Allow warm lookups while ModernFix's soft-value map segment is locked.
@Mixin(value = StructureTemplateManager.class, priority = 900)
public abstract class StructureTemplateCacheMixin {
    @Redirect(
            method = "get(Lnet/minecraft/resources/ResourceLocation;)Ljava/util/Optional;",
            at = @At(value = "INVOKE", target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;"),
            require = 0)
    private <K, V> V unium$cachedTemplate(Map<K, V> repository, K key, Function<? super K, ? extends V> load) {
        if (!repository.getClass().getName().equals("com.google.common.cache.LocalCache")) {
            return repository.computeIfAbsent(key, load);
        }
        V cached = repository.get(key);
        StructureLocks.recordTemplateCacheHit(cached != null);
        return cached != null ? cached : repository.computeIfAbsent(key, load);
    }
}
