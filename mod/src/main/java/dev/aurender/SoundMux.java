package dev.aurender;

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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Puts a recording's sound file ({@link SoundFiles}) into a finished render, lined up with the picture: the tracks
 * (Minecraft, Discord, Mic, Desktop) the audio settings ({@link AudioMix}) choose, each at its volume, as separate
 * titled tracks or mixed into one. The sound file's time 0 is the recording's first frame, so the only
 * timing is where the render starts in the recording (and its speed). The video stream is copied untouched; the
 * sound is cut and padded with silence to exactly the video's length and encoded as AAC. The video is replaced in one
 * rename, and only when the new file checks out: any problem leaves the silent video as it was.
 */
final class SoundMux {
    private SoundMux() {
    }

    /** AAC bitrate per track. */
    private static final String AUDIO_BITRATE = "320k";
    /** Sound being added right now (SelfTest waits for it). */
    static final AtomicInteger RUNNING = new AtomicInteger();

    /**
     * After a render: adds the sound to {@code video} when {@code recording} has a sound file. {@code startSeconds}
     * is where the render starts in the recording, {@code speed} the recorded seconds each video second covers (0.5
     * for half-speed slow motion), {@code audio} the tracks, volumes and mix to use. With {@code wait} it runs here and
     * returns when done (render jobs join the clips next); otherwise on its own thread.
     */
    static void afterRender(final File video, final File recording, final double startSeconds, final double speed,
                            final AudioMix audio, boolean wait) {
        final File sound = SoundFiles.existing(recording);
        if (sound == null) {
            return; // no sound: the render stays exactly as it was
        }
        RUNNING.incrementAndGet();
        Runnable r = new Runnable() {
            public void run() {
                try {
                    String result = add(AurenderMod.ffmpegPath, video, sound, startSeconds, speed, audio);
                    AurenderMod.LOG.info("[audio] " + video.getName() + ": " + result);
                } catch (Throwable t) {
                    AurenderMod.LOG.error("[audio] could not add the sound to " + video.getName() + "; the video stays silent", t);
                } finally {
                    RUNNING.decrementAndGet();
                }
            }
        };
        if (wait) {
            r.run();
        } else {
            Thread t = new Thread(r, "Aurender-Audio");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Does the work of {@link #afterRender}; returns what happened, for the log. */
    static String add(String ffmpeg, File video, File sound, double startSeconds, double speed, AudioMix audio)
            throws IOException, InterruptedException {
        if (!video.isFile() || video.length() == 0) {
            return "no video to add the sound to";
        }
        Info o = probe(ffmpeg, sound);
        if (o.audio == 0) {
            return sound.getName() + " has no tracks";
        }
        int want = audio.titlesOut(o.audioTitles).size();
        if (want == 0) {
            return "no sound track is chosen (" + audio + "); the video stays silent";
        }
        Info v = probe(ffmpeg, video);
        if (v.duration <= 0) {
            return "could not read the video's length";
        }
        if (v.audio > 0) {
            return "the video already has sound";
        }
        double offset = Math.max(0, startSeconds); // seconds into the sound file where the video starts
        String plan = String.format(Locale.ROOT, "%s (%.3f s, %d track(s) %s); video %.3f s from %.3f s in the recording, speed %.3f; %s",
                sound.getName(), o.duration, o.audio, o.audioTitles, v.duration, offset, speed, audio);
        AurenderMod.LOG.info("[audio] " + plan);
        if (offset >= o.duration) {
            return "the sound file does not cover this part of the recording (" + plan + ")";
        }

        File tmp = new File(video.getParentFile(), "." + video.getName() + ".audio" + extension(video.getName()));
        tmp.delete();
        tmp.deleteOnExit();
        List<String> cmd = command(ffmpeg, video, sound, tmp, v, o, offset, speed, audio);
        Run run = run(cmd);
        if (run.code != 0 || !tmp.isFile() || tmp.length() == 0) {
            tmp.delete();
            return "ffmpeg failed (code " + run.code + "): " + run.output.trim() + "; the video stays silent. Command: " + cmd;
        }
        Info out = probe(ffmpeg, tmp);
        if (out.audio != want || Math.abs(out.duration - v.duration) > 0.1 || out.video != v.video) {
            tmp.delete();
            return String.format(Locale.ROOT, "the new file did not check out (%d video, %d audio, %.3f s; wanted %d, %d, %.3f s); the video stays silent",
                    out.video, out.audio, out.duration, v.video, want, v.duration);
        }
        replace(tmp, video);
        return "added " + out.audio + " sound track(s) " + out.audioTitles;
    }

    /**
     * ffmpeg: the video (copied), then the sound file from the offset, each track brought to the video's timeline:
     * sped up or slowed down with the video (see tempo), padded with silence at the end and cut to the video's length.
     * Only the tracks {@code audio} chooses, each at its volume; mixed, they are added up (not averaged, so each keeps
     * its volume) into one track.
     */
    static List<String> command(String ffmpeg, File video, File sound, File out, Info v, Info o, double offset, double speed,
                                AudioMix audio) {
        List<String> cmd = new ArrayList<String>(Arrays.asList(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                "-i", video.getAbsolutePath()));
        if (offset > 0) {
            cmd.addAll(Arrays.asList("-ss", seconds(offset)));
        }
        cmd.addAll(Arrays.asList("-i", sound.getAbsolutePath()));
        StringBuilder graph = new StringBuilder();
        String len = seconds(v.duration);
        List<Integer> chosen = audio.chosen(o.audioTitles);
        for (int i : chosen) {
            if (graph.length() > 0) {
                graph.append(';');
            }
            graph.append("[1:a:").append(i).append("]aresample=async=1:first_pts=0");
            graph.append(tempo(speed, rate(o.audioFormats.get(i))));
            graph.append(volume(audio.volumeOf(o.audioTitles.get(i), i)));
            graph.append(",asetpts=N/SR/TB,apad=whole_dur=").append(len).append(",atrim=duration=").append(len);
            graph.append("[a").append(i).append(']');
        }
        List<String> maps = new ArrayList<String>();
        if (audio.mix() && chosen.size() > 1) {
            graph.append(';');
            for (int i : chosen) {
                graph.append("[a").append(i).append(']');
            }
            graph.append("amix=inputs=").append(chosen.size()).append(":normalize=0[mix]");
            maps.add("[mix]");
        } else {
            for (int i : chosen) {
                maps.add("[a" + i + "]");
            }
        }
        cmd.addAll(Arrays.asList("-filter_complex", graph.toString(), "-map", "0:v"));
        for (String m : maps) {
            cmd.addAll(Arrays.asList("-map", m));
        }
        titles(cmd, audio.titlesOut(o.audioTitles));
        output(cmd, v, out);
        return cmd;
    }

    /** Each track's title, as the stream title and (for mp4) the handler name players show. */
    private static void titles(List<String> cmd, List<String> titles) {
        for (int i = 0; i < titles.size(); i++) {
            String t = titles.get(i);
            if (t != null && !t.isEmpty()) {
                cmd.addAll(Arrays.asList("-metadata:s:a:" + i, "title=" + t, "-metadata:s:a:" + i, "handler_name=" + t));
            }
        }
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
     * Gives a silent video silent tracks shaped like {@code formats} ("48000 stereo" each, from {@link Info}) and
     * titled {@code titles}, so it can be joined with clips that have sound. False (and the video as it was) when that
     * failed.
     */
    static boolean addSilence(String ffmpeg, File video, List<String> formats, List<String> titles) {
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
            titles(cmd, titles);
            output(cmd, v, tmp);
            Run r = run(cmd);
            Info out = r.code == 0 && tmp.isFile() ? probe(ffmpeg, tmp) : null;
            if (out == null || out.audio != formats.size() || out.video != v.video) {
                AurenderMod.LOG.warn("[audio] could not give " + video.getName() + " silent tracks (code " + r.code + "): " + r.output.trim());
                tmp.delete();
                return false;
            }
            replace(tmp, video);
            return true;
        } catch (Exception e) {
            AurenderMod.LOG.warn("[audio] could not give " + video.getName() + " silent tracks: " + e);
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

    /** A track's volume (in %) as a filter: ",volume=0.500000"; empty at 100 %, so the default sound is untouched. */
    static String volume(double percent) {
        return percent == 100 ? "" : String.format(Locale.ROOT, ",volume=%.6f", percent / 100);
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
        /** Per audio track: its title ("" when it has none). */
        final List<String> audioTitles = new ArrayList<String>();
    }

    private static final Pattern DURATION = Pattern.compile("Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)");
    private static final Pattern STREAM = Pattern.compile("^\\s*Stream #0:\\d+.*?: (Video|Audio): (.*)$");
    private static final Pattern TBN = Pattern.compile("(\\d+(?:\\.\\d+)?)(k?) tbn");
    private static final Pattern AUDIO_FORMAT = Pattern.compile("(\\d+) Hz, ([^,]+)");
    private static final Pattern TITLE = Pattern.compile("^\\s+(?:title|handler_name)\\s*:\\s*(.*)$");

    /** Streams from {@code ffmpeg -i}; the length from ffprobe when it is there (to the microsecond), else ffmpeg's. */
    static Info probe(String ffmpeg, File f) throws IOException, InterruptedException {
        Info info = new Info();
        Run r = run(Arrays.asList(ffmpeg, "-hide_banner", "-nostdin", "-i", f.getAbsolutePath()));
        boolean inAudio = false;
        for (String line : r.output.split("\\r?\\n")) {
            Matcher tm = TITLE.matcher(line);
            if (inAudio && tm.find()) {
                int last = info.audioTitles.size() - 1;
                if (info.audioTitles.get(last).isEmpty() || line.contains("title")) {
                    info.audioTitles.set(last, tm.group(1).trim());
                }
                continue;
            }
            Matcher m = DURATION.matcher(line);
            if (m.find()) {
                info.duration = Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Double.parseDouble(m.group(3));
            }
            m = STREAM.matcher(line);
            if (!m.find()) {
                if (line.matches("^\\s*Stream #.*") || line.matches("^\\S.*")) {
                    inAudio = false;
                }
                continue;
            }
            inAudio = m.group(1).equals("Audio");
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
                info.audioTitles.add("");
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
