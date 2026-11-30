package dev.aurender;

/**
 * The camera sample rate: which drawn frames keep their camera sample (REC_FRAME). Renders blend the camera between
 * samples, so most frames of a 3000 fps game add nothing but file size. Looks, inputs, screens and the mouse are not
 * thinned: they are written at the frame they change.
 */
final class CameraSampler {
    /** When the last sample was kept, on the recording clock. */
    private long lastT = Long.MIN_VALUE / 2;

    /**
     * True if the frame at {@code t} keeps its camera sample: at least 1/rate seconds since the last kept one, every frame
     * when rate is 0 or less, the first frame after the clock restarted (a new connection), and a frame the self-test
     * saves live (the diff compares exact frames).
     */
    boolean keep(long t, int rate, boolean liveFrame) {
        long since = t - lastT;
        if (rate > 0 && since >= 0 && since < 1_000_000_000L / rate && !liveFrame) {
            return false;
        }
        lastT = t;
        return true;
    }
}
