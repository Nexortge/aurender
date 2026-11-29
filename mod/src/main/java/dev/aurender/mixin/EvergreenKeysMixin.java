package dev.aurender.mixin;

import dev.aurender.Inputs;
import net.minecraft.client.settings.KeyBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * EvergreenHUD's keystrokes ask the operating system's input layer (SDL) whether a binding's key is down, past both
 * the key binding and LWJGL, so in a replay they lit up with the viewer's keys. While a replay draws they get the
 * recorded binding instead. Only applies when EvergreenHUD is installed (aurender.lwjgl.mixins.json).
 */
@Pseudo
@Mixin(targets = "org.polyfrost.evergreenhud.client.utils.UtilsKt", remap = false)
abstract class EvergreenKeysMixin {
    @Inject(method = "isHeld", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$recordedHeld(KeyBinding kb, CallbackInfoReturnable<Boolean> cir) {
        int held = Inputs.keyBindingDown(kb);
        if (held >= 0) {
            cir.setReturnValue(held == 1);
        }
    }
}
