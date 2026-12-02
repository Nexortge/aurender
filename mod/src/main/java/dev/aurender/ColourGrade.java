package dev.aurender;

import java.util.Locale;
import java.util.Objects;
import java.util.Properties;

/**
 * The colour part of the export settings (the render panel's Color section): brightness, contrast, saturation, hue, and a
 * {@code .cube} LUT from the LUT folder mixed in by strength. A value: the with... methods give a changed copy.
 *
 * <p>The grade works on the finished frame's sRGB values, in this order, on Interpolini's scales (1 = unchanged, hue in
 * degrees, 0 = unchanged): brightness multiplies; contrast spreads the values away from middle grey (0.5); saturation
 * spreads them away from the pixel's grey (Rec.709 luma); hue turns the colour around the grey axis (+120 turns red
 * green); the result is clipped to 0..1; then the LUT's colour is mixed in by strength (100 % = the LUT's colour) and the
 * result clipped again. {@link #apply} does this on the CPU, {@link #shader} on the GPU ({@link ColourPass}): same steps,
 * same numbers. Off, or nothing that changes a pixel, skips the pass: the picture is exactly the one without colour.
 *
 * <p>No upper limits; only values that can't work are refused (negative factors or strength, NaN, infinite).
 */
final class ColourGrade {
    static final ColourGrade DEFAULT = new ColourGrade(false, 1, 1, 1, 0, "", 100);

    /** Rec.709 luma weights (sRGB's primaries). */
    static final float LUMA_R = 0.2126f, LUMA_G = 0.7152f, LUMA_B = 0.0722f;

    private final boolean on;
    private final double brightness, contrast, saturation, hue, lutStrength;
    /** The LUT's file name in the LUT folder ("" = none). */
    private final String lut;

    private ColourGrade(boolean on, double brightness, double contrast, double saturation, double hue, String lut, double lutStrength) {
        this.on = on;
        this.brightness = brightness;
        this.contrast = contrast;
        this.saturation = saturation;
        this.hue = hue;
        this.lut = lut == null ? "" : lut.trim();
        this.lutStrength = lutStrength;
    }

    boolean on() {
        return on;
    }

    double brightness() {
        return brightness;
    }

    double contrast() {
        return contrast;
    }

    double saturation() {
        return saturation;
    }

    /** In degrees. */
    double hue() {
        return hue;
    }

    /** The LUT's file name in the LUT folder, "" for none. */
    String lut() {
        return lut;
    }

    /** In % (100 = the LUT's colour, 0 = none of it). */
    double lutStrength() {
        return lutStrength;
    }

    ColourGrade withOn(boolean v) {
        return new ColourGrade(v, brightness, contrast, saturation, hue, lut, lutStrength);
    }

    ColourGrade withBrightness(double v) {
        return new ColourGrade(on, v, contrast, saturation, hue, lut, lutStrength);
    }

    ColourGrade withContrast(double v) {
        return new ColourGrade(on, brightness, v, saturation, hue, lut, lutStrength);
    }

    ColourGrade withSaturation(double v) {
        return new ColourGrade(on, brightness, contrast, v, hue, lut, lutStrength);
    }

    ColourGrade withHue(double v) {
        return new ColourGrade(on, brightness, contrast, saturation, v, lut, lutStrength);
    }

    ColourGrade withLut(String v) {
        return new ColourGrade(on, brightness, contrast, saturation, hue, v, lutStrength);
    }

    ColourGrade withLutStrength(double v) {
        return new ColourGrade(on, brightness, contrast, saturation, hue, lut, v);
    }

    /** A brightness, contrast, saturation or LUT strength that can work: 0 and up, finite. */
    static boolean usableFactor(double v) {
        return v >= 0 && !Double.isInfinite(v);
    }

    /** A hue that can work: any finite number of degrees. */
    static boolean usableHue(double v) {
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    /** True when a LUT is picked and counts for something. */
    boolean usesLut() {
        return !lut.isEmpty() && lutStrength != 0;
    }

    /** True when the grade changes the picture at all, so the pass has to run: on, and some value away from unchanged. */
    boolean changes() {
        return on && (brightness != 1 || contrast != 1 || saturation != 1 || turnsHue() || usesLut());
    }

    private boolean turnsHue() {
        return Math.IEEEremainder(hue, 360) != 0;
    }

    // ---- the maths ---------------------------------------------------------------------------------------------

    /**
     * The hue turn as a 3x3 matrix, row-major ({@code out[r] = m[3r]*R + m[3r+1]*G + m[3r+2]*B}): a rotation by the hue
     * around the grey axis (1, 1, 1), so grey stays grey.
     */
    float[] hueMatrix() {
        double a = Math.toRadians(Math.IEEEremainder(hue, 360));
        double c = Math.cos(a), s = Math.sin(a) / Math.sqrt(3), k = (1 - c) / 3;
        return new float[]{
                (float) (c + k), (float) (k - s), (float) (k + s),
                (float) (k + s), (float) (c + k), (float) (k - s),
                (float) (k - s), (float) (k + s), (float) (c + k),
        };
    }

    /**
     * One pixel (sRGB, 0 to 1) through the grade, as the GPU pass does it. {@code table} is the loaded LUT ({@link #lut}),
     * null when there is none: then only the adjustments count. Gives the pixel as it is when the grade is off.
     */
    float[] apply(float r, float g, float b, CubeLut table) {
        if (!on) {
            return new float[]{r, g, b};
        }
        float br = (float) brightness, co = (float) contrast, sa = (float) saturation;
        float[] c = {r * br, g * br, b * br};
        for (int i = 0; i < 3; i++) {
            c[i] = (c[i] - 0.5f) * co + 0.5f;
        }
        float y = c[0] * LUMA_R + c[1] * LUMA_G + c[2] * LUMA_B;
        for (int i = 0; i < 3; i++) {
            c[i] = y + (c[i] - y) * sa;
        }
        float[] m = hueMatrix();
        float[] h = {
                m[0] * c[0] + m[1] * c[1] + m[2] * c[2],
                m[3] * c[0] + m[4] * c[1] + m[5] * c[2],
                m[6] * c[0] + m[7] * c[1] + m[8] * c[2],
        };
        for (int i = 0; i < 3; i++) {
            h[i] = clip(h[i]);
        }
        if (table != null && usesLut()) {
            float[] l = table.sample(h[0], h[1], h[2]);
            float t = (float) (lutStrength / 100.0);
            for (int i = 0; i < 3; i++) {
                h[i] = clip(h[i] + (l[i] - h[i]) * t);
            }
        }
        return h;
    }

    private static float clip(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    /**
     * The fragment shader of the pass: {@link #apply} in GLSL. Uniforms: tex (the frame), brightness, contrast, saturation,
     * hueMatrix (mat3), and with a LUT: lut (sampler3D), lutMin, lutScale (1 / (max - min)), lutSize, lutStrength (0 to 1 and up).
     */
    static String shader(boolean withLut) {
        StringBuilder s = new StringBuilder();
        s.append("uniform sampler2D tex; uniform float brightness, contrast, saturation; uniform mat3 hueMatrix;\n");
        if (withLut) {
            s.append("uniform sampler3D lut; uniform vec3 lutMin, lutScale; uniform float lutSize, lutStrength;\n");
        }
        s.append("void main() {\n")
                .append("  vec3 c = texture2D(tex, gl_TexCoord[0].xy).rgb * brightness;\n")
                .append("  c = (c - 0.5) * contrast + 0.5;\n")
                .append("  float y = dot(c, vec3(").append(LUMA_R).append(", ").append(LUMA_G).append(", ").append(LUMA_B).append("));\n")
                .append("  c = y + (c - y) * saturation;\n")
                .append("  c = clamp(hueMatrix * c, 0.0, 1.0);\n");
        if (withLut) {
            // the texel centres of the 3D texture: input 0 at the first point, 1 at the last
            s.append("  vec3 at = clamp((c - lutMin) * lutScale, 0.0, 1.0) * ((lutSize - 1.0) / lutSize) + 0.5 / lutSize;\n")
                    .append("  c = clamp(mix(c, texture3D(lut, at).rgb, lutStrength), 0.0, 1.0);\n");
        }
        s.append("  gl_FragColor = vec4(c, 1.0);\n}");
        return s.toString();
    }

    // ---- as text (aurender.properties, render jobs) ----------------------------------------------------------------

    /** The settings in {@code p} (colorOn, colorBrightness, ...); missing or unusable ones from {@code fallback}. */
    static ColourGrade load(Properties p, ColourGrade fallback) {
        String on = p.getProperty("colorOn");
        String lut = p.getProperty("colorLut");
        return new ColourGrade(on == null ? fallback.on : Boolean.parseBoolean(on.trim()),
                factor(p, "colorBrightness", fallback.brightness), factor(p, "colorContrast", fallback.contrast),
                factor(p, "colorSaturation", fallback.saturation), hue(p, fallback.hue),
                lut == null ? fallback.lut : lut, factor(p, "colorLutStrength", fallback.lutStrength));
    }

    private static double factor(Properties p, String key, double fallback) {
        double v = number(p, key);
        return usableFactor(v) ? v : fallback;
    }

    private static double hue(Properties p, double fallback) {
        double v = number(p, "colorHue");
        return usableHue(v) ? v : fallback;
    }

    /** The number at {@code key}, NaN when it is missing or not a number. */
    private static double number(Properties p, String key) {
        String s = p.getProperty(key);
        if (s == null) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    void store(Properties p) {
        p.setProperty("colorOn", Boolean.toString(on));
        p.setProperty("colorBrightness", text(brightness));
        p.setProperty("colorContrast", text(contrast));
        p.setProperty("colorSaturation", text(saturation));
        p.setProperty("colorHue", text(hue));
        p.setProperty("colorLut", lut);
        p.setProperty("colorLutStrength", text(lutStrength));
    }

    /** 1 rather than 1.0, 1.25 as it is. */
    private static String text(double v) {
        return v == Math.rint(v) && Math.abs(v) < 1e15 ? Long.toString((long) v) : Double.toString(v);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof ColourGrade)) {
            return false;
        }
        ColourGrade g = (ColourGrade) o;
        return on == g.on && brightness == g.brightness && contrast == g.contrast && saturation == g.saturation && hue == g.hue
                && lutStrength == g.lutStrength && lut.equals(g.lut);
    }

    @Override
    public int hashCode() {
        return Objects.hash(on, brightness, contrast, saturation, hue, lut, lutStrength);
    }

    @Override
    public String toString() {
        return on ? String.format(Locale.ROOT, "brightness %s, contrast %s, saturation %s, hue %s, LUT %s at %s %%", text(brightness),
                text(contrast), text(saturation), text(hue), lut.isEmpty() ? "none" : lut, text(lutStrength)) : "off";
    }
}
