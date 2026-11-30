package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * Ground truth for the diff test (captureLive): while a recording runs, a live frame every {@code liveEveryMs} is
 * saved next to it, as two pictures (the world with the hand, read right after it is drawn, and the finished frame,
 * read at the end of the frame's drawing while the game's framebuffer is still bound) and the values it was drawn with. Each is stamped with its frame's recording time,
 * so the replay finds the same frame however the recording was trimmed. The replay side reads its world picture
 * through the same hook.
 * <p>
 * File: magic, width, height, then per frame {long t, Truth, world RGB, full RGB}, deflated. Written on its own
 * thread; a frame that finds the queue full is skipped, so a slow disk never fills the memory.
 */
final class LiveCapture {
    private static final int MAGIC = 0x4C495632; // "LIV2"
    /** No frames in the first seconds of a recording: chunks are still loading and the replay cannot match that. */
    private static final long SKIP_NS = 3_000_000_000L;

    private static Writer writer;
    /** Far enough back that "now minus it" cannot overflow. */
    private static final long NEVER = Long.MIN_VALUE / 4;
    private static long lastSampleT = NEVER;
    /** This frame is a sample (live), or the replay wants its next world picture. */
    private static boolean liveArmed, replayArmed;
    private static byte[] world, full;
    private static boolean missingLogged;

    private LiveCapture() {
    }

    static File liveFile(File recording) {
        return new File(recording.getPath() + ".live");
    }

    static byte[] readFramebuffer(int w, int h) {
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 3);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, buf);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        byte[] bytes = new byte[w * h * 3];
        buf.get(bytes);
        return bytes;
    }

    private static int width() {
        Framebuffer fb = Minecraft.getMinecraft().getFramebuffer();
        return fb.framebufferWidth;
    }

    private static int height() {
        Framebuffer fb = Minecraft.getMinecraft().getFramebuffer();
        return fb.framebufferHeight;
    }

    // ---- live side (client thread) ----

    /** Start of a live frame (Recorder): decides whether this frame is saved. */
    static void startFrame(boolean recording, long takeStartT, long now) {
        world = full = null;
        liveArmed = recording && now - takeStartT >= SKIP_NS && now - lastSampleT >= AurenderMod.liveEveryMs * 1_000_000L;
    }

    /** Right after the world is drawn: the world picture, live or in the replay. */
    static void worldDrawn() {
        if (liveArmed || replayArmed) {
            world = readFramebuffer(width(), height());
        }
    }

    /** At the end of a live frame's drawing, with the game's framebuffer still bound: the finished picture. */
    static void frameFinished() {
        if (liveArmed && Replay.active == null) {
            full = readFramebuffer(width(), height());
        }
    }

    /** This frame is being saved for the diff test (the recorder then keeps its camera sample too). */
    static boolean liveArmed() {
        return liveArmed;
    }

    /** End of the live frame (Recorder), with its recording time and what it was drawn with. */
    static void endFrame(File recording, long t, FrameDiff.Truth truth) {
        if (!liveArmed) {
            return;
        }
        liveArmed = false;
        if (world == null || full == null) {
            // no world drawn this frame (a screen without a world), or a client that draws past the hooks
            if (!missingLogged) {
                missingLogged = true;
                AurenderMod.LOG.warn("Live capture: a frame had no " + (world == null ? "world picture" : "") + (world == null && full == null ? " and no " : "")
                        + (full == null ? "finished picture" : "") + "; such frames are not saved");
            }
            return;
        }
        lastSampleT = t;
        try {
            if (writer == null) {
                writer = new Writer(liveFile(recording), width(), height());
            }
            writer.offer(t, truth, world, full);
        } catch (IOException e) {
            AurenderMod.LOG.error("Live capture failed", e);
            close();
        }
        world = full = null;
    }

    /** The recording ended: everything queued is written before this returns, so the diff can read the file. */
    static void close() {
        liveArmed = false;
        lastSampleT = NEVER;
        if (writer != null) {
            writer.close();
            writer = null;
        }
    }

    // ---- replay side ----

    /** The next draw's world picture is wanted (diff test). */
    static void armReplay() {
        world = null;
        replayArmed = true;
    }

    /** The world picture of the last draw since {@link #armReplay}, or null. */
    static byte[] takeReplayWorld() {
        replayArmed = false;
        byte[] w = world;
        world = null;
        return w;
    }

    /** One saved live frame. */
    static final class Sample {
        long t;
        FrameDiff.Truth truth;
        FrameDiff.Shot shot;
    }

    /** Reads a live file one frame at a time (a long recording's frames do not fit in memory). */
    static final class Reader {
        private final DataInputStream in;
        final int w, h;

        Reader(File recording) throws IOException {
            in = new DataInputStream(new BufferedInputStream(new InflaterInputStream(new FileInputStream(liveFile(recording)), new java.util.zip.Inflater(), 1 << 16), 1 << 20));
            if (in.readInt() != MAGIC) {
                in.close();
                throw new IOException("not a live capture file of this version: record it again with captureLive on");
            }
            w = in.readInt();
            h = in.readInt();
        }

        /** The next frame, or null at the end. */
        Sample next() throws IOException {
            Sample s = new Sample();
            try {
                s.t = in.readLong();
            } catch (EOFException end) {
                return null;
            }
            s.truth = FrameDiff.Truth.read(in);
            byte[] wo = new byte[w * h * 3], fu = new byte[w * h * 3];
            in.readFully(wo);
            in.readFully(fu);
            s.shot = new FrameDiff.Shot(wo, fu);
            return s;
        }

        void close() {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Deflates and writes on its own thread, a few frames queued at most. */
    private static final class Writer {
        private static final Object END = new Object();
        private final ArrayBlockingQueue<Object> queue = new ArrayBlockingQueue<Object>(6);
        private final Thread thread;
        private final DataOutputStream out;
        private int skipped, written;

        Writer(File f, int w, int h) throws IOException {
            out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(new FileOutputStream(f), new Deflater(1), 1 << 16), 1 << 20));
            out.writeInt(MAGIC);
            out.writeInt(w);
            out.writeInt(h);
            thread = new Thread(new Runnable() {
                public void run() {
                    loop();
                }
            }, "Aurender-LiveCapture");
            thread.setDaemon(true);
            thread.start();
        }

        void offer(long t, FrameDiff.Truth truth, byte[] world, byte[] full) {
            Sample s = new Sample();
            s.t = t;
            s.truth = truth;
            s.shot = new FrameDiff.Shot(world, full);
            if (!queue.offer(s)) {
                skipped++;
            }
        }

        private void loop() {
            try {
                while (true) {
                    Object o = queue.take();
                    if (o == END) {
                        break;
                    }
                    Sample s = (Sample) o;
                    out.writeLong(s.t);
                    s.truth.write(out);
                    out.write(s.shot.world);
                    out.write(s.shot.full);
                    written++;
                }
            } catch (Exception e) {
                AurenderMod.LOG.error("Writing the live frames failed", e);
            } finally {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        }

        void close() {
            try {
                // a writer that failed has stopped taking from the queue: never wait for it to make room
                if (thread.isAlive() && queue.offer(END, 60, java.util.concurrent.TimeUnit.SECONDS)) {
                    thread.join(60000);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            AurenderMod.LOG.info("Live capture: " + written + " frames saved" + (skipped > 0 ? ", " + skipped + " skipped (the disk was behind)" : ""));
        }
    }
}
