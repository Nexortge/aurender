package dev.aurender;

import net.minecraft.client.renderer.OpenGlHelper;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The colour grade on the GPU (ColourGrade's maths as a shader): {@link #apply} copies the finished frame from the bound
 * framebuffer and draws it back graded, just before the frame is read back. The LUT is a 3D texture (trilinear, as
 * {@link CubeLut#sample}). Made per render, only when the grade changes the picture.
 */
final class ColourPass {
    private static final String VERT =
            "void main() { gl_Position = ftransform(); gl_TexCoord[0] = gl_MultiTexCoord0; }";

    private final int w, h;
    private final int staging, lutTex, prog;

    /** For a frame of w x h with this grade; {@code lut} is its loaded LUT, or null when it uses none. */
    ColourPass(int w, int h, ColourGrade grade, CubeLut lut) {
        this.w = w;
        this.h = h;
        boolean withLut = lut != null && grade.usesLut();
        // the shader first: when it fails, no textures are left behind
        prog = program(ColourGrade.shader(withLut));
        GL11.glPushAttrib(GL11.GL_TEXTURE_BIT);
        staging = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, staging);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        lutTex = withLut ? lutTexture(lut) : 0;
        GL11.glPopAttrib();
        int before = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        GL20.glUseProgram(prog);
        GL20.glUniform1i(GL20.glGetUniformLocation(prog, "tex"), 0);
        GL20.glUniform1f(GL20.glGetUniformLocation(prog, "brightness"), (float) grade.brightness());
        GL20.glUniform1f(GL20.glGetUniformLocation(prog, "contrast"), (float) grade.contrast());
        GL20.glUniform1f(GL20.glGetUniformLocation(prog, "saturation"), (float) grade.saturation());
        float[] m = grade.hueMatrix();
        FloatBuffer cols = BufferUtils.createFloatBuffer(9);
        for (int c = 0; c < 3; c++) {
            for (int r = 0; r < 3; r++) {
                cols.put(m[r * 3 + c]); // GLSL matrices are column by column
            }
        }
        cols.flip();
        GL20.glUniformMatrix3(GL20.glGetUniformLocation(prog, "hueMatrix"), false, cols);
        if (withLut) {
            float[] min = lut.domainMin(), max = lut.domainMax();
            GL20.glUniform1i(GL20.glGetUniformLocation(prog, "lut"), 1);
            GL20.glUniform3f(GL20.glGetUniformLocation(prog, "lutMin"), min[0], min[1], min[2]);
            GL20.glUniform3f(GL20.glGetUniformLocation(prog, "lutScale"), 1f / (max[0] - min[0]), 1f / (max[1] - min[1]), 1f / (max[2] - min[2]));
            GL20.glUniform1f(GL20.glGetUniformLocation(prog, "lutSize"), lut.size());
            GL20.glUniform1f(GL20.glGetUniformLocation(prog, "lutStrength"), (float) (grade.lutStrength() / 100.0));
        }
        GL20.glUseProgram(before);
    }

    /**
     * The pass for a render with this grade: null when the grade changes nothing (off, or all values unchanged), so the
     * frame stays exactly as drawn. The LUT is read from the LUT folder; one that can't be read stops the render (the
     * message says why), rather than giving a video without the grade the player picked.
     */
    static ColourPass forRender(int w, int h, ColourGrade grade) throws IOException {
        if (!grade.changes()) {
            return null;
        }
        // only the file name counts: a LUT always comes from the LUT folder
        CubeLut lut = grade.usesLut() ? CubeLut.load(new File(Library.luts(), new File(grade.lut()).getName())) : null;
        return new ColourPass(w, h, grade, lut);
    }

    private static int lutTexture(CubeLut lut) {
        int n = lut.size();
        float[] d = lut.data();
        FloatBuffer buf = BufferUtils.createFloatBuffer(d.length);
        buf.put(d).flip();
        int t = GL11.glGenTextures();
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, t);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_WRAP_R, GL12.GL_CLAMP_TO_EDGE);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_IMAGE_HEIGHT, 0);
        GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, 0);
        GL12.glTexImage3D(GL12.GL_TEXTURE_3D, 0, GL30.GL_RGB32F, n, n, n, 0, GL11.GL_RGB, GL11.GL_FLOAT, buf);
        GL11.glPopClientAttrib();
        return t;
    }

    private static int program(String frag) {
        int vs = compile(GL20.GL_VERTEX_SHADER, VERT);
        int fs = compile(GL20.GL_FRAGMENT_SHADER, frag);
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, vs);
        GL20.glAttachShader(p, fs);
        GL20.glLinkProgram(p);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Colour shader link failed: " + GL20.glGetProgramInfoLog(p, 4096));
        }
        return p;
    }

    private static int compile(int type, String src) {
        int s = GL20.glCreateShader(type);
        GL20.glShaderSource(s, src);
        GL20.glCompileShader(s);
        if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Colour shader compile failed: " + GL20.glGetShaderInfoLog(s, 4096));
        }
        return s;
    }

    /**
     * Grades the frame in the bound framebuffer (the game's off-screen one, a render target, or the window's back buffer):
     * copies it, then draws it back through the shader. Every GL state it touches is put back.
     */
    void apply() {
        int activeUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, staging);
        GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h);
        if (lutTex != 0) {
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, lutTex);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, 1, 0, 1, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glViewport(0, 0, w, h);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glColorMask(true, true, true, true);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL20.glUseProgram(prog);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0, 0); GL11.glVertex2f(0, 0);
        GL11.glTexCoord2f(1, 0); GL11.glVertex2f(1, 0);
        GL11.glTexCoord2f(1, 1); GL11.glVertex2f(1, 1);
        GL11.glTexCoord2f(0, 1); GL11.glVertex2f(0, 1);
        GL11.glEnd();
        GL20.glUseProgram(program);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
        GL13.glActiveTexture(activeUnit);
    }

    void delete() {
        GL11.glDeleteTextures(staging);
        if (lutTex != 0) {
            GL11.glDeleteTextures(lutTex);
        }
        GL20.glDeleteProgram(prog);
    }

    // ---- check on the real GPU (SelfTest, -Daurender.colourcheck=true) ----------------------------------------------

    /**
     * Runs pictures with every kind of pixel through the pass on this GPU and compares them with {@link ColourGrade#apply}
     * on the CPU: an identity LUT must give the very same pixels, and a grade with a LUT the CPU's within 1 step of 255
     * (rounding and the GPU's interpolation). Lines starting "ok" or "FAIL".
     */
    static List<String> gpuCheck() {
        List<String> out = new ArrayList<String>();
        int size = 64;
        byte[] pic = new byte[size * size * 4];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int i = (y * size + x) * 4;
                pic[i] = (byte) (x * 4 + (y & 3));
                pic[i + 1] = (byte) (y * 4 + (x & 3));
                pic[i + 2] = (byte) ((x * 7 + y * 13) & 255);
                pic[i + 3] = (byte) 255;
            }
        }
        // an inverting LUT as a .cube file has it (red fastest); 17 points, as GPUs interpolate with only a few bits
        StringBuilder text = new StringBuilder("LUT_3D_SIZE 17\n");
        for (int b = 0; b < 17; b++) {
            for (int g = 0; g < 17; g++) {
                for (int r = 0; r < 17; r++) {
                    text.append(1 - r / 16f).append(' ').append(1 - g / 16f).append(' ').append(1 - b / 16f).append('\n');
                }
            }
        }
        CubeLut invert;
        try {
            invert = CubeLut.parse(text.toString(), "invert.cube");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        ColourGrade on = ColourGrade.DEFAULT.withOn(true);
        Object[][] cases = {
                {"identity LUT (33) gives the same pixels", on.withLut("identity.cube"), CubeLut.identity(33), 0},
                {"brightness, contrast, saturation, hue as on the CPU", on.withBrightness(1.3).withContrast(1.2).withSaturation(1.4).withHue(40), null, 1},
                {"a LUT at 70 % after a grade as on the CPU", on.withBrightness(0.9).withHue(-25).withLut("invert.cube").withLutStrength(70), invert, 1},
        };
        int prevFbo = GL11.glGetInteger(0x8CA6); // GL_DRAW_FRAMEBUFFER_BINDING
        int tex = GL11.glGenTextures();
        int fbo = OpenGlHelper.glGenFramebuffers();
        try {
            GL11.glPushAttrib(GL11.GL_TEXTURE_BIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, size, size, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glPopAttrib();
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, fbo);
            OpenGlHelper.glFramebufferTexture2D(OpenGlHelper.GL_FRAMEBUFFER, OpenGlHelper.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, tex, 0);
            for (Object[] c : cases) {
                ColourGrade g = (ColourGrade) c[1];
                CubeLut lut = (CubeLut) c[2];
                int allowed = (Integer) c[3];
                GL11.glPushAttrib(GL11.GL_TEXTURE_BIT);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                ByteBuffer in = BufferUtils.createByteBuffer(pic.length);
                in.put(pic).flip();
                GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
                GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
                GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
                GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, in);
                GL11.glPopClientAttrib();
                GL11.glPopAttrib();
                ColourPass pass = new ColourPass(size, size, g, lut);
                pass.apply();
                pass.delete();
                ByteBuffer got = BufferUtils.createByteBuffer(pic.length);
                GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
                GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
                GL11.glReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, got);
                GL11.glPopClientAttrib();
                int worst = 0, off = 0;
                String first = "";
                for (int p = 0; p < size * size; p++) {
                    float[] want = g.apply((pic[p * 4] & 255) / 255f, (pic[p * 4 + 1] & 255) / 255f, (pic[p * 4 + 2] & 255) / 255f, lut);
                    for (int ch = 0; ch < 3; ch++) {
                        int d = Math.abs((got.get(p * 4 + ch) & 255) - Math.round(want[ch] * 255));
                        if (d > allowed && off++ == 0) {
                            first = "pixel " + p + " channel " + ch + ": GPU " + (got.get(p * 4 + ch) & 255) + ", CPU " + Math.round(want[ch] * 255);
                        }
                        worst = Math.max(worst, d);
                    }
                }
                int err = GL11.glGetError();
                boolean ok = off == 0 && err == 0;
                out.add((ok ? "ok: " : "FAIL: ") + c[0] + " (largest difference " + worst + "/255" + (off > 0 ? ", " + off + " over " + allowed + ", first " + first : "")
                        + (err != 0 ? ", GL error " + err : "") + ")");
            }
        } catch (Throwable t) {
            out.add("FAIL: the colour pass could not run: " + t);
        } finally {
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, prevFbo);
            OpenGlHelper.glDeleteFramebuffers(fbo);
            GL11.glDeleteTextures(tex);
        }
        return out;
    }
}
