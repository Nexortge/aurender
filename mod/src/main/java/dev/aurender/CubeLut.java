package dev.aurender;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A 3D colour LUT read from a {@code .cube} file (the format Resolve, Interpolini and most grading tools write): N x N x N
 * output colours, red changing fastest, then green, then blue, for inputs spread evenly over the domain (0 to 1 unless the
 * file says DOMAIN_MIN/DOMAIN_MAX or LUT_3D_INPUT_RANGE). Looked up with trilinear interpolation, as the GPU's 3D texture
 * does ({@link ColourPass}). Pure Java, so it can be checked on its own.
 */
final class CubeLut {
    /** Largest N read: past it a LUT would take hundreds of MB (256 is 50 million numbers already). */
    static final int MAX_SIZE = 256;

    private final int n;
    /** The output colours, three floats each, red fastest (the file's order, also a 3D texture's). */
    private final float[] data;
    private final float[] min, max;

    private CubeLut(int n, float[] data, float[] min, float[] max) {
        this.n = n;
        this.data = data;
        this.min = min;
        this.max = max;
    }

    /** N, the number of points along each side. */
    int size() {
        return n;
    }

    /** The output colours as a 3D texture takes them (RGB floats, red fastest). */
    float[] data() {
        return data;
    }

    float[] domainMin() {
        return min.clone();
    }

    float[] domainMax() {
        return max.clone();
    }

    /** A LUT that changes nothing, N points a side. */
    static CubeLut identity(int n) {
        float[] d = new float[n * n * n * 3];
        int i = 0;
        for (int b = 0; b < n; b++) {
            for (int g = 0; g < n; g++) {
                for (int r = 0; r < n; r++) {
                    d[i++] = r / (float) (n - 1);
                    d[i++] = g / (float) (n - 1);
                    d[i++] = b / (float) (n - 1);
                }
            }
        }
        return new CubeLut(n, d, new float[]{0, 0, 0}, new float[]{1, 1, 1});
    }

    /** Reads a .cube file; the message of the exception says what is wrong with it. */
    static CubeLut load(File f) throws IOException {
        if (!f.isFile()) {
            throw new IOException(f.getName() + " is not there");
        }
        return parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), f.getName());
    }

    /** Reads the text of a .cube file called {@code name} (for messages). */
    static CubeLut parse(String text, String name) throws IOException {
        int n = -1;
        float[] data = null;
        float[] min = {0, 0, 0}, max = {1, 1, 1};
        int count = 0;
        int lineNo = 0;
        for (String raw : text.split("\r\n|\r|\n")) {
            lineNo++;
            int hash = raw.indexOf('#');
            String line = (hash >= 0 ? raw.substring(0, hash) : raw).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\s+");
            String word = parts[0].toUpperCase(Locale.ROOT);
            char c0 = line.charAt(0);
            boolean row = Character.isDigit(c0) || c0 == '-' || c0 == '+' || c0 == '.';
            if (!row) {
                switch (word) {
                    case "LUT_3D_SIZE":
                        if (parts.length != 2) {
                            throw refused(name, lineNo, "LUT_3D_SIZE needs one number");
                        }
                        try {
                            n = Integer.parseInt(parts[1]);
                        } catch (NumberFormatException e) {
                            throw refused(name, lineNo, "LUT_3D_SIZE is not a whole number");
                        }
                        if (n < 2 || n > MAX_SIZE) {
                            throw refused(name, lineNo, "LUT_3D_SIZE " + n + " (it can be 2 to " + MAX_SIZE + ")");
                        }
                        data = new float[n * n * n * 3];
                        break;
                    case "LUT_1D_SIZE":
                        throw new IOException(name + " is a 1D LUT; only 3D LUTs can be used");
                    case "DOMAIN_MIN":
                        min = triple(parts, name, lineNo);
                        break;
                    case "DOMAIN_MAX":
                        max = triple(parts, name, lineNo);
                        break;
                    case "LUT_3D_INPUT_RANGE":
                        if (parts.length != 3) {
                            throw refused(name, lineNo, "LUT_3D_INPUT_RANGE needs two numbers");
                        }
                        float lo = number(parts[1], name, lineNo), hi = number(parts[2], name, lineNo);
                        min = new float[]{lo, lo, lo};
                        max = new float[]{hi, hi, hi};
                        break;
                    default:
                        // TITLE and other tools' own keywords (LUT_IN_VIDEO_RANGE, ...) don't change the lookup
                        break;
                }
                continue;
            }
            if (data == null) {
                throw refused(name, lineNo, "colours come before LUT_3D_SIZE");
            }
            if (count == n * n * n) {
                throw refused(name, lineNo, "more than " + n + "^3 = " + n * n * n + " colours");
            }
            float[] c = triple(parts, name, lineNo, 0);
            System.arraycopy(c, 0, data, count * 3, 3);
            count++;
        }
        if (data == null) {
            throw new IOException(name + " has no LUT_3D_SIZE: it is not a 3D .cube LUT");
        }
        if (count != n * n * n) {
            throw new IOException(name + " has " + count + " colours; LUT_3D_SIZE " + n + " needs " + n * n * n);
        }
        for (int i = 0; i < 3; i++) {
            if (!(max[i] > min[i])) {
                throw new IOException(name + ": DOMAIN_MAX must be above DOMAIN_MIN");
            }
        }
        return new CubeLut(n, data, min, max);
    }

    private static float[] triple(String[] parts, String name, int lineNo) throws IOException {
        return triple(parts, name, lineNo, 1);
    }

    /** Three numbers from {@code parts}, starting at {@code from}, and nothing after them. */
    private static float[] triple(String[] parts, String name, int lineNo, int from) throws IOException {
        if (parts.length != from + 3) {
            throw refused(name, lineNo, "expected three numbers");
        }
        return new float[]{number(parts[from], name, lineNo), number(parts[from + 1], name, lineNo), number(parts[from + 2], name, lineNo)};
    }

    private static float number(String s, String name, int lineNo) throws IOException {
        float v;
        try {
            v = Float.parseFloat(s);
        } catch (NumberFormatException e) {
            throw refused(name, lineNo, "\"" + s + "\" is not a number");
        }
        if (Float.isNaN(v) || Float.isInfinite(v)) {
            throw refused(name, lineNo, "\"" + s + "\" is not a usable number");
        }
        return v;
    }

    private static IOException refused(String name, int lineNo, String why) {
        return new IOException(name + ", line " + lineNo + ": " + why);
    }

    /** The colour for an input colour (0 to 1 each), interpolated between the 8 nearest points. */
    float[] sample(float r, float g, float b) {
        float x = coord(r, 0), y = coord(g, 1), z = coord(b, 2);
        int x0 = Math.min((int) x, n - 2), y0 = Math.min((int) y, n - 2), z0 = Math.min((int) z, n - 2);
        float fx = x - x0, fy = y - y0, fz = z - z0;
        float[] out = new float[3];
        for (int ch = 0; ch < 3; ch++) {
            float c00 = lerp(at(x0, y0, z0, ch), at(x0 + 1, y0, z0, ch), fx);
            float c10 = lerp(at(x0, y0 + 1, z0, ch), at(x0 + 1, y0 + 1, z0, ch), fx);
            float c01 = lerp(at(x0, y0, z0 + 1, ch), at(x0 + 1, y0, z0 + 1, ch), fx);
            float c11 = lerp(at(x0, y0 + 1, z0 + 1, ch), at(x0 + 1, y0 + 1, z0 + 1, ch), fx);
            out[ch] = lerp(lerp(c00, c10, fy), lerp(c01, c11, fy), fz);
        }
        return out;
    }

    /** Where an input value falls along the side, in points (0 to N-1), clamped to the domain. */
    private float coord(float v, int ch) {
        float t = (v - min[ch]) / (max[ch] - min[ch]);
        return Math.max(0f, Math.min(1f, t)) * (n - 1);
    }

    private float at(int x, int y, int z, int ch) {
        return data[((z * n + y) * n + x) * 3 + ch];
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /** The .cube files in {@code dir} (not in folders below it), by file name, sorted case-insensitively. */
    static List<String> list(File dir) {
        List<String> out = new ArrayList<String>();
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".cube")) {
                    out.add(f.getName());
                }
            }
        }
        Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out;
    }
}
