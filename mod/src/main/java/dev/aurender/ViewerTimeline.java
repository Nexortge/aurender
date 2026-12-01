package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;

import java.util.Locale;

/**
 * The viewer's timeline bar across the top: click or drag to jump, wheel to zoom, drag the green and red handles (or
 * press I and O) to choose which part of the recording gets rendered, a red marker at each kill. Drawn by the viewer
 * screen in GUI units of whatever it is drawn into: the window beside the render panel (ViewerFrame), else the screen.
 */
final class ViewerTimeline extends Gui {
    private static final int BAR_Y0 = 16, BAR_Y1 = 34, MARGIN = 14, HANDLE_GRAB = 5;
    /** The strip the timeline and its line of text take at the top. */
    static final int STRIP = BAR_Y1 + 18;
    private static final double[] STEPS = {0.1, 0.2, 0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1800, 3600};
    private static final long MIN_VIEW_NS = 2_000_000_000L;

    private enum Drag { NONE, SEEK, IN, OUT }

    /** The visible window of the timeline, in ns from the recording start. */
    private long viewStart;
    private long viewLen = -1;
    private Drag drag = Drag.NONE;
    private long dragNs;
    /** Right edge of the area the bar spans (GUI units), from the last draw. */
    private int areaW = 320;

    // ---- geometry ----

    private int x0() {
        return MARGIN;
    }

    private int x1() {
        return Math.max(x0() + 20, areaW - MARGIN);
    }

    private static long total(Replay r) {
        return Math.max(1, r.totalNs());
    }

    private void fitView(Replay r) {
        long t = total(r);
        if (viewLen < 0 || viewLen > t) {
            viewLen = t;
        }
        long minLen = Math.min(t, MIN_VIEW_NS);
        viewLen = Math.max(minLen, viewLen);
        viewStart = Math.max(0, Math.min(t - viewLen, viewStart));
    }

    private int toX(long ns) {
        return x0() + (int) ((ns - viewStart) * (double) (x1() - x0()) / viewLen);
    }

    private long toNs(Replay r, int x) {
        double f = (x - x0()) / (double) (x1() - x0());
        return Math.max(0, Math.min(total(r) - 1, viewStart + (long) (f * viewLen)));
    }

    private static String fmt(long ns) {
        return RenderRange.format(ns / 1e9);
    }

    boolean dragging() {
        return drag != Drag.NONE;
    }

    // ---- drawing ----

    /** Draws the bar across {@code width} GUI units at the top, with {@code mouseX/Y} in the same units. */
    void draw(Minecraft mc, int width, int mouseX, int mouseY) {
        areaW = width;
        Replay r = Replay.active;
        if (r == null || !r.isPreview()) {
            return;
        }
        FontRenderer font = mc.fontRendererObj;
        fitView(r);
        // keep the playhead in view while playing
        long pos = drag == Drag.SEEK ? dragNs : r.posNs();
        if (drag == Drag.NONE && !r.isPaused() && viewLen < total(r)) {
            if (pos > viewStart + viewLen - viewLen / 20 || pos < viewStart) {
                viewStart = Math.max(0, Math.min(total(r) - viewLen, pos - viewLen / 10));
            }
        }
        int xa = x0(), xb = x1();
        drawRect(xa - 3, BAR_Y0 - 3, xb + 3, BAR_Y1 + 3, 0x99000000);
        drawRect(xa, BAR_Y0, xb, BAR_Y1, 0xCC202020);

        // selected range
        long in = drag == Drag.IN ? dragNs : r.inNs();
        long out = drag == Drag.OUT ? dragNs : r.outNs();
        boolean sel = r.rangeActive() || drag == Drag.IN || drag == Drag.OUT;
        if (sel) {
            int ix = Math.max(xa, Math.min(xb, toX(in)));
            int ox = Math.max(xa, Math.min(xb, toX(out)));
            if (ox > ix) {
                drawRect(ix, BAR_Y0, ox, BAR_Y1, 0x8844AAFF);
            }
        }

        // ticks and labels
        double secsPerPx = (viewLen / 1e9) / (xb - xa);
        double major = STEPS[STEPS.length - 1];
        for (double step : STEPS) {
            if (step / secsPerPx >= 70) {
                major = step;
                break;
            }
        }
        double minor = major / 5;
        double viewStartS = viewStart / 1e9, viewEndS = (viewStart + viewLen) / 1e9;
        if (minor / secsPerPx >= 6) {
            for (double t = Math.ceil(viewStartS / minor) * minor; t <= viewEndS; t += minor) {
                int x = toX((long) (t * 1e9));
                drawRect(x, BAR_Y1 - 4, x + 1, BAR_Y1, 0x99FFFFFF);
            }
        }
        for (double t = Math.ceil(viewStartS / major) * major; t <= viewEndS; t += major) {
            int x = toX((long) (t * 1e9));
            drawRect(x, BAR_Y1 - 8, x + 1, BAR_Y1, 0xFFCCCCCC);
            String label = major < 1 ? String.format(Locale.ROOT, "%.1f", t) : RenderRange.format(t).replace(".0", "");
            drawString(font, label, x + 2, BAR_Y0 + 2, 0xAAAAAA);
        }

        // range handles
        if (sel) {
            drawHandle(toX(in), 0xFF55FF55, true);
            drawHandle(toX(out), 0xFFFF5555, false);
        }

        // kills: a red marker above the bar at each one, with the victim under the pointer
        java.util.List<KillMarks.Kill> kills = r.kills();
        KillMarks.Kill hovered = null;
        for (KillMarks.Kill k : kills) {
            if (k.ns < viewStart || k.ns > viewStart + viewLen) {
                continue;
            }
            int kx = toX(k.ns);
            drawRect(kx - 1, BAR_Y0 - 9, kx + 2, BAR_Y1, 0xFFFF3B3B);
            drawRect(kx - 3, BAR_Y0 - 12, kx + 4, BAR_Y0 - 8, 0xFFFF3B3B);
            drawRect(kx - 2, BAR_Y0 - 11, kx + 3, BAR_Y0 - 9, 0xFFFFD0D0);
            if (hovered == null && Math.abs(mouseX - kx) <= 4 && mouseY >= BAR_Y0 - 14 && mouseY <= BAR_Y1 + 4) {
                hovered = k;
            }
        }
        if (hovered != null) {
            String tip = "Kill: " + hovered.victim + "  " + fmt(hovered.ns);
            int w = font.getStringWidth(tip);
            int tx = Math.max(2, Math.min(width - w - 6, mouseX - w / 2));
            drawRect(tx - 2, BAR_Y1 + 36, tx + w + 3, BAR_Y1 + 48, 0xDD000000);
            drawString(font, tip, tx, BAR_Y1 + 38, 0xFF7B7B);
        }

        // playhead
        int px = Math.max(xa, Math.min(xb, toX(pos)));
        drawRect(px - 1, BAR_Y0 - 3, px + 1, BAR_Y1 + 3, 0xFFFFFFFF);
        drawRect(px - 3, BAR_Y0 - 5, px + 3, BAR_Y0 - 2, 0xFFFFFFFF);

        // text under the bar
        String line = fmt(r.posNs()) + " / " + fmt(total(r)) + (r.isPaused() ? "  (paused)" : "");
        if (r.rangeActive()) {
            line += "     Render: " + fmt(in) + " - " + fmt(out) + "  (" + String.format(Locale.ROOT, "%.1f", (out - in) / 1e9) + " s)";
        } else {
            line += "     Render: whole recording";
        }
        if (r.isLooping()) {
            line += "     looping the selection";
        }
        if (!kills.isEmpty()) {
            line += "     Kills: " + kills.size();
        }
        drawString(font, line, xa, BAR_Y1 + 6, 0xFFFFFF);

        // time under the pointer
        if (mouseY >= BAR_Y0 - 3 && mouseY <= BAR_Y1 + 3 && mouseX >= xa && mouseX <= xb && drag == Drag.NONE) {
            String tip = fmt(toNs(r, mouseX));
            int w = font.getStringWidth(tip);
            int tx = Math.max(2, Math.min(width - w - 6, mouseX - w / 2));
            drawRect(tx - 2, BAR_Y1 + 20, tx + w + 3, BAR_Y1 + 32, 0xCC000000);
            drawString(font, tip, tx, BAR_Y1 + 22, 0xFFFFFF);
        }
    }

    private void drawHandle(int x, int color, boolean isIn) {
        drawRect(x - 1, BAR_Y0 - 2, x + 2, BAR_Y1 + 2, color);
        drawRect(x + (isIn ? 2 : -6), BAR_Y0 - 2, x + (isIn ? 6 : -2), BAR_Y0 + 3, color);
        drawRect(x + (isIn ? 2 : -6), BAR_Y1 - 3, x + (isIn ? 6 : -2), BAR_Y1 + 2, color);
    }

    // ---- mouse (GUI units of the last draw) ----

    boolean onBar(int x, int y) {
        return y >= BAR_Y0 - 14 && y <= BAR_Y1 + 4 && x >= x0() - 4 && x <= x1() + 4;
    }

    /** A left press: on a kill jumps 3 s before it, else starts dragging a handle or the playhead. False when not on the bar. */
    boolean press(int x, int y) {
        Replay r = Replay.active;
        if (r == null || !r.isPreview() || !onBar(x, y)) {
            return false;
        }
        fitView(r);
        for (KillMarks.Kill k : r.kills()) {
            if (k.ns >= viewStart && k.ns <= viewStart + viewLen && Math.abs(x - toX(k.ns)) <= 4 && y < BAR_Y0 + 4) {
                r.seekRel(Math.max(0, k.ns - 3_000_000_000L));
                return true;
            }
        }
        if (r.rangeActive() && Math.abs(x - toX(r.inNs())) <= HANDLE_GRAB) {
            drag = Drag.IN;
            dragNs = r.inNs();
        } else if (r.rangeActive() && Math.abs(x - toX(r.outNs())) <= HANDLE_GRAB) {
            drag = Drag.OUT;
            dragNs = r.outNs();
        } else {
            drag = Drag.SEEK;
            dragNs = toNs(r, x);
        }
        return true;
    }

    void move(int x) {
        Replay r = Replay.active;
        if (r == null || drag == Drag.NONE) {
            return;
        }
        dragNs = toNs(r, x);
        if (drag == Drag.IN) {
            dragNs = Math.min(dragNs, r.outNs() - 200_000_000L);
        } else if (drag == Drag.OUT) {
            dragNs = Math.max(dragNs, r.inNs() + 200_000_000L);
        }
    }

    void release() {
        Replay r = Replay.active;
        Drag d = drag;
        drag = Drag.NONE;
        if (r == null || d == Drag.NONE) {
            return;
        }
        if (d == Drag.SEEK) {
            r.seekRel(dragNs);
        } else if (d == Drag.IN) {
            r.setRange(dragNs, r.outNs());
        } else if (d == Drag.OUT) {
            r.setRange(r.inNs(), dragNs);
        }
    }

    /** Wheel over the bar: zoom around the pointer so what is under it stays put. */
    void zoom(int x, int wheel) {
        Replay r = Replay.active;
        if (wheel == 0 || r == null || !r.isPreview()) {
            return;
        }
        fitView(r);
        long anchor = toNs(r, Math.max(x0(), Math.min(x1(), x)));
        double f = (anchor - viewStart) / (double) viewLen;
        viewLen = wheel > 0 ? (long) (viewLen * 0.8) : (long) (viewLen * 1.25);
        fitView(r);
        viewStart = anchor - (long) (f * viewLen);
        fitView(r);
    }
}
