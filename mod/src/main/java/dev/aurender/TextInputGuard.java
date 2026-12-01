package dev.aurender;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * OneClient's window (pylon) delivers typed characters only while its text input is on, which it switches with the
 * open screen: on when a screen opens, off when it closes. The replay swaps the viewer's screen out and back around
 * its ticks without opening it again, so text input could stay off and the render panel's boxes got keys but no
 * characters. While the viewer's screen is open, this puts it back on when it is off. Reflection: pylon is only
 * there on OneClient; anywhere else this does nothing.
 */
final class TextInputGuard {
    private TextInputGuard() {
    }

    private static boolean looked;
    private static Object display;
    private static Field requested;
    private static Method setActive;
    private static int restored;

    /** Called each frame while the viewer's screen is open. */
    static void keepOn() {
        if (!looked) {
            looked = true;
            try {
                Class<?> c = Class.forName("pl.tomgirl.pylon.window.DisplaySdl");
                display = c.getMethod("instance").invoke(null);
                requested = c.getDeclaredField("textInputRequested");
                requested.setAccessible(true);
                setActive = c.getMethod("setTextInputActive", boolean.class);
            } catch (Throwable t) {
                display = null; // not OneClient's window: characters arrive the usual way
            }
        }
        if (display == null) {
            return;
        }
        try {
            if (!requested.getBoolean(display)) {
                setActive.invoke(display, true);
                if (restored++ < 3) {
                    AurenderMod.LOG.info("[viewer] typing was off with the viewer open (the replay swapped its screen): switched back on");
                }
            }
        } catch (Throwable t) {
            display = null;
            AurenderMod.LOG.warn("[viewer] could not keep text input on: " + t);
        }
    }
}
