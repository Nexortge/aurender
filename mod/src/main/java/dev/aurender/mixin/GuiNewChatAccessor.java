package dev.aurender.mixin;

import net.minecraft.client.gui.ChatLine;
import net.minecraft.client.gui.GuiNewChat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** Live look 3: the chat lines on screen (the self-test compares them, live and replayed). */
@Mixin(GuiNewChat.class)
public interface GuiNewChatAccessor {
    @Accessor("drawnChatLines") List<ChatLine> aurender$getDrawnLines();
}
