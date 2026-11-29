package dev.aurender.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Dynamic FPS writes "Dynamic FPS Disabled" over the game whenever it is off and no menu is open. Aurender switches it
 * off for replays and renders (DynamicFps), and the viewer's screen no longer counts as open while the game is drawn,
 * so that notice sat in the middle of every replay. It is left out while Aurender is the one that switched it off.
 * Nothing happens without the mod.
 */
@Pseudo
@Mixin(targets = "net.lostluma.dynamic_fps.impl.fabric.util.HudInfoRenderer", remap = false)
abstract class DynamicFpsNoticeMixin {
    @Inject(method = "renderInfo", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$noNotice(CallbackInfo ci) {
        if (dev.aurender.AurenderMod.dynamicFpsPausedByAurender()) {
            ci.cancel();
        }
    }
}
