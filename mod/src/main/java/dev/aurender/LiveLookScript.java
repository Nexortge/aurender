package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.EnumDifficulty;
import net.minecraft.world.WorldServer;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * The scripted self-test session (-Daurender.livelook=true with aurender.selftest): the seam every live-look piece
 * tests through. In the flat test world it records a fixed script with live capture on, then the self-test renders it
 * as a diff (see FrameDiff) and this prints the scores and the per-feature checks as [livelook] lines. Later pieces add
 * their actions to {@link #tick}.
 * <p>
 * Piece 1: walking and turning, F5 through all three views, holding the zoom key, drawing and releasing a bow, eating a
 * golden apple, blocking with a sword. It also measures the live frame rate before and while recording.
 */
final class LiveLookScript {
    /** Recording ticks the script lasts. */
    static final int LENGTH = 340;
    /** Live capture (and its cost) starts here; the ticks before measure the frame rate while recording. */
    private static final int CAPTURE_FROM = 60;
    /** Ticks of play before the recording starts, to measure the frame rate without it. */
    static final int IDLE = 70;

    private final Minecraft mc = Minecraft.getMinecraft();
    private long lastFrameNs;
    private long idleFrames, idleNs, recFrames, recNs;
    private boolean recording;
    private int tick;
    // what the live game showed while recording: the script's actions must be in it for the checks to mean anything
    private final Set<Integer> viewsSeen = new HashSet<Integer>();
    private final Set<String> itemsUsed = new HashSet<String>();
    private float minWorldFov = Float.MAX_VALUE;
    private boolean zoomTried, zoomAvailable;

    static boolean enabled() {
        return Boolean.getBoolean("aurender.livelook");
    }

    /** In the test world: survival with the items the script uses, peaceful, fixed daytime. */
    void setup() {
        AurenderMod.captureLive = false; // on from CAPTURE_FROM
        DynamicFps.pause(); // an unfocused window would otherwise run at a few frames a second
        final IntegratedServer srv = mc.getIntegratedServer();
        final String name = mc.getSession().getUsername();
        srv.addScheduledTask(new Runnable() {
            public void run() {
                EntityPlayerMP sp = srv.getConfigurationManager().getPlayerByUsername(name);
                if (sp == null) {
                    return;
                }
                sp.setGameType(net.minecraft.world.WorldSettings.GameType.SURVIVAL);
                srv.setDifficultyForAllWorlds(EnumDifficulty.PEACEFUL);
                sp.inventory.mainInventory[0] = new ItemStack(Items.diamond_sword);
                sp.inventory.mainInventory[1] = new ItemStack(Items.bow);
                sp.inventory.mainInventory[2] = new ItemStack(Items.golden_apple, 16);
                sp.inventory.mainInventory[8] = new ItemStack(Items.arrow, 64);
                sp.setHealth(sp.getMaxHealth());
                sp.inventoryContainer.detectAndSendChanges();
                WorldServer w = srv.worldServerForDimension(0);
                w.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
                w.setWorldTime(6000L);
                w.getWorldInfo().setRaining(false);
            }
        });
        mc.thePlayer.inventory.currentItem = 0;
        mc.gameSettings.thirdPersonView = 0;
        KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), true);
    }

    /** One recording tick (0 = the recording just started). */
    void tick(int t) {
        recording = true;
        tick = t;
        GameSettings gs = mc.gameSettings;
        int use = gs.keyBindUseItem.getKeyCode();
        switch (t) {
            case CAPTURE_FROM:
                AurenderMod.captureLive = true;
                KeyBinding.setKeyBindState(gs.keyBindForward.getKeyCode(), false);
                break;
            case 70:
                view(1);
                break;
            case 90:
                view(2);
                break;
            case 110:
                view(0);
                break;
            case 120:
                zoom(true);
                break;
            case 160:
                zoom(false);
                break;
            case 175:
                mc.thePlayer.inventory.currentItem = 1; // bow
                break;
            case 180: // draw for 25 ticks (full charge at 20), then let go: the arrow flies
            case 220: // eat a golden apple (32 ticks)
            case 275: // block
                KeyBinding.setKeyBindState(use, true);
                KeyBinding.onTick(use);
                break;
            case 205:
            case 260:
            case 300:
                KeyBinding.setKeyBindState(use, false);
                break;
            case 215:
                mc.thePlayer.inventory.currentItem = 2; // golden apple
                break;
            case 270:
                mc.thePlayer.inventory.currentItem = 0; // sword
                break;
            default:
                break;
        }
        if (t == 300) {
            KeyBinding.setKeyBindState(gs.keyBindForward.getKeyCode(), true);
        }
    }

    /** The F5 view, as the perspective key sets it. */
    private void view(int v) {
        mc.gameSettings.thirdPersonView = v;
        mc.renderGlobal.setDisplayListEntitiesDirty();
    }

    /** The zoom key, through PolyZoom's own key handler (skipped without PolyZoom). */
    private void zoom(boolean down) {
        zoomTried = true;
        try {
            Class<?> c = Class.forName("org.polyfrost.polyzoom.PolyZoom");
            Object z = c.getMethod("instance").invoke(null);
            c.getMethod("onZoomKey", boolean.class).invoke(z, down);
            zoomAvailable = true;
        } catch (Throwable t) {
            AurenderMod.LOG.info("[livelook] zoom key not pressed: PolyZoom is not installed or changed (" + t + ")");
        }
    }

    /**
     * Every frame of the session: turn the camera slowly (time based), count frames, note what was shown.
     * {@code idleTicks}: ticks in the world before the recording.
     */
    void frame(boolean recordingNow, int idleTicks) {
        long now = System.nanoTime();
        long dt = lastFrameNs == 0 ? 0 : Math.min(now - lastFrameNs, 100_000_000L);
        lastFrameNs = now;
        if (mc.thePlayer != null && mc.currentScreen == null) {
            mc.thePlayer.setAngles((float) (dt / 1e9 * 160), 0f); // 24 degrees a second
        }
        // the frame rate: a second in, without recording; while recording, before live capture starts
        if (!recordingNow && idleTicks >= 20) {
            idleFrames++;
            idleNs += dt;
        } else if (recordingNow && tick >= 10 && tick < CAPTURE_FROM) {
            recFrames++;
            recNs += dt;
        }
        if (recordingNow && tick >= CAPTURE_FROM) {
            FrameDiff.Truth seen = LiveLook.truthNow();
            viewsSeen.add(seen.view);
            if (!seen.useItem.isEmpty()) {
                itemsUsed.add(seen.useItem);
            }
            if (!Float.isNaN(seen.worldFov)) {
                minWorldFov = Math.min(minWorldFov, seen.worldFov);
            }
        }
    }

    /** After the diffs: the scores before and after live look 1, and every check (on the after one), as [livelook] lines. */
    void report(FrameDiff.Result before, FrameDiff.Result r) {
        double idle = idleNs > 0 ? idleFrames / (idleNs / 1e9) : 0, rec = recNs > 0 ? recFrames / (recNs / 1e9) : 0;
        log(String.format(Locale.ROOT, "fps: %.0f without recording, %.0f while recording (%+.1f %%)", idle, rec,
                idle > 0 ? (rec - idle) / idle * 100 : 0));
        check("all three F5 views were shown live", viewsSeen.contains(0) && viewsSeen.contains(1) && viewsSeen.contains(2), viewsSeen.toString());
        if (zoomAvailable) {
            check("the zoom was seen live (world FOV below 80 % of the FOV setting)", minWorldFov < mc.gameSettings.fovSetting * 0.8f,
                    String.format(Locale.ROOT, "lowest %.1f, setting %.0f", minWorldFov, mc.gameSettings.fovSetting));
        } else if (zoomTried) {
            log("skipped: zoom (no PolyZoom)");
        }
        for (String item : new String[]{"minecraft:bow", "minecraft:golden_apple", "minecraft:diamond_sword"}) {
            check(item + " was used live", itemsUsed.contains(item), itemsUsed.toString());
        }
        if (before != null) {
            for (String line : before.summary.split("\n")) {
                log("before: " + line);
            }
        }
        if (r == null) {
            check("the diff ran", false, "no result");
            return;
        }
        for (String line : r.summary.split("\n")) {
            log(line);
        }
        if (before != null) {
            score("BEFORE", before);
        }
        score("AFTER", r);
        check("frames were compared", r.compared > 20, r.compared + " frames");
        check("no black replay frames", r.blackFrames == 0, r.blackFrames + "");
        for (String f : new String[]{"F5 view", "world FOV", "hand FOV", "item use", "FPS counter", "menu open while drawing"}) {
            int[] c = r.mismatches.get(f);
            check(f + " matches live", c == null, c == null ? "" : c[0] + " frames differ, first " + r.firstMismatch.get(f));
        }
    }

    private static void score(String which, FrameDiff.Result r) {
        log(String.format(Locale.ROOT, "SCORE %s: world %.2f %% identical (mean %.3f, tolerant %.3f), HUD %.2f %% identical (mean %.3f, tolerant %.3f), %d frames",
                which, r.worldIdentical, r.worldMean, r.worldTolerant, r.hudIdentical, r.hudMean, r.hudTolerant, r.compared));
    }

    private static void check(String what, boolean ok, String detail) {
        log((ok ? "ok: " : "FAIL: ") + what + (detail.isEmpty() ? "" : " (" + detail + ")"));
    }

    private static void log(String line) {
        AurenderMod.LOG.info("[livelook] " + line);
    }
}
