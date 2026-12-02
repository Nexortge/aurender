package dev.aurender;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;

/**
 * The preview's picture (ticket 07). Apply renders the video frame at the paused spot (Replay.applyPreview); while it
 * is being made the paused picture is held here and shown in its place, so the re-joining and settling never show;
 * then the finished frame is shown instead of the live picture, until the viewer plays or moves (the frame belongs to
 * one moment). The Original / Result switch flips between the live picture and the finished frame.
 * <p>
 * The finished frame is the bytes the video gets (read back as the encoder reads them), so what is shown is what the
 * video has before encoding. Everything here runs on the game's thread, where the GL context is.
 */
final class PreviewFrame {
    private PreviewFrame() {
    }

    private static int tex;
    private static int w, h;
    /** The bytes of the finished frame (GL rows, bottom-up RGB), for the self-test; null while none. */
    private static byte[] pixels;
    /** The viewer's moment (its clock, tCur) the finished frame belongs to. */
    private static double at = Double.NaN;
    private static volatile boolean holding, ready;
    private static volatile boolean showResult = true;
    /** The frame shown: its index in the video, and whether the video has it (false: outside the cut). */
    private static volatile long frame = -1;
    private static volatile boolean inCut;

    /** Apply started: the picture in {@code game} (the paused one) stays on screen while the frame is made. */
    static void hold(Framebuffer game) {
        ready = false;
        pixels = null;
        holding = false;
        if (game == null || game.framebufferObject <= 0) {
            return;
        }
        try {
            int fw = game.framebufferWidth, fh = game.framebufferHeight;
            game.bindFramebuffer(false);
            byte[] px = LiveCapture.readFramebuffer(fw, fh);
            game.unbindFramebuffer();
            upload(px, fw, fh);
            holding = true;
        } catch (Throwable t) {
            AurenderMod.LOG.warn("[preview] could not hold the paused picture: " + t);
            clear();
        }
        GL11.glGetError();
    }

    /** The finished frame: shown from now on, at the viewer's moment {@code atT}, as video frame {@code index}. */
    static void show(byte[] px, int fw, int fh, double atT, long index, boolean inTheVideo) {
        upload(px, fw, fh);
        pixels = px;
        at = atT;
        frame = index;
        inCut = inTheVideo;
        holding = false;
        ready = true;
        showResult = true;
        GL11.glGetError();
    }

    /** No preview (Apply failed or was cancelled, the viewer moved, the replay closed). */
    static void clear() {
        holding = false;
        ready = false;
        pixels = null;
        at = Double.NaN;
        frame = -1;
        if (tex != 0) {
            try {
                GL11.glDeleteTextures(tex);
            } catch (Throwable ignored) {
                // the context may be gone
            }
            tex = 0;
        }
    }

    /** True while a finished frame is there (shown or not, see {@link #showsResult}). */
    static boolean ready() {
        return ready;
    }

    static double at() {
        return at;
    }

    static long frame() {
        return frame;
    }

    static boolean inCut() {
        return inCut;
    }

    static boolean showsResult() {
        return showResult;
    }

    /** The Original / Result switch. */
    static void showResult(boolean result) {
        showResult = result;
    }

    /** The finished frame's bytes (GL rows, bottom-up RGB) and size, or null. */
    static byte[] pixels() {
        return pixels;
    }

    static int width() {
        return w;
    }

    static int height() {
        return h;
    }

    /** True when the picture area shows this, not the live picture: while Apply runs, and the result while it is picked. */
    static boolean replacesPicture() {
        return tex != 0 && (holding || (ready && showResult));
    }

    /** Draws it into the box (x, y from the top, width, height) in the current coordinates. */
    static void draw(double x, double y, double dw, double dh) {
        GlStateManager.enableTexture2D();
        GlStateManager.disableBlend();
        GlStateManager.disableAlpha();
        GlStateManager.color(1f, 1f, 1f, 1f);
        GlStateManager.bindTexture(tex);
        Tessellator t = Tessellator.getInstance();
        WorldRenderer wr = t.getWorldRenderer();
        wr.begin(7, DefaultVertexFormats.POSITION_TEX);
        // GL rows run bottom-up: v 0 is the bottom of the picture
        wr.pos(x, y + dh, 0).tex(0, 0).endVertex();
        wr.pos(x + dw, y + dh, 0).tex(1, 0).endVertex();
        wr.pos(x + dw, y, 0).tex(1, 1).endVertex();
        wr.pos(x, y, 0).tex(0, 1).endVertex();
        t.draw();
        GlStateManager.bindTexture(0);
        GlStateManager.enableAlpha();
    }

    private static void upload(byte[] px, int fw, int fh) {
        if (tex == 0) {
            tex = GL11.glGenTextures();
        }
        w = fw;
        h = fh;
        ByteBuffer buf = BufferUtils.createByteBuffer(px.length);
        buf.put(px).flip();
        GlStateManager.bindTexture(tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, org.lwjgl.opengl.GL12.GL_CLAMP_TO_EDGE);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB8, fw, fh, 0, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GlStateManager.bindTexture(0);
    }
}
