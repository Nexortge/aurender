package dev.aurender.mixin;

import dev.aurender.AurenderMod;
import dev.aurender.Inputs;
import net.minecraft.client.multiplayer.PlayerControllerMP;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Marks the stretch in which the client places, breaks or uses something itself, before the server answers. And the
 * replay's sandbox (live look 2): while a replay runs, no action on the world gets through the player controller
 * (the replay's input handling runs on recorded inputs, which must never hit, break, place, use or click anything).
 * The sandbox hooks come first, so a cancelled action does not start the predicting stretch.
 */
@Mixin(PlayerControllerMP.class)
abstract class PlayerControllerMPMixin {
    // one hook per action, so the self-test can name what was cancelled (the method names are not readable at run time)

    @Inject(method = "clickBlock", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_clickBlock(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.sandbox("clickBlock")) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "onPlayerDamageBlock", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_onPlayerDamageBlock(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.sandbox("onPlayerDamageBlock")) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "onPlayerDestroyBlock", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_onPlayerDestroyBlock(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.sandbox("onPlayerDestroyBlock")) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "sendUseItem", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_sendUseItem(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.sandbox("sendUseItem")) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "onPlayerRightClick", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_onPlayerRightClick(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.sandbox("onPlayerRightClick")) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "interactWithEntitySendPacket", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_interactWithEntitySendPacket(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.sandbox("interactWithEntitySendPacket")) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "isPlayerRightClickingOnEntity", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_isPlayerRightClickingOnEntity(CallbackInfoReturnable<Boolean> cir) {
        if (Inputs.sandbox("isPlayerRightClickingOnEntity")) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "attackEntity", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_attackEntity(CallbackInfo ci) {
        if (Inputs.sandbox("attackEntity")) {
            ci.cancel();
        }
    }

    @Inject(method = "onStoppedUsingItem", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_onStoppedUsingItem(CallbackInfo ci) {
        if (Inputs.sandbox("onStoppedUsingItem")) {
            ci.cancel();
        }
    }

    @Inject(method = "sendEnchantPacket", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_sendEnchantPacket(CallbackInfo ci) {
        if (Inputs.sandbox("sendEnchantPacket")) {
            ci.cancel();
        }
    }

    @Inject(method = "sendSlotPacket", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_sendSlotPacket(CallbackInfo ci) {
        if (Inputs.sandbox("sendSlotPacket")) {
            ci.cancel();
        }
    }

    @Inject(method = "sendPacketDropItem", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_sendPacketDropItem(CallbackInfo ci) {
        if (Inputs.sandbox("sendPacketDropItem")) {
            ci.cancel();
        }
    }

    @Inject(method = "windowClick", at = @At("HEAD"), cancellable = true)
    private void aurender$sandbox_windowClick(CallbackInfoReturnable<ItemStack> cir) {
        if (Inputs.sandbox("windowClick")) {
            cir.setReturnValue(null);
        }
    }

    /** Live look 3: the client's own inventory click goes into the recording (after the sandbox, so never in a replay). */
    @Inject(method = "windowClick", at = @At("HEAD"), require = 0)
    private void aurender$clickStart(int windowId, int slotId, int button, int mode, net.minecraft.entity.player.EntityPlayer player,
                                     CallbackInfoReturnable<ItemStack> cir) {
        AurenderMod.windowClickStart(player);
    }

    @Inject(method = "windowClick", at = @At("RETURN"), require = 0)
    private void aurender$clickEnd(int windowId, int slotId, int button, int mode, net.minecraft.entity.player.EntityPlayer player,
                                   CallbackInfoReturnable<ItemStack> cir) {
        AurenderMod.windowClickEnd(windowId, player);
    }

    @Inject(method = {"onPlayerRightClick", "onPlayerDestroyBlock", "sendUseItem"}, at = @At("HEAD"))
    private void aurender$predictStart(CallbackInfoReturnable<Boolean> cir) {
        AurenderMod.predicting(true);
    }

    @Inject(method = {"onPlayerRightClick", "onPlayerDestroyBlock", "sendUseItem"}, at = @At("RETURN"))
    private void aurender$predictEnd(CallbackInfoReturnable<Boolean> cir) {
        AurenderMod.predicting(false);
    }
}
