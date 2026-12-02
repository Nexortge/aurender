package dev.aurender;

import androidx.compose.runtime.Composer;
import net.minecraft.client.settings.KeyBinding;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.polyfrost.oneconfig.api.ui.v1.platform.OneConfigComposeScreen;

/**
 * The viewer's screen: keeps game input away from the replayed world, draws the timeline (ViewerTimeline) and holds the
 * render panel (ViewerPanel, a OneConfig Compose screen in the player's theme). The picture sits left of the panel
 * (ViewerFrame). Keys the panel doesn't take are the viewer's; Esc opens the viewer menu, or cancels a render.
 */
final class ViewerScreen extends OneConfigComposeScreen {
    /** OneClient's (SDL) key number for Esc, as Compose screens get keys. */
    private static final int SDL_ESCAPE = 41;

    private final ViewerTimeline timeline = new ViewerTimeline();
    /**
     * Drawn every frame (Continuous), so the panel never shows an old picture of itself: much of what it shows comes
     * from outside Compose (the replay, the render's progress; see ViewerPanel.poll).
     */
    ViewerScreen() {
        super(org.polyfrost.oneconfig.internal.legacy.chat.Component.empty(), null, RenderMode.Continuous);
    }

    /** When the panel last looked at the values it shows from outside Compose (ViewerPanel.poll). */
    private long lastPoll;
    /** The key event being handled reached the viewer's keys: neither the panel nor a text box took it. */
    private boolean keyLeftOver;

    @Override
    public void Content(Composer composer, int changed) {
        ViewerPanel.INSTANCE.Content(composer, 0);
    }

    // a plain screen over the picture: no blur, panorama or dimming behind it, and it stays open on Esc
    @Override
    public boolean getBlurBackground() {
        return false;
    }

    @Override
    public boolean getPanoramaBackground() {
        return false;
    }

    @Override
    public boolean getDimBackground() {
        return false;
    }

    @Override
    public boolean getCloseOnEscape() {
        return false;
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    /** The panel keeps its state (open sections, scroll) while a menu is open over the viewer. */
    @Override
    protected boolean getRetainsScene() {
        return true;
    }

    // ---- drawing ----

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        Replay r = Replay.active;
        if (r != null && r.drawingOwnFrame()) {
            return; // the replay drawing its own frame: nothing of the viewer belongs in it
        }
        ViewerPanel.frame();
        TextInputGuard.keepOn();
        long now = System.nanoTime();
        if (now - lastPoll > 200_000_000L) {
            lastPoll = now;
            ViewerPanel.poll();
        }
        if (!ViewerFrame.framing()) {
            // full-window picture (no game framebuffers): the preview over it, then the timeline, in the screen's own units
            if (PreviewFrame.replacesPicture()) {
                int[] box = new int[4];
                ViewerFrame.fit(PreviewFrame.width(), PreviewFrame.height(), 0, 0, width, height, box);
                drawRect(0, 0, width, height, 0xFF000000);
                PreviewFrame.draw(box[0], box[1], box[2], box[3]);
            }
            timeline.draw(mc, width, mouseX, mouseY);
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    /** The timeline across {@code width} GUI units of the window (ViewerFrame puts the window together). */
    void drawTimeline(net.minecraft.client.Minecraft mc, int width, int mouseX, int mouseY) {
        timeline.draw(mc, width, mouseX, mouseY);
    }

    // ---- mouse ----

    @Override
    public void handleMouseInput() {
        int ex = Mouse.getEventX(), ey = Mouse.getEventY();
        int button = Mouse.getEventButton();
        boolean down = Mouse.getEventButtonState();
        int wheel = Mouse.getEventDWheel();
        int[] g = ViewerFrame.framing() ? ViewerFrame.guiMouse(mc, ex, ey)
                : new int[]{ex * width / Math.max(1, mc.displayWidth), height - ey * height / Math.max(1, mc.displayHeight) - 1};
        if (timeline.dragging()) {
            if (button == 0 && !down) {
                timeline.release();
            } else {
                timeline.move(g[0]);
            }
            return;
        }
        boolean overPanel = ViewerFrame.overPanel(ex);
        if (!overPanel && button == 0 && down && timeline.press(g[0], g[1])) {
            ViewerPanel.dropFocus(); // a click on the bar is outside any box too
            return;
        }
        if (!overPanel && wheel != 0 && timeline.onBar(g[0], g[1])) {
            timeline.zoom(g[0], wheel);
            return;
        }
        super.handleMouseInput();
    }

    // ---- keys ----

    /**
     * The panel gets each key first; what it leaves goes to the viewer's keys (keyTyped). The game reports key presses
     * to other mods (their hotkeys, HUD editors, ...) only while no screen is open, and this screen is always open, so
     * a key nobody here took is passed on the way the game would: the key binding state. (The game's own keys, F2 and
     * the like, are handled by the Compose screen itself: its key handling ends with the game's dispatchKeypresses.)
     */
    @Override
    public void handleKeyboardInput() {
        keyLeftOver = false;
        super.handleKeyboardInput();
        try {
            int key = Keyboard.getEventKey() == 0 ? Keyboard.getEventCharacter() + 256 : Keyboard.getEventKey();
            boolean down = Keyboard.getEventKeyState();
            if (!down) {
                KeyBinding.setKeyBindState(key, false); // a release always, so nothing stays held
            } else if (keyLeftOver) {
                KeyBinding.setKeyBindState(key, true);
                KeyBinding.onTick(key);
            }
        } catch (Throwable t) {
            AurenderMod.LOG.warn("Could not pass a key press on to other mods: " + t);
        }
    }

    /**
     * Each key press, before the panel sees it: Esc is the viewer menu (or the end of a render), and unless a text box
     * in the panel has the keyboard, the viewer's keys come first (the panel would otherwise move its focus with Tab
     * and press its focused button with Space).
     */
    @Override
    protected boolean handleKeyPressed(int key, int modifiers) {
        Replay r = Replay.active;
        if (key == SDL_ESCAPE) {
            if (ViewerPanel.closeDialog()) {
                return true; // Esc closes an open dialog (the menu, the large-render check) first
            }
            if (r != null && r.rendering()) {
                r.cancelRender();
            } else if (r != null) {
                ViewerPanel.openMenu();
            }
            return true;
        }
        if (ViewerPanel.typing() || !viewerKey(Keyboard.getEventCharacter(), Keyboard.getEventKey())) {
            return false;
        }
        keyLeftOver = true;
        return true;
    }

    /** A key neither the panel nor the viewer took. */
    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        keyLeftOver = true;
    }

    /** The viewer's own keys; false when {@code keyCode} isn't one of them. */
    private boolean viewerKey(char typedChar, int keyCode) {
        Replay r = Replay.active;
        if (r == null || !r.isPreview()) {
            return false;
        }
        long step = isShiftKeyDown() ? 5_000_000_000L : 1_000_000_000L;
        if (keyCode == Keyboard.KEY_TAB) {
            ViewerPanel.toggle();
        } else if (keyCode == AurenderMod.clientMenuKey) {
            r.releaseForClientMenu();
        } else if (keyCode == Keyboard.KEY_SPACE) {
            r.togglePause();
        } else if (keyCode == Keyboard.KEY_R) {
            r.restartPreview();
        } else if (keyCode == Keyboard.KEY_I) {
            r.setRange(r.posNs(), r.rangeActive() ? Math.max(r.outNs(), r.posNs() + 200_000_000L) : r.totalNs());
        } else if (keyCode == Keyboard.KEY_O) {
            long out = r.outPointHere();
            r.setRange(r.rangeActive() ? Math.min(r.inNs(), out - 200_000_000L) : 0, out);
        } else if (keyCode == Keyboard.KEY_COMMA || typedChar == ',') {
            r.stepFrame(-1);
        } else if (keyCode == Keyboard.KEY_PERIOD || typedChar == '.') {
            r.stepFrame(1);
        } else if (keyCode == Keyboard.KEY_X) {
            r.clearRange();
        } else if (keyCode == Keyboard.KEY_L) {
            r.toggleLoop();
        } else if (keyCode == Keyboard.KEY_LEFT) {
            r.seekRel(r.posNs() - step);
        } else if (keyCode == Keyboard.KEY_RIGHT) {
            r.seekRel(r.posNs() + step);
        } else if (keyCode == Keyboard.KEY_K || keyCode == Keyboard.KEY_J) {
            long now = r.posNs() + (keyCode == Keyboard.KEY_J ? -2_000_000_000L : 4_000_000_000L);
            KillMarks.Kill pick = null;
            for (KillMarks.Kill k : r.kills()) {
                if (keyCode == Keyboard.KEY_K && k.ns > now && pick == null) pick = k;
                if (keyCode == Keyboard.KEY_J && k.ns < now) pick = k;
            }
            if (pick != null) r.seekRel(Math.max(0, pick.ns - 3_000_000_000L));
        } else if (keyCode == Keyboard.KEY_HOME) {
            r.seekRel(0);
        } else {
            return false;
        }
        return true;
    }
}
