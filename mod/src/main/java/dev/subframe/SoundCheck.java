package dev.subframe;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * SelfTest's sound check, on the recording it just made: the sound file is there with the four titled tracks, as long
 * as the recording, and (in the auto-record mode, which plays clicks while recording) each click is found on the
 * Minecraft track where it was played (the clock at the tick that played it). Fails when any click lands more than
 * {@link #MAX_MS} off (a 60 fps frame is 16.7 ms). Without PipeWire it says "skipped". Log lines start with "[sound] ok:", "[sound] FAIL:" or "[sound] skipped:".
 */
final class SoundCheck {
    static final double MAX_MS = 10;

    private SoundCheck() {
    }

    static void run(File recording, List<Long> clicks) {
        try {
            File sound = null;
            long deadline = System.currentTimeMillis() + 20000;
            while ((sound = SoundFiles.existing(recording)) == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(200);
            }
            if (sound == null) {
                if (!SubFrameMod.recordSound) {
                    say("skipped", "Record sound is off");
                } else if (!pipeWireThere()) {
                    say("skipped", "no PipeWire on this system");
                } else {
                    say("FAIL", "no sound file next to " + recording.getName());
                }
                return;
            }
            Recording r = Recording.load(recording);
            SoundMux.Info info = SoundMux.probe(SubFrameMod.ffmpegPath, sound);
            boolean tracks = info.audioTitles.equals(Arrays.asList(SoundFiles.TRACKS));
            say(tracks ? "ok" : "FAIL", "the sound file has the tracks " + Arrays.toString(SoundFiles.TRACKS) + " (" + info.audioTitles + ")");
            double len = (r.endTime() - r.startTime()) / 1e9;
            boolean lengthOk = Math.abs(info.duration - len) < 0.005;
            say(lengthOk ? "ok" : "FAIL", String.format(Locale.ROOT, "it is as long as the recording (%.4f s, recording %.4f s)", info.duration, len));
            if (clicks.isEmpty()) {
                return;
            }
            short[] mc = decode(sound, 0);
            List<Double> offsets = new ArrayList<Double>();
            StringBuilder each = new StringBuilder();
            for (long c : clicks) {
                double expect = (c - r.startTime()) / 1e9;
                double at = onset(mc, expect);
                if (Double.isNaN(at)) {
                    each.append(String.format(Locale.ROOT, " [%.3f s: not found]", expect));
                    continue;
                }
                double ms = (at - expect) * 1000;
                offsets.add(ms);
                each.append(String.format(Locale.ROOT, " [%.3f s: %+.1f ms]", expect, ms));
            }
            if (offsets.size() < clicks.size()) {
                say("FAIL", "not every click was heard on the Minecraft track (is the game's sound turned down?):" + each);
                return;
            }
            double worst = 0;
            for (double o : offsets) {
                worst = Math.abs(o) > Math.abs(worst) ? o : worst;
            }
            Collections.sort(offsets);
            double median = offsets.get(offsets.size() / 2);
            boolean ok = Math.abs(worst) <= MAX_MS;
            say(ok ? "ok" : "FAIL", String.format(Locale.ROOT, "the clicks land %+.1f ms from their frames (median), %+.1f ms at worst "
                    + "(at most %.0f ms allowed):%s", median, worst, MAX_MS, each));
        } catch (Throwable t) {
            say("FAIL", "the sound check broke: " + t);
            SubFrameMod.LOG.error("[sound] sound check", t);
        }
    }

    /**
     * Where the click near {@code expect} (seconds) starts: in the stretch from 100 ms before to 300 ms after, the
     * first sample at a third of that stretch's loudest. NaN when nothing is louder than the noise there.
     */
    static double onset(short[] stereo, double expect) {
        int from = Math.max(0, (int) Math.round((expect - 0.1) * SoundClock.RATE));
        int to = Math.min(stereo.length / 2, (int) Math.round((expect + 0.3) * SoundClock.RATE));
        int peak = 0;
        for (int i = from; i < to; i++) {
            peak = Math.max(peak, Math.max(Math.abs(stereo[2 * i]), Math.abs(stereo[2 * i + 1])));
        }
        if (peak < 300) {
            return Double.NaN;
        }
        for (int i = from; i < to; i++) {
            if (Math.max(Math.abs(stereo[2 * i]), Math.abs(stereo[2 * i + 1])) * 3 >= peak) {
                return i / (double) SoundClock.RATE;
            }
        }
        return Double.NaN;
    }

    /** Track t of a sound file as interleaved stereo shorts. */
    static short[] decode(File f, int t) throws Exception {
        Process p = new ProcessBuilder(SubFrameMod.ffmpegPath, "-hide_banner", "-loglevel", "error", "-i", f.getAbsolutePath(),
                "-map", "0:a:" + t, "-f", "s16le", "-c:a", "pcm_s16le", "-ac", "2", "-").start();
        p.getOutputStream().close();
        InputStream in = p.getInputStream();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        int k;
        while ((k = in.read(buf)) > 0) {
            b.write(buf, 0, k);
        }
        p.waitFor();
        byte[] raw = b.toByteArray();
        short[] out = new short[raw.length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (short) ((raw[2 * i] & 0xFF) | (raw[2 * i + 1] << 8));
        }
        return out;
    }

    private static boolean pipeWireThere() {
        try {
            Process p = new ProcessBuilder("pw-record", "--version").redirectErrorStream(true).start();
            SoundSegments.drain(p.getInputStream());
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void say(String result, String what) {
        SubFrameMod.LOG.info("[sound] " + result + ": " + what);
    }
}
