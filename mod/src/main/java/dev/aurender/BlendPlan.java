package dev.aurender;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.Locale;

/**
 * Frame blending: which subframes each output frame averages, and how much each counts.
 *
 * <p>"Subframes" are the frames drawn per output frame: they sit on one even grid of moments, {@code perFrame} per output
 * frame interval, so the subframe fps is output fps x subframes. Output frame k averages the {@code n} grid moments that end
 * at its end time, oldest first, with {@link #weights()}; n = subframes x intensity ("frames blended"). The intensity is the
 * shutter: 0.5 = half the gap to the next frame, 1 = all of it, 2 = two frames' worth, so neighbouring frames share
 * subframes. There are no upper limits; only values that can't work (0, negative, NaN) are refused. The named weightings are
 * the ones frame-blending tools offer (same shapes as f0e/blur's: equal, ascending, descending, pyramid, gaussian,
 * gaussian_sym, gaussian_reverse); "custom" is typed numbers, stretched to the n frames. Each subframe is raised to the power
 * gamma before it is summed and the sum back by its inverse, as in Interpolini (same number, same blend): 1 is a plain
 * average and the default (the player's choice, 2026-12-02, as in Interpolini), higher keeps bright things bright; 2.2 is
 * the linear-light blend Aurender had before.
 *
 * <p>Before ticket 04 "subframes" meant the blended count n; {@link #drawnFromOld} and {@link #intensityFromOld} move such a
 * setting over to the same render.
 *
 * <p>Pure Java, no Minecraft classes, so it can be checked on its own.
 */
final class BlendPlan {
    static final String[] WEIGHTINGS = {"equal", "ascending", "descending", "pyramid", "gaussian", "gaussian_sym", "gaussian_reverse"};
    /** The weighting made of the player's own numbers ({@link #parseCustom}). */
    static final String CUSTOM = "custom";

    /** Subframes blended into each output frame (frames blended). */
    final int n;
    /** Subframes drawn per output frame interval (grid moments per frame). */
    final int perFrame;
    /** The custom numbers (null: unusable or a named weighting). */
    private final double[] custom;
    /** Weight of each of the n subframes, built when first needed ({@link #weights()}). */
    private float[] weights;
    /** A name of {@link #WEIGHTINGS}, or {@link #CUSTOM}. */
    final String weighting;
    final double gamma;
    /** The default gamma: a plain average, as Interpolini's default (2.2 is the linear-light blend Aurender had before). */
    static final double GAMMA = 1.0;

    BlendPlan(int subframes, double intensity, String weighting) {
        this(subframes, intensity, weighting, null, GAMMA);
    }

    /**
     * {@code subframes} drawn per output frame, {@code intensity} of the gap between frames blended, a named weighting or
     * {@link #CUSTOM} with the typed {@code custom} numbers (unusable numbers blend equally), and gamma (1 = a plain average).
     * Unusable values count as 1 subframe, intensity 1 and gamma 1.
     */
    BlendPlan(int subframes, double intensity, String weighting, String custom, double gamma) {
        perFrame = Math.max(1, subframes);
        double in = usable(intensity) ? intensity : 1.0;
        n = (int) Math.max(1, Math.min(Integer.MAX_VALUE, Math.round(perFrame * in)));
        this.weighting = normalizeName(weighting);
        this.gamma = usableGamma(gamma) ? gamma : GAMMA;
        this.custom = this.weighting.equals(CUSTOM) ? parseCustom(custom) : null;
    }

    /**
     * Weight of each of the n subframes, oldest first; they add up to 1. Built at the first call, so a plan for numbers far
     * too big to render (shown in the panel) costs nothing; a render asks for them before it starts.
     */
    float[] weights() {
        if (weights == null) {
            weights = weighting.equals(CUSTOM) ? resample(custom == null ? new double[]{1} : custom, n) : weights(weighting, n);
        }
        return weights;
    }

    static boolean isCustom(String weighting) {
        return weighting != null && weighting.trim().equalsIgnoreCase(CUSTOM);
    }

    /** A gamma that can be used: 1 (a plain average, as low as Interpolini's goes) or more, finite. */
    static boolean usableGamma(double g) {
        return g >= 1 && !Double.isInfinite(g);
    }

    /** A value an intensity can have: above 0 and finite. */
    static boolean usable(double v) {
        return v > 0 && !Double.isInfinite(v);
    }

    /** True when frames are blended at all: more than one subframe drawn or blended per frame. */
    boolean blends() {
        return n > 1 || perFrame > 1;
    }

    // ---- subframes and subframe fps

    /** Subframe fps: output fps x subframes (as a long: no overflow at any size). */
    static long subframeFps(int outputFps, int subframes) {
        return (long) outputFps * subframes;
    }

    /**
     * The subframes for a typed subframe fps: the nearest whole number per output frame, at least 1 (so the real subframe
     * fps is {@link #subframeFps} of the result). -1 when the subframe fps can't work (0, negative, NaN).
     */
    static int subframesFor(int outputFps, double subframeFps) {
        if (!(subframeFps > 0) || outputFps < 1) {
            return -1;
        }
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, Math.round(subframeFps / outputFps)));
    }

    // ---- settings from before ticket 04 (subframes = the blended count)

    /** The intensity the old render menu really used: 0.05 to 2, NaN as 0.5. */
    private static double oldIntensity(double in) {
        return Double.isNaN(in) ? 0.5 : Math.max(0.05, Math.min(2.0, in));
    }

    /** Subframes drawn per frame for an old setting of {@code n} blended at intensity {@code in} (1 blended was no blending). */
    static int drawnFromOld(int n, double in) {
        if (n <= 1) {
            return 1;
        }
        return (int) Math.max(1, Math.min(Integer.MAX_VALUE, Math.round(n / oldIntensity(in))));
    }

    /**
     * The intensity that, with {@link #drawnFromOld}, blends the same {@code n} frames: the old one when it does (nearly
     * always), else the one the old render really had (n / drawn).
     */
    static double intensityFromOld(int n, double in) {
        double old = oldIntensity(in);
        int drawn = drawnFromOld(n, in);
        int want = Math.max(1, n);
        return Math.max(1, Math.round(drawn * old)) == want ? old : want / (double) drawn;
    }

    /** A known weighting name ("Gaussian sym" and "gaussian-sym" work too) or {@link #CUSTOM}; anything else is equal. */
    static String normalizeName(String name) {
        if (name == null) {
            return "equal";
        }
        if (isCustom(name)) {
            return CUSTOM;
        }
        String s = name.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        for (String w : WEIGHTINGS) {
            if (w.equals(s)) {
                return w;
            }
        }
        return "equal";
    }

    /** The name shown in the render panel: "Gaussian sym". */
    static String label(String name) {
        if (isCustom(name)) {
            return "Custom";
        }
        String s = normalizeName(name).replace('_', ' ');
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** The intensity the grid really gives (n / perFrame), close to the one asked for. */
    double effectiveIntensity() {
        return n / (double) perFrame;
    }

    /** How many output frames one subframe can count in at most: the number of frames being blended at once. */
    int overlap() {
        return (int) ((n + (long) perFrame - 1) / perFrame);
    }

    /** Grid index of the oldest subframe of output frame k (may be below 0 for the first frames when intensity is over 1). */
    long first(long k) {
        return (k + 1) * perFrame - n;
    }

    /** Grid index just past the newest subframe of output frame k. */
    long end(long k) {
        return (k + 1) * perFrame;
    }

    /** The moment of grid index j: the middle of its slice, measured from the start of the rendered range. */
    double time(long j, double start, double frameDur) {
        return start + (j + 0.5) * frameDur / perFrame;
    }

    /** What grid index j counts for in output frame k (0 when it is outside that frame's window). */
    float weight(long j, long k) {
        long i = j - first(k);
        return i < 0 || i >= n ? 0f : weights()[(int) i];
    }

    /** The weights of n subframes, oldest first, adding up to 1. */
    static float[] weights(String weighting, int n) {
        double[] w = new double[n];
        if (n == 1) {
            return new float[]{1f};
        }
        double half = (n - 1) / 2.0;
        String name = normalizeName(weighting);
        for (int i = 0; i < n; i++) {
            switch (name) {
                case "ascending":
                    w[i] = i + 1;
                    break;
                case "descending":
                    w[i] = n - i;
                    break;
                case "pyramid":
                    w[i] = half - Math.abs(i - half) + 1;
                    break;
                case "gaussian":
                    // x from 0 to 2, bell centred on 2 (std 1): the newest subframe counts most
                    w[i] = gauss(2.0 * i / (n - 1), 2.0);
                    break;
                case "gaussian_reverse":
                    w[i] = gauss(2.0 * (n - 1 - i) / (n - 1), 2.0);
                    break;
                case "gaussian_sym":
                    // x from -2 to 2, bell centred on 0: the middle subframe counts most
                    w[i] = gauss(-2.0 + 4.0 * i / (n - 1), 0.0);
                    break;
                default:
                    w[i] = 1;
                    break;
            }
        }
        double sum = 0;
        for (double v : w) {
            sum += v;
        }
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = (float) (w[i] / sum);
        }
        return out;
    }

    private static double gauss(double x, double mean) {
        return Math.exp(-((x - mean) * (x - mean)) / 2.0);
    }

    // ---- custom weighting

    /**
     * The player's weighting numbers, like "1 2 4 2 1" (spaces and/or commas between them): null when they can't be
     * weights (none, any negative, NaN or infinite, or all 0).
     */
    static double[] parseCustom(String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        String[] parts = text.trim().replaceAll("^[\\s,]+|[\\s,]+$", "").split("[\\s,]+");
        double[] out = new double[parts.length];
        double sum = 0;
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Double.parseDouble(parts[i]);
            } catch (NumberFormatException e) {
                return null;
            }
            if (!(out[i] >= 0) || Double.isInfinite(out[i])) {
                return null;
            }
            sum += out[i];
        }
        return sum > 0 && !Double.isInfinite(sum) ? out : null;
    }

    /**
     * The numbers stretched (or squeezed) to n weights, oldest first, adding up to 1: weight i is the numbers' straight-line
     * curve read at the same place along it (the first number at the oldest frame, the last at the newest).
     */
    static float[] resample(double[] numbers, int n) {
        double[] w = new double[n];
        int m = numbers.length;
        for (int i = 0; i < n; i++) {
            if (m == 1 || n == 1) {
                w[i] = n == 1 ? 1 : numbers[0];
                continue;
            }
            double x = i * (m - 1) / (double) (n - 1);
            int a = (int) Math.floor(x);
            int b = Math.min(m - 1, a + 1);
            w[i] = numbers[a] + (numbers[b] - numbers[a]) * (x - a);
        }
        double sum = 0;
        for (double v : w) {
            sum += v;
        }
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            // the ends of the numbers can be 0 and squeeze away everything else: then the frames count equally
            out[i] = (float) (sum > 0 ? w[i] / sum : 1.0 / n);
        }
        return out;
    }

    /**
     * The weighting's shape for the panel's bars: the weights of n frames when there are at most {@code max}, else the same
     * shape at {@code max} bars (the shapes keep their look at any count; this never builds n weights).
     */
    static float[] bars(String weighting, String custom, int n, int max) {
        int count = Math.max(1, Math.min(n, max));
        if (isCustom(weighting)) {
            double[] numbers = parseCustom(custom);
            return resample(numbers == null ? new double[]{1} : numbers, count);
        }
        return weights(weighting, count);
    }

    // ---- gamma

    /** The exponent the subframes are raised to before they are summed (the gamma), as a GLSL number ("2.2", "1.0"). */
    static String exponent(double gamma) {
        BigDecimal e = BigDecimal.valueOf(usableGamma(gamma) ? gamma : GAMMA).round(new MathContext(9)).stripTrailingZeros();
        String s = e.toPlainString();
        return s.contains(".") ? s : s + ".0";
    }

    /** The shader that adds a subframe, weighted, to the power gamma (2.2: exactly the shader Aurender used before gamma). */
    static String shaderIn(double gamma) {
        return "uniform sampler2D tex; uniform float weight;\n"
                + "void main() { vec3 c = texture2D(tex, gl_TexCoord[0].xy).rgb;\n"
                + "  gl_FragColor = vec4(pow(c, vec3(" + exponent(gamma) + ")) * weight, weight); }";
    }

    /** The shader that turns the sum back into a picture. */
    static String shaderOut(double gamma) {
        return "uniform sampler2D tex;\n"
                + "void main() { vec3 c = texture2D(tex, gl_TexCoord[0].xy).rgb;\n"
                + "  gl_FragColor = vec4(pow(c, vec3(1.0 / " + exponent(gamma) + ")), 1.0); }";
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "%d subframes per frame, %d blended (intensity %.3f), %s weighting, gamma %s (%d frame(s) blended at once)",
                perFrame, n, effectiveIntensity(), weighting, BigDecimal.valueOf(gamma).stripTrailingZeros().toPlainString(), overlap());
    }
}
