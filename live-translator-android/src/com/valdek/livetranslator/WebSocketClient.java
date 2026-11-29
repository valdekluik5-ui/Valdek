package com.valdek.livetranslator;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Minimal RFC 6455 WebSocket client (text + binary messages, ping/pong, close). No external libraries. */
final class WebSocketClient {
    interface Listener {
        void onOpen();
        void onMessage(String text);          // text frames, and binary frames decoded as UTF-8
        void onClose(int code, String reason); // also called on network errors (code 1006)
    }

    private final String host, path;
    private final int port;
    private final boolean tls;
    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private Socket socket;
    private OutputStream out;
    private volatile boolean closed;

    /** url: ws://host[:port]/path or wss://host[:port]/path */
    WebSocketClient(String url, Listener listener) {
        this.listener = listener;
        tls = url.startsWith("wss://");
        String rest = url.substring(tls ? 6 : 5);
        int slash = rest.indexOf('/');
        String hostPort = slash < 0 ? rest : rest.substring(0, slash);
        path = slash < 0 ? "/" : rest.substring(slash);
        int colon = hostPort.indexOf(':');
        host = colon < 0 ? hostPort : hostPort.substring(0, colon);
        port = colon < 0 ? (tls ? 443 : 80) : Integer.parseInt(hostPort.substring(colon + 1));
    }

    /** Connects on a background thread; events arrive on that thread. */
    void connect() {
        Thread t = new Thread(new Runnable() { @Override public void run() { runLoop(); } }, "websocket");
        t.setDaemon(true);
        t.start();
    }

    private void runLoop() {
        int code = 1006;
        String reason = "connection lost";
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), 10000);
            if (tls) {
                SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(s, host, port, true);
                ssl.startHandshake();
                // plain SSLSockets don't check the certificate's hostname: do it, like HTTPS does
                if (!javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
                    ssl.close();
                    throw new IOException("certificate does not match " + host);
                }
                s = ssl;
            }
            s.setTcpNoDelay(true);
            socket = s;
            out = s.getOutputStream();
            InputStream in = new BufferedInputStream(s.getInputStream());

            byte[] keyBytes = new byte[16];
            random.nextBytes(keyBytes);
            String req = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + host + (port == 443 || port == 80 ? "" : ":" + port) + "\r\n"
                    + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + Base64.getEncoder().encodeToString(keyBytes) + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n\r\n";
            synchronized (this) { out.write(req.getBytes(StandardCharsets.US_ASCII)); out.flush(); }

            String status = readHttpHead(in);
            if (!status.startsWith("HTTP/1.1 101") && !status.startsWith("HTTP/1.0 101")) {
                throw new IOException("Server refused: " + status.split("\r\n")[0]);
            }
            listener.onOpen();

            ByteArrayOutputStream message = new ByteArrayOutputStream();
            while (!closed) {
                int b0 = in.read(), b1 = in.read();
                if (b0 < 0 || b1 < 0) throw new EOFException();
                boolean fin = (b0 & 0x80) != 0;
                int opcode = b0 & 0x0f;
                long len = b1 & 0x7f;
                if (len == 126) len = (readByte(in) << 8) | readByte(in);
                else if (len == 127) { len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | readByte(in); }
                byte[] mask = null;
                if ((b1 & 0x80) != 0) { mask = new byte[4]; readFully(in, mask); }
                if (len > 64L * 1024 * 1024) throw new IOException("frame too large");
                byte[] payload = new byte[(int) len];
                readFully(in, payload);
                if (mask != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];

                if (opcode == 0x8) {            // close
                    code = payload.length >= 2 ? ((payload[0] & 0xff) << 8) | (payload[1] & 0xff) : 1005;
                    reason = payload.length > 2 ? new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8) : "";
                    sendFrame(0x8, payload);
                    break;
                } else if (opcode == 0x9) {     // ping
                    sendFrame(0xA, payload);
                } else if (opcode == 0xA) {     // pong
                    // ignore
                } else {                        // text (1), binary (2) or continuation (0)
                    message.write(payload);
                    if (fin) {
                        String text = new String(message.toByteArray(), StandardCharsets.UTF_8);
                        message.reset();
                        listener.onMessage(text);
                    }
                }
            }
        } catch (Exception e) {
            if (!closed) reason = e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            closed = true;
            try { if (socket != null) socket.close(); } catch (IOException ignored) { }
            listener.onClose(code, reason);
        }
    }

    boolean isOpen() { return out != null && !closed; }

    /** Sends a text message. Safe to call from any thread. Returns false if the socket is not open. */
    boolean send(String text) {
        if (!isOpen()) return false;
        try { sendFrame(0x1, text.getBytes(StandardCharsets.UTF_8)); return true; }
        catch (IOException e) { close(); return false; }
    }

    void close() {
        if (closed) return;
        try { sendFrame(0x8, new byte[] { 0x03, (byte) 0xe8 }); } catch (Exception ignored) { }
        closed = true;
        try { if (socket != null) socket.close(); } catch (IOException ignored) { }
    }

    private synchronized void sendFrame(int opcode, byte[] payload) throws IOException {
        if (out == null) throw new IOException("not connected");
        int len = payload.length;
        int headerLen = 2 + (len < 126 ? 0 : len < 65536 ? 2 : 8) + 4;
        byte[] frame = new byte[headerLen + len];
        frame[0] = (byte) (0x80 | opcode);
        int p = 2;
        if (len < 126) {
            frame[1] = (byte) (0x80 | len);
        } else if (len < 65536) {
            frame[1] = (byte) (0x80 | 126);
            frame[p++] = (byte) (len >> 8); frame[p++] = (byte) len;
        } else {
            frame[1] = (byte) (0x80 | 127);
            for (int i = 7; i >= 0; i--) frame[p++] = (byte) (i >= 4 ? 0 : (len >>> (8 * i)));
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        System.arraycopy(mask, 0, frame, p, 4);
        p += 4;
        for (int i = 0; i < len; i++) frame[p + i] = (byte) (payload[i] ^ mask[i & 3]);
        out.write(frame);
        out.flush();
    }

    private static String readHttpHead(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0, b;
        while ((b = in.read()) >= 0) {
            head.write(b);
            matched = (b == '\r' || b == '\n') ? (((matched == 0 || matched == 2) && b == '\r') || ((matched == 1 || matched == 3) && b == '\n') ? matched + 1 : (b == '\r' ? 1 : 0)) : 0;
            if (matched == 4) return head.toString("ISO-8859-1");
            if (head.size() > 16384) break;
        }
        throw new EOFException("no HTTP response");
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException();
        return b;
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new EOFException();
            off += n;
        }
    }
}
