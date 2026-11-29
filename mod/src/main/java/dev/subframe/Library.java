package dev.subframe;

import net.fabricmc.loader.api.FabricLoader;

import java.io.File;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where Aurender keeps things, in the game folder:
 * <pre>
 * aurender/                 temp and spool files, logs/, selftest.properties
 * aurender/recordings/files/   recordings (rec-*.sfr, plus their .range/.live/.obs side files and OBS files, see ObsFiles)
 * aurender/recordings/videos/  videos rendered from them
 * aurender/replays/files/      replays (short clips from the save-replay key)
 * aurender/replays/videos/     videos rendered from them
 * </pre>
 * Everything that needs one of these folders asks here instead of building the path itself.
 */
final class Library {

    enum Kind {
        RECORDINGS("recordings", "recording", "Recordings", "Rec",
                "No recordings yet. Press the start key in a world, then the stop key to save one."),
        REPLAYS("replays", "replay", "Replays", "Replay",
                "No replays yet. Turn on the replay buffer, then press the save replay key in a world.");

        final String folder;
        /** "recording" / "replay", for messages. */
        final String noun;
        /** "Recordings" / "Replays", for headings. */
        final String title;
        /** "Rec" / "Replay": how list names start. */
        final String label;
        /** What an empty list says. */
        final String emptyMessage;

        Kind(String folder, String noun, String title, String label, String emptyMessage) {
            this.folder = folder;
            this.noun = noun;
            this.title = title;
            this.label = label;
            this.emptyMessage = emptyMessage;
        }
    }

    private Library() {
    }

    /** {@code <game folder>/aurender}: temp files, logs and selftest.properties live here. */
    static File root() {
        return mkdirs(new File(FabricLoader.getInstance().getGameDir().toFile(), SubFrameMod.MOD_ID));
    }

    static File logs() {
        return mkdirs(new File(root(), "logs"));
    }

    static File files(Kind kind) {
        return mkdirs(new File(new File(root(), kind.folder), "files"));
    }

    static File videos(Kind kind) {
        return mkdirs(new File(new File(root(), kind.folder), "videos"));
    }

    /** Which kind's files folder this recording or replay is in, or null when it is somewhere else. */
    static Kind kindOf(File file) {
        File parent = file.getAbsoluteFile().getParentFile();
        for (Kind k : Kind.values()) {
            if (parent != null && parent.equals(files(k).getAbsoluteFile())) {
                return k;
            }
        }
        return null;
    }

    /**
     * Where videos rendered from this file go: its kind's videos folder. A file outside both files folders
     * (a path given to SelfTest, say) keeps luka's old behaviour: its videos go next to it.
     */
    static File videosFor(File file) {
        Kind k = kindOf(file);
        return k != null ? videos(k) : file.getAbsoluteFile().getParentFile();
    }

    /** The name without ".sfr". */
    static String baseName(File f) {
        return f.getName().replaceAll("\\.sfr$", "");
    }

    /** The mp4 files and PNG folders this recording's renders produced. */
    static List<File> videosOf(File file) {
        List<File> out = new ArrayList<File>();
        String base = Pattern.quote(baseName(file));
        File[] all = videosFor(file).listFiles();
        if (all != null) {
            for (File v : all) {
                String n = v.getName();
                boolean mp4 = v.isFile() && n.matches(base + "(-\\d+)?\\.mp4");
                boolean png = v.isDirectory() && n.matches(base + "(-\\d+)?-frames");
                if (mp4 || png) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    /** Every recording (or replay) of this kind, newest first by modification time. */
    static List<File> list(Kind kind) {
        List<File> out = new ArrayList<File>();
        File[] all = files(kind).listFiles();
        if (all != null) {
            for (File f : all) {
                if (f.isFile() && f.getName().endsWith(".sfr") && !f.getName().startsWith(".")) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                int c = Long.compare(b.lastModified(), a.lastModified());
                return c != 0 ? c : b.getName().compareTo(a.getName());
            }
        });
        return out;
    }

    /** The newest recording (or replay) of this kind, or null when there is none. */
    static File newest(Kind kind) {
        List<File> all = list(kind);
        return all.isEmpty() ? null : all.get(0);
    }

    /** A file name as Aurender writes it: rec-20261129-105652.sfr (or replay-…), maybe with a -2 for a clash. */
    private static final Pattern STAMPED = Pattern.compile("(?:rec|replay)-(\\d{8}-\\d{6})(?:-\\d+)?");

    /**
     * How a recording or replay is listed on the settings page: "Rec - 29 Nov 10:56 - 12s". A file the player renamed
     * keeps its name ("bedwars clutch - 12s"). {@code seconds} is its length, or null while unknown.
     */
    static String displayName(Kind kind, File file, Long seconds) {
        String base = baseName(file);
        String name = base;
        Matcher m = STAMPED.matcher(base);
        if (m.matches()) {
            try {
                SimpleDateFormat stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
                stamp.setLenient(false); // "month 13" is not a date, so the name stays as it is
                Date when = stamp.parse(m.group(1));
                name = kind.label + " - " + new SimpleDateFormat("d MMM HH:mm", Locale.ENGLISH).format(when);
            } catch (ParseException notADate) {
                // keep the file name
            }
        }
        return seconds == null || seconds < 0 ? name : name + " - " + length(seconds);
    }

    /**
     * The details under a selected list entry: "rec-20261129-105652.sfr  ·  1.2 MB  ·  12s  ·  saved 29 Nov 2026 10:57",
     * then "  ·  OBS audio" when it has an OBS file ("  ·  OBS audio missing" when the sidecar names one that is gone).
     */
    static String details(File file, Long seconds) {
        StringBuilder b = new StringBuilder(file.getName()).append("  \u00b7  ").append(ReplayManagerScreen.bytes(file.length()));
        if (seconds != null && seconds >= 0) {
            b.append("  \u00b7  ").append(length(seconds));
        }
        b.append("  \u00b7  saved ").append(new SimpleDateFormat("d MMM yyyy HH:mm", Locale.ENGLISH).format(new Date(file.lastModified())));
        if (ObsFiles.obsFile(file) != null) {
            b.append("  \u00b7  OBS audio");
        } else if (ObsFiles.missing(file)) {
            b.append("  \u00b7  OBS audio missing");
        }
        return b.toString();
    }

    /** 12s, 4m 05s, 1h 02m. */
    static String length(long seconds) {
        if (seconds < 60) {
            return seconds + "s";
        }
        if (seconds < 3600) {
            return String.format(Locale.ROOT, "%dm %02ds", seconds / 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%dh %02dm", seconds / 3600, seconds % 3600 / 60);
    }

    /** Opens a folder in the system file manager (created first). False when nothing could open it. */
    static boolean openFolder(File d) {
        mkdirs(d);
        try {
            if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop.getDesktop().open(d);
                return true;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            String[] cmd = os.contains("win") ? new String[]{"explorer", d.getAbsolutePath()}
                    : os.contains("mac") ? new String[]{"open", d.getAbsolutePath()} : new String[]{"xdg-open", d.getAbsolutePath()};
            new ProcessBuilder(cmd).start();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static File mkdirs(File d) {
        if (!d.isDirectory() && !d.mkdirs() && !d.isDirectory()) {
            SubFrameMod.LOG.warn("Could not create the folder " + d);
        }
        return d;
    }
}
