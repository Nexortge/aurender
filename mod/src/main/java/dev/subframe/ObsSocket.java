package dev.subframe;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/**
 * Just enough of a WebSocket client (RFC 6455) to talk to obs-websocket on this PC: the upgrade handshake, masked
 * text frames out, unmasked frames in (fragments joined), ping/pong and close. Local only, so no TLS. One thread may
 * read while others send.
 */
final class ObsSocket implements Closeable {
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** The other side closed the connection; {@code code} is its close code (obs-websocket: 4009 = wrong password). */
    static final class ClosedException extends IOException {
        final int code;

        ClosedException(int code, String reason) {
            super("closed by OBS (" + code + (reason.isEmpty() ? "" : ": " + reason) + ")");
            this.code = code;
        }
    }

    private final Socket socket;
    private final InputStream in;
    private final OutputStream out;
    private volatile boolean closeSent;

    private ObsSocket(Socket socket) throws IOException {
        this.socket = socket;
        this.in = new BufferedInputStream(socket.getInputStream());
        this.out = new BufferedOutputStream(socket.getOutputStream());
    }

    /** Connects to ws://127.0.0.1:port/ with obs-websocket's JSON subprotocol. */
    static ObsSocket open(int port, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", port), timeoutMs);
            s.setTcpNoDelay(true);
            s.setSoTimeout(timeoutMs);
            ObsSocket ws = new ObsSocket(s);
            ws.handshake(port);
            return ws;
        } catch (IOException | RuntimeException e) {
            try {
                s.close();
            } catch (IOException ignored) {
                // already failing
            }
            throw e;
        }
    }

    private void handshake(int port) throws IOException {
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        String key = Base64.getEncoder().encodeToString(nonce);
        String request = "GET / HTTP/1.1\r\n"
                + "Host: 127.0.0.1:" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "Sec-WebSocket-Protocol: obswebsocket.json\r\n"
                + "\r\n";
        out.write(request.getBytes(StandardCharsets.US_ASCII));
        out.flush();
        String status = line();
        if (!status.startsWith("HTTP/1.1 101")) {
            throw new IOException("not a WebSocket server (" + status + ")");
        }
        String accept = null;
        for (String h = line(); !h.isEmpty(); h = line()) {
            int colon = h.indexOf(':');
            if (colon > 0 && h.substring(0, colon).trim().toLowerCase(Locale.ROOT).equals("sec-websocket-accept")) {
                accept = h.substring(colon + 1).trim();
            }
        }
        String expected;
        try {
            expected = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + GUID).getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        if (!expected.equals(accept)) {
            throw new IOException("the WebSocket handshake did not check out");
        }
    }

    /** One header line, without its CRLF. */
    private String line() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (true) {
            int c = in.read();
            if (c < 0) {
                throw new EOFException("connection closed during the handshake");
            }
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                b.write(c);
            }
            if (b.size() > 8192) {
                throw new IOException("handshake line too long");
            }
        }
        return new String(b.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    /** How long {@link #receive} may wait for data; 0 = for ever. */
    void readTimeout(int ms) throws IOException {
        socket.setSoTimeout(ms);
    }

    void send(String text) throws IOException {
        frame(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    private synchronized void frame(int opcode, byte[] payload) throws IOException {
        int n = payload.length;
        out.write(0x80 | opcode); // FIN: never fragmented
        if (n < 126) {
            out.write(0x80 | n); // mask bit: a client always masks
        } else if (n < 65536) {
            out.write(0x80 | 126);
            out.write(n >>> 8);
            out.write(n);
        } else {
            out.write(0x80 | 127);
            for (int shift = 56; shift >= 0; shift -= 8) {
                out.write((int) ((long) n >>> shift));
            }
        }
        byte[] mask = new byte[4];
        RANDOM.nextBytes(mask);
        out.write(mask);
        byte[] masked = new byte[n];
        for (int i = 0; i < n; i++) {
            masked[i] = (byte) (payload[i] ^ mask[i & 3]);
        }
        out.write(masked);
        out.flush();
    }

    /** The next text message. Pings are answered on the way; a close throws {@link ClosedException}. */
    String receive() throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        boolean inText = false;
        while (true) {
            int b0 = read();
            int b1 = read();
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            long len = b1 & 0x7F;
            if (len == 126) {
                len = (read() << 8) | read();
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) {
                    len = (len << 8) | read();
                }
            }
            if (len < 0 || len > 64L << 20) {
                throw new IOException("WebSocket frame too large: " + len);
            }
            byte[] mask = null;
            if ((b1 & 0x80) != 0) {
                mask = new byte[4];
                readFully(mask);
            }
            byte[] payload = new byte[(int) len];
            readFully(payload);
            if (mask != null) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i & 3];
                }
            }
            switch (opcode) {
                case 0x9: // ping
                    frame(0xA, payload);
                    break;
                case 0xA: // pong
                    break;
                case 0x8: { // close
                    int code = payload.length >= 2 ? ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF) : 1005;
                    String reason = payload.length > 2 ? new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8) : "";
                    sendClose();
                    throw new ClosedException(code, reason);
                }
                case 0x1: // text
                case 0x0: // continuation
                    if (opcode == 0x1) {
                        message.reset();
                        inText = true;
                    }
                    if (inText) {
                        message.write(payload);
                        if (fin) {
                            return new String(message.toByteArray(), StandardCharsets.UTF_8);
                        }
                    }
                    break;
                default: // binary: obs-websocket's JSON protocol never sends it
                    inText = false;
                    break;
            }
        }
    }

    private int read() throws IOException {
        int c = in.read();
        if (c < 0) {
            throw new EOFException("OBS closed the connection");
        }
        return c;
    }

    private void readFully(byte[] b) throws IOException {
        int at = 0;
        while (at < b.length) {
            int n = in.read(b, at, b.length - at);
            if (n < 0) {
                throw new EOFException("OBS closed the connection");
            }
            at += n;
        }
    }

    private void sendClose() {
        if (closeSent) {
            return;
        }
        closeSent = true;
        try {
            frame(0x8, new byte[]{0x03, (byte) 0xE8}); // 1000: normal
        } catch (IOException ignored) {
            // the socket is going anyway
        }
    }

    @Override
    public void close() {
        sendClose();
        try {
            socket.close();
        } catch (IOException ignored) {
            // nothing left to do
        }
    }
}
