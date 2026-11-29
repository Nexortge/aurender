package dev.subframe;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * The captured sound on disk while recording: interleaved 16-bit frames in segment files of {@code segmentFrames}
 * each ({@code <dir>/<prefix>-<n>.tmp}). The segment being written is raw; once full it is packed into FLAC
 * (lossless, by ffmpeg, in the background), so the disk holds about FLAC's size, not raw PCM's. Old segments go when
 * nothing needs them: {@link #dropBefore} for the replay buffer and recordings, held back by {@link #pin} while a save
 * reads them. Sample numbers count from the first frame ever appended.
 */
final class SoundSegments {
    private final File dir;
    private final String prefix;
    private final int channels;
    private final long segmentFrames;
    private final String ffmpeg;
    private final ExecutorService packer;

    private static final class Segment {
        final long first;
        final File raw, flac;
        /** Frames on disk in it (grows while it is the one being written). */
        volatile long frames;
        /** Packed: read {@link #flac}, the raw file is gone. */
        volatile boolean packed;

        Segment(long first, File raw, File flac) {
            this.first = first;
            this.raw = raw;
            this.flac = flac;
        }
    }

    /** Guarded by itself; oldest first. */
    private final List<Segment> segments = new ArrayList<Segment>();
    /** Pins: the earliest sample each open one still needs. Guarded by {@link #segments}. */
    private final List<long[]> pins = new ArrayList<long[]>();
    private long dropWanted = 0;
    private int nextIndex;
    private FileOutputStream out;
    private Segment writing;
    private final byte[] partial;
    private int partialLen;
    private long appended;
    private volatile IOException failure;
    private boolean closed;

    SoundSegments(File dir, String prefix, int channels, long segmentFrames, String ffmpeg) {
        this.dir = dir;
        this.prefix = prefix;
        this.channels = channels;
        this.segmentFrames = segmentFrames;
        this.ffmpeg = ffmpeg;
        this.partial = new byte[channels * 2];
        this.packer = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Aurender-Sound-Pack");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
    }

    private int frameBytes() {
        return channels * 2;
    }

    /** Frames appended so far. */
    long frames() {
        return appended;
    }

    IOException failure() {
        return failure;
    }

    /** Appends raw bytes (any amount; a frame split across calls is put back together). One writer thread. */
    void append(byte[] b, int off, int len) {
        if (failure != null || closed) {
            return;
        }
        try {
            int fb = frameBytes();
            while (len > 0) {
                if (partialLen > 0 || len < fb) {
                    int take = Math.min(fb - partialLen, len);
                    System.arraycopy(b, off, partial, partialLen, take);
                    partialLen += take;
                    off += take;
                    len -= take;
                    if (partialLen == fb) {
                        writeFrames(partial, 0, 1);
                        partialLen = 0;
                    }
                    continue;
                }
                int whole = len / fb;
                writeFrames(b, off, whole);
                off += whole * fb;
                len -= whole * fb;
            }
        } catch (IOException e) {
            failure = e;
            SubFrameMod.LOG.error("[sound] could not write the sound to disk; the rest of this session has no sound", e);
        }
    }

    private void writeFrames(byte[] b, int off, long count) throws IOException {
        while (count > 0) {
            if (writing == null) {
                open();
            }
            long room = segmentFrames - writing.frames;
            int n = (int) Math.min(room, count);
            out.write(b, off, n * frameBytes());
            off += n * frameBytes();
            count -= n;
            writing.frames += n;
            appended += n;
            if (writing.frames == segmentFrames) {
                finishSegment();
            }
        }
    }

    private void open() throws IOException {
        int i = nextIndex++;
        Segment s = new Segment(appended, new File(dir, prefix + "-" + i + ".tmp"), new File(dir, prefix + "-" + i + ".flac.tmp"));
        out = new FileOutputStream(s.raw);
        s.raw.deleteOnExit();
        s.flac.deleteOnExit();
        synchronized (segments) {
            segments.add(s);
        }
        writing = s;
    }

    private void finishSegment() throws IOException {
        out.close();
        out = null;
        final Segment s = writing;
        writing = null;
        packer.execute(() -> pack(s));
        applyDrop();
    }

    /** Raw to FLAC; on any trouble the raw file simply stays (it reads the same). */
    private void pack(Segment s) {
        synchronized (segments) {
            if (!segments.contains(s)) {
                return; // already dropped
            }
        }
        File tmp = new File(s.flac.getPath() + ".part");
        try {
            List<String> cmd = new ArrayList<String>(Arrays.asList(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                    "-f", "s16le", "-ar", Integer.toString(SoundClock.RATE), "-ac", Integer.toString(channels), "-i", s.raw.getAbsolutePath(),
                    "-c:a", "flac", "-f", "flac", tmp.getAbsolutePath()));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String log = drain(p.getInputStream());
            int code = p.waitFor();
            if (code != 0 || !tmp.isFile()) {
                SubFrameMod.LOG.warn("[sound] could not pack " + s.raw.getName() + " (ffmpeg " + code + "): " + log.trim() + "; it stays raw");
                tmp.delete();
                return;
            }
            synchronized (segments) {
                if (!segments.contains(s) || !tmp.renameTo(s.flac)) {
                    tmp.delete();
                    return;
                }
                s.packed = true;
            }
            // a reader that opened the raw file keeps reading it (Linux deletes it once it is closed)
            s.raw.delete();
        } catch (Exception e) {
            tmp.delete();
            SubFrameMod.LOG.warn("[sound] could not pack " + s.raw.getName() + ": " + e + "; it stays raw");
        }
    }

    /** Samples before n are no longer wanted (whole segments go, unless a pin still needs them). */
    void dropBefore(long n) {
        synchronized (segments) {
            dropWanted = Math.max(dropWanted, n);
        }
        applyDrop();
    }

    private void applyDrop() {
        List<Segment> gone = new ArrayList<Segment>();
        synchronized (segments) {
            long keep = dropWanted;
            for (long[] p : pins) {
                keep = Math.min(keep, p[0]);
            }
            while (!segments.isEmpty()) {
                Segment s = segments.get(0);
                if (s == writing || s.first + s.frames > keep || s.frames < segmentFrames) {
                    break;
                }
                segments.remove(0);
                gone.add(s);
            }
        }
        for (Segment s : gone) {
            s.raw.delete();
            s.flac.delete();
        }
    }

    /** Keeps the samples from {@code n} on until the pin is closed. */
    AutoCloseable pin(long n) {
        final long[] p = {Math.max(0, n)};
        synchronized (segments) {
            pins.add(p);
        }
        return () -> {
            synchronized (segments) {
                pins.remove(p);
            }
            applyDrop();
        };
    }

    /** Stops writing (the open segment stays raw). Files stay until {@link #deleteAll}. */
    void close() {
        closed = true;
        try {
            if (out != null) {
                out.close();
            }
        } catch (IOException ignored) {
            // nothing more is written to it
        }
        out = null;
        writing = null;
        packer.shutdown();
    }

    /** Deletes every segment file (once nothing reads them). */
    void deleteAll() {
        try {
            packer.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (segments) {
            for (Segment s : segments) {
                s.raw.delete();
                s.flac.delete();
            }
            segments.clear();
        }
    }

    /** Reads stored frames in rising order (see {@link SoundCut.Samples}). Close it when done. */
    Reader reader() {
        return new Reader();
    }

    final class Reader implements SoundCut.Samples, AutoCloseable {
        private Segment seg;
        private DataInputStream in;
        private Process decoder;
        /** The next sample {@link #in} gives. */
        private long pos;
        private final byte[] one = new byte[frameBytes()];

        public boolean read(long n, short[] frame) throws IOException {
            if (seg == null || n < seg.first || n >= seg.first + seg.frames || n < pos) {
                if (!openAt(n)) {
                    return false;
                }
            }
            if (n >= seg.first + seg.frames) {
                return false; // not on disk yet
            }
            try {
                skipTo(n);
                in.readFully(one);
                pos++;
            } catch (EOFException e) {
                close();
                return false;
            }
            for (int c = 0; c < channels; c++) {
                frame[c] = (short) ((one[2 * c] & 0xFF) | (one[2 * c + 1] << 8));
            }
            return true;
        }

        private void skipTo(long n) throws IOException {
            long skip = (n - pos) * frameBytes();
            while (skip > 0) {
                long s = in.skip(skip);
                if (s <= 0) {
                    in.readFully(new byte[(int) Math.min(skip, 1 << 16)]);
                    s = Math.min(skip, 1 << 16);
                }
                skip -= s;
            }
            pos = n;
        }

        private boolean openAt(long n) throws IOException {
            close();
            Segment found = null;
            boolean packed;
            synchronized (segments) {
                for (Segment s : segments) {
                    if (n >= s.first && n < s.first + Math.max(s.frames, 1)) {
                        found = s;
                        break;
                    }
                }
                if (found == null) {
                    return false;
                }
                packed = found.packed;
                if (!packed) {
                    // opened under the lock: the packer deletes the raw file only after marking it packed
                    in = new DataInputStream(new BufferedInputStream(new java.io.FileInputStream(found.raw), 1 << 16));
                }
            }
            if (packed) {
                // the FLAC file stays while a pin (this cut's) covers it; quiet: closing a reader early ends the
                // decoder with a broken pipe, which is no error
                List<String> cmd = Arrays.asList(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "quiet",
                        "-i", found.flac.getAbsolutePath(), "-f", "s16le", "-c:a", "pcm_s16le", "-");
                decoder = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                decoder.getOutputStream().close();
                in = new DataInputStream(new BufferedInputStream(decoder.getInputStream(), 1 << 16));
            }
            seg = found;
            pos = found.first;
            return true;
        }

        public void close() {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                    // done with it
                }
            }
            if (decoder != null) {
                decoder.destroy();
            }
            in = null;
            decoder = null;
            seg = null;
        }
    }

    static String drain(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
        }
        return b.toString("UTF-8");
    }
}
