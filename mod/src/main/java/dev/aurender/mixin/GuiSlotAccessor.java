package dev.aurender.mixin;

import net.minecraft.client.gui.GuiSlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Live look 3: how far a settings list is scrolled. */
@Mixin(GuiSlot.class)
public interface GuiSlotAccessor {
    @Accessor("amountScrolled") float aurender$getScrolled();
    @Accessor("amountScrolled") void aurender$setScrolled(float scrolled);
}
