package dev.aurender.mixin;

import dev.aurender.LiveLook;
import net.minecraft.client.renderer.EntityRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The live look's hooks into drawing a frame (see LiveLook). Priority high, so the FOV is read after every other mod's change to it
 * (PolyZoom, FOV changers): later mixins put their code closer to the return.
 */
@Mixin(value = EntityRenderer.class, priority = 5000)
abstract class EntityRendererLookMixin {
    @Inject(method = "getFOVModifier", at = @At("RETURN"), cancellable = true)
    private void aurender$finalFov(float partialTicks, boolean useFovSetting, CallbackInfoReturnable<Float> cir) {
        float now = cir.getReturnValueF();
        float fov = LiveLook.fov(now, useFovSetting);
        if (fov != now) {
            cir.setReturnValue(fov);
        }
    }

    /** While a replay ticks or draws: the crosshair is on what it was on live (live look 2). */
    @Inject(method = "getMouseOver", at = @At("RETURN"))
    private void aurender$recordedTarget(float partialTicks, CallbackInfo ci) {
        dev.aurender.Inputs.afterMouseOver();
    }

    @Inject(method = "updateCameraAndRender",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/EntityRenderer;renderWorld(FJ)V"))
    private void aurender$beforeWorld(float partialTicks, long nanoTime, CallbackInfo ci) {
        LiveLook.beforeWorld();
    }

    @Inject(method = "updateCameraAndRender",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/EntityRenderer;renderWorld(FJ)V", shift = At.Shift.AFTER))
    private void aurender$afterWorld(float partialTicks, long nanoTime, CallbackInfo ci) {
        LiveLook.afterWorld();
    }

    /**
     * After the HUD the game closes the "gui" profiler section, then checks for a screen to draw over the frame: the
     * viewer's screen goes back right there. (A field-read target was tried first; its remapped name came out unusable.)
     */
    @Inject(method = "updateCameraAndRender",
            slice = @Slice(from = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiIngame;renderGameOverlay(F)V")),
            at = @At(value = "INVOKE", target = "Lnet/minecraft/profiler/Profiler;endSection()V", ordinal = 0), require = 0)
    private void aurender$beforeScreen(float partialTicks, long nanoTime, CallbackInfo ci) {
        LiveLook.beforeScreen(partialTicks);
    }

    @Inject(method = "updateCameraAndRender", at = @At("RETURN"))
    private void aurender$afterDraw(float partialTicks, long nanoTime, CallbackInfo ci) {
        LiveLook.afterDraw(partialTicks);
    }
}
