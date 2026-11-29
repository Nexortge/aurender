package dev.aurender.mixin;

import dev.aurender.AurenderMod;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Marks the stretch in which the client places, breaks or uses something itself, before the server answers. */
@Mixin(PlayerControllerMP.class)
abstract class PlayerControllerMPMixin {
    @Inject(method = {"onPlayerRightClick", "onPlayerDestroyBlock", "sendUseItem"}, at = @At("HEAD"))
    private void aurender$predictStart(CallbackInfoReturnable<Boolean> cir) {
        AurenderMod.predicting(true);
    }

    @Inject(method = {"onPlayerRightClick", "onPlayerDestroyBlock", "sendUseItem"}, at = @At("RETURN"))
    private void aurender$predictEnd(CallbackInfoReturnable<Boolean> cir) {
        AurenderMod.predicting(false);
    }
}
