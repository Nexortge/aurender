package dev.aurender;

import dev.aurender.mixin.MinecraftAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

/**
 * The viewer's picture beside the render panel. While the viewer shows its own screen, the game is drawn at the video's
 * size, as a render draws it (the HUD, chat and scoreboard laid out as they will be in the video), and the window is
 * put together at the end of each frame: the picture scaled into the space left of the panel with black bars, the
 * timeline across the top, then the panel (OneConfig's Compose UI, which paints into the game's framebuffer just
 * before it goes to the window: here that is a window-sized framebuffer of its own, swapped in for that moment).
 * <p>
 * Frame order in {@code Minecraft.runGameLoop}: {@link #beforeFrame} at the start (pins the game's size), the game
 * draws the world, HUD and the viewer screen at that size, {@link #compose} right after the game framebuffer is
 * unbound, Compose paints the panel, {@link #blit} sends the window framebuffer to the window and swaps back.
 * <p>
 * Without game framebuffers (Options &gt; Video, "Use FBOs" off) the viewer stays full-window, with the panel over it.
 */
public final class ViewerFrame {
    private ViewerFrame() {
    }

    /** The game is pinned to the picture size by the viewer (not by a render, which pins its own). */
    private static boolean pinned;
    /** This frame is put together here. */
    private static boolean framing;
    /** The window-sized framebuffer, and the game's own while the window one stands in for it. */
    private static Framebuffer window;
    private static Framebuffer swappedOut;

    /** Where the panel starts, as a share of the window width (1 = no panel), reported by the panel's layout. */
    private static volatile float panelStart = 1f;

    /** The picture's place in the window from the last frame put together: x, y (from the top), width, height in pixels. */
    private static final int[] pictureRect = new int[4];

    /** A screenshot of the next finished window for the self-test, or null. */
    private static volatile java.io.File shotTo;

    // ---- per frame ------------------------------------------------------------------------------------------------

    /** Start of a frame: pins the game to the picture size while the viewer is framed, back to the window after. */
    public static void beforeFrame() {
        Minecraft mc = Minecraft.getMinecraft();
        restoreSwap(mc);
        Replay r = Replay.active;
        framing = r != null && r.framed() && OpenGlHelper.isFramebufferEnabled();
        try {
            if (framing && r.isPreview()) {
                int w = ExportSettings.renderWidth(), h = ExportSettings.renderHeight();
                if (mc.displayWidth != w || mc.displayHeight != h) {
                    ((MinecraftAccessor) mc).aurender$resize(w, h);
                }
                pinned = true;
            } else if (pinned) {
                release();
            }
        } catch (Throwable t) {
            AurenderMod.LOG.warn("[viewer] could not size the picture: " + t);
            framing = false;
        }
    }

    /** Back to the window's size (a menu opened over the viewer, the viewer closed). A render keeps the size it set. */
    static void release() {
        if (!pinned) {
            return;
        }
        pinned = false;
        Replay r = Replay.active;
        if (r != null && !r.isPreview()) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        int w = Math.max(1, Display.getWidth()), h = Math.max(1, Display.getHeight());
        if (mc.displayWidth != w || mc.displayHeight != h) {
            ((MinecraftAccessor) mc).aurender$resize(w, h);
        }
    }

    /**
     * Right after the game framebuffer is unbound, before Compose paints: the window framebuffer gets the picture and
     * the timeline, then stands in as the game's framebuffer so Compose paints the panel into it at the window's size.
     */
    public static void compose() {
        if (!framing) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        Replay r = Replay.active;
        Framebuffer game = mc.getFramebuffer();
        int w = Display.getWidth(), h = Display.getHeight();
        if (r == null || game == null || w <= 0 || h <= 0) {
            return;
        }
        try {
            if (window == null || window.framebufferWidth != w || window.framebufferHeight != h) {
                if (window != null) {
                    window.deleteFramebuffer();
                }
                window = new Framebuffer(w, h, true);
            }
            window.bindFramebuffer(true);
            GlStateManager.clearColor(0f, 0f, 0f, 1f);
            GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            int scale = guiScale(mc, w, h);
            int top = ViewerTimeline.STRIP * scale;
            int right = Math.round(w * panelStart);
            // the preview (ticket 07) in place of the live picture: the finished frame, or the paused one while it is made
            boolean previewShown = PreviewFrame.replacesPicture();
            fit(previewShown ? PreviewFrame.width() : game.framebufferWidth, previewShown ? PreviewFrame.height() : game.framebufferHeight,
                    0, top, right, h, pictureRect);

            GlStateManager.matrixMode(GL11.GL_PROJECTION);
            GlStateManager.pushMatrix();
            GlStateManager.loadIdentity();
            GlStateManager.ortho(0, w, h, 0, 1000, 3000);
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            GlStateManager.pushMatrix();
            try {
                GlStateManager.loadIdentity();
                GlStateManager.translate(0, 0, -2000);
                GlStateManager.disableDepth();
                GlStateManager.disableLighting();
                GlStateManager.disableFog();
                if (previewShown) {
                    PreviewFrame.draw(pictureRect[0], pictureRect[1], pictureRect[2], pictureRect[3]);
                } else {
                    drawPicture(game, pictureRect);
                }

                // the timeline, in the window's own GUI units
                GlStateManager.loadIdentity();
                GlStateManager.translate(0, 0, -2000);
                GlStateManager.scale(scale, scale, 1);
                GlStateManager.enableAlpha();
                GlStateManager.color(1f, 1f, 1f, 1f);
                int mx = Mouse.getX() / scale, my = (h - Mouse.getY() - 1) / scale;
                r.screen().drawTimeline(mc, right / scale, mx, my);
            } finally {
                GlStateManager.matrixMode(GL11.GL_PROJECTION);
                GlStateManager.popMatrix();
                GlStateManager.matrixMode(GL11.GL_MODELVIEW);
                GlStateManager.popMatrix();
                GlStateManager.enableDepth();
            }
            // the game expects the window bound here (it just unbound its framebuffer)
            window.unbindFramebuffer();

            // Compose paints into "the game's framebuffer" next: let that be the window one until the blit
            swappedOut = game;
            ((MinecraftAccessor) mc).aurender$setFramebuffer(window);
        } catch (Throwable t) {
            AurenderMod.LOG.warn("[viewer] could not put the window together: " + t);
            restoreSwap(mc);
            game.unbindFramebuffer();
        }
    }

    /** The game's blit to the window: the window framebuffer at the window's size, then the game's own framebuffer is back. */
    public static void blit(Framebuffer fb, int width, int height, java.util.function.BiConsumer<Integer, Integer> original) {
        Minecraft mc = Minecraft.getMinecraft();
        if (swappedOut == null || fb != window) {
            original.accept(width, height);
            return;
        }
        try {
            java.io.File shot = shotTo;
            if (shot != null) {
                shotTo = null;
                saveShot(shot);
            }
            original.accept(window.framebufferWidth, window.framebufferHeight);
        } finally {
            restoreSwap(mc);
        }
    }

    private static void restoreSwap(Minecraft mc) {
        if (swappedOut != null) {
            ((MinecraftAccessor) mc).aurender$setFramebuffer(swappedOut);
            swappedOut = null;
        }
    }

    // ---- layout ---------------------------------------------------------------------------------------------------

    /** Fits a {@code pw} x {@code ph} picture into the box, centred with bars: {x, y, width, height} into {@code out}. */
    static void fit(int pw, int ph, int x0, int y0, int x1, int y1, int[] out) {
        int bw = Math.max(1, x1 - x0), bh = Math.max(1, y1 - y0);
        double s = Math.min(bw / (double) Math.max(1, pw), bh / (double) Math.max(1, ph));
        int dw = Math.max(1, (int) Math.round(pw * s)), dh = Math.max(1, (int) Math.round(ph * s));
        out[0] = x0 + (bw - dw) / 2;
        out[1] = y0 + (bh - dh) / 2;
        out[2] = dw;
        out[3] = dh;
    }

    /** The GUI scale the window would have at the player's own setting (the game itself is at the picture's). */
    static int guiScale(Minecraft mc, int w, int h) {
        int max = mc.gameSettings.guiScale == 0 ? 1000 : mc.gameSettings.guiScale;
        int s = 1;
        while (s < max && w / (s + 1) >= 320 && h / (s + 1) >= 240) {
            s++;
        }
        if (mc.isUnicode() && s % 2 != 0 && s != 1) {
            s--;
        }
        return s;
    }

    /** Pointer position in the window's GUI units: {x, y}. */
    static int[] guiMouse(Minecraft mc, int eventX, int eventY) {
        int w = Math.max(1, Display.getWidth()), h = Math.max(1, Display.getHeight());
        int s = guiScale(mc, w, h);
        return new int[]{eventX / s, (h - eventY - 1) / s};
    }

    /** True when a pointer at window pixel {@code x} is over the panel. */
    static boolean overPanel(int x) {
        return x >= Math.round(Display.getWidth() * panelStart);
    }

    /** The panel's layout reports where it starts: {@code left} of {@code width} (its own units); 1 = no panel. */
    public static void panelAt(float left, float width) {
        panelStart = width > 0 ? Math.max(0f, Math.min(1f, left / width)) : 1f;
    }

    static int[] pictureRect() {
        return pictureRect.clone();
    }

    static boolean framing() {
        return framing;
    }

    /** Self-test: saves the next finished window (picture, timeline and panel) as a PNG. */
    static void shoot(java.io.File png) {
        shotTo = png;
    }

    private static void drawPicture(Framebuffer game, int[] rect) {
        GlStateManager.enableTexture2D();
        GlStateManager.disableBlend();
        GlStateManager.disableAlpha();
        GlStateManager.color(1f, 1f, 1f, 1f);
        game.bindFramebufferTexture();
        // smooth when scaled down; the game sets its framebuffer to nearest again when it remakes it
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        float u = game.framebufferWidth / (float) game.framebufferTextureWidth;
        float v = game.framebufferHeight / (float) game.framebufferTextureHeight;
        double x = rect[0], y = rect[1], x2 = rect[0] + rect[2], y2 = rect[1] + rect[3];
        Tessellator t = Tessellator.getInstance();
        WorldRenderer wr = t.getWorldRenderer();
        wr.begin(7, DefaultVertexFormats.POSITION_TEX);
        wr.pos(x, y2, 0).tex(0, 0).endVertex();
        wr.pos(x2, y2, 0).tex(u, 0).endVertex();
        wr.pos(x2, y, 0).tex(u, v).endVertex();
        wr.pos(x, y, 0).tex(0, v).endVertex();
        t.draw();
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        game.unbindFramebufferTexture();
        GlStateManager.enableAlpha();
    }

    private static void saveShot(java.io.File png) {
        int w = window.framebufferWidth, h = window.framebufferHeight;
        java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
        window.bindFramebuffer(false);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        window.unbindFramebuffer();
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = ((h - 1 - y) * w + x) * 4;
                img.setRGB(x, y, (buf.get(i) & 0xFF) << 16 | (buf.get(i + 1) & 0xFF) << 8 | buf.get(i + 2) & 0xFF);
            }
        }
        try {
            png.getParentFile().mkdirs();
            javax.imageio.ImageIO.write(img, "png", png);
            AurenderMod.LOG.info("[viewer] saved " + png.getName() + " (" + w + "x" + h + ")");
        } catch (java.io.IOException e) {
            AurenderMod.LOG.warn("[viewer] could not save " + png + ": " + e);
        }
    }
}
