package dev.aurender.mixin;

import dev.aurender.AurenderMod;
import dev.aurender.LiveLook;
import net.minecraft.client.gui.GuiPlayerTabOverlay;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The Tab list: left out by its hide switch, and noted when drawn (the self-test compares it with live). */
@Mixin(GuiPlayerTabOverlay.class)
abstract class GuiPlayerTabOverlayMixin {
    @Inject(method = "renderPlayerlist", at = @At("HEAD"), cancellable = true)
    private void aurender$tabList(CallbackInfo ci) {
        if (AurenderMod.lookHides("tablist")) {
            ci.cancel();
        } else {
            LiveLook.tabListDrawn();
        }
    }
}
