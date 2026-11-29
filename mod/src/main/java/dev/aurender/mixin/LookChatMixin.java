package dev.aurender.mixin;

import dev.aurender.AurenderMod;
import net.minecraft.client.gui.GuiNewChat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hide switch "Chat" (settings page or a replay editor render). Priority 500: before luka's chat features. */
@Mixin(value = GuiNewChat.class, priority = 500)
abstract class LookChatMixin {
    @Inject(method = "drawChat", at = @At("HEAD"), cancellable = true, require = 0)
    private void aurender$hideChat(CallbackInfo ci) {
        if (AurenderMod.lookHides("chat")) {
            ci.cancel();
        }
    }
}
