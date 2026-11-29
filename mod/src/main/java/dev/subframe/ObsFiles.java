package dev.subframe;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/**
 * A recording's or replay's OBS file, next to it in the same files folder: {@code <name>.obs.<OBS's extension>}
 * (replay-20261129-105652.obs.mp4), plus a sidecar {@code <name>.sfr.obs} with when OBS was asked and when it
 * finished, which step 3c lines the audio up with. Sidecar keys:
 * <ul>
 *   <li>{@code kind}: replay or recording</li>
 *   <li>{@code file}: the OBS file's name in this folder; {@code original}: where OBS had written it</li>
 *   <li>{@code requestMs}: clock time the save/start request went to OBS</li>
 *   <li>{@code savedMs} (replays): when OBS said the replay buffer was saved</li>
 *   <li>{@code startedMs}, {@code stoppedMs} (recordings): when OBS said its recording started and stopped; -1 = unknown</li>
 *   <li>{@code stopRequestMs} (recordings): when StopRecord went to OBS, where its file ends; -1 = unknown or not sent</li>
 *   <li>{@code byAurender}: Aurender started that OBS recording (always true for replays)</li>
 *   <li>{@code bufferSeconds} (replays): OBS's replay buffer length then; -1 = unknown</li>
 * </ul>
 * The lists go by .sfr, so neither file shows up there on its own; rename and delete take both along.
 */
final class ObsFiles {
    private ObsFiles() {
    }

    static File sidecar(File sfr) {
        return new File(sfr.getPath() + ".obs");
    }

    /** The paired OBS file when it is there, else null. */
    static File obsFile(File sfr) {
        Properties p = read(sfr);
        String name = p == null ? null : p.getProperty("file");
        if (name == null || name.isEmpty()) {
            return null;
        }
        File f = new File(sfr.getParentFile(), name);
        return f.isFile() ? f : null;
    }

    /** The sidecar says there is an OBS file, but it is gone. */
    static boolean missing(File sfr) {
        return sidecar(sfr).isFile() && obsFile(sfr) == null;
    }

    /** The sidecar, or null when there is none (or it can't be read). */
    static Properties read(File sfr) {
        File s = sidecar(sfr);
        if (!s.isFile()) {
            return null;
        }
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(s)) {
            p.load(in);
            return p;
        } catch (IOException e) {
            SubFrameMod.LOG.warn("Could not read " + s, e);
            return null;
        }
    }

    /**
     * Moves OBS's finished file next to {@code sfr} as {@code <name>.obs.<ext>} and writes the sidecar from
     * {@code info} (plus the file names). Returns the moved file.
     */
    static File attach(File sfr, File obs, Properties info) throws IOException {
        if (!obs.isFile()) {
            throw new IOException("OBS's file is not there: " + obs);
        }
        File target = target(sfr, obs.getName());
        move(obs, target);
        info.setProperty("file", target.getName());
        info.setProperty("original", obs.getAbsolutePath());
        write(sfr, info);
        SubFrameMod.LOG.info("OBS file " + obs + " is now " + target.getName());
        return target;
    }

    /** {@code <name>.obs.<ext of obsName>} in sfr's folder. */
    private static File target(File sfr, String obsName) {
        int dot = obsName.lastIndexOf('.');
        String ext = dot > 0 ? obsName.substring(dot) : "";
        return new File(sfr.getParentFile(), Library.baseName(sfr) + ".obs" + ext);
    }

    /** Same filesystem: a rename. Otherwise copy, then delete the original. */
    static void move(File from, File to) throws IOException {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException renameFailed) {
            Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (!from.delete()) {
                SubFrameMod.LOG.warn("Copied OBS's file to " + to + " but could not delete " + from);
            }
        }
    }

    private static void write(File sfr, Properties info) throws IOException {
        File s = sidecar(sfr);
        File tmp = new File(s.getParentFile(), "." + s.getName() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            info.store(out, "Aurender: the OBS file of " + sfr.getName());
        }
        Files.move(tmp.toPath(), s.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /** The recording or replay was renamed from {@code from} to {@code to} (already done): take its OBS file along. */
    static void renamed(File from, File to) {
        Properties p = read(from);
        if (p == null) {
            return;
        }
        try {
            File obs = obsFile(from);
            if (obs != null) {
                File target = target(to, obs.getName());
                if (!target.exists() && obs.renameTo(target)) {
                    p.setProperty("file", target.getName());
                }
            }
            write(to, p);
            if (!sidecar(from).delete()) {
                SubFrameMod.LOG.warn("Could not delete the old OBS sidecar " + sidecar(from));
            }
        } catch (IOException e) {
            SubFrameMod.LOG.warn("Could not rename the OBS file of " + from.getName(), e);
        }
    }

    /** The recording or replay was deleted: its OBS file and sidecar go too. */
    static void deleted(File sfr) {
        File obs = obsFile(sfr);
        if (obs != null && !obs.delete()) {
            SubFrameMod.LOG.warn("Could not delete " + obs);
        }
        sidecar(sfr).delete();
    }
}
