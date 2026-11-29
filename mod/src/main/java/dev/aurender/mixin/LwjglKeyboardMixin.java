package dev.aurender.mixin;

import dev.aurender.Inputs;
import org.lwjgl.input.Keyboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Live look 2, for mods that read the keyboard directly: while a replay ticks or draws, a key is down as it was live;
 * during a replayed tick there are no key events (they wait for the viewer). In aurender.lwjgl.mixins.json, which may
 * fail to apply without stopping the game.
 */
@Mixin(value = Keyboard.class, remap = false)
abstract class LwjglKeyboardMixin {
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$recordedKey(int key, CallbackInfoReturnable<Boolean> cir) {
        int down = Inputs.keyDown(key);
        if (down >= 0) {
            cir.setReturnValue(down == 1);
        }
    }

    @Inject(method = "next", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$noEvents(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.blockEvents()) {
            cir.setReturnValue(false);
        }
    }
}
