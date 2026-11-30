package dev.aurender.mixin;

import dev.aurender.Inputs;
import org.lwjgl.input.Mouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Live look 2: mouse buttons as they were live while a replay ticks or draws; no mouse events in a replayed tick. */
@Mixin(value = Mouse.class, remap = false)
abstract class LwjglMouseMixin {
    @Inject(method = "isButtonDown", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$recordedButton(int button, CallbackInfoReturnable<Boolean> cir) {
        int down = Inputs.buttonDown(button);
        if (down >= 0) {
            cir.setReturnValue(down == 1);
        }
    }

    /** Live look 3: where the mouse was, while a recorded screen draws (chat hover reads it here); the self-test's mouse live. */
    @Inject(method = "getX", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$recordedX(CallbackInfoReturnable<Integer> cir) {
        int x = Inputs.mouseX();
        if (x >= 0) {
            cir.setReturnValue(x);
        }
    }

    /** As getX. */
    @Inject(method = "getY", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$recordedY(CallbackInfoReturnable<Integer> cir) {
        int y = Inputs.mouseY();
        if (y >= 0) {
            cir.setReturnValue(y);
        }
    }

    @Inject(method = "next", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$noEvents(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.blockEvents()) {
            cir.setReturnValue(false);
        }
    }
}
