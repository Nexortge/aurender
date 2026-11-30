package dev.aurender;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The recorded settings (live look 3): the game's options, the window size and the GUI scale, as name to value text
 * (see GameOptions for the names). The file header holds them as they were when the file starts, then every change
 * follows with its time, so a replay knows them at any moment: settings screens show the recorded values, the GUI
 * scale always comes from here, and with "use recorded settings" the world follows mid-game changes.
 */
final class SettingsTrack {
    static void write(DataOutput o, Map<String, String> m) throws IOException {
        o.writeShort(m.size());
        for (Map.Entry<String, String> e : m.entrySet()) {
            o.writeUTF(e.getKey());
            o.writeUTF(e.getValue());
        }
    }

    static TreeMap<String, String> read(DataInput in) throws IOException {
        TreeMap<String, String> m = new TreeMap<String, String>();
        int n = in.readUnsignedShort();
        for (int i = 0; i < n; i++) {
            m.put(in.readUTF(), in.readUTF());
        }
        return m;
    }

    /** What is in {@code now} and not the same in {@code before} (everything when before is null). */
    static TreeMap<String, String> diff(Map<String, String> before, Map<String, String> now) {
        TreeMap<String, String> d = new TreeMap<String, String>();
        for (Map.Entry<String, String> e : now.entrySet()) {
            if (before == null || !e.getValue().equals(before.get(e.getKey()))) {
                d.put(e.getKey(), e.getValue());
            }
        }
        return d;
    }

    /** The recorder's side: given the settings now and then, the changes to write. */
    static final class Changes {
        private Map<String, String> last;

        /** The changes since the last call, or null when nothing changed. */
        TreeMap<String, String> next(Map<String, String> now) {
            TreeMap<String, String> d = diff(last, now);
            last = now;
            return d.isEmpty() ? null : d;
        }
    }

    // ---- the replay's side ----

    private TreeMap<String, String> start = new TreeMap<String, String>();
    private final List<Object[]> changes = new ArrayList<Object[]>();
    private long[] t = new long[0];
    /** The full settings after each change. */
    private final List<TreeMap<String, String>> after = new ArrayList<TreeMap<String, String>>();

    void start(TreeMap<String, String> values) {
        start = values;
    }

    void add(long at, TreeMap<String, String> changed) {
        changes.add(new Object[]{at, changed});
    }

    @SuppressWarnings("unchecked")
    void finish() {
        Collections.sort(changes, (a, b) -> Long.compare((Long) a[0], (Long) b[0]));
        t = new long[changes.size()];
        after.clear();
        TreeMap<String, String> cur = start;
        for (int i = 0; i < t.length; i++) {
            t[i] = (Long) changes.get(i)[0];
            cur = new TreeMap<String, String>(cur);
            cur.putAll((Map<String, String>) changes.get(i)[1]);
            after.add(cur);
        }
    }

    /** The settings at recording time {@code at} (the same map object until the next change). */
    Map<String, String> at(long at) {
        if (t.length == 0 || at < t[0]) {
            return start;
        }
        int lo = 0, hi = t.length - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (t[mid] <= at) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return after.get(lo);
    }

    /** A value as a whole number, or {@code fallback} when it is missing or not one. */
    static int number(Map<String, String> m, String key, int fallback) {
        String v = m.get(key);
        if (v == null) {
            return fallback;
        }
        try {
            return Math.round(Float.parseFloat(v));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
