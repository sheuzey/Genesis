package com.heuzey.genesis.schwab;

import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.net.SocketStream;
import com.heuzey.genesis.net.TextSocket;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/** Schwab's market data stream. Schwab allows one connection per user. */
public final class SchwabStream extends SocketStream {

    public interface Listener {
        /** One symbol's update from one service. */
        void onData(String service, JsonNode content, Arrival at);

        void onLost(String reason);
    }

    /** Schwab answered a request with an error. The stream itself still works. */
    static class Refused extends ServiceException {
        Refused(String message) {
            this(message, false);
        }

        private Refused(String message, boolean permanent) {
            super(message, permanent);
        }
    }

    /**
     * Schwab did not answer a request that the caller can do without. This is permanent, because asking again and again
     * would hold up the ladder each time.
     */
    static final class NoAnswer extends Refused {
        NoAnswer(String message) {
            super(message, true);
        }
    }

    private static final Duration PATIENCE = Duration.ofSeconds(15);

    /** A request that Schwab has yet to answer. */
    private record Call(String id, String name, CompletableFuture<Void> answer) {
    }

    private final JsonNode info;
    private final Listener listener;
    /** Symbols by service. SUBS replaces them all, so every one after the first needs ADD. */
    private final Map<String, Set<String>> subscribed = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger();
    private final Map<String, CompletableFuture<Void>> waiting = new ConcurrentHashMap<>();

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
        stream.open("schwab-stream", http, URI.create(url), Map.of(), stream.new Receiver());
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

    private Set<String> symbols(String service) {
        return subscribed.computeIfAbsent(service, s -> ConcurrentHashMap.newKeySet());
    }

    /**
     * Asks for several services at once. One after the other, the last one would wait for the answers to all before it.
     *
     * @param fields the fields to ask for, by service
     * @param extra  the one service that may be refused
     */
    void subscribeAll(String symbol, SequencedMap<String, String> fields, String extra) throws Exception {
        SequencedMap<String, Refused> refused = requestAll(fields.keySet(),
                service -> symbols(service).isEmpty() ? "SUBS" : "ADD", service -> Map.of("keys", symbol, "fields", fields.get(service)));
        fields.keySet().stream().filter(service -> !refused.containsKey(service)).forEach(service -> symbols(service).add(symbol));
        refused.remove(extra);
        if (!refused.isEmpty()) {
            throw refused.firstEntry().getValue();
        }
    }

    /** Ends several services at once. Those that Schwab refused are left out. */
    void unsubscribeAll(String symbol, Collection<String> services) throws Exception {
        SequencedMap<String, Refused> refused = requestAll(services.stream().filter(service -> symbols(service).contains(symbol)).toList(),
                service -> "UNSUBS", service -> Map.of("keys", symbol));
        if (!refused.isEmpty()) {
            throw refused.firstEntry().getValue();
        }
        services.forEach(service -> symbols(service).remove(symbol));
    }

    public void subscribe(String service, String symbol, String fields) throws Exception {
        subscribe(service, symbol, fields, null);
    }

    /** @param patience how long to wait for a service that is not essential, which then ends in {@link NoAnswer} */
    void subscribe(String service, String symbol, String fields, Duration patience) throws Exception {
        Set<String> symbols = symbols(service);
        request(service, symbols.isEmpty() ? "SUBS" : "ADD", Map.of("keys", symbol, "fields", fields), patience);
        symbols.add(symbol);
    }

    void unsubscribe(String service, String symbol, Duration patience) throws Exception {
        request(service, "UNSUBS", Map.of("keys", symbol), patience);
        subscribed.getOrDefault(service, Set.of()).remove(symbol);
    }

    /** Asks to be told when any order changes. */
    public void subscribeAccountActivity() throws Exception {
        request("ACCT_ACTIVITY", "SUBS", Map.of("keys", info.path("schwabClientCorrelId").asString(""), "fields", "0,1,2,3"));
    }

    private void request(String service, String command, Map<String, String> parameters) throws Exception {
        request(service, command, parameters, null);
    }

    /** @param patience null for a request that the stream is no use without */
    private void request(String service, String command, Map<String, String> parameters, Duration patience) throws Exception {
        Call call = call(service, command);
        try {
            send(call, service, command, parameters);
            await(call, patience == null ? PATIENCE : patience, patience == null);
        } finally {
            waiting.remove(call.id);
        }
    }

    /**
     * Sends a request to each service without waiting for the answers in between. Each is a message of its own, because
     * schwab-py and Schwabdev do not put several services in one either. Returns what Schwab refused, once it has answered all.
     */
    private SequencedMap<String, Refused> requestAll(Collection<String> services, UnaryOperator<String> command,
                                                     Function<String, Map<String, String>> parameters) throws Exception {
        SequencedMap<String, Refused> refused = new LinkedHashMap<>();
        SequencedMap<String, Call> calls = new LinkedHashMap<>();
        try {
            for (String service : services) {
                Call call = call(service, command.apply(service));
                calls.put(service, call);
                send(call, service, command.apply(service), parameters.apply(service));
            }
            long end = System.nanoTime() + PATIENCE.toNanos();
            for (Map.Entry<String, Call> call : calls.entrySet()) {
                try {
                    await(call.getValue(), Duration.ofNanos(Math.max(0, end - System.nanoTime())), true);
                } catch (Refused e) {
                    refused.put(call.getKey(), e);
                }
            }
        } finally {
            calls.values().forEach(call -> waiting.remove(call.id));
        }
        return refused;
    }

    private Call call(String service, String command) {
        Call call = new Call(String.valueOf(nextId.getAndIncrement()), service + " " + command, new CompletableFuture<>());
        waiting.put(call.id, call.answer);
        return call;
    }

    private void send(Call call, String service, String command, Map<String, String> parameters) throws Exception {
        ObjectNode message = Json.MAPPER.createObjectNode();
        ObjectNode request = message.putArray("requests").addObject();
        request.put("service", service).put("requestid", call.id).put("command", command)
                .put("SchwabClientCustomerId", info.path("schwabClientCustomerId").asString(""))
                .put("SchwabClientCorrelId", info.path("schwabClientCorrelId").asString(""));
        ObjectNode p = request.putObject("parameters");
        parameters.forEach(p::put);
        send(message.toString());
    }

    /** @param needed whether the stream is no use without it */
    private static void await(Call call, Duration patience, boolean needed) throws Exception {
        try {
            call.answer.get(patience.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            String why = call.name + " failed: " + e.getCause().getMessage();
            throw e.getCause() instanceof Refused ? new Refused(why) : new IOException(why);
        } catch (TimeoutException e) {
            String why = call.name + " got no answer from Schwab";
            throw needed ? new IOException(why) : new NoAnswer(why);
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
