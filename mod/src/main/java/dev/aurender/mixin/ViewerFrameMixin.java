package dev.aurender.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.aurender.ViewerFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The viewer's picture beside the render panel: the window is put together at the end of the frame (ViewerFrame). */
@Mixin(Minecraft.class)
abstract class ViewerFrameMixin {
    @Inject(method = "runGameLoop", at = @At("HEAD"))
    private void aurender$pinPicture(CallbackInfo ci) {
        ViewerFrame.beforeFrame();
    }

    /** Before anything paints over the finished game frame (polycompose's panel does, right before the blit). */
    @Inject(method = "runGameLoop", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/shader/Framebuffer;unbindFramebuffer()V", shift = At.Shift.AFTER))
    private void aurender$composeWindow(CallbackInfo ci) {
        ViewerFrame.compose();
    }

    @WrapOperation(method = "runGameLoop", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/shader/Framebuffer;framebufferRender(II)V"))
    private void aurender$blitWindow(Framebuffer fb, int width, int height, Operation<Void> original) {
        ViewerFrame.blit(fb, width, height, (w, h) -> original.call(fb, w, h));
    }
}
