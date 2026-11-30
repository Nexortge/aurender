package dev.aurender;

import dev.aurender.mixin.GuiChatAccessor;
import dev.aurender.mixin.GuiSlotAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiControls;
import net.minecraft.client.gui.GuiCustomizeSkin;
import net.minecraft.client.gui.GuiDownloadTerrain;
import net.minecraft.client.gui.GuiGameOver;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.GuiLanguage;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiScreenOptionsSounds;
import net.minecraft.client.gui.GuiSlot;
import net.minecraft.client.gui.GuiSnooper;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.GuiVideoSettings;
import net.minecraft.client.gui.ScreenChatOptions;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiContainerCreative;
import net.minecraft.client.gui.inventory.GuiInventory;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The live side of the screen track (live look 3): what screen is open now, and what is in it. */
final class ScreenCapture {
    /** The vanilla settings screens a replay can rebuild (other mods' settings screens come in live look 6). */
    static final List<Class<?>> OPTIONS = Arrays.<Class<?>>asList(GuiOptions.class, GuiVideoSettings.class, GuiScreenOptionsSounds.class,
            ScreenChatOptions.class, GuiCustomizeSkin.class, GuiControls.class, GuiLanguage.class, GuiSnooper.class);

    private ScreenCapture() {
    }

    static ScreenTrack.State now(Minecraft mc) {
        GuiScreen s = mc.currentScreen;
        if (s == null || s instanceof GuiDownloadTerrain) {
            return ScreenTrack.State.NO_SCREEN;
        }
        Class<?> c = s.getClass();
        String cls = c.getName();
        if (c == GuiChat.class) {
            GuiTextField f = ((GuiChatAccessor) s).aurender$getInputField();
            if (f == null) {
                return new ScreenTrack.State(ScreenTrack.CHAT, cls, "", 0, 0, 0, 0f, 0);
            }
            return new ScreenTrack.State(ScreenTrack.CHAT, cls, f.getText(), f.getCursorPosition(), f.getSelectionEnd(), 0, 0f, 0);
        }
        if (c == GuiInventory.class) {
            return new ScreenTrack.State(ScreenTrack.INVENTORY, cls, "", 0, 0, 0, 0f, 0);
        }
        if (s instanceof GuiContainerCreative) {
            return new ScreenTrack.State(ScreenTrack.CREATIVE, cls, "", 0, 0, ((GuiContainerCreative) s).getSelectedTabIndex(), 0f, 0);
        }
        if (s instanceof GuiContainer) {
            GuiContainer g = (GuiContainer) s;
            return new ScreenTrack.State(ScreenTrack.CONTAINER, cls, "", 0, 0, 0, 0f, g.inventorySlots == null ? 0 : g.inventorySlots.windowId);
        }
        if (c == GuiIngameMenu.class) {
            return new ScreenTrack.State(ScreenTrack.PAUSE, cls, "", 0, 0, 0, 0f, 0);
        }
        if (c == GuiGameOver.class) {
            return new ScreenTrack.State(ScreenTrack.DEATH, cls, "", 0, 0, 0, 0f, 0);
        }
        if (OPTIONS.contains(c)) {
            GuiSlot list = list(s);
            float scroll = list == null ? 0f : ((GuiSlotAccessor) list).aurender$getScrolled();
            return new ScreenTrack.State(ScreenTrack.OPTIONS, cls, "", 0, 0, 0, scroll, 0);
        }
        return new ScreenTrack.State(ScreenTrack.OTHER, cls, "", 0, 0, 0, 0f, 0);
    }

    private static final Map<Class<?>, Field> LISTS = new HashMap<Class<?>, Field>();

    /** The screen's scrolling list (a settings or key list), found by its type, or null. */
    static GuiSlot list(GuiScreen s) {
        Class<?> c = s.getClass();
        Field f;
        if (LISTS.containsKey(c)) {
            f = LISTS.get(c);
        } else {
            f = null;
            for (Field x : c.getDeclaredFields()) {
                if (GuiSlot.class.isAssignableFrom(x.getType())) {
                    x.setAccessible(true);
                    f = x;
                    break;
                }
            }
            LISTS.put(c, f);
        }
        try {
            return f == null ? null : (GuiSlot) f.get(s);
        } catch (IllegalAccessException e) {
            return null;
        }
    }
}
