package com.heuzey.genesis.testing;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/** Just enough of the WebSocket protocol to play a stream for one client. */
public final class FakeWebSocketServer implements AutoCloseable {

    public interface Script {
        void connected(Connection c, String requestHead) throws Exception;

        void received(Connection c, String text) throws Exception;
    }

    public static final class Connection {
        private final OutputStream out;
        private final Socket socket;

        Connection(Socket socket) throws IOException {
            this.socket = socket;
            this.out = socket.getOutputStream();
        }

        public synchronized void send(String text) throws IOException {
            byte[] data = text.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x81);
            if (data.length < 126) {
                frame.write(data.length);
            } else {
                frame.write(126);
                frame.write(data.length >> 8);
                frame.write(data.length);
            }
            frame.write(data);
            out.write(frame.toByteArray());
            out.flush();
        }

        private synchronized void pong(byte[] data) throws IOException {
            out.write(new byte[]{(byte) 0x8a, (byte) data.length});
            out.write(data);
            out.flush();
        }

        /** Ends the connection with a reason. */
        public synchronized void close(int code) throws IOException {
            out.write(new byte[]{(byte) 0x88, 2, (byte) (code >> 8), (byte) code});
            out.flush();
        }

        public void drop() throws IOException {
            socket.close();
        }
    }

    private volatile boolean answersPings = true;
    private final ServerSocket server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());

    public FakeWebSocketServer(Script script) throws IOException {
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    Thread.ofVirtual().start(() -> serve(socket, script));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    public URI uri(String path) {
        return URI.create("ws://127.0.0.1:" + server.getLocalPort() + path);
    }

    /** Off for a server that hangs while its connection stays open. */
    public void answersPings(boolean on) {
        answersPings = on;
    }

    private void serve(Socket socket, Script script) {
        try (socket) {
            DataInputStream in = new DataInputStream(socket.getInputStream());
            StringBuilder head = new StringBuilder();
            while (head.indexOf("\r\n\r\n") < 0) {
                head.append((char) in.readUnsignedByte());
            }
            String key = head.toString().lines().filter(l -> l.toLowerCase().startsWith("sec-websocket-key:"))
                    .findFirst().orElseThrow().split(":", 2)[1].strip();
            String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
            Connection c = new Connection(socket);
            c.out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                    + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            script.connected(c, head.toString());
            while (true) {
                int opcode = in.readUnsignedByte() & 0x0f;
                int length = in.readUnsignedByte() & 0x7f;
                if (length == 126) {
                    length = in.readUnsignedShort();
                }
                byte[] mask = in.readNBytes(4);
                byte[] data = in.readNBytes(length);
                for (int i = 0; i < data.length; i++) {
                    data[i] ^= mask[i % 4];
                }
                if (opcode == 8) {
                    return;
                }
                if (opcode == 9 && answersPings) {
                    c.pong(data);
                }
                if (opcode == 1) {
                    script.received(c, new String(data, StandardCharsets.UTF_8));
                }
            }
        } catch (Exception e) {
            // The client left, or the script dropped it.
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
