package dev.aurender.mixin;

import dev.aurender.AurenderMod;
import net.minecraft.client.gui.GuiIngame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GuiIngame.class)
abstract class GuiIngameMixin {
    /** First, before a hide switch may cancel the HUD: what the self-test notes about this HUD draw starts afresh. */
    @Inject(method = "renderGameOverlay", at = @At("HEAD"))
    private void aurender$hudStarted(float partialTick, CallbackInfo ci) {
        dev.aurender.LiveLook.hudStarted();
    }

    @Inject(method = "renderGameOverlay", at = @At("RETURN"))
    private void aurender$indicator(float partialTick, CallbackInfo ci) {
        AurenderMod.renderIndicator();
        AurenderMod.drawRecordedContainer(partialTick);
    }

    @Inject(method = "showCrosshair", at = @At("RETURN"))
    private void aurender$crosshairProbe(CallbackInfoReturnable<Boolean> cir) {
        AurenderMod.probeCrosshair(cir.getReturnValue());
    }

    @Inject(method = "showCrosshair", at = @At("HEAD"), cancellable = true)
    private void aurender$crosshair(CallbackInfoReturnable<Boolean> cir) {
        if (AurenderMod.shouldCancelCrosshair()) {
            cir.setReturnValue(false);
        }
    }

    /** Hide switch "HUD" (settings page or a replay editor render): nothing of the in-game overlay (the hand stays). */
    @Inject(method = "renderGameOverlay", at = @At("HEAD"), cancellable = true, require = 0)
    private void aurender$hideHud(CallbackInfo ci) {
        if (AurenderMod.lookHides("hud")) {
            ci.cancel();
        }
    }

    /** Hide switch "Scoreboard" (in a replay editor render luka's Scoreboard module is switched off too). */
    @Inject(method = "renderScoreboard", at = @At("HEAD"), cancellable = true, require = 0)
    private void aurender$hideScoreboard(CallbackInfo ci) {
        if (AurenderMod.lookHides("scoreboard")) {
            ci.cancel();
        }
    }
}
