package dev.subframe.mixin;

import dev.subframe.SubFrameMod;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Marks the stretch in which the client places, breaks or uses something itself, before the server answers. */
@Mixin(PlayerControllerMP.class)
abstract class PlayerControllerMPMixin {
    @Inject(method = {"onPlayerRightClick", "onPlayerDestroyBlock", "sendUseItem"}, at = @At("HEAD"))
    private void subframe$predictStart(CallbackInfoReturnable<Boolean> cir) {
        SubFrameMod.predicting(true);
    }

    @Inject(method = {"onPlayerRightClick", "onPlayerDestroyBlock", "sendUseItem"}, at = @At("RETURN"))
    private void subframe$predictEnd(CallbackInfoReturnable<Boolean> cir) {
        SubFrameMod.predicting(false);
    }
}
