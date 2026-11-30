package dev.aurender.mixin;

import net.minecraft.client.gui.GuiOptionSlider;
import net.minecraft.client.settings.GameSettings;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Live look 3: a replayed settings slider sits where the recorded value puts it. */
@Mixin(GuiOptionSlider.class)
public interface GuiOptionSliderAccessor {
    @Accessor("options") GameSettings.Options aurender$getOption();
    @Accessor("sliderValue") void aurender$setValue(float value);
}
