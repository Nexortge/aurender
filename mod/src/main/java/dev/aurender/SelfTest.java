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
    /** -Daurender.panelshots=true: the viewer with its render panel and without (Tab), a screenshot each, the layout, then quit. */
    private static final boolean PANELSHOTS = Boolean.getBoolean("aurender.panelshots");
    private static final boolean NOSTART = Boolean.getBoolean("aurender.nostart");
    /** Developer check: in the test world take an in-game screenshot (with the client's own crosshair), then quit. */
    private static final boolean SHOT = Boolean.getBoolean("aurender.shot");
    private static final boolean TWO_TAKES = Boolean.getBoolean("aurender.twotakes");
    /** -Daurender.colourcheck=true: the colour pass on this GPU against the CPU's maths (ColourPass.gpuCheck), then quit. */
    private static final boolean COLOURCHECK = Boolean.getBoolean("aurender.colourcheck");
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
                if (COLOURCHECK) {
                    if (timer == 40) {
                        for (String line : ColourPass.gpuCheck()) {
                            AurenderMod.LOG.info("[colour] " + line);
                        }
                        mc.shutdown();
                    }
                    break;
                }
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
                    // colorOn=true, colorLut=... in selftest.properties: this render's colour grade
                    AurenderMod.colour = ColourGrade.load(System.getProperties(), AurenderMod.colour);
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
                if (timer >= (script != null ? LiveLookScript.LENGTH : PVP ? 360 : RECORD_TICKS)) {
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
                if (VIEWER && Replay.active != null && Replay.active.isPreview() && timer == 200) {
                    // what a user does in the viewer: change options, pick 240 fps, press render
                    AurenderMod.LOG.info("[selftest] viewer: changing fov and render distance, rendering at 240 fps");
                    mc.gameSettings.fovSetting = 90f;
                    mc.gameSettings.renderDistanceChunks = 6;
                    mc.renderGlobal.loadRenderers();
                    AurenderMod.outputFps = Integer.getInteger("aurender.viewer.fps", 240);
                    AurenderMod.subframes = 8;
                    AurenderMod.blend = Boolean.parseBoolean(System.getProperty("aurender.viewer.blend", "true"));
                    AurenderMod.outputPng = Boolean.getBoolean("aurender.viewer.png");
                    AurenderMod.maxSeconds = Integer.getInteger("aurender.viewer.seconds", 0);
                    Replay.active.startRender();
                }
                if (VIEWER && Replay.active != null && backFromRender(Replay.active)) {
                    Replay.abort(); // the render from the viewer is done and the viewer is back: on to the checks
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
            File sound = SoundFiles.existing(recorded);
            if (sound != null) {
                for (File v : videos) {
                    if (v.isFile()) {
                        String what = "its video has the sound tracks the audio settings choose (" + AurenderMod.audio + ")";
                        try {
                            java.util.List<String> want = AurenderMod.audio.titlesOut(SoundMux.probe(AurenderMod.ffmpegPath, sound).audioTitles);
                            SoundMux.Info i = SoundMux.probe(AurenderMod.ffmpegPath, v);
                            check(what, i.audioTitles.equals(want), i.audio + " " + i.audioTitles + ", wanted " + want);
                        } catch (Exception e) {
                            check(what, false, e.toString());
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



    /** A render from the viewer has ended and the viewer is back (logged once). */
    private boolean backFromRender(Replay r) {
        if (!r.isPreview() || r.renderedTo() == null && r.renderStopped() == null) {
            return false;
        }
        AurenderMod.LOG.info("[selftest] back in the viewer after the render: made=" + r.renderedTo() + " stopped=" + r.renderStopped());
        return true;
    }

    private long viewStart;
    private boolean pressedEsc, loggedAfter, finishedView;
    private boolean viewRendered;

    /** Viewer check on wall-clock time, since no client ticks run while the viewer is paused or a menu is open. */
    private void viewerCheck() {
        if (VIEWREC != null && stage == Stage.VIEWING && Integer.getInteger("aurender.previewcheck") != null) {
            previewCheck();
            return;
        }
        // -Daurender.viewrender=<s>: after that many seconds in the viewer, press Render there (the render rejoins the world,
        // unlike a render started from the main menu); the game quits once the render is over and the viewer is back
        if (VIEWREC != null && stage == Stage.VIEWING && Integer.getInteger("aurender.viewrender") != null) {
            if (viewStart == 0) {
                viewStart = System.nanoTime();
            }
            Replay r = Replay.active;
            if (!viewRendered && r != null && (System.nanoTime() - viewStart) / 1e9 > Integer.getInteger("aurender.viewrender")) {
                viewRendered = true;
                AurenderMod.LOG.info("[selftest] pressing Render in the viewer");
                r.startRender();
            } else if (viewRendered && (r == null || backFromRender(r))) {
                Replay.abort();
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
        if (PANELSHOTS) {
            panelShots(sec);
            return;
        }
        Replay r = Replay.active;
        if (sec > 6 && !pressedEsc && mc.currentScreen != null) {
            pressedEsc = true;
            AurenderMod.LOG.info("[view] before Esc: screen=" + mc.currentScreen.getClass().getName() + " pumps=" + (r == null ? -1 : r.inputPumps));
            ViewerPanel.openMenu(); // what Esc does in the viewer
        }
        if (sec > 9 && pressedEsc && !loggedAfter) {
            loggedAfter = true;
            AurenderMod.LOG.info("[view] 3 s after Esc: screen=" + (mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getName())
                    + " menu open=" + ViewerPanel.menuOpen() + " pumps=" + (r == null ? -1 : r.inputPumps) + " (grows every frame while the menu is open)");
            ViewerPanel.closeMenu();
        }
        if (sec > 11) {
            finishedView = true;
            Replay.abort();
            mc.shutdown();
        }
    }

    private int previewStep;
    private double previewNext;
    private byte[] preview0, preview10;
    private long previewFrame0 = -1, previewFrame10 = -1;

    /**
     * Ticket 07 (-Daurender.previewcheck=<s>, with viewrec): after that many seconds in the viewer, an in point on the
     * next frame and Apply there (video frame 0), then 10 frames on and Apply again (frame 10); then the same cut is
     * rendered as PNG images and both previews are compared with the video's frames, byte for byte. Blended (8 subframes
     * at intensity 1.5, so frames overlap) and colour-graded. Screenshots of the viewer with the result and the original.
     */
    private void previewCheck() {
        if (viewStart == 0) {
            viewStart = System.nanoTime();
        }
        double sec = (System.nanoTime() - viewStart) / 1e9;
        Replay r = Replay.active;
        File shots = new File(mc.mcDataDir, "screenshots");
        if (r == null) {
            AurenderMod.LOG.info("[preview] FAIL: the replay closed at step " + previewStep);
            mc.shutdown();
            return;
        }
        if (sec < previewNext) {
            return;
        }
        switch (previewStep) {
            case 0:
                if (sec > Integer.getInteger("aurender.previewcheck") && r.isPreview() && !r.rendering()) {
                    AurenderMod.outputFps = 60;
                    AurenderMod.blend = true;
                    AurenderMod.subframes = 8;
                    AurenderMod.shutter = 1.5;
                    AurenderMod.colour = ColourGrade.DEFAULT.withOn(true).withBrightness(1.15).withSaturation(1.3);
                    r.stepFrame(1);
                    r.setRange(r.posNs(), r.posNs() + 1_000_000_000L);
                    AurenderMod.LOG.info("[preview] in point at " + r.posNs() / 1e9 + " s, Apply");
                    r.applyPreview();
                    previewStep++;
                }
                break;
            case 1:
            case 3:
                if (r.isPreview() && !r.applyingPreview() && (PreviewFrame.ready() || r.renderStopped() != null)) {
                    boolean first = previewStep == 1;
                    if (!PreviewFrame.ready()) {
                        AurenderMod.LOG.info("[preview] FAIL: Apply stopped: " + r.renderStopped());
                        Replay.abort();
                        mc.shutdown();
                        return;
                    }
                    AurenderMod.LOG.info("[preview] ready: frame " + PreviewFrame.frame() + " (in the cut " + PreviewFrame.inCut() + "), "
                            + PreviewFrame.width() + "x" + PreviewFrame.height() + ", viewer at " + r.posNs() / 1e9 + " s, paused " + r.isPaused());
                    if (first) {
                        preview0 = PreviewFrame.pixels();
                        previewFrame0 = PreviewFrame.frame();
                    } else {
                        preview10 = PreviewFrame.pixels();
                        previewFrame10 = PreviewFrame.frame();
                        ViewerFrame.shoot(new File(shots, "aurender-preview-result.png"));
                    }
                    previewStep++;
                    previewNext = sec + 2; // the viewer back running, at the spot
                }
                break;
            case 2:
                AurenderMod.LOG.info("[preview] still there after 2 s: " + PreviewFrame.ready() + "; 10 frames on, Apply");
                for (int i = 0; i < 10; i++) {
                    r.stepFrame(1);
                }
                r.applyPreview();
                previewStep++;
                break;
            case 4:
                PreviewFrame.showResult(false);
                ViewerFrame.shoot(new File(shots, "aurender-preview-original.png"));
                previewStep++;
                previewNext = sec + 1;
                break;
            case 5:
                AurenderMod.outputPng = true;
                AurenderMod.LOG.info("[preview] rendering the cut as PNG images");
                r.startRender();
                previewStep++;
                break;
            case 6:
                if (backFromRender(r)) {
                    File dir = r.renderedTo();
                    comparePreview(dir, previewFrame0, preview0);
                    comparePreview(dir, previewFrame10, preview10);
                    previewStep++;
                    Replay.abort();
                    mc.shutdown();
                }
                break;
            default:
                break;
        }
    }

    /** The preview's bytes (GL rows, bottom-up RGB) against the video's frame {@code k} (k + 1 in the PNG names). */
    private static void comparePreview(File dir, long k, byte[] px) {
        if (dir == null || px == null || k < 0) {
            AurenderMod.LOG.info("[preview] FAIL: nothing to compare (images " + dir + ", frame " + k + ")");
            return;
        }
        try {
            java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new File(dir, String.format("%06d.png", k + 1)));
            int w = img.getWidth(), h = img.getHeight();
            if ((long) w * h * 3 != px.length) {
                AurenderMod.LOG.info("[preview] FAIL: frame " + k + " is " + w + "x" + h + ", the preview has " + px.length / 3 + " pixels");
                return;
            }
            long differ = 0, sum = 0;
            int max = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int rgb = img.getRGB(x, y);
                    int o = ((h - 1 - y) * w + x) * 3;
                    int d = Math.max(Math.abs((rgb >> 16 & 255) - (px[o] & 255)),
                            Math.max(Math.abs((rgb >> 8 & 255) - (px[o + 1] & 255)), Math.abs((rgb & 255) - (px[o + 2] & 255))));
                    if (d > 0) {
                        differ++;
                        sum += d;
                        max = Math.max(max, d);
                    }
                }
            }
            AurenderMod.LOG.info("[preview] " + (differ == 0 ? "ok" : "FAIL") + ": preview of frame " + k + " against the video's frame: "
                    + differ + " of " + (long) w * h + " pixels differ, by at most " + max + (differ > 0 ? String.format(", %.2f on average", sum / (double) differ) : ""));
        } catch (Exception e) {
            AurenderMod.LOG.info("[preview] FAIL: could not read frame " + k + ": " + e);
        }
    }

    private int panelStep;

    /**
     * Viewer pictures (-Daurender.panelshots): screenshots/aurender-viewer-*.png of the panel, the picture without it
     * (Tab), the Esc menu, a short render from the panel (10 s of video at most) while it runs and once the viewer is back, with
     * the layout and the outcome in the log; then quit.
     */
    private void panelShots(double sec) {
        java.io.File dir = new java.io.File(mc.mcDataDir, "screenshots");
        Replay r = Replay.active;
        if (r == null) {
            AurenderMod.LOG.info("[panelshot] the replay closed at step " + panelStep);
            finishedView = true;
            mc.shutdown();
            return;
        }
        switch (panelStep) {
            case 0:
                if (sec > 8) {
                    panelStep++;
                    logPanelLayout("with panel");
                    ViewerFrame.shoot(new java.io.File(dir, "aurender-viewer-panel.png"));
                }
                break;
            case 1:
                if (sec > 9) {
                    panelStep++;
                    ViewerPanel.toggle();
                }
                break;
            case 2:
                if (sec > 11) {
                    panelStep++;
                    logPanelLayout("panel hidden");
                    ViewerFrame.shoot(new java.io.File(dir, "aurender-viewer-nopanel.png"));
                }
                break;
            case 3:
                if (sec > 12) {
                    panelStep++;
                    ViewerPanel.toggle();
                    ViewerPanel.openMenu();
                }
                break;
            case 4:
                if (sec > 13.5) {
                    panelStep++;
                    AurenderMod.LOG.info("[panelshot] Esc menu open=" + ViewerPanel.menuOpen() + ", screen=" + screenName());
                    ViewerFrame.shoot(new java.io.File(dir, "aurender-viewer-menu.png"));
                }
                break;
            case 5:
                if (sec > 14.5) {
                    panelStep++;
                    ViewerPanel.closeMenu();
                    AurenderMod.maxSeconds = 10;
                    viewPosBefore = r.posNs();
                    AurenderMod.LOG.info("[panelshot] pressing Render at " + viewPosBefore / 1e9 + " s (10 s of video at most)");
                    r.startRender();
                }
                break;
            case 6:
                if (r.isPreview() && (r.renderedTo() != null || r.renderStopped() != null)) {
                    panelStep++; // done before a progress picture could be taken
                    AurenderMod.LOG.info("[panelshot] the render ended before it reached 20 %");
                } else if (r.rendering() && r.jobProgress() > 0.2) {
                    panelStep++;
                    AurenderMod.LOG.info("[panelshot] rendering: " + Math.round(r.jobProgress() * 100) + " %, " + r.renderSecondsLeft() + " s left, framing=" + ViewerFrame.framing());
                    ViewerFrame.shoot(new java.io.File(dir, "aurender-viewer-rendering.png"));
                }
                break;
            case 7:
                if (r.isPreview() && (r.renderedTo() != null || r.renderStopped() != null)) {
                    panelStep++;
                    panelBackAt = sec;
                }
                break;
            case 8:
                if (sec > panelBackAt + 4) {
                    panelStep++;
                    java.io.File made = r.renderedTo();
                    AurenderMod.LOG.info("[panelshot] back in the viewer at " + r.posNs() / 1e9 + " s (was " + viewPosBefore / 1e9 + " s), paused="
                            + r.isPaused() + ", made=" + made + (made != null && made.isFile() ? " (" + made.length() + " bytes)" : "")
                            + ", stopped=" + r.renderStopped());
                    ViewerFrame.shoot(new java.io.File(dir, "aurender-viewer-saved.png"));
                }
                break;
            case 9:
                if (sec > panelBackAt + 5) {
                    panelStep++;
                    finishedView = true;
                    Replay.abort();
                    mc.shutdown();
                }
                break;
            default:
                break;
        }
    }

    private long viewPosBefore;
    private double panelBackAt;

    private void logPanelLayout(String what) {
        int[] p = ViewerFrame.pictureRect();
        AurenderMod.LOG.info("[panelshot] " + what + ": window " + org.lwjgl.opengl.Display.getWidth() + "x" + org.lwjgl.opengl.Display.getHeight()
                + ", game drawn at " + mc.displayWidth + "x" + mc.displayHeight + " (GUI scale " + new net.minecraft.client.gui.ScaledResolution(mc).getScaleFactor()
                + "), picture at " + p[0] + "," + p[1] + " size " + p[2] + "x" + p[3] + ", framing=" + ViewerFrame.framing()
                + ", screen=" + screenName());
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
