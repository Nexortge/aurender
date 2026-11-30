package dev.aurender.mixin;

import dev.aurender.ReplayChat;
import net.minecraft.client.gui.GuiNewChat;
import org.spongepowered.asm.mixin.Dynamic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * chattweaks' Compact Chat (its method merged into GuiNewChat; priority after it) stacks lines on the computer's
 * clock: in a replay that clock reads when the packet arrived live (ReplayChat). Nothing without chattweaks.
 */
@Mixin(value = GuiNewChat.class, priority = 1500)
abstract class ChatCompactClockMixin {
    @Dynamic("added to GuiNewChat by chattweaks' ChatComponentMixin")
    @Redirect(method = "chattweaks$applyCompact", remap = false, require = 0,
            at = @At(value = "INVOKE", target = "Ljava/lang/System;currentTimeMillis()J", remap = false))
    private long aurender$recordedTime() {
        return ReplayChat.compactClock(System.currentTimeMillis());
    }
}
