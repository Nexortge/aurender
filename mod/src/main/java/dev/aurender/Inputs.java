package dev.aurender;

import dev.aurender.mixin.KeyBindingAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Live look 2: the player's inputs. While playing, what is held and what the crosshair is on, for the recording
 * (InputTrack). While a replay runs a tick or draws the world and the HUD, every read of those (key bindings, the
 * keyboard, mouse buttons, the crosshair target, the input focus) gets the recorded answer, so the game and every mod
 * react as they did live (the raw keyboard and mouse only while drawing, see keyDown). No key press is ever made up: the key and mouse event queues read as empty during a
 * replayed tick, so nothing that waits for a press can fire, and the viewer's own keys stay with the viewer.
 * <p>
 * The game's input handling runs in a replayed tick (Replay swaps its screen out for it), inside a sandbox: every
 * action on the world through the player controller is cancelled and screens opened by input are refused. Counted,
 * for the self-test.
 */
public final class Inputs {
    /** What reads return now (a replayed tick, or the world and HUD of a replayed frame), or null: the real inputs. */
    private static InputTrack.State shown;
    /** The override is a replayed tick's (event queues read empty, screens are refused). */
    private static boolean ticking;
    private static boolean focusSaved, focusBefore;
    /** The keyboard and mouse hooks (in LWJGL) answered at least once during an override. */
    static boolean keyboardHooked, mouseHooked;

    /** Sandbox counts since the replay started: cancelled actions by name, screens refused, world actions that got out anyway. */
    static final Map<String, int[]> cancelled = new LinkedHashMap<String, int[]>();
    static int refusedScreens, slipped;
    /** Replayed ticks that ended with a screen of their own open anyway (the viewer's screen was put back). */
    static int screensLeftOpen;
    static String firstSlipped = "";

    private Inputs() {
    }

    // ---- scopes (Replay, LiveLook) ----

    /** A replayed tick runs with these inputs (null: the real ones). */
    static void beginTick(InputTrack.State s) {
        ticking = s != null;
        show(s);
    }

    static void endTick() {
        ticking = false;
        show(null);
    }

    /** The world, the hand and the HUD of a replayed frame are drawn with these inputs (null: the real ones). */
    static void beginDraw(InputTrack.State s) {
        if (!ticking) {
            show(s);
            if (s != null && !probed) {
                probed = true;
                Keyboard.isKeyDown(Keyboard.KEY_LSHIFT);
                Mouse.isButtonDown(0);
                AurenderMod.LOG.info("[viewer] recorded inputs: keyboard reads " + (keyboardHooked ? "replayed" : "NOT replayed (the LWJGL hook did not apply)")
                        + ", mouse button reads " + (mouseHooked ? "replayed" : "NOT replayed (the LWJGL hook did not apply)"));
            }
        }
    }

    private static boolean probed;

    static void endDraw() {
        if (!ticking) {
            show(null);
        }
    }

    private static void show(InputTrack.State s) {
        Minecraft mc = Minecraft.getMinecraft();
        if (s != null && !focusSaved) {
            focusSaved = true;
            focusBefore = mc.inGameHasFocus;
        }
        shown = s;
        if (s != null) {
            // the field only: setIngameFocus would grab the mouse
            mc.inGameHasFocus = s.focus;
        } else if (focusSaved) {
            focusSaved = false;
            mc.inGameHasFocus = focusBefore;
        }
    }

    static boolean overriding() {
        return shown != null;
    }

    /** A replay started or ended: no override left over, counts from zero. */
    static void reset() {
        endTick();
        cancelled.clear();
        refusedScreens = 0;
        screensLeftOpen = 0;
        slipped = 0;
        firstSlipped = "";
    }

    // ---- the reads (mixins) ----

    /** KeyBinding#isKeyDown: 1 or 0 while replaying, -1 for the game's own answer. */
    public static int keyBindingDown(KeyBinding kb) {
        InputTrack.State s = shown;
        if (s == null || kb == null) {
            return -1;
        }
        if (kb == Minecraft.getMinecraft().gameSettings.keyBindPlayerList && AurenderMod.lookHides("tablist")) {
            return 0;
        }
        return s.bindingHeld(kb.getKeyDescription()) ? 1 : 0;
    }

    /** KeyBinding#isPressed: never a press while replaying (the recording has no presses, only what was held). */
    public static boolean blockPresses() {
        return shown != null;
    }

    /**
     * Keyboard#isKeyDown: 1 or 0 while a replayed frame draws (HUDs read keys there), -1 for the real keyboard. Not in a
     * replayed tick: mods read raw keys there for their own hotkeys (toggle sprint and the like), and recorded keys
     * would switch the player's real mod settings.
     */
    public static int keyDown(int key) {
        InputTrack.State s = shown;
        if (s == null || ticking) {
            return -1;
        }
        keyboardHooked = true;
        return s.keyHeld(key) ? 1 : 0;
    }

    /** Mouse#isButtonDown: 1 or 0 while a replayed frame draws, -1 for the real mouse (also in a replayed tick, see keyDown). */
    public static int buttonDown(int button) {
        InputTrack.State s = shown;
        if (s == null || ticking) {
            return -1;
        }
        mouseHooked = true;
        return s.buttonHeld(button) ? 1 : 0;
    }

    /** Keyboard#next and Mouse#next during a replayed tick: no events, so no press reaches the game (they wait for the viewer). */
    public static boolean blockEvents() {
        return ticking && shown != null;
    }

    // ---- live look 3: the mouse position ----

    /** The mouse a recorded screen draws with (window pixels), -1: none. */
    private static int screenX = -1, screenY = -1;
    /** The self-test script's mouse while it plays live (window pixels), -1: the real one. */
    static int scriptX = -1, scriptY = -1;

    /** A recorded screen draws with the mouse at (x, y) in window pixels; -1, -1 when it is done. */
    static void screenMouse(int x, int y) {
        screenX = x;
        screenY = y;
    }

    /** Mouse#getX: the recorded mouse while a recorded screen draws, the script's in the self-test, else -1 (the real one). */
    public static int mouseX() {
        return screenX >= 0 ? screenX : scriptX;
    }

    /** Mouse#getY, as mouseX. */
    public static int mouseY() {
        return screenY >= 0 ? screenY : scriptY;
    }

    /** Minecraft#isIntegratedServerRunning while a replayed frame draws: as it was live (-1 = the game's own). */
    public static int singleplayer() {
        InputTrack.State s = shown;
        return s == null || ticking ? -1 : s.singleplayer ? 1 : 0;
    }

    /** End of EntityRenderer#getMouseOver while replaying: the crosshair target is the recorded one. */
    public static void afterMouseOver() {
        InputTrack.State s = shown;
        if (s == null) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        MovingObjectPosition now = mc.objectMouseOver;
        if (now != null && targetIs(s, now)) {
            return; // the replay found the same target itself (with its exact hit point)
        }
        switch (s.target) {
            case InputTrack.BLOCK: {
                BlockPos pos = new BlockPos(s.x, s.y, s.z);
                mc.objectMouseOver = new MovingObjectPosition(new Vec3(s.x + 0.5, s.y + 0.5, s.z + 0.5), EnumFacing.getFront(s.side), pos);
                mc.pointedEntity = null;
                break;
            }
            case InputTrack.ENTITY: {
                Entity e = mc.theWorld == null ? null : mc.theWorld.getEntityByID(s.entity);
                if (e == null) {
                    mc.objectMouseOver = miss(mc);
                    mc.pointedEntity = null;
                } else {
                    mc.objectMouseOver = new MovingObjectPosition(e);
                    mc.pointedEntity = e;
                }
                break;
            }
            case InputTrack.MISS:
                mc.objectMouseOver = miss(mc);
                mc.pointedEntity = null;
                break;
            default:
                mc.objectMouseOver = null;
                mc.pointedEntity = null;
                break;
        }
    }

    private static MovingObjectPosition miss(Minecraft mc) {
        Entity v = mc.getRenderViewEntity();
        Vec3 at = v == null ? new Vec3(0, 0, 0) : v.getPositionEyes(1f);
        return new MovingObjectPosition(MovingObjectPosition.MovingObjectType.MISS, at, EnumFacing.UP, new BlockPos(at));
    }

    /** Minecraft#displayGuiScreen during a replayed tick: refused (the recording's screens come from its packets). */
    public static boolean refuseScreen(GuiScreen screen) {
        if (!ticking || shown == null) {
            return false;
        }
        if (refusedScreens++ < 5) {
            AurenderMod.LOG.info("[viewer] a replayed tick tried to open " + (screen == null ? "no screen (the default one)" : screen.getClass().getName())
                    + "; refused");
        }
        return true;
    }

    /** A replayed tick ended with this screen open, which the sandbox did not catch. */
    static void screenLeftOpen(GuiScreen screen) {
        if (screensLeftOpen++ < 5) {
            AurenderMod.LOG.warn("[viewer] a replayed tick left " + screen.getClass().getName() + " open; the viewer screen is put back");
        }
    }

    /** A player-controller action (attack, click, use, ...) while a replay runs: cancelled, never sent or done. */
    public static boolean sandbox(String action) {
        if (Replay.active == null) {
            return false;
        }
        int[] c = cancelled.get(action);
        if (c == null) {
            c = new int[1];
            cancelled.put(action, c);
        }
        c[0]++;
        return true;
    }

    static int cancelledTotal() {
        int n = 0;
        for (int[] c : cancelled.values()) {
            n += c[0];
        }
        return n;
    }

    /** A packet the replayed client tried to send: a world action counts as one that got out of the sandbox. */
    static void outbound(Object packet) {
        if (packet instanceof net.minecraft.network.play.client.C02PacketUseEntity
                || packet instanceof net.minecraft.network.play.client.C07PacketPlayerDigging
                || packet instanceof net.minecraft.network.play.client.C08PacketPlayerBlockPlacement
                || packet instanceof net.minecraft.network.play.client.C0EPacketClickWindow
                || packet instanceof net.minecraft.network.play.client.C10PacketCreativeInventoryAction
                || packet instanceof net.minecraft.network.play.client.C11PacketEnchantItem) {
            if (slipped++ == 0) {
                firstSlipped = packet.getClass().getSimpleName();
                AurenderMod.LOG.warn("[viewer] the replay tried to send " + firstSlipped + " (a world action the sandbox did not catch)");
            }
        }
    }

    // ---- recording ----

    /** The recorder's sampler: reads what is held each frame and builds a new state only when something changed. */
    static final class Sampler {
        private String[] held = new String[16];
        private int heldCount;
        private int[] keys = new int[0];
        private InputTrack.State last;
        private boolean keyboardFailed;

        /** What is held and targeted now; {@code scanKeyboard}: read the whole keyboard again (else its last reading). */
        InputTrack.State sample(Minecraft mc, boolean scanKeyboard) {
            List<KeyBinding> all = KeyBindingAccessor.aurender$all();
            heldCount = 0;
            for (int i = 0, n = all.size(); i < n; i++) {
                KeyBinding kb = all.get(i);
                if (kb.isKeyDown()) {
                    if (heldCount == held.length) {
                        held = Arrays.copyOf(held, held.length * 2);
                    }
                    held[heldCount++] = kb.getKeyDescription();
                }
            }
            if (scanKeyboard && !keyboardFailed) {
                try {
                    int[] now = new int[8];
                    int k = 0;
                    for (int key = 1; key < Keyboard.KEYBOARD_SIZE; key++) {
                        if (Keyboard.isKeyDown(key)) {
                            if (k == now.length) {
                                now = Arrays.copyOf(now, k * 2);
                            }
                            now[k++] = key;
                        }
                    }
                    keys = Arrays.copyOf(now, k);
                } catch (Throwable t) {
                    keyboardFailed = true;
                    AurenderMod.LOG.warn("Reading the keyboard for the recording failed; held keys are not recorded: " + t);
                }
            }
            int mouse = 0;
            try {
                for (int b = 0, n = Math.min(Mouse.getButtonCount(), 16); b < n; b++) {
                    if (Mouse.isButtonDown(b)) {
                        mouse |= 1 << b;
                    }
                }
            } catch (Throwable ignored) {
                // no mouse yet
            }
            boolean focus = mc.inGameHasFocus, sp = mc.isIntegratedServerRunning();
            MovingObjectPosition mop = mc.objectMouseOver;
            InputTrack.State l = last;
            if (l != null && l.mouse == mouse && l.focus == focus && l.singleplayer == sp && Arrays.equals(l.keys, keys)
                    && sameHeld(l.held) && targetIs(l, mop)) {
                return l;
            }
            last = withTarget(Arrays.copyOf(held, heldCount), keys, mouse, focus, sp, mop);
            return last;
        }

        /** The held bindings as read now against a state's (sorted) list; sorts the reading in place. */
        private boolean sameHeld(String[] sorted) {
            if (sorted.length != heldCount) {
                return false;
            }
            Arrays.sort(held, 0, heldCount);
            for (int i = 0; i < heldCount; i++) {
                if (!held[i].equals(sorted[i])) {
                    return false;
                }
            }
            return true;
        }
    }

    /** The state's crosshair target is this one (no allocation: it runs every live frame). */
    private static boolean targetIs(InputTrack.State s, MovingObjectPosition mop) {
        if (mop == null || mop.typeOfHit == null) {
            return s.target == InputTrack.NONE;
        }
        switch (mop.typeOfHit) {
            case BLOCK: {
                BlockPos p = mop.getBlockPos();
                if (p == null) {
                    return s.target == InputTrack.MISS;
                }
                return s.target == InputTrack.BLOCK && s.x == p.getX() && s.y == p.getY() && s.z == p.getZ()
                        && s.side == (mop.sideHit == null ? 0 : mop.sideHit.getIndex());
            }
            case ENTITY:
                return mop.entityHit == null ? s.target == InputTrack.MISS
                        : s.target == InputTrack.ENTITY && s.entity == mop.entityHit.getEntityId();
            default:
                return s.target == InputTrack.MISS;
        }
    }

    private static InputTrack.State withTarget(String[] held, int[] keys, int mouse, boolean focus, boolean sp, MovingObjectPosition mop) {
        int target = InputTrack.NONE, x = 0, y = 0, z = 0, side = 0, entity = 0;
        if (mop != null && mop.typeOfHit != null) {
            switch (mop.typeOfHit) {
                case BLOCK: {
                    BlockPos p = mop.getBlockPos();
                    if (p != null) {
                        target = InputTrack.BLOCK;
                        x = p.getX();
                        y = p.getY();
                        z = p.getZ();
                        side = mop.sideHit == null ? 0 : mop.sideHit.getIndex();
                    } else {
                        target = InputTrack.MISS;
                    }
                    break;
                }
                case ENTITY:
                    if (mop.entityHit != null) {
                        target = InputTrack.ENTITY;
                        entity = mop.entityHit.getEntityId();
                    } else {
                        target = InputTrack.MISS;
                    }
                    break;
                default:
                    target = InputTrack.MISS;
                    break;
            }
        }
        return new InputTrack.State(held, keys, mouse, focus, sp, target, x, y, z, side, entity);
    }

    /** The crosshair target now, readable (the self-test's truth). */
    static String targetNow() {
        return withTarget(new String[0], new int[0], 0, false, false, Minecraft.getMinecraft().objectMouseOver).targetText();
    }
}
