package dev.subframe;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import org.polyfrost.oneconfig.api.notifications.v1.Notifications;

import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Aurender's link to OBS, over obs-websocket v5 (built into OBS 28+) on ws://127.0.0.1:&lt;port&gt;. Everything of the
 * protocol (Hello/Identify, the password scheme, request ids, events, reconnecting) is in here; the rest of Aurender
 * only sees:
 * <ul>
 *   <li>{@link #test}: try the settings once, as a chat line</li>
 *   <li>{@link #onJoin} / {@link #onLeave}: one connection per server connection</li>
 *   <li>{@link #saveReplayBuffer}: OBS saves its replay buffer; {@link ReplaySave#finish} pairs the file with a replay</li>
 *   <li>{@link #startRecording} / {@link #stopRecording}: an OBS recording per Aurender recording</li>
 * </ul>
 * Nothing here runs on the client thread: connecting and recording requests go one after another on the OBS lane
 * (so a split's stop is finished before the next start), replay saves on their own thread.
 */
final class Obs {
    /** Only the Outputs events: RecordStateChanged, ReplayBufferSaved. */
    private static final int EVENTS_OUTPUTS = 1 << 6;
    private static final int CONNECT_MS = 2000, REQUEST_MS = 3000;
    /** How long a replay's sound waits for OBS (story 16). */
    static final long REPLAY_WAIT_MS = 5000;
    /** A finished recording can take a while to be written out. */
    private static final long STOP_WAIT_MS = 30000;
    /** obs-websocket's close code for a wrong (or missing) password; request statuses for an output that isn't running. */
    private static final int AUTH_FAILED = 4009, OUTPUT_NOT_RUNNING = 501, INVALID_RESOURCE_STATE = 604;

    private Obs() {
    }

    // ---- results ------------------------------------------------------------------------------------------------

    /** Why talking to OBS didn't work. */
    static final class ObsException extends Exception {
        enum Why { NOT_RUNNING, PASSWORD, TIMEOUT, GONE, REFUSED }

        final Why why;
        /** obs-websocket's request status code, for REFUSED. */
        final int code;

        ObsException(Why why, int code, String message) {
            super(message);
            this.why = why;
            this.code = code;
        }

        ObsException(Why why, String message) {
            this(why, 0, message);
        }
    }

    // ---- the connection -----------------------------------------------------------------------------------------

    /** One open connection: a reader thread hands responses to their requests and events to {@link #event}. */
    private static final class Connection {
        final int port;
        final String password;
        final ObsSocket ws;
        final String obsVersion;
        final Map<String, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<String, CompletableFuture<JsonObject>>();
        final AtomicLong ids = new AtomicLong();
        volatile boolean alive = true;
        /** OBS's replay buffer length as last read on this connection; -1 = unknown. */
        volatile int bufferSeconds = -1;
        /** "The replay buffer isn't running" was said on this connection (once is enough). */
        volatile boolean toldBufferOff;

        private Connection(int port, String password, ObsSocket ws, String obsVersion) {
            this.port = port;
            this.password = password;
            this.ws = ws;
            this.obsVersion = obsVersion;
        }

        /** Connects and logs in, subscribed to {@code events} (0 = none). Blocking. */
        static Connection open(int port, String password, int events) throws ObsException {
            ObsSocket ws;
            try {
                ws = ObsSocket.open(port, CONNECT_MS);
            } catch (ConnectException e) {
                throw new ObsException(ObsException.Why.NOT_RUNNING, "nothing is listening on port " + port);
            } catch (IOException e) {
                throw new ObsException(ObsException.Why.NOT_RUNNING, "port " + port + ": " + e.getMessage());
            }
            try {
                ws.readTimeout(REQUEST_MS);
                JsonObject hello = message(ws.receive());
                if (op(hello) != 0) {
                    throw new IOException("OBS did not say hello");
                }
                JsonObject d = hello.getAsJsonObject("d");
                JsonObject identify = new JsonObject();
                identify.addProperty("rpcVersion", 1);
                identify.addProperty("eventSubscriptions", events);
                if (d.has("authentication")) {
                    JsonObject a = d.getAsJsonObject("authentication");
                    identify.addProperty("authentication", auth(password, a.get("salt").getAsString(), a.get("challenge").getAsString()));
                }
                ws.send(envelope(1, identify));
                JsonObject identified = message(ws.receive());
                if (op(identified) != 2) {
                    throw new IOException("OBS did not accept the login (op " + op(identified) + ")");
                }
                String version = "";
                if (d.has("obsStudioVersion")) {
                    version = d.get("obsStudioVersion").getAsString();
                } else if (d.has("obsWebSocketVersion")) {
                    version = "websocket " + d.get("obsWebSocketVersion").getAsString();
                }
                ws.readTimeout(0);
                final Connection c = new Connection(port, password, ws, version);
                background("Aurender-OBS-Reader", new Runnable() {
                    public void run() {
                        c.read();
                    }
                });
                return c;
            } catch (ObsSocket.ClosedException e) {
                ws.close();
                if (e.code == AUTH_FAILED) {
                    throw new ObsException(ObsException.Why.PASSWORD, password.isEmpty() ? "OBS wants a password" : "OBS refused the password");
                }
                throw new ObsException(ObsException.Why.GONE, e.getMessage());
            } catch (java.net.SocketTimeoutException e) {
                ws.close();
                throw new ObsException(ObsException.Why.TIMEOUT, "OBS did not answer the login");
            } catch (IOException | RuntimeException e) {
                ws.close();
                throw new ObsException(ObsException.Why.GONE, "logging in to OBS failed: " + e);
            }
        }

        private void read() {
            try {
                while (alive) {
                    JsonObject m = message(ws.receive());
                    int op = op(m);
                    JsonObject d = object(m, "d");
                    if (op == 7) {
                        CompletableFuture<JsonObject> f = pending.remove(string(d, "requestId"));
                        if (f != null) {
                            f.complete(d);
                        }
                    } else if (op == 5) {
                        try {
                            event(string(d, "eventType"), object(d, "eventData"));
                        } catch (RuntimeException e) {
                            SubFrameMod.LOG.error("Handling an OBS event failed", e);
                        }
                    }
                }
            } catch (IOException | RuntimeException e) {
                if (alive) {
                    SubFrameMod.LOG.info("The OBS connection ended: " + e.getMessage());
                }
            } finally {
                close();
            }
        }

        /** Sends a request and waits for its response; a failed request throws REFUSED with OBS's status code. */
        JsonObject request(String type, JsonObject data, long timeoutMs) throws ObsException {
            if (!alive) {
                throw new ObsException(ObsException.Why.GONE, "not connected to OBS");
            }
            String id = "aurender-" + ids.incrementAndGet();
            CompletableFuture<JsonObject> f = new CompletableFuture<JsonObject>();
            pending.put(id, f);
            JsonObject d = new JsonObject();
            d.addProperty("requestType", type);
            d.addProperty("requestId", id);
            if (data != null) {
                d.add("requestData", data);
            }
            try {
                ws.send(envelope(6, d));
                JsonObject r = f.get(timeoutMs, TimeUnit.MILLISECONDS);
                JsonObject status = object(r, "requestStatus");
                if (!bool(status, "result")) {
                    int code = status.has("code") ? status.get("code").getAsInt() : 0;
                    throw new ObsException(ObsException.Why.REFUSED, code, type + ": " + string(status, "comment") + " (" + code + ")");
                }
                return object(r, "responseData");
            } catch (TimeoutException e) {
                throw new ObsException(ObsException.Why.TIMEOUT, type + ": OBS did not answer");
            } catch (ExecutionException e) {
                throw new ObsException(ObsException.Why.GONE, type + ": " + e.getCause().getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ObsException(ObsException.Why.GONE, type + ": interrupted");
            } catch (IOException e) {
                close();
                throw new ObsException(ObsException.Why.GONE, type + ": " + e.getMessage());
            } finally {
                pending.remove(id);
            }
        }

        /** Closes a connection nobody else uses (a test): no one's waiters are told. */
        void closeQuietly() {
            alive = false;
            ws.close();
        }

        void close() {
            boolean was = alive;
            alive = false;
            ws.close();
            for (CompletableFuture<JsonObject> f : pending.values()) {
                f.completeExceptionally(new IOException("the OBS connection ended"));
            }
            pending.clear();
            if (was) {
                lost(this);
            }
        }
    }

    private static JsonObject message(String text) throws IOException {
        JsonElement e = new JsonParser().parse(text);
        if (!e.isJsonObject()) {
            throw new IOException("OBS sent something that isn't a message");
        }
        return e.getAsJsonObject();
    }

    private static int op(JsonObject m) {
        return m.has("op") ? m.get("op").getAsInt() : -1;
    }

    private static String envelope(int op, JsonObject d) {
        JsonObject m = new JsonObject();
        m.addProperty("op", op);
        m.add("d", d);
        return m.toString();
    }

    /** {@code o.key} when it is an object, else an empty one. */
    private static JsonObject object(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
    }

    private static boolean bool(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsBoolean();
    }

    /** Runs {@code r} on a new daemon thread (the game never waits for OBS, and quitting never waits for it). */
    private static void background(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? "" : e.getAsString();
    }

    /** obs-websocket v5: base64(sha256(base64(sha256(password + salt)) + challenge)). */
    static String auth(String password, String salt, String challenge) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            String secret = Base64.getEncoder().encodeToString(sha.digest((password + salt).getBytes(StandardCharsets.UTF_8)));
            return Base64.getEncoder().encodeToString(sha.digest((secret + challenge).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- connection state -----------------------------------------------------------------------------------------

    private static final Object LOCK = new Object();
    /** The open connection, or null. Guarded by LOCK for opening and closing. */
    private static volatile Connection conn;

    /** Port and password to log in with. */
    private static final class Login {
        final int port;
        final String password;
        /** Read from OBS's own websocket settings (the password field was left empty). */
        final boolean fromObs;

        Login(int port, String password, boolean fromObs) {
            this.port = port;
            this.password = password;
            this.fromObs = fromObs;
        }
    }

    /**
     * With the password field empty, OBS's own websocket settings on this PC are used (port and password), so
     * nothing has to be copied over. Otherwise, or when they can't be found, the settings page's port and password.
     */
    private static Login login() {
        if (SubFrameMod.obsPassword.isEmpty()) {
            for (File f : obsConfigFiles()) {
                if (!f.isFile()) {
                    continue;
                }
                try {
                    JsonObject o = message(new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                    int port = o.has("server_port") ? o.get("server_port").getAsInt() : SubFrameMod.obsPort;
                    String password = o.has("auth_required") && !bool(o, "auth_required") ? "" : string(o, "server_password");
                    return new Login(port, password, true);
                } catch (IOException | RuntimeException e) {
                    SubFrameMod.LOG.info("Could not read OBS's websocket settings " + f + ": " + e);
                }
            }
        }
        return new Login(SubFrameMod.obsPort, SubFrameMod.obsPassword, false);
    }

    /** obs-websocket's config.json: Flatpak OBS, then a normal Linux install, Windows and macOS. */
    private static File[] obsConfigFiles() {
        String home = System.getProperty("user.home", "");
        String tail = "obs-studio/plugin_config/obs-websocket/config.json";
        String appData = System.getenv("APPDATA");
        String xdg = System.getenv("XDG_CONFIG_HOME");
        return new File[]{
                new File(home, ".var/app/com.obsproject.Studio/config/" + tail),
                new File(xdg != null && !xdg.isEmpty() ? xdg : home + "/.config", tail),
                new File(appData != null ? appData : home, tail),
                new File(home, "Library/Application Support/" + tail),
        };
    }

    /** Between a server connection's start and end: only then may a new OBS connection be opened. */
    private static volatile boolean inSession;

    /** The connection for the current settings, opened (and checked) if needed. Blocking. */
    private static Connection connection() throws ObsException {
        return connection(false);
    }

    /** {@code evenAfterLeaving}: a recording's stop, queued before the server connection ended, may still reconnect. */
    private static Connection connection(boolean evenAfterLeaving) throws ObsException {
        synchronized (LOCK) {
            Connection c = conn;
            Login login = login();
            if (c != null && c.alive && c.port == login.port && c.password.equals(login.password)) {
                return c;
            }
            if (!inSession && !evenAfterLeaving) {
                throw new ObsException(ObsException.Why.GONE, "not in a world");
            }
            if (c != null) {
                c.close();
            }
            c = Connection.open(login.port, login.password, EVENTS_OUTPUTS);
            conn = c;
            SubFrameMod.LOG.info("Connected to OBS " + c.obsVersion + " on port " + c.port);
            checkReplayBuffer(c);
            return c;
        }
    }

    private static void disconnect() {
        synchronized (LOCK) {
            Connection c = conn;
            conn = null;
            if (c != null) {
                c.close();
            }
        }
    }

    /** A connection ended (from its reader): anyone waiting on its events gives up now instead of timing out. */
    private static void lost(Connection c) {
        CompletableFuture<JsonObject> w = recordWaiter;
        if (w != null) {
            w.completeExceptionally(new IOException("the OBS connection ended"));
        }
        // their ReplayBufferSaved can't come on a new connection
        synchronized (saves) {
            for (ReplaySave s; (s = saves.pollFirst()) != null; ) {
                s.failed("the OBS connection ended");
            }
        }
    }

    /** OBS's replay buffer: its length in seconds (-1 unknown) and whether it is running. */
    private static final class Buffer {
        final int seconds;
        final boolean active;

        Buffer(int seconds, boolean active) {
            this.seconds = seconds;
            this.active = active;
        }
    }

    private static Buffer replayBuffer(Connection c) {
        boolean active;
        try {
            JsonObject s = c.request("GetReplayBufferStatus", null, REQUEST_MS);
            active = bool(s, "outputActive");
        } catch (ObsException e) {
            active = false; // replay buffer turned off in OBS's settings
        }
        int seconds = -1;
        try {
            String mode = profileParameter(c, "Output", "Mode");
            String section = "Advanced".equalsIgnoreCase(mode) ? "AdvOut" : "SimpleOutput";
            String value = profileParameter(c, section, "RecRBTime");
            if (value != null && !value.isEmpty()) {
                seconds = Integer.parseInt(value.trim());
            }
        } catch (ObsException | NumberFormatException e) {
            SubFrameMod.LOG.info("Could not read OBS's replay buffer length: " + e.getMessage());
        }
        c.bufferSeconds = seconds;
        return new Buffer(seconds, active);
    }

    /** A value from OBS's profile settings (basic.ini), or its default when unset; null when there is neither. */
    private static String profileParameter(Connection c, String category, String name) throws ObsException {
        JsonObject d = new JsonObject();
        d.addProperty("parameterCategory", category);
        d.addProperty("parameterName", name);
        JsonObject r = c.request("GetProfileParameter", d, REQUEST_MS);
        String v = string(r, "parameterValue");
        return v.isEmpty() ? string(r, "defaultParameterValue") : v;
    }

    /** Once per connection: a chat line when OBS's replay buffer can't cover Aurender's replays. */
    private static void checkReplayBuffer(Connection c) {
        Buffer b = replayBuffer(c);
        if (!SubFrameMod.replayBuffer) {
            return; // no replays are being saved, so OBS's buffer doesn't matter
        }
        if (!b.active) {
            // Aurender saves replays, so OBS should keep its buffer too: start it (the player wants no extra steps)
            try {
                c.request("StartReplayBuffer", null, REQUEST_MS);
                SubFrameMod.LOG.info("Started OBS's replay buffer");
            } catch (ObsException e) {
                c.toldBufferOff = true;
                note("OBS's replay buffer couldn't be started (turn it on in OBS's Output settings), so replays get no OBS file.");
                SubFrameMod.LOG.info("StartReplayBuffer failed: " + e.getMessage());
            }
        }
        if (b.seconds > 0 && b.seconds < SubFrameMod.replaySeconds) {
            note("OBS's replay buffer is " + b.seconds + " s, shorter than the " + SubFrameMod.replaySeconds
                    + " s replay length, so part of each replay has no OBS audio.");
        }
    }

    // ---- chat ---------------------------------------------------------------------------------------------------

    /** Chat lines waiting for a player to show them to (the connection starts before the world is there). */
    private static final ConcurrentLinkedQueue<String> notes = new ConcurrentLinkedQueue<String>();

    private static void note(String message) {
        SubFrameMod.LOG.info("OBS: " + message);
        notes.add(message);
    }

    /** Client tick: shows waiting chat lines once there is a player. */
    static void tick() {
        if (!notes.isEmpty() && Minecraft.getMinecraft().thePlayer != null) {
            for (String m; (m = notes.poll()) != null; ) {
                Recorder.chat(m);
            }
        }
    }

    // ---- the lane -----------------------------------------------------------------------------------------------

    /** Connecting and recording requests, one after another. */
    private static final ExecutorService lane = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Aurender-OBS");
        t.setDaemon(true);
        return t;
    });

    private static void onLane(final String what, final Runnable task) {
        lane.execute(new Runnable() {
            public void run() {
                try {
                    task.run();
                } catch (Throwable t) {
                    SubFrameMod.problem("OBS " + what, t);
                }
            }
        });
    }

    static boolean enabled() {
        return SubFrameMod.obsEnabled;
    }

    /** A server connection started: connect to OBS (one chat line if that fails) and check its replay buffer. */
    static void onJoin() {
        inSession = true;
        if (!enabled()) {
            return;
        }
        onLane("connect", new Runnable() {
            public void run() {
                try {
                    connection();
                } catch (ObsException e) {
                    SubFrameMod.LOG.info("OBS not reached: " + e.getMessage());
                    note(e.why == ObsException.Why.PASSWORD ? e.getMessage() + ", so there's no OBS audio this session."
                            : "OBS not reached, so there's no OBS audio for now.");
                }
            }
        });
    }

    /** The server connection ended: after any recording stop queued before, close the OBS connection. */
    static void onLeave() {
        inSession = false;
        if (!enabled() && conn == null) {
            return; // OBS off all along: nothing to close (and no OBS thread started)
        }
        onLane("disconnect", new Runnable() {
            public void run() {
                disconnect();
                notes.clear();
            }
        });
    }

    /**
     * OBS or the replay buffer was turned on or off on the settings page. In a world, OBS is connected (and its
     * replay buffer checked and started) now. A new port or password: the next request reconnects.
     */
    static void settingsChanged() {
        if (!enabled() && conn == null) {
            return;
        }
        onLane("settings", new Runnable() {
            public void run() {
                if (!enabled()) {
                    disconnect();
                } else if (inSession) {
                    try {
                        Connection before = conn;
                        Connection c = connection();
                        if (c == before) {
                            checkReplayBuffer(c); // already connected: connection() didn't check it
                        }
                    } catch (ObsException e) {
                        SubFrameMod.LOG.info("OBS not reached: " + e.getMessage());
                    }
                }
            }
        });
    }

    // ---- test ---------------------------------------------------------------------------------------------------

    /** The settings page's Test connection button: one try with the current settings, the answer as one line. */
    static void test() {
        background("Aurender-OBS-Test", new Runnable() {
            public void run() {
                String line;
                boolean ok = false;
                Connection c = null;
                Login login = login();
                int port = login.port;
                try {
                    c = Connection.open(port, login.password, 0); // no events: it must not take a replay's saved event
                    Buffer b = replayBuffer(c);
                    ok = true;
                    line = "Connected to OBS" + (c.obsVersion.isEmpty() ? "" : " " + c.obsVersion)
                            + (login.fromObs ? " (login read from OBS)" : "") + ". Replay buffer: "
                            + (b.seconds > 0 ? b.seconds + " s, " : "") + (b.active ? "running."
                            : SubFrameMod.replayBuffer ? "starts when you join a world." : "not running.");
                } catch (ObsException e) {
                    switch (e.why) {
                        case NOT_RUNNING:
                            line = "OBS not reached on port " + port + ". Is OBS running, with its WebSocket server on?";
                            break;
                        case PASSWORD:
                            line = e.getMessage() + ".";
                            break;
                        default:
                            line = "OBS: " + e.getMessage() + ".";
                    }
                } finally {
                    if (c != null) {
                        c.closeQuietly();
                    }
                }
                tell(ok, line);
            }
        });
    }

    /** In a world: a chat line. In the menus (no chat): a OneConfig notification. */
    private static void tell(final boolean ok, final String line) {
        final Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null) {
            Recorder.chat(line);
            return;
        }
        SubFrameMod.LOG.info(line);
        mc.addScheduledTask(new Runnable() {
            public void run() {
                try {
                    if (ok) {
                        Notifications.success("Aurender", line, 5000L);
                    } else {
                        Notifications.error("Aurender", line, 8000L);
                    }
                } catch (Throwable t) {
                    SubFrameMod.problem("OBS test notification", t);
                }
            }
        });
    }

    // ---- events -------------------------------------------------------------------------------------------------

    private static void event(String type, JsonObject data) {
        long at = System.currentTimeMillis();
        if ("ReplayBufferSaved".equals(type)) {
            ReplaySave s;
            synchronized (saves) {
                s = saves.pollFirst();
            }
            String path = string(data, "savedReplayPath");
            if (s != null) {
                s.arrived(path, at);
            } else {
                SubFrameMod.LOG.info("OBS saved a replay Aurender didn't ask for: " + path);
            }
        } else if ("RecordStateChanged".equals(type)) {
            String state = string(data, "outputState");
            String path = string(data, "outputPath");
            CompletableFuture<JsonObject> w = recordWaiter;
            String want = recordWaiting;
            if (w != null && state.equals(want)) {
                JsonObject r = new JsonObject();
                r.addProperty("path", path);
                r.addProperty("at", at);
                w.complete(r);
            } else if ("OBS_WEBSOCKET_OUTPUT_STOPPED".equals(state)) {
                Link l = recording;
                if (l != null && l.runningOurs()) {
                    // stopped in OBS itself while Aurender's recording runs: the file is finished now
                    l.stopped(path, at);
                    SubFrameMod.LOG.info("OBS's recording was stopped in OBS: " + path);
                }
            }
        }
    }

    // ---- replays ------------------------------------------------------------------------------------------------

    /** Saves waiting for their ReplayBufferSaved event, oldest first (events carry no request id). */
    private static final ArrayDeque<ReplaySave> saves = new ArrayDeque<ReplaySave>();

    /** One press of the save replay key, on OBS's side. */
    static final class ReplaySave {
        /** The key press: the sound waits at most REPLAY_WAIT_MS from here. */
        final long pressMs = System.currentTimeMillis();
        /** When SaveReplayBuffer was sent (after connecting, if that was needed). */
        volatile long requestMs = -1;
        private final CountDownLatch done = new CountDownLatch(1);
        private volatile File obsFile;
        private volatile long savedMs = -1;
        private volatile int bufferSeconds = -1;
        private volatile String failure;
        /** The replay to pair with, once it is saved; set at most once. Guarded by this. */
        private File target;
        private boolean paired;

        void arrived(String path, long at) {
            savedMs = at;
            obsFile = path.isEmpty() ? null : new File(path);
            if (obsFile == null) {
                failure = "OBS gave no file name";
            }
            done.countDown();
            final File replay;
            synchronized (this) {
                replay = paired ? null : target;
                paired |= replay != null;
            }
            if (replay != null && obsFile != null) {
                // OBS answered after the replay gave up waiting: pair it anyway, off the reader thread
                SubFrameMod.LOG.info("OBS saved the replay buffer late; pairing it with " + replay.getName());
                background("Aurender-OBS-Move", new Runnable() {
                    public void run() {
                        pair(replay);
                    }
                });
            }
        }

        void failed(String why) {
            failure = why;
            done.countDown();
        }

        /**
         * The replay is saved: waits until OBS is done too (at most {@link #REPLAY_WAIT_MS} after the key press), then
         * moves OBS's file next to it. True when the replay has its OBS file. If OBS answers later, the file is
         * still paired then.
         */
        boolean finish(File replay) {
            try {
                long left = pressMs + REPLAY_WAIT_MS - System.currentTimeMillis();
                if (left > 0) {
                    done.await(left, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            boolean now;
            synchronized (this) {
                target = replay;
                now = obsFile != null && !paired;
                paired |= now;
            }
            if (now) {
                return pair(replay);
            }
            SubFrameMod.LOG.info("Replay " + replay.getName() + " has no OBS file: "
                    + (failure != null ? failure : "OBS did not save within " + REPLAY_WAIT_MS / 1000 + " s"));
            return false;
        }

        private boolean pair(File replay) {
            Properties p = new Properties();
            p.setProperty("kind", "replay");
            p.setProperty("requestMs", Long.toString(requestMs));
            p.setProperty("savedMs", Long.toString(savedMs));
            p.setProperty("byAurender", "true");
            p.setProperty("bufferSeconds", Integer.toString(bufferSeconds));
            try {
                ObsFiles.attach(replay, obsFile, p);
                return true;
            } catch (IOException e) {
                SubFrameMod.LOG.error("Could not move OBS's replay file next to " + replay.getName(), e);
                return false;
            }
        }
    }

    /** Asks OBS to save its replay buffer, in the background; null when OBS is off. */
    static ReplaySave saveReplayBuffer() {
        if (!enabled()) {
            return null;
        }
        final ReplaySave s = new ReplaySave();
        background("Aurender-OBS-Save", new Runnable() {
            public void run() {
                Connection c;
                try {
                    c = connection();
                } catch (ObsException e) {
                    s.failed(e.getMessage());
                    return;
                }
                synchronized (saves) {
                    // a save OBS never answered can't keep its place for ever
                    for (Iterator<ReplaySave> it = saves.iterator(); it.hasNext(); ) {
                        if (s.pressMs - it.next().pressMs > 60000) {
                            it.remove();
                        }
                    }
                    saves.addLast(s); // before the request, so its event can't come first
                }
                s.bufferSeconds = c.bufferSeconds;
                try {
                    s.requestMs = System.currentTimeMillis();
                    c.request("SaveReplayBuffer", null, REQUEST_MS);
                } catch (ObsException e) {
                    // even when OBS never answered: a stale place in the queue would take the next save's file
                    synchronized (saves) {
                        saves.remove(s);
                    }
                    if ((e.code == INVALID_RESOURCE_STATE || e.code == OUTPUT_NOT_RUNNING) && !c.toldBufferOff) {
                        c.toldBufferOff = true;
                        note("OBS's replay buffer isn't running, so this replay has no OBS file.");
                    }
                    s.failed(e.getMessage());
                    return;
                }
                replayBuffer(c); // while OBS writes the file: the length for the next save, in case it changed
            }
        });
        return s;
    }

    // ---- recordings ---------------------------------------------------------------------------------------------

    /** The OBS side of one Aurender recording. */
    static final class Link {
        final File recording;
        /** Aurender started this OBS recording (false: OBS was busy or unreachable, so there is none to touch). */
        volatile boolean ours;
        volatile long requestMs = -1, startedMs = -1, stopRequestMs = -1, stoppedMs = -1;
        /** OBS's recording has ended (stoppedMs stays -1 when OBS never said when). */
        volatile boolean finished;
        volatile String path;

        Link(File recording) {
            this.recording = recording;
        }

        /** Aurender's OBS recording, still going. */
        boolean runningOurs() {
            return ours && !finished;
        }

        void stopped(String path, long at) {
            this.path = path;
            this.stoppedMs = at;
            this.finished = true;
        }
    }

    /** The Link of the OBS recording Aurender is running now, or null. */
    private static volatile Link recording;
    /** One start or stop at a time waits for its RecordStateChanged state. */
    private static volatile CompletableFuture<JsonObject> recordWaiter;
    private static volatile String recordWaiting;

    static boolean drivesRecordings() {
        return enabled() && SubFrameMod.obsDriveRecordings;
    }

    /** An Aurender recording started: start an OBS recording too, unless OBS already records. Null when off. */
    static Link startRecording(File file) {
        if (!drivesRecordings()) {
            return null;
        }
        hookShutdown();
        final Link l = new Link(file);
        onLane("start recording", new Runnable() {
            public void run() {
                try {
                    Connection c = connection();
                    JsonObject status = c.request("GetRecordStatus", null, REQUEST_MS);
                    if (bool(status, "outputActive")) {
                        SubFrameMod.LOG.info("OBS was already recording, so Aurender leaves it alone (no OBS file for "
                                + l.recording.getName() + ")");
                        return;
                    }
                    CompletableFuture<JsonObject> started = expect("OBS_WEBSOCKET_OUTPUT_STARTED");
                    l.requestMs = System.currentTimeMillis();
                    try {
                        c.request("StartRecord", null, REQUEST_MS);
                        l.ours = true;
                        recording = l;
                        JsonObject e = started.get(10, TimeUnit.SECONDS);
                        l.startedMs = e.get("at").getAsLong();
                        SubFrameMod.LOG.info("OBS recording started for " + l.recording.getName());
                    } finally {
                        recordWaiter = null;
                    }
                } catch (ObsException e) {
                    SubFrameMod.LOG.info("OBS recording not started for " + l.recording.getName() + ": " + e.getMessage());
                } catch (TimeoutException | ExecutionException e) {
                    SubFrameMod.LOG.info("OBS did not say its recording started: " + e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        return l;
    }

    /**
     * An Aurender recording ended: stop its OBS recording (only one Aurender started) and, once OBS has finished the
     * file, move it next to the recording ({@code keep}) or delete it (the recording was thrown away).
     */
    static void stopRecording(final Link l, final boolean keep) {
        if (l == null) {
            return;
        }
        onLane("stop recording", new Runnable() {
            public void run() {
                if (!l.ours) {
                    return;
                }
                try {
                    if (!l.finished) {
                        stopObs(l);
                    }
                } finally {
                    if (recording == l) {
                        recording = null;
                    }
                }
                if (l.path == null || l.path.isEmpty()) {
                    SubFrameMod.LOG.info("OBS gave no file for " + l.recording.getName());
                    return;
                }
                File obs = new File(l.path);
                if (!keep) {
                    if (obs.delete()) {
                        SubFrameMod.LOG.info("Deleted OBS's file of the thrown-away " + l.recording.getName() + ": " + obs);
                    } else {
                        SubFrameMod.LOG.warn("Could not delete OBS's file of the thrown-away recording: " + obs);
                    }
                    return;
                }
                Properties p = new Properties();
                p.setProperty("kind", "recording");
                p.setProperty("requestMs", Long.toString(l.requestMs));
                p.setProperty("startedMs", Long.toString(l.startedMs));
                p.setProperty("stopRequestMs", Long.toString(l.stopRequestMs));
                p.setProperty("stoppedMs", Long.toString(l.stoppedMs));
                p.setProperty("byAurender", "true");
                try {
                    ObsFiles.attach(l.recording, obs, p);
                } catch (IOException e) {
                    SubFrameMod.LOG.error("Could not move OBS's recording next to " + l.recording.getName(), e);
                }
            }
        });
    }

    /** StopRecord, then wait until OBS says the file is finished. */
    private static void stopObs(Link l) {
        try {
            Connection c = connection(true);
            CompletableFuture<JsonObject> stopped = expect("OBS_WEBSOCKET_OUTPUT_STOPPED");
            try {
                l.stopRequestMs = System.currentTimeMillis(); // OBS's file ends here (3c lines the audio up on it)
                JsonObject r = c.request("StopRecord", null, REQUEST_MS);
                String fromResponse = string(r, "outputPath");
                try {
                    JsonObject e = stopped.get(STOP_WAIT_MS, TimeUnit.MILLISECONDS);
                    String path = e.get("path").getAsString();
                    l.stopped(path.isEmpty() ? fromResponse : path, e.get("at").getAsLong());
                } catch (TimeoutException | ExecutionException e) {
                    SubFrameMod.LOG.info("OBS did not say its recording stopped: " + e);
                    l.stopped(fromResponse, -1); // a guessed time would put 3c's audio silently out of sync
                }
            } finally {
                recordWaiter = null;
            }
        } catch (ObsException e) {
            SubFrameMod.LOG.info("OBS recording not stopped for " + l.recording.getName() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static CompletableFuture<JsonObject> expect(String state) {
        CompletableFuture<JsonObject> f = new CompletableFuture<JsonObject>();
        recordWaiting = state;
        recordWaiter = f;
        return f;
    }

    private static volatile boolean shutdownHooked;

    /** Quitting the game while Aurender's OBS recording runs: stop it, so OBS never records on after Aurender. */
    private static void hookShutdown() {
        if (shutdownHooked) {
            return;
        }
        shutdownHooked = true;
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            public void run() {
                Link l = recording;
                Connection c = conn;
                if (l != null && l.runningOurs() && c != null && c.alive) {
                    try {
                        c.request("StopRecord", null, 2000);
                        SubFrameMod.LOG.info("Stopped OBS's recording as the game quit");
                    } catch (ObsException e) {
                        SubFrameMod.LOG.info("Could not stop OBS's recording as the game quit: " + e.getMessage());
                    }
                }
            }
        }, "Aurender-OBS-Shutdown"));
    }
}
