package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.KeptConnection;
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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Schwab's market data stream. Schwab allows one connection per user. */
public final class SchwabStream implements KeptConnection.Stream {

    public interface Listener {
        /** One symbol's update from one service. */
        void onData(String service, JsonNode content, Arrival at);

        void onLost(String reason);
    }

    /** Schwab answered a request with an error. The stream itself still works. */
    static class Refused extends IOException {
        Refused(String message) {
            super(message);
        }
    }

    /** Schwab did not answer a request that the caller can do without. */
    static final class NoAnswer extends Refused {
        NoAnswer(String message) {
            super(message);
        }
    }

    private static final Duration PATIENCE = Duration.ofSeconds(15);

    private final JsonNode info;
    private final Listener listener;
    /** Symbols by service. SUBS replaces them all, so every one after the first needs ADD. */
    private final Map<String, Set<String>> subscribed = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger();
    private final Map<String, CompletableFuture<Void>> waiting = new ConcurrentHashMap<>();
    private TextSocket socket;

    private SchwabStream(JsonNode info, Listener listener) {
        this.info = info;
        this.listener = listener;
    }

    /** @param preference the answer from {@link SchwabRest#userPreference()} */
    public static SchwabStream connect(HttpClient http, JsonNode preference, String accessToken, Listener listener)
            throws Exception {
        JsonNode info = preference.path("streamerInfo").path(0);
        String url = info.path("streamerSocketUrl").asString("");
        if (url.isEmpty()) {
            throw new IOException("Schwab's preferences hold no stream address");
        }
        SchwabStream stream = new SchwabStream(info, listener);
        stream.socket = TextSocket.connect("schwab-stream", http, URI.create(url), Map.of(), stream.new Receiver());
        try {
            stream.request("ADMIN", "LOGIN", Map.of(
                    "Authorization", accessToken,
                    "SchwabClientChannel", info.path("schwabClientChannel").asString(""),
                    "SchwabClientFunctionId", info.path("schwabClientFunctionId").asString("")));
        } catch (Exception e) {
            stream.close();
            throw e;
        }
        return stream;
    }

    public void subscribe(String service, String symbol, String fields) throws Exception {
        subscribe(service, symbol, fields, null);
    }

    /** @param patience how long to wait for a service that is not essential, which then ends in {@link NoAnswer} */
    void subscribe(String service, String symbol, String fields, Duration patience) throws Exception {
        Set<String> symbols = subscribed.computeIfAbsent(service, s -> ConcurrentHashMap.newKeySet());
        request(service, symbols.isEmpty() ? "SUBS" : "ADD", Map.of("keys", symbol, "fields", fields), patience);
        symbols.add(symbol);
    }

    public void unsubscribe(String service, String symbol) throws Exception {
        unsubscribe(service, symbol, null);
    }

    void unsubscribe(String service, String symbol, Duration patience) throws Exception {
        request(service, "UNSUBS", Map.of("keys", symbol), patience);
        subscribed.getOrDefault(service, Set.of()).remove(symbol);
    }

    /** Asks to be told when any order changes. The messages only say that something changed. */
    public void subscribeAccountActivity() throws Exception {
        request("ACCT_ACTIVITY", "SUBS", Map.of("keys", info.path("schwabClientCorrelId").asString(""), "fields", "0,1,2,3"));
    }

    @Override
    public Duration silence() {
        return socket.silence();
    }

    @Override
    public void ping() {
        socket.ping();
    }

    public Duration longestSilence() {
        return socket.longestSilence();
    }

    @Override
    public void close() {
        socket.close();
    }

    private void request(String service, String command, Map<String, String> parameters) throws Exception {
        request(service, command, parameters, null);
    }

    /** @param patience null for a request that the stream is no use without */
    private void request(String service, String command, Map<String, String> parameters, Duration patience) throws Exception {
        String id = String.valueOf(nextId.getAndIncrement());
        ObjectNode root = Json.MAPPER.createObjectNode();
        ObjectNode request = root.putArray("requests").addObject();
        request.put("service", service).put("requestid", id).put("command", command)
                .put("SchwabClientCustomerId", info.path("schwabClientCustomerId").asString(""))
                .put("SchwabClientCorrelId", info.path("schwabClientCorrelId").asString(""));
        ObjectNode p = request.putObject("parameters");
        parameters.forEach(p::put);

        CompletableFuture<Void> answer = new CompletableFuture<>();
        waiting.put(id, answer);
        try {
            socket.send(root.toString());
            answer.get((patience == null ? PATIENCE : patience).toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            String why = service + " " + command + " failed: " + e.getCause().getMessage();
            throw e.getCause() instanceof Refused ? new Refused(why) : new IOException(why);
        } catch (TimeoutException e) {
            String why = service + " " + command + " got no answer from Schwab";
            throw patience == null ? new IOException(why) : new NoAnswer(why);
        } finally {
            waiting.remove(id);
        }
    }

    private final class Receiver implements TextSocket.Handler {

        @Override
        public void onText(String text, Arrival at) {
            JsonNode message = Json.MAPPER.readTree(text);
            for (JsonNode data : message.path("data")) {
                String service = data.path("service").asString("");
                for (JsonNode content : data.path("content")) {
                    listener.onData(service, content, at);
                }
            }
            for (JsonNode response : message.path("response")) {
                CompletableFuture<Void> answer = waiting.get(response.path("requestid").asString(""));
                if (answer == null) {
                    continue;
                }
                JsonNode content = response.path("content");
                int code = content.path("code").asInt(-1);
                if (code == 0) {
                    answer.complete(null);
                } else {
                    answer.completeExceptionally(new Refused("code " + code + ", " + content.path("msg").asString("")));
                }
            }
        }

        @Override
        public void onLost(String reason, int code) {
            waiting.values().forEach(f -> f.completeExceptionally(new IOException(reason)));
            listener.onLost(reason);
        }
    }
}
