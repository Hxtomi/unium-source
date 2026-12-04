package space.yuna.boost.mixin;

import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import space.yuna.boost.TagKeyFast;

@Mixin(TagKey.class)
public abstract class TagKeyMixin implements TagKeyFast.Access {
    @Shadow
    @Final
    private ResourceKey<? extends Registry<?>> registry;

    @Unique
    private int unium$id;

    @Override
    public int unium$tagId() {
        return this.unium$id;
    }

    @Override
    public int unium$ensureTagId() {
        int id = this.unium$id;
        if (id != 0) return id;
        synchronized (this) {
            id = this.unium$id;
            if (id == 0) {
                id = TagKeyFast.nextId(this.registry);
                this.unium$id = id;
            }
            return id;
        }
    }

    @Inject(method = "create", at = @At("RETURN"))
    private static void unium$assignTagId(ResourceKey<? extends Registry<?>> registry, ResourceLocation location,
                                          CallbackInfoReturnable<TagKey<?>> cir) {
        if (TagKeyFast.REQUESTED) {
            TagKey<?> key = cir.getReturnValue();
            if (key != null) ((TagKeyFast.Access) (Object) key).unium$ensureTagId();
        }
    }
}
