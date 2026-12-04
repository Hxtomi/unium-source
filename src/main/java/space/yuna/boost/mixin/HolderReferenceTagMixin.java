package space.yuna.boost.mixin;

import java.util.Collection;
import java.util.Set;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import space.yuna.boost.BoostStats;
import space.yuna.boost.TagKeyFast;

@Mixin(Holder.Reference.class)
public abstract class HolderReferenceTagMixin<T> {
    @Shadow
    private Set<TagKey<T>> tags;

    @Unique
    private ResourceKey<?> unium$tagRegistry;
    @Unique
    private long[] unium$tagBits = TagKeyFast.EMPTY;

    @Unique
    private volatile Set<TagKey<T>> unium$bitsFor;

    @Inject(method = "bindTags", at = @At("TAIL"))
    private void unium$buildTagBits(Collection<TagKey<T>> boundInput, CallbackInfo ci) {
        // Invalidate before rebuilding so readers fall back to the tag set.
        this.unium$bitsFor = null;
        if (!TagKeyFast.enabled()) return;
        Set<TagKey<T>> bound = this.tags;
        if (bound == null) return;
        if (bound.isEmpty()) {
            this.unium$tagRegistry = null;
            this.unium$tagBits = TagKeyFast.EMPTY;
            this.unium$bitsFor = bound;
            return;
        }
        ResourceKey<?> reg = null;
        int maxId = 0;
        for (TagKey<T> t : bound) {
            if (t == null) return;
            int id = ((TagKeyFast.Access) (Object) t).unium$tagId();
            if (id <= 0) return; // Non-interned tags need the original set lookup.
            if (reg == null) reg = t.registry();
            else if (reg != t.registry()) return;
            if (id > maxId) maxId = id;
        }
        long[] bits = new long[(maxId >>> 6) + 1];
        for (TagKey<T> t : bound) {
            int id = ((TagKeyFast.Access) (Object) t).unium$tagId();
            bits[id >>> 6] |= 1L << id;
        }
        this.unium$tagRegistry = reg;
        this.unium$tagBits = bits;
        this.unium$bitsFor = bound;
    }

    @Redirect(method = "is(Lnet/minecraft/tags/TagKey;)Z", at = @At(value = "INVOKE",
            target = "Ljava/util/Set;contains(Ljava/lang/Object;)Z"))
    private boolean unium$fastIsTag(Set<TagKey<T>> snapshot, Object obj) {
        if (this.unium$bitsFor != snapshot || obj == null) return snapshot.contains(obj);
        long[] bits = this.unium$tagBits;
        if (bits.length == 0) {
            if (BoostStats.verify) TagKeyFast.verify(false, snapshot.contains(obj), (TagKey<?>) obj);
            return false;
        }
        TagKey<?> tag = (TagKey<?>) obj;
        int id = ((TagKeyFast.Access) (Object) tag).unium$tagId();
        if (id > 0 && tag.registry() == this.unium$tagRegistry) {
            int word = id >>> 6;
            boolean result = word < bits.length && (bits[word] & (1L << id)) != 0L;
            if (BoostStats.verify) TagKeyFast.verify(result, snapshot.contains(obj), tag);
            return result;
        }
        return snapshot.contains(obj);
    }
}
