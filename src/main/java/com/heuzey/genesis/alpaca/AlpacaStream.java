package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.TextSocket;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** One of Alpaca's streams: trades and quotes, or news. Most accounts may hold one connection to each at a time. */
public final class AlpacaStream implements KeptConnection.Stream {

    public static final URI BASE = URI.create("wss://stream.data.alpaca.markets/v2/");
    public static final String KEY_ID = "alpaca-key-id";
    public static final String SECRET = "alpaca-secret-key";

    /** Alpaca refused a request. */
    public static final class Rejected extends IOException {
        private final int code;

        Rejected(String step, int code, String message) {
            super("Alpaca " + step + " failed: code " + code + ", " + message);
            this.code = code;
        }

        /** True when trying again cannot help: wrong keys, a bad symbol, or a feed this account does not have. */
        public boolean permanent() {
            return code == 400 || code == 402 || code == 405 || code == 409 || code == 410;
        }
    }

    private static final class ErrorMessage extends IOException {
        private final int code;

        ErrorMessage(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    public interface Listener {
        /** @param type Alpaca's message type: {@code t} trade, {@code q} quote, {@code c} correction, {@code x} cancel, {@code n} news */
        void onData(String type, JsonNode message, Arrival at);

        void onLost(String reason);
    }

    private final List<String> channels;
    private final Listener listener;
    private final CompletableFuture<Void> authenticated = new CompletableFuture<>();
    private volatile CompletableFuture<Void> subscription = new CompletableFuture<>();
    private TextSocket socket;

    private AlpacaStream(List<String> channels, Listener listener) {
        this.channels = channels;
        this.listener = listener;
    }

    /** @param feed {@code iex}, {@code sip} or {@code test} */
    public static AlpacaStream connect(HttpClient http, URI base, String feed, SecretStore secrets,
                                       Listener listener) throws Exception {
        return connect(http, base.resolve(feed), List.of("trades", "quotes"), secrets, listener);
    }

    /** New articles as they are published. */
    public static AlpacaStream news(HttpClient http, URI base, SecretStore secrets, Listener listener) throws Exception {
        return connect(http, base.resolve("/v1beta1/news"), List.of("news"), secrets, listener);
    }

    private static AlpacaStream connect(HttpClient http, URI address, List<String> channels, SecretStore secrets, Listener listener) throws Exception {
        Supplier<SecretStore.Missing> missing = () -> new SecretStore.Missing("No Alpaca keys stored");
        String keyId = secrets.read(KEY_ID).orElseThrow(missing);
        String secret = secrets.read(SECRET).orElseThrow(missing);
        AlpacaStream stream = new AlpacaStream(channels, listener);
        stream.socket = TextSocket.connect("alpaca-" + channels.getFirst(), http, address,
                Map.of("APCA-API-KEY-ID", keyId, "APCA-API-SECRET-KEY", secret), stream.new Receiver());
        try {
            await(stream.authenticated, "login");
        } catch (Exception e) {
            stream.close();
            throw e;
        }
        return stream;
    }

    /** Alpaca adds corrections and cancels for a symbol's trades by itself. */
    public void subscribe(String symbol) throws Exception {
        change("subscribe", symbol);
    }

    public void unsubscribe(String symbol) throws Exception {
        change("unsubscribe", symbol);
    }

    private synchronized void change(String action, String symbol) throws Exception {
        CompletableFuture<Void> answer = new CompletableFuture<>();
        subscription = answer;
        ObjectNode request = Json.MAPPER.createObjectNode().put("action", action);
        channels.forEach(c -> request.putArray(c).add(symbol));
        socket.send(request.toString());
        await(answer, action);
    }

    public Duration longestSilence() {
        return socket.longestSilence();
    }

    @Override
    public Duration silence() {
        return socket.silence();
    }

    @Override
    public void ping() {
        socket.ping();
    }

    @Override
    public void close() {
        socket.close();
    }

    private static void await(CompletableFuture<Void> step, String name) throws Exception {
        try {
            step.get(15, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ErrorMessage m) {
                throw new Rejected(name, m.code, m.getMessage());
            }
            throw new IOException("Alpaca " + name + " failed: " + e.getCause().getMessage());
        } catch (TimeoutException e) {
            throw new IOException("Alpaca " + name + " got no answer");
        }
    }

    private final class Receiver implements TextSocket.Handler {

        @Override
        public void onText(String text, Arrival at) {
            for (JsonNode message : Json.MAPPER.readTree(text)) {
                String type = message.path("T").asString("");
                switch (type) {
                    case "success" -> {
                        if (message.path("msg").asString("").equals("authenticated")) {
                            authenticated.complete(null);
                        }
                    }
                    case "subscription" -> subscription.complete(null);
                    case "error" -> fail(new ErrorMessage(message.path("code").asInt(0), message.path("msg").asString("")));
                    default -> listener.onData(type, message, at);
                }
            }
        }

        @Override
        public void onLost(String reason, int code) {
            fail(new IOException(reason));
            listener.onLost(reason);
        }

        private void fail(IOException e) {
            authenticated.completeExceptionally(e);
            subscription.completeExceptionally(e);
        }
    }
}
