package dev.aurender;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The recorded look: what the player's own game decided about the view, saved as it changes and always replayed from
 * the recording (whatever the current settings are). The F5 view, the final FOV of the world and of the hand (as the
 * game's FOV calculation returned it, so every zoom mod, the bow pull, sprint and speed are in it) and the game's FPS
 * counter.
 * <p>
 * Written only when it changes, plus the frame before a change when that frame was not written, so reading back with
 * the FOVs drawn straight between samples gives every live frame exactly; the view and the FPS counter step. A
 * keyframe after every tick repeats the last frame's look, so a file that starts at any tick knows it from its first
 * frame on.
 */
final class LookTrack {
    static final class Look {
        /** 0 first person, 1 behind, 2 in front. */
        final int view;
        /** NaN until the first frame that drew a world; after that, the last FOV the game worked out. */
        final float worldFov, handFov;
        final int fps;

        Look(int view, float worldFov, float handFov, int fps) {
            this.view = view;
            this.worldFov = worldFov;
            this.handFov = handFov;
            this.fps = fps;
        }

        boolean same(Look o) {
            return o != null && view == o.view && fps == o.fps && Float.floatToIntBits(worldFov) == Float.floatToIntBits(o.worldFov)
                    && Float.floatToIntBits(handFov) == Float.floatToIntBits(o.handFov);
        }

        @Override
        public String toString() {
            return "view " + view + ", fov " + worldFov + "/" + handFov + ", fps " + fps;
        }
    }

    static final class Sample {
        final long t;
        final Look look;
        /** Written after a tick, not because the look changed. */
        final boolean keyframe;

        Sample(long t, Look look, boolean keyframe) {
            this.t = t;
            this.look = look;
            this.keyframe = keyframe;
        }
    }

    /** The recorder's side: given each live frame's look, which samples go into the file. */
    static final class Changes {
        private Look last;
        private long lastT;
        private boolean lastWritten;

        /** This frame's samples to write, oldest first (none, the frame, or the frame before it and the frame). */
        List<Sample> frame(long t, Look look) {
            if (look.same(last)) {
                lastT = t;
                lastWritten = false;
                return Collections.emptyList();
            }
            List<Sample> out = new ArrayList<Sample>(2);
            if (last != null && !lastWritten) {
                out.add(new Sample(lastT, last, false));
            }
            out.add(new Sample(t, look, false));
            last = look;
            lastT = t;
            lastWritten = true;
            return out;
        }

        /** The last frame's look again, after a tick; null before the first frame. */
        Sample keyframe() {
            if (last == null) {
                return null;
            }
            lastWritten = true;
            return new Sample(lastT, last, true);
        }
    }

    // ---- the replay's side ----

    private final List<Sample> samples = new ArrayList<Sample>();
    private long[] t = new long[0];

    void add(long t, Look look) {
        samples.add(new Sample(t, look, false));
    }

    /** Call once every sample is added. */
    void finish() {
        // a keyframe can repeat a frame that is already in: same time, same look, so the order among those does not matter
        Collections.sort(samples, (a, b) -> Long.compare(a.t, b.t));
        t = new long[samples.size()];
        for (int i = 0; i < t.length; i++) {
            t[i] = samples.get(i).t;
        }
    }

    boolean isEmpty() {
        return t.length == 0;
    }

    /** The look at recording time {@code at}, or null when nothing was recorded. */
    Look at(long at) {
        int n = t.length;
        if (n == 0) {
            return null;
        }
        // the last sample at or before `at`
        int lo = 0, hi = n - 1;
        if (at < t[0]) {
            return samples.get(0).look;
        }
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (t[mid] <= at) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        Look a = samples.get(lo).look;
        if (lo + 1 >= n || t[lo + 1] <= t[lo]) {
            return a;
        }
        Look b = samples.get(lo + 1).look;
        float f = (float) ((at - t[lo]) / (double) (t[lo + 1] - t[lo]));
        return new Look(a.view, a.worldFov + (b.worldFov - a.worldFov) * f, a.handFov + (b.handFov - a.handFov) * f, a.fps);
    }
}
