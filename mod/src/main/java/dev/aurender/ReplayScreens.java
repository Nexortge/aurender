package dev.aurender;

import dev.aurender.mixin.GuiChatAccessor;
import dev.aurender.mixin.GuiOptionSliderAccessor;
import dev.aurender.mixin.GuiScreenAccessor;
import dev.aurender.mixin.GuiSlotAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiChat;
import net.minecraft.client.gui.GuiControls;
import net.minecraft.client.gui.GuiCustomizeSkin;
import net.minecraft.client.gui.GuiGameOver;
import net.minecraft.client.gui.GuiIngameMenu;
import net.minecraft.client.gui.GuiLanguage;
import net.minecraft.client.gui.GuiOptionButton;
import net.minecraft.client.gui.GuiOptionSlider;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiScreenOptionsSounds;
import net.minecraft.client.gui.GuiSlot;
import net.minecraft.client.gui.GuiSnooper;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.GuiVideoSettings;
import net.minecraft.client.gui.ScreenChatOptions;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.settings.GameSettings;
import org.lwjgl.input.Keyboard;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The replay's side of the recorded screens (live look 3): the screen the player had open, rebuilt and drawn over the
 * game with the recorded mouse. One instance is kept while the same screen stays open, so its own animations (the
 * text cursor blinking, the death screen's buttons coming on) carry on. It is never opened: it is the game's screen
 * only while the frame draws (so the chat shows as open and mods hide what they hide behind a menu, as live), it never
 * gets input, and settings screens show the recorded values on their buttons without touching the real settings.
 * <p>
 * Chests and other server windows are the ones the recorded packets opened (Replay keeps them aside), so their contents
 * are the replayed ones. Screens Aurender cannot rebuild (other mods', the creative inventory) are left out, with one
 * log line each.
 */
final class ReplayScreens {
    private final Minecraft mc = Minecraft.getMinecraft();
    private GuiScreen built;
    private ScreenTrack.State builtFor;
    private ReplayInventoryGui inventory;
    private final Set<String> skipped = new HashSet<String>();
    private final Set<String> failed = new HashSet<String>();
    /** The screen last laid out (setWorldAndResolution), at its width and height. */
    private GuiScreen sized;

    /** Forget the rebuilt screen (the replay joined its world again). */
    void reset() {
        built = null;
        builtFor = null;
        inventory = null;
        sized = null;
    }

    /**
     * The screen to draw this frame for the recorded state (built, or the one kept), sized for the GUI as it is now,
     * or null. {@code container}: the window the recorded packets have open, if any.
     */
    GuiScreen prepare(ScreenTrack.State s, GuiContainer container, int width, int height) {
        if (s == null || s.kind == ScreenTrack.NONE || failed.contains(s.cls)) {
            builtFor = null;
            return null;
        }
        GuiScreen g;
        if (s.kind == ScreenTrack.CONTAINER) {
            g = container;
        } else if (s.kind == ScreenTrack.INVENTORY) {
            if (mc.thePlayer == null) {
                return null;
            }
            if (inventory == null || inventory.player != mc.thePlayer) {
                inventory = new ReplayInventoryGui(mc.thePlayer);
            }
            g = inventory;
        } else {
            if (built == null || builtFor == null || !s.sameScreen(builtFor)) {
                built = build(s);
            }
            g = built;
        }
        builtFor = s;
        if (g == null) {
            return null;
        }
        if (g != sized || g.width != width || g.height != height) {
            // initGui of the chat switches key repeat on for typing; nothing types here
            boolean repeat = Keyboard.areRepeatEventsEnabled();
            g.setWorldAndResolution(mc, width, height);
            Keyboard.enableRepeatEvents(repeat);
            sized = g;
        }
        if (s.kind == ScreenTrack.CHAT) {
            GuiTextField f = ((GuiChatAccessor) g).aurender$getInputField();
            if (f != null && (!f.getText().equals(s.text) || f.getCursorPosition() != s.cursor || f.getSelectionEnd() != s.selEnd)) {
                f.setText(s.text);
                f.setCursorPosition(s.cursor);
                f.setSelectionPos(s.selEnd);
            }
        }
        if (s.kind == ScreenTrack.OPTIONS) {
            GuiSlot list = ScreenCapture.list(g);
            if (list != null) {
                ((GuiSlotAccessor) list).aurender$setScrolled(s.scroll);
            }
        }
        return g;
    }

    /** A new screen of the recorded kind, or null for one that is not rebuilt (logged once per class). */
    private GuiScreen build(ScreenTrack.State s) {
        GameSettings gs = mc.gameSettings;
        switch (s.kind) {
            case ScreenTrack.CHAT:
                return new GuiChat();
            case ScreenTrack.PAUSE:
                return new GuiIngameMenu();
            case ScreenTrack.DEATH:
                return new GuiGameOver();
            case ScreenTrack.OPTIONS:
                try {
                    // the class's runtime name, saved by the same game version (ScreenCapture)
                    Class<?> c = Class.forName(s.cls);
                    if (c == GuiOptions.class) return new GuiOptions(null, gs);
                    if (c == GuiVideoSettings.class) return new GuiVideoSettings(null, gs);
                    if (c == GuiScreenOptionsSounds.class) return new GuiScreenOptionsSounds(null, gs);
                    if (c == ScreenChatOptions.class) return new ScreenChatOptions(null, gs);
                    if (c == GuiCustomizeSkin.class) return new GuiCustomizeSkin(null);
                    if (c == GuiControls.class) return new GuiControls(null, gs);
                    if (c == GuiLanguage.class) return new GuiLanguage(null, gs, mc.getLanguageManager());
                    if (c == GuiSnooper.class) return new GuiSnooper(null, gs);
                } catch (Throwable t) {
                    AurenderMod.LOG.warn("[viewer] could not rebuild the settings screen " + s.cls + ": " + t);
                }
                return null;
            default:
                if (skipped.add(s.cls)) {
                    AurenderMod.LOG.info("[viewer] the recording had " + s + " open; it is not drawn (" + (s.kind == ScreenTrack.CREATIVE
                            ? "the creative inventory is not rebuilt yet" : "other mods' screens come in a later version") + ")");
                }
                return null;
        }
    }

    /**
     * Draws the screen with the mouse at (x, y) in GUI units. Settings screens first get the recorded values on
     * their buttons ({@code settings}). False when it failed (it is then left out for the rest of the replay).
     */
    boolean draw(GuiScreen g, int x, int y, float partial, Map<String, String> settings) {
        try {
            if (builtFor != null && builtFor.kind == ScreenTrack.OPTIONS && settings != null) {
                showRecordedValues(g, settings);
            }
            GlStateManager.clear(256);
            GlStateManager.pushMatrix();
            GlStateManager.color(1f, 1f, 1f, 1f);
            g.drawScreen(x, y, partial);
            GlStateManager.popMatrix();
            RenderHelper.disableStandardItemLighting();
            GlStateManager.disableLighting();
            GlStateManager.disableDepth();
            GlStateManager.enableAlpha();
            GlStateManager.color(1f, 1f, 1f, 1f);
            return true;
        } catch (Throwable t) {
            String what = builtFor == null ? g.getClass().getName() : builtFor.cls;
            AurenderMod.LOG.error("[viewer] drawing the recorded screen " + what + " failed; it is left out from here on", t);
            failed.add(what);
            if (g == built) {
                built = null;
            }
            if (g == inventory) {
                inventory = null;
            }
            return false;
        }
    }

    /** The open screen covers the middle of the picture (the crosshair is under it); the chat does not. */
    boolean coversCrosshair() {
        return builtFor != null && builtFor.kind != ScreenTrack.CHAT;
    }

    /** A replayed tick: the screen's own timers (the text cursor's blink, the death screen's buttons). */
    void tick() {
        GuiScreen g = built;
        if (g == null || builtFor == null) {
            return;
        }
        try {
            if (builtFor.kind == ScreenTrack.CHAT) {
                GuiTextField f = ((GuiChatAccessor) g).aurender$getInputField();
                if (f != null) {
                    f.updateCursorCounter();
                }
            } else if (builtFor.kind == ScreenTrack.PAUSE || builtFor.kind == ScreenTrack.DEATH) {
                g.updateScreen();
            }
        } catch (Throwable t) {
            AurenderMod.LOG.warn("[viewer] the recorded screen's tick failed: " + t);
        }
    }

    // ---- settings screens: the recorded values on the buttons ----

    private static final Map<Class<?>, List<Field>> BUTTON_FIELDS = new HashMap<Class<?>, List<Field>>();
    private static final Map<Class<?>, List<Field>> LIST_FIELDS = new HashMap<Class<?>, List<Field>>();

    /** The settings buttons and sliders get the recorded value and label (the real settings stay as they are). */
    private static void showRecordedValues(GuiScreen g, Map<String, String> settings) {
        for (GuiButton b : buttons(g)) {
            GameSettings.Options o = null;
            if (b instanceof GuiOptionSlider) {
                o = ((GuiOptionSliderAccessor) b).aurender$getOption();
                String v = o == null ? null : settings.get(o.getEnumString());
                if (v != null) {
                    ((GuiOptionSliderAccessor) b).aurender$setValue(o.normalizeValue(Float.parseFloat(v)));
                }
            } else if (b instanceof GuiOptionButton) {
                o = ((GuiOptionButton) b).returnEnumOptions();
            }
            String label = o == null ? null : settings.get(GameOptions.LABEL + o.getEnumString());
            if (label != null) {
                b.displayString = label;
            }
        }
    }

    /** The screen's buttons, and those in the rows of its list (the video settings keep theirs there). */
    static List<GuiButton> buttons(GuiScreen g) {
        List<GuiButton> out = new ArrayList<GuiButton>(((GuiScreenAccessor) g).aurender$getButtons());
        GuiSlot list = ScreenCapture.list(g);
        if (list == null) {
            return out;
        }
        try {
            for (Field lf : fields(LIST_FIELDS, list.getClass(), List.class)) {
                Object rows = lf.get(list);
                if (!(rows instanceof List)) {
                    continue;
                }
                for (Object row : (List<?>) rows) {
                    if (row == null) {
                        continue;
                    }
                    for (Field bf : fields(BUTTON_FIELDS, row.getClass(), GuiButton.class)) {
                        Object b = bf.get(row);
                        if (b instanceof GuiButton) {
                            out.add((GuiButton) b);
                        }
                    }
                }
            }
        } catch (IllegalAccessException e) {
            // not readable: the list's buttons keep the current values
        }
        return out;
    }

    /** The instance fields of {@code c} (and its superclasses below Object) whose type is {@code type}, found by type. */
    private static List<Field> fields(Map<Class<?>, List<Field>> cache, Class<?> c, Class<?> type) {
        List<Field> f = cache.get(c);
        if (f == null) {
            f = new ArrayList<Field>();
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field x : k.getDeclaredFields()) {
                    if (!Modifier.isStatic(x.getModifiers()) && type.isAssignableFrom(x.getType())) {
                        x.setAccessible(true);
                        f.add(x);
                    }
                }
            }
            cache.put(c, f);
        }
        return f;
    }
}
