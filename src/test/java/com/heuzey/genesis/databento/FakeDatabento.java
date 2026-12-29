package com.heuzey.genesis.databento;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Plays Databento's live server for any number of connections. */
final class FakeDatabento implements AutoCloseable {

    /** Not a real key: the example in Databento's own docs, together with the puzzle. */
    static final String KEY = "db-89s9vCvwDDKPdQJ5Pb30Fyj9mNUM6";
    static final String PUZZLE = "j5pwMHz6vwXruJM4cOwQrQeQE0bImIzT";

    /** One client. */
    static final class Connection {
        private final Socket socket;
        final List<String> requests = new CopyOnWriteArrayList<>();
        volatile boolean started;

        Connection(Socket socket) {
            this.socket = socket;
        }

        synchronized void send(byte[]... parts) throws IOException {
            socket.getOutputStream().write(Dbn.all(parts));
        }

        void drop() throws IOException {
            socket.close();
        }

        boolean isGone() {
            return socket.isClosed();
        }
    }

    final List<Connection> connections = new CopyOnWriteArrayList<>();
    final List<String> logins = new CopyOnWriteArrayList<>();
    /** The answer to a login. */
    volatile String answer = "success=1|session_id=1";
    /** What comes as soon as the data starts, after the header. */
    volatile byte[] first = Dbn.all(Dbn.system(1), Dbn.system(1), Dbn.system(1), Dbn.system(1), Dbn.system(1), Dbn.system(1), Dbn.system(1));
    private final ServerSocket server = new ServerSocket(0, 20, InetAddress.getLoopbackAddress());

    FakeDatabento() throws IOException {
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    Thread.ofVirtual().start(() -> serve(socket));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    InetSocketAddress address() {
        return new InetSocketAddress("127.0.0.1", server.getLocalPort());
    }

    private void serve(Socket socket) {
        Connection c = new Connection(socket);
        try (socket) {
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            c.send(("lsg_version=0.2.0\ncram=" + PUZZLE + "\n").getBytes(StandardCharsets.US_ASCII));
            logins.add(in.readLine());
            c.send((answer + "\n").getBytes(StandardCharsets.US_ASCII));
            connections.add(c);
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                c.requests.add(line);
                if (line.startsWith("start_session")) {
                    c.send(Dbn.header(), first);
                    c.started = true;
                }
            }
        } catch (IOException e) {
            // The client hung up.
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        for (Connection c : connections) {
            c.drop();
        }
    }
}
