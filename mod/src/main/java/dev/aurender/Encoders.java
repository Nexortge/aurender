package dev.aurender;

import java.util.concurrent.TimeUnit;

/**
 * The ffmpeg output arguments of a render: the player's own (the encoder row of the render menu, {@code encoderArgs}) or,
 * when that is empty, the automatic line for this PC: HEVC on an NVIDIA, AMD or Intel graphics card when ffmpeg has its
 * encoder and a short test encode works (several times faster than the CPU and leaves the CPU to the game), else x264.
 * The automatic line is normal, non-lossless video that opens everywhere; lossless is typing lossless arguments.
 */
final class Encoders {
    static final String CPU = "-c:v libx264 -preset medium -crf 12 -pix_fmt yuv420p";
    /**
     * NVIDIA: HEVC with constant-quality VBR and no bitrate cap (quality 20, lower = better), 8-bit 4:2:0 so every player,
     * editor and phone opens it, tagged hvc1 for mp4. HEVC's level allows far higher frame rates than H.264's.
     */
    static final String NVENC = "-c:v hevc_nvenc -preset p5 -tune hq -rc vbr -cq 20 -b:v 0 -pix_fmt yuv420p -tag:v hvc1";
    private static final String NVENC_PLAIN = "-c:v hevc_nvenc -preset p5 -rc constqp -qp 20 -pix_fmt yuv420p -tag:v hvc1";
    private static final String NVENC_H264 = "-c:v h264_nvenc -preset p5 -rc constqp -qp 20 -pix_fmt yuv420p";
    /** The built-in defaults of the two rows before there was one (blended, raw): a config holding them means automatic. */
    private static final String OLD_BLENDED = "-c:v libx264 -preset medium -crf 12 -pix_fmt yuv420p", // the same as CPU, kept frozen
            OLD_RAW = "-c:v libx264 -preset veryfast -qp 0 -pix_fmt yuv444p";

    /**
     * The encoder row from an older config's two rows (blended, raw): the old built-in defaults mean automatic (empty),
     * anything the player typed is kept (blended first, as blending is on by default).
     */
    static String migrate(String blended, String raw) {
        String b = blended == null ? "" : blended.trim();
        String r = raw == null ? "" : raw.trim();
        if (!b.isEmpty() && !b.equals(OLD_BLENDED)) {
            return b;
        }
        if (!r.isEmpty() && !r.equals(OLD_RAW)) {
            return r;
        }
        return "";
    }

    /**
     * The highest frame rate the GPU encoder's level allows at this size: H.264 about 4.18 M macroblocks per second (the
     * level NVENC accepts), HEVC level 6.2 about 4.28 G luma samples per second. Both with a little margin.
     */
    static int gpuMaxFps(String args, int w, int h) {
        double perSecond, perFrame;
        if (args.contains("hevc_")) {
            perSecond = 4.0e9;
            perFrame = (double) ((w + 7) / 8 * 8) * ((h + 7) / 8 * 8);
        } else {
            perSecond = 4.0e6;
            perFrame = (double) ((w + 15) / 16) * ((h + 15) / 16);
        }
        return (int) Math.max(1, Math.floor(perSecond / perFrame));
    }

    private static final java.util.Map<String, Boolean> rates = new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    /** True if the encoder takes this size and frame rate: a short test encode of four frames (each case tried once). */
    static boolean acceptsRate(String outputArgs, int w, int h, int fps) {
        int ew = w / 2 * 2, eh = h / 2 * 2;
        String key = outputArgs + "|" + ew + "x" + eh + "@" + fps;
        Boolean cached = rates.get(key);
        if (cached != null) {
            return cached;
        }
        boolean ok = false;
        try {
            java.util.List<String> cmd = new java.util.ArrayList<String>(java.util.Arrays.asList(AurenderMod.ffmpegPath, "-hide_banner",
                    "-loglevel", "error"));
            cmd.addAll(hwInput(outputArgs));
            cmd.addAll(java.util.Arrays.asList("-f", "lavfi", "-i", "color=c=black:s=" + ew + "x" + eh + ":r=" + fps, "-frames:v", "4"));
            if (!hwFilter(outputArgs).isEmpty()) {
                cmd.addAll(java.util.Arrays.asList("-vf", hwFilter(outputArgs).substring(1)));
            }
            cmd.addAll(java.util.Arrays.asList(outputArgs.trim().split("\\s+")));
            cmd.addAll(java.util.Arrays.asList("-f", "null", "-"));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.getOutputStream().close();
            java.io.InputStream in = p.getInputStream();
            byte[] b = new byte[1024];
            while (in.read(b) > 0) {
                // discard
            }
            ok = p.waitFor(20, TimeUnit.SECONDS) && p.exitValue() == 0;
            if (!ok) {
                p.destroyForcibly();
            }
        } catch (Exception e) {
            ok = false;
        }
        rates.put(key, ok);
        return ok;
    }

    /** HEVC on an NVIDIA card (its level allows far higher frame rates than H.264's, e.g. 960 fps at 1080p). Null when ffmpeg or the driver refuse it. */
    static String hevcGpuArgs() {
        if (probe(NVENC)) {
            return NVENC;
        }
        return probe(NVENC_PLAIN) ? NVENC_PLAIN : null;
    }

    private static final java.util.Map<String, Boolean> probes = new java.util.concurrent.ConcurrentHashMap<String, Boolean>();
    private static final java.util.Map<String, String> refusals = new java.util.concurrent.ConcurrentHashMap<String, String>();

    /** True if ffmpeg can encode a tiny test clip with these output arguments. Each distinct set is tried once. */
    static boolean probe(String outputArgs) {
        Boolean cached = probes.get(outputArgs);
        if (cached != null) {
            return cached;
        }
        boolean ok = false;
        try {
            java.util.List<String> cmd = new java.util.ArrayList<String>(java.util.Arrays.asList(AurenderMod.ffmpegPath, "-hide_banner",
                    "-loglevel", "error"));
            cmd.addAll(hwInput(outputArgs));
            cmd.addAll(java.util.Arrays.asList("-f", "lavfi", "-i", "color=c=black:s=256x256:d=0.5:r=30", "-frames:v", "8"));
            if (!hwFilter(outputArgs).isEmpty()) {
                cmd.addAll(java.util.Arrays.asList("-vf", hwFilter(outputArgs).substring(1)));
            }
            cmd.addAll(java.util.Arrays.asList(outputArgs.trim().split("\\s+")));
            cmd.addAll(java.util.Arrays.asList("-f", "null", "-"));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.getOutputStream().close();
            final java.io.InputStream in = p.getInputStream();
            final StringBuilder said = new StringBuilder();
            Thread reader = new Thread(new Runnable() {
                public void run() {
                    try {
                        byte[] b = new byte[1024];
                        int n;
                        while ((n = in.read(b)) > 0) {
                            synchronized (said) {
                                said.append(new String(b, 0, n));
                            }
                        }
                    } catch (java.io.IOException ignored) {
                    }
                }
            });
            reader.setDaemon(true);
            reader.start();
            if (p.waitFor(15, TimeUnit.SECONDS)) {
                ok = p.exitValue() == 0;
                reader.join(1000);
            } else {
                p.destroyForcibly();
                synchronized (said) {
                    said.append("no answer within 15 seconds");
                }
            }
            if (!ok) {
                synchronized (said) {
                    refusals.put(outputArgs, said.toString().trim());
                }
            }
        } catch (Exception e) {
            ok = false;
            refusals.put(outputArgs, String.valueOf(e));
        }
        probes.put(outputArgs, ok);
        return ok;
    }

    /** What ffmpeg said when it refused these output arguments in {@link #probe}, else "". */
    static String refusal(String outputArgs) {
        String said = refusals.get(outputArgs);
        return said == null ? "" : said;
    }

    /** Which GPU encoder family works here: "nvenc", "amf", "vaapi", "qsv", or "" for none. Found once with tiny test encodes. */
    private static volatile String gpuKind;

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");

    static String gpuKind() {
        String kind = gpuKind;
        if (kind != null) {
            return kind;
        }
        if (probe("-c:v h264_nvenc")) {
            kind = "nvenc";
        } else if (WINDOWS && probe("-c:v h264_amf")) {
            kind = "amf";
        } else if (!WINDOWS && vaapiDevice() != null && probe("-c:v h264_vaapi")) {
            kind = "vaapi";
        } else if (probe("-c:v h264_qsv")) {
            kind = "qsv";
        } else {
            kind = "";
        }
        gpuKind = kind;
        AurenderMod.LOG.info(kind.isEmpty() ? "GPU encoding is not available (no NVIDIA, AMD or Intel encoder works with this ffmpeg); using the CPU encoder"
                : "GPU encoding: " + gpuName(kind));
        return kind;
    }

    private static String gpuName(String kind) {
        if ("nvenc".equals(kind)) {
            return "NVIDIA (NVENC)";
        }
        if ("amf".equals(kind)) {
            return "AMD (AMF)";
        }
        if ("vaapi".equals(kind)) {
            return "VAAPI (AMD or Intel)";
        }
        return "qsv".equals(kind) ? "Intel (Quick Sync)" : "none";
    }

    /** True if ffmpeg can encode on the graphics card here (NVIDIA, AMD or Intel). */
    static boolean gpuAvailable() {
        return !gpuKind().isEmpty();
    }

    /** True for output arguments that encode on a graphics card. */
    static boolean isGpu(String args) {
        return args.contains("_nvenc") || args.contains("_amf") || args.contains("_vaapi") || args.contains("_qsv");
    }

    /** Linux VAAPI needs the GPU's render node; the first one present (vaapiDevice in aurender.properties overrides it). */
    static String vaapiDevice() {
        String set = AurenderMod.vaapiDevice;
        if (set != null && !set.isEmpty()) {
            return set;
        }
        for (int i = 128; i < 136; i++) {
            java.io.File f = new java.io.File("/dev/dri/renderD" + i);
            if (f.exists()) {
                return f.getPath();
            }
        }
        return null;
    }

    /** Options that go before ffmpeg's input for these output arguments (the VAAPI device). */
    static java.util.List<String> hwInput(String args) {
        if (args.contains("_vaapi") && vaapiDevice() != null) {
            return java.util.Arrays.asList("-vaapi_device", vaapiDevice());
        }
        return java.util.Collections.emptyList();
    }

    /**
     * Colour. The game's frames are RGB and video is YUV. Left to itself, ffmpeg converts with the old SD matrix (BT.601)
     * and writes no colour information, so players and editors guess (most take BT.709 for HD video) and colours come out
     * slightly off: reds towards orange, greens towards yellow. The conversion is made explicit as BT.709 and written into
     * the file. Normal video uses limited range (16-235, what every player expects); lossless output keeps the full 0-255
     * range so no shades are merged. Left alone when the player's own encoder arguments already set colour.
     */
    static String colorFilter(String args) {
        if (ownColor(args)) {
            return "";
        }
        // setparams stamps the same values on every frame: newer ffmpeg takes the file's colour tags from the frames
        String range = lossless(args) ? "full" : "tv";
        return ",scale=out_color_matrix=bt709:out_range=" + range
                + ",setparams=range=" + range + ":color_primaries=bt709:color_trc=bt709:colorspace=bt709";
    }

    /** The colour tags written into the file, matching {@link #colorFilter}. */
    static java.util.List<String> colorTags(String args) {
        if (ownColor(args)) {
            return java.util.Collections.emptyList();
        }
        return java.util.Arrays.asList("-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709",
                "-color_range", lossless(args) ? "pc" : "tv");
    }

    /** Lossless output settings: NVENC's lossless tune, or x264/x265 at quantiser or CRF 0. */
    static boolean lossless(String args) {
        return args.contains("-tune lossless") || args.matches("(?s).*(^|\\s)-(qp|crf)\\s+0(\\s.*|$)");
    }

    private static boolean ownColor(String args) {
        return args.contains("-color") || args.contains("colorspace") || args.contains("out_color_matrix") || args.contains("zscale");
    }

    /** What the filter chain needs at its end for these output arguments: VAAPI encodes frames uploaded to the GPU. */
    static String hwFilter(String args) {
        return args.contains("_vaapi") ? ",format=nv12,hwupload" : "";
    }

    /**
     * Output arguments for AMD (AMF, Windows), VAAPI (Linux, AMD or Intel) or Intel Quick Sync: constant QP at gpuQuality,
     * HEVC where the card has it, else H.264.
     */
    private static String otherGpuArgs(String kind) {
        int q = AurenderMod.gpuQp;
        String[] choices;
        if ("amf".equals(kind)) {
            choices = new String[]{
                    "-c:v hevc_amf -usage transcoding -quality quality -rc cqp -qp_i " + q + " -qp_p " + q + " -pix_fmt yuv420p -tag:v hvc1",
                    "-c:v h264_amf -usage transcoding -quality quality -rc cqp -qp_i " + q + " -qp_p " + q + " -qp_b " + q + " -pix_fmt yuv420p"};
        } else if ("vaapi".equals(kind)) {
            choices = new String[]{"-c:v hevc_vaapi -rc_mode CQP -qp " + q + " -tag:v hvc1", "-c:v h264_vaapi -rc_mode CQP -qp " + q};
        } else {
            choices = new String[]{"-c:v hevc_qsv -preset slow -global_quality " + q + " -pix_fmt nv12 -tag:v hvc1",
                    "-c:v h264_qsv -preset slow -global_quality " + q + " -pix_fmt nv12"};
        }
        for (String c : choices) {
            if (probe(c)) {
                return c;
            }
        }
        return null;
    }

    /** The automatic line, once found (test encodes take a moment, so it is looked for once, off the game's thread when it can be). */
    private static volatile String auto;
    /** Set once the background look for the automatic line has started. */
    private static final java.util.concurrent.atomic.AtomicBoolean looking = new java.util.concurrent.atomic.AtomicBoolean();

    /** The automatic line for this PC: the first GPU line that a test encode accepts, else x264. Blocks while it is looked for. */
    static String autoArgs() {
        String a = auto;
        if (a != null) {
            return a;
        }
        synchronized (Encoders.class) {
            if (auto != null) {
                return auto;
            }
            String kind = gpuKind();
            String found = null;
            if ("nvenc".equals(kind)) {
                found = hevcGpuArgs();
                if (found == null && probe(NVENC_H264)) {
                    found = NVENC_H264;
                }
            } else if (!kind.isEmpty()) {
                found = otherGpuArgs(kind);
            }
            if (found == null && !kind.isEmpty()) {
                AurenderMod.LOG.warn("The " + gpuName(kind) + " encoder rejected every setting tried; using the CPU encoder");
            }
            auto = found != null ? found : CPU;
            AurenderMod.LOG.info("Automatic encoder arguments: " + auto);
            return auto;
        }
    }

    /** The automatic line if it is known yet, else null; the first call starts looking for it in the background. */
    static String autoArgsIfKnown() {
        String a = auto;
        if (a == null && looking.compareAndSet(false, true)) {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    autoArgs();
                }
            }, "Aurender-encoder-check");
            t.setDaemon(true);
            t.start();
        }
        return a;
    }

    /** The ffmpeg output arguments for a render: the encoder row, or the automatic line when it is empty. */
    static String args() {
        String own = AurenderMod.encoderArgs.trim();
        return own.isEmpty() ? autoArgs() : own;
    }
}
