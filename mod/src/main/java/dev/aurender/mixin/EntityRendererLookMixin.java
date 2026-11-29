package dev.aurender.mixin;

import dev.aurender.LiveLook;
import net.minecraft.client.renderer.EntityRenderer;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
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

    /** The second read of currentScreen is the "is there a screen to draw over the frame?" check. */
    @Inject(method = "updateCameraAndRender",
            at = @At(value = "FIELD", target = "Lnet/minecraft/client/Minecraft;currentScreen:Lnet/minecraft/client/gui/GuiScreen;",
                    opcode = Opcodes.GETFIELD, ordinal = 1), require = 0)
    private void aurender$beforeScreen(float partialTicks, long nanoTime, CallbackInfo ci) {
        LiveLook.beforeScreen();
    }

    @Inject(method = "updateCameraAndRender", at = @At("RETURN"))
    private void aurender$afterDraw(float partialTicks, long nanoTime, CallbackInfo ci) {
        LiveLook.afterDraw();
    }
}
