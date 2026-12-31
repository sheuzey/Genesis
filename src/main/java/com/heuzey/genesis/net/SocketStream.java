package com.heuzey.genesis.net;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

/** A provider's stream over one {@link TextSocket}. */
public abstract class SocketStream implements AutoCloseable {

    private TextSocket socket;

    /** Call this once, before anything else. The handler can hear from the server before it returns. */
    protected final void open(String name, HttpClient http, URI address, Map<String, String> headers, TextSocket.Handler handler) throws Exception {
        socket = TextSocket.connect(name, http, address, headers, handler);
    }

    protected final void send(String text) throws Exception {
        socket.send(text);
    }

    /** Asks the server for a sign of life. */
    public final void ping() {
        socket.ping();
    }

    /** How long since anything arrived. */
    public final Duration silence() {
        return socket.silence();
    }

    /** Whether the server answers {@link #ping}, so that {@link #silence} means trouble. */
    public final boolean answersPings() {
        return socket.answersPings();
    }

    @Override
    public final void close() {
        socket.close();
    }
}
