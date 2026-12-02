package dev.aurender;

/**
 * Silence while a replay fast-forwards (the re-join after a jump back, a big jump forward, the ticks before the first
 * frame): the sounds of seconds of game would otherwise all play at once. Sounds heard the same everywhere (menu clicks,
 * music, Aurender's own) still play; SoundManagerMixin asks here.
 */
public final class CatchUpMute {
    private static boolean on;

    private CatchUpMute() {
    }

    /** True while the replay is fast-forwarding (client thread). */
    public static boolean active() {
        return on;
    }

    static void set(boolean mute) {
        on = mute;
    }
}
