package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Mouse;

/**
 * The hooks into the game's drawing that the live look needs. While playing: the final FOV each frame, for the
 * recording. While a replay is shown or rendered: the recorded F5 view, FOV and FPS counter instead of the game's own,
 * and the viewer's screen out of the way while the world, the hand and the HUD are drawn, so every mod that checks
 * "is a menu open?" (item-use poses, menu blur, hide-in-menus HUDs) draws as it did live. Only the drawing is affected,
 * never the tick.
 */
public final class LiveLook {
    /** The FOV the game's FOV calculation last returned, for the world and for the hand (NaN before the first). */
    private static float worldFov = Float.NaN, handFov = Float.NaN;
    /** The viewer's screen while it is out of the way for the world draw, or null. */
    private static GuiScreen hidden;
    private static int appliedView = -1;
    private static boolean restoreMissed;
    /** Whether a screen counted as open when the world and hand were last drawn. */
    private static boolean screenWhileDrawing;
    /**
     * The self-test's "before" diff: the replay runs as before live look 3 (no recorded screens, mouse or cursor arrow,
     * the GUI scale and the game's clock not from the recording, settings only as the recording starts). Recording is
     * not affected.
     */
    static boolean oldBehaviour;
    /** The player's GUI scale while a replayed frame draws with the recorded one (-1: not swapped). */
    private static int savedGuiScale = -1;
    /** The rebuilt recorded screen: the game's screen while the replayed frame draws, until it is drawn itself. */
    private static GuiScreen recordedScreen;
    /** What the last replayed frame drew (the self-test compares it with live): screen, mouse, typed chat, GUI scale. */
    private static String drawnScreen = "none", drawnMouse = "", drawnInput = "";
    private static int drawnScale;
    /** The mouse when the live frame was drawn (LWJGL: pixels from the window's bottom left). */
    private static int liveMouseX, liveMouseY;
    /**
     * The Tab list was drawn in the last HUD draw, so it is on the screen: HUD caches (Polydium) skip the HUD on most
     * frames and show the last one again.
     */
    private static boolean tabDrawn;

    private LiveLook() {
    }

    /** The look the replay is showing now, or null when no replay is drawn (or it recorded none). */
    private static LookTrack.Look replayed() {
        Replay r = Replay.active;
        return r == null ? null : r.shownLook();
    }

    /** At the return of EntityRenderer#getFOVModifier, after every mod's change: the final FOV (the recorded one in a replay). */
    public static float fov(float value, boolean world) {
        LookTrack.Look l = replayed();
        if (l != null) {
            float recorded = world ? l.worldFov : l.handFov;
            if (!Float.isNaN(recorded)) {
                value = recorded;
            }
        }
        if (world) {
            worldFov = value;
        } else {
            handFov = value;
        }
        return value;
    }

    /** Minecraft#getDebugFPS (FPS HUD mods read it): the recorded counter in a replay, else -1 for the game's own. */
    public static int debugFps() {
        LookTrack.Look l = replayed();
        return l == null ? -1 : l.fps;
    }

    /**
     * Right before the world is drawn (viewer and renders): the recorded view, the viewer's screen put aside, and the
     * recorded inputs for everything the world, the hand and the HUD read (until the viewer's screen draws).
     */
    public static void beforeWorld() {
        Replay r = Replay.active;
        if (r == null) {
            // the mouse this frame draws with (it is read again only after the frame is shown)
            liveMouseX = Mouse.getX();
            liveMouseY = Mouse.getY();
            return;
        }
        // the world and its chunks never draw on the recorded clock (in case the hook after the HUD was missed)
        ReplayClock.exit();
        Inputs.beginDraw(r.shownInput());
        Minecraft mc = Minecraft.getMinecraft();
        LookTrack.Look l = r.shownLook();
        if (l != null) {
            if (mc.gameSettings.thirdPersonView != l.view || appliedView != l.view) {
                mc.gameSettings.thirdPersonView = l.view;
                appliedView = l.view;
                mc.renderGlobal.setDisplayListEntitiesDirty();
            }
            // the F3 screen shows the counter from this text, not from getDebugFPS
            if (mc.debug != null) {
                mc.debug = mc.debug.replaceFirst("^\\d+ fps", l.fps + " fps");
            }
        }
        if (hidden == null && mc.currentScreen != null && mc.currentScreen == r.screen()) {
            hidden = mc.currentScreen;
            mc.currentScreen = null;
        }
        if (oldBehaviour) {
            return;
        }
        // live look 3: the GUI scale the player had, grown with the picture
        java.util.Map<String, String> settings = r.shownSettings();
        int liveScale = settings == null ? 0 : SettingsTrack.number(settings, GameOptions.SCALE, 0);
        if (liveScale > 0 && savedGuiScale < 0) {
            savedGuiScale = mc.gameSettings.guiScale;
            mc.gameSettings.guiScale = ScreenTrack.guiScale(liveScale, SettingsTrack.number(settings, GameOptions.HEIGHT, mc.displayHeight), mc.displayHeight);
        }
        // and the screen the player had open: the game's screen while the world and HUD draw, as live (the chat shows
        // as open, mods hide what they hide behind a menu); drawn itself after the HUD (beforeScreen)
        if (hidden != null && !AurenderMod.lookHides("menus")) {
            ScaledResolution sr = new ScaledResolution(mc);
            recordedScreen = r.screens.prepare(r.shownScreen(), r.openRecordedContainer(), sr.getScaledWidth(), sr.getScaledHeight());
            mc.currentScreen = recordedScreen;
        }
    }

    /**
     * Right after the HUD, before the game checks for a screen to draw over the frame: the recorded screen is drawn with
     * the recorded mouse and the cursor arrow, then the viewer's screen and the player's GUI scale are back.
     */
    public static void beforeScreen(float partialTicks) {
        Replay r = Replay.active;
        Minecraft mc = Minecraft.getMinecraft();
        if (r != null && !oldBehaviour) {
            ReplayClock.enter(r.shownT());
            drawRecordedScreen(r, mc, partialTicks);
        }
        recordedScreen = null;
        ReplayClock.exit();
        Inputs.endDraw();
        if (r != null) {
            drawnScale = new ScaledResolution(mc).getScaleFactor();
        }
        if (savedGuiScale >= 0) {
            mc.gameSettings.guiScale = savedGuiScale;
            savedGuiScale = -1;
        }
        if (hidden != null) {
            mc.currentScreen = hidden;
            hidden = null;
        }
    }

    private static void drawRecordedScreen(Replay r, Minecraft mc, float partialTicks) {
        GuiScreen g = recordedScreen;
        drawnScreen = "none";
        drawnMouse = "";
        drawnInput = "";
        r.coversCrosshair = false;
        if (g == null) {
            return;
        }
        ScaledResolution sr = new ScaledResolution(mc);
        java.util.Map<String, String> settings = r.shownSettings();
        int liveW = settings == null ? mc.displayWidth : SettingsTrack.number(settings, GameOptions.WIDTH, mc.displayWidth);
        int liveH = settings == null ? mc.displayHeight : SettingsTrack.number(settings, GameOptions.HEIGHT, mc.displayHeight);
        int[] m = r.shownMouse();
        int rawX = -1, rawY = -1, x = -10000, y = -10000;
        if (m != null) {
            rawX = ScreenTrack.scaleMouse(m[0], liveW, mc.displayWidth);
            rawY = ScreenTrack.scaleMouse(m[1], liveH, mc.displayHeight);
            // as the game works it out from the mouse
            x = rawX * sr.getScaledWidth() / mc.displayWidth;
            y = sr.getScaledHeight() - rawY * sr.getScaledHeight() / mc.displayHeight - 1;
        }
        Inputs.screenMouse(rawX, rawY);
        boolean drawn;
        try {
            drawn = r.screens.draw(g, x, y, partialTicks, settings);
        } finally {
            Inputs.screenMouse(-1, -1);
        }
        if (!drawn) {
            return;
        }
        ScreenTrack.State s = r.shownScreen();
        drawnScreen = ScreenTrack.name(s.kind);
        drawnInput = s.kind == ScreenTrack.CHAT ? s.text : "";
        drawnMouse = m == null ? "" : x + "," + y;
        r.coversCrosshair = r.screens.coversCrosshair();
        if (m != null && !AurenderMod.lookHides("cursor")) {
            float ax = rawX * (float) sr.getScaledWidth() / mc.displayWidth;
            float ay = (mc.displayHeight - 1 - rawY) * (float) sr.getScaledHeight() / mc.displayHeight;
            CursorImage.draw(mc, ax, ay, (float) mc.displayHeight / Math.max(1, liveH), sr.getScaleFactor());
        }
    }

    /** The mouse the live frame drew with, {x, y} in LWJGL's window pixels. */
    static int[] liveMouse() {
        return new int[]{liveMouseX, liveMouseY};
    }

    /**
     * End of the frame's drawing, while the game's framebuffer is still bound: the finished live picture for the diff
     * test. A screen still put aside (the hook before the screen check did not hook in) comes back, and since the game
     * skipped drawing it, it is drawn here, the way the game would have.
     */
    public static void afterDraw(float partialTicks) {
        ReplayClock.exit();
        Inputs.endDraw();
        LiveCapture.frameFinished();
        GuiScreen screen = hidden;
        if (screen == null) {
            if (recordedScreen != null || savedGuiScale >= 0) {
                beforeScreen(partialTicks); // the hook after the HUD was not reached: the GUI scale goes back
            }
            return;
        }
        if (!restoreMissed) {
            restoreMissed = true;
            AurenderMod.LOG.warn("[viewer] the screen check after the HUD was not reached; the viewer screen is drawn at the end of each frame");
        }
        beforeScreen(partialTicks);
        Minecraft mc = Minecraft.getMinecraft();
        try {
            ScaledResolution sr = new ScaledResolution(mc);
            int mouseX = Mouse.getX() * sr.getScaledWidth() / mc.displayWidth;
            int mouseY = sr.getScaledHeight() - Mouse.getY() * sr.getScaledHeight() / mc.displayHeight - 1;
            mc.entityRenderer.setupOverlayRendering();
            screen.drawScreen(mouseX, mouseY, partialTicks);
        } catch (Throwable t) {
            AurenderMod.problem("drawing the viewer screen", t);
        }
    }

    /** The HUD is drawn afresh (not taken from a HUD cache): in a replay, on the recording's clock (ReplayClock). */
    public static void hudStarted() {
        tabDrawn = false;
        Replay r = Replay.active;
        if (r != null && !oldBehaviour) {
            ReplayClock.enter(r.shownT());
        }
    }

    /** From the Tab list's own drawing. */
    public static void tabListDrawn() {
        tabDrawn = true;
    }

    /** The replay ended: the next one applies its view from scratch. */
    static void replayEnded() {
        appliedView = -1;
        beforeScreen(0f);
    }

    /** Right after the world (and the hand) is drawn, before blur, shaders and the HUD. */
    public static void afterWorld() {
        screenWhileDrawing = Minecraft.getMinecraft().currentScreen != null;
        LiveCapture.worldDrawn();
    }

    /** What decides this frame's look, for the recording. */
    static LookTrack.Look lookNow() {
        return new LookTrack.Look(Minecraft.getMinecraft().gameSettings.thirdPersonView, worldFov, handFov, Minecraft.getDebugFPS());
    }

    /** What the frame just drawn was drawn with: F5 view, FOV, the item in use, the FPS counter. */
    static FrameDiff.Truth truthNow() {
        Minecraft mc = Minecraft.getMinecraft();
        FrameDiff.Truth t = new FrameDiff.Truth();
        t.view = mc.gameSettings.thirdPersonView;
        t.worldFov = worldFov;
        t.handFov = handFov;
        EntityPlayerSP p = mc.thePlayer;
        if (p != null && p.isUsingItem()) {
            t.useCount = p.getItemInUseCount();
            ItemStack s = p.getItemInUse();
            Object name = s == null ? null : net.minecraft.item.Item.itemRegistry.getNameForObject(s.getItem());
            t.useItem = name == null ? "?" : name.toString();
        }
        t.fps = Minecraft.getDebugFPS();
        t.screenWhileDrawing = screenWhileDrawing;
        if (p != null) {
            t.sneak = p.isSneaking();
            t.slot = p.inventory.currentItem;
        }
        t.tab = tabDrawn;
        t.target = Inputs.targetNow();
        dev.aurender.mixin.ItemRendererAccessor hand = (dev.aurender.mixin.ItemRendererAccessor) mc.getItemRenderer();
        ItemStack shown = hand.aurender$getItemToRender();
        Object shownName = shown == null ? null : net.minecraft.item.Item.itemRegistry.getNameForObject(shown.getItem());
        t.handItem = shown == null ? "none" : shownName == null ? "?" : shownName.toString();
        t.equip = hand.aurender$getEquippedProgress();
        // live look 3
        boolean replay = Replay.active != null;
        if (replay) {
            t.screen = drawnScreen;
            t.mouse = drawnMouse;
            t.chatInput = drawnInput;
            t.guiScale = drawnScale;
        } else {
            ScreenTrack.State s = ScreenCapture.now(mc);
            ScaledResolution sr = new ScaledResolution(mc);
            t.screen = ScreenTrack.name(s.kind);
            t.chatInput = s.kind == ScreenTrack.CHAT ? s.text : "";
            t.mouse = s.kind == ScreenTrack.NONE ? "" : liveMouseX * sr.getScaledWidth() / mc.displayWidth + ","
                    + (sr.getScaledHeight() - liveMouseY * sr.getScaledHeight() / mc.displayHeight - 1);
            t.guiScale = sr.getScaleFactor();
        }
        ItemStack cursor = p == null ? null : p.inventory.getItemStack();
        Object cursorName = cursor == null ? null : net.minecraft.item.Item.itemRegistry.getNameForObject(cursor.getItem());
        t.cursorItem = cursor == null ? "" : cursorName + " x" + cursor.stackSize;
        t.chat = ReplayChat.shownLines(mc, 5);
        t.renderDistance = mc.gameSettings.renderDistanceChunks;
        return t;
    }
}
