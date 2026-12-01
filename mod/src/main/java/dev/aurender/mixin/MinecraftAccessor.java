package dev.aurender.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.Timer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Minecraft.class)
public interface MinecraftAccessor {
    @Accessor("timer") Timer aurender$getTimer();
    @Accessor("timer") void aurender$setTimer(Timer timer);
    @Accessor("leftClickCounter") int aurender$getLeftClickCounter();
    @Accessor("leftClickCounter") void aurender$setLeftClickCounter(int ticks);
    @Invoker("resize") void aurender$resize(int width, int height);
    /** The viewer's window framebuffer stands in for the game's for a moment each frame (ViewerFrame). */
    @Accessor("framebufferMc") @Mutable void aurender$setFramebuffer(Framebuffer framebuffer);
}
