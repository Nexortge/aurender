package dev.aurender.mixin;

import net.minecraft.client.renderer.ItemRenderer;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(ItemRenderer.class)
public interface ItemRendererAccessor {
    @Accessor("itemToRender") ItemStack aurender$getItemToRender();
    @Accessor("equippedProgress") float aurender$getEquippedProgress();
}
