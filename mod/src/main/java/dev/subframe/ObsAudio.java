package dev.subframe;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts the audio of a recording's or replay's OBS file ({@link ObsFiles}) into a finished render, lined up by the
 * clock: the recording knows the clock time of its first frame, the sidecar when OBS's file began or ended. Every
 * audio track of the OBS file goes in; the video stream is copied untouched, and the audio is cut and padded with
 * silence to exactly the video's length. The video is replaced in one rename, and only when the new file checks out:
 * any problem leaves the silent video as it was.
 *
 * <p>Where the OBS file sits on the clock. OBS cuts its file at the moment it is asked, so the file's end is the
 * request; its events come at other moments. Measured 2026-11-29 by matching OBS's picture against a render:
 * <ul>
 *   <li>replays end when SaveReplayBuffer was sent ({@code requestMs}). ReplayBufferSaved ({@code savedMs}) only
 *   comes after the file is written (618 ms later for a 16-second file), so it is the fallback.</li>
 *   <li>recordings end when StopRecord was sent ({@code stopRequestMs}). OBS's file started 0.70 s after
 *   Aurender's recording, while OBS said "started" after 41 ms (it was still starting its encoder) and "stopped"
 *   0.5 s after the end, so neither is a good anchor. Files from before stopRequestMs was saved go by the
 *   recording's own end, which is when Aurender sent the stop (0.63 s there, two OBS frames off the measured 0.70).</li>
 * </ul>
 */
final class ObsAudio {
    private ObsAudio() {
    }

    /** AAC bitrate per audio track: the OBS audio is decoded to cut it to the sample, so it is encoded again. */
    private static final String AUDIO_BITRATE = "320k";

    /** Where a render sits in its recording, on the clock. */
    static final class Timing {
        /** The recording's first-frame clock time (epoch ms), -1 when it has none (files from before version 17). */
        final long clockMs;
        /** The recording's length: its last frame is at clockMs plus this. */
        final double recordingSeconds;
        /** Where the render starts in the recording. */
        final double startSeconds;
        /** Recorded seconds each video second covers: 1 normally, 0.5 for half-speed slow motion. */
        final double speed;

        Timing(long clockMs, double recordingSeconds, double startSeconds, double speed) {
            this.clockMs = clockMs;
            this.recordingSeconds = recordingSeconds;
            this.startSeconds = startSeconds;
            this.speed = speed;
        }
    }

    /**
     * After a render: adds the OBS audio to {@code video} when {@code recording} has an OBS file. With {@code wait}
     * it runs here and returns when done (render jobs join the clips next); otherwise on its own thread.
     */
    static void afterRender(final File video, final File recording, final Timing timing, boolean wait) {
        if (ObsFiles.read(recording) == null) {
            return; // nothing paired: the render stays exactly as it was (SelfTest has no OBS files)
        }
        Runnable r = new Runnable() {
            public void run() {
                try {
                    String result = add(SubFrameMod.ffmpegPath, video, recording, timing);
                    SubFrameMod.LOG.info("[audio] " + video.getName() + ": " + result);
                } catch (Throwable t) {
                    SubFrameMod.LOG.error("[audio] could not add OBS's audio to " + video.getName() + "; the video stays silent", t);
                }
            }
        };
        if (wait) {
            r.run();
        } else {
            Thread t = new Thread(r, "Aurender-OBS-Audio");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Does the work of {@link #afterRender}; returns what happened, for the log. */
    static String add(String ffmpeg, File video, File recording, Timing t)
            throws IOException, InterruptedException {
        Properties side = ObsFiles.read(recording);
        if (side == null) {
            return "no OBS file";
        }
        File obs = ObsFiles.obsFile(recording);
        if (obs == null) {
            return "OBS audio missing: " + side.getProperty("file") + " is not next to " + recording.getName() + " any more";
        }
        if (t.clockMs < 0) {
            return "the recording is from before clock times were saved, so its OBS audio can't be lined up";
        }
        if (!video.isFile() || video.length() == 0) {
            return "no video to add the audio to";
        }
        Info o = probe(ffmpeg, obs);
        if (o.audio == 0) {
            return obs.getName() + " has no audio";
        }
        Info v = probe(ffmpeg, video);
        if (v.duration <= 0) {
            return "could not read the video's length";
        }
        if (v.audio > 0) {
            return "the video already has audio";
        }
        Anchor a = anchor(side, o.duration, t.clockMs + t.recordingSeconds * 1000.0);
        if (a == null) {
            return "the OBS sidecar has no usable time (" + side + ")";
        }
        double videoStartMs = t.clockMs + t.startSeconds * 1000.0;
        double offset = (videoStartMs - a.startMs) / 1000.0; // seconds into the OBS file where the video starts
        double need = v.duration * t.speed;                     // OBS seconds the video covers
        String plan = String.format(Locale.ROOT, "OBS file %s (%.3f s, %d audio track(s)) starts at clock %.0f (%s); "
                        + "video starts at clock %.0f (recording clock %d + %.3f s), %.3f s long, speed %.3f: offset %+.3f s",
                obs.getName(), o.duration, o.audio, a.startMs, a.how, videoStartMs, t.clockMs, t.startSeconds, v.duration, t.speed, offset);
        SubFrameMod.LOG.info("[audio] " + plan);
        if (offset >= o.duration || offset + need <= 0) {
            return "the OBS file does not cover this part of the recording (" + plan + ")";
        }

        File tmp = new File(video.getParentFile(), "." + video.getName() + ".audio" + extension(video.getName()));
        tmp.delete();
        tmp.deleteOnExit();
        List<String> cmd = command(ffmpeg, video, obs, tmp, v, o, offset, t.speed);
        Run run = run(cmd);
        if (run.code != 0 || !tmp.isFile() || tmp.length() == 0) {
            tmp.delete();
            return "ffmpeg failed (code " + run.code + "): " + run.output.trim() + "; the video stays silent. Command: " + cmd;
        }
        Info out = probe(ffmpeg, tmp);
        if (out.audio != o.audio || Math.abs(out.duration - v.duration) > 0.1 || out.video != v.video) {
            tmp.delete();
            return String.format(Locale.ROOT, "the new file did not check out (%d video, %d audio, %.3f s; wanted %d, %d, %.3f s); the video stays silent",
                    out.video, out.audio, out.duration, v.video, o.audio, v.duration);
        }
        replace(tmp, video);
        return "added " + o.audio + " OBS audio track(s)";
    }

    /** Where the OBS file starts on the clock, and from which sidecar time. */
    static final class Anchor {
        final double startMs;
        final String how;

        Anchor(double startMs, String how) {
            this.startMs = startMs;
            this.how = how;
        }
    }

    /**
     * See the class comment. {@code recordingEndMs}: the clock time of the recording's last frame, for recordings
     * whose sidecar has no stopRequestMs. Null when there is no time to go by.
     */
    static Anchor anchor(Properties side, double obsSeconds, double recordingEndMs) {
        long request = time(side, "requestMs"), saved = time(side, "savedMs");
        long stopRequest = time(side, "stopRequestMs"), stopped = time(side, "stoppedMs");
        double len = obsSeconds * 1000.0;
        if ("replay".equals(side.getProperty("kind"))) {
            if (request >= 0) {
                return new Anchor(request - len, "ends at the save request " + request);
            }
            if (saved >= 0) {
                return new Anchor(saved - len, "ends when OBS said saved, " + saved);
            }
            return null;
        }
        if (stopRequest >= 0) {
            return new Anchor(stopRequest - len, "ends at the stop request " + stopRequest);
        }
        if (recordingEndMs > 0) {
            return new Anchor(recordingEndMs - len, "ends with the recording, " + Math.round(recordingEndMs));
        }
        if (stopped >= 0) {
            return new Anchor(stopped - len, "ends when OBS said stopped, " + stopped);
        }
        return null;
    }

    private static long time(Properties p, String key) {
        try {
            return Long.parseLong(p.getProperty(key, "-1").trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * ffmpeg: the video (copied), then the OBS file, seeked to the offset (or delayed by it, when OBS started after the
     * video), each audio track brought to the video's timeline: silence up front where OBS hadn't started, sped up or
     * slowed down with the video (see tempo), padded with silence at the end and cut to the video's length.
     */
    static List<String> command(String ffmpeg, File video, File obs, File out, Info v, Info o, double offset, double speed) {
        List<String> cmd = new ArrayList<String>(Arrays.asList(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                "-i", video.getAbsolutePath()));
        if (offset > 0) {
            cmd.addAll(Arrays.asList("-ss", seconds(offset)));
        } else if (offset < 0) {
            cmd.addAll(Arrays.asList("-itsoffset", seconds(-offset)));
        }
        cmd.addAll(Arrays.asList("-i", obs.getAbsolutePath()));
        StringBuilder graph = new StringBuilder();
        String len = seconds(v.duration);
        int tracks = o.audio;
        for (int i = 0; i < tracks; i++) {
            if (i > 0) {
                graph.append(';');
            }
            // first_pts=0: the track starts at the video's 0, with silence before OBS's first sample (a delayed start)
            graph.append("[1:a:").append(i).append("]aresample=async=1:first_pts=0");
            graph.append(tempo(speed, rate(o.audioFormats.get(i))));
            graph.append(",asetpts=N/SR/TB,apad=whole_dur=").append(len).append(",atrim=duration=").append(len);
            graph.append("[a").append(i).append(']');
        }
        cmd.addAll(Arrays.asList("-filter_complex", graph.toString(), "-map", "0:v"));
        for (int i = 0; i < tracks; i++) {
            cmd.addAll(Arrays.asList("-map", "[a" + i + "]"));
        }
        output(cmd, v, out);
        return cmd;
    }

    /** The output end of a command: the picture copied as it was (tag and timescale kept), the audio as AAC. */
    private static void output(List<String> cmd, Info v, File out) {
        cmd.addAll(Arrays.asList("-c:v", "copy", "-c:a", "aac", "-b:a", AUDIO_BITRATE));
        if (v.hvc1) {
            cmd.addAll(Arrays.asList("-tag:v", "hvc1"));
        }
        if (v.timescale > 0) {
            cmd.addAll(Arrays.asList("-video_track_timescale", Long.toString(v.timescale)));
        }
        cmd.add(out.getAbsolutePath());
    }

    /**
     * Gives a silent video silent audio tracks shaped like {@code formats} ("48000 stereo" each, from {@link Info}),
     * so it can be joined with clips that have OBS audio. False (and the video as it was) when that failed.
     */
    static boolean addSilence(String ffmpeg, File video, List<String> formats) {
        File tmp = new File(video.getParentFile(), "." + video.getName() + ".silence" + extension(video.getName()));
        try {
            Info v = probe(ffmpeg, video);
            if (v.duration <= 0) {
                return false;
            }
            List<String> cmd = new ArrayList<String>(Arrays.asList(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                    "-i", video.getAbsolutePath()));
            for (String f : formats) {
                String[] parts = f.split(" ", 2);
                String rate = parts.length == 2 ? parts[0] : "48000", layout = parts.length == 2 ? parts[1] : "stereo";
                cmd.addAll(Arrays.asList("-f", "lavfi", "-t", seconds(v.duration), "-i", "anullsrc=r=" + rate + ":cl=" + layout));
            }
            cmd.addAll(Arrays.asList("-map", "0:v"));
            for (int i = 0; i < formats.size(); i++) {
                cmd.addAll(Arrays.asList("-map", (i + 1) + ":a"));
            }
            output(cmd, v, tmp);
            Run r = run(cmd);
            Info out = r.code == 0 && tmp.isFile() ? probe(ffmpeg, tmp) : null;
            if (out == null || out.audio != formats.size() || out.video != v.video) {
                SubFrameMod.LOG.warn("[audio] could not give " + video.getName() + " silent tracks (code " + r.code + "): " + r.output.trim());
                tmp.delete();
                return false;
            }
            replace(tmp, video);
            return true;
        } catch (Exception e) {
            SubFrameMod.LOG.warn("[audio] could not give " + video.getName() + " silent tracks: " + e);
            tmp.delete();
            return false;
        }
    }

    /**
     * The track played at the video's speed: its samples relabelled to a rate {@code speed} times its own, then resampled
     * back, like a tape played faster or slower (the pitch goes with it). Exact to the sample, where atempo (which keeps
     * the pitch) runs early by part of its window: 59 ms at half speed, tested 2026-11-29. Empty at speed 1.
     */
    static String tempo(double speed, int rate) {
        if (Math.abs(speed - 1) < 1e-6) {
            return "";
        }
        return ",asetrate=" + Math.max(1, Math.round(rate * speed)) + ",aresample=" + rate;
    }

    /** The sample rate in an {@link Info#audioFormats} entry ("48000 stereo"), 48000 when it isn't there. */
    static int rate(String format) {
        try {
            return Integer.parseInt(format.split(" ", 2)[0]);
        } catch (NumberFormatException e) {
            return 48000;
        }
    }

    private static String seconds(double s) {
        return String.format(Locale.ROOT, "%.6f", s);
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot) : ".mp4";
    }

    /** Over the video in one rename (a copy-then-rename only where the filesystem can't). */
    private static void replace(File tmp, File video) throws IOException {
        try {
            Files.move(tmp.toPath(), video.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), video.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ---- reading a file's layout --------------------------------------------------------------------------------

    /** What ffmpeg says about a file. */
    static final class Info {
        double duration = -1;
        int video, audio;
        boolean hvc1;
        /** The video track's timescale (tbn), 0 = unknown. */
        long timescale;
        /** Per audio track: "48000 stereo" (sample rate, channel layout) and the like, for making matching silence. */
        final List<String> audioFormats = new ArrayList<String>();
    }

    private static final Pattern DURATION = Pattern.compile("Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)");
    private static final Pattern STREAM = Pattern.compile("^\\s*Stream #0:\\d+.*?: (Video|Audio): (.*)$");
    private static final Pattern TBN = Pattern.compile("(\\d+(?:\\.\\d+)?)(k?) tbn");
    private static final Pattern AUDIO_FORMAT = Pattern.compile("(\\d+) Hz, ([^,]+)");

    /** Streams from {@code ffmpeg -i}; the length from ffprobe when it is there (to the microsecond), else ffmpeg's. */
    static Info probe(String ffmpeg, File f) throws IOException, InterruptedException {
        Info info = new Info();
        Run r = run(Arrays.asList(ffmpeg, "-hide_banner", "-nostdin", "-i", f.getAbsolutePath()));
        for (String line : r.output.split("\\r?\\n")) {
            Matcher m = DURATION.matcher(line);
            if (m.find()) {
                info.duration = Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Double.parseDouble(m.group(3));
            }
            m = STREAM.matcher(line);
            if (!m.find()) {
                continue;
            }
            if (m.group(1).equals("Video")) {
                // the cover art some files carry is a "video" stream too
                if (line.contains("attached pic")) {
                    continue;
                }
                info.video++;
                info.hvc1 |= m.group(2).contains("(hvc1 /");
                Matcher t = TBN.matcher(m.group(2));
                if (info.timescale == 0 && t.find()) {
                    info.timescale = Math.round(Double.parseDouble(t.group(1)) * (t.group(2).isEmpty() ? 1 : 1000));
                }
            } else {
                info.audio++;
                Matcher a = AUDIO_FORMAT.matcher(m.group(2));
                info.audioFormats.add(a.find() ? a.group(1) + " " + a.group(2).trim() : "");
            }
        }
        double exact = ffprobeDuration(ffmpeg, f);
        if (exact > 0) {
            info.duration = exact;
        }
        return info;
    }

    private static double ffprobeDuration(String ffmpeg, File f) {
        try {
            Run r = run(Arrays.asList(ffprobe(ffmpeg), "-v", "error", "-show_entries", "format=duration",
                    "-of", "default=noprint_wrappers=1:nokey=1", f.getAbsolutePath()));
            return r.code == 0 ? Double.parseDouble(r.output.trim()) : -1;
        } catch (Exception e) {
            return -1; // no ffprobe next to this ffmpeg: ffmpeg's length (to 10 ms) does
        }
    }

    /** ffprobe next to the configured ffmpeg (or on the PATH, when ffmpeg is). */
    private static String ffprobe(String ffmpeg) {
        File exe = new File(ffmpeg);
        String name = exe.getName().replace("ffmpeg", "ffprobe");
        return exe.getParent() == null ? name : new File(exe.getParentFile(), name).getPath();
    }

    static final class Run {
        int code;
        String output;
    }

    static Run run(List<String> cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        p.getOutputStream().close();
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        InputStream in = p.getInputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) {
            log.write(b, 0, n);
        }
        Run r = new Run();
        r.code = p.waitFor();
        r.output = log.toString("UTF-8");
        return r;
    }
}
