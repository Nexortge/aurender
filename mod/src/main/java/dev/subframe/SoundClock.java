package dev.subframe;

import java.util.ArrayList;
import java.util.List;

/**
 * Where captured sound samples sit on the {@link Recorder}'s clock (nanoseconds since its {@code t0}). The capture
 * feeds it a stamp each time samples arrive: "all samples before {@code n} were there by clock time {@code t}". The
 * sound card's clock runs a little fast or slow against the PC's (tens of ppm, up to ~0.2 s per hour), and samples
 * stop coming when the capture isn't scheduled, so a fixed start time and rate would drift and slip. Instead:
 * <ul>
 *   <li>Each stamp is a latest-possible time for its sample. Over a block of about a second the earliest one (the
 *   read that waited least) becomes an anchor; between anchors the time is interpolated, so drift is followed.</li>
 *   <li>A <b>run</b> is a stretch of samples that came without a break. Samples that keep arriving later than the
 *   run's timing allows (by {@link #GAP_NS}, for {@link #CONFIRM_NS}) mean nothing was delivered for a while: a new
 *   run starts there, and the time between the runs has no samples (it becomes silence in a cut). A single late read
 *   (the reader thread was held up) catches up again and changes nothing.</li>
 * </ul>
 * Thread-safe. Pure: no PipeWire, no files, so it can be checked with made-up stamps.
 */
final class SoundClock {
    static final int RATE = 48000;
    static final double NS_PER_SAMPLE = 1e9 / RATE;
    /** Samples per anchor block: one second. */
    static final long BLOCK = RATE;
    /**
     * Samples later than the run's timing by more than this are suspect... (Smaller steps happen when PipeWire re-times
     * its cycle as streams come and go: those are eased in by the anchors over a block instead.)
     */
    static final long GAP_NS = 8_000_000L;
    /** ...and when they stay late for this long, there was a gap. */
    static final long CONFIRM_NS = 150_000_000L;

    private static final class Run {
        /** First sample of the run; anchors[0] is at it once the first block is done. */
        final long first;
        /** One past the last stamped sample. */
        long end;
        /** Finished anchors {n, t}: per block, the stamp that waited least, as it was. */
        final List<long[]> anchors = new ArrayList<long[]>();
        /** The open block: its first sample, and its best stamp so far (bestT NaN = none yet). */
        long blockN, bestN;
        double bestT = Double.NaN;
        /** ns per sample measured over the finished anchors (nominal until they span ten seconds). */
        double rate = NS_PER_SAMPLE;

        Run(long first) {
            this.first = first;
            this.end = first;
            this.blockN = first;
        }

        /** Anchors including the open block's (provisional) one. */
        int count() {
            return anchors.size() + (Double.isNaN(bestT) ? 0 : 1);
        }

        long n(int i) {
            return i < anchors.size() ? anchors.get(i)[0] : bestN;
        }

        double t(int i) {
            return i < anchors.size() ? anchors.get(i)[1] : bestT;
        }

        /** Time of sample n (inside or near this run). */
        double time(double n) {
            int c = count();
            if (c == 0) {
                return Double.NaN;
            }
            if (c == 1) {
                return t(0) + (n - n(0)) * NS_PER_SAMPLE;
            }
            int lo = 0, hi = c - 1;
            if (n <= n(0)) {
                hi = 1;
            } else if (n >= n(c - 1)) {
                lo = c - 2;
                // past the last anchor: the run's own rate over its whole length (one-block slopes are noisy)
                return t(c - 1) + (n - n(c - 1)) * slope();
            } else {
                while (hi - lo > 1) {
                    int mid = (lo + hi) >>> 1;
                    if (n(mid) <= n) {
                        lo = mid;
                    } else {
                        hi = mid;
                    }
                }
            }
            double dn = n(hi) - n(lo);
            return t(lo) + (n - n(lo)) * (dn > 0 ? (t(hi) - t(lo)) / dn : NS_PER_SAMPLE);
        }

        /** ns per sample across the run (nominal until it spans ten seconds). */
        double slope() {
            int c = count();
            double dn = n(c - 1) - n(0);
            return dn >= 10 * RATE ? (t(c - 1) - t(0)) / dn : NS_PER_SAMPLE;
        }

        /** How early a stamp is, against the others in its block (smaller = waited less), at the run's rate. */
        double lateness(long n, long t) {
            return t - (n - blockN) * rate;
        }
    }

    private final List<Run> runs = new ArrayList<Run>();
    /** Stamps that came late, waiting to be told a gap or a hiccup: {n, t}. */
    private final List<long[]> pending = new ArrayList<long[]>();
    /** The sample count before the first pending stamp: where a gap would start. */
    private long pendingFrom;
    private long samples;
    private int gaps;
    /** The first gaps, for the log: "at 12.3 s: 400.1 ms". */
    private final List<String> gapNotes = new ArrayList<String>();

    /** All samples before {@code n} had arrived by clock time {@code t} (capture latency already taken off). */
    synchronized void stamp(long n, long t) {
        if (n <= samples) {
            return;
        }
        Run r = runs.isEmpty() ? null : runs.get(runs.size() - 1);
        if (r == null) {
            r = new Run(0);
            runs.add(r);
        }
        if (r.count() > 0 && t > r.time(n) + GAP_NS) {
            if (pending.isEmpty()) {
                pendingFrom = samples;
            }
            pending.add(new long[]{n, t});
            samples = n;
            if (t - pending.get(0)[1] >= CONFIRM_NS) {
                // they stayed late: nothing came for a while before the first of them
                gaps++;
                if (gapNotes.size() < 8) {
                    long[] p0 = pending.get(0);
                    gapNotes.add(String.format(java.util.Locale.ROOT, "at sample %d: %.1f ms", pendingFrom,
                            (p0[1] - r.time(p0[0])) / 1e6));
                }
                r.end = pendingFrom;
                Run next = new Run(pendingFrom);
                runs.add(next);
                for (long[] p : pending) {
                    add(next, p[0], p[1]);
                }
                pending.clear();
            }
            return;
        }
        // back on time: the late ones were a held-up read; their samples are this run's
        pending.clear();
        samples = n;
        add(r, n, t);
    }

    private static void add(Run r, long n, long t) {
        while (n - r.blockN >= BLOCK && !Double.isNaN(r.bestT)) {
            long[] last = r.anchors.isEmpty() ? null : r.anchors.get(r.anchors.size() - 1);
            double at = r.bestT;
            if (last != null) {
                // never let time run backwards (or nearly stand still) between anchors
                at = Math.max(at, last[1] + (r.bestN - last[0]) * NS_PER_SAMPLE * 0.5);
            }
            r.anchors.add(new long[]{r.bestN, Math.round(at)});
            long[] a0 = r.anchors.get(0);
            if (r.bestN - a0[0] >= 10 * RATE) {
                r.rate = (at - a0[1]) / (r.bestN - a0[0]);
            }
            r.blockN += BLOCK;
            r.bestT = Double.NaN; // the next block's best stamp, from the stamps in it alone
        }
        if (Double.isNaN(r.bestT) || r.lateness(n, t) < r.lateness(r.bestN, Math.round(r.bestT))) {
            r.bestN = n;
            r.bestT = t;
        }
        r.end = n;
    }

    /** A new run from the next sample on, whatever the timing says (the capture was restarted). */
    synchronized void breakRun() {
        pending.clear();
        Run last = runs.isEmpty() ? null : runs.get(runs.size() - 1);
        if (last != null && last.first == samples) {
            return; // nothing in it yet
        }
        runs.add(new Run(samples));
    }

    /** Samples stamped so far. */
    synchronized long samples() {
        return samples;
    }

    /** Gaps found so far (for the log). */
    synchronized int gaps() {
        return gaps;
    }

    /** Clock time up to which samples are known to be in: the end of the newest run (NaN when there is nothing). */
    synchronized double coveredUntil() {
        for (int i = runs.size() - 1; i >= 0; i--) {
            Run r = runs.get(i);
            if (r.count() > 0 && r.end > r.first) {
                return r.time(r.end);
            }
        }
        return Double.NaN;
    }

    /** Clock time of sample n, or NaN when it is in no run. */
    synchronized double timeOf(long n) {
        for (int i = runs.size() - 1; i >= 0; i--) {
            Run r = runs.get(i);
            if (n >= r.first && n < r.end && r.count() > 0) {
                return r.time(n);
            }
        }
        return Double.NaN;
    }

    /**
     * The newest sample at or before clock time t (for dropping old sound: nothing before it is needed), or -1 when
     * no sample is that old.
     */
    synchronized long sampleAtOrBefore(double t) {
        for (int i = runs.size() - 1; i >= 0; i--) {
            Run r = runs.get(i);
            if (r.count() == 0 || r.end <= r.first) {
                continue;
            }
            if (r.time(r.first) <= t) {
                long n = Math.min(r.end - 1, (long) Math.floor(r.first + (t - r.time(r.first)) / NS_PER_SAMPLE));
                while (n > r.first && r.time(n) > t) {
                    n--;
                }
                return n;
            }
        }
        return -1;
    }

    /**
     * Which sample plays at each clock time, for a cut. Works on a copy of the timing as it is now, so a long cut
     * neither holds the capture up nor sees it change underneath.
     */
    synchronized Cursor cursor() {
        List<Run> copy = new ArrayList<Run>();
        for (Run r : runs) {
            Run c = new Run(r.first);
            c.end = r.end;
            for (long[] a : r.anchors) {
                c.anchors.add(a.clone());
            }
            c.blockN = r.blockN;
            c.bestN = r.bestN;
            c.bestT = r.bestT;
            if (c.count() > 0 && c.end > c.first) {
                copy.add(c);
            }
        }
        return new Cursor(copy);
    }

    static final class Cursor {
        private final List<Run> runs;
        private final double[] start, stop;
        private int run = -1;
        private int piece;

        private Cursor(List<Run> runs) {
            this.runs = runs;
            start = new double[runs.size()];
            stop = new double[runs.size()];
            for (int i = 0; i < runs.size(); i++) {
                start[i] = runs.get(i).time(runs.get(i).first) - NS_PER_SAMPLE / 2;
                stop[i] = runs.get(i).time(runs.get(i).end) - NS_PER_SAMPLE / 2;
            }
        }

        /** The sample captured at clock time t (the nearest one), or -1 when no run covers t. Ask in rising time. */
        long sampleAt(double t) {
            // the newest run that covers t wins (a restarted capture can overlap the old one's tail)
            int found = -1;
            if (run >= 0 && covers(run, t) && (run == runs.size() - 1 || start[run + 1] > t)) {
                found = run;
            } else {
                for (int i = runs.size() - 1; i >= 0; i--) {
                    if (covers(i, t)) {
                        found = i;
                        break;
                    }
                }
            }
            if (found < 0) {
                return -1;
            }
            if (found != run) {
                run = found;
                piece = 0;
            }
            Run r = runs.get(found);
            return Math.max(r.first, Math.min(r.end - 1, Math.round(inverse(r, t))));
        }

        private boolean covers(int i, double t) {
            return t >= start[i] && t < stop[i];
        }

        /** Sample position (fractional) for time t inside run r, by the same pieces {@link Run#time} uses. */
        private double inverse(Run r, double t) {
            int c = r.count();
            if (c == 1) {
                return r.n(0) + (t - r.t(0)) / NS_PER_SAMPLE;
            }
            if (t >= r.t(c - 1)) {
                return r.n(c - 1) + (t - r.t(c - 1)) / r.slope();
            }
            if (t <= r.t(0)) {
                double s = (r.t(1) - r.t(0)) / Math.max(1, r.n(1) - r.n(0));
                return r.n(0) + (t - r.t(0)) / (s > 0 ? s : NS_PER_SAMPLE);
            }
            if (piece >= c - 1 || r.t(piece) > t) {
                piece = 0;
            }
            while (piece < c - 2 && r.t(piece + 1) <= t) {
                piece++;
            }
            double dt = r.t(piece + 1) - r.t(piece);
            return r.n(piece) + (dt > 0 ? (t - r.t(piece)) / dt * (r.n(piece + 1) - r.n(piece)) : 0);
        }
    }

    /** One line for the log: runs, gaps and the measured rate against the PC clock. */
    synchronized String describe() {
        StringBuilder b = new StringBuilder();
        b.append(samples).append(" samples, ").append(runs.size()).append(" run(s), ").append(gaps).append(" gap(s)");
        if (!gapNotes.isEmpty()) {
            b.append(' ').append(gapNotes);
        }
        if (!runs.isEmpty()) {
            Run r = runs.get(0);
            if (r.count() >= 2) {
                b.append(String.format(java.util.Locale.ROOT, ", sound clock %+.1f ppm against the PC's",
                        (NS_PER_SAMPLE / r.slope() - 1) * 1e6));
            }
        }
        return b.toString();
    }
}
