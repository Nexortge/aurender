package dev.subframe;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Cuts a stretch of clock time out of the captured sound, to the sample: output sample j is the captured sample that
 * {@link SoundClock} puts at {@code from + j / RATE}. Times no run covers (gaps, before the capture started) are
 * silence, so the output always has exactly the window's length and its time 0 is {@code from}. Following the clock
 * like this also takes the sound card's drift out: now and then a sample is played twice or skipped (one in
 * 20,000 at 50 ppm), which can't be heard.
 */
final class SoundCut {
    private SoundCut() {
    }

    /** Stored samples, read in rising order. */
    interface Samples {
        /**
         * Copies sample n's frame (one short per channel) into {@code frame}. False when it isn't stored (any more).
         * n never goes down between calls (it can stay the same).
         */
        boolean read(long n, short[] frame) throws IOException;
    }

    /** What a cut did, for the log and the checks. */
    static final class Result {
        long frames, silent, missing;

        @Override
        public String toString() {
            return frames + " samples (" + String.format(java.util.Locale.ROOT, "%.3f", frames / (double) SoundClock.RATE) + " s), "
                    + silent + " with nothing captured, " + missing + " no longer stored";
        }
    }

    /** Samples a window of clock time [from, to) holds. */
    static long length(long fromNs, long toNs) {
        return Math.max(0, Math.round((toNs - fromNs) / SoundClock.NS_PER_SAMPLE));
    }

    /** Writes the window as interleaved little-endian 16-bit frames of {@code channels} channels. */
    static Result write(SoundClock.Cursor clock, Samples src, long fromNs, long toNs, int channels, OutputStream out)
            throws IOException {
        Result r = new Result();
        long total = length(fromNs, toNs);
        short[] frame = new short[channels];
        byte[] buf = new byte[channels * 2 * 4096];
        int at = 0;
        long lastN = -1;
        boolean lastOk = false;
        for (long j = 0; j < total; j++) {
            long n = clock.sampleAt(fromNs + j * SoundClock.NS_PER_SAMPLE);
            boolean ok;
            if (n < 0) {
                ok = false;
                r.silent++;
            } else if (n == lastN) {
                ok = lastOk; // the same sample again (drift): frame still holds it
            } else {
                ok = src.read(n, frame);
                if (!ok) {
                    r.missing++;
                }
                lastN = n;
                lastOk = ok;
            }
            for (int c = 0; c < channels; c++) {
                short v = ok ? frame[c] : 0;
                buf[at++] = (byte) v;
                buf[at++] = (byte) (v >> 8);
            }
            if (at == buf.length) {
                out.write(buf, 0, at);
                at = 0;
            }
        }
        out.write(buf, 0, at);
        r.frames = total;
        return r;
    }
}
