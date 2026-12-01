package dev.aurender;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * What a recording or replay is on disk, and renaming and deleting it as a whole: the .aur, its sound file
 * ({@link SoundFiles}), its .range and .live side files, its logs and the videos rendered from it. The folders are
 * passed in (Library knows where they are), so this works on any folder.
 */
final class ClipFiles {
    /** The logs a clip has: {@code <prefix><name>.log} in the logs folder. */
    private static final String[] LOG_PREFIXES = {"record-", "render-"};

    /** A rename the player has to fix: the message says why. */
    static final class Refused extends Exception {
        Refused(String why) {
            super(why);
        }
    }

    private ClipFiles() {
    }

    /** The typed name as a base name: trimmed, without ".aur". */
    static String clean(String typed) {
        String name = typed.trim();
        return name.endsWith(".aur") ? name.substring(0, name.length() - 4).trim() : name;
    }

    /** Why {@code typed} can't be {@code file}'s new name, or null when it can (its own name can). */
    static String nameProblem(File file, String typed) {
        String name = clean(typed);
        if (name.isEmpty() || !name.matches("[^\\\\/:*?\"<>|]+") || name.startsWith(".")) {
            return "A file name can't have that.";
        }
        if (!name.equals(Library.baseName(file)) && new File(file.getParentFile(), name + ".aur").exists()) {
            return "That name is taken.";
        }
        return null;
    }

    /**
     * Renames the clip and everything that carries its name. Returns the clip's new file ({@code file} itself when the
     * name didn't change).
     */
    static File rename(File file, String typed, File videos, File logs) throws Refused {
        String problem = nameProblem(file, typed);
        if (problem != null) {
            throw new Refused(problem);
        }
        String name = clean(typed);
        String old = Library.baseName(file);
        if (name.equals(old)) {
            return file;
        }
        List<File> rendered = videosOf(file, videos);
        // the recording first (it is what matters), then everything that carries its name
        File target = new File(file.getParentFile(), name + ".aur");
        if (!file.renameTo(target)) {
            throw new Refused("Could not rename the file. Is it open somewhere?");
        }
        moveIfThere(LiveCapture.liveFile(file), LiveCapture.liveFile(target));
        moveIfThere(RenderRange.file(file), RenderRange.file(target));
        SoundFiles.renamed(file, target);
        for (File v : rendered) {
            File to = new File(v.getParentFile(), name + v.getName().substring(old.length()));
            if (!to.exists()) {
                v.renameTo(to);
            }
        }
        for (String log : LOG_PREFIXES) {
            moveIfThere(new File(logs, log + old + ".log"), new File(logs, log + name + ".log"));
        }
        return target;
    }

    /** Deletes the clip, its sound and side files and its logs; with {@code withVideos} also the videos rendered from it. */
    static void delete(File file, boolean withVideos, File videos, File logs) {
        List<File> rendered = withVideos ? videosOf(file, videos) : new ArrayList<File>();
        String base = Library.baseName(file);
        file.delete();
        SoundFiles.deleted(file);
        LiveCapture.liveFile(file).delete();
        RenderRange.file(file).delete();
        for (String log : LOG_PREFIXES) {
            new File(logs, log + base + ".log").delete();
        }
        for (File v : rendered) {
            deleteTree(v);
        }
    }

    /** The mp4 files and PNG folders in {@code videos} that renders of this clip produced. */
    static List<File> videosOf(File file, File videos) {
        List<File> out = new ArrayList<File>();
        String base = Pattern.quote(Library.baseName(file));
        File[] all = videos.listFiles();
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

    /** Bytes in a file, or in everything under a folder. */
    static long sizeOf(File f) {
        if (f.isFile()) {
            return f.length();
        }
        long n = 0;
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                n += sizeOf(k);
            }
        }
        return n;
    }

    /**
     * A cancelled render's unfinished output: the video, or for PNG output its "-frames" folder (named after the video
     * file the render would have written). Nothing else is touched.
     */
    static void deleteOutput(File video, boolean png) {
        if (png) {
            File frames = new File(video.getParentFile(), video.getName().replaceAll("\\.mp4$", "") + "-frames");
            if (frames.isDirectory()) {
                deleteTree(frames);
            }
        } else {
            video.delete();
        }
    }

    private static void moveIfThere(File from, File to) {
        if (from.exists()) {
            from.renameTo(to);
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteTree(k);
            }
        }
        f.delete();
    }
}
