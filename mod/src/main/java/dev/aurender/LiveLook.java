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
     * The self-test's "before" diff: the replay runs as before live look 2 (no recorded inputs, no input handling in
     * the replayed tick, the hotbar slot and movement input set after the tick). Recording is not affected.
     */
    static boolean oldBehaviour;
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
            return;
        }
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
    }

    /** Right before the game checks for a screen to draw over the frame: the viewer's screen is back. */
    public static void beforeScreen() {
        Inputs.endDraw();
        if (hidden != null) {
            Minecraft.getMinecraft().currentScreen = hidden;
            hidden = null;
        }
    }

    /**
     * End of the frame's drawing, while the game's framebuffer is still bound: the finished live picture for the diff
     * test. A screen still put aside (the hook before the screen check did not hook in) comes back, and since the game
     * skipped drawing it, it is drawn here, the way the game would have.
     */
    public static void afterDraw(float partialTicks) {
        Inputs.endDraw();
        LiveCapture.frameFinished();
        GuiScreen screen = hidden;
        if (screen == null) {
            return;
        }
        if (!restoreMissed) {
            restoreMissed = true;
            AurenderMod.LOG.warn("[viewer] the screen check after the HUD was not reached; the viewer screen is drawn at the end of each frame");
        }
        beforeScreen();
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

    /** The HUD is drawn afresh (not taken from a HUD cache). */
    public static void hudStarted() {
        tabDrawn = false;
    }

    /** From the Tab list's own drawing. */
    public static void tabListDrawn() {
        tabDrawn = true;
    }

    /** The replay ended: the next one applies its view from scratch. */
    static void replayEnded() {
        appliedView = -1;
        beforeScreen();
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
        return t;
    }
}
