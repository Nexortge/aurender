package dev.aurender.mixin;

import dev.aurender.AurenderMod;
import net.minecraft.client.renderer.entity.RenderItem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The enchantment shine on items follows the replay's clock in replays and renders (see AurenderMod.glintMillis). */
@Mixin(RenderItem.class)
public abstract class RenderItemGlintMixin {
    @Redirect(method = "renderEffect", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;getSystemTime()J"), require = 0)
    private long aurender$glintClock() {
        return AurenderMod.glintMillis();
    }
}
