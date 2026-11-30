package dev.aurender;

import dev.aurender.mixin.GuiNewChatAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ChatLine;
import net.minecraft.client.gui.GuiNewChat;

import java.util.ArrayList;
import java.util.List;

/**
 * The chat in a replay (live look 3). Every start (the viewer opening, a restart, a seek back, a render, each diff)
 * joins the recorded world again and plays its packets from the start; the chat, and what chat mods remember about
 * it, was never cleared in between, so the same lines came again and chattweaks' Compact Chat counted them up ("was
 * killed by X (15)" where live showed it once). Each start now clears it the way the game does when you leave a world;
 * chattweaks hooks that clear and forgets its counts too (checked in its code, 1.2.4), and is also reset by name in
 * case that hook ever goes. The player's own sent messages (the up arrow) are kept.
 * <p>
 * Compact Chat stacks a line when the same one came less than its time window ago, on the computer's clock. In a
 * replay the packets come at another pace (all at once before the start, slower in a render), so while the replay
 * applies a packet that clock reads the time the packet arrived live (see ChatCompactClockMixin).
 */
public final class ReplayChat {
    /** The live time (epoch ms) of the recorded packet being applied, or -1. */
    static volatile long packetWallMs = -1;
    /** Compact Chat's clock was asked in a replay at least once (its hook applied). */
    static boolean compactClockUsed;
    private static boolean resetByNameFailed;

    private ReplayChat() {
    }

    static void reset(Minecraft mc) {
        GuiNewChat chat = mc.ingameGUI.getChatGUI();
        List<String> sent = new ArrayList<String>(chat.getSentMessages());
        chat.clearChatMessages();
        if (chat.getSentMessages().isEmpty()) {
            chat.getSentMessages().addAll(sent);
        }
        try {
            // by name: chattweaks' own classes keep their names at run time (only Minecraft's are renamed)
            Class.forName("org.polyfrost.chattweaks.features.CompactChat").getMethod("clear").invoke(null);
        } catch (ClassNotFoundException notInstalled) {
            // no chattweaks
        } catch (Throwable t) {
            if (!resetByNameFailed) {
                resetByNameFailed = true;
                AurenderMod.LOG.warn("[viewer] could not reset chattweaks' Compact Chat by name (the chat clear should still reset it): " + t);
            }
        }
    }

    /** Compact Chat's System.currentTimeMillis(): the live time of the packet a replay is applying, else the real one. */
    public static long compactClock(long real) {
        long w = packetWallMs;
        if (w >= 0) {
            compactClockUsed = true;
            return w;
        }
        return real;
    }

    /** The newest chat lines on screen, newest first, joined with " | " (the self-test compares them). */
    static String shownLines(Minecraft mc, int n) {
        StringBuilder b = new StringBuilder();
        try {
            List<ChatLine> lines = ((GuiNewChatAccessor) mc.ingameGUI.getChatGUI()).aurender$getDrawnLines();
            for (int i = 0; i < Math.min(n, lines.size()); i++) {
                b.append(i == 0 ? "" : " | ").append(lines.get(i).getChatComponent().getUnformattedText());
            }
        } catch (Throwable t) {
            return "?";
        }
        return b.toString();
    }
}
