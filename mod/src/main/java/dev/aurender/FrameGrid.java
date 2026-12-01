package dev.aurender;

/**
 * The output frame grid of a render: frame m of a range that starts at {@code anchor} starts at
 * anchor + m × {@code nsPerVideoSecond} / fps, in whole ns. The viewer's frame stepping and the render's first and last
 * frame both use it, so in and out points set on a stepped frame are exactly the video's first and last frame.
 * {@code nsPerVideoSecond} is the recorded time one second of video covers: 1 s, or more or less for a speed job.
 *
 * <p>Pure Java, no Minecraft classes, so it can be checked on its own.
 */
final class FrameGrid {
    static final long NS = 1_000_000_000L;

    final long anchor;
    final int fps;
    final long nsPerVideoSecond;

    FrameGrid(long anchor, int fps, long nsPerVideoSecond) {
        this.anchor = anchor;
        this.fps = Math.max(1, fps);
        this.nsPerVideoSecond = Math.max(1, nsPerVideoSecond);
    }

    /** A grid at normal speed. */
    FrameGrid(long anchor, int fps) {
        this(anchor, fps, NS);
    }

    /** When frame m starts (m may be negative: frames before the anchor). */
    long start(long m) {
        return anchor + Math.floorDiv(m * nsPerVideoSecond, (long) fps);
    }

    /** The frame on screen at pos: the last one that starts at or before it. */
    long frameAt(long pos) {
        return Math.floorDiv((pos - anchor + 1) * fps - 1, nsPerVideoSecond);
    }

    /** The start of the next frame after the one on screen; also the end of the one on screen. */
    long next(long pos) {
        return start(frameAt(pos) + 1);
    }

    /** One frame back: the previous frame from a frame start, or the start of the frame on screen from between two frames. */
    long prev(long pos) {
        long m = frameAt(pos);
        return start(start(m) == pos ? m - 1 : m);
    }

    /**
     * Whether frame m still fits before end. A few ns of slack: an in point moved by whole frames on the old grid lands
     * up to a ns off the new one.
     */
    boolean fits(long m, long end) {
        long slack = Math.min(16, nsPerVideoSecond / 4 / fps);
        return start(m + 1) <= end + slack;
    }
}
