package com.heuzey.genesis.net;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A WebSocket that stamps each text message on arrival, then hands it to a separate thread.
 * Slow parsing therefore never distorts the arrival times.
 */
public final class TextSocket implements AutoCloseable {

    public interface Handler {
        void onText(String text, Arrival at);

        /**
         * Called once, when the connection ends for any reason other than {@link #close()}.
         *
         * @param code the server's reason as a number, or 0 if it gave none
         */
        void onLost(String reason, int code);
    }

    private record Item(String text, Arrival at, String lost, int code) {
    }

    private final BlockingQueue<Item> queue = new LinkedBlockingQueue<>();
    private final Thread worker;
    private WebSocket socket;
    private volatile boolean closing;
    private volatile long lastFrameNanos = System.nanoTime();
    private volatile long longestSilenceNanos;

    private TextSocket(String name, Handler handler) {
        worker = Thread.ofPlatform().name(name).daemon().unstarted(() -> deliver(handler));
    }

    public static TextSocket connect(String name, HttpClient http, URI uri, Map<String, String> headers, Handler handler)
            throws Exception {
        TextSocket result = new TextSocket(name, handler);
        WebSocket.Builder builder = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(15));
        headers.forEach(builder::header);
        result.worker.start();
        try {
            result.socket = builder.buildAsync(uri, result.new Listener()).get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            result.worker.interrupt();
            throw e;
        }
        return result;
    }

    /** Never log the text: a login message contains the access token. */
    public synchronized void send(String text) throws Exception {
        socket.sendText(text, true).get(10, TimeUnit.SECONDS);
    }

    /** The longest time with no traffic at all, heartbeats included. A large value means a stalled connection. */
    public Duration longestSilence() {
        return Duration.ofNanos(Math.max(longestSilenceNanos, System.nanoTime() - lastFrameNanos));
    }

    /** How long since anything arrived. */
    public Duration silence() {
        return Duration.ofNanos(System.nanoTime() - lastFrameNanos);
    }

    /** Asks the server for a sign of life. A failure shows up as growing {@link #silence()}. */
    public void ping() {
        socket.sendPing(ByteBuffer.allocate(0));
    }

    @Override
    public void close() {
        closing = true;
        try {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(3, TimeUnit.SECONDS);
        } catch (Exception e) {
            // Already gone; abort below releases it.
        }
        socket.abort();
        worker.interrupt();
    }

    private void deliver(Handler handler) {
        try {
            while (true) {
                Item item = queue.take();
                if (item.lost != null) {
                    handler.onLost(item.lost, item.code);
                    return;
                }
                handler.onText(item.text, item.at);
            }
        } catch (InterruptedException e) {
            // Closed.
        } catch (RuntimeException e) {
            // The message text is left out on purpose: it could hold private data.
            handler.onLost("message handling failed: " + e.getClass().getSimpleName(), 0);
        }
    }

    private void frameSeen() {
        long now = System.nanoTime();
        longestSilenceNanos = Math.max(longestSilenceNanos, now - lastFrameNanos);
        lastFrameNanos = now;
    }

    private void lost(String reason, int code) {
        if (!closing) {
            queue.add(new Item(null, null, reason, code));
        }
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder partial = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            frameSeen();
            partial.append(data);
            if (last) {
                queue.add(new Item(partial.toString(), Arrival.now(), null, 0));
                partial.setLength(0);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
            frameSeen();
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket ws, ByteBuffer message) {
            frameSeen();
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPong(WebSocket ws, ByteBuffer message) {
            frameSeen();
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            lost("closed by server, code " + code + (reason.isEmpty() ? "" : ": " + reason), code);
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            lost("connection error: " + error.getClass().getSimpleName(), 0);
        }
    }
}
