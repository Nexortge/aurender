package dev.aurender;

/**
 * Which frames the preview's Apply renders. The preview is video frame {@link #frame} (counted from the in point, on the
 * render's grid), the frame on screen at the paused spot. It is drawn through the normal render path, starting at
 * {@link #firstFrame}: early enough that neither the frames blended into it from before (intensity over 1) nor the
 * throwaway settle frames at the start (which draw the first frame's subframes, moving the world on) reach into it. A
 * render's blend sums start afresh at any frame and give the same frames from there, so frame k is the video's frame k.
 * <p>
 * Outside the cut there is no video frame at the spot: the preview is then the frame an uncut video would have there.
 * <p>
 * Pure Java, no Minecraft classes, so it can be checked on its own.
 */
final class PreviewPlan {
    /** The video frame shown, counted from {@link #anchorNs}. */
    final long frame;
    /** The first frame the render draws. */
    final long firstFrame;
    /** True when the spot is inside the cut (or there is no cut): the frame is in the video. */
    final boolean inCut;
    /** Where frame 0 starts, in ns from the start of the recording: the in point, or 0. */
    final long anchorNs;
    /** The first moment drawn, in ns from the start of the recording (never before the anchor), where the world is joined. */
    final long firstMomentNs;

    private PreviewPlan(long frame, long firstFrame, boolean inCut, long anchorNs, long firstMomentNs) {
        this.frame = frame;
        this.firstFrame = firstFrame;
        this.inCut = inCut;
        this.anchorNs = anchorNs;
        this.firstMomentNs = firstMomentNs;
    }

    /**
     * The preview at {@code posNs} (ns from the start of a recording {@code totalNs} long), with the cut [{@code inNs},
     * {@code outNs}) when {@code cut} is set, at {@code fps} with the render's blend {@code plan}.
     */
    static PreviewPlan at(long posNs, long totalNs, boolean cut, long inNs, long outNs, int fps, BlendPlan plan) {
        // in the cut: a frame the render makes (it stops at whole frames, so a part frame before the out point is not one)
        FrameGrid cutGrid = new FrameGrid(inNs, fps);
        boolean inCut = !cut || (posNs >= inNs && posNs < outNs && cutGrid.fits(cutGrid.frameAt(posNs), outNs));
        long anchor = cut && inCut ? inNs : 0;
        FrameGrid grid = new FrameGrid(anchor, fps);
        long k = Math.max(0, grid.frameAt(Math.max(0, Math.min(totalNs, posNs))));
        long lead = plan.blends() ? plan.overlap() : 0;
        long k0 = Math.max(0, k - lead);
        long first;
        if (plan.blends()) {
            first = Math.max(anchor, (long) plan.time(plan.first(k0), anchor, FrameGrid.NS / (double) grid.fps));
        } else {
            first = grid.start(k0);
        }
        return new PreviewPlan(k, k0, inCut, anchor, first);
    }

    @Override
    public String toString() {
        return "frame " + frame + " from frame " + firstFrame + (inCut ? "" : " (outside the cut)") + ", anchor " + anchorNs
                + " ns, first moment " + firstMomentNs + " ns";
    }
}
