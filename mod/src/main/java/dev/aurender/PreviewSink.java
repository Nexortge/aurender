package dev.aurender;

/**
 * Where Apply's render puts its frames (ticket 07): read back exactly as the video's encoder reads them (the bound
 * framebuffer, RGB bytes), keeping the last one. The render stops right after the preview's frame, so the last frame
 * kept is that frame; Replay hands it to PreviewFrame once the render has finished.
 */
final class PreviewSink implements FrameSink {
    private final int w, h;
    private byte[] last;
    private long lastHash;
    private int lastGlError;

    PreviewSink(int w, int h) {
        this.w = w;
        this.h = h;
    }

    public void writeFrame() {
        last = LiveCapture.readFramebuffer(w, h);
        lastGlError = org.lwjgl.opengl.GL11.glGetError();
        lastHash = RenderDiag.hash(last);
    }

    /** The last frame written (GL rows, bottom-up RGB), or null. */
    byte[] last() {
        return last;
    }

    int width() {
        return w;
    }

    int height() {
        return h;
    }

    public long lastHash() {
        return lastHash;
    }

    public int lastGlError() {
        return lastGlError;
    }

    public void close() {
    }
}
