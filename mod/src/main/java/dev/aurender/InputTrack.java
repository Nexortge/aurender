package dev.aurender;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The recorded inputs: which key bindings, keyboard keys and mouse buttons were held, what the crosshair was on and
 * whether the game had the input focus (live look 2). A replay gives these back to everything that reads them (see
 * Inputs), never as key presses.
 * <p>
 * Written when they change, sampled on live frames, and once after every tick whether or not they changed (the tick's
 * own sample). Key bindings only change inside a tick, and the crosshair the tick worked with is the one it leaves, so
 * a replayed tick reads its own sample; a replayed frame reads the last sample at or before its time.
 */
final class InputTrack {
    /** What the crosshair was on: no result at all, nothing in reach, a block, an entity. */
    static final int NONE = 0, MISS = 1, BLOCK = 2, ENTITY = 3;

    static final class State {
        /** Descriptions of the key bindings held ("key.sneak", ...), sorted. */
        final String[] held;
        /** Keyboard key codes held, sorted. */
        final int[] keys;
        /** Mouse buttons held, bit n = button n. */
        final int mouse;
        final boolean focus;
        /** A singleplayer world was running (the Tab list shows there only with other players or a list objective). */
        final boolean singleplayer;
        final int target;
        /** The block (BLOCK) and its side, or the entity id (ENTITY). */
        final int x, y, z, side, entity;

        State(String[] held, int[] keys, int mouse, boolean focus, boolean singleplayer, int target, int x, int y, int z, int side, int entity) {
            this.held = held.clone();
            this.keys = keys.clone();
            Arrays.sort(this.held);
            Arrays.sort(this.keys);
            this.mouse = mouse;
            this.focus = focus;
            this.singleplayer = singleplayer;
            this.target = target;
            boolean block = target == BLOCK;
            this.x = block ? x : 0;
            this.y = block ? y : 0;
            this.z = block ? z : 0;
            this.side = block ? side : 0;
            this.entity = target == ENTITY ? entity : 0;
        }

        boolean bindingHeld(String description) {
            return description != null && Arrays.binarySearch(held, description) >= 0;
        }

        boolean keyHeld(int key) {
            return Arrays.binarySearch(keys, key) >= 0;
        }

        boolean buttonHeld(int button) {
            return button >= 0 && button < 32 && (mouse >>> button & 1) != 0;
        }

        boolean same(State o) {
            return o != null && mouse == o.mouse && focus == o.focus && singleplayer == o.singleplayer && sameTarget(o)
                    && Arrays.equals(held, o.held) && Arrays.equals(keys, o.keys);
        }

        boolean sameTarget(State o) {
            return target == o.target && x == o.x && y == o.y && z == o.z && side == o.side && entity == o.entity;
        }

        /** The crosshair target, readable ("block 3,4,5 side 1"). */
        String targetText() {
            switch (target) {
                case MISS:
                    return "miss";
                case BLOCK:
                    return "block " + x + "," + y + "," + z + " side " + side;
                case ENTITY:
                    return "entity " + entity;
                default:
                    return "none";
            }
        }

        void write(DataOutput o) throws IOException {
            o.writeShort(held.length);
            for (String h : held) {
                o.writeUTF(h);
            }
            o.writeShort(keys.length);
            for (int k : keys) {
                o.writeShort(k);
            }
            o.writeInt(mouse);
            o.writeByte((focus ? 1 : 0) | (singleplayer ? 2 : 0));
            o.writeByte(target);
            if (target == BLOCK) {
                o.writeInt(x);
                o.writeInt(y);
                o.writeInt(z);
                o.writeByte(side);
            } else if (target == ENTITY) {
                o.writeInt(entity);
            }
        }

        static State read(DataInput in) throws IOException {
            String[] held = new String[in.readUnsignedShort()];
            for (int i = 0; i < held.length; i++) {
                held[i] = in.readUTF();
            }
            int[] keys = new int[in.readUnsignedShort()];
            for (int i = 0; i < keys.length; i++) {
                keys[i] = in.readShort();
            }
            int mouse = in.readInt();
            int flags = in.readByte();
            int target = in.readByte();
            int x = 0, y = 0, z = 0, side = 0, entity = 0;
            if (target == BLOCK) {
                x = in.readInt();
                y = in.readInt();
                z = in.readInt();
                side = in.readByte();
            } else if (target == ENTITY) {
                entity = in.readInt();
            }
            return new State(held, keys, mouse, (flags & 1) != 0, (flags & 2) != 0, target, x, y, z, side, entity);
        }

        @Override
        public String toString() {
            return "held " + Arrays.toString(held) + ", keys " + Arrays.toString(keys) + ", mouse " + mouse + ", focus " + focus
                    + (singleplayer ? ", singleplayer" : "") + ", " + targetText();
        }
    }

    static final class Sample {
        /** Recording time (ns). */
        final long t;
        /** Ticks the live game had completed: the tick's own number for a tick's sample. */
        final int tick;
        /** Written at the end of tick {@link #tick}, whether or not anything changed. */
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

    /** The recorder's side: which samples go into the file. */
    static final class Changes {
        private State last;

        /** A live frame's inputs: a sample when they changed, else null. */
        Sample frame(long t, int tick, State s) {
            if (s.same(last)) {
                return null;
            }
            last = s;
            return new Sample(t, tick, false, s);
        }

        /** A sample written whatever changed, not a tick's own (a recording starting between ticks knows the inputs from here). */
        Sample always(long t, int tick, State s) {
            last = s;
            return new Sample(t, tick, false, s);
        }

        /** The end of tick {@code tick}: always a sample (a file that starts at this tick knows the inputs from here). */
        Sample tickEnd(long t, int tick, State s) {
            last = s;
            return new Sample(t, tick, true, s);
        }
    }

    // ---- the replay's side ----

    private final List<Sample> samples = new ArrayList<Sample>();
    private final Map<Integer, State> byTick = new HashMap<Integer, State>();
    private long[] t = new long[0];
    private int[] ticks = new int[0];

    void add(Sample s) {
        samples.add(s);
    }

    /** Call once every sample is added. */
    void finish() {
        // stable: a tick's sample and a frame's at the same time keep their written order
        Collections.sort(samples, (a, b) -> Long.compare(a.t, b.t));
        t = new long[samples.size()];
        ticks = new int[samples.size()];
        byTick.clear();
        for (int i = 0; i < t.length; i++) {
            Sample s = samples.get(i);
            t[i] = s.t;
            ticks[i] = s.tick;
            if (s.tickEnd) {
                byTick.put(s.tick, s.state);
            }
        }
    }

    boolean isEmpty() {
        return t.length == 0;
    }

    /** The inputs at recording time {@code at} (the first sample's before it), or null when nothing was recorded. */
    State at(long at) {
        int n = t.length;
        if (n == 0) {
            return null;
        }
        if (at < t[0]) {
            return samples.get(0).state;
        }
        int lo = 0, hi = n - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (t[mid] <= at) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return samples.get(lo).state;
    }

    /**
     * The inputs tick {@code tick} ran with: its own sample, else the last sample from before it (a tick from before
     * the take), else the first one. Null when nothing was recorded.
     */
    State atTickEnd(int tick) {
        State own = byTick.get(tick);
        if (own != null || ticks.length == 0) {
            return own;
        }
        // samples are in time order, so their tick numbers never go down
        int lo = 0, hi = ticks.length - 1;
        if (ticks[0] >= tick) {
            return samples.get(0).state;
        }
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (ticks[mid] < tick) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return samples.get(lo).state;
    }
}
