package dev.aurender.mixin;

import dev.aurender.AurenderMod;
import net.minecraft.client.renderer.entity.Render;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hide switch "Nametags" (settings page or a replay editor render): no name labels over entities. Priority 500: before luka's own label hooks. */
@Mixin(value = Render.class, priority = 500)
abstract class LookLabelMixin {
    @Inject(method = "renderLivingLabel", at = @At("HEAD"), cancellable = true, require = 0)
    private void aurender$hideLabel(CallbackInfo ci) {
        if (AurenderMod.lookHides("nametags")) {
            ci.cancel();
        }
    }
}
