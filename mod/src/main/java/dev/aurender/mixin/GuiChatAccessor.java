package dev.aurender.mixin;

import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiTextField;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Live look 3: the chat being typed (recorded, and put into the replay's chat screen). */
@Mixin(GuiChat.class)
public interface GuiChatAccessor {
    @Accessor("inputField") GuiTextField aurender$getInputField();
}
