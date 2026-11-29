package dev.aurender;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A recording's or replay's sound file, next to it in the same files folder: {@code <name>.sound.mkv}
 * (rec-20261129-105652.sound.mkv). Matroska with four lossless FLAC tracks, titled {@link #TRACKS}, each 48 kHz
 * stereo; its time 0 is the recording's first frame and it lasts to its last. The lists go by .aur, so it never shows
 * up there on its own; rename and delete take it along. (The OBS files of step 3b, {@code .obs.mp4} and
 * {@code .sfr.obs}, are no longer read; they stay where they are.)
 */
final class SoundFiles {
    /** Track titles, in track order; the capture records them as channel pairs AUX0/1, AUX2/3, ... */
    static final String[] TRACKS = {"Minecraft", "Discord", "Mic", "Desktop"};
    static final int CHANNELS = TRACKS.length * 2;

    private SoundFiles() {
    }

    /** Where the sound file of {@code recording} goes. */
    static File of(File recording) {
        return new File(recording.getParentFile(), Library.baseName(recording) + ".sound.mkv");
    }

    /** The sound file when it is there, else null. */
    static File existing(File recording) {
        File f = of(recording);
        return f.isFile() ? f : null;
    }

    /** The recording was renamed from {@code from} to {@code to} (already done): its sound file goes along. */
    static void renamed(File from, File to) {
        File s = existing(from);
        // a sound file already under the new name belongs to no recording (the rename refuses taken names)
        if (s != null && of(to).isFile() && !of(to).equals(s)) {
            of(to).delete();
        }
        if (s != null && !s.renameTo(of(to))) {
            AurenderMod.LOG.warn("Could not rename the sound file " + s);
        }
    }

    /** The recording was deleted: its sound file goes too. */
    static void deleted(File recording) {
        File s = existing(recording);
        if (s != null && !s.delete()) {
            AurenderMod.LOG.warn("Could not delete " + s);
        }
    }

    /**
     * Cuts [from, to) of clock time into {@code out}: the four tracks (from the capture's eight channels) as FLAC in
     * Matroska. Written to a temporary file next to it first, so {@code out} only ever appears complete.
     */
    static SoundCut.Result write(SoundClock.Cursor clock, SoundCut.Samples src, long from, long to, File out, String ffmpeg)
            throws IOException, InterruptedException {
        File tmp = new File(out.getParentFile(), "." + out.getName() + ".tmp");
        tmp.delete();
        StringBuilder graph = new StringBuilder("[0:a]asplit=" + TRACKS.length);
        for (int i = 0; i < TRACKS.length; i++) {
            graph.append("[s").append(i).append(']');
        }
        for (int i = 0; i < TRACKS.length; i++) {
            // a pure channel pick: pan copies the samples unchanged
            graph.append(";[s").append(i).append("]pan=stereo|c0=c").append(2 * i).append("|c1=c").append(2 * i + 1)
                    .append("[t").append(i).append(']');
        }
        List<String> cmd = new ArrayList<String>(Arrays.asList(ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                "-f", "s16le", "-ar", Integer.toString(SoundClock.RATE), "-ac", Integer.toString(CHANNELS), "-i", "-",
                "-filter_complex", graph.toString()));
        for (int i = 0; i < TRACKS.length; i++) {
            cmd.addAll(Arrays.asList("-map", "[t" + i + "]"));
        }
        cmd.addAll(Arrays.asList("-c:a", "flac"));
        for (int i = 0; i < TRACKS.length; i++) {
            cmd.addAll(Arrays.asList("-metadata:s:a:" + i, "title=" + TRACKS[i]));
        }
        cmd.addAll(Arrays.asList("-f", "matroska", tmp.getAbsolutePath()));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        final StringBuilder log = new StringBuilder();
        final java.io.InputStream err = p.getInputStream();
        Thread drain = new Thread(() -> {
            try {
                log.append(SoundSegments.drain(err));
            } catch (IOException ignored) {
                // ffmpeg went away; its exit code says how it went
            }
        }, "Aurender-Sound-Log");
        drain.setDaemon(true);
        drain.start();
        SoundCut.Result r;
        try (OutputStream o = new BufferedOutputStream(p.getOutputStream(), 1 << 16)) {
            r = SoundCut.write(clock, src, from, to, CHANNELS, o);
        } catch (IOException e) {
            p.destroy();
            drain.join(2000);
            tmp.delete();
            throw new IOException("ffmpeg stopped taking the sound: " + log.toString().trim(), e);
        }
        int code = p.waitFor();
        drain.join(2000);
        if (code != 0 || !tmp.isFile() || tmp.length() == 0) {
            tmp.delete();
            throw new IOException("ffmpeg could not write the sound file (code " + code + "): " + log.toString().trim());
        }
        Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return r;
    }
}
