package dev.aurender;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The measuring stick: compares the frames the replay draws with the live frames they should reproduce. Live and
 * replay frames are paired by recording time. The world (everything before the HUD, the hand included) and the HUD
 * (the pixels the HUD drew, live or in the replay) are scored apart, each exactly (identical pixels, mean difference)
 * and tolerantly (the mean difference at a quarter of the size, so dither and single-pixel edges do not count). The
 * replay draws the frames around each live one too: the offset that fits the world best shows when the replay runs a
 * frame early or late. Next to the pictures, the values that decide them (F5 view, FOV, item use, FPS counter) are
 * compared by name.
 */
final class FrameDiff {
    /** The replay draws this many recorded frames before and after each live one. */
    static final int OFFSETS = 2;
    /** Downscale factor of the tolerant score. */
    private static final int TOLERANT = 4;

    /** One frame's two pictures: the world (read just before the HUD) and the finished frame. GL rows, RGB. */
    static final class Shot {
        final byte[] world, full;

        Shot(byte[] world, byte[] full) {
            this.world = world;
            this.full = full;
        }
    }

    /** What a frame was drawn with: on the live side what the game had, on the replay side what the replay used. */
    static final class Truth {
        int view;
        float worldFov = Float.NaN, handFov = Float.NaN;
        /** The item-in-use count (0 = not using an item) and the item's name. */
        int useCount;
        String useItem = "";
        int fps;
        /** A screen counted as open while the world and hand were drawn (mods hide item-use poses and blur then). */
        boolean screenWhileDrawing;
        /** Live look 2: the player drawn sneaking, the hotbar slot, the Tab list drawn, the crosshair target. */
        boolean sneak, tab;
        int slot;
        String target = "";
        /** The item the hand shows and how far it is raised (it dips on a hotbar switch). */
        String handItem = "";
        float equip;
        /**
         * Live look 3: the open screen's kind, the mouse over it (GUI units, "" without a screen), the item on the
         * cursor, the chat being typed, the GUI scale, the newest chat lines on screen and the world's render distance.
         */
        String screen = "none", mouse = "", cursorItem = "", chatInput = "", chat = "";
        int guiScale, renderDistance;

        void write(DataOutput o) throws IOException {
            o.writeInt(view);
            o.writeFloat(worldFov);
            o.writeFloat(handFov);
            o.writeInt(useCount);
            o.writeUTF(useItem);
            o.writeInt(fps);
            o.writeBoolean(screenWhileDrawing);
            o.writeBoolean(sneak);
            o.writeBoolean(tab);
            o.writeInt(slot);
            o.writeUTF(target);
            o.writeUTF(handItem);
            o.writeFloat(equip);
            o.writeUTF(screen);
            o.writeUTF(mouse);
            o.writeUTF(cursorItem);
            o.writeUTF(chatInput);
            o.writeUTF(chat);
            o.writeInt(guiScale);
            o.writeInt(renderDistance);
        }

        static Truth read(DataInput in) throws IOException {
            Truth t = new Truth();
            t.view = in.readInt();
            t.worldFov = in.readFloat();
            t.handFov = in.readFloat();
            t.useCount = in.readInt();
            t.useItem = in.readUTF();
            t.fps = in.readInt();
            t.screenWhileDrawing = in.readBoolean();
            t.sneak = in.readBoolean();
            t.tab = in.readBoolean();
            t.slot = in.readInt();
            t.target = in.readUTF();
            t.handItem = in.readUTF();
            t.equip = in.readFloat();
            t.screen = in.readUTF();
            t.mouse = in.readUTF();
            t.cursorItem = in.readUTF();
            t.chatInput = in.readUTF();
            t.chat = in.readUTF();
            t.guiScale = in.readInt();
            t.renderDistance = in.readInt();
            return t;
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "view %d, fov %.2f/%.2f, use %d %s, fps %d, screen while drawing %b, sneak %b, slot %d, tab %b, %s, hand %s %.2f, "
                            + "screen %s mouse %s cursor %s typed \"%s\" gui %d rd %d, chat \"%s\"",
                    view, worldFov, handFov, useCount, useItem, fps, screenWhileDrawing, sneak, slot, tab, target, handItem, equip,
                    screen, mouse, cursorItem, chatInput, guiScale, renderDistance, chat);
        }
    }

    /** The totals, for the self-test to print. Means are in levels of 255. */
    static final class Result {
        int compared, notInRecording, blackFrames;
        double worldIdentical, worldMean, worldTolerant;
        double bestWorldIdentical, bestWorldMean;
        double hudIdentical, hudMean, hudTolerant, hudShare;
        /** How often each offset (-OFFSETS..+OFFSETS) fit the world best. */
        int[] offsetCounts = new int[2 * OFFSETS + 1];
        /** Feature name to {frames that differ, frames checked}, only for features that differed. */
        final Map<String, int[]> mismatches = new LinkedHashMap<String, int[]>();
        /** Feature name to its first difference, readable. */
        final Map<String, String> firstMismatch = new LinkedHashMap<String, String>();
        String summary = "";
    }

    private final File dir;
    private final String base;
    private final int w, h;
    private final StringBuilder lines = new StringBuilder();
    private final Result r = new Result();
    private final Map<String, int[]> featureCounts = new LinkedHashMap<String, int[]>();
    private double sumWorldIdentical, sumWorldMean, sumWorldTolerant, sumBestIdentical, sumBestMean;
    private double sumHudIdentical, sumHudMean, sumHudTolerant, sumHudShare;
    private int hudFrames;
    private double worstWorld = -1, worstHud = -1;
    /** The worst frames' pictures, written once at the end: {live, replay} and the time. */
    private Shot[] worstWorldShots, worstHudShots;
    private double worstWorldS, worstHudS;
    private int pictures;

    FrameDiff(File dir, String base, int w, int h) {
        this.dir = dir;
        this.base = base;
        this.w = w;
        this.h = h;
    }

    /** A live frame whose time is not in the recording (trimmed off, or before its first frame): not compared. */
    void notInRecording() {
        r.notInRecording++;
    }

    /**
     * One live frame (at {@code seconds} into the recording) against the replay's frames at offsets -OFFSETS..+OFFSETS
     * (index OFFSETS is the same moment; null where it was not drawn).
     */
    void add(long t, double seconds, Shot live, Truth liveTruth, Shot[] replay, Truth replayTruth) {
        Shot same = replay[OFFSETS];
        if (same == null) {
            notInRecording();
            return;
        }
        r.compared++;
        double[] world = exact(live.world, same.world, null);
        double worldTol = tolerant(live.world, same.world, null);
        int best = OFFSETS;
        double[] bestWorld = world;
        for (int o = 0; o < replay.length; o++) {
            if (replay[o] == null || o == OFFSETS) {
                continue;
            }
            double[] e = exact(live.world, replay[o].world, null);
            if (e[0] < bestWorld[0]) {
                bestWorld = e;
                best = o;
            }
        }
        r.offsetCounts[best]++;
        boolean[] mask = hudMask(live, same);
        double[] hud = exact(live.full, same.full, mask);
        double hudTol = tolerant(live.full, same.full, mask);
        double share = 100.0 * hud[2] / (w * h);
        sumWorldIdentical += world[1];
        sumWorldMean += world[0];
        sumWorldTolerant += worldTol;
        sumBestIdentical += bestWorld[1];
        sumBestMean += bestWorld[0];
        if (hud[2] > 0) {
            hudFrames++;
            sumHudIdentical += hud[1];
            sumHudMean += hud[0];
            sumHudTolerant += hudTol;
        }
        sumHudShare += share;
        boolean black = brightness(same.full) < 2 && brightness(live.full) >= 2;
        if (black) {
            r.blackFrames++;
        }
        String diffs = features(seconds, liveTruth, replayTruth);
        lines.append(String.format(Locale.ROOT,
                "%8.3f s  world %6.2f%% identical, mean %6.3f, tolerant %6.3f, best offset %+d (%6.2f%%)  hud %5.2f%% of picture, %6.2f%% identical, mean %6.3f%s%s%n",
                seconds, world[1], world[0], worldTol, best - OFFSETS, bestWorld[1], share, hud[2] > 0 ? hud[1] : 100.0, hud[0],
                black ? "  BLACK" : "", diffs.isEmpty() ? "" : "  differs: " + diffs));
        if (r.compared == 1) {
            writePngs("first", seconds, live, same);
        }
        if (world[0] > worstWorld) {
            worstWorld = world[0];
            worstWorldShots = new Shot[]{live, same};
            worstWorldS = seconds;
        }
        if (hud[0] > worstHud && hud[2] > 0) {
            worstHud = hud[0];
            worstHudShots = new Shot[]{live, same};
            worstHudS = seconds;
        }
        if (!diffs.isEmpty() && pictures < 6) {
            pictures++;
            writePngs("differs" + pictures, seconds, live, same);
        }
    }

    /** Compares the values by name; returns the names that differ in this frame (empty when all match). */
    private String features(double seconds, Truth live, Truth replay) {
        StringBuilder out = new StringBuilder();
        feature(out, seconds, "F5 view", live.view == replay.view, live.view, replay.view);
        feature(out, seconds, "world FOV", fovSame(live.worldFov, replay.worldFov), live.worldFov, replay.worldFov);
        feature(out, seconds, "hand FOV", fovSame(live.handFov, replay.handFov), live.handFov, replay.handFov);
        feature(out, seconds, "item use", live.useCount == replay.useCount && live.useItem.equals(replay.useItem),
                live.useCount + " " + live.useItem, replay.useCount + " " + replay.useItem);
        feature(out, seconds, "FPS counter", live.fps == replay.fps, live.fps, replay.fps);
        // the player's own screen counts as open while the world draws, as live (live look 3)
        feature(out, seconds, "menu open while drawing", live.screenWhileDrawing == replay.screenWhileDrawing,
                live.screenWhileDrawing, replay.screenWhileDrawing);
        feature(out, seconds, "sneak", live.sneak == replay.sneak, live.sneak, replay.sneak);
        feature(out, seconds, "held slot", live.slot == replay.slot, live.slot, replay.slot);
        feature(out, seconds, "Tab list", live.tab == replay.tab, live.tab, replay.tab);
        feature(out, seconds, "crosshair target", live.target.equals(replay.target), live.target, replay.target);
        feature(out, seconds, "hand item", live.handItem.equals(replay.handItem) && Math.abs(live.equip - replay.equip) < 0.02f,
                String.format(Locale.ROOT, "%s %.2f", live.handItem, live.equip), String.format(Locale.ROOT, "%s %.2f", replay.handItem, replay.equip));
        feature(out, seconds, "open screen", live.screen.equals(replay.screen), live.screen, replay.screen);
        feature(out, seconds, "mouse", live.mouse.equals(replay.mouse), live.mouse, replay.mouse);
        feature(out, seconds, "cursor item", live.cursorItem.equals(replay.cursorItem), live.cursorItem, replay.cursorItem);
        feature(out, seconds, "typed chat", live.chatInput.equals(replay.chatInput), live.chatInput, replay.chatInput);
        feature(out, seconds, "GUI scale", live.guiScale == replay.guiScale, live.guiScale, replay.guiScale);
        feature(out, seconds, "chat lines", live.chat.equals(replay.chat), live.chat, replay.chat);
        feature(out, seconds, "render distance", live.renderDistance == replay.renderDistance, live.renderDistance, replay.renderDistance);
        return out.toString();
    }

    private static boolean fovSame(float a, float b) {
        return Float.isNaN(a) ? Float.isNaN(b) : Math.abs(a - b) < 0.05f;
    }

    private void feature(StringBuilder out, double seconds, String name, boolean same, Object live, Object replay) {
        int[] c = featureCounts.get(name);
        if (c == null) {
            c = new int[2];
            featureCounts.put(name, c);
        }
        c[1]++;
        if (same) {
            return;
        }
        c[0]++;
        r.mismatches.put(name, c);
        if (!r.firstMismatch.containsKey(name)) {
            r.firstMismatch.put(name, String.format(Locale.ROOT, "at %.3f s: live %s, replay %s", seconds, live, replay));
        }
        out.append(out.length() == 0 ? "" : ", ").append(name).append(" (live ").append(live).append(", replay ").append(replay).append(')');
    }

    /** The pixels the HUD drew: where the finished frame differs from its world picture, live or in the replay. */
    static boolean[] hudMask(Shot live, Shot replay) {
        int n = live.full.length / 3;
        boolean[] m = new boolean[n];
        for (int i = 0; i < n; i++) {
            m[i] = differs(live.full, live.world, i) || differs(replay.full, replay.world, i);
        }
        return m;
    }

    private static boolean differs(byte[] a, byte[] b, int px) {
        int o = px * 3;
        return a[o] != b[o] || a[o + 1] != b[o + 1] || a[o + 2] != b[o + 2];
    }

    /** {mean abs difference per channel, % identical pixels, pixels compared}, over the mask (null = all). */
    static double[] exact(byte[] a, byte[] b, boolean[] mask) {
        long sum = 0;
        int same = 0, n = 0;
        for (int px = 0, count = a.length / 3; px < count; px++) {
            if (mask != null && !mask[px]) {
                continue;
            }
            int o = px * 3;
            int d0 = Math.abs((a[o] & 255) - (b[o] & 255));
            int d1 = Math.abs((a[o + 1] & 255) - (b[o + 1] & 255));
            int d2 = Math.abs((a[o + 2] & 255) - (b[o + 2] & 255));
            sum += d0 + d1 + d2;
            if (d0 + d1 + d2 == 0) {
                same++;
            }
            n++;
        }
        return n == 0 ? new double[]{0, 100, 0} : new double[]{sum / (3.0 * n), 100.0 * same / n, n};
    }

    /** Mean abs difference per channel after shrinking both pictures by TOLERANT, over the blocks the mask touches. */
    double tolerant(byte[] a, byte[] b, boolean[] mask) {
        int bw = w / TOLERANT, bh = h / TOLERANT;
        double sum = 0;
        int n = 0;
        for (int by = 0; by < bh; by++) {
            for (int bx = 0; bx < bw; bx++) {
                long[] sa = new long[3], sb = new long[3];
                boolean touched = mask == null;
                for (int y = by * TOLERANT; y < (by + 1) * TOLERANT; y++) {
                    for (int x = bx * TOLERANT; x < (bx + 1) * TOLERANT; x++) {
                        int px = y * w + x;
                        touched |= mask != null && mask[px];
                        for (int c = 0; c < 3; c++) {
                            sa[c] += a[px * 3 + c] & 255;
                            sb[c] += b[px * 3 + c] & 255;
                        }
                    }
                }
                if (!touched) {
                    continue;
                }
                for (int c = 0; c < 3; c++) {
                    sum += Math.abs(sa[c] - sb[c]) / (double) (TOLERANT * TOLERANT);
                }
                n++;
            }
        }
        return n == 0 ? 0 : sum / (3.0 * n);
    }

    private static double brightness(byte[] a) {
        long s = 0;
        for (int i = 0; i < a.length; i += 7) {
            s += a[i] & 255;
        }
        return s / Math.max(1.0, a.length / 7.0);
    }

    /** Totals, the report in aurender/logs/<base>.diff.txt, and the result for the self-test. */
    Result finish() {
        int n = Math.max(1, r.compared);
        r.worldIdentical = sumWorldIdentical / n;
        r.worldMean = sumWorldMean / n;
        r.worldTolerant = sumWorldTolerant / n;
        r.bestWorldIdentical = sumBestIdentical / n;
        r.bestWorldMean = sumBestMean / n;
        r.hudIdentical = hudFrames == 0 ? 100 : sumHudIdentical / hudFrames;
        r.hudMean = hudFrames == 0 ? 0 : sumHudMean / hudFrames;
        r.hudTolerant = hudFrames == 0 ? 0 : sumHudTolerant / hudFrames;
        r.hudShare = sumHudShare / n;
        StringBuilder s = new StringBuilder();
        s.append(String.format(Locale.ROOT, "Compared %d live frames (%d were not in the recording)%s.%n", r.compared, r.notInRecording,
                r.blackFrames > 0 ? ", " + r.blackFrames + " BLACK replay frames" : ""));
        s.append(String.format(Locale.ROOT, "World: %.2f%% identical pixels, mean difference %.3f/255, tolerant %.3f/255; at the best offset %.2f%% identical, mean %.3f.%n",
                r.worldIdentical, r.worldMean, r.worldTolerant, r.bestWorldIdentical, r.bestWorldMean));
        s.append("Best offset (frames, replay vs live):");
        for (int o = 0; o < r.offsetCounts.length; o++) {
            s.append(String.format(Locale.ROOT, " %+d: %d", o - OFFSETS, r.offsetCounts[o]));
        }
        s.append(String.format(Locale.ROOT, ".%nHUD (%.2f%% of the picture): %.2f%% identical pixels, mean difference %.3f/255, tolerant %.3f/255.%n",
                r.hudShare, r.hudIdentical, r.hudMean, r.hudTolerant));
        for (Map.Entry<String, int[]> e : featureCounts.entrySet()) {
            int[] c = e.getValue();
            s.append(c[0] == 0 ? "ok: " : "DIFFERS: ").append(e.getKey()).append(" matched in ").append(c[1] - c[0]).append(" of ").append(c[1])
                    .append(" frames").append(c[0] == 0 ? "" : ", first " + r.firstMismatch.get(e.getKey())).append(String.format("%n"));
        }
        r.summary = s.toString();
        if (worstWorldShots != null) {
            writePngs("worst-world", worstWorldS, worstWorldShots[0], worstWorldShots[1]);
        }
        if (worstHudShots != null) {
            writePngs("worst-hud", worstHudS, worstHudShots[0], worstHudShots[1]);
        }
        try {
            PrintWriter pw = new PrintWriter(new File(dir, base + ".diff.txt"), "UTF-8");
            pw.print(r.summary);
            pw.println();
            pw.print(lines);
            pw.close();
        } catch (IOException e) {
            AurenderMod.LOG.error("Could not write diff report", e);
        }
        return r;
    }

    private void writePngs(String tag, double seconds, Shot live, Shot replay) {
        try {
            ImageIO.write(toImage(live.full, null), "png", new File(dir, base + "." + tag + "-live.png"));
            ImageIO.write(toImage(replay.full, null), "png", new File(dir, base + "." + tag + "-replay.png"));
            ImageIO.write(toImage(live.full, replay.full), "png", new File(dir, base + "." + tag + "-diffx8.png"));
        } catch (IOException e) {
            AurenderMod.LOG.error(String.format(Locale.ROOT, "Could not write diff images at %.3f s", seconds), e);
        }
    }

    /** GL rows run bottom-up, so flip. With a second buffer, draws |a-b| scaled by 8. */
    private BufferedImage toImage(byte[] a, byte[] b) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int o = (y * w + x) * 3;
                int r, g, bl;
                if (b == null) {
                    r = a[o] & 255;
                    g = a[o + 1] & 255;
                    bl = a[o + 2] & 255;
                } else {
                    r = Math.min(255, 8 * Math.abs((a[o] & 255) - (b[o] & 255)));
                    g = Math.min(255, 8 * Math.abs((a[o + 1] & 255) - (b[o + 1] & 255)));
                    bl = Math.min(255, 8 * Math.abs((a[o + 2] & 255) - (b[o + 2] & 255)));
                }
                img.setRGB(x, h - 1 - y, (r << 16) | (g << 8) | bl);
            }
        }
        return img;
    }
}
