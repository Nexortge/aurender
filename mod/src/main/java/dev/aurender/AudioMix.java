package dev.aurender;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;

/**
 * The audio part of the export settings: per sound track ({@link SoundFiles#TRACKS}: Minecraft, Discord, Mic, Desktop)
 * whether it goes into the video and at what volume (in %, 100 = as recorded, no upper limit), and whether the chosen
 * tracks are mixed into one or kept as separate titled tracks. A value: the with... methods give a changed copy.
 * {@link SoundMux} builds its ffmpeg sound graph from it. The default (separate, all on, 100 %) is the sound Aurender
 * always gave.
 */
final class AudioMix {
    static final AudioMix DEFAULT = allOn();
    /** The title of the one track of a mixed video. */
    static final String MIX_TITLE = "Mix";

    private final boolean[] on;
    private final double[] volume;
    private final boolean mix;

    private static AudioMix allOn() {
        boolean[] on = new boolean[count()];
        double[] volume = new double[count()];
        Arrays.fill(on, true);
        Arrays.fill(volume, 100);
        return new AudioMix(on, volume, false);
    }

    private AudioMix(boolean[] on, double[] volume, boolean mix) {
        this.on = on;
        this.volume = volume;
        this.mix = mix;
    }

    static int count() {
        return SoundFiles.TRACKS.length;
    }

    /** Whether sound track {@code t} (an index into {@link SoundFiles#TRACKS}) goes into the video. */
    boolean on(int t) {
        return on[t];
    }

    /** Sound track {@code t}'s volume in % (100 = as recorded). */
    double volume(int t) {
        return volume[t];
    }

    /** One mixed track (true) or one track per sound track (false). */
    boolean mix() {
        return mix;
    }

    AudioMix withOn(int t, boolean value) {
        boolean[] o = on.clone();
        o[t] = value;
        return new AudioMix(o, volume, mix);
    }

    AudioMix withVolume(int t, double percent) {
        double[] v = volume.clone();
        v[t] = percent;
        return new AudioMix(on, v, mix);
    }

    AudioMix withMix(boolean value) {
        return new AudioMix(on, volume, value);
    }

    /** A volume that can work: 0 % (silent) and up, no upper limit. */
    static boolean usableVolume(double percent) {
        return percent >= 0 && !Double.isInfinite(percent) && !Double.isNaN(percent);
    }

    /**
     * Which sound track (index into {@link SoundFiles#TRACKS}) a track of a sound file is: by its title, or by its
     * position when the title is not one of them; -1 when neither.
     */
    static int track(String title, int position) {
        for (int t = 0; t < count(); t++) {
            if (SoundFiles.TRACKS[t].equalsIgnoreCase(title == null ? "" : title.trim())) {
                return t;
            }
        }
        return position < count() ? position : -1;
    }

    /** The positions of the sound file's tracks (titled {@code titles}) that go into the video, in file order. */
    List<Integer> chosen(List<String> titles) {
        List<Integer> out = new ArrayList<Integer>();
        for (int i = 0; i < titles.size(); i++) {
            int t = track(titles.get(i), i);
            if (t >= 0 && on[t]) {
                out.add(i);
            }
        }
        return out;
    }

    /** The titles of the audio tracks a video gets from a sound file titled {@code titles} (none: it stays silent). */
    List<String> titlesOut(List<String> titles) {
        List<String> out = new ArrayList<String>();
        for (int i : chosen(titles)) {
            out.add(titles.get(i));
        }
        return mix && !out.isEmpty() ? new ArrayList<String>(Arrays.asList(MIX_TITLE)) : out;
    }

    /** The volume in % of the sound file's track titled {@code title} at {@code position} (100 when it is none of them). */
    double volumeOf(String title, int position) {
        int t = track(title, position);
        return t < 0 ? 100 : volume[t];
    }

    // ---- as text (aurender.properties, render jobs) ----------------------------------------------------------------

    /** The settings in {@code p} (trackMinecraft=true, volumeMinecraft=100, ..., mixAudio=false); missing or unusable ones from {@code fallback}. */
    static AudioMix load(Properties p, AudioMix fallback) {
        boolean[] o = fallback.on.clone();
        double[] v = fallback.volume.clone();
        for (int t = 0; t < count(); t++) {
            String name = SoundFiles.TRACKS[t];
            String s = p.getProperty("track" + name);
            if (s != null) {
                o[t] = Boolean.parseBoolean(s.trim());
            }
            s = p.getProperty("volume" + name);
            if (s != null) {
                try {
                    double x = Double.parseDouble(s.trim());
                    if (usableVolume(x)) {
                        v[t] = x;
                    }
                } catch (NumberFormatException e) {
                    // keeps the fallback
                }
            }
        }
        String m = p.getProperty("mixAudio");
        return new AudioMix(o, v, m == null ? fallback.mix : Boolean.parseBoolean(m.trim()));
    }

    void store(Properties p) {
        for (int t = 0; t < count(); t++) {
            String name = SoundFiles.TRACKS[t];
            p.setProperty("track" + name, Boolean.toString(on[t]));
            p.setProperty("volume" + name, number(volume[t]));
        }
        p.setProperty("mixAudio", Boolean.toString(mix));
    }

    /** 100 rather than 100.0, 37.5 as it is. */
    private static String number(double v) {
        return v == Math.rint(v) && Math.abs(v) < 1e15 ? Long.toString((long) v) : Double.toString(v);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof AudioMix)) {
            return false;
        }
        AudioMix a = (AudioMix) o;
        return mix == a.mix && Arrays.equals(on, a.on) && Arrays.equals(volume, a.volume);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(on) * 31 + Arrays.hashCode(volume) * 7 + (mix ? 1 : 0);
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder(mix ? "mix:" : "separate:");
        for (int t = 0; t < count(); t++) {
            b.append(' ').append(SoundFiles.TRACKS[t]).append(on[t] ? " " + number(volume[t]) + "%" : " off");
        }
        return b.toString();
    }
}
