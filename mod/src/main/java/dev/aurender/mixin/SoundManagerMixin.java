package dev.aurender.mixin;

import dev.aurender.CatchUpMute;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * While a replay fast-forwards, sounds in the world are dropped (CatchUpMute). Here rather than in SoundHandler: a far
 * sound (a firework's bang, an explosion) is queued to play a few ticks late through playDelayedSound, and the queue
 * plays it through SoundManager.playSound itself, so both ways in are covered.
 */
@Mixin(SoundManager.class)
abstract class SoundManagerMixin {
    @Inject(method = "playSound", at = @At("HEAD"), cancellable = true)
    private void aurender$muteCatchUp(ISound sound, CallbackInfo ci) {
        if (muted(sound)) {
            ci.cancel();
        }
    }

    @Inject(method = "playDelayedSound", at = @At("HEAD"), cancellable = true)
    private void aurender$muteCatchUpDelayed(ISound sound, int delay, CallbackInfo ci) {
        if (muted(sound)) {
            ci.cancel();
        }
    }

    private static boolean muted(ISound sound) {
        return CatchUpMute.active() && sound != null && sound.getAttenuationType() != ISound.AttenuationType.NONE;
    }
}
