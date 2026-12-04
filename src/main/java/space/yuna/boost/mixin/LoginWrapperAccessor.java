package space.yuna.boost.mixin;

import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.LoginWrapper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = LoginWrapper.class, remap = false)
public interface LoginWrapperAccessor {
    @Invoker(value = "sendServerToClientLoginPacket", remap = false)
    void unium$send(ResourceLocation channel, FriendlyByteBuf data, int index, Connection connection);
}
