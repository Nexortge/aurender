package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The mouse cursor drawn over a replayed screen (live look 3), where the player's mouse was. The game never draws the
 * system cursor into its picture (OBS added it live), so the replay draws one: the desktop's own cursor (its Xcursor
 * theme, as KDE, XCURSOR_THEME or the GTK setting name it, at the desktop's cursor size), or the image file the player
 * chose ({@code cursorFile}: a .png with the tip at its top left, or an Xcursor file). A plain arrow when neither is
 * found. It grows with the picture like the GUI does, so it keeps its share of a bigger render.
 */
final class CursorImage {
    /** One picture of the cursor: {@code nominal} is the cursor size it is made for, pixels are straight-alpha ARGB. */
    static final class Img {
        final int nominal, w, h, xhot, yhot;
        final int[] argb;

        Img(int nominal, int w, int h, int xhot, int yhot, int[] argb) {
            this.nominal = nominal;
            this.w = w;
            this.h = h;
            this.xhot = xhot;
            this.yhot = yhot;
            this.argb = argb;
        }
    }

    private static final int XCURSOR_IMAGE = 0xfffd0002;
    /** Cursor files a theme names its plain arrow by. */
    private static final String[] ARROW_NAMES = {"left_ptr", "default", "arrow", "top_left_arrow"};

    private CursorImage() {
    }

    // ---- reading ----

    /** The images of an Xcursor file, one per size (an animation's first frame), or null when it isn't one. */
    static List<Img> parseXcursor(byte[] d) {
        try {
            ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
            if (d.length < 16 || d[0] != 'X' || d[1] != 'c' || d[2] != 'u' || d[3] != 'r') {
                return null;
            }
            int headerSize = b.getInt(4);
            int ntoc = b.getInt(12);
            List<Img> out = new ArrayList<Img>();
            Set<Integer> sizes = new HashSet<Integer>();
            for (int i = 0; i < ntoc; i++) {
                int e = headerSize + i * 12;
                if (b.getInt(e) != XCURSOR_IMAGE) {
                    continue;
                }
                int pos = b.getInt(e + 8);
                int nominal = b.getInt(pos + 8);
                int w = b.getInt(pos + 16), h = b.getInt(pos + 20);
                if (w <= 0 || h <= 0 || w > 0x7fff || h > 0x7fff || !sizes.add(nominal)) {
                    continue;
                }
                int xhot = b.getInt(pos + 24), yhot = b.getInt(pos + 28);
                int px = pos + b.getInt(pos);
                int[] argb = new int[w * h];
                for (int p = 0; p < argb.length; p++) {
                    argb[p] = straight(b.getInt(px + p * 4));
                }
                out.add(new Img(nominal, w, h, xhot, yhot, argb));
            }
            return out.isEmpty() ? null : out;
        } catch (IndexOutOfBoundsException cut) {
            return null;
        }
    }

    /** Xcursor pixels have their colour already multiplied by the alpha; the game's blending wants it plain. */
    private static int straight(int c) {
        int a = c >>> 24;
        if (a == 0 || a == 255) {
            return a == 0 ? 0 : c;
        }
        int r = Math.min(255, ((c >> 16) & 255) * 255 / a);
        int g = Math.min(255, ((c >> 8) & 255) * 255 / a);
        int bl = Math.min(255, (c & 255) * 255 / a);
        return a << 24 | r << 16 | g << 8 | bl;
    }

    /** The image to draw a cursor {@code wantPx} screen pixels big with: the smallest one at least that big, else the biggest. */
    static Img pick(List<Img> imgs, float wantPx) {
        Img best = null, biggest = null;
        for (Img i : imgs) {
            if (biggest == null || i.nominal > biggest.nominal) {
                biggest = i;
            }
            if (i.nominal >= wantPx - 0.5f && (best == null || i.nominal < best.nominal)) {
                best = i;
            }
        }
        return best != null ? best : biggest;
    }

    // ---- finding the desktop's cursor ----

    /** The desktop's arrow cursor file, or null when no theme has one. */
    static File findDesktopCursor(Map<String, String> env, File home, List<File> iconDirs) {
        List<String> themes = new ArrayList<String>();
        addIfSet(themes, ini(new File(home, ".config/kcminputrc"), "Mouse", "cursorTheme"));
        addIfSet(themes, env.get("XCURSOR_THEME"));
        String desktop = env.get("XDG_CURRENT_DESKTOP");
        if (desktop != null && desktop.toUpperCase().contains("KDE")) {
            themes.add("breeze_cursors"); // KDE's cursor when kcminputrc names none
        }
        addIfSet(themes, ini(new File(home, ".config/gtk-3.0/settings.ini"), "Settings", "gtk-cursor-theme-name"));
        themes.add("default");
        themes.add("Adwaita");
        Set<String> seen = new HashSet<String>();
        for (String t : themes) {
            File f = inTheme(t, iconDirs, seen, 0);
            if (f != null) {
                return f;
            }
        }
        return null;
    }

    private static File inTheme(String theme, List<File> dirs, Set<String> seen, int depth) {
        if (depth > 8 || !seen.add(theme)) {
            return null;
        }
        for (File dir : dirs) {
            for (String name : ARROW_NAMES) {
                File f = new File(dir, theme + "/cursors/" + name);
                if (f.isFile()) {
                    return f;
                }
            }
        }
        for (File dir : dirs) {
            String inherits = ini(new File(dir, theme + "/index.theme"), "Icon Theme", "Inherits");
            if (inherits != null) {
                for (String parent : inherits.split(",")) {
                    File f = inTheme(parent.trim(), dirs, seen, depth + 1);
                    if (f != null) {
                        return f;
                    }
                }
            }
        }
        return null;
    }

    /** The desktop's cursor size in screen pixels (24 when nothing says). */
    static int desktopSize(Map<String, String> env, File home) {
        for (String v : new String[]{ini(new File(home, ".config/kcminputrc"), "Mouse", "cursorSize"), env.get("XCURSOR_SIZE"),
                ini(new File(home, ".config/gtk-3.0/settings.ini"), "Settings", "gtk-cursor-theme-size")}) {
            try {
                int n = v == null ? 0 : Integer.parseInt(v.trim());
                if (n > 0) {
                    return n;
                }
            } catch (NumberFormatException e) {
                // try the next
            }
        }
        return 24;
    }

    /** Where cursor themes live: XCURSOR_PATH, else the usual icon folders. */
    static List<File> iconDirs(Map<String, String> env, File home) {
        List<File> dirs = new ArrayList<File>();
        String path = env.get("XCURSOR_PATH");
        if (path != null && !path.trim().isEmpty()) {
            for (String p : path.split(":")) {
                dirs.add(new File(p.startsWith("~/") ? home.getPath() + p.substring(1) : p));
            }
            return dirs;
        }
        dirs.add(new File(home, ".local/share/icons"));
        dirs.add(new File(home, ".icons"));
        String data = env.get("XDG_DATA_DIRS");
        for (String p : (data == null || data.trim().isEmpty() ? "/usr/local/share:/usr/share" : data).split(":")) {
            dirs.add(new File(p, "icons"));
        }
        dirs.add(new File("/usr/share/pixmaps"));
        return dirs;
    }

    private static void addIfSet(List<String> l, String v) {
        if (v != null && !v.trim().isEmpty()) {
            l.add(v.trim());
        }
    }

    /** One value from an ini-style file ([section] then key=value), or null. */
    private static String ini(File f, String section, String key) {
        if (!f.isFile()) {
            return null;
        }
        try {
            boolean in = false;
            for (String line : Files.readAllLines(f.toPath())) {
                String s = line.trim();
                if (s.startsWith("[")) {
                    in = s.equals("[" + section + "]");
                } else if (in) {
                    int eq = s.indexOf('=');
                    if (eq > 0 && s.substring(0, eq).trim().equals(key)) {
                        return s.substring(eq + 1).trim();
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            // unreadable: as if not there
        }
        return null;
    }

    // ---- the cursor in use ----

    private static final String[] ARROW = {
            "B           ",
            "BB          ",
            "BWB         ",
            "BWWB        ",
            "BWWWB       ",
            "BWWWWB      ",
            "BWWWWWB     ",
            "BWWWWWWB    ",
            "BWWWWWWWB   ",
            "BWWWWWWWWB  ",
            "BWWWWWWWWWB ",
            "BWWWWWWBBBBB",
            "BWWWBWWB    ",
            "BWWBBWWB    ",
            "BWB  BWWB   ",
            "BB   BWWB   ",
            "B     BWWB  ",
            "      BWWB  ",
            "       BB   ",
    };

    /** The cursorFile setting the images were loaded for (null = nothing loaded yet). */
    private static String loadedFor;
    private static List<Img> images;
    /** How big the cursor was on the player's screen, in screen pixels. */
    private static int liveSize;
    private static final Map<Img, ResourceLocation> textures = new IdentityHashMap<Img, ResourceLocation>();
    private static int counter;

    private static void load(Minecraft mc) {
        String file = AurenderMod.cursorFile == null ? "" : AurenderMod.cursorFile.trim();
        if (file.equals(loadedFor)) {
            return;
        }
        loadedFor = file;
        for (ResourceLocation r : textures.values()) {
            mc.getTextureManager().deleteTexture(r);
        }
        textures.clear();
        images = null;
        Map<String, String> env = System.getenv();
        File home = new File(System.getProperty("user.home"));
        liveSize = desktopSize(env, home);
        File f = file.isEmpty() ? findDesktopCursor(env, home, iconDirs(env, home)) : new File(file.startsWith("~/") ? home.getPath() + file.substring(1) : file);
        if (f != null) {
            try {
                byte[] d = Files.readAllBytes(f.toPath());
                images = parseXcursor(d);
                if (images == null) {
                    BufferedImage png = ImageIO.read(f);
                    if (png != null) {
                        int[] argb = png.getRGB(0, 0, png.getWidth(), png.getHeight(), null, 0, png.getWidth());
                        images = Collections.singletonList(new Img(png.getHeight(), png.getWidth(), png.getHeight(), 0, 0, argb));
                        liveSize = png.getHeight(); // one image pixel per screen pixel, as the player drew it
                    }
                }
            } catch (IOException | RuntimeException e) {
                images = null;
            }
            if (images == null) {
                AurenderMod.LOG.warn("[viewer] could not read the cursor " + f + "; drawing a plain arrow");
            } else {
                AurenderMod.LOG.info("[viewer] cursor: " + f + ", " + liveSize + " px");
            }
        }
        if (images == null) {
            int w = ARROW[0].length(), h = ARROW.length;
            int[] argb = new int[w * h];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    char c = ARROW[y].charAt(x);
                    argb[y * w + x] = c == 'B' ? 0xFF000000 : c == 'W' ? 0xFFFFFFFF : 0;
                }
            }
            images = Collections.singletonList(new Img(h, w, h, 0, 0, argb));
            liveSize = 24;
        }
    }

    private static ResourceLocation texture(Minecraft mc, Img i) {
        ResourceLocation r = textures.get(i);
        if (r == null) {
            BufferedImage img = new BufferedImage(i.w, i.h, BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, i.w, i.h, i.argb, 0, i.w);
            r = mc.getTextureManager().getDynamicTextureLocation("aurender_cursor_" + counter++, new DynamicTexture(img));
            textures.put(i, r);
        }
        return r;
    }

    /**
     * Draws the cursor with its tip at (x, y) in GUI units. {@code grow}: the drawn picture's height over the live
     * window's, so the cursor keeps its share of the picture; {@code scale}: the GUI scale factor drawn with.
     */
    static void draw(Minecraft mc, float x, float y, float grow, int scale) {
        load(mc);
        float want = liveSize * grow;
        Img i = pick(images, want);
        float k = want / i.nominal / Math.max(1, scale); // GUI units per image pixel
        float left = x - i.xhot * k, top = y - i.yhot * k, w = i.w * k, h = i.h * k;
        mc.getTextureManager().bindTexture(texture(mc, i));
        int filter = Math.abs(want - i.nominal) < 0.01f ? GL11.GL_NEAREST : GL11.GL_LINEAR;
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
        GlStateManager.disableDepth();
        GlStateManager.disableLighting();
        GlStateManager.enableTexture2D();
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(770, 771, 1, 0);
        GlStateManager.enableAlpha();
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.003f); // keep the soft edges
        GlStateManager.color(1f, 1f, 1f, 1f);
        Tessellator t = Tessellator.getInstance();
        WorldRenderer r = t.getWorldRenderer();
        r.begin(7, DefaultVertexFormats.POSITION_TEX);
        r.pos(left, top + h, 300).tex(0, 1).endVertex();
        r.pos(left + w, top + h, 300).tex(1, 1).endVertex();
        r.pos(left + w, top, 300).tex(1, 0).endVertex();
        r.pos(left, top, 300).tex(0, 0).endVertex();
        t.draw();
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1f);
        GlStateManager.disableBlend();
    }
}
