package dev.aurender;

/**
 * The virtual clock, tier 1 (live look 3): the game's own millisecond clock ({@code Minecraft.getSystemTime}, which
 * vanilla's UI animations run on: the Tab list, the health blink, an item sliding back to its slot) reads the
 * recording's time while a replay runs a tick or draws the HUD and its screen, so those animations look as they did
 * live in a 960 fps render. Only on the game's main thread and only in those phases: chunk building and uploads loop
 * on deadlines and would never finish on a clock that stands still.
 * <p>
 * Watchdog: a phase that lasts longer than {@link #STALL_NS} means something is waiting for the clock to move (it
 * does not, inside one frame); the clock then switches itself off for the rest of the replay and reads the real time.
 */
public final class ReplayClock {
    static final long STALL_NS = 2_000_000_000L;

    private static volatile boolean on;
    private static Thread main;
    /** Added to the recording time (ms) to get the clock's reading. */
    private static long base;
    /** The highest reading handed out, so a replay that starts again never reads earlier than before. */
    private static long highest = Long.MIN_VALUE / 2;
    /** The reading of the phase running now, or -1 outside a phase. */
    private static long phaseMs = -1;
    private static long phaseStartNs;
    private static boolean tripped, tripReported;

    private ReplayClock() {
    }

    /**
     * A replay (re)starts at recording time {@code fromNs}. Its readings start well after anything the game's clock
     * read before ({@code realMs} now, or an earlier run), so whatever the game saved from its own clock is "long ago"
     * and nothing waits for a time that already passed.
     */
    static void start(long realMs, long fromNs, Thread mainThread) {
        base = Math.max(realMs, highest + 1000) + 10_000 - fromNs / 1_000_000L;
        main = mainThread;
        tripped = false;
        tripReported = false;
        phaseMs = -1;
        on = true;
    }

    /** The replay ended: the real clock everywhere. */
    static void stop() {
        on = false;
        phaseMs = -1;
    }

    /** A phase (a replayed tick, or the HUD and screen of a frame) at recording time {@code recNs}. */
    static void enter(long recNs, long nowNs) {
        if (!on || tripped || recNs < 0) {
            return;
        }
        phaseMs = base + recNs / 1_000_000L;
        phaseStartNs = nowNs;
    }

    /** A phase at recording time {@code recNs}, starting now. */
    static void enter(long recNs) {
        enter(recNs, System.nanoTime());
    }

    /** The phase is over: the real clock again. */
    static void exit() {
        phaseMs = -1;
    }

    /** {@code Minecraft.getSystemTime} on {@code thread} at {@code nowNs}: the recorded reading, or -1 for the real clock. */
    static long read(Thread thread, long nowNs) {
        long ms = phaseMs;
        if (ms < 0 || thread != main) {
            return -1;
        }
        if (nowNs - phaseStartNs > STALL_NS) {
            tripped = true;
            phaseMs = -1;
            return -1;
        }
        if (ms > highest) {
            highest = ms;
        }
        return ms;
    }

    public static long read() {
        return phaseMs < 0 ? -1 : read(Thread.currentThread(), System.nanoTime());
    }

    /** True once, after the watchdog switched the clock off. */
    static boolean newlyTripped() {
        if (tripped && !tripReported) {
            tripReported = true;
            return true;
        }
        return false;
    }

    static boolean tripped() {
        return tripped;
    }
}
