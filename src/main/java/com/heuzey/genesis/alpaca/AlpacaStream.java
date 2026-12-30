package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.net.SocketStream;
import com.heuzey.genesis.net.TextSocket;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** One of Alpaca's streams: trades and quotes, or news. Most accounts may hold one connection to each at a time. */
public final class AlpacaStream extends SocketStream {

    public static final URI BASE = URI.create("wss://stream.data.alpaca.markets/v2/");
    public static final String KEY_ID = "alpaca-key-id";
    public static final String SECRET = "alpaca-secret-key";
    static final String NO_KEYS = "No Alpaca keys stored";
    /** Trades and quotes of all US exchanges, which need a paid plan. Used unless the user picks another feed. */
    public static final String ALL_EXCHANGES = "sip";
    private static final int NOT_IN_PLAN = 409;

    /** Opens a logged-in stream. Runs off the UI thread, so it may read the Keychain. */
    @FunctionalInterface
    public interface Connector {
        AlpacaStream connect(Listener listener) throws Exception;
    }

    /** Wrong keys, a bad symbol, too many symbols, or something that this account does not have. */
    private static final Set<Integer> PERMANENT = Set.of(400, 402, 405, NOT_IN_PLAN, 410);

    /** What the exchanges say about halts, their reopening, and the price limits that cause some of them. */
    public static final String STATUSES = "statuses";
    public static final String IMBALANCES = "imbalances";
    public static final String LIMITS = "lulds";
    private static final List<String> HALTS = List.of(STATUSES, IMBALANCES, LIMITS);
    private static final String ALL = "*";
    /** In seconds. Alpaca answers at once, and while it waits no other stock can be loaded. So it is short for what can be left out. */
    private static final int WAIT = 15;
    private static final int SHORT_WAIT = 2;

    private static final class ErrorMessage extends IOException {
        private final int code;

        ErrorMessage(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    public interface Listener {
        /**
         * @param type Alpaca's message type: {@code t} trade, {@code q} quote, {@code c} correction, {@code x} cancel,
         *             {@code s} trading status, {@code l} price limits, {@code i} imbalance, {@code n} news
         */
        void onData(String type, JsonNode message, Arrival at);

        void onLost(String reason);
    }

    private final List<String> channels;
    private final Listener listener;
    private final CompletableFuture<Void> authenticated = new CompletableFuture<>();
    private volatile CompletableFuture<Void> subscription = new CompletableFuture<>();
    /** The symbols whose halts are followed, for as long as the account has that. */
    private final Set<String> halts = new HashSet<>();
    /** Whether halts come for all stocks, or null before that was asked. */
    private Boolean allHalts;
    private boolean noHalts;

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
        Supplier<SecretStore.Missing> missing = () -> new SecretStore.Missing(NO_KEYS);
        String keyId = secrets.read(KEY_ID).orElseThrow(missing);
        String secret = secrets.read(SECRET).orElseThrow(missing);
        AlpacaStream stream = new AlpacaStream(channels, listener);
        stream.open("alpaca-" + channels.getFirst(), http, address,
                Map.of("APCA-API-KEY-ID", keyId, "APCA-API-SECRET-KEY", secret), stream.new Receiver());
        try {
            await(stream.authenticated, "login", WAIT);
        } catch (Exception e) {
            stream.close();
            throw e;
        }
        return stream;
    }

    /** Alpaca adds corrections and cancels for a symbol's trades by itself. */
    public void subscribe(String symbol) throws Exception {
        change("subscribe", channels, symbol, WAIT);
    }

    public void unsubscribe(String symbol) throws Exception {
        change("unsubscribe", channels, symbol, WAIT);
    }

    /** One channel, for one symbol or for all with {@code *}. */
    public void subscribe(String channel, String symbol) throws Exception {
        change("subscribe", List.of(channel), symbol, WAIT);
    }

    /**
     * Also asks for the halts of a stock, on a thread of its own. Whether an account has them is not documented, so a refusal
     * costs nothing else. Only changes are sent. So it asks for the halts and price limits of all stocks if it can, because
     * they may be from before anyone looks at a stock. That is a few messages a second, and most come at the opening.
     */
    public void followHalts(String symbol) {
        Thread.ofVirtual().start(() -> {
            synchronized (this) {
                if (allHalts == null) {
                    allHalts = accepts("subscribe", HALTS, ALL);
                }
                if (!allHalts && !noHalts && halts.add(symbol) && !accepts("subscribe", HALTS, symbol)) {
                    noHalts = true;
                }
            }
        });
    }

    public void unfollowHalts(String symbol) {
        Thread.ofVirtual().start(() -> {
            synchronized (this) {
                if (halts.remove(symbol) && !noHalts) {
                    accepts("unsubscribe", HALTS, symbol);
                }
            }
        });
    }

    private boolean accepts(String action, List<String> what, String symbol) {
        try {
            change(action, what, symbol, SHORT_WAIT);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private synchronized void change(String action, List<String> what, String symbol, int wait) throws Exception {
        CompletableFuture<Void> answer = new CompletableFuture<>();
        subscription = answer;
        ObjectNode request = Json.MAPPER.createObjectNode().put("action", action);
        what.forEach(c -> request.putArray(c).add(symbol));
        send(request.toString());
        await(answer, action, wait);
    }

    private static void await(CompletableFuture<Void> step, String name, int seconds) throws Exception {
        try {
            step.get(seconds, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ErrorMessage m) {
                String hint = m.code == NOT_IN_PLAN ? ". Your Alpaca plan does not include this. The free feed is iex" : "";
                throw new ServiceException("Alpaca " + name + " failed: code " + m.code + ", " + m.getMessage() + hint, PERMANENT.contains(m.code));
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
