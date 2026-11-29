package dev.aurender.mixin;

import net.minecraft.client.renderer.EntityRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Replay editor "hide the hand": no first-person hand in that render. */
@Mixin(EntityRenderer.class)
abstract class EntityRendererHandMixin {
    @Inject(method = "renderHand", at = @At("HEAD"), cancellable = true, require = 0)
    private void aurender$noHand(float partialTicks, int pass, CallbackInfo ci) {
        if (dev.aurender.AurenderMod.lookHides("hand")) {
            ci.cancel();
        }
    }
}
