package dev.subframe;

import net.fabricmc.loader.api.FabricLoader;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Where Aurender keeps things, in the game folder:
 * <pre>
 * aurender/                 temp and spool files, logs/, selftest.properties
 * aurender/recordings/files/   recordings (rec-*.sfr, plus their .range/.live side files)
 * aurender/recordings/videos/  videos rendered from them
 * aurender/replays/files/      replays (short clips from the save-replay key)
 * aurender/replays/videos/     videos rendered from them
 * </pre>
 * Everything that needs one of these folders asks here instead of building the path itself.
 */
final class Library {
    static final int PAGE_SIZE = 10;

    enum Kind {
        RECORDINGS("recordings", "recording", "Recordings",
                "No recordings yet. Press the start key in a world, then the stop key to save one."),
        REPLAYS("replays", "replay", "Replays",
                "No replays yet. They will appear here once the save-replay key exists.");

        final String folder;
        /** "recording" / "replay", for messages. */
        final String noun;
        /** "Recordings" / "Replays", for headings. */
        final String title;
        /** What an empty list says. */
        final String emptyMessage;

        Kind(String folder, String noun, String title, String emptyMessage) {
            this.folder = folder;
            this.noun = noun;
            this.title = title;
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

    /** How many pages {@code count} entries fill; at least 1, so an empty list is "page 1 of 1". */
    static int pageCount(int count) {
        return Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    /** The entries on one page (0 = the newest {@value #PAGE_SIZE}); a page past the end is clamped to the last. */
    static <T> List<T> page(List<T> all, int page) {
        int p = clampPage(page, all.size());
        int from = p * PAGE_SIZE;
        return new ArrayList<T>(all.subList(from, Math.min(all.size(), from + PAGE_SIZE)));
    }

    static int clampPage(int page, int count) {
        return Math.max(0, Math.min(page, pageCount(count) - 1));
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
