package dev.subframe;

import java.io.File;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * How long each recording or replay is, for the settings page's lists. Finding out means reading the whole file,
 * so it happens on one background thread, once per file (and again if the file changes).
 */
final class RecordingLengths {
    /** Seconds by file (path + modification time); -1 = could not be read. */
    private static final Map<String, Long> SECONDS = new ConcurrentHashMap<String, Long>();
    private static final Set<String> PENDING = ConcurrentHashMap.newKeySet();
    private static final ExecutorService READER = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "Aurender recording lengths");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        }
    });

    private RecordingLengths() {
    }

    /** The length in whole seconds, -1 if the file could not be read, or null while it is not known yet. */
    static Long cached(File f) {
        return SECONDS.get(key(f));
    }

    /** Reads the file's length in the background unless it is known or queued; then runs {@code whenKnown}. */
    static void request(final File f, final Runnable whenKnown) {
        final String key = key(f);
        if (SECONDS.containsKey(key) || !PENDING.add(key)) {
            return;
        }
        READER.execute(new Runnable() {
            @Override
            public void run() {
                long seconds;
                try {
                    Recording r = Recording.load(f);
                    seconds = Math.round((r.endTime() - r.startTime()) / 1e9);
                } catch (Throwable t) {
                    seconds = -1;
                }
                SECONDS.put(key, seconds);
                PENDING.remove(key);
                try {
                    whenKnown.run();
                } catch (Throwable t) {
                    SubFrameMod.problem("recording length", t);
                }
            }
        });
    }

    private static String key(File f) {
        return f.getAbsolutePath() + "@" + f.lastModified();
    }
}
