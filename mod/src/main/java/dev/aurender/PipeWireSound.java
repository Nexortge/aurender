package dev.aurender;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link SoundCapture} through PipeWire, with the tools every PipeWire system has (nothing to install):
 * <ul>
 *   <li>{@code pw-record} makes one recorder node with eight inputs (AUX0..AUX7, two per track) that is linked to
 *   nothing by itself ({@code --target 0}), and writes what it gets to us raw.</li>
 *   <li>{@code pw-dump --monitor} tells what is in the graph ({@link PipeWireGraph}), and {@code pw-link} links each
 *   program's playback ports to its track's inputs as programs come and go. These are extra links next to the
 *   program's own: its sound still goes where it went, nothing is moved, and no device is added.</li>
 * </ul>
 * Each read is stamped with the clock ({@link SoundClock}), minus the capture latency PipeWire gives for the
 * recorder's input (its quantum part: one cycle); the samples go to {@link SoundSegments}. A track with nothing linked records silence
 * (the node always runs), so all four always cover the same time.
 */
final class PipeWireSound implements SoundCapture {
    private static final long SEGMENT_FRAMES = 10L * SoundClock.RATE;
    private static final int FRAME_BYTES = SoundFiles.CHANNELS * 2;
    private static final int MAX_RESTARTS = 5;
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final Set<Process> LIVE = Collections.synchronizedSet(new HashSet<Process>());
    private static final AtomicBoolean HOOKED = new AtomicBoolean();

    private final long t0;
    private final Problems problems;
    private final SoundClock clock = new SoundClock();
    private final SoundSegments segments;
    private final PipeWireGraph graph = new PipeWireGraph();
    private final long pid = pid();
    private final LinkedBlockingQueue<byte[]> queue = new LinkedBlockingQueue<byte[]>();
    private static final byte[] END = new byte[0];
    private final ScheduledExecutorService linker;
    private final AtomicBoolean relinkQueued = new AtomicBoolean();
    private final long startedNs = System.nanoTime();

    private volatile Process recorder, dumper;
    private volatile String nodeName;
    /** The recorder's node id in the graph, -1 until it shows up. */
    private volatile int recNode = -1;
    private volatile boolean stopping;
    private boolean stopRequested;
    private volatile boolean everGotSound;
    private int restarts, dumperRestarts;
    /** Guarded by this. */
    private int openWindows;
    private boolean finished;
    private Thread writer;

    // reader thread only
    private long frames;
    private final int[] readSizes = new int[31];
    private int reads;

    // linker thread only
    private final Map<String, Long> requested = new HashMap<String, Long>();
    private final Set<String> said = new HashSet<String>();

    private PipeWireSound(long t0, File dir, String prefix, Problems problems) {
        this.t0 = t0;
        this.problems = problems;
        this.segments = new SoundSegments(dir, prefix, SoundFiles.CHANNELS, SEGMENT_FRAMES, AurenderMod.ffmpegPath);
        ScheduledThreadPoolExecutor l = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "Aurender-Sound-Links");
            t.setDaemon(true);
            return t;
        });
        this.linker = l;
    }

    static SoundCapture start(long t0, File dir, String prefix, Problems problems) {
        hookShutdown();
        PipeWireSound s = new PipeWireSound(t0, dir, prefix, problems);
        try {
            s.startDumper();
            s.startRecorder();
        } catch (IOException e) {
            s.problem("PipeWire's tools (pw-record, pw-dump) could not be started: " + e.getMessage());
            s.kill();
            return NONE;
        }
        s.writer = new Thread(s::writeLoop, "Aurender-Sound-Write");
        s.writer.setDaemon(true);
        s.writer.start();
        s.linker.scheduleWithFixedDelay(s::relink, 200, 1000, TimeUnit.MILLISECONDS);
        s.linker.schedule(s::checkStarted, 5, TimeUnit.SECONDS);
        AurenderMod.LOG.info("[sound] recording sound through PipeWire (" + s.nodeName + ")");
        return s;
    }

    // ---- processes ----------------------------------------------------------------------------------------------

    private void startRecorder() throws IOException {
        nodeName = "aurender-" + pid + "-" + SEQ.incrementAndGet();
        StringBuilder map = new StringBuilder();
        for (int i = 0; i < SoundFiles.CHANNELS; i++) {
            map.append(i == 0 ? "" : ",").append("AUX").append(i);
        }
        List<String> cmd = Arrays.asList("pw-record", "--raw", "--target", "0", "--rate", Integer.toString(SoundClock.RATE),
                "--channels", Integer.toString(SoundFiles.CHANNELS), "--channel-map", map.toString(), "--format", "s16",
                "-P", "{ node.name = \"" + nodeName + "\", node.description = \"Aurender\", application.name = \"Aurender\","
                        + " node.always-process = true, node.dont-reconnect = true }", "-");
        final Process p = new ProcessBuilder(cmd).start();
        LIVE.add(p);
        recorder = p;
        p.getOutputStream().close();
        logLines(p.getErrorStream(), "pw-record");
        Thread t = new Thread(() -> readLoop(p), "Aurender-Sound-Read");
        t.setDaemon(true);
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    private void startDumper() throws IOException {
        final Process p = new ProcessBuilder("pw-dump", "--monitor", "--no-colors").start();
        LIVE.add(p);
        dumper = p;
        p.getOutputStream().close();
        logLines(p.getErrorStream(), "pw-dump");
        Thread t = new Thread(() -> {
            try {
                graph.follow(p.getInputStream(), this::queueRelink);
            } catch (Throwable e) {
                AurenderMod.LOG.warn("[sound] reading pw-dump failed: " + e);
            }
            LIVE.remove(p);
            p.destroy();
            if (!stopping) {
                if (dumperRestarts++ < MAX_RESTARTS) {
                    AurenderMod.LOG.warn("[sound] pw-dump ended; starting it again");
                    sleep(1000);
                    try {
                        synchronized (this) { // with kill(): a stop either sees this one or stops it from starting
                            if (!stopping) {
                                startDumper();
                            }
                        }
                    } catch (IOException e) {
                        problem("PipeWire's pw-dump could not be started again: " + e.getMessage());
                    }
                } else {
                    problem("PipeWire's pw-dump keeps stopping, so new programs aren't recorded any more");
                }
            }
        }, "Aurender-Sound-Graph");
        t.setDaemon(true);
        t.start();
    }

    /** Reads the recorder's output: whole frames are stamped and handed to the writer. */
    private void readLoop(Process p) {
        byte[] buf = new byte[1 << 16];
        int carry = 0;
        try {
            InputStream in = p.getInputStream();
            int k;
            while ((k = in.read(buf, carry, buf.length - carry)) > 0) {
                long now = System.nanoTime();
                int have = carry + k;
                int whole = have / FRAME_BYTES * FRAME_BYTES;
                if (whole > 0) {
                    int n = whole / FRAME_BYTES;
                    frames += n;
                    readSizes[reads++ % readSizes.length] = n;
                    clock.stamp(frames, Math.round(now - t0 - latencyNs()));
                    queue.add(Arrays.copyOf(buf, whole));
                    everGotSound = true;
                }
                carry = have - whole;
                System.arraycopy(buf, whole, buf, 0, carry);
            }
        } catch (IOException e) {
            if (!stopping) {
                AurenderMod.LOG.warn("[sound] reading pw-record failed: " + e);
            }
        }
        LIVE.remove(p);
        p.destroy();
        if (stopping) {
            return;
        }
        // it stopped by itself: start a new one (its samples start a new run on the clock)
        clock.breakRun();
        if (restarts++ < MAX_RESTARTS) {
            AurenderMod.LOG.warn("[sound] pw-record ended (" + exitCode(p) + "); starting it again");
            sleep(1000);
            try {
                synchronized (this) { // with kill(): a stop either sees this one or stops it from starting
                    if (!stopping) {
                        startRecorder();
                    }
                }
            } catch (IOException e) {
                problem("PipeWire's pw-record could not be started again: " + e.getMessage());
            }
        } else {
            problem("PipeWire's pw-record keeps stopping (" + exitCode(p) + ")");
        }
    }

    /** The capture latency for the newest read: PipeWire's figure for the recorder's input, a quantum by default. */
    private double latencyNs() {
        int n = Math.min(reads, readSizes.length);
        int[] s = Arrays.copyOf(readSizes, n);
        Arrays.sort(s);
        int quantum = n == 0 ? 1024 : s[n / 2];
        int node = recNode;
        return node < 0 ? quantum * SoundClock.NS_PER_SAMPLE : graph.inputLatencyNs(node, quantum, quantum * SoundClock.NS_PER_SAMPLE);
    }

    private void writeLoop() {
        try {
            while (true) {
                byte[] b = queue.take();
                if (b == END) {
                    return;
                }
                segments.append(b, 0, b.length);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void checkStarted() {
        if (!stopping && !everGotSound) {
            problem("PipeWire didn't start Aurender's recorder (no sound came in 5 s)");
        }
    }

    // ---- links --------------------------------------------------------------------------------------------------

    private void queueRelink() {
        if (relinkQueued.compareAndSet(false, true)) {
            try {
                linker.execute(this::relink);
            } catch (java.util.concurrent.RejectedExecutionException stopped) {
                relinkQueued.set(false);
            }
        }
    }

    /** Makes the recorder's links match the plan: new streams linked, links it shouldn't have (mic off) removed. */
    private void relink() {
        relinkQueued.set(false);
        if (stopping) {
            return;
        }
        try {
            String name = nodeName;
            int rec = name == null ? -1 : graph.nodeNamed(name);
            recNode = rec;
            if (rec < 0) {
                return;
            }
            List<PipeWireGraph.Want> wants = graph.plan(rec, pid, AurenderMod.recordMic);
            Map<String, Integer> have = graph.linksInto(rec);
            long now = System.nanoTime();
            Set<String> wanted = new HashSet<String>();
            for (PipeWireGraph.Want w : wants) {
                wanted.add(w.key());
                if (have.containsKey(w.key())) {
                    continue;
                }
                Long asked = requested.get(w.key());
                if (asked != null && now - asked < 3_000_000_000L) {
                    continue; // asked for already; pw-dump hasn't shown it yet
                }
                requested.put(w.key(), now);
                String result = pwLink(Integer.toString(w.out), Integer.toString(w.in));
                String line = SoundFiles.TRACKS[w.track] + " track: " + w.what;
                if (result == null) {
                    if (said.add(line)) {
                        AurenderMod.LOG.info("[sound] " + line);
                    }
                } else if (said.add("failed " + w.key())) {
                    AurenderMod.LOG.warn("[sound] could not link " + w.what + " to the " + SoundFiles.TRACKS[w.track] + " track: " + result);
                }
            }
            for (Map.Entry<String, Integer> h : have.entrySet()) {
                if (!wanted.contains(h.getKey())) {
                    pwLink("-d", Integer.toString(h.getValue()));
                }
            }
        } catch (Throwable t) {
            AurenderMod.LOG.warn("[sound] linking failed: " + t);
        }
    }

    /** Runs pw-link; null when it worked, else what it said. */
    private static String pwLink(String... args) {
        List<String> cmd = new ArrayList<String>();
        cmd.add("pw-link");
        cmd.addAll(Arrays.asList(args));
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            p.getOutputStream().close();
            if (!p.waitFor(3, TimeUnit.SECONDS)) {
                p.destroy();
                return "pw-link took too long";
            }
            String out = SoundSegments.drain(p.getInputStream()).trim();
            return p.exitValue() == 0 ? null : "pw-link " + p.exitValue() + ": " + out;
        } catch (IOException e) {
            return e.toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    // ---- SoundCapture ---------------------------------------------------------------------------------------------

    public void keepFrom(long t) {
        long n = clock.sampleAtOrBefore(t - 1_000_000_000.0);
        if (n > 0) {
            segments.dropBefore(n);
        }
    }

    public synchronized Window open(long from, long to) {
        if (finished) {
            return NO_WINDOW;
        }
        openWindows++;
        long n = clock.sampleAtOrBefore(from - 1_000_000_000.0);
        final AutoCloseable pin = segments.pin(Math.max(0, n));
        return new Window() {
            private boolean closed;

            public File save(long first, long last, File recording) {
                return PipeWireSound.this.save(first, last, recording);
            }

            public void close() {
                synchronized (PipeWireSound.this) {
                    if (closed) {
                        return;
                    }
                    closed = true;
                }
                try {
                    pin.close();
                } catch (Exception ignored) {
                    // nothing to undo
                }
                synchronized (PipeWireSound.this) {
                    openWindows--;
                }
                deleteWhenDone();
            }
        };
    }

    private File save(long first, long last, File recording) {
        long t = System.nanoTime();
        try {
            // the sound up to the last frame comes a few ms after it (capture latency, the read)
            long deadline = t + 3_000_000_000L;
            while (!(clock.coveredUntil() >= last + 30_000_000L) && !(stopping && recorder == null) && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            long need = clock.samples();
            while (segments.frames() < need && segments.failure() == null && System.nanoTime() < deadline + 2_000_000_000L) {
                Thread.sleep(5);
            }
            if (!everGotSound) {
                AurenderMod.LOG.warn("[sound] " + recording.getName() + ": no sound was recorded");
                return null;
            }
            File out = SoundFiles.of(recording);
            SoundCut.Result r;
            try (SoundSegments.Reader rd = segments.reader()) {
                r = SoundFiles.write(clock.cursor(), rd, first, last, out, AurenderMod.ffmpegPath);
            }
            if (r.frames > 0 && r.silent == r.frames) {
                out.delete();
                AurenderMod.LOG.warn("[sound] " + recording.getName() + ": no sound was recorded in its stretch");
                return null;
            }
            AurenderMod.LOG.info(String.format(java.util.Locale.ROOT, "[sound] %s: %s in %.1f s; clock: %s",
                    out.getName(), r, (System.nanoTime() - t) / 1e9, clock.describe()));
            return out;
        } catch (Throwable e) {
            AurenderMod.LOG.error("[sound] could not save the sound of " + recording.getName() + "; the recording has none", e);
            return null;
        }
    }

    public void stop(final long at) {
        synchronized (this) {
            if (stopRequested) {
                return;
            }
            stopRequested = true;
        }
        Thread t = new Thread(() -> {
            // let the sound up to the stop come in, then end it all
            long deadline = System.nanoTime() + 2_000_000_000L;
            while (!(clock.coveredUntil() >= at + 50_000_000L) && everGotSound && System.nanoTime() < deadline) {
                sleep(10);
            }
            stopping = true;
            kill();
            queue.add(END);
            try {
                if (writer != null) {
                    writer.join(); // everything queued is on disk before the segments close
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            segments.close();
            AurenderMod.LOG.info("[sound] stopped: " + clock.describe());
            synchronized (PipeWireSound.this) {
                finished = true;
            }
            deleteWhenDone();
        }, "Aurender-Sound-Stop");
        t.setDaemon(true);
        t.start();
    }

    /** Once stopped and no save reads them any more, the segment files go. */
    private void deleteWhenDone() {
        boolean delete;
        synchronized (this) {
            delete = finished && openWindows == 0;
        }
        if (delete) {
            segments.deleteAll();
        }
    }

    private synchronized void kill() {
        stopping = true;
        linker.shutdownNow();
        for (Process p : new Process[]{recorder, dumper}) {
            if (p != null) {
                p.destroy();
                LIVE.remove(p);
            }
        }
        recorder = null;
        dumper = null;
    }

    // ---- small things -------------------------------------------------------------------------------------------

    private void problem(String what) {
        AurenderMod.LOG.warn("[sound] " + what);
        if (Once.firstProblem()) {
            problems.tell("Sound isn't being recorded: " + what + ".");
        }
    }

    private static void logLines(final InputStream in, final String who) {
        Thread t = new Thread(() -> {
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(in, "UTF-8"))) {
                String line;
                int n = 0;
                while ((line = r.readLine()) != null) {
                    if (n++ < 20) {
                        AurenderMod.LOG.info("[sound] " + who + ": " + line);
                    }
                }
            } catch (IOException ignored) {
                // the process ended
            }
        }, "Aurender-Sound-Log");
        t.setDaemon(true);
        t.start();
    }

    private static String exitCode(Process p) {
        try {
            return "exit " + p.exitValue();
        } catch (IllegalThreadStateException running) {
            return "still running";
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** This game's process id (Java 8 has no ProcessHandle: the runtime's name is "pid@host"). */
    static long pid() {
        try {
            String n = java.lang.management.ManagementFactory.getRuntimeMXBean().getName();
            return Long.parseLong(n.substring(0, n.indexOf('@')));
        } catch (Exception e) {
            return -1;
        }
    }

    /** The recorder and pw-dump end with the game. */
    private static void hookShutdown() {
        if (HOOKED.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                synchronized (LIVE) {
                    for (Process p : LIVE) {
                        p.destroy();
                    }
                }
            }, "Aurender-Sound-Exit"));
        }
    }
}
