package dev.aurender;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The recorded screens (live look 3): which screen the player had open and what was in it (the chat being typed, the
 * creative tab, how far a settings list was scrolled), and the mouse while a screen was open. A replay rebuilds the
 * screen from this and draws it over the game (ReplayScreens); it never opens it.
 * <p>
 * Screens are written when they change, sampled on live frames, and after every tick whatever changed, so a file
 * that starts at any tick knows the open screen from its first tick on. The mouse is a track of its own, written when
 * it moves while a screen is open: it moves often, and a screen sample carries the chat text.
 */
final class ScreenTrack {
    /** What kind of screen was open. CONTAINER: a window the server opened (chest, furnace, Hypixel menu). */
    static final int NONE = 0, CHAT = 1, INVENTORY = 2, CONTAINER = 3, PAUSE = 4, OPTIONS = 5, DEATH = 6, CREATIVE = 7, OTHER = 8;
    private static final String[] NAMES = {"none", "chat", "inventory", "container", "pause", "options", "death", "creative", "other"};

    static String name(int kind) {
        return kind >= 0 && kind < NAMES.length ? NAMES[kind] : "?" + kind;
    }

    static final class State {
        final int kind;
        /** The screen's class (OPTIONS and OTHER: which one; logs), "" for NONE. */
        final String cls;
        /** CHAT: the text typed so far, the text cursor and the other end of the selection. */
        final String text;
        final int cursor, selEnd;
        /** CREATIVE: the tab. */
        final int tab;
        /** How far the screen's list (or the creative grid) was scrolled. */
        final float scroll;
        /** CONTAINER: the window id. */
        final int window;

        State(int kind, String cls, String text, int cursor, int selEnd, int tab, float scroll, int window) {
            this.kind = kind;
            this.cls = cls == null ? "" : cls;
            this.text = text == null ? "" : text;
            this.cursor = cursor;
            this.selEnd = selEnd;
            this.tab = tab;
            this.scroll = scroll;
            this.window = window;
        }

        static final State NO_SCREEN = new State(NONE, "", "", 0, 0, 0, 0f, 0);

        boolean same(State o) {
            return o != null && kind == o.kind && cursor == o.cursor && selEnd == o.selEnd && tab == o.tab && window == o.window
                    && Float.floatToIntBits(scroll) == Float.floatToIntBits(o.scroll) && cls.equals(o.cls) && text.equals(o.text);
        }

        /** The same screen (kind and class), whatever is in it: the rebuilt one is kept. */
        boolean sameScreen(State o) {
            return o != null && kind == o.kind && cls.equals(o.cls) && window == o.window;
        }

        void write(DataOutput o) throws IOException {
            o.writeByte(kind);
            if (kind == NONE) {
                return;
            }
            o.writeUTF(cls);
            o.writeUTF(text);
            o.writeShort(cursor);
            o.writeShort(selEnd);
            o.writeByte(tab);
            o.writeFloat(scroll);
            o.writeInt(window);
        }

        static State read(DataInput in) throws IOException {
            int kind = in.readByte();
            if (kind == NONE) {
                return NO_SCREEN;
            }
            String cls = in.readUTF();
            String text = in.readUTF();
            int cursor = in.readShort(), selEnd = in.readShort(), tab = in.readByte();
            float scroll = in.readFloat();
            return new State(kind, cls, text, cursor, selEnd, tab, scroll, in.readInt());
        }

        @Override
        public String toString() {
            return name(kind) + (cls.isEmpty() ? "" : " " + cls.substring(cls.lastIndexOf('.') + 1))
                    + (kind == CHAT ? " \"" + text + "\" @" + cursor : "") + (window != 0 ? " window " + window : "");
        }
    }

    static final class Sample {
        final long t;
        final int tick;
        final boolean tickEnd;
        final State state;

        Sample(long t, int tick, boolean tickEnd, State state) {
            this.t = t;
            this.tick = tick;
            this.tickEnd = tickEnd;
            this.state = state;
        }

        void write(DataOutput o) throws IOException {
            o.writeLong(t);
            o.writeInt(tick);
            o.writeBoolean(tickEnd);
            state.write(o);
        }

        static Sample read(DataInput in) throws IOException {
            long t = in.readLong();
            int tick = in.readInt();
            boolean tickEnd = in.readBoolean();
            return new Sample(t, tick, tickEnd, State.read(in));
        }
    }

    /** The recorder's side: which screen samples and mouse positions go into the file. */
    static final class Changes {
        private State last;
        private int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE;

        /** A live frame's screen: a sample when it changed, else null. */
        Sample frame(long t, int tick, State s) {
            if (s.same(last)) {
                return null;
            }
            last = s;
            return new Sample(t, tick, false, s);
        }

        /** The end of a tick, or the stream starting: always a sample. */
        Sample always(long t, int tick, boolean tickEnd, State s) {
            last = s;
            return new Sample(t, tick, tickEnd, s);
        }

        /**
         * A live frame's mouse (pixels from the window's bottom left, as LWJGL has it): true when it should be written.
         * Only while a screen is open; the first frame of a screen always writes it.
         */
        boolean mouse(State s, int x, int y, boolean force) {
            if (s.kind == NONE) {
                lastX = lastY = Integer.MIN_VALUE;
                return false;
            }
            if (!force && x == lastX && y == lastY) {
                return false;
            }
            lastX = x;
            lastY = y;
            return true;
        }
    }

    // ---- the replay's side ----

    private final List<Sample> samples = new ArrayList<Sample>();
    private long[] t = new long[0];
    private long[] mouseT = new long[0];
    private int[] mouseX = new int[0], mouseY = new int[0];
    private int mouseCount;

    void add(Sample s) {
        samples.add(s);
    }

    void addMouse(long at, int x, int y) {
        if (mouseCount == mouseT.length) {
            int n = Math.max(256, mouseCount * 2);
            mouseT = java.util.Arrays.copyOf(mouseT, n);
            mouseX = java.util.Arrays.copyOf(mouseX, n);
            mouseY = java.util.Arrays.copyOf(mouseY, n);
        }
        mouseT[mouseCount] = at;
        mouseX[mouseCount] = x;
        mouseY[mouseCount] = y;
        mouseCount++;
    }

    /** Call once everything is added. */
    void finish() {
        Collections.sort(samples, (a, b) -> Long.compare(a.t, b.t));
        t = new long[samples.size()];
        for (int i = 0; i < t.length; i++) {
            t[i] = samples.get(i).t;
        }
        // mouse records arrive in time order, except where a tick's keyframe was written between frames
        Integer[] order = new Integer[mouseCount];
        for (int i = 0; i < mouseCount; i++) {
            order[i] = i;
        }
        final long[] mt = mouseT;
        java.util.Arrays.sort(order, (a, b) -> Long.compare(mt[a], mt[b]));
        long[] nt = new long[mouseCount];
        int[] nx = new int[mouseCount], ny = new int[mouseCount];
        for (int i = 0; i < mouseCount; i++) {
            nt[i] = mouseT[order[i]];
            nx[i] = mouseX[order[i]];
            ny[i] = mouseY[order[i]];
        }
        mouseT = nt;
        mouseX = nx;
        mouseY = ny;
    }

    boolean isEmpty() {
        return t.length == 0;
    }

    /** The screen open at recording time {@code at}: the last sample at or before it, the first one before that. */
    State at(long at) {
        int i = last(t, t.length, at);
        return t.length == 0 ? State.NO_SCREEN : samples.get(Math.max(0, i)).state;
    }

    /** The mouse at {@code at} ({x, y} in live window pixels from the bottom left), or null when none was recorded. */
    int[] mouseAt(long at) {
        if (mouseCount == 0) {
            return null;
        }
        int i = Math.max(0, last(mouseT, mouseCount, at));
        return new int[]{mouseX[i], mouseY[i]};
    }

    /** The index of the last time at or before {@code at}, -1 when all are after it. */
    private static int last(long[] times, int n, long at) {
        if (n == 0 || at < times[0]) {
            return -1;
        }
        int lo = 0, hi = n - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (times[mid] <= at) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return lo;
    }

    /**
     * The GUI scale a replay draws with: the live one, grown or shrunk with the picture (live scale x drawn height /
     * live height), to the nearest whole number and at least 1, so the HUD and menus keep their share of the picture
     * at any render size.
     */
    static int guiScale(int liveScale, int liveHeight, int height) {
        if (liveScale <= 0 || liveHeight <= 0 || height <= 0) {
            return Math.max(1, liveScale);
        }
        return Math.max(1, Math.round(liveScale * (float) height / liveHeight));
    }

    /** A recorded mouse coordinate (live window pixels) in a window of another size. */
    static int scaleMouse(int v, int liveSize, int size) {
        return liveSize <= 0 ? v : (int) Math.floor(v * (double) size / liveSize);
    }
}
