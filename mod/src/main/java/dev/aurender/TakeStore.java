package dev.aurender;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The segmented take store: per-frame and per-tick take records, in short time segments on disk, so the replay
 * buffer, a rolling recording and a normal recording can all share one stream and any of them can be written out
 * later. It knows nothing about what the records mean, only their times.
 * <ul>
 *   <li>{@link #append} adds a record; {@link #appendSticky} adds one that describes "the state from now on" and
 *   is handed out again at the start of every window that begins after it.</li>
 *   <li>{@link #keepFrom} says nothing before that time is needed any more: whole segments that end before it are
 *   deleted (unless a window is still reading them).</li>
 *   <li>{@link #open} pins the records from one time to another for reading on a background thread.</li>
 * </ul>
 * Records must be appended in time order, from one thread. Disk work happens on the store's own thread.
 * <p>
 * Safety valve (idea from luka's SubFrame 1.7.4): when the disk falls far behind, records added with
 * {@link #appendDroppable} (per-frame detail the game can do without) are dropped instead of queued, so a slow disk at
 * thousands of frames per second cannot fill the memory. Everything else is always kept.
 */
final class TakeStore {
    private static final Object END = new Object();
    /** Above this many queued items, droppable records are dropped. */
    static final int QUEUE_LIMIT = 100_000;

    private static final class Segment {
        final File file;
        final long firstT;
        volatile long lastT;
        /** The sticky record in force when this segment started, or null. */
        final byte[] sticky;
        final long stickyT;
        int pins;
        boolean deleted;

        Segment(File file, long firstT, byte[] sticky, long stickyT) {
            this.file = file;
            this.firstT = firstT;
            this.lastT = firstT;
            this.sticky = sticky;
            this.stickyT = stickyT;
        }
    }

    private static final class Rec {
        final long t;
        final boolean sticky;
        final byte[] data;

        Rec(long t, boolean sticky, byte[] data) {
            this.t = t;
            this.sticky = sticky;
            this.data = data;
        }
    }

    private static final class Trim {
        /** Null = apply again the last keep-from the writer got (a window let go of its segments). */
        final Long keepFrom;

        Trim(Long keepFrom) {
            this.keepFrom = keepFrom;
        }
    }

    private final File dir;
    private final String prefix;
    private final long segmentNs;
    private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<Object>();
    private final Thread thread;
    /** Guarded by itself. Oldest first; the last one is being written while {@link #out} is open. */
    private final List<Segment> segments = new ArrayList<Segment>();
    private volatile Throwable failure;
    private long lastKeep = Long.MIN_VALUE;
    /** Droppable records dropped so far (the appending thread only). */
    private long dropped;

    // writer thread only
    private DataOutputStream out;
    private Segment current;
    private byte[] sticky;
    private long stickyT;
    private int segmentNumber;
    private long appliedKeep = Long.MIN_VALUE;

    /** Segment files are {@code <dir>/<prefix>-<n>.tmp}; each one covers about {@code segmentNs} of records. */
    TakeStore(File dir, String prefix, long segmentNs) {
        this.dir = dir;
        this.prefix = prefix;
        this.segmentNs = segmentNs;
        thread = new Thread(new Runnable() {
            public void run() {
                loop();
            }
        }, "Aurender-TakeStore");
        thread.setDaemon(true);
        thread.start();
    }

    void append(long t, byte[] record) {
        queue.add(new Rec(t, false, record));
    }

    /** A record the take can do without when the disk is far behind (frames, particles). */
    void appendDroppable(long t, byte[] record) {
        if (queue.size() > QUEUE_LIMIT) {
            dropped++;
            return;
        }
        queue.add(new Rec(t, false, record));
    }

    /** How many droppable records were dropped so far. */
    long dropped() {
        return dropped;
    }

    void appendSticky(long t, byte[] record) {
        queue.add(new Rec(t, true, record));
    }

    /** Records before {@code t} are no longer needed. {@link Long#MAX_VALUE} empties the store. */
    void keepFrom(long t) {
        if (t != lastKeep) {
            lastKeep = t;
            queue.add(new Trim(t));
        }
    }

    /** The first thing that went wrong writing to disk, or null. After a failure, records are dropped. */
    Throwable failure() {
        return failure;
    }

    /**
     * The records from {@code from} to {@code to} (inclusive). Cheap: call it on the client thread at the moment
     * the window is wanted, so nothing in it is trimmed before a background thread reads it. The window keeps its
     * segments from being deleted until it is closed.
     */
    Window open(long from, long to) {
        Window w = new Window(from, to);
        queue.add(w);
        if (!thread.isAlive()) {
            w.pinAndRelease(); // closed: everything is on disk already
        }
        return w;
    }

    /** Stops the writer. Files stay until {@link #deleteAll}. */
    void close() {
        queue.add(END);
        try {
            thread.join(15000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Deletes every segment, open windows or not (call once nothing reads them any more). */
    void deleteAll() {
        synchronized (segments) {
            for (Segment s : segments) {
                delete(s);
            }
            segments.clear();
        }
    }

    // ---- writer thread ------------------------------------------------------------------------------------------

    private void loop() {
        try {
            while (true) {
                Object o = queue.take();
                if (o == END) {
                    break;
                }
                try {
                    if (o instanceof Rec) {
                        write((Rec) o);
                    } else if (o instanceof Trim) {
                        Long k = ((Trim) o).keepFrom;
                        if (k != null) {
                            appliedKeep = k;
                        }
                        trim(appliedKeep);
                    } else if (o instanceof Window) {
                        // in order with the records and trims: everything before it is written, nothing it needs is gone
                        if (out != null) {
                            out.flush();
                        }
                        ((Window) o).pinAndRelease();
                    }
                } catch (Throwable t) {
                    if (failure == null) {
                        failure = t;
                        AurenderMod.LOG.error("Writing the take store failed; the replay buffer and recordings stop here", t);
                    }
                    if (o instanceof Window) {
                        ((Window) o).pinAndRelease();
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            finishCurrent();
            // nobody else will count these down
            for (Object o : queue) {
                if (o instanceof Window) {
                    ((Window) o).pinAndRelease();
                }
            }
        }
    }

    private void write(Rec r) throws IOException {
        if (r.sticky) {
            sticky = r.data;
            stickyT = r.t;
        }
        if (failure != null) {
            return;
        }
        if (current == null || r.t >= current.firstT + segmentNs) {
            finishCurrent();
            Segment s = new Segment(new File(dir, prefix + "-" + segmentNumber++ + ".tmp"), r.t,
                    r.sticky ? null : sticky, stickyT);
            out = new DataOutputStream(new BufferedOutputStream(
                    new GZIPOutputStream(new FileOutputStream(s.file), 1 << 16, true), 1 << 16));
            current = s;
            synchronized (segments) {
                segments.add(s);
            }
        }
        out.writeLong(r.t);
        out.writeBoolean(r.sticky);
        out.writeInt(r.data.length);
        out.write(r.data);
        current.lastT = r.t;
    }

    private void finishCurrent() {
        if (out != null) {
            try {
                out.close();
            } catch (IOException e) {
                AurenderMod.LOG.warn("Could not finish a take store segment", e);
            }
            out = null;
        }
        current = null;
    }

    private void trim(long keepFrom) {
        if (current != null && current.lastT < keepFrom) {
            // nothing in the open segment is needed: the next record starts a new one
            finishCurrent();
        }
        synchronized (segments) {
            Iterator<Segment> it = segments.iterator();
            while (it.hasNext()) {
                Segment s = it.next();
                if (s == current) {
                    continue;
                }
                if (s.lastT < keepFrom && s.pins == 0) {
                    delete(s);
                    it.remove();
                }
            }
        }
    }

    private static void delete(Segment s) {
        s.deleted = true;
        if (!s.file.delete() && s.file.exists()) {
            s.file.deleteOnExit();
        }
    }

    /** Pinned records from one time to another. Read it as often as needed, then close it. */
    final class Window implements Closeable {
        private final List<Segment> pinned = new ArrayList<Segment>();
        private final long from, to;
        /** Counted down once everything appended before {@link #open} is on disk and the segments are pinned. */
        private final CountDownLatch flushed = new CountDownLatch(1);
        private boolean closed;

        private Window(long from, long to) {
            this.from = from;
            this.to = to;
        }

        /** The window's end time. */
        long to() {
            return to;
        }

        /** Pins the segments this window needs and lets {@link #read} go ahead (once; the writer thread). */
        private void pinAndRelease() {
            synchronized (segments) {
                if (flushed.getCount() == 0) {
                    return;
                }
                for (Segment s : segments) {
                    if (!s.deleted && s.firstT <= to && s.lastT >= from) {
                        s.pins++;
                        pinned.add(s);
                    }
                }
                if (closed) {
                    for (Segment s : pinned) {
                        s.pins--;
                    }
                }
                flushed.countDown();
            }
        }

        /**
         * Hands out the sticky record in force at {@code from} (if it came before it), then every record from
         * {@code from} to {@code to} in order. The visitor returns false to stop early. Blocks until the records
         * are on disk, so call it off the client thread.
         */
        void read(Visitor v) throws IOException {
            List<Segment> list;
            awaitFlushed();
            synchronized (segments) {
                list = new ArrayList<Segment>(pinned);
            }
            byte[] stickyBefore = null;
            long stickyBeforeT = 0;
            boolean started = false;
            for (Segment s : list) {
                if (!started && s.sticky != null) {
                    stickyBefore = s.sticky;
                    stickyBeforeT = s.stickyT;
                }
                DataInputStream in = new DataInputStream(new BufferedInputStream(
                        new GZIPInputStream(new FileInputStream(s.file), 1 << 16), 1 << 16));
                try {
                    while (true) {
                        long t;
                        boolean isSticky;
                        byte[] data;
                        try {
                            t = in.readLong();
                            isSticky = in.readBoolean();
                            data = new byte[in.readInt()];
                            in.readFully(data);
                        } catch (IOException end) {
                            // end of the segment, or of what is on disk of the one still being written
                            break;
                        }
                        if (t > to) {
                            return;
                        }
                        if (t < from) {
                            if (isSticky) {
                                stickyBefore = data;
                                stickyBeforeT = t;
                            }
                            continue;
                        }
                        if (!started) {
                            started = true;
                            if (stickyBefore != null && !v.record(stickyBeforeT, stickyBefore)) {
                                return;
                            }
                        }
                        if (!v.record(t, data)) {
                            return;
                        }
                    }
                } finally {
                    in.close();
                }
            }
        }

        private void awaitFlushed() {
            try {
                if (!flushed.await(15, TimeUnit.SECONDS)) {
                    AurenderMod.LOG.warn("The take store did not flush in time; the saved file may end early");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        /** Lets the store delete these segments again. */
        @Override
        public void close() {
            synchronized (segments) {
                if (closed) {
                    return;
                }
                closed = true;
                if (flushed.getCount() == 0) {
                    for (Segment s : pinned) {
                        s.pins--;
                    }
                }
            }
            queue.add(new Trim(null));
        }
    }

    interface Visitor {
        /** One record and the time it was appended at; false stops the reading. */
        boolean record(long t, byte[] data) throws IOException;
    }
}
