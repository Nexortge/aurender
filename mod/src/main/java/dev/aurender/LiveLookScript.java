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
 * Piece 2: sneaking on and off, the hotbar keys 1, 2, 3, holding Tab (a list objective makes the Tab list show alone
 * in singleplayer), clicking at the air, holding attack while eating with the crosshair on a bedrock block, pressing
 * the inventory key (the replay must open nothing).
 * Piece 3: the server sends the same chat line three times; the inventory opens, the sword is picked up, carried and put
 * down and back (clicks through the game's own window click, the mouse moving between slots), the chat opens and a
 * message is typed (not sent), Options and Video Settings open and the render distance slider is dragged, Esc opens
 * the pause menu, then everything closes. The mouse is the script's (the real one may not move in a test window).
 */
final class LiveLookScript {
    /** Recording ticks the script lasts. */
    static final int LENGTH = 720;
    /** The script is playing: the game's options file is not written (it drags a slider), see AurenderMod.keepOptionsFile. */
    static volatile boolean running;
    private static final String CHAT_LINE = "Aurender test line", TYPED = "hello aurender";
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
    private final Set<Integer> slotsSeen = new HashSet<Integer>();
    private boolean sneakSeen, tabSeen, blockTargetSeen, inventorySeen;
    // piece 3: what the live game showed
    private final Set<String> screensSeen = new HashSet<String>();
    private boolean cursorItemSeen, typedSeen, chatLineSeen;
    private int renderDistanceBefore, minRenderDistance = Integer.MAX_VALUE, maxRenderDistance;
    private net.minecraft.client.gui.GuiOptionSlider dragged;
    /** Ticks in which the camera does not turn (it looks straight down at the bedrock block). */
    private boolean lookingDown;

    static boolean enabled() {
        return Boolean.getBoolean("aurender.livelook");
    }

    /** In the test world: survival with the items the script uses, peaceful, fixed daytime. */
    void setup() {
        running = true;
        renderDistanceBefore = mc.gameSettings.renderDistanceChunks;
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
                // a list objective: the Tab list shows in singleplayer with only the player in it
                net.minecraft.scoreboard.Scoreboard sb = w.getScoreboard();
                net.minecraft.scoreboard.ScoreObjective o = sb.getObjective("aurender");
                if (o == null) {
                    o = sb.addScoreObjective("aurender", net.minecraft.scoreboard.IScoreObjectiveCriteria.DUMMY);
                }
                sb.setObjectiveInDisplaySlot(0, o);
                sb.getValueFromObjective(name, o).setScorePoints(7);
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
        int attack = gs.keyBindAttack.getKeyCode();
        int sneak = gs.keyBindSneak.getKeyCode();
        piece3(t);
        switch (t) {
            // ---- piece 2 ----
            case 305:
                KeyBinding.setKeyBindState(gs.keyBindForward.getKeyCode(), false);
                break;
            case 310: // sneak spam
            case 330:
            case 340:
                KeyBinding.setKeyBindState(sneak, true);
                break;
            case 325:
            case 335:
            case 350:
                KeyBinding.setKeyBindState(sneak, false);
                break;
            case 360: // hotbar keys 1, 2, 3, through the game's own key handling
                KeyBinding.onTick(gs.keyBindsHotbar[0].getKeyCode());
                break;
            case 368:
                KeyBinding.onTick(gs.keyBindsHotbar[1].getKeyCode());
                break;
            case 376:
                KeyBinding.onTick(gs.keyBindsHotbar[2].getKeyCode()); // golden apple
                break;
            case 385:
                KeyBinding.setKeyBindState(gs.keyBindPlayerList.getKeyCode(), true);
                break;
            case 405:
                KeyBinding.setKeyBindState(gs.keyBindPlayerList.getKeyCode(), false);
                break;
            case 410: // clicks at the air
            case 413:
            case 416:
                KeyBinding.onTick(attack);
                break;
            case 420:
                lookDownAtBedrock();
                break;
            case 425: // eat, and hold attack while eating; attack stays held a moment after
                KeyBinding.setKeyBindState(use, true);
                KeyBinding.onTick(use);
                break;
            case 430:
                KeyBinding.setKeyBindState(attack, true);
                break;
            case 452:
                KeyBinding.setKeyBindState(use, false);
                break;
            case 460:
                KeyBinding.setKeyBindState(attack, false);
                lookingDown = false;
                mc.thePlayer.rotationPitch = mc.thePlayer.prevRotationPitch = 0f;
                break;
            case 465:
                KeyBinding.onTick(gs.keyBindInventory.getKeyCode());
                break;
            case 480:
                if (mc.currentScreen != null) {
                    mc.thePlayer.closeScreen();
                }
                break;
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
            case 175: // slots through the hotbar keys, as a player switches (inside the game's key handling of the next tick)
                KeyBinding.onTick(gs.keyBindsHotbar[1].getKeyCode()); // bow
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
                KeyBinding.onTick(gs.keyBindsHotbar[2].getKeyCode()); // golden apple
                break;
            case 270:
                KeyBinding.onTick(gs.keyBindsHotbar[0].getKeyCode()); // sword
                break;
            default:
                break;
        }
        if (t == 300) {
            KeyBinding.setKeyBindState(gs.keyBindForward.getKeyCode(), true);
        }
    }

    /** Piece 3's actions (ticks 490 on). */
    private void piece3(int t) {
        net.minecraft.client.gui.ScaledResolution sr = new net.minecraft.client.gui.ScaledResolution(mc);
        switch (t) {
            case 1:
                // a clean chat to compare: lines from before the recording (and Aurender's own "Recording started") are
                // not in it, and a replay only has the server's lines since the world join
                java.util.List<String> sent = new java.util.ArrayList<String>(mc.ingameGUI.getChatGUI().getSentMessages());
                mc.ingameGUI.getChatGUI().clearChatMessages();
                if (mc.ingameGUI.getChatGUI().getSentMessages().isEmpty()) {
                    mc.ingameGUI.getChatGUI().getSentMessages().addAll(sent); // the up-arrow history stays
                }
                break;
            case 490: // the same line three times from the server (chattweaks stacks it into one "(3)")
            case 493:
            case 496:
                final IntegratedServer srv = mc.getIntegratedServer();
                srv.addScheduledTask(new Runnable() {
                    public void run() {
                        srv.getConfigurationManager().sendChatMsg(new net.minecraft.util.ChatComponentText(CHAT_LINE));
                    }
                });
                break;
            case 505:
                mouseAt(sr, sr.getScaledWidth() / 2, sr.getScaledHeight() / 2);
                mc.displayGuiScreen(new net.minecraft.client.gui.inventory.GuiInventory(mc.thePlayer));
                break;
            case 520: // pick up the sword, carry it to the main inventory, put it down, then back
            case 545:
                click(36);
                break;
            case 532:
            case 555:
                click(9);
                break;
            case 565:
                mc.thePlayer.closeScreen();
                break;
            case 575:
                mc.displayGuiScreen(new net.minecraft.client.gui.GuiChat());
                break;
            case 605:
                mc.displayGuiScreen(null);
                break;
            case 612:
                mouseAt(sr, sr.getScaledWidth() / 2, sr.getScaledHeight() / 3);
                mc.displayGuiScreen(new net.minecraft.client.gui.GuiOptions(null, mc.gameSettings));
                break;
            case 620:
                mc.displayGuiScreen(new net.minecraft.client.gui.GuiVideoSettings(mc.currentScreen, mc.gameSettings));
                break;
            case 626: // grab the render distance slider (drawn once by now, so it has its place)
                for (net.minecraft.client.gui.GuiButton b : ReplayScreens.buttons(mc.currentScreen)) {
                    if (b instanceof net.minecraft.client.gui.GuiOptionSlider && ((dev.aurender.mixin.GuiOptionSliderAccessor) b).aurender$getOption()
                            == GameSettings.Options.RENDER_DISTANCE) {
                        dragged = (net.minecraft.client.gui.GuiOptionSlider) b;
                        dragged.dragging = true;
                    }
                }
                if (dragged == null) {
                    log("render distance slider not found; no drag");
                }
                break;
            case 660:
                if (dragged != null) {
                    dragged.dragging = false;
                }
                break;
            case 668: {
                mc.displayGuiScreen(null);
                mouseAt(sr, sr.getScaledWidth() / 2, sr.getScaledHeight() / 2);
                // the game's own pause menu, put in place directly: through displayGuiScreen OneClient swaps in its
                // own pause screen, and other mods' screens come in piece 6
                net.minecraft.client.gui.GuiIngameMenu pause = new net.minecraft.client.gui.GuiIngameMenu();
                mc.currentScreen = pause;
                pause.setWorldAndResolution(mc, sr.getScaledWidth(), sr.getScaledHeight());
                mc.setIngameNotInFocus();
                break;
            }
            case 690:
                mc.displayGuiScreen(null);
                Inputs.scriptX = Inputs.scriptY = -1;
                break;
            case 700:
                // the player's own render distance back (the options file was never written meanwhile)
                mc.gameSettings.renderDistanceChunks = renderDistanceBefore;
                running = false;
                break;
            default:
                break;
        }
        // in between: the mouse glides to where the next click is, the slider is dragged across, the chat is typed
        if (t > 505 && t < 520) {
            glideTo(sr, slot(sr, 36), t - 505, 15);
        } else if (t > 520 && t < 532) {
            glideTo(sr, slot(sr, 9), t - 520, 12);
        } else if (t > 532 && t < 545) {
            glideTo(sr, slot(sr, 36), t - 532, 13);
        } else if (t > 545 && t < 555) {
            glideTo(sr, slot(sr, 9), t - 545, 10);
        } else if (t >= 578 && t < 578 + 2 * TYPED.length() && (t - 578) % 2 == 0 && mc.currentScreen instanceof net.minecraft.client.gui.GuiChat) {
            net.minecraft.client.gui.GuiTextField f = ((dev.aurender.mixin.GuiChatAccessor) mc.currentScreen).aurender$getInputField();
            f.writeText(String.valueOf(TYPED.charAt((t - 578) / 2)));
        } else if (t >= 626 && t < 660 && dragged != null) {
            int x = dragged.xPosition + 4 + (dragged.getButtonWidth() - 8) * (t - 626) / 33;
            mouseAt(sr, x, dragged.yPosition + 10); // sliders are 20 high
        }
    }

    /** Where a slot of the player's inventory screen is, in GUI units (its middle). */
    private int[] slot(net.minecraft.client.gui.ScaledResolution sr, int index) {
        net.minecraft.inventory.Slot s = mc.thePlayer.inventoryContainer.getSlot(index);
        return new int[]{(sr.getScaledWidth() - 176) / 2 + s.xDisplayPosition + 8, (sr.getScaledHeight() - 166) / 2 + s.yDisplayPosition + 8};
    }

    private int[] glideFrom;

    private void glideTo(net.minecraft.client.gui.ScaledResolution sr, int[] to, int step, int steps) {
        if (step == 1 || glideFrom == null) {
            glideFrom = guiMouse(sr);
        }
        mouseAt(sr, glideFrom[0] + (to[0] - glideFrom[0]) * step / steps, glideFrom[1] + (to[1] - glideFrom[1]) * step / steps);
    }

    /** The script's mouse now, in GUI units. */
    private int[] guiMouse(net.minecraft.client.gui.ScaledResolution sr) {
        int f = sr.getScaleFactor();
        return new int[]{Inputs.scriptX / f, (mc.displayHeight - 1 - Inputs.scriptY) / f};
    }

    /** The script's mouse to (x, y) in GUI units (LWJGL counts pixels from the bottom left). */
    private void mouseAt(net.minecraft.client.gui.ScaledResolution sr, int x, int y) {
        int f = sr.getScaleFactor();
        Inputs.scriptX = x * f + f / 2;
        Inputs.scriptY = mc.displayHeight - 1 - (y * f + f / 2);
    }

    /** A left click on a slot of the open inventory, through the game's own window click (as a mouse click does). */
    private void click(int slot) {
        if (mc.currentScreen instanceof net.minecraft.client.gui.inventory.GuiContainer) {
            mc.playerController.windowClick(mc.thePlayer.openContainer.windowId, slot, 0, 0, mc.thePlayer);
        }
    }

    /** The camera stops turning and looks straight down, at a block the server makes bedrock (it cannot break). */
    private void lookDownAtBedrock() {
        lookingDown = true;
        mc.thePlayer.rotationPitch = mc.thePlayer.prevRotationPitch = 90f;
        final net.minecraft.util.BlockPos below = new net.minecraft.util.BlockPos(mc.thePlayer).down();
        final IntegratedServer srv = mc.getIntegratedServer();
        srv.addScheduledTask(new Runnable() {
            public void run() {
                srv.worldServerForDimension(0).setBlockState(below, net.minecraft.init.Blocks.bedrock.getDefaultState());
            }
        });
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
        if (mc.thePlayer != null && mc.currentScreen == null && !lookingDown) {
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
            sneakSeen |= seen.sneak;
            slotsSeen.add(seen.slot);
            tabSeen |= seen.tab;
            blockTargetSeen |= seen.target.startsWith("block");
            inventorySeen |= mc.currentScreen instanceof net.minecraft.client.gui.inventory.GuiInventory;
            screensSeen.add(seen.screen);
            cursorItemSeen |= !seen.cursorItem.isEmpty();
            typedSeen |= seen.chatInput.equals(TYPED);
            chatLineSeen |= seen.chat.contains(CHAT_LINE);
            minRenderDistance = Math.min(minRenderDistance, seen.renderDistance);
            maxRenderDistance = Math.max(maxRenderDistance, seen.renderDistance);
        }
    }

    /** After the diffs: the scores before and after live look 2, and every check (on the after one), as [livelook] lines. */
    void report(FrameDiff.Result before, FrameDiff.Result r) {
        if (running) {
            // the script ended early: the player's render distance back all the same
            running = false;
            mc.gameSettings.renderDistanceChunks = renderDistanceBefore;
        }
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
        check("sneaking was seen live", sneakSeen, "");
        check("slots 1, 2 and 3 were held live", slotsSeen.contains(0) && slotsSeen.contains(1) && slotsSeen.contains(2), slotsSeen.toString());
        check("the Tab list was drawn live", tabSeen, "");
        check("the crosshair was on a block live", blockTargetSeen, "");
        check("the inventory key opened the inventory live", inventorySeen, "");
        for (String sc : new String[]{"inventory", "chat", "options", "pause"}) {
            check("the " + sc + " screen was open live", screensSeen.contains(sc), screensSeen.toString());
        }
        check("an item was on the cursor live", cursorItemSeen, "");
        check("the chat text was typed live", typedSeen, "");
        check("the server's chat line was on screen live", chatLineSeen, "");
        check("the render distance slider moved live", maxRenderDistance > minRenderDistance, minRenderDistance + ".." + maxRenderDistance);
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
        for (String f : new String[]{"F5 view", "world FOV", "hand FOV", "item use", "FPS counter", "menu open while drawing",
                "sneak", "held slot", "Tab list", "crosshair target", "hand item",
                "open screen", "mouse", "cursor item", "typed chat", "GUI scale", "chat lines", "render distance"}) {
            int[] c = r.mismatches.get(f);
            check(f + " matches live", c == null, c == null ? "" : c[0] + " frames differ, first " + r.firstMismatch.get(f));
            int[] b = before == null ? null : before.mismatches.get(f);
            if (b != null) {
                log("before: " + f + ": " + b[0] + " of " + b[1] + " frames differed");
            }
        }
        StringBuilder cancelled = new StringBuilder();
        for (java.util.Map.Entry<String, int[]> e : Inputs.cancelled.entrySet()) {
            cancelled.append(cancelled.length() == 0 ? "" : ", ").append(e.getKey()).append(' ').append(e.getValue()[0]);
        }
        check("the sandbox cancelled the replay's world actions", Inputs.cancelledTotal() > 0, cancelled.toString());
        check("no world action got out of the sandbox", Inputs.slipped == 0, Inputs.slipped == 0 ? "" : Inputs.slipped + ", first " + Inputs.firstSlipped);
        check("no replayed key tried to open a screen", Inputs.refusedScreens == 0, Inputs.refusedScreens + " refused");
        check("no replayed tick left a screen open", Inputs.screensLeftOpen == 0, Inputs.screensLeftOpen + "");
        log("keyboard reads replayed: " + Inputs.keyboardHooked + ", mouse button reads replayed: " + Inputs.mouseHooked);
        // piece 3
        int[] chatBefore = before == null ? null : before.mismatches.get("chat lines");
        check("chat repeats: the first diff's chat lines match live too (no lines left from earlier runs)", before == null || chatBefore == null,
                chatBefore == null ? "" : chatBefore[0] + " frames differ, first " + before.firstMismatch.get("chat lines"));
        check("the game's clock never stalled a frame (watchdog)", !ReplayClock.tripped(), "");
        log("Compact Chat's clock replayed: " + ReplayChat.compactClockUsed + " (false without chattweaks or without a stacked line)");
        net.minecraft.client.gui.ScaledResolution sr = new net.minecraft.client.gui.ScaledResolution(mc);
        int twice = ScreenTrack.guiScale(sr.getScaleFactor(), mc.displayHeight, mc.displayHeight * 2);
        check("a render at twice the window's height draws at twice the GUI scale", twice == sr.getScaleFactor() * 2,
                sr.getScaleFactor() + " -> " + twice);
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
