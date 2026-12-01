package dev.aurender;

import org.lwjgl.opengl.Display;

import java.util.Locale;

/**
 * Helpers for the export settings the viewer's render panel edits (output fps, blending, size, ...): the render size,
 * typed sizes, and the "large render" check before a render the player may not expect to be this big or this slow.
 * The values themselves live in AurenderMod.
 */
final class ExportSettings {
    private ExportSettings() {
    }

    /** Bounds for a typed render size, as for renderWidth/renderHeight in aurender.properties. */
    static final int MIN_SIZE = 16, MAX_W = 7680, MAX_H = 4320;
    /** The size presets of the panel (0 x 0 = the window's size). */
    static final int[][] SIZES = {{0, 0}, {1280, 720}, {1920, 1080}, {2560, 1440}, {3840, 2160}};

    /** The size a render will have (and the viewer draws the game at): the one chosen, or the game window's. */
    static int renderWidth() {
        return customSize() ? AurenderMod.renderWidth : Math.max(1, Display.getWidth());
    }

    static int renderHeight() {
        return customSize() ? AurenderMod.renderHeight : Math.max(1, Display.getHeight());
    }

    private static boolean customSize() {
        return AurenderMod.renderWidth > 0 && AurenderMod.renderHeight > 0;
    }

    /** "2560x1080" (also "2560 x 1080" or "2560*1080") as {width, height}, both even and in range; null when it is not a size. */
    static int[] parseSize(String text) {
        String[] parts = text.trim().toLowerCase(Locale.ROOT).split("\\s*[x*]\\s*");
        if (parts.length != 2) {
            return null;
        }
        try {
            int w = Integer.parseInt(parts[0].trim()) / 2 * 2, h = Integer.parseInt(parts[1].trim()) / 2 * 2;
            return w >= MIN_SIZE && h >= MIN_SIZE && w <= MAX_W && h <= MAX_H ? new int[]{w, h} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Rough time to draw one subframe and hand it to the encoder at 1080p, from render logs (about 7.6 ms). */
    private static final double MS_PER_SUBFRAME_1080P = 8.0;

    /**
     * What a render with the current settings will produce, when it is big enough to be worth a look first (over 1,000
     * fps, over 5 GB, or more than half the free space): the lines of the check, else null. The size is a rough
     * estimate: how well frames compress depends on the scene and on how alike neighbouring frames are (very alike at
     * high frame rates).
     */
    static String[] bigRender(Replay r, int w, int h) {
        double seconds = (r.rangeActive() ? r.outNs() - r.inNs() : r.totalNs()) / 1e9;
        if (AurenderMod.maxSeconds > 0) {
            seconds = Math.min(seconds, AurenderMod.maxSeconds);
        }
        int fps = AurenderMod.outputFps;
        long frames = (long) Math.ceil(seconds * fps);
        int subframes = AurenderMod.blend ? Math.max(1, AurenderMod.subframes) : 1;
        // subframes drawn per output frame: an intensity over 1 shares subframes between neighbouring frames
        BlendPlan plan = new BlendPlan(subframes, AurenderMod.shutter, AurenderMod.weighting);
        int draws = subframes > 1 ? Math.min(plan.n, plan.perFrame) : 1;
        double bytesPerPixel;
        String kind;
        if (AurenderMod.outputPng) {
            bytesPerPixel = 0.6; // measured 0.3 on a flat test world; busier scenes compress worse
            kind = "PNG images";
        } else if (Encoders.lossless(AurenderMod.encoderArgs)) {
            bytesPerPixel = Math.min(0.4, 0.016 * Math.sqrt(5000.0 / fps)); // measured 0.016 at 5,000 fps, 1080p, lossless
            kind = "lossless HEVC video";
        } else {
            bytesPerPixel = 0.065 * Math.sqrt(60.0 / Math.max(60, fps));
            kind = "video";
        }
        long bytes = (long) (frames * (double) w * h * bytesPerPixel);
        java.io.File dir = Library.root();
        long free = (dir.isDirectory() ? dir : dir.getParentFile()).getUsableSpace();
        boolean big = fps > 1000 || bytes > (5L << 30) || (free > 0 && bytes > free / 2);
        if (!big) {
            return null;
        }
        double minutes = frames * draws * MS_PER_SUBFRAME_1080P * ((double) w * h / (1920.0 * 1080.0)) / 60000.0;
        return new String[]{
                String.format("%,d frames: %.1f s at %,d fps, %d x %d", frames, seconds, fps, w, h),
                "Estimated size: about " + size(bytes) + " of " + kind + " (could be half or twice that)",
                "Free space on that drive: " + size(free) + (bytes > free ? "  - probably not enough" : ""),
                "Render time: about " + (minutes < 1 ? "a minute" : String.format("%.0f minutes", minutes)) + (subframes > 1 ? " (" + subframes + " subframes per frame)" : ""),
        };
    }

    private static String size(long bytes) {
        if (bytes >= (1L << 30)) {
            return String.format("%.1f GB", bytes / (double) (1L << 30));
        }
        return String.format("%.0f MB", Math.max(1, bytes / (double) (1L << 20)));
    }
}
