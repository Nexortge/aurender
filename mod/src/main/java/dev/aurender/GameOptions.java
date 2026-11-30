package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.SoundCategory;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.settings.GameSettings;

import java.util.Map;
import java.util.TreeMap;

/**
 * The game's options as the settings track has them (live look 3). Each vanilla option by its own name
 * ("options.renderDistance", the name its menu label comes from), the sound volumes ("sound.master"), the resource
 * packs, and the window: its size ({@link #WIDTH}, {@link #HEIGHT}) and the GUI scale it drew with ({@link #SCALE}).
 * While a screen is open, also the label each option's button showed ({@link #LABEL} + name), so a replayed settings
 * screen shows exactly what the player saw.
 * <p>
 * Applying them ("use recorded settings") goes through the game's own setters, so the world reloads when graphics
 * or smooth lighting change, as it does in the menu. Options a replay or render must keep its own way are never
 * applied: the FOV and GUI scale (always from the recording, see LiveLook), the frame limit, VSync, framebuffers,
 * VBOs, mipmaps, 3D anaglyph and the window, and options only about input.
 */
final class GameOptions {
    static final String WIDTH = "@width", HEIGHT = "@height", SCALE = "@scale", PACKS = "resourcePacks", LABEL = "label:";

    private static final GameSettings.Options[] OPTIONS = GameSettings.Options.values();

    private GameOptions() {
    }

    private static boolean stream(GameSettings.Options o) {
        return o.getEnumString().startsWith("options.stream");
    }

    /** Never applied from a recording (see the class comment). */
    private static boolean keptAsIs(GameSettings.Options o) {
        switch (o) {
            case FOV:
            case GUI_SCALE:
            case FRAMERATE_LIMIT:
            case ENABLE_VSYNC:
            case FBO_ENABLE:
            case USE_VBO:
            case MIPMAP_LEVELS:
            case ANAGLYPH:
            case USE_FULLSCREEN:
            case TOUCHSCREEN:
            case SNOOPER_ENABLED:
            case SENSITIVITY:
            case INVERT_MOUSE:
            case REALMS_NOTIFICATIONS:
            case REDUCED_DEBUG_INFO:
                return true;
            default:
                return stream(o);
        }
    }

    /** An option that is cycled through steps (not a slider, not on/off): its step now. */
    private static int step(GameSettings gs, GameSettings.Options o) {
        switch (o) {
            case GUI_SCALE:
                return gs.guiScale;
            case PARTICLES:
                return gs.particleSetting;
            case RENDER_CLOUDS:
                return gs.clouds;
            case GRAPHICS:
                return gs.fancyGraphics ? 1 : 0;
            case AMBIENT_OCCLUSION:
                return gs.ambientOcclusion;
            case CHAT_VISIBILITY:
                return gs.chatVisibility.getChatVisibility();
            default:
                return -1;
        }
    }

    private static String value(GameSettings gs, GameSettings.Options o) {
        if (o.getEnumFloat()) {
            return Float.toString(gs.getOptionFloatValue(o));
        }
        if (o.getEnumBoolean()) {
            return Boolean.toString(gs.getOptionOrdinalValue(o));
        }
        int s = step(gs, o);
        return s < 0 ? null : Integer.toString(s);
    }

    /** The options now, with the labels when {@code labels} (a screen is open). */
    static TreeMap<String, String> capture(Minecraft mc, boolean labels) {
        GameSettings gs = mc.gameSettings;
        TreeMap<String, String> m = new TreeMap<String, String>();
        for (GameSettings.Options o : OPTIONS) {
            if (stream(o)) {
                continue;
            }
            String v = value(gs, o);
            if (v != null) {
                m.put(o.getEnumString(), v);
            }
            if (labels) {
                try {
                    m.put(LABEL + o.getEnumString(), gs.getKeyBinding(o));
                } catch (Throwable notShown) {
                    // an option whose label cannot be made here is not on any screen
                }
            }
        }
        for (SoundCategory c : SoundCategory.values()) {
            m.put("sound." + c.getCategoryName(), Float.toString(gs.getSoundLevel(c)));
        }
        m.put(PACKS, String.join("|", gs.resourcePacks));
        m.put(WIDTH, Integer.toString(mc.displayWidth));
        m.put(HEIGHT, Integer.toString(mc.displayHeight));
        m.put(SCALE, Integer.toString(new ScaledResolution(mc).getScaleFactor()));
        return m;
    }

    /** The option with this name, or null. */
    static GameSettings.Options option(String name) {
        for (GameSettings.Options o : OPTIONS) {
            if (o.getEnumString().equals(name)) {
                return o;
            }
        }
        return null;
    }

    /** While applying, the game must not write its options file (it would keep the recorded values for good). */
    static volatile boolean applying;
    private static boolean packsNoted;

    /**
     * Puts these values into the game, through its own setters (with what they redraw or reload), skipping what is
     * kept as is and what is already the same. Returns how many options changed.
     */
    static int apply(Minecraft mc, Map<String, String> values) {
        GameSettings gs = mc.gameSettings;
        int changed = 0;
        applying = true;
        try {
            for (Map.Entry<String, String> e : values.entrySet()) {
                String key = e.getKey();
                String want = e.getValue();
                try {
                    if (key.startsWith("sound.")) {
                        SoundCategory c = SoundCategory.getCategory(key.substring(6));
                        float f = Float.parseFloat(want);
                        if (c != null && gs.getSoundLevel(c) != f) {
                            gs.setSoundLevel(c, f);
                            changed++;
                        }
                        continue;
                    }
                    if (key.equals(PACKS)) {
                        if (!want.equals(String.join("|", gs.resourcePacks)) && !packsNoted) {
                            packsNoted = true;
                            AurenderMod.LOG.info("[viewer] the recording used other resource packs (" + want + "); the current ones stay (packs take seconds to load)");
                        }
                        continue;
                    }
                    GameSettings.Options o = option(key);
                    if (o == null || keptAsIs(o) || want.equals(value(gs, o))) {
                        continue;
                    }
                    if (o.getEnumFloat()) {
                        gs.setOptionFloatValue(o, Float.parseFloat(want));
                    } else if (o.getEnumBoolean()) {
                        gs.setOptionValue(o, 1);
                    } else {
                        // cycled: step on until it is the recorded one (a few steps at most)
                        for (int i = 0; i < 4 && !want.equals(value(gs, o)); i++) {
                            gs.setOptionValue(o, 1);
                        }
                    }
                    changed++;
                } catch (Throwable t) {
                    AurenderMod.LOG.warn("[viewer] could not set " + key + " to " + want + ": " + t);
                }
            }
        } finally {
            applying = false;
        }
        return changed;
    }
}
