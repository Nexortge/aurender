package dev.aurender.mixin;

import dev.aurender.AurenderMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.util.Timer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Shadow private Timer timer;

    @Inject(method = "runTick", at = @At("HEAD"))
    private void aurender$tickStart(CallbackInfo ci) {
        AurenderMod.onClientTickStart();
    }

    @Inject(method = "runTick", at = @At("RETURN"))
    private void aurender$tickEnd(CallbackInfo ci) {
        AurenderMod.onClientTickEnd();
    }

    // the window is hidden for a render as soon as it exists (the loading screen comes seconds later)
    @Inject(method = "createDisplay", at = @At("RETURN"), require = 0)
    private void aurender$displayCreated(CallbackInfo ci) {
        AurenderMod.onSplashScreen();
    }

    @Inject(method = "drawSplashScreen", at = @At("HEAD"), require = 0)
    private void aurender$splash(CallbackInfo ci) {
        AurenderMod.onSplashScreen();
    }

    /** In a replay, FPS HUD mods show the frame rate the player had live. */
    @Inject(method = "getDebugFPS", at = @At("HEAD"), cancellable = true)
    private static void aurender$recordedFps(CallbackInfoReturnable<Integer> cir) {
        int fps = dev.aurender.LiveLook.debugFps();
        if (fps >= 0) {
            cir.setReturnValue(fps);
        }
    }

    /** Live look 3: while a replay ticks or draws the HUD and its screen, the game's clock reads the recording's time. */
    @Inject(method = "getSystemTime", at = @At("HEAD"), cancellable = true, require = 0)
    private static void aurender$recordedClock(CallbackInfoReturnable<Long> cir) {
        long t = dev.aurender.ReplayClock.read();
        if (t >= 0) {
            cir.setReturnValue(t);
        }
    }

    @Inject(method = "runGameLoop", at = @At("HEAD"))
    private void aurender$renderStart(CallbackInfo ci) {
        AurenderMod.onRenderStart();
    }

    @Inject(method = "runGameLoop", at = @At("RETURN"))
    private void aurender$renderEnd(CallbackInfo ci) {
        AurenderMod.onRenderEnd(timer.renderPartialTicks);
    }

    /** A replayed tick's input handling opens no screen (live look 2's sandbox; the recording's screens come from its packets). */
    @Inject(method = "displayGuiScreen", at = @At("HEAD"), cancellable = true)
    private void aurender$noScreenFromReplayedInput(net.minecraft.client.gui.GuiScreen screen, CallbackInfo ci) {
        if (dev.aurender.Inputs.refuseScreen(screen)) {
            ci.cancel();
        }
    }

    /** While a replayed frame draws: singleplayer or not as it was live (the Tab list shows by it). */
    @Inject(method = "isIntegratedServerRunning", at = @At("HEAD"), cancellable = true)
    private void aurender$recordedSingleplayer(CallbackInfoReturnable<Boolean> cir) {
        int sp = dev.aurender.Inputs.singleplayer();
        if (sp >= 0) {
            cir.setReturnValue(sp == 1);
        }
    }

    @Inject(method = "loadWorld(Lnet/minecraft/client/multiplayer/WorldClient;)V", at = @At("HEAD"))
    private void aurender$worldLoaded(WorldClient world, CallbackInfo ci) {
        if (world != null) {
            AurenderMod.onWorldLoaded(world);
        }
    }
}
