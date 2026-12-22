package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.TextSocket;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Alpaca's trade and quote stream. Most accounts may hold one connection at a time. */
public final class AlpacaStream implements AutoCloseable {

    public static final URI BASE = URI.create("wss://stream.data.alpaca.markets/v2/");
    public static final String KEY_ID = "alpaca-key-id";
    public static final String SECRET = "alpaca-secret-key";

    public interface Listener {
        /** @param type Alpaca's message type: {@code t} trade, {@code q} quote, {@code c} correction, {@code x} cancel */
        void onData(String type, JsonNode message, Arrival at);

        void onLost(String reason);
    }

    private final Listener listener;
    private final CompletableFuture<Void> authenticated = new CompletableFuture<>();
    private final CompletableFuture<Void> subscribed = new CompletableFuture<>();
    private TextSocket socket;

    private AlpacaStream(Listener listener) {
        this.listener = listener;
    }

    /** @param feed {@code iex}, {@code sip} or {@code test} */
    public static AlpacaStream connect(HttpClient http, URI base, String feed, String keyId, String secret,
                                       String symbol, Listener listener) throws Exception {
        AlpacaStream stream = new AlpacaStream(listener);
        stream.socket = TextSocket.connect("alpaca-stream", http, base.resolve(feed),
                Map.of("APCA-API-KEY-ID", keyId, "APCA-API-SECRET-KEY", secret), stream.new Receiver());
        try {
            await(stream.authenticated, "login");
            ObjectNode request = Json.MAPPER.createObjectNode().put("action", "subscribe");
            request.putArray("trades").add(symbol);
            request.putArray("quotes").add(symbol);
            stream.socket.send(request.toString());
            await(stream.subscribed, "subscribe");
        } catch (Exception e) {
            stream.close();
            throw e;
        }
        return stream;
    }

    public Duration longestSilence() {
        return socket.longestSilence();
    }

    @Override
    public void close() {
        socket.close();
    }

    private static void await(CompletableFuture<Void> step, String name) throws Exception {
        try {
            step.get(15, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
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
                    case "subscription" -> subscribed.complete(null);
                    case "error" -> fail("code " + message.path("code").asInt(0) + ", " + message.path("msg").asString(""));
                    default -> listener.onData(type, message, at);
                }
            }
        }

        @Override
        public void onLost(String reason) {
            fail(reason);
            listener.onLost(reason);
        }

        private void fail(String reason) {
            IOException e = new IOException(reason);
            authenticated.completeExceptionally(e);
            subscribed.completeExceptionally(e);
        }
    }
}
