package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;

import java.io.File;

/**
 * Developer aid, enabled with -Daurender.selftest=true: opens a flat creative world, walks and turns
 * for a few seconds while recording, leaves, replays the recording to an mp4 and quits.
 */
final class SelfTest {
    private enum Stage { MENU, JOINING, IDLE, RECORDING, LEAVING, REPLAYING, DONE, VIEWING }

    private static final int RECORD_TICKS = 200;
    private static final boolean VIEWER = Boolean.getBoolean("aurender.viewer");
    private static final boolean PVP = Boolean.getBoolean("aurender.pvp");
    private static final String VIEWREC = System.getProperty("aurender.viewrec");
    private static final String RENDERREC = System.getProperty("aurender.renderrec");
    private static final boolean VIEWMENU = Boolean.getBoolean("aurender.viewmenu");
    /** -Daurender.menushots=true: the viewer menu at each GUI scale, a screenshot each, layout lines, then quit. */
    private static final boolean MENUSHOTS = Boolean.getBoolean("aurender.menushots");
    private static final boolean NOSTART = Boolean.getBoolean("aurender.nostart");
    /** Developer check: in the test world take an in-game screenshot (with the client's own crosshair), then quit. */
    private static final boolean SHOT = Boolean.getBoolean("aurender.shot");
    private static final boolean TWO_TAKES = Boolean.getBoolean("aurender.twotakes");
    private final PvpBot bot = new PvpBot();
    /** The scripted live-look session (-Daurender.livelook=true), or null. */
    private final LiveLookScript script = LiveLookScript.enabled() ? new LiveLookScript() : null;
    private boolean scriptReported;
    /** The script's diff with the replay running as before live look 2, for the before/after numbers. */
    private FrameDiff.Result beforeDiff;

    private final Minecraft mc = Minecraft.getMinecraft();
    private Stage stage = Stage.MENU;
    private int timer;
    private boolean replayStarted;
    /** The recording this test made (null when it renders a given file), and what was in aurender/ before it. */
    private File recorded;
    private final long startedAt = System.currentTimeMillis();
    private final java.util.Set<String> rootBefore = rootNames();
    private boolean libraryChecked;
    private int libraryCheckedAt;
    /** Sync check (auto-record mode): clock times of the clicks played while recording, and the check's thread. */
    private final java.util.List<Long> clicks = new java.util.ArrayList<Long>();
    private Thread soundCheck;

    static boolean enabled() {
        return Boolean.getBoolean("aurender.selftest");
    }

    SelfTest() {
        if (!NOSTART) {
            // the test starts its own recording; the player's auto-record would start another one first (this session only)
            AurenderMod.autoRecord = false;
        }
        if (script != null) {
            // the frame rate without recording is measured: no replay buffer streaming meanwhile (this session only)
            AurenderMod.replayBuffer = false;
        }
    }

    /** Called once per client tick (end of Minecraft#runTick) from AurenderMod. */
    public void onTick() {
        timer++;
        mc.gameSettings.pauseOnLostFocus = false;
        if (Boolean.getBoolean("aurender.noparticles")) {
            mc.gameSettings.particleSetting = 2;
        }
        if (stage == Stage.MENU && timer % 200 == 0) {
            AurenderMod.LOG.info("[selftest] waiting for the main menu, screen=" + (mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getName()) + ", ticks=" + timer);
        }
        switch (stage) {
            case MENU:
                boolean lobby = mc.theWorld != null && timer > 100;
                if (lobby) {
                    // OneClient's PolyPlus lobby is a local world that it opens again as soon as it is left and the main
                    // menu shows: leave it and start the test right away, without waiting for a main menu
                    leaveClientWorld();
                }
                if (RENDERREC != null && (lobby || menuReady())) {
                    AurenderMod.outputFps = Integer.getInteger("aurender.render.fps", 480);
                    AurenderMod.blend = Boolean.parseBoolean(System.getProperty("aurender.render.blend", "false"));
                    AurenderMod.maxSeconds = Integer.getInteger("aurender.render.seconds", 20);
                    AurenderMod.LOG.info("[render] rendering " + RENDERREC);
                    if (AurenderMod.captureLive) {
                        // -Daurender.diff=true too: compare this recording's saved live frames with the replay (A/B of a change)
                        Replay.startDiff(new File(RENDERREC));
                    } else {
                        Replay.start(new File(RENDERREC));
                    }
                    replayStarted = Replay.active != null;
                    stage = replayStarted ? Stage.REPLAYING : Stage.DONE;
                    timer = 0;
                    break;
                }
                if (VIEWREC != null && (lobby || menuReady())) {
                    AurenderMod.LOG.info("[view] starting the viewer on " + VIEWREC);
                    Replay.startPreview(new File(VIEWREC));
                    stage = Stage.VIEWING;
                    timer = 0;
                    break;
                }
                if (VIEWREC == null && (lobby || menuReady())) {
                    AurenderMod.LOG.info("[selftest] opening world");
                    String worldName = System.getProperty("aurender.worldname", "sftest");
                    mc.launchIntegratedServer(worldName, worldName,
                            new WorldSettings(1234L, PVP ? WorldSettings.GameType.SURVIVAL : WorldSettings.GameType.CREATIVE, false, false,
                                    "default".equals(System.getProperty("aurender.worldtype")) ? WorldType.DEFAULT : WorldType.FLAT));
                    stage = Stage.JOINING;
                    timer = 0;
                }
                break;
            case JOINING:
                if (mc.thePlayer != null && mc.theWorld != null && timer > 80 && mc.currentScreen != null
                        && !(mc.currentScreen instanceof net.minecraft.client.gui.GuiDownloadTerrain)) {
                    // a screen left over from the lobby (PolyPlus draws its lobby as a screen over the world)
                    AurenderMod.LOG.info("[selftest] closing " + mc.currentScreen.getClass().getName() + " in the test world");
                    mc.displayGuiScreen(null);
                }
                if (mc.thePlayer != null && mc.theWorld != null && timer > 80 && mc.currentScreen == null) {
                    if (SHOT) {
                        mc.thePlayer.rotationPitch = mc.thePlayer.prevRotationPitch = 15f;
                        if (timer > 160) {
                            try {
                                net.minecraft.util.ScreenShotHelper.saveScreenshot(mc.mcDataDir, mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
                                AurenderMod.LOG.info("[selftest] screenshot taken in the test world");
                            } catch (Throwable t) {
                                AurenderMod.LOG.error("[selftest] screenshot failed", t);
                            }
                            stage = Stage.DONE;
                            mc.shutdown();
                        }
                        break;
                    }
                    mc.thePlayer.rotationPitch = mc.thePlayer.prevRotationPitch = 15f; // other clients may start the player looking straight up
                    if (script != null) {
                        AurenderMod.LOG.info("[selftest] in world, playing the live-look script");
                        script.setup();
                        stage = Stage.IDLE;
                        timer = 0;
                        break;
                    }
                    AurenderMod.LOG.info("[selftest] in world, recording");
                    if (PVP) {
                        bot.setup();
                    } else {
                        KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), true);
                    }
                    if (!NOSTART) {
                        Recorder.startKey();
                    } else {
                        // the auto-recording is ~10 s, shorter than the usual minimum game time (not saved to the file)
                        AurenderMod.minGameSeconds = 0;
                    }
                    stage = Stage.RECORDING;
                    timer = 0;
                }
                break;
            case IDLE:
                if (timer >= LiveLookScript.IDLE) {
                    AurenderMod.LOG.info("[selftest] recording the live-look script");
                    Recorder.startKey();
                    stage = Stage.RECORDING;
                    timer = 0;
                }
                break;
            case RECORDING:
                if (script != null) {
                    script.tick(timer);
                }
                if (TWO_TAKES && timer == 100) {
                    Recorder.stopKey();
                }
                if (TWO_TAKES && timer == 140) {
                    Recorder.startKey();
                }
                if (NOSTART && !PVP && timer == 80) {
                    // stand still for the clicks: no footsteps on the Minecraft track
                    KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), false);
                }
                if (NOSTART && !PVP && (timer == 110 || timer == 140 || timer == 170) && Recorder.clock() >= 0) {
                    clicks.add(Recorder.clock());
                    ReplaySounds.testClick();
                }
                if (PVP) {
                    bot.onTick();
                } else if (script == null) {
                    if (timer == 60 || timer == 120) {
                        mc.thePlayer.swingItem();
                    }
                    if (timer == 90) {
                        mc.thePlayer.jump();
                    }
                }
                if (timer >= (script != null ? LiveLookScript.LENGTH : PVP ? (PvpBot.MANUAL ? PvpBot.MANUAL_SECONDS * 20 : 360) : RECORD_TICKS)) {
                    bot.stop();
                    if (!NOSTART) {
                        Recorder.stopKey();
                    }
                    KeyBinding.setKeyBindState(mc.gameSettings.keyBindForward.getKeyCode(), false);
                    AurenderMod.LOG.info("[selftest] leaving world");
                    mc.theWorld.sendQuittingDisconnectingPacket();
                    mc.loadWorld(null);
                    mc.displayGuiScreen(new GuiMainMenu());
                    stage = Stage.LEAVING;
                    timer = 0;
                }
                break;
            case LEAVING:
                if (timer > 60) {
                    File newest = Library.newest(Library.Kind.RECORDINGS);
                    check("the new recording is in recordings/files/", newest != null && newest.lastModified() >= startedAt - 2000,
                            newest == null ? "none there" : newest.getPath());
                    if (newest == null) {
                        AurenderMod.LOG.error("[selftest] no recording found");
                        mc.shutdown();
                        return;
                    }
                    recorded = newest;
                    final File rec = newest;
                    soundCheck = new Thread(() -> SoundCheck.run(rec, new java.util.ArrayList<Long>(clicks)), "Aurender-SelfTest-Sound");
                    soundCheck.setDaemon(true);
                    soundCheck.start();
                    if (Integer.getInteger("aurender.replay.particles") != null) {
                        // a settings change made after recording: the replay must follow it
                        mc.gameSettings.particleSetting = Integer.getInteger("aurender.replay.particles");
                        AurenderMod.LOG.info("[selftest] particle setting changed to " + mc.gameSettings.particleSetting + " after recording");
                    }
                    leaveClientWorld();
                    AurenderMod.LOG.info("[selftest] replaying " + newest);
                    if (VIEWER) {
                        Replay.startPreview(newest);
                    } else if (AurenderMod.captureLive) {
                        // the script diffs twice: first as the replay ran before live look 2, then as it draws now
                        LiveLook.oldBehaviour = script != null;
                        Replay.startDiff(newest);
                    } else {
                        Replay.start(newest);
                    }
                    replayStarted = Replay.active != null;
                    stage = replayStarted ? Stage.REPLAYING : Stage.DONE;
                    timer = 0;
                }
                break;
            case REPLAYING:
                if (RENDERREC != null && Replay.active == null && timer > 20 && Integer.getInteger("aurender.render.fps2") != null
                        && AurenderMod.outputFps != Integer.getInteger("aurender.render.fps2")) {
                    // a second render of the same recording at another frame rate (A/B of frame-rate effects)
                    AurenderMod.outputFps = Integer.getInteger("aurender.render.fps2");
                    AurenderMod.LOG.info("[render] rendering again at " + AurenderMod.outputFps + " fps");
                    Replay.start(new File(RENDERREC));
                    timer = 0;
                    break;
                }
                if (VIEWER && Replay.active != null && Replay.active.isPreview() && timer == 200) {
                    // what a user does in the viewer: change options, pick 240 fps, press render
                    AurenderMod.LOG.info("[selftest] viewer: changing fov and render distance, rendering at 240 fps");
                    mc.gameSettings.fovSetting = 90f;
                    mc.gameSettings.renderDistanceChunks = 6;
                    mc.renderGlobal.loadRenderers();
                    AurenderMod.outputFps = Integer.getInteger("aurender.viewer.fps", 240);
                    AurenderMod.subframes = 4;
                    AurenderMod.blend = Boolean.parseBoolean(System.getProperty("aurender.viewer.blend", "true"));
                    AurenderMod.outputPng = Boolean.getBoolean("aurender.viewer.png");
                    AurenderMod.maxSeconds = Integer.getInteger("aurender.viewer.seconds", 0);
                    Replay.active.startRender();
                }
                if (Replay.active == null && timer > 20 && script != null && LiveLook.oldBehaviour) {
                    beforeDiff = Replay.lastDiff;
                    LiveLook.oldBehaviour = false;
                    leaveClientWorld();
                    AurenderMod.LOG.info("[selftest] diffing again, with the replay as it draws now");
                    Replay.startDiff(recorded);
                    timer = 0;
                    break;
                }
                if (Replay.active == null && timer > 20) {
                    stage = Stage.DONE;
                }
                break;
            case VIEWING:
                break;
            case DONE:
                if (script != null && !scriptReported && Replay.active == null) {
                    scriptReported = true;
                    script.report(beforeDiff, Replay.lastDiff);
                    if (recorded != null && !Boolean.getBoolean("aurender.keeplive")) {
                        // the live frames are large; -Daurender.keeplive=true keeps them to diff again after a change
                        LiveCapture.liveFile(recorded).delete();
                    }
                }
                // the sound check and the video's sound (added in the background after a render) first, a minute at most
                boolean soundDone = (soundCheck == null || !soundCheck.isAlive()) && SoundMux.RUNNING.get() == 0;
                if (!libraryChecked && timer > 20 && (soundDone || timer > 1200)) {
                    libraryChecked = true;
                    libraryCheckedAt = timer;
                    checkLibrary();
                }
                AurenderMod.LOG.info("[selftest] done, replay started=" + replayStarted);
                if (libraryChecked && timer > libraryCheckedAt + 20) {
                    mc.shutdown();
                }
                break;
            default:
                break;
        }
    }

    /** Leaves a world the client opened by itself (OneClient's lobby comes back whenever the main menu shows). */
    private void leaveClientWorld() {
        if (mc.theWorld != null) {
            AurenderMod.LOG.info("[selftest] leaving the world the client opened (" + mc.theWorld.getWorldInfo().getWorldName() + ")");
            mc.theWorld.sendQuittingDisconnectingPacket();
            mc.loadWorld(null);
        }
    }

    /** After the render: its video is in recordings/videos/, and nothing new landed loose in aurender/. */
    private void checkLibrary() {
        if (recorded != null && !AurenderMod.captureLive) { // a diff run compares frames and writes no video
            java.util.List<File> videos = Library.videosOf(recorded);
            boolean inVideos = !videos.isEmpty();
            for (File v : videos) {
                inVideos &= v.getAbsoluteFile().getParentFile().equals(Library.videos(Library.Kind.RECORDINGS).getAbsoluteFile());
            }
            check("its video is in recordings/videos/", inVideos, videos.isEmpty() ? "no video for " + recorded.getName() : videos.toString());
            if (SoundFiles.existing(recorded) != null) {
                for (File v : videos) {
                    if (v.isFile()) {
                        try {
                            SoundMux.Info i = SoundMux.probe(AurenderMod.ffmpegPath, v);
                            check("its video has the four sound tracks", i.audio == SoundFiles.TRACKS.length, i.audio + " " + i.audioTitles);
                        } catch (Exception e) {
                            check("its video has the four sound tracks", false, e.toString());
                        }
                    }
                }
            }
        }
        java.util.List<String> loose = new java.util.ArrayList<String>();
        for (String n : rootNames()) {
            boolean allowed = n.equals(Library.logs().getName()) || n.equals(Library.Kind.RECORDINGS.folder)
                    || n.equals(Library.Kind.REPLAYS.folder) || n.equals("selftest.properties")
                    || (n.startsWith(".") && n.endsWith(".tmp"));
            if (!allowed && !rootBefore.contains(n)) {
                loose.add(n);
            }
        }
        check("nothing new in the aurender/ root except temp files and logs", loose.isEmpty(), loose.isEmpty() ? "" : loose.toString());
    }

    private static java.util.Set<String> rootNames() {
        java.util.Set<String> out = new java.util.HashSet<String>();
        String[] names = Library.root().list();
        if (names != null) {
            out.addAll(java.util.Arrays.asList(names));
        }
        return out;
    }

    private static void check(String what, boolean ok, String detail) {
        AurenderMod.LOG.info("[library] " + (ok ? "ok: " : "FAIL: ") + what + (detail.isEmpty() ? "" : " (" + detail + ")"));
    }

    /** Turns the camera every frame while recording, so the frame-rate camera path has real content. */
    private long vmStart, vmNext;
    private int vmStep;
    private final java.util.ArrayList<String> vmQueue = new java.util.ArrayList<String>();
    private String vmCurrent;
    private boolean modConfigDone;
    private int cfgIndex;
    private final java.util.ArrayList<Integer> cfgQueue = new java.util.ArrayList<Integer>();

    

    

    /** The vanilla main menu, or after half a minute any screen (other clients draw their own menu). */
    private boolean menuReady() {
        return mc.currentScreen instanceof GuiMainMenu && timer > 40 || mc.currentScreen != null && mc.theWorld == null && timer > 600;
    }

    private String screenName() {
        return mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getName();
    }



    private long viewStart;
    private boolean pressedEsc, loggedAfter, finishedView;
    private boolean viewRendered;

    /** Viewer check on wall-clock time, since no client ticks run while the viewer is paused or a menu is open. */
    private void viewerCheck() {
        // -Daurender.viewrender=<s>: after that many seconds in the viewer, press Render there (the render rejoins the world,
        // unlike a render started from the main menu); the game quits once the render is over
        if (VIEWREC != null && stage == Stage.VIEWING && Integer.getInteger("aurender.viewrender") != null) {
            if (viewStart == 0) {
                viewStart = System.nanoTime();
            }
            Replay r = Replay.active;
            if (!viewRendered && r != null && (System.nanoTime() - viewStart) / 1e9 > Integer.getInteger("aurender.viewrender")) {
                viewRendered = true;
                AurenderMod.LOG.info("[selftest] pressing Render in the viewer");
                r.startRender();
            } else if (viewRendered && r == null) {
                mc.shutdown();
            }
            return;
        }
        // -Daurender.viewstay: leave the viewer running for the test bot (screenshots of a player's replay)
        if (VIEWREC == null || stage != Stage.VIEWING || finishedView || Boolean.getBoolean("aurender.viewstay")) {
            return;
        }
        if (viewStart == 0) {
            viewStart = System.nanoTime();
        }
        double sec = (System.nanoTime() - viewStart) / 1e9;
        if (MENUSHOTS) {
            menuShots(sec);
            return;
        }
        if (VIEWMENU) {
            fpsBoxCheck(sec);
            return;
        }
        Replay r = Replay.active;
        if (sec > 6 && !pressedEsc && mc.currentScreen != null) {
            pressedEsc = true;
            AurenderMod.LOG.info("[view] before Esc: screen=" + mc.currentScreen.getClass().getName() + " pumps=" + (r == null ? -1 : r.inputPumps));
            mc.displayGuiScreen(new ReplayMenuScreen()); // what Esc does in the viewer
        }
        if (sec > 9 && pressedEsc && !loggedAfter) {
            loggedAfter = true;
            AurenderMod.LOG.info("[view] 3 s after Esc: screen=" + (mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getName())
                    + " pumps=" + (r == null ? -1 : r.inputPumps) + " (grows every frame while the menu is open)");
        }
        if (sec > 11) {
            finishedView = true;
            Replay.abort();
            mc.shutdown();
        }
    }

    private boolean boxOpened;

    /** Viewer menu check (-Daurender.viewmenu): types into the custom video fps box the way a player would and logs each result. */
    private void fpsBoxCheck(double sec) {
        if (sec < 6) {
            return;
        }
        if (!boxOpened) {
            boxOpened = true;
            mc.displayGuiScreen(new ReplayMenuScreen());
            return;
        }
        finishedView = true;
        if (!(mc.currentScreen instanceof ReplayMenuScreen)) {
            AurenderMod.LOG.info("[fpsbox] FAIL: the viewer menu did not open (" + mc.currentScreen + ")");
        } else {
            ReplayMenuScreen s = (ReplayMenuScreen) mc.currentScreen;
            int fx = s.fpsBoxPoint()[0], fy = s.fpsBoxPoint()[1];
            AurenderMod.LOG.info("[fpsbox] start: fps=" + AurenderMod.outputFps + " box='" + s.fpsText() + "'");
            s.mouseClicked(fx, fy, 0);
            boxType(s, "####144!");
            AurenderMod.LOG.info("[fpsbox] typed 144 + Enter: fps=" + AurenderMod.outputFps + " box='" + s.fpsText() + "'");
            s.mouseClicked(fx, fy, 0);
            boxType(s, "###25000ab");
            AurenderMod.LOG.info("[fpsbox] while typing 25000ab: fps=" + AurenderMod.outputFps + " box='" + s.fpsText() + "'");
            s.mouseClicked(5, 5, 0);
            AurenderMod.LOG.info("[fpsbox] clicked away: fps=" + AurenderMod.outputFps + " box='" + s.fpsText() + "'");
            s.mouseClicked(fx, fy, 0);
            boxType(s, "###75!");
            AurenderMod.LOG.info("[fpsbox] typed 75 + Enter: fps=" + AurenderMod.outputFps + " box='" + s.fpsText() + "'");
            s.mouseClicked(fx, fy, 0);
            boxType(s, "###333");
            s.mouseClicked(s.fpsPresetPoint()[0], s.fpsPresetPoint()[1], 0);
            AurenderMod.LOG.info("[fpsbox] typed 333 then clicked the preset button: fps=" + AurenderMod.outputFps + " box='" + s.fpsText() + "'");
            s.mouseClicked(fx, fy, 0);
            boxType(s, "#####5000!");
            AurenderMod.LOG.info("[fpsbox] typed 5000 + Enter: fps=" + AurenderMod.outputFps);
            Replay rp = Replay.active;
            String[] big = rp == null ? null : ReplayMenuScreen.bigRender(rp, 1920, 1080);
            AurenderMod.LOG.info("[fpsbox] large-render check at 1920x1080: " + (big == null ? "none" : String.join(" | ", big)));
            s.mouseClicked(fx, fy, 0);
            boxType(s, "#####1000000!");
            AurenderMod.LOG.info("[fpsbox] typed 1000000 + Enter: fps=" + AurenderMod.outputFps + " box='" + s.fpsText() + "'");
            String[] huge = rp == null ? null : ReplayMenuScreen.bigRender(rp, 1920, 1080);
            AurenderMod.LOG.info("[fpsbox] large-render check at 1,000,000 fps: " + (huge == null ? "none" : String.join(" | ", huge)));
        }
        Replay.abort();
        mc.shutdown();
    }

    /** GUI scales the menu pictures are taken at (0 = Auto). */
    private static final int[] SHOT_SCALES = {0, 1, 2, 3, 4};
    private int shotStep = -1, shotFrames, savedGuiScale;

    /** Menu pictures (-Daurender.menushots): one per GUI scale, saved as screenshots/aurender-menu-scale<N>.png. */
    private void menuShots(double sec) {
        if (sec < 6) {
            return;
        }
        if (shotStep < 0) {
            savedGuiScale = mc.gameSettings.guiScale;
            shotStep = 0;
            openMenuAt(SHOT_SCALES[0]);
            return;
        }
        if (++shotFrames < 4) {
            return;
        }
        int scale = SHOT_SCALES[shotStep];
        if (mc.currentScreen instanceof ReplayMenuScreen) {
            ReplayMenuScreen s = (ReplayMenuScreen) mc.currentScreen;
            AurenderMod.LOG.info("[menushot] scale " + (scale == 0 ? "auto" : scale) + ": " + s.layoutReport());
            try {
                net.minecraft.util.ScreenShotHelper.saveScreenshot(mc.mcDataDir, "aurender-menu-scale" + scale + ".png", mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
            } catch (Throwable t) {
                AurenderMod.LOG.error("[menushot] screenshot failed", t);
            }
            if (scale == 0) {
                // the new buttons respond: two clicks on Intensity, three on Weighting, then the hints over them
                double i0 = AurenderMod.shutter;
                String w0 = AurenderMod.weighting;
                s.mouseClicked(s.intensityPoint()[0], s.intensityPoint()[1], 0);
                String i1 = ReplayMenuScreen.intensityText(AurenderMod.shutter);
                s.mouseClicked(s.intensityPoint()[0], s.intensityPoint()[1], 0);
                String i2 = ReplayMenuScreen.intensityText(AurenderMod.shutter);
                StringBuilder w = new StringBuilder();
                for (int k = 0; k < 3; k++) {
                    s.mouseClicked(s.weightPoint()[0], s.weightPoint()[1], 0);
                    w.append(k == 0 ? "" : " -> ").append(AurenderMod.weighting);
                }
                AurenderMod.LOG.info("[menushot] intensity " + ReplayMenuScreen.intensityText(i0) + " -> " + i1 + " -> " + i2 + "; weighting " + w0 + " -> " + w);
                AurenderMod.LOG.info("[menushot] hint over Intensity: " + s.hintAt(s.intensityPoint()[0], s.intensityPoint()[1]));
                AurenderMod.LOG.info("[menushot] hint over Weighting: " + s.hintAt(s.weightPoint()[0], s.weightPoint()[1]));
                AurenderMod.shutter = i0;
                AurenderMod.weighting = w0;
            }
        } else {
            AurenderMod.LOG.info("[menushot] FAIL: the viewer menu is not open at scale " + scale + " (" + mc.currentScreen + ")");
        }
        shotStep++;
        if (shotStep < SHOT_SCALES.length) {
            openMenuAt(SHOT_SCALES[shotStep]);
            return;
        }
        mc.gameSettings.guiScale = savedGuiScale;
        finishedView = true;
        Replay.abort();
        mc.shutdown();
    }

    private void openMenuAt(int scale) {
        mc.gameSettings.guiScale = scale;
        shotFrames = 0;
        mc.displayGuiScreen(new ReplayMenuScreen());
    }

    /** \b is Backspace, \n is Enter, anything else is typed as a character. */
    private static void boxType(ReplayMenuScreen s, String keys) {
        for (char c : keys.toCharArray()) {
            if (c == '#') {
                s.keyTyped((char) 8, org.lwjgl.input.Keyboard.KEY_BACK);
            } else if (c == '!') {
                s.keyTyped((char) 13, org.lwjgl.input.Keyboard.KEY_RETURN);
            } else {
                s.keyTyped(c, 0);
            }
        }
    }

    /** Called at the start of every rendered frame (the Forge version's render-tick START phase). */
    public void onRenderStart() {
        viewerCheck();
        if (script != null && (stage == Stage.IDLE || stage == Stage.RECORDING)) {
            script.frame(stage == Stage.RECORDING, timer);
        } else if (stage == Stage.RECORDING && mc.thePlayer != null && mc.currentScreen == null) {
            if (PVP) {
                bot.aim();
            } else {
                mc.thePlayer.setAngles(6f, 0.4f);
            }
        }
    }
}
