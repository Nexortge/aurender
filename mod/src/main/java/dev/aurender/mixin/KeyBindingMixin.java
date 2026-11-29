package dev.aurender.mixin;

import dev.aurender.Inputs;
import net.minecraft.client.settings.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Live look 2: while a replay ticks or draws, a key binding is held as it was live, and is never pressed (see Inputs). */
@Mixin(KeyBinding.class)
abstract class KeyBindingMixin {
    @Inject(method = "isKeyDown", at = @At("HEAD"), cancellable = true)
    private void aurender$recordedHeld(CallbackInfoReturnable<Boolean> cir) {
        int held = Inputs.keyBindingDown((KeyBinding) (Object) this);
        if (held >= 0) {
            cir.setReturnValue(held == 1);
        }
    }

    @Inject(method = "isPressed", at = @At("HEAD"), cancellable = true)
    private void aurender$noPresses(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.blockPresses()) {
            cir.setReturnValue(false);
        }
    }
}
